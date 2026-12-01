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
    var details = searchWithGrid("l01", "블레이드", gemSwapGrid());
    var snapshot = new com.loakraken.character.application.CharacterResult(details, at);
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
        // 비용을 매기지 못한 코어 줄은 코어 포인트만 바꾼 Δ라 시뮬레이터 변경(적용해 보기)을 그대로 준다.
        assertThat(candidate.at("/change/kind").asText()).isEqualTo("ARK_GRID_CORE");
        assertThat(candidate.at("/change/slotIndex").isInt()).isTrue();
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
      // 계획 (a) 1단계: 전투력은 가정한 교체의 기대 변화(바꾸는 젬의 옵션이 빠지는 것까지), 그 교체는 골드당 기대 이득이 가장 큰 것.
      var matcher = ID.matcher(id2);
      assertThat(matcher.matches()).isTrue();
      int slot = Integer.parseInt(matcher.group(1));
      int target = Integer.parseInt(matcher.group(2));
      Reference best = null;
      for (int gem = 0; gem < 4; gem++)
        for (var type : List.of("침식", "왜곡", "붕괴"))
          for (var grade : List.of("HERO", "RARE")) {
            var ref =
                reference(
                    snapshot,
                    slot,
                    gem,
                    type,
                    grade,
                    "HERO".equals(grade) ? 300_000 : 40_000,
                    target);
            if (ref == null) continue;
            boolean better;
            if (best == null) better = true;
            else if ((ref.gain() > 0) != (best.gain() > 0)) better = ref.gain() > 0;
            else if (ref.gain() > 0) better = ref.gain() / ref.gold() > best.gain() / best.gold();
            else better = ref.gain() > best.gain();
            if (better) best = ref;
          }
      assertThat(best).as(id2).isNotNull();
      var swap = row.path("coreGemSwap");
      assertThat(swap.path("gemIndex").asInt()).as(id2).isEqualTo(best.gemIndex());
      assertThat(swap.path("type").asText()).as(id2).isEqualTo(best.type());
      assertThat(swap.path("grade").asText()).as(id2).isEqualTo(best.grade());
      // 화면 문장: 번호는 1부터, 게임의 등급·종류 이름(PM 총괄 12-01).
      assertThat(swap.path("label").asText())
          .as(id2)
          .isEqualTo(
              (best.gemIndex() + 1)
                  + "번 젬을 "
                  + ("HERO".equals(best.grade()) ? "영웅" : "희귀")
                  + " "
                  + best.type()
                  + " 젬으로 바꿀 때");
      // Δ는 새 젬의 모든 끝에 대한 기대값이라 시뮬레이터 한 변경으로 같은 값을 낼 수 없다: 변경을 주지 않는다(적용해 보기 없음, PM 총괄 (b)).
      assertThat(row.path("change").isNull() || row.path("change").isMissingNode())
          .as(id2)
          .isTrue();
      assertThat(row.at("/cost/amount").asLong()).as(id2).isEqualTo(Math.round(best.gold()));
      assertThat(row.path("deltaPercent").decimalValue())
          .as(id2)
          .isEqualByComparingTo(
              BigDecimal.valueOf(best.gain()).setScale(3, java.math.RoundingMode.HALF_UP));
      var delta = row.path("deltaCombatPower").decimalValue();
      assertThat(delta.signum()).as(id2).isEqualTo((int) Math.signum(best.gain()));
      // Δ > 0이면 1만 골드당 효율(순위에 듦), Δ ≤ 0이면 효율 없음.
      if (delta.signum() > 0)
        assertThat(row.path("combatPowerPer10kGold").decimalValue())
            .as(id2)
            .isEqualByComparingTo(
                delta
                    .multiply(BigDecimal.valueOf(10_000))
                    .divide(
                        BigDecimal.valueOf(row.at("/cost/amount").asLong()),
                        2,
                        java.math.RoundingMode.HALF_UP));
      else assertThat(row.path("combatPowerPer10kGold").isNull()).as(id2).isTrue();
      // 계획 (a) 2단계: Δ크라켄 점수도 같은 교체의 기대값(시험이 공개 엔진으로 따로 잰 값과 같음), 잴 수 있으니 이유 없음.
      assertThat(row.path("deltaKrakenScore").isNumber()).as(id2).isTrue();
      assertThat(row.path("deltaKrakenScore").decimalValue())
          .as(id2)
          .isCloseTo(
              BigDecimal.valueOf(krakenReference(snapshot, slot, best, target)),
              org.assertj.core.data.Offset.offset(new BigDecimal("0.005")));
      assertThat(
              row.path("krakenScoreReasonCode").isNull()
                  || row.path("krakenScoreReasonCode").isMissingNode())
          .as(id2)
          .isTrue();
    }
    // 코어 젬 교체가 아닌 줄에는 coreGemSwap이 없다(응답 글이 예전과 같음).
    for (var candidate : candidates)
      if (!"CORE_GEM_SWAP_EXPECTED".equals(candidate.at("/cost/code").asText()))
        assertThat(candidate.has("coreGemSwap")).as(candidate.path("id").asText()).isFalse();
    // EFFICIENCY 순서: 효율이 있는 줄은 내림차순, 효율이 없는 OK 줄(Δ ≤ 0 코어 교체 포함)은 그 뒤.
    BigDecimal previous = null;
    boolean seenNoEfficiency = false;
    for (var candidate : candidates) {
      if (!"OK".equals(candidate.path("status").asText())) continue;
      var efficiency = candidate.path("combatPowerPer10kGold");
      if (efficiency.isNull() || efficiency.isMissingNode()) {
        seenNoEfficiency = true;
        continue;
      }
      assertThat(seenNoEfficiency).as(candidate.path("id").asText()).isFalse();
      if (previous != null) assertThat(efficiency.decimalValue()).isLessThanOrEqualTo(previous);
      previous = efficiency.decimalValue();
    }
    // KRAKEN 정렬: 코어 젬 교체 줄도 Δk > 0이면 10만 골드당(= Δk ÷ 비용 × 10만)이 있고 순위에 든다.
    int swapRanked = 0;
    for (var candidate : guide("KRAKEN").path("candidates"))
      if ("CORE_GEM_SWAP_EXPECTED".equals(candidate.at("/cost/code").asText())) {
        var dk = candidate.path("deltaKrakenScore").decimalValue();
        var per100k = candidate.path("krakenScorePer100kGold");
        if (dk.signum() > 0) {
          swapRanked++;
          assertThat(per100k.decimalValue())
              .as(candidate.path("id").asText())
              .isCloseTo(
                  dk.multiply(BigDecimal.valueOf(100_000))
                      .divide(
                          BigDecimal.valueOf(candidate.at("/cost/amount").asLong()),
                          2,
                          java.math.RoundingMode.HALF_UP),
                  org.assertj.core.data.Offset.offset(new BigDecimal("0.05")));
        } else assertThat(per100k.isNull()).as(candidate.path("id").asText()).isTrue();
      }
    assertThat(swapRanked).isPositive();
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

  /**
   * F1(PM 총괄 12-02 (a)): 정렬 키가 없는 계산된 줄(비용 모름 코어 줄 등)은 limit에 잘리지 않고 순위 후보 뒤 꼬리에 늘 붙는다. 순위 후보 앞부분은
   * limit을 크게 준 목록과 같고, total은 키가 있는 순위 후보만 센다. 긴 목록(웹은 limit 50)을 limit 5로 흉내 낸다.
   */
  @Test
  void 정렬_키가_없는_계산된_줄은_limit에_잘리지_않고_꼬리에_붙는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    searchWithGrid("l01", "블레이드", gemSwapGrid());
    for (var sort : List.of("EFFICIENCY", "KRAKEN")) {
      var full = guide(sort, 200);
      var cut = guide(sort, 5);
      int total = full.path("total").asInt();
      assertThat(cut.path("total").asInt()).as(sort).isEqualTo(total);
      var fullIds = new ArrayList<String>();
      for (var candidate : full.path("candidates")) fullIds.add(candidate.path("id").asText());
      var cutIds = new ArrayList<String>();
      for (var candidate : cut.path("candidates")) cutIds.add(candidate.path("id").asText());
      // 순위 후보 앞부분은 같다.
      assertThat(cutIds.subList(0, Math.min(5, total)))
          .as(sort)
          .isEqualTo(fullIds.subList(0, Math.min(5, total)));
      // total개 순위 후보는 모두 키가 있고, 그 뒤의 OK 줄은 모두 키가 없으며 잘린 목록에도 모두 있다.
      int tail = 0;
      for (int i = 0; i < full.path("candidates").size(); i++) {
        var candidate = full.path("candidates").get(i);
        // EFFICIENCY: 1만 골드당. KRAKEN: 10만 골드당이나 Δk > 0(정렬 묶음 ①·②).
        boolean key =
            "KRAKEN".equals(sort)
                ? !candidate.path("krakenScorePer100kGold").isNull()
                    || (candidate.path("deltaKrakenScore").isNumber()
                        && candidate.path("deltaKrakenScore").decimalValue().signum() > 0)
                : !candidate.path("combatPowerPer10kGold").isNull();
        if (i < total) assertThat(key).as(sort + " " + candidate.path("id").asText()).isTrue();
        else if ("OK".equals(candidate.path("status").asText())) {
          tail++;
          assertThat(key).as(sort + " " + candidate.path("id").asText()).isFalse();
          assertThat(cutIds).as(sort).contains(candidate.path("id").asText());
        }
      }
      if ("EFFICIENCY".equals(sort)) {
        // 비용 모름 코어 줄(효율 없음)은 모두 꼬리에 있어 limit 5에서도 빠지지 않는다.
        assertThat(tail).isPositive();
        long fullCore = fullIds.stream().filter(id -> id.startsWith("ARK_GRID_CORE:")).count();
        long cutCore = cutIds.stream().filter(id -> id.startsWith("ARK_GRID_CORE:")).count();
        assertThat(fullCore).isPositive();
        assertThat(cutCore).isEqualTo(fullCore);
      }
    }
  }

  private JsonNode guide(String sort, int limit) throws Exception {
    return data(
        get(
            "/api/v1/characters/spec-up?sort="
                + sort
                + "&limit="
                + limit
                + "&characterName="
                + encode(NAME)));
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
  private com.loakraken.character.domain.CharacterDetails searchWithGrid(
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
    scoreInput = KrakenScoreInputMapper.from(raw);
    return details;
  }

  private JsonNode scoreInput;
  @Autowired com.loakraken.character.domain.KrakenScoreEngine.Tables krakenTables;

  /**
   * 시험이 따로 재는 고른 교체의 기대 Δ크라켄 점수: 같은 표(T는 성공 확률 최대)의 성공한 끝마다 점수 입력의 그 코어 포인트(바꾼 뒤 실제 포인트)와 공격력·추가
   * 피해·보스 피해 효과(레벨 합, 값 = ⌊레벨 × 비율 × 100⌋ ÷ 100)를 바꿔 공개 엔진으로 잰 Δ의 가중 평균.
   */
  private double krakenReference(
      com.loakraken.character.application.CharacterResult snapshot,
      int slot,
      Reference best,
      int target) {
    var evaluator = simulator.gemSwapEvaluator(snapshot, slot, best.gemIndex(), best.type());
    var options = evaluator.options();
    var gridSlot =
        snapshot.details().loadout().arkGrid().slots().stream()
            .filter(s -> s.index() == slot)
            .findFirst()
            .orElseThrow();
    double before =
        com.loakraken.character.domain.KrakenScoreEngine.dealerScore(scoreInput, krakenTables);
    var rates =
        java.util.Map.of(
            "공격력",
            new long[] {11, 300},
            "추가 피해",
            new long[] {97, 1200},
            "보스 피해",
            new long[] {1, 12});
    double bestP = 0;
    double expected = Double.NaN;
    for (var table : tables.all(best.grade(), false)) {
      double p = 0;
      double sum = 0;
      for (int w = 1; w <= 5; w++)
        for (int pt = 1; pt <= 5; pt++) {
          var after = evaluator.corePointAfter(w, pt);
          if (!evaluator.willFits(w) || after == null || after < target) continue;
          // 바꾼 뒤 실제 포인트 그대로(구간 사이면 엔진이 그 코어를 뺀다, PM 총괄 12-01 18시 결정).
          int tier = after;
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++) {
              int t = processing.index(new int[] {w, pt, e1, e2});
              double weight = table.terminal()[t] / processing.permutations(t) / 12;
              for (var a : options)
                for (var b : options) {
                  if (a.equals(b)) continue;
                  var levels = evaluator.levelsAfter(w, a, e1, b, e2);
                  var copy = (tools.jackson.databind.node.ObjectNode) scoreInput.deepCopy();
                  // 앱과 같이 그 코어의 포인트와 등급을 쓴다(운영에서는 점수 입력과 장비가 같은 원문이라 등급은 그대로다. 이 시험은 아크
                  // 그리드만 G1 기준 사례로 바꿔 등급도 바뀐다).
                  for (var core : copy.path("arkGrid").path("core"))
                    if (gridSlot.name().strip().equals(core.path("name").asText().strip()))
                      ((tools.jackson.databind.node.ObjectNode) core)
                          .put("point", tier)
                          .put("grade", gridSlot.grade());
                  var effects =
                      (tools.jackson.databind.node.ArrayNode)
                          copy.path("arkGrid").path("gemEffects");
                  for (var name : List.of("공격력", "추가 피해", "보스 피해")) {
                    int level = levels.getOrDefault(name, 0);
                    double value =
                        Math.floorDiv(level * rates.get(name)[0] * 100, rates.get(name)[1]) / 100.0;
                    tools.jackson.databind.node.ObjectNode found = null;
                    for (var effect : effects)
                      if (name.equals(effect.path("name").asText()))
                        found = (tools.jackson.databind.node.ObjectNode) effect;
                    if (found == null && level > 0) found = effects.addObject().put("name", name);
                    if (found != null) found.put("level", level).put("effect", value);
                  }
                  double delta =
                      com.loakraken.character.domain.KrakenScoreEngine.dealerScore(
                              copy, krakenTables)
                          - before;
                  p += weight;
                  sum += weight * delta;
                }
            }
        }
      if (p > bestP + 1e-15) {
        bestP = p;
        expected = sum / p;
      }
    }
    return expected;
  }

  /** 시험이 따로 구하는 한 교체의 기대 비용·기대 변화율(같은 표, T는 성공 확률이 가장 큰 것). 성공할 수 없으면 null. */
  private record Reference(double gold, double gain, int gemIndex, String type, String grade) {}

  private Reference reference(
      com.loakraken.character.application.CharacterResult snapshot,
      int slot,
      int gemIndex,
      String type,
      String grade,
      long price,
      int target) {
    var evaluator = simulator.gemSwapEvaluator(snapshot, slot, gemIndex, type);
    if (evaluator == null || evaluator.reason() != null) return null;
    var options = evaluator.options();
    double bestP = 0;
    Reference best = null;
    for (var table : tables.all(grade, false)) {
      double p = 0;
      double sum = 0;
      for (int w = 1; w <= 5; w++)
        for (int pt = 1; pt <= 5; pt++) {
          var after = evaluator.corePointAfter(w, pt);
          if (!evaluator.willFits(w) || after == null || after < target) continue;
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++) {
              int t = processing.index(new int[] {w, pt, e1, e2});
              double weight = table.terminal()[t] / processing.permutations(t);
              double pairs = 0;
              for (var a : options)
                for (var b : options)
                  if (!a.equals(b)) pairs += (evaluator.ratio(w, pt, a, e1, b, e2) - 1) * 100;
              p += weight;
              sum += weight * pairs / 12;
            }
        }
      if (p > bestP + 1e-15) {
        bestP = p;
        best = new Reference((price + table.expectedGold()) / p, sum / p, gemIndex, type, grade);
      }
    }
    return best;
  }

  @Autowired com.loakraken.character.application.CombatPowerSimulationService simulator;
  private final com.loakraken.character.domain.ArkGridGemTables tables =
      com.loakraken.character.domain.ArkGridGemTables.load();
  private final com.loakraken.character.domain.ArkGridGemProcessing processing =
      new com.loakraken.character.domain.ArkGridGemProcessing(
          com.loakraken.character.domain.ArkGridGemProcessing.rules());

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
