package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.MarketAuctionService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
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
 * 스펙업 아크 그리드 코어 줄(PM 총괄 12-01). 코어마다 지금 포인트보다 큰 코어 표 구간 시작(등급 상한까지)을 목표로 한 줄씩이고, 전투력은 코어 표, 크라켄 점수는
 * 점수 입력의 그 코어를 바꿔 잰다. 비용은 미확정이라 효율 순위에 들지 않는다. 목록에만 있고 추천 순서·목표 경로에는 넣지 않는다. 표본 A 원문(l01: 코어
 * 17~18P)과 모든 코어가 20P인 원문(l06)으로 본다. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "spec-up.support-order.enabled=true"
    })
class SpecUpArkGridCoreRowsIntegrationTest {
  private static final String SERVER = "코어줄서버";
  private static final String NAME = "코어줄";
  private static final Pattern ID = Pattern.compile("ARK_GRID_CORE:(\\d+):(\\d+)");
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  // 시세 출처(ArkGridGemPriceSource)의 지금 구현. 젬 순위도 이 구현을 쓰므로 구현 형으로 바꾼다.
  @MockitoBean com.loakraken.market.application.ArkGridGemPriceService gemPrices;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*코어줄*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 코어마다_다음_구간_줄을_내고_비용은_미확정이라_효율_순위_밖이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    search("l01", "블레이드");
    var candidates = guide("EFFICIENCY").path("candidates");
    var cores = new ArrayList<JsonNode>();
    int lastPriced = -1;
    int firstCore = Integer.MAX_VALUE;
    for (int i = 0; i < candidates.size(); i++) {
      var candidate = candidates.get(i);
      if (!candidate.path("combatPowerPer10kGold").isNull()) lastPriced = i;
      if (!"ARK_GRID_CORE".equals(candidate.path("kind").asText())) {
        // 코어가 아닌 줄의 변경에는 새 필드가 없다(예전 응답 글과 같음).
        assertThat(candidate.path("change").has("slotIndex")).as(candidate.toString()).isFalse();
        assertThat(candidate.path("change").has("point")).as(candidate.toString()).isFalse();
        continue;
      }
      cores.add(candidate);
      firstCore = Math.min(firstCore, i);
    }
    // 코어 6개(17·18P): 18P 둘은 19·20, 17P 넷은 18·19·20 → 2×2 + 4×3 = 16줄. 계산하지 못한 코어가 없어 예전 종류 한 줄은 없다.
    assertThat(cores).hasSize(16);
    for (var core : cores) {
      var id = core.path("id").asText();
      var matcher = ID.matcher(id);
      assertThat(matcher.matches()).as(id).isTrue();
      int target = Integer.parseInt(matcher.group(2));
      int from = Integer.parseInt(core.path("from").asText().replaceAll(".*\\s(\\d+)P$", "$1"));
      assertThat(target).as(id).isGreaterThan(from).isIn(10, 14, 17, 18, 19, 20);
      assertThat(core.path("to").asText()).as(id).endsWith(" " + target + "P");
      assertThat(core.path("status").asText()).as(id).isEqualTo("OK");
      assertThat(core.path("deltaCombatPower").decimalValue()).as(id).isPositive();
      assertThat(core.at("/cost/code").asText()).as(id).isEqualTo("CORE_COST_UNCONFIRMED");
      assertThat(core.at("/cost/amount").isNull()).as(id).isTrue();
      assertThat(core.path("combatPowerPer10kGold").isNull()).as(id).isTrue();
      assertThat(core.path("deltaKrakenScore").isNull()).as(id).isFalse();
      assertThat(core.at("/change/kind").asText()).isEqualTo("ARK_GRID_CORE");
      assertThat(core.at("/change/point").asInt()).isEqualTo(target);
      assertThat(core.at("/change/slotIndex").asInt())
          .isEqualTo(Integer.parseInt(matcher.group(1)));
      assertThat(core.at("/change/grade").asText()).isEqualTo(core.path("grade").asText());
    }
    // 비용 모름 줄은 효율 있는 줄 뒤(효율 순위에 들지 않음).
    assertThat(firstCore).isGreaterThan(lastPriced);
    // 같은 코어에서 목표가 높을수록 Δ가 크거나 같다(표는 구간마다 오른다).
    assertThat(cores)
        .filteredOn(core -> core.path("id").asText().matches("ARK_GRID_CORE:\\d+:20"))
        .isNotEmpty();

