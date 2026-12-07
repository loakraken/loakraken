package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.MarketAuctionService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 추천 순서·목표 경로의 코어 젬 교체 단계(PM 총괄 12-08 (1), spec-up.core-path.enabled 켬). 목록의 값이 매겨진 코어 교체 줄(젬 시세
 * 있음)이 단계 후보가 되고, 고르면 그 단계의 Δ는 목록의 기대값이다(deltaKind EXPECTED, change 없음, changes 빈 목록, coreGemSwap은
 * 목록 줄과 같음). 코어 칸마다 한 번만 고른다. 코어 배수는 모든 피해에 곱해지므로 코어 단계 Δ는 고를 때의 전투력 × 기대 상승률 g이고, 그 뒤 단계는 교체 없이
 * 시뮬레이터로 잰 값 × Π(1 + g)다. 스위치가 꺼진 경로에 코어가 없는 것은 SpecUpArkGridCoreRowsIntegrationTest가 본다. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "spec-up.support-order.enabled=true",
      "spec-up.core-path.enabled=true"
    })
class SpecUpCorePathIntegrationTest {
  private static final String SERVER = "코어경로서버";
  private static final String DEALER = "코어경로딜";
  private static final String SUPPORT = "코어경로폿";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  @MockitoBean ArkGridGemPriceService gemPrices;

  private final JsonMapper mapper = new JsonMapper();

  /** 코어 기대 배수를 실제로 확인한 단계 수(코어 뒤 단계, 다른 단계 뒤에 고른 코어). */
  private int scaledChecks;

  /** 코어 둘 이상의 기대 배수 곱을 확인한 단계 수(두 번째 코어 뒤 일반 단계, 다른 코어 뒤에 고른 코어). */
  private int productChecks;

  /** 곱 Π(1 + g)와 합 1 + Σg로 잰 단계 전투력의 차 가운데 가장 큰 값(픽스처가 둘을 가려내는지 보는 값). */
  private BigDecimal productGap = BigDecimal.ZERO;

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    for (var pattern : List.of("*코어경로*", "spec-up*")) {
      var keys = redis.keys(pattern);
      if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }
  }

  @Test
  void 딜러_경로는_값이_매겨진_코어_교체를_기대_Δ_단계로_한_번만_고른다() throws Exception {
    prices();
    search(DEALER, "l01", "블레이드", dealerGrid());
    var rows = new HashMap<String, JsonNode>();
    for (var sort : List.of("EFFICIENCY", "KRAKEN"))
      for (var row : guide(DEALER, sort).path("candidates"))
        if ("CORE_GEM_SWAP_EXPECTED".equals(row.at("/cost/code").asString()))
          rows.merge(row.path("id").asString(), row, (a, b) -> merged(a, b));
    assertThat(rows).isNotEmpty();
    int coreSteps = 0;
    for (var sort : List.of("EFFICIENCY", "DELTA", "KRAKEN")) {
      var path =
          data(
              get(
                  "/api/v1/characters/spec-up/path?sort="
                      + sort
                      + "&characterName="
                      + encode(DEALER)));
      assertThat(path.path("sort").asString()).isEqualTo(sort);
      coreSteps += checkSteps(DEALER, path, rows, sort, path.path("combatPower").decimalValue());
    }
    var before = data(guideRaw(DEALER, "EFFICIENCY")).path("combatPower").decimalValue();
    var goal =
        data(
            get(
                "/api/v1/characters/spec-up/goal?targetCombatPower="
                    + before
                        .multiply(new BigDecimal("1.3"))
                        .setScale(0, java.math.RoundingMode.DOWN)
                    + "&characterName="
                    + encode(DEALER)));
    coreSteps += checkSteps(DEALER, goal, rows, "goal", before);
    // 이 코어는 교체 이득이 있어(목록 Δ > 0) 적어도 한 경로가 고른다.
    assertThat(coreSteps).isPositive();
    // 배수를 실제로 본 단계(코어 뒤 단계 또는 다른 단계 뒤에 고른 코어)가 있어야 위 확인이 뜻이 있다.
    assertThat(scaledChecks).isPositive();
  }

  @Test
  void 딜러_경로가_코어_둘을_고르면_그_뒤_단계는_두_기대_배수의_곱이다() throws Exception {
    prices();
    search(DEALER, "l01", "블레이드", dealerTwoCoreGrid());
    var rows = new HashMap<String, JsonNode>();
    for (var sort : List.of("EFFICIENCY", "KRAKEN"))
      for (var row : guide(DEALER, sort).path("candidates"))
        if ("CORE_GEM_SWAP_EXPECTED".equals(row.at("/cost/code").asString()))
          rows.merge(row.path("id").asString(), row, (a, b) -> merged(a, b));
    // 두 코어 모두 값이 매겨진 교체 줄이 있다(칸마다 하나 이상).
    var slots = new HashSet<String>();
    for (var id : rows.keySet()) slots.add(id.substring(0, id.lastIndexOf(':')));
    assertThat(slots).hasSize(2);
    for (var sort : List.of("EFFICIENCY", "DELTA", "KRAKEN")) {
      var path =
          data(
              get(
                  "/api/v1/characters/spec-up/path?sort="
                      + sort
                      + "&characterName="
                      + encode(DEALER)));
      checkSteps(DEALER, path, rows, sort, path.path("combatPower").decimalValue());
    }
    var before = data(guideRaw(DEALER, "EFFICIENCY")).path("combatPower").decimalValue();
    var goal =
        data(
            get(
                "/api/v1/characters/spec-up/goal?targetCombatPower="
                    + before
                        .multiply(new BigDecimal("1.3"))
                        .setScale(0, java.math.RoundingMode.DOWN)
                    + "&characterName="
                    + encode(DEALER)));
    checkSteps(DEALER, goal, rows, "goal", before);
    // 적어도 한 경로가 두 코어를 모두 골라, 곱 Π(1 + g)를 코어 하나를 넘어 실제로 확인했다.
    assertThat(productChecks).isPositive();
    // 이 픽스처에서 곱과 합(1 + g1 + g2)의 차가 허용 폭의 두 배보다 커서, 합으로 바뀌면 위 비교가 실패한다.
    assertThat(productGap).isGreaterThan(tolerance(2).multiply(BigDecimal.TWO));
  }

  @Test
  void 서포터_KRAKEN_경로는_코어_교체를_기대_Δ서포터_점수로_고르고_전투력은_비운다() throws Exception {
    prices();
    search(SUPPORT, "l07", "바드", supportGrid());
    var rows = new HashMap<String, JsonNode>();
    for (var row : guide(SUPPORT, "KRAKEN").path("candidates"))
      if ("CORE_GEM_SWAP_EXPECTED_SUPPORT".equals(row.at("/cost/code").asString()))
        rows.put(row.path("id").asString(), row);
    assertThat(rows).isNotEmpty();
    var path =
        data(get("/api/v1/characters/spec-up/path?sort=KRAKEN&characterName=" + encode(SUPPORT)));
    assertThat(path.path("sort").asString()).isEqualTo("KRAKEN");
    var cores = new ArrayList<JsonNode>();
    BigDecimal previous = path.path("krakenScore").decimalValue();
    for (var step : path.path("steps")) {
      var after = step.path("krakenScoreAfter").decimalValue();
      if ("ARK_GRID_CORE".equals(step.path("kind").asString())) {
        cores.add(step);
        var id = step.path("candidateId").asString();
        var row = rows.get(id);
        assertThat(row).as(id).isNotNull();
        assertThat(step.path("deltaKind").asString()).as(id).isEqualTo("EXPECTED");
        assertThat(step.path("deltaCombatPower").isNull()).as(id).isTrue();
        assertThat(step.path("combatPowerAfter").isNull()).as(id).isTrue();
        assertThat(step.path("change").isNull()).as(id).isTrue();
        assertThat(step.path("changes").isArray() && step.path("changes").isEmpty())
            .as(id)
            .isTrue();
        assertThat(step.at("/cost/code").asString()).isEqualTo("CORE_GEM_SWAP_EXPECTED_SUPPORT");
        assertThat(step.path("coreGemSwap")).as(id).isEqualTo(row.path("coreGemSwap"));
        assertThat(step.path("deltaKrakenScore").decimalValue())
            .as(id)
            .isEqualByComparingTo(row.path("deltaKrakenScore").decimalValue());
      } else {
        assertThat(step.has("deltaKind")).isFalse();
        assertThat(step.has("coreGemSwap")).isFalse();
      }
      // 점수는 단계마다 이어진다(기대 Δ도 더해 감, 반올림 차 0.01까지).
      assertThat(after)
          .isCloseTo(
              previous.add(step.path("deltaKrakenScore").decimalValue()),
              Offset.offset(new BigDecimal("0.011")));
      previous = after;
    }
    assertThat(cores).hasSize(1);
    assertThat(path.path("finalKrakenScore").decimalValue()).isEqualByComparingTo(previous);
  }

  /** 단계를 보고 코어 단계 수를 돌려준다. */
  private int checkSteps(
      String name, JsonNode answer, Map<String, JsonNode> rows, String label, BigDecimal before)
      throws Exception {
    var slots = new HashSet<String>();
    var applied = new LinkedHashMap<String, JsonNode>();
    // 고른 코어 교체의 기대 배수 Π(1 + g). g는 목록 줄의 기대 Δ ÷ 지금 전투력(목록 Δ = 지금 전투력 × g, 소수 둘째 자리).
    var factor = BigDecimal.ONE;
    var gainSum = BigDecimal.ONE;
    // 전투력을 매긴 코어(배수에 들어간 코어) 수. g는 목록 Δ(소수 둘째 자리)에서 얻어 코어마다 약 0.005의 오차가 생긴다.
    int priced = 0;
    var previous = before;
    var previousScore = answer.path("krakenScore");
    int cores = 0;
    boolean kraken = "KRAKEN".equals(label);
    for (var step : answer.path("steps")) {
      var id = step.path("candidateId").asString();
      var after = step.path("combatPowerAfter");
      if ("ARK_GRID_CORE".equals(step.path("kind").asString())) {
        cores++;
        var row = rows.get(id);
        assertThat(row).as(label + " " + id).isNotNull();
        // 칸마다 한 번(겹쳐 쌓지 않음).
        assertThat(slots.add(id.substring(0, id.lastIndexOf(':')))).as(label + " " + id).isTrue();
        assertThat(step.path("deltaKind").asString()).as(id).isEqualTo("EXPECTED");
        assertThat(step.path("change").isNull()).as(id).isTrue();
        assertThat(step.path("changes").isArray() && step.path("changes").isEmpty())
            .as(id)
            .isTrue();
        assertThat(step.at("/cost/code").asString()).isEqualTo("CORE_GEM_SWAP_EXPECTED");
        assertThat(step.at("/cost/amount").asLong()).isEqualTo(row.at("/cost/amount").asLong());
        assertThat(step.path("coreGemSwap")).as(id).isEqualTo(row.path("coreGemSwap"));
        if (!step.path("deltaCombatPower").isNull()) {
          var delta = step.path("deltaCombatPower").decimalValue();
          var g = row.path("deltaCombatPower").decimalValue().divide(before, MathContext.DECIMAL64);
          // 코어 배수(1 + C(P)/100)는 모든 피해에 곱해지므로, 기대 Δ는 고를 때의 전투력 × g다(처음 전투력 × g가 아님, PM 총괄 12-08
          // 05:1x).
          assertThat(delta)
              .as(label + " " + id)
              .isCloseTo(previous.multiply(g), Offset.offset(new BigDecimal("0.02")));
          assertThat(delta.signum()).as(id).isPositive();
          factor = factor.multiply(BigDecimal.ONE.add(g), MathContext.DECIMAL64);
          gainSum = gainSum.add(g);
          if (previous.compareTo(before) != 0) scaledChecks++;
          if (priced > 0) productChecks++;
          priced++;
        }
        if (kraken)
          assertThat(step.path("deltaKrakenScore").decimalValue())
              .as(id)
              .isEqualByComparingTo(row.path("deltaKrakenScore").decimalValue());
      } else {
        assertThat(step.has("deltaKind")).as(label + " " + id).isFalse();
        assertThat(step.has("coreGemSwap")).as(label + " " + id).isFalse();
        applied.put(id.substring(0, id.lastIndexOf(':')), step.path("changes"));
        // 교체 없이 잰 시뮬레이터 값 × 고른 코어의 기대 배수 = 단계 전투력(기대 Δ의 합을 더하면 그 뒤 단계 몫만큼 작다).
        if (!after.isNull() && factor.compareTo(BigDecimal.ONE) != 0) {
          var changes = mapper.createArrayNode();
          for (var list : applied.values()) for (var change : list) changes.add(change);
          var simulated = data(simulate(name, changes.toString())).path("after").decimalValue();
          assertThat(after.decimalValue())
              .as(label + " " + id)
              .isCloseTo(simulated.multiply(factor), Offset.offset(tolerance(priced)));
          scaledChecks++;
          if (priced > 1) {
            productChecks++;
            productGap = productGap.max(simulated.multiply(factor.subtract(gainSum)).abs());
          }
        }
      }
      if (!after.isNull()) {
        assertThat(after.decimalValue())
            .as(label + " " + id)
            .isEqualByComparingTo(previous.add(step.path("deltaCombatPower").decimalValue()));
        previous = after.decimalValue();
      }
      if (kraken && !previousScore.isNull()) {
        assertThat(step.path("krakenScoreAfter").decimalValue())
            .isCloseTo(
                previousScore.decimalValue().add(step.path("deltaKrakenScore").decimalValue()),
                Offset.offset(new BigDecimal("0.011")));
        previousScore = step.path("krakenScoreAfter");
      }
    }
    return cores;
  }

  /**
   * 시뮬레이터 × 기대 배수 비교의 허용 폭: 반올림 0.01 + g 오차(코어마다 약 0.005). 코어 하나면 지금까지와 같은 0.02다. 코어 둘의 곱과 합(1 + g1
   * + g2)의 차(전투력 × g1 × g2)가 이 폭의 두 배보다 큰지는 두 코어 시험이 직접 확인한다.
   */
  private static BigDecimal tolerance(int pricedCores) {
    return new BigDecimal("0.015")
        .add(new BigDecimal("0.005").multiply(BigDecimal.valueOf(pricedCores)));
  }

  /** 두 정렬의 같은 줄: KRAKEN 쪽의 Δ점수를 EFFICIENCY 줄에 얹는다. */
  private static JsonNode merged(JsonNode a, JsonNode b) {
    var copy = (tools.jackson.databind.node.ObjectNode) a.deepCopy();
    if (copy.path("deltaKrakenScore").isNull())
      copy.set("deltaKrakenScore", b.path("deltaKrakenScore"));
    return copy;
  }

  private void prices() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var missing =
        new MarketAuctionService.PolishPrice(MarketAuctionService.PolishStatus.MISSING, null, null);
    when(auctions.polishPrice(any(), any(), any())).thenReturn(missing);
    when(auctions.cachedPolishPrice(any(), any())).thenReturn(missing);
    var at = Instant.parse("2026-12-08T03:00:00Z");
    var rows = new ArrayList<ArkGridGemPriceService.Price>();
    long id = 1;
    for (var type : List.of("안정", "견고", "불변", "침식", "왜곡", "붕괴")) {
      rows.add(new ArkGridGemPriceService.Price(id++, type, "영웅", 300_000, at));
      rows.add(new ArkGridGemPriceService.Price(id++, type, "희귀", 40_000, at));
    }
    when(gemPrices.cachedPrices()).thenReturn(rows);
  }

  private void search(String name, String raw, String className, CharacterLoadout.ArkGrid grid)
      throws Exception {
    var node =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/" + raw + ".json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            name,
            SERVER,
            className,
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4052.77"),
            null,
            null,
            null,
            null,
            List.of());
    var old = ArmoryRawFixtures.loadout(node);
    var loadout =
        new CharacterLoadout(
            old.equipment(),
            old.engravings(),
            old.gems(),
            old.cards(),
            old.arkPassive(),
            grid,
            old.skills());
    var details = CharacterTestFixture.details(profile, loadout, List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(node)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(name)).statusCode())
        .isEqualTo(200);
  }

  /** 젬 교체 순위 시험의 G1 기준 사례 아크 그리드(혼돈의 해 코어, 고대 17P). */
  private static CharacterLoadout.ArkGrid dealerGrid() {
    var gems =
        List.of(
            gem(0, 4, 3, 8, 5, "혼돈의 젬 : 침식", "혼돈", "추가 피해", 3, "낙인력", 1),
            gem(1, 4, 4, 8, 4, "혼돈의 젬 : 침식", "혼돈", "아군 피해 강화", 2, "낙인력", 5),
            gem(2, 4, 3, 8, 5, "혼돈의 젬 : 침식", "혼돈", "아군 피해 강화", 3, "낙인력", 2),
            gem(3, 5, 7, 9, 2, "혼돈의 젬 : 왜곡", "혼돈", "보스 피해", 4, "공격력", 3));
    var core =
        new CharacterLoadout.GridSlot(
            5,
            null,
            "혼돈의 해 코어 : 현란한 공격",
            17,
            "고대",
            gems,
            new CharacterLoadout.CoreDetail("혼돈", 17, List.of(), List.of()),
            null);
    return new CharacterLoadout.ArkGrid(
        List.of(core),
        List.of(
            new CharacterLoadout.GridEffect("추가 피해", 49, null, null),
            new CharacterLoadout.GridEffect("낙인력", 39, null, null),
            new CharacterLoadout.GridEffect("아군 피해 강화", 24, null, null),
            new CharacterLoadout.GridEffect("공격력", 34, null, null),
            new CharacterLoadout.GridEffect("보스 피해", 4, null, null)));
  }

  /**
   * 두 코어 아크 그리드: 혼돈의 달 코어(Slots Index 4)와 혼돈의 해 코어(Slots Index 5), 둘 다 고대 16P(젬 포인트 4·4·4·4). 젬 하나로
   * 17P로 올리는 교체 이득이 커서 곱과 합의 차가 허용 폭의 두 배를 넘는다(두 코어 시험이 확인). 젬 index는 실제처럼 그리드 안에서 겹치지 않는다(달 코어
   * 0–3, 해 코어 4–7).
   */
  private static CharacterLoadout.ArkGrid dealerTwoCoreGrid() {
    var slots = new ArrayList<CharacterLoadout.GridSlot>();
    int first = 0;
    for (var core : List.of("4|혼돈의 달 코어 : 불타는 일격", "5|혼돈의 해 코어 : 현란한 공격")) {
      var parts = core.split("\\|");
      var gems =
          List.of(
              gem(first, 4, 3, 8, 5, "혼돈의 젬 : 침식", "혼돈", "추가 피해", 3, "낙인력", 1),
              gem(first + 1, 4, 4, 8, 4, "혼돈의 젬 : 침식", "혼돈", "아군 피해 강화", 2, "낙인력", 5),
              gem(first + 2, 4, 3, 8, 5, "혼돈의 젬 : 침식", "혼돈", "아군 피해 강화", 3, "낙인력", 2),
              gem(first + 3, 4, 7, 9, 2, "혼돈의 젬 : 왜곡", "혼돈", "보스 피해", 4, "공격력", 3));
      first += 4;
      slots.add(
          new CharacterLoadout.GridSlot(
              Integer.parseInt(parts[0]),
              null,
              parts[1],
              16,
              "고대",
              gems,
              new CharacterLoadout.CoreDetail("혼돈", 17, List.of(), List.of()),
              null));
    }
    return new CharacterLoadout.ArkGrid(slots, dealerGrid().effects());
  }

  /** 서포터 코어 교체 시험과 같은 질서의 해 코어(18P). */
  private static CharacterLoadout.ArkGrid supportGrid() {
    var gems =
        List.of(
            gem(0, 4, 3, 8, 5, "질서의 젬 : 안정", "질서", "아군 피해 강화", 3, "낙인력", 1),
            gem(1, 4, 4, 8, 4, "질서의 젬 : 안정", "질서", "아군 피해 강화", 2, "낙인력", 5),
            gem(2, 4, 3, 9, 6, "질서의 젬 : 견고", "질서", "아군 피해 강화", 3, "아군 공격 강화", 2),
            gem(3, 6, 7, 10, 3, "질서의 젬 : 불변", "질서", "낙인력", 4, "아군 공격 강화", 3));
    var core =
        new CharacterLoadout.GridSlot(
            0,
            null,
            "질서의 해 코어 : 브레이브 엑센트",
            18,
            "고대",
            gems,
            new CharacterLoadout.CoreDetail("질서", 17, List.of(), List.of()),
            null);
    return new CharacterLoadout.ArkGrid(
        List.of(core),
        List.of(
            new CharacterLoadout.GridEffect("낙인력", 40, null, null),
            new CharacterLoadout.GridEffect("아군 피해 강화", 65, null, null),
            new CharacterLoadout.GridEffect("아군 공격 강화", 66, null, null),
            new CharacterLoadout.GridEffect("공격력", 19, null, null),
            new CharacterLoadout.GridEffect("보스 피해", 5, null, null)));
  }

  private static CharacterLoadout.GridGem gem(
      int index,
      int point,
      int will,
      int baseWill,
      int efficiency,
      String name,
      String family,
      String first,
      int firstLevel,
      String second,
      int secondLevel) {
    return new CharacterLoadout.GridGem(
        index,
        null,
        true,
        "전설",
        new CharacterLoadout.GemDetail(
            name,
            family,
            point + 11,
            will,
            baseWill,
            efficiency,
            point,
            List.of(
                new CharacterLoadout.GemOption(first, firstLevel, null, null),
                new CharacterLoadout.GemOption(second, secondLevel, null, null))));
  }

  private JsonNode guide(String name, String sort) throws Exception {
    return data(guideRaw(name, sort));
  }

  private HttpResponse<String> guideRaw(String name, String sort) throws Exception {
    return get(
        "/api/v1/characters/spec-up?sort=" + sort + "&limit=200&characterName=" + encode(name));
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    SiteNames.assertAbsent(response.body());
    return mapper.readTree(response.body()).path("data");
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> simulate(String name, String changes) throws Exception {
    var body =
        mapper
            .createObjectNode()
            .put("characterName", name)
            .set("changes", mapper.readTree(changes))
            .toString();
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:" + port + "/api/v1/characters/combat-power/simulate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