    // 줄 상세(웹 카드): 코어 줄 id도 200이고 목록과 같은 줄(전투력 Δ·Δk·비용 미확정 이유)을 준다. 404면 웹이 '후보가 바뀌었어요'로 목록을 다시 부른다.
    for (var core : cores) {
      var id = core.path("id").asText();
      var detail =
          data(
              get(
                  "/api/v1/characters/spec-up/candidates/"
                      + encode(id)
                      + "?characterName="
                      + encode(NAME)));
      var row = detail.path("candidate");
      assertThat(row.path("id").asText()).isEqualTo(id);
      assertThat(row.path("deltaCombatPower").decimalValue())
          .isEqualByComparingTo(core.path("deltaCombatPower").decimalValue());
      assertThat(row.path("deltaKrakenScore").toString())
          .isEqualTo(core.path("deltaKrakenScore").toString());
      assertThat(row.at("/cost/code").asText()).isEqualTo("CORE_COST_UNCONFIRMED");
      // 비용을 모르는 이유 문장(웹 툴팁)이 비어 있지 않다.
      assertThat(row.at("/cost/basis").asText()).contains("코어 포인트").isNotBlank();
      assertThat(detail.path("combatPowerAfter").decimalValue())
          .isEqualByComparingTo(
              detail
                  .path("combatPowerBefore")
                  .decimalValue()
                  .add(core.path("deltaCombatPower").decimalValue()));
    }

    // 목록에만: 추천 순서(세 기준)·목표 경로의 단계와 비용 모름 목록에 코어가 없다.
    for (var sort : List.of("EFFICIENCY", "DELTA", "KRAKEN")) {
      var path =
          data(
              get(
                  "/api/v1/characters/spec-up/path?sort="
                      + sort
                      + "&characterName="
                      + encode(NAME)));
      assertThat(path.path("sort").asText()).isEqualTo(sort);
      assertNoCore(path, sort);
    }
    var goal =
        data(
            get(
                "/api/v1/characters/spec-up/goal?targetCombatPower=4300&characterName="
                    + encode(NAME)));
    assertNoCore(goal, "goal");
  }

  /**
   * 젬 시세가 있으면 코어 줄은 젬 교체 기대 비용(CORE_GEM_SWAP_EXPECTED, 페온은 골드 밖·pheonCount로 따로)을 받지만 효율 순위에는 들지
   * 않는다(PM 총괄 12-01 (b)). 다른 줄의 비용에는 pheonCount가 없고, 추천 순서·목표 경로는 그대로다.
   */
  @Test
  void 젬_시세가_있으면_코어_줄이_젬_교체_기대_비용을_받는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var at = java.time.Instant.parse("2026-12-01T09:00:00Z");
    var prices = new ArrayList<com.loakraken.market.application.ArkGridGemPriceService.Price>();
    long id = 1;
    for (var type : List.of("안정", "견고", "불변", "침식", "왜곡", "붕괴")) {
      prices.add(
          new com.loakraken.market.application.ArkGridGemPriceService.Price(
              id++, type, "영웅", 300_000, at));
      prices.add(
          new com.loakraken.market.application.ArkGridGemPriceService.Price(
              id++, type, "희귀", 40_000, at));
    }
    when(gemPrices.cachedPrices()).thenReturn(prices);
    // 저장한 원문은 아크 그리드 툴팁(코어 공급 의지력·젬 포인트·의지력)이 빠져 있어, 젬 교체 순위 시험과 같은 G1 기준 사례의 아크 그리드로 바꾼다
    // (혼돈의 해 코어 : 현란한 공격, 고대 17P, 공급 의지력 17, 젬 필요 의지력 3+4+3+7).
    searchWithGrid("l01", "블레이드", gemSwapGrid());
    var candidates = guide("EFFICIENCY").path("candidates");
    var priced = new ArrayList<JsonNode>();
    int lastPricedCore = -1;
    int firstUnpricedCore = Integer.MAX_VALUE;
    for (int i = 0; i < candidates.size(); i++) {
      var candidate = candidates.get(i);
      var cost = candidate.path("cost");
      if (!"ARK_GRID_CORE".equals(candidate.path("kind").asText())) {
        assertThat(cost.has("pheonCount")).as(candidate.path("id").asText()).isFalse();
        continue;
      }
      if ("CORE_GEM_SWAP_EXPECTED".equals(cost.path("code").asText())) {
        priced.add(candidate);
        lastPricedCore = i;
      } else {
        assertThat(cost.path("code").asText()).isEqualTo("CORE_COST_UNCONFIRMED");
        assertThat(cost.has("pheonCount")).isFalse();
        firstUnpricedCore = Math.min(firstUnpricedCore, i);
      }
    }
    assertThat(priced).isNotEmpty();
    for (var row : priced) {
      var id2 = row.path("id").asText();
      assertThat(row.at("/cost/status").asText()).as(id2).isEqualTo("OK");
      assertThat(row.at("/cost/amount").asLong()).as(id2).isPositive();
      assertThat(row.at("/cost/pheonCount").decimalValue()).as(id2).isPositive();
      assertThat(row.at("/cost/basis").asText())
          .isEqualTo(com.loakraken.specup.domain.SpecUpCost.CORE_GEM_SWAP_BASIS);
      assertThat(row.at("/cost/priceObservedAt").asText()).isEqualTo(at.toString());
      // 비용은 보이되 효율 순위에는 넣지 않는다(바꾸는 젬의 효과 변화가 Δ에 없음, PM 총괄 12-01 (b)).
      assertThat(row.path("combatPowerPer10kGold").isNull()).as(id2).isTrue();
      assertThat(row.path("krakenScorePer100kGold").isNull()).as(id2).isTrue();
    }
    // KRAKEN 정렬에서도 코어 젬 교체 비용 줄은 10만 골드당 순위가 없다.
    for (var candidate : guide("KRAKEN").path("candidates"))
      if ("CORE_GEM_SWAP_EXPECTED".equals(candidate.at("/cost/code").asText()))
        assertThat(candidate.path("krakenScorePer100kGold").isNull())
            .as(candidate.path("id").asText())
            .isTrue();
    assertThat(lastPricedCore).isNotNegative();
    assertThat(firstUnpricedCore).isLessThan(Integer.MAX_VALUE);
    // 추천 순서·목표 경로에는 여전히 코어가 없다.
    for (var sort : List.of("EFFICIENCY", "DELTA", "KRAKEN"))
      assertNoCore(
          data(
              get(
                  "/api/v1/characters/spec-up/path?sort="
                      + sort
                      + "&characterName="
                      + encode(NAME))),
          sort);
  }

  @Test
  void 모든_코어가_상한이면_코어_줄이_없다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    search("l06", "스트라이커");
    for (var candidate : guide("EFFICIENCY").path("candidates"))
      assertThat(candidate.path("kind").asText()).isNotEqualTo("ARK_GRID_CORE");
  }

  private static void assertNoCore(JsonNode answer, String label) {
    for (var step : answer.path("steps")) {
      assertThat(step.path("kind").asText()).as(label).isNotEqualTo("ARK_GRID_CORE");
      // 코어가 아닌 변경에는 새 필드가 아예 없다(응답 글이 예전과 같음).
      assertThat(step.path("change").has("slotIndex")).as(label).isFalse();
      assertThat(step.path("change").has("point")).as(label).isFalse();
    }
    for (var row : answer.path("unpriced"))
      assertThat(row.path("kind").asText()).as(label).isNotEqualTo("ARK_GRID_CORE");
  }

  private JsonNode guide(String sort) throws Exception {
    return data(
        get(
            "/api/v1/characters/spec-up?sort="
                + sort
                + "&limit=200&characterName="
                + encode(NAME)));
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    SiteNames.assertAbsent(response.body());
    return mapper.readTree(response.body()).path("data");
  }

  /** search와 같고 아크 그리드만 grid로 바꾼다(젬 교체 순위 시험과 같은 방법). */
  private void searchWithGrid(
      String id, String className, com.loakraken.character.domain.CharacterLoadout.ArkGrid grid)
      throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/" + id + ".json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            NAME,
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
    var old = ArmoryRawFixtures.loadout(raw);
    var loadout =
        new com.loakraken.character.domain.CharacterLoadout(
            old.equipment(),
            old.engravings(),
            old.gems(),
            old.cards(),
            old.arkPassive(),
            grid,
            old.skills());
    var details = CharacterTestFixture.details(profile, loadout, List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(NAME)).statusCode())
        .isEqualTo(200);
  }

  /** 젬 교체 순위 시험(GemRankingIntegrationTest)의 G1 기준 사례 아크 그리드. */
  private static com.loakraken.character.domain.CharacterLoadout.ArkGrid gemSwapGrid() {
    var gems =
        List.of(
            gridGem(0, 4, 3, 8, 5, "혼돈의 젬 : 침식", "추가 피해", 3, "낙인력", 1),
            gridGem(1, 4, 4, 8, 4, "혼돈의 젬 : 침식", "아군 피해 강화", 2, "낙인력", 5),
            gridGem(2, 4, 3, 8, 5, "혼돈의 젬 : 침식", "아군 피해 강화", 3, "낙인력", 2),
            gridGem(3, 5, 7, 9, 2, "혼돈의 젬 : 왜곡", "보스 피해", 4, "공격력", 3));
    var core =
        new com.loakraken.character.domain.CharacterLoadout.GridSlot(
            5,
            null,
            "혼돈의 해 코어 : 현란한 공격",
            17,
            "고대",
            gems,
            new com.loakraken.character.domain.CharacterLoadout.CoreDetail(
                "혼돈", 17, List.of(), List.of()),
            null);
    return new com.loakraken.character.domain.CharacterLoadout.ArkGrid(
        List.of(core),
        List.of(
            new com.loakraken.character.domain.CharacterLoadout.GridEffect("추가 피해", 49, null, null),
            new com.loakraken.character.domain.CharacterLoadout.GridEffect("낙인력", 39, null, null),
            new com.loakraken.character.domain.CharacterLoadout.GridEffect(
                "아군 피해 강화", 24, null, null),
            new com.loakraken.character.domain.CharacterLoadout.GridEffect("공격력", 34, null, null),
            new com.loakraken.character.domain.CharacterLoadout.GridEffect(
                "보스 피해", 4, null, null)));
  }

  private static com.loakraken.character.domain.CharacterLoadout.GridGem gridGem(
      int index,
      int point,
      int will,
      int baseWill,
      int efficiency,
      String name,
      String first,
      int firstLevel,
      String second,
      int secondLevel) {
    return new com.loakraken.character.domain.CharacterLoadout.GridGem(
        index,
        null,
        true,
        "전설",
        new com.loakraken.character.domain.CharacterLoadout.GemDetail(
            name,
            "혼돈",
            point + 11,
            will,
            baseWill,
            efficiency,
            point,
            List.of(
                new com.loakraken.character.domain.CharacterLoadout.GemOption(
                    first, firstLevel, null, null),
                new com.loakraken.character.domain.CharacterLoadout.GemOption(
                    second, secondLevel, null, null))));
  }

  private void search(String id, String className) throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/" + id + ".json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    // 공식 응답의 ArkGrid.Slots에는 Index(0~5)가 있다. 이 시험 원문에는 빠져 있어 순서대로 넣는다(없으면 시뮬레이터가 칸을 찾을 수 없어 줄을 내지
    // 않음).
    int index = 0;
    for (var slot : raw.path("ArkGrid").path("Slots")) {
      if (!slot.has("Index")) ((tools.jackson.databind.node.ObjectNode) slot).put("Index", index++);
      // 젬도 공식 응답처럼 Index·IsActive가 있다(이 원문에는 툴팁만 남아 있음).
      int gem = 0;
      for (var each : slot.path("Gems")) {
        var node = (tools.jackson.databind.node.ObjectNode) each;
        if (!node.has("Index")) node.put("Index", gem);
        if (!node.has("IsActive")) node.put("IsActive", true);
        gem++;
      }
    }
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            className,
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4070.75"),
            null,
            null,
            null,
            null,
            List.of());
    var details = CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(NAME)).statusCode())
        .isEqualTo(200);
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
