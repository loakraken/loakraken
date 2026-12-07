package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterLoadout.EffectGrade;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketAuctionService.GemCell;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.MarketPrice;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스펙업 가이드 1차판(#315): 캐릭터 캐시 + 시세 캐시만 쓰고(공식 호출 없음), 후보마다 시뮬레이터 변화 하나로 Δ전투력, 보석 비용(다음 레벨 구매가 − 지금 보석
 * 최저가), 1만 골드당 전투력. 계산할 수 없는 후보는 reasonCode·reason과 함께 남긴다. 표본: 정상(UNSUPPORTED 섞임)·시세 PENDING·캐시
 * 없음.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spec-up.enabled=true")
class SpecUpIntegrationTest {
  private static final String SERVER = "스펙서버";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired com.loakraken.market.application.MarketCache marketCache;
  @Autowired com.loakraken.refining.application.RefiningPlanService plans;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  com.loakraken.character.application.CombatPowerSimulationService simulator;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("character:v*스펙*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
    redis.delete("market:v1:refining-materials");
    var goals = redis.keys("spec-up:v3:goal:*");
    if (goals != null && !goals.isEmpty()) redis.delete(goals);
  }

  @Test
  void 후보마다_Δ전투력과_비용과_효율을_주고_계산할_수_없는_후보는_이유와_함께_남긴다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙캐시");
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙캐시"));
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up.json", response.body());
    SiteNames.assertAbsent(response.body());
    var data = mapper.readTree(response.body()).path("data");
    assertThat(data.path("ruleVersion").asText()).isEqualTo("spec-up-v3");
    assertThat(data.path("simulatorRuleVersion").asText()).isEqualTo("combat-power-sim-v8");
    assertThat(data.path("combatPower").decimalValue()).isEqualByComparingTo("3000.00");
    assertThat(data.path("sort").asText()).isEqualTo("EFFICIENCY");
    // 추천 순서 KRAKEN 스위치(spec-up.support-order.enabled)가 꺼져 있으면 false.
    assertThat(data.path("supportOrderAvailable").asBoolean(true)).isFalse();
    // 보석은 단계별 후보(8→9, 8→10)가 각각 나오고, 빈 칸 10개는 가장 앞 빈 칸(1번) 하나로 6~10레벨, 무기 품질(90 → 100)도 계산한다.
    // 아크 그리드 코어(유물 질서의 해 17P)는 다음 구간 18·19·20P 줄이 전투력을 내고 비용은 미확정(PM 총괄 12-01).
    // total은 정렬 키(효율)가 있는 순위 후보만(F1, PM 총괄 12-02): 보석 7줄. 품질·코어 셋(비용 모름)은 순위 뒤 꼬리에 늘 붙는다(종류 순).
    assertThat(data.path("total").asInt()).isEqualTo(7);
    var candidates = data.path("candidates");
    // 효율 순: 빈 칸 6·7·8·9·10레벨(24.68·24.56·4.93·2.23·0.83) → 보석 8→9(0.39) → 8→10(0.18) → 품질(비용 모름).
    assertThat(
            java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> candidates.get(i).path("id").asText())
                .toList())
        .containsExactly(
            "GEM_LEVEL:1:6",
            "GEM_LEVEL:1:7",
            "GEM_LEVEL:1:8",
            "GEM_LEVEL:1:9",
            "GEM_LEVEL:1:10",
            "GEM_LEVEL:0:9",
            "GEM_LEVEL:0:10",
            "EQUIPMENT_QUALITY:0:100");
    // 빈 칸 10레벨: 3000 × 1.0704 × (1 + 4.50%)/(1 + 3.30%) = 3248.50. 비용은 10레벨 겁화 즉시 구매 최저가 그대로.
    var empty10 = find(candidates, "GEM_LEVEL:1:10");
    assertThat(empty10.path("kind").asText()).isEqualTo("GEM_LEVEL");
    assertThat(empty10.path("emptySlot").asBoolean()).isTrue();
    assertThat(empty10.path("target").asText()).isEqualTo("빈 보석 칸 10개");
    assertThat(empty10.path("from").asText()).isEqualTo("빈 칸");
    assertThat(empty10.path("to").asText()).isEqualTo("10레벨 겁화");
    assertThat(empty10.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("248.50");
    assertThat(empty10.at("/cost/code").asText()).isEqualTo("GEM_BUY");
    assertThat(empty10.at("/cost/amount").asLong()).isEqualTo(3_000_000);
    assertThat(empty10.path("baseAttackPctFrom").decimalValue()).isEqualByComparingTo("0");
    assertThat(empty10.path("baseAttackPctTo").decimalValue()).isEqualByComparingTo("1.20");
    assertThat(empty10.at("/change/slot").asInt()).isEqualTo(1);
    assertThat(find(candidates, "GEM_LEVEL:1:6").path("deltaCombatPower").decimalValue())
        .isEqualByComparingTo("148.05");
    // 빈 칸은 1~5레벨 후보를 내지 않고, 다른 빈 칸(2번~)을 반복하지 않는다.
    for (var candidate : candidates)
      assertThat(candidate.path("id").asText()).isNotIn("GEM_LEVEL:1:5", "GEM_LEVEL:2:6");
    // 보석 8 → 9: 3000 × (1.0640/1.0576) × (1 + 3.50%)/(1 + 3.30%) = 3024.00.
    var gem = find(candidates, "GEM_LEVEL:0:9");
    assertThat(gem.path("id").asText()).isEqualTo("GEM_LEVEL:0:9");
    assertThat(gem.path("kind").asText()).isEqualTo("GEM_LEVEL");
    assertThat(gem.path("target").asText()).isEqualTo("테스트 스킬 · 8레벨 겁화");
    assertThat(gem.path("skillName").asText()).isEqualTo("테스트 스킬");
    assertThat(gem.path("from").asText()).isEqualTo("8레벨");
    assertThat(gem.path("to").asText()).isEqualTo("9레벨");
    assertThat(gem.path("status").asText()).isEqualTo("OK");
    assertThat(gem.path("emptySlot").asBoolean()).isFalse();
    assertThat(gem.path("baseAttackPctFrom").decimalValue()).isEqualByComparingTo("0.80");
    assertThat(gem.path("baseAttackPctTo").decimalValue()).isEqualByComparingTo("1.00");
    assertThat(gem.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("24.00");
    assertThat(gem.path("deltaPercent").decimalValue()).isEqualByComparingTo("0.800");
    // 비용: 9레벨 1,000,000 − 8레벨 400,000 = 600,000(수수료는 빼지 않음). 효율 = 24.00 × 10000 / 600000 =
    // 0.39.
    // 10000 / 615000 = 0.39.
    assertThat(gem.at("/cost/status").asText()).isEqualTo("OK");
    assertThat(gem.at("/cost/code").asText()).isEqualTo("GEM_UPGRADE");
    assertThat(gem.at("/cost/amount").asLong()).isEqualTo(600_000);
    assertThat(gem.path("combatPowerPer10kGold").decimalValue()).isEqualByComparingTo("0.40");
    assertThat(gem.at("/change/kind").asText()).isEqualTo("GEM_LEVEL");
    assertThat(gem.at("/change/slot").asInt()).isZero();
    assertThat(gem.at("/change/level").asInt()).isEqualTo(9);
    // 8 → 10: 시뮬레이터 표본과 같은 48.07, 비용 3,000,000 − 400,000 = 2,600,000, 효율 0.18(효율 순이라 8 → 9 뒤).
    var gem10 = find(candidates, "GEM_LEVEL:0:10");
    assertThat(gem10.path("id").asText()).isEqualTo("GEM_LEVEL:0:10");
    assertThat(gem10.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("48.07");
    assertThat(gem10.at("/cost/amount").asLong()).isEqualTo(2_600_000);
    assertThat(gem10.at("/cost/unit").asText()).isEqualTo("GOLD");
    assertThat(gem10.path("combatPowerPer10kGold").decimalValue()).isEqualByComparingTo("0.18");
    assertThat(gem10.path("suggestedTo").isNull()).isTrue();
    // 무기 품질 90 → 100: 3000 × (1 + 30%)/(1 + 26.2%) = 3090.33. 비용 근거가 없어 UNKNOWN이고 효율이 없어 보석 뒤.
    var quality = find(candidates, "EQUIPMENT_QUALITY:0:100");
    assertThat(quality.path("emptySlot").isNull()).isTrue();
    assertThat(quality.path("baseAttackPctTo").isNull()).isTrue();
    assertThat(quality.path("id").asText()).isEqualTo("EQUIPMENT_QUALITY:0:100");
    assertThat(quality.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("90.33");
    assertThat(quality.at("/cost/status").asText()).isEqualTo("UNKNOWN");
    assertThat(quality.at("/cost/code").asText()).isEqualTo("QUALITY_COST_UNCONFIRMED");
    assertThat(quality.path("combatPowerPer10kGold").isNull()).isTrue();
    // 코어 줄은 비용 모름이라 품질 뒤에 Δ 큰 순(20 → 19 → 18P)이고 효율이 없다.
    assertThat(
            java.util.stream.IntStream.range(8, 11)
                .mapToObj(i -> candidates.get(i).path("id").asText())
                .toList())
        .containsExactly("ARK_GRID_CORE:0:20", "ARK_GRID_CORE:0:19", "ARK_GRID_CORE:0:18");
    for (int i = 8; i < 11; i++) {
      assertThat(candidates.get(i).at("/cost/code").asText()).isEqualTo("CORE_COST_UNCONFIRMED");
      assertThat(candidates.get(i).path("combatPowerPer10kGold").isNull()).isTrue();
    }
    // 나머지는 UNSUPPORTED이고, 같은 코드는 같은 문장이다.
    var codes = new ArrayList<String>();
    for (int i = 11; i < candidates.size(); i++) {
      var candidate = candidates.get(i);
      assertThat(candidate.path("status").asText()).isEqualTo("UNSUPPORTED");
      assertThat(candidate.path("deltaCombatPower").isNull()).isTrue();
      assertThat(candidate.path("cost").isNull()).isTrue();
      assertThat(candidate.path("reasonCode").asText()).isNotBlank();
      codes.add(candidate.path("id").asText() + "=" + candidate.path("reasonCode").asText());
    }
    assertThat(codes)
        .contains(
            "EQUIPMENT_REFINE:0:21=MODEL_UNCONFIRMED",
            "BRACELET_EFFECT=MODEL_UNCONFIRMED",
            "POLISH=MODEL_UNCONFIRMED",
            "ARK_PASSIVE_POINT=NO_COST_SOURCE",
            "KARMA_LEVEL=MODEL_UNCONFIRMED",
            "ABILITY_STONE=MODEL_UNCONFIRMED");
    var refine = find(candidates, "EQUIPMENT_REFINE:0:21");
    var bracelet = find(candidates, "BRACELET_EFFECT");
    assertThat(refine.path("reason").asText()).isEqualTo(bracelet.path("reason").asText());
    assertThat(refine.at("/change/refine").asInt()).isEqualTo(21);
    assertThat(bracelet.path("change").isNull()).isTrue();
    // 아크 패시브 포인트 줄(깨달음·도약을 읽지 못함 → 줄을 둔다): 계산식이 확인 중이라는 말 대신 공식 비용이 없다는 이유(PM 총괄 12-08 (b)).
    var passive = find(candidates, "ARK_PASSIVE_POINT");
    assertThat(passive.path("reason").asText())
        .isEqualTo("포인트를 얻는 비용을 공식 자료에서 찾을 수 없어 목록에는 전투력과 효율을 넣지 않았어요. 전투력 변화는 시뮬레이터에서 볼 수 있어요.");
    assertThat(passive.path("change").isNull()).isTrue();
    assertThat(passive.path("combatPowerPer10kGold").isNull()).isTrue();
    // 공식 호출은 처음 검색 한 번뿐이다.
    verify(detailsPort, times(1)).fetch(anyString());
  }

  @Test
  void 아크_패시브_포인트가_모두_최대면_그_줄이_없고_하나라도_낮으면_비용_없음_이유로_남는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    // 진화 140·도약 70에 깨달음 101(요청 최대)과 100(전투력에 세는 상한): 더 얻어 전투력이 오를 포인트가 없어 줄이 없다.
    for (var name : List.of("스펙포인트깨101", "스펙포인트깨100")) {
      search(name);
      var ids = new ArrayList<String>();
      for (var candidate :
          mapper
              .readTree(get("/api/v1/characters/spec-up?characterName=" + encode(name)).body())
              .at("/data/candidates")) ids.add(candidate.path("id").asText());
      assertThat(ids).as(name).isNotEmpty().doesNotContain("ARK_PASSIVE_POINT");
    }
    // 깨달음 99: 상한보다 낮아 줄이 남고, 이유는 NO_COST_SOURCE다.
    search("스펙포인트깨99");
    var below =
        find(
            mapper
                .readTree(
                    get("/api/v1/characters/spec-up?characterName=" + encode("스펙포인트깨99")).body())
                .at("/data/candidates"),
            "ARK_PASSIVE_POINT");
    assertThat(below.path("status").asText()).isEqualTo("UNSUPPORTED");
    assertThat(below.path("reasonCode").asText()).isEqualTo("NO_COST_SOURCE");
    assertThat(below.path("deltaCombatPower").isNull()).isTrue();
  }

  @Test
  void 유물_각인_한_레벨_비용은_각인서_5권이고_시세가_없으면_PENDING이다() throws Exception {
    // L30: 비용 = 5권 × 유물 각인서 즉시 구매 최저가(예열 캐시). 원한 3 → 4 = 3000 × 1.24/1.2325 = 3018.26.
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    redis.delete("market:v1:relic-books");
    search("스펙각인");
    var pending =
        find(
            mapper
                .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙각인")).body())
                .at("/data/candidates"),
            "ENGRAVING_LEVEL:원한:4");
    assertThat(pending.path("status").asText()).isEqualTo("OK");
    assertThat(pending.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("18.26");
    assertThat(pending.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(pending.at("/cost/code").asText()).isEqualTo("PRICE_PENDING");
    assertThat(pending.at("/cost/basis").asText()).contains("각인서 시세");
    // 공식 각인 응답에는 아이콘이 없다. 각인서 시세 캐시가 없으면 아이콘도 없다(따로 공식 호출 안 함).
    assertThat(pending.path("icon").isNull()).isTrue();

    marketCache.saveRelicBooks(
        new RelicBookScan(
            Instant.now(),
            1,
            List.of(
                new MarketPrice(
                    1,
                    "유물 원한 각인서",
                    "유물",
                    "https://cdn.example/use_9_25.png",
                    1,
                    null,
                    null,
                    null,
                    new BigDecimal("12000")))),
        Duration.ofMinutes(5));
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙각인"));
    var engraving =
        find(mapper.readTree(response.body()).at("/data/candidates"), "ENGRAVING_LEVEL:원한:4");
    assertThat(engraving.at("/cost/status").asText()).isEqualTo("OK");
    assertThat(engraving.at("/cost/code").asText()).isEqualTo("ENGRAVING_BOOK_BUY");
    assertThat(engraving.at("/cost/amount").asLong()).isEqualTo(60_000);
    // 같은 이름 유물 각인서의 공식 아이콘.
    assertThat(engraving.path("icon").asText()).isEqualTo("https://cdn.example/use_9_25.png");
    // 18.26 × 10000 / 60000 = 3.04
    assertThat(engraving.path("combatPowerPer10kGold").decimalValue()).isEqualByComparingTo("3.04");
    assertThat(mapper.readTree(response.body()).at("/data/pricesAt").isNull()).isFalse();
    // 추천 순서(목표 경로)의 각인 단계도 같은 각인서 아이콘이다(사용자 제보 11-08: 경로만 null이었다).
    var path =
        mapper
            .readTree(get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙각인")).body())
            .path("data");
    // 연마·카르마 경로 스위치가 꺼져 있으면(운영 기본) 답은 둘을 보지 않았다고 알린다(false, 빠지지 않음).
    for (var field : List.of("polishStepsConsidered", "karmaStepsConsidered")) {
      assertThat(path.path(field).isBoolean()).as(field).isTrue();
      assertThat(path.path(field).asBoolean()).as(field).isFalse();
    }
    var engravingSteps = new java.util.ArrayList<JsonNode>();
    for (var group : List.of(path.path("steps"), path.path("unpriced")))
      for (var step : group)
        if (step.path("candidateId").asText().startsWith("ENGRAVING_LEVEL:"))
          engravingSteps.add(step);
    assertThat(engravingSteps).isNotEmpty();
    for (var step : engravingSteps)
      assertThat(step.path("icon").asText())
          .as(step.path("candidateId").asText())
          .isEqualTo("https://cdn.example/use_9_25.png");
    redis.delete("market:v1:relic-books");
  }

  @Test
  void 재련_후보가_계산되면_시세_칸이_차도_비어도_500이_아니다() throws Exception {
    // P0 10-12(B8): 재련 모델이 OK를 내는 캐릭터에서 재련 후보 비용이 null이라 cost.amount()에서 NPE(500)가 났다.
    // 재련 후보만 시뮬레이터가 OK(Δ+12.34)를 내게 하고, 보석 시세 칸이 찬 상태·빈 상태를 모두 본다.
    stubRefineOk();
    search("스펙재련");
    for (boolean ready : new boolean[] {true, false}) {
      when(auctions.cachedGems()).thenReturn(gemCells(ready));
      var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙재련"));
      assertThat(response.statusCode()).as("시세 칸 " + ready).isEqualTo(200);
      var refine =
          find(mapper.readTree(response.body()).at("/data/candidates"), "EQUIPMENT_REFINE:0:21");
      assertThat(refine.path("status").asText()).isEqualTo("OK");
      assertThat(refine.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("12.34");
      assertThat(refine.at("/cost/status").asText()).isEqualTo("UNKNOWN");
      assertThat(refine.at("/cost/code").asText()).isEqualTo("REFINE_COST_UNCONFIRMED");
      assertThat(refine.path("combatPowerPer10kGold").isNull()).isTrue();
    }
    org.mockito.Mockito.reset(simulator);
  }

  @Test
  void 업화_무기_재련_후보는_재련_계획_기대_소모와_재료_시세로_비용을_준다() throws Exception {
    stubRefineOk();
    // L30 후속: +20 업화 무기 → +21. 숨결 없음과 최대 사용 중 기대 비용이 작은 쪽(재료 1개 즉시 구매 최저가 × 기대 수량 + 기대 골드).
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙업화");
    // 시세 예열 전이면 PENDING이다.
    var pending =
        find(
            mapper
                .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙업화")).body())
                .at("/data/candidates"),
            "EQUIPMENT_REFINE:0:21");
    assertThat(pending.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(pending.at("/cost/code").asText()).isEqualTo("PRICE_PENDING");

    var observedAt = Instant.parse("2026-10-12T02:00:00Z");
    marketCache.saveRefiningMaterials(
        new com.loakraken.market.application.RefiningMaterialScan(
            observedAt,
            List.of(
                material(1, "운명의 파괴석", 100, "152"),
                material(2, "운명의 돌파석", 1, "4"),
                material(3, "아비도스 융화 재료", 1, "210"),
                material(4, "운명의 파편 주머니(소)", 1, "87"),
                material(5, "운명의 파편 주머니(대)", 1, "219"),
                material(6, "용암의 숨결", 1, "459"))),
        java.time.Duration.ofMinutes(5));
    var units =
        java.util.Map.of(
            "운명의 파괴석", new BigDecimal("1.52"),
            "운명의 돌파석", new BigDecimal("4"),
            "아비도스 융화 재료", new BigDecimal("210"),
            // 파편은 주머니 가운데 1개당 가장 싼 값: (대) 219 ÷ 3000 = 0.073 < (소) 87 ÷ 1000.
            "운명의 파편", new BigDecimal("0.073"),
            "용암의 숨결", new BigDecimal("459"));
    long expected = refineExpected(units, 20, 21);
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙업화"));
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-refine-cost.json", response.body());
    var data = mapper.readTree(response.body()).path("data");
    var refine = find(data.path("candidates"), "EQUIPMENT_REFINE:0:21");
    assertThat(refine.at("/cost/status").asText()).isEqualTo("OK");
    assertThat(refine.at("/cost/code").asText()).isEqualTo("REFINE_EXPECTED");
    assertThat(refine.at("/cost/amount").asLong()).isCloseTo(expected, within(1L));
    assertThat(expected).isPositive();
    // 가장 이른 시세 관측 시각이 보석 표 시각보다 이르면 그 시각이다.
    assertThat(Instant.parse(data.path("pricesAt").asText())).isBeforeOrEqualTo(observedAt);
    SiteNames.assertAbsent(response.body());
    // #585: 다음 단계부터 재련 계획 최대 단계까지 줄마다 따로, 비용은 한 번의 계획(지금 → 목표) 누적.
    int max =
        plans
            .rules()
            .track(
                com.loakraken.refining.domain.RefiningRules.Grade.UPHWA,
                com.loakraken.refining.domain.RefiningRules.EquipmentType.WEAPON)
            .maxTargetStage();
    assertThat(max).isGreaterThan(21);
    long previous = 0;
    for (int target = 21; target <= Math.min(25, max); target++) {
      var row = find(data.path("candidates"), "EQUIPMENT_REFINE:0:" + target);
      assertThat(row.path("from").asText()).isEqualTo("+20");
      assertThat(row.path("to").asText()).isEqualTo("+" + target);
      assertThat(row.at("/change/refine").asInt()).isEqualTo(target);
      long cost = refineExpected(units, 20, target);
      assertThat(row.at("/cost/amount").asLong()).as("+" + target).isCloseTo(cost, within(1L));
      assertThat(cost).isGreaterThan(previous);
      previous = cost;
    }
    // 줄 상세도 같은 범위·같은 금액(내역 합 = 목록 비용), 기대 시도는 단계마다의 합.
    var detail = mapper.readTree(detail("EQUIPMENT_REFINE:0:23", "스펙업화").body()).path("data");
    assertThat(detail.at("/refine/fromStage").asInt()).isEqualTo(20);
    assertThat(detail.at("/refine/toStage").asInt()).isEqualTo(23);
    assertThat(detail.at("/candidate/cost/amount").asLong())
        .isCloseTo(refineExpected(units, 20, 23), within(1L));
    assertThat(detail.at("/refine/expectedAttempts").decimalValue())
        .isGreaterThan(
            mapper
                .readTree(detail("EQUIPMENT_REFINE:0:21", "스펙업화").body())
                .at("/data/refine/expectedAttempts")
                .decimalValue());
    org.mockito.Mockito.reset(simulator);
  }

  @Test
  void 숨결_시세가_없으면_숨결_없이_풀지_않고_PENDING이다() throws Exception {
    // PM 판정 10-25: 예열 중 숨결 시세만 빠지면 숨결 없는 비용이 최적으로 순위에 들어 비교 기준과 달라진다 — PENDING으로 둔다.
    stubRefineOk();
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙업화");
    marketCache.saveRefiningMaterials(
        new com.loakraken.market.application.RefiningMaterialScan(
            Instant.parse("2026-10-12T02:00:00Z"),
            List.of(
                material(1, "운명의 파괴석", 100, "152"),
                material(2, "운명의 돌파석", 1, "4"),
                material(3, "아비도스 융화 재료", 1, "210"),
                material(4, "운명의 파편 주머니(소)", 1, "87"),
                material(5, "운명의 파편 주머니(대)", 1, "219"))),
        java.time.Duration.ofMinutes(5));
    var candidates =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙업화")).body())
            .at("/data/candidates");
    var refine = find(candidates, "EQUIPMENT_REFINE:0:21");
    assertThat(refine.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(refine.at("/cost/code").asText()).isEqualTo("PRICE_PENDING");
    org.mockito.Mockito.reset(simulator);
  }

  /**
   * 지금 from에서 to까지 업화 무기 재련 기대 비용: 단계마다 회차별 최적 전략(시도마다 숨결·책 선택 — 이 시세표에는 책 값이 없어 숨결만, 업화 18단계까지 골드
   * 20% 할인)의 기대 골드 합(비교 기준 B와 같은 방식). 목록은 기대 수량 × 단가를 더해 올림하므로 1골드 안에서 같다.
   */
  private long refineExpected(java.util.Map<String, BigDecimal> units, int from, int to) {
    var track =
        plans
            .rules()
            .track(
                com.loakraken.refining.domain.RefiningRules.Grade.UPHWA,
                com.loakraken.refining.domain.RefiningRules.EquipmentType.WEAPON);
    double total = 0;
    for (int stage = from + 1; stage <= to; stage++) {
      var rule = track.stage(stage);
      total +=
          com.loakraken.refining.domain.RefiningOptimal.calculate(
                  rule, stage <= 18 ? 0.8 : 1, units, true, true)
              .expectedGold();
    }
    return (long) Math.ceil(total);
  }

  /** 재련 후보만 시뮬레이터가 OK(Δ+12.34)를 내게 한다. 나머지 후보는 실제 계산. 테스트 끝에 reset(simulator). */
  private void stubRefineOk() {
    stubRefine(true);
  }

  /** 재련 후보의 전투력 계산 결과만 바꾼다(ok=false면 계산식 확인 중 UNSUPPORTED). */
  private void stubRefine(boolean okStatus) {
    org.mockito.Mockito.doAnswer(
            invocation -> {
              List<com.loakraken.character.application.CombatPowerSimulationService.Change>
                  changes = invocation.getArgument(2);
              var change = changes.getFirst();
              if (change.kind()
                  != com.loakraken.character.application.CombatPowerSimulationService.Kind
                      .EQUIPMENT_REFINE) return invocation.callRealMethod();
              var ok =
                  new com.loakraken.character.application.CombatPowerSimulationService.Contribution(
                      change.kind().name(),
                      "무기",
                      "+20",
                      "+21",
                      okStatus ? new BigDecimal("12.34") : null,
                      okStatus
                          ? com.loakraken.character.application.CombatPowerSimulationService.Status
                              .OK
                          : com.loakraken.character.application.CombatPowerSimulationService.Status
                              .UNSUPPORTED,
                      "재련",
                      okStatus ? null : "MODEL_UNCONFIRMED");
              return new com.loakraken.character.application.CombatPowerSimulationService.Result(
                  "스펙재련",
                  Instant.now(),
                  new BigDecimal("3000.00"),
                  null,
                  new BigDecimal("3012.34"),
                  new BigDecimal("12.34"),
                  new BigDecimal("0.411"),
                  false,
                  List.of(ok),
                  0,
                  List.of());
            })
        .when(simulator)
        // 목록은 요청 하나의 계산 모델을 넘겨 잰다(컷 2): 모델을 받는 simulate를 바꾼다.
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CombatPowerSimulationService.Models.class),
            org.mockito.ArgumentMatchers.anyList());
  }

  @Test
  void 순위_밖_재련_줄은_목록에_다음_단계_하나만_두고_줄_상세는_모든_단계를_찾는다() throws Exception {
    // #585: 전투력 계산식 확인 중(UNSUPPORTED)인 재련 줄은 limit 밖에 모두 붙으므로 +1 줄만 둔다. 줄 상세는 정렬과 상관없이 찾는다.
    stubRefine(false);
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙업화");
    for (var sort : List.of("EFFICIENCY", "DELTA")) {
      var ids = new ArrayList<String>();
      for (var candidate :
          mapper
              .readTree(
                  get("/api/v1/characters/spec-up?characterName="
                          + encode("스펙업화")
                          + "&sort="
                          + sort)
                      .body())
              .at("/data/candidates")) ids.add(candidate.path("id").asText());
      assertThat(ids).as(sort).contains("EQUIPMENT_REFINE:0:21");
      assertThat(ids).as(sort).noneMatch(id -> id.matches("EQUIPMENT_REFINE:0:2[2-5]"));
    }
    assertThat(detail("EQUIPMENT_REFINE:0:23", "스펙업화").statusCode()).isEqualTo(200);
    org.mockito.Mockito.reset(simulator);
  }

  @Test
  void 전율_장비에는_상급_재련_후보를_만들지_않고_업화_장비에는_만든다() throws Exception {
    // E21: 전율 장비에는 상급 재련이 없다. 툴팁에 상급 재련 0단계가 있어도 후보를 만들지 않는다.
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    for (var name : List.of("스펙전율", "스펙업화")) {
      search(name);
      var response = get("/api/v1/characters/spec-up?characterName=" + encode(name));
      assertThat(response.statusCode()).isEqualTo(200);
      var ids = new ArrayList<String>();
      for (var candidate : mapper.readTree(response.body()).at("/data/candidates"))
        ids.add(candidate.path("id").asText());
      if (name.contains("전율"))
        assertThat(ids).noneMatch(id -> id.startsWith("EQUIPMENT_ADVANCED_REFINE:"));
      else assertThat(ids).contains("EQUIPMENT_ADVANCED_REFINE:0:1");
      // 일반 재련 후보는 둘 다 있다.
      assertThat(ids).contains("EQUIPMENT_REFINE:0:21");
    }
  }

  private static com.loakraken.market.domain.MarketPrice material(
      long id, String name, int bundle, String currentMin) {
    return new com.loakraken.market.domain.MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }

  @Test
  void 지금_레벨_매물이_없으면_판매_기대가를_몰라_PENDING이다() throws Exception {
    // PM-백엔드 10-12 05:01 P2: 지금 레벨(8) 칸은 있지만 최저가가 없으면 GEM_BUY(판매가 빼지 않음)가 아니라 PRICE_PENDING.
    var cells = new ArrayList<GemCell>();
    for (var cell : gemCells(true))
      cells.add(
          cell.level() == 8
              ? new GemCell(
                  cell.kind(),
                  cell.level(),
                  cell.itemName(),
                  new AuctionCell(null, 0, Instant.parse("2026-10-11T07:00:00Z")),
                  null,
                  MarketAuctionService.Status.READY)
              : cell);
    when(auctions.cachedGems()).thenReturn(cells);
    search("스펙매물없음");
    var gem =
        find(
            mapper
                .readTree(
                    get("/api/v1/characters/spec-up?characterName=" + encode("스펙매물없음")).body())
                .at("/data/candidates"),
            "GEM_LEVEL:0:9");
    assertThat(gem.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(gem.at("/cost/code").asText()).isEqualTo("PRICE_PENDING");
  }

  @Test
  void 시세_칸이_비면_비용만_PENDING이고_효율은_없다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(false));
    search("스펙대기");
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙대기"));
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-pending.json", response.body());
    var gem = find(mapper.readTree(response.body()).at("/data/candidates"), "GEM_LEVEL:0:9");
    assertThat(gem.path("status").asText()).isEqualTo("OK");
    assertThat(gem.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("24.00");
    assertThat(gem.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(gem.at("/cost/code").asText()).isEqualTo("PRICE_PENDING");
    assertThat(gem.at("/cost/amount").isNull()).isTrue();
    assertThat(gem.path("combatPowerPer10kGold").isNull()).isTrue();
    assertThat(mapper.readTree(response.body()).at("/data/pricesAt").isNull()).isTrue();
  }

  @Test
  void limit은_OK_후보에만_적용하고_UNSUPPORTED는_모두_남는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙제한");
    var all =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙제한")).body())
            .at("/data/candidates")
            .size();
    var data =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up?sort=DELTA&limit=1&characterName=" + encode("스펙제한"))
                    .body())
            .path("data");
    assertThat(data.path("sort").asText()).isEqualTo("DELTA");
    assertThat(data.path("limit").asInt()).isEqualTo(1);
    // OK 11개(코어 줄 셋 포함) 가운데 limit 1개만 남고 UNSUPPORTED는 모두 남는다.
    assertThat(data.path("total").asInt()).isEqualTo(11);
    assertThat(data.path("candidates").size()).isEqualTo(all - 10);
    // Δ 순이라 빈 칸 10레벨(248.50)이 먼저 남는다.
    assertThat(data.at("/candidates/0/id").asText()).isEqualTo("GEM_LEVEL:1:10");
  }

  @Test
  void 보석이_하나도_없으면_빈_칸_보석_장착_후보를_6에서_10레벨까지_낸다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙빈칸");
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙빈칸"));
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-empty-gems.json", response.body());
    SiteNames.assertAbsent(response.body());
    var candidates = mapper.readTree(response.body()).at("/data/candidates");
    // 보석 칸 11개가 모두 비었다: 0번 칸 하나로 6~10레벨. 기본 공격력 % 합은 스톤 1.50 + 완갑 1.00 = 2.50.
    // 6레벨: 3000 × 1.0448 × (1 + 2.95%)/(1 + 2.50%) = 3148.16, 10레벨: 3000 × 1.0704 × 1.037/1.025 =
    // 3248.79.
    var expected =
        java.util.Map.of(
            6, new String[] {"148.16", "60000", "24.69", "0.45"},
            7, new String[] {"172.06", "70000", "24.58", "0.60"},
            8, new String[] {"197.56", "400000", "4.94", "0.80"},
            9, new String[] {"223.14", "1000000", "2.23", "1.00"},
            10, new String[] {"248.79", "3000000", "0.83", "1.20"});
    for (var entry : expected.entrySet()) {
      var candidate = find(candidates, "GEM_LEVEL:0:" + entry.getKey());
      var values = entry.getValue();
      assertThat(candidate.path("status").asText()).isEqualTo("OK");
      assertThat(candidate.path("emptySlot").asBoolean()).isTrue();
      assertThat(candidate.path("target").asText()).isEqualTo("빈 보석 칸 11개");
      assertThat(candidate.path("deltaCombatPower").decimalValue()).isEqualByComparingTo(values[0]);
      assertThat(candidate.at("/cost/code").asText()).isEqualTo("GEM_BUY");
      assertThat(candidate.at("/cost/amount").asLong()).isEqualTo(Long.parseLong(values[1]));
      assertThat(candidate.path("combatPowerPer10kGold").decimalValue())
          .isEqualByComparingTo(values[2]);
      assertThat(candidate.path("baseAttackPctFrom").decimalValue()).isEqualByComparingTo("0");
      assertThat(candidate.path("baseAttackPctTo").decimalValue()).isEqualByComparingTo(values[3]);
    }
    for (var candidate : candidates)
      assertThat(candidate.path("id").asText()).doesNotStartWith("GEM_LEVEL:1:");
  }

  /**
   * 추천 순서도 빈 보석 칸을 채운다(계산 검증 12-01 P1, PM 총괄): 전에는 경로 상태에 빈 칸이 없어 보석 단계 없이 다른 단계만 고르거나 '모두 골랐어요'로
   * 멈췄다. 칸마다 6레벨부터 넣는 단계가 있고(목록 '보석 장착'과 같은 비용 GEM_BUY), 넣은 보석은 거래할 수 있어 이어 올리는 단계 비용은 차이다.
   */
  @Test
  void 추천_순서는_빈_보석_칸을_6레벨부터_채우고_이어_올리는_비용은_차이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙빈칸순서");
    var data =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙빈칸순서")).body())
            .path("data");
    assertThat(data.path("ruleVersion").asText()).isEqualTo("spec-up-path-v8");
    var steps = data.path("steps");
    var first = steps.get(0);
    assertThat(first.path("candidateId").asText()).matches("GEM_LEVEL:\\d+:6");
    assertThat(first.path("from").asText()).isEqualTo("빈 칸");
    assertThat(first.path("to").asText()).isEqualTo("6레벨 겁화");
    assertThat(first.at("/cost/code").asText()).isEqualTo("GEM_BUY");
    assertThat(first.at("/cost/amount").asLong()).isEqualTo(60_000);
    assertThat(first.path("extraCost").asLong()).isEqualTo(60_000);
    // 목록 0번 칸 6레벨과 같은 Δ(빈 칸 하나를 채움).
    assertThat(first.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("148.16");
    var filled = new java.util.TreeSet<String>();
    JsonNode upgrade = null;
    for (var step : steps) {
      var id = step.path("candidateId").asText();
      if (id.endsWith(":6") && "빈 칸".equals(step.path("from").asText())) filled.add(id);
      if (upgrade == null && id.endsWith(":7") && "6레벨".equals(step.path("from").asText()))
        upgrade = step;
    }
    // 칸마다 채우는 단계가 따로 있다(같은 단계가 한 칸만 되풀이하지 않음).
    assertThat(filled.size()).isGreaterThan(1);
    assertThat(upgrade).as(steps.toString()).isNotNull();
    // 빈 칸에 산 6레벨을 7레벨로: 칸 누적 비용 70,000, 단계 비용은 차이 70,000 − 60,000(전부 70,000이 아님).
    assertThat(upgrade.at("/cost/amount").asLong()).isEqualTo(70_000);
    assertThat(upgrade.path("extraCost").asLong()).isEqualTo(10_000);
    assertThat(data.path("stopReasonCode").asText()).isNotEqualTo("NO_CANDIDATE");

    // 목표 경로도 같은 단계 종류(빈 칸을 채워 목표에 닿음).
    var goal =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal?characterName="
                        + encode("스펙빈칸순서")
                        + "&targetCombatPower=3100")
                    .body())
            .path("data");
    assertThat(goal.path("ruleVersion").asText()).isEqualTo("spec-up-goal-v6");
    assertThat(goal.at("/steps/0/candidateId").asText()).matches("GEM_LEVEL:\\d+:6");
    assertThat(goal.path("reached").asBoolean()).isTrue();
  }

  @Test
  void 기본_공격력_근거가_없는_1에서_5레벨_보석이_있어도_500이_아니다() throws Exception {
    // 코덱스 리뷰 P1: 계수표 1~5레벨 baseAttackPct가 null이라 후보를 만들다 NPE가 났다.
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙저레벨");
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙저레벨"));
    assertThat(response.statusCode()).isEqualTo(200);
    var gem = find(mapper.readTree(response.body()).at("/data/candidates"), "GEM_LEVEL:0:4");
    assertThat(gem.path("from").asText()).isEqualTo("3레벨");
    assertThat(gem.path("baseAttackPctFrom").isNull()).isTrue();
    assertThat(gem.path("baseAttackPctTo").isNull()).isTrue();
    assertThat(
            find(mapper.readTree(response.body()).at("/data/candidates"), "GEM_LEVEL:0:6")
                .path("baseAttackPctTo")
                .decimalValue())
        .isEqualByComparingTo("0.45");
  }

  @Test
  void 보석_정보를_받지_못했으면_빈_칸_후보를_내지_않는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙보석정보없음");
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙보석정보없음"));
    assertThat(response.statusCode()).isEqualTo(200);
    for (var candidate : mapper.readTree(response.body()).at("/data/candidates"))
      assertThat(candidate.path("kind").asText())
          .as(candidate.path("id").asText())
          .isNotEqualTo("GEM_LEVEL");
  }

  @Test
  void 빈_칸_보석_후보는_시세가_비면_비용만_PENDING이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    search("스펙빈칸대기");
    var candidates =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙빈칸대기")).body())
            .at("/data/candidates");
    var empty = find(candidates, "GEM_LEVEL:0:8");
    assertThat(empty.path("status").asText()).isEqualTo("OK");
    assertThat(empty.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("197.56");
    assertThat(empty.at("/cost/status").asText()).isEqualTo("PENDING");
    assertThat(empty.path("combatPowerPer10kGold").isNull()).isTrue();
  }

  @Test
  void 서포터는_모든_후보가_역할_이유로_UNSUPPORTED다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    when(detailsPort.fetch(anyString()))
        .thenAnswer(
            invocation -> {
              var base = fetched(invocation.getArgument(0));
              var profile = base.details().profile();
              var loadout = base.details().loadout();
              return new FetchedCharacter(
                  CharacterTestFixture.details(
                      new CharacterProfile(
                          profile.characterName(),
                          SERVER,
                          "바드",
                          70,
                          profile.itemLevel(),
                          profile.combatPower(),
                          null,
                          null,
                          null,
                          null,
                          List.of()),
                      new CharacterLoadout(
                          loadout.equipment(),
                          loadout.engravings(),
                          loadout.gems(),
                          null,
                          new CharacterLoadout.ArkPassive(
                              "깨달음",
                              true,
                              List.of(),
                              List.of(
                                  new CharacterLoadout.PassiveEffect(
                                      "깨달음", "깨달음 1티어 절실한 구원 Lv.1", null))),
                          loadout.arkGrid(),
                          List.of()),
                      List.of()),
                  "{}",
                  "[]");
            });
    assertThat(get("/api/v1/characters/search?characterName=" + encode("스펙서폿")).statusCode())
        .isEqualTo(200);
    var data =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙서폿")).body())
            .path("data");
    assertThat(data.path("total").asInt()).isZero();
    for (var candidate : data.path("candidates")) {
      assertThat(candidate.path("status").asText()).isEqualTo("UNSUPPORTED");
      assertThat(candidate.path("reasonCode").asText()).isEqualTo("SUPPORTER_MODEL_PENDING");
    }
    assertThat(data.path("candidates").size()).isPositive();
    // 목표 경로(L31)도 오류가 아니라 200, 빈 경로, 같은 역할 이유 코드다.
    var goal =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal?characterName="
                        + encode("스펙서폿")
                        + "&targetCombatPower=3100")
                    .body())
            .path("data");
    assertThat(goal.path("stopReasonCode").asText()).isEqualTo("SUPPORTER_MODEL_PENDING");
    assertThat(goal.path("stopReason").asText()).isNotBlank();
    assertThat(goal.path("steps").size()).isZero();
    assertThat(goal.path("reached").asBoolean()).isFalse();
    assertThat(goal.path("totalCost").isNull()).isTrue();
  }

  @Test
  void 캐시가_없으면_CHARACTER_NOT_CACHED이고_공식_호출이_없다() throws Exception {
    var response = get("/api/v1/characters/spec-up?characterName=" + encode("스펙없음"));
    assertThat(response.statusCode()).isEqualTo(404);
    ApiContractFixture.write("character-spec-up-not-cached.json", response.body());
    assertThat(response.body()).contains("CHARACTER_NOT_CACHED");
    verifyNoInteractions(detailsPort);
  }

  @Test
  void 정렬_값이_틀리면_400이다() throws Exception {
    assertThat(
            get("/api/v1/characters/spec-up?sort=GOLD&characterName=" + encode("스펙캐시"))
                .statusCode())
        .isEqualTo(400);
  }

  @Test
  void 거꾸로_시세에서_비용_0_보석_단계가_경로_맨_앞에_들어가고_합계가_그만큼_작다() throws Exception {
    // 9레벨(390,000)이 지금 8레벨(400,000)보다 싸다: 8 → 9는 비용 0이라 효율은 '-'지만 목표 경로 맨 앞에 들어간다(PM 판정 10-18).
    // 전에는 효율 없는 단계끼리 Δ 순이라 무기 품질(비용 미확인)이 먼저 와 경로가 품질 하나로 끝나고 합계를 몰랐다.
    when(auctions.cachedGems()).thenReturn(gemCells(true, java.util.Map.of(9, 390_000L)));
    search("스펙거꾸로");
    var response =
        get(
            "/api/v1/characters/spec-up/goal?characterName="
                + encode("스펙거꾸로")
                + "&targetCombatPower=3048");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    var data = mapper.readTree(response.body()).path("data");
    for (var field : List.of("polishStepsConsidered", "karmaStepsConsidered")) {
      assertThat(data.path(field).isBoolean()).as(field).isTrue();
      assertThat(data.path(field).asBoolean()).as(field).isFalse();
    }
    var steps = data.path("steps");
    assertThat(steps.size()).isEqualTo(2);
    assertThat(steps.get(0).path("candidateId").asText()).isEqualTo("GEM_LEVEL:0:9");
    assertThat(steps.get(0).at("/cost/amount").asLong()).isZero();
    assertThat(steps.get(0).path("combatPowerPer10kGold").isNull()).isTrue();
    // 그다음 빈 보석 칸을 6레벨로 채워 목표에 닿는다(빈 칸 채우기, 계산 검증 12-01).
    assertThat(steps.get(1).path("candidateId").asText()).matches("GEM_LEVEL:\\d+:6");
    assertThat(steps.get(1).path("from").asText()).isEqualTo("빈 칸");
    assertThat(steps.get(1).at("/cost/amount").asLong()).isEqualTo(60_000);
    // 합계 = 빈 칸 6레벨 60,000(비용 0 단계는 더하지 않은 것과 같음).
    assertThat(data.path("totalCost").asLong()).isEqualTo(60_000);
    assertThat(data.path("reached").asBoolean()).isTrue();
  }

  @Test
  void 목표_경로는_같은_보석_칸을_이어서_올리고_시세_없는_단계부터_누적_비용이_null이다() throws Exception {
    // L31 + 빈 칸 채우기(계산 검증 12-01): 효율 순으로 빈 보석 칸을 6레벨로 하나씩 채우고(넣을수록 Δ가 커짐), 그다음 채운 칸을 7레벨로
    // 잇는다. 같은 칸의 둘째 단계 비용은 그 칸 누적(빈 칸 → 7레벨 70,000)이고 경로 합계에는 그 칸의 마지막 누적만 들어간다.
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙목표");
    var response =
        get(
            "/api/v1/characters/spec-up/goal?characterName="
                + encode("스펙목표")
                + "&targetCombatPower=5000");
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-goal.json", response.body());
    SiteNames.assertAbsent(response.body());
    var data = mapper.readTree(response.body()).path("data");
    assertThat(data.path("ruleVersion").asText()).isEqualTo("spec-up-goal-v6");
    assertThat(data.path("combatPower").decimalValue()).isEqualByComparingTo("3000.00");
    assertThat(data.path("targetCombatPower").decimalValue()).isEqualByComparingTo("5000.00");
    assertThat(data.path("stopReasonCode").asText()).isEqualTo("REACHED");
    assertThat(data.path("stopReason").asText()).isEqualTo("목표 전투력에 닿았어요.");
    assertThat(data.path("reached").asBoolean()).isTrue();
    var steps = data.path("steps");
    assertThat(steps.size()).isEqualTo(14);
    var first = steps.get(0);
    assertThat(first.path("order").asInt()).isEqualTo(1);
    assertThat(first.path("candidateId").asText()).isEqualTo("GEM_LEVEL:10:6");
    // 화면 이름은 사람이 세는 1부터(칸 10 → '보석 11번', 프론트2 12-01). id·change.slot은 0부터 그대로.
    assertThat(first.path("target").asText()).isEqualTo("보석 11번 · 빈 칸");
    assertThat(first.at("/change/slot").asInt()).isEqualTo(10);
    assertThat(first.path("from").asText()).isEqualTo("빈 칸");
    assertThat(first.path("to").asText()).isEqualTo("6레벨 겁화");
    assertThat(first.path("deltaCombatPower").decimalValue()).isEqualByComparingTo("148.05");
    assertThat(first.path("combatPowerAfter").decimalValue()).isEqualByComparingTo("3148.05");
    assertThat(first.at("/cost/code").asText()).isEqualTo("GEM_BUY");
    assertThat(first.at("/cost/amount").asLong()).isEqualTo(60_000);
    assertThat(first.path("cumulativeCost").asLong()).isEqualTo(60_000);
    assertThat(first.at("/change/kind").asText()).isEqualTo("GEM_LEVEL");
    assertThat(first.at("/change/level").asInt()).isEqualTo(6);
    // 칸마다 채우면 앞 칸 효과가 곱해져 Δ가 커진다(같은 Δ가 아님).
    assertThat(steps.get(1).path("deltaCombatPower").decimalValue())
        .isGreaterThan(first.path("deltaCombatPower").decimalValue());
    // 같은 칸 둘째 단계: 빈 칸에서 7레벨까지 누적 70,000, 합계는 그 칸 몫이 60,000 → 70,000으로 바뀐 만큼만 는다.
    var chained = steps.get(10);
    assertThat(chained.path("candidateId").asText()).isEqualTo("GEM_LEVEL:10:7");
    assertThat(chained.path("from").asText()).isEqualTo("6레벨");
    assertThat(chained.at("/cost/code").asText()).isEqualTo("GEM_BUY");
    assertThat(chained.at("/cost/amount").asLong()).isEqualTo(70_000);
    assertThat(chained.path("cumulativeCost").asLong())
        .isEqualTo(steps.get(9).path("cumulativeCost").asLong() + 10_000);
    assertThat(data.path("totalCost").asLong()).isEqualTo(640_000);
    assertThat(data.path("unpricedSteps").asInt()).isZero();
    assertThat(data.path("finalCombatPower").decimalValue())
        .isEqualByComparingTo(steps.get(13).path("combatPowerAfter").decimalValue())
        .isGreaterThanOrEqualTo(new BigDecimal("5000"));

    // 같은 캐릭터·목표는 캐시에서 준다(시뮬레이터 0회).
    clearInvocations(simulator);
    var again =
        get(
            "/api/v1/characters/spec-up/goal?characterName="
                + encode("스펙목표")
                + "&targetCombatPower=5000");
    assertThat(mapper.readTree(again.body()).path("data")).isEqualTo(data);
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.anyList());
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CombatPowerSimulationService.Models.class),
            org.mockito.ArgumentMatchers.anyList());
  }

  @Test
  void 목표에_보석만으로_닿으면_비용이_모두_있고_후보가_떨어지면_NO_CANDIDATE다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙목표둘");
    var data =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal?characterName="
                        + encode("스펙목표둘")
                        + "&targetCombatPower=3030")
                    .body())
            .path("data");
    // 빈 보석 칸 하나를 6레벨로 채우면 닿는다(60,000).
    assertThat(data.path("stopReasonCode").asText()).isEqualTo("REACHED");
    assertThat(data.path("steps").size()).isEqualTo(1);
    assertThat(data.path("totalCost").asLong()).isEqualTo(60_000);
    assertThat(data.path("unpricedSteps").asInt()).isZero();

    // 보석 정보를 받지 못한 캐릭터는 빈 칸을 모르므로 보석 단계가 없고, 남은 후보가 떨어지면 NO_CANDIDATE다.
    search("스펙보석정보없음목표");
    var far =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal?characterName="
                        + encode("스펙보석정보없음목표")
                        + "&targetCombatPower=5000")
                    .body())
            .path("data");
    assertThat(far.path("stopReasonCode").asText()).isEqualTo("NO_CANDIDATE");
    assertThat(far.path("reached").asBoolean()).isFalse();
    for (var step : far.path("steps"))
      assertThat(step.path("kind").asText()).isNotEqualTo("GEM_LEVEL");
    assertThat(far.path("stopReason").asText()).isEqualTo("더 올릴 수 있는 항목이 없어 여기서 멈췄어요.");
  }

  @Test
  void 추천_순서는_시세가_있는_보석_단계를_먼저_잇고_비용_모르는_품질은_그_뒤에_잇는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙순서");
    var response = get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙순서"));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-path.json", response.body());
    SiteNames.assertAbsent(response.body());
    var data = mapper.readTree(response.body()).path("data");
    assertThat(data.path("ruleVersion").asText()).isEqualTo("spec-up-path-v8");
    assertThat(data.path("sort").asText()).isEqualTo("EFFICIENCY");
    assertThat(data.path("limit").asInt()).isEqualTo(30);
    var steps = data.path("steps");
    // 비용 있는 보석 단계가 비율 큰 순으로 먼저(PM 총괄 11-19 (A)(B), 비교 기준과 같음): 빈 보석 칸 10개를 6레벨로 채우고(계산 검증 12-01),
    // 채운 칸을 7레벨로 잇는다.
    assertThat(steps.size()).isEqualTo(30);
    assertThat(data.path("stopReasonCode").asText()).isEqualTo("STEP_LIMIT");
    assertThat(steps.get(0).path("candidateId").asText()).isEqualTo("GEM_LEVEL:1:6");
    assertThat(steps.get(0).path("extraCost").asLong()).isEqualTo(60_000);
    // 빈 칸에 산 보석을 이어 올리는 단계 비용은 앞 단계와의 차이(70,000 − 60,000), 칸 누적 비용(cost)은 70,000.
    var chained = steps.get(10);
    assertThat(chained.path("candidateId").asText()).isEqualTo("GEM_LEVEL:1:7");
    assertThat(chained.at("/cost/amount").asLong()).isEqualTo(70_000);
    assertThat(chained.path("extraCost").asLong()).isEqualTo(10_000);
    assertThat(chained.path("cumulativeCost").asLong())
        .isEqualTo(steps.get(9).path("cumulativeCost").asLong() + 10_000);
    long sum = 0;
    for (var step : steps) sum += step.path("extraCost").asLong();
    // 합계 = 단계 비용의 합, 비용을 모르는 단계 없음.
    assertThat(data.path("totalCost").asLong()).isEqualTo(sum).isEqualTo(4_000_000);
    assertThat(data.path("knownCostTotal").asLong()).isEqualTo(4_000_000);
    assertThat(data.path("unknownCostSteps").asInt()).isZero();
    assertThat(data.path("finalCombatPower").decimalValue())
        .isEqualByComparingTo(steps.get(steps.size() - 1).path("combatPowerAfter").decimalValue());
    assertThat(data.path("unpriced").size()).isZero();

    // 비용을 모르는 단계(무기 품질)도 뒤에 잇는다: 보석 정보를 받지 못한 캐릭터는 보석 단계가 없어 모르는 단계만 남는다.
    search("스펙순서보석정보없음");
    var unknown =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙순서보석정보없음")).body())
            .path("data");
    var appended = new java.util.ArrayList<String>();
    for (var step : unknown.path("steps")) {
      appended.add(step.path("candidateId").asText());
      assertThat(step.path("extraCost").isNull()).as(step.toString()).isTrue();
      assertThat(step.path("cumulativeCost").isNull()).as(step.toString()).isTrue();
      assertThat(step.path("deltaCombatPower").decimalValue()).isPositive();
    }
    assertThat(appended).contains("EQUIPMENT_QUALITY:0:100");
    // 비용을 모르는 단계를 이었으니 합계도 모름, 그리고 '비용을 몰라 빠진 후보'는 없다(DELTA만 남음).
    assertThat(unknown.path("totalCost").isNull()).isTrue();
    assertThat(unknown.path("unpriced").size()).isZero();
    // 아는 단계 비용의 합과 모르는 단계 수(PM 총괄 11-19, 웹 'X G + 비용 모름 N단계').
    assertThat(unknown.path("knownCostTotal").asLong()).isZero();
    assertThat(unknown.path("unknownCostSteps").asInt()).isEqualTo(appended.size());

    var one =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?sort=DELTA&limit=1&characterName="
                        + encode("스펙순서"))
                    .body())
            .path("data");
    assertThat(one.path("sort").asText()).isEqualTo("DELTA");
    assertThat(one.path("steps").size()).isEqualTo(1);
    assertThat(one.path("stopReasonCode").asText()).isEqualTo("STEP_LIMIT");
    assertThat(absent(one.path("krakenSortUnavailableReason"))).isTrue();
    // sort=KRAKEN(PM 총괄 11-15 (d)): 스위치(spec-up.support-order.enabled)가 꺼져 있으면 EFFICIENCY로 되돌리고 이유를
    // 준다(응답 sort에
    // KRAKEN 없음).
    var kraken =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?sort=KRAKEN&limit=1&characterName="
                        + encode("스펙순서"))
                    .body())
            .path("data");
    assertThat(kraken.path("sort").asText()).isEqualTo("EFFICIENCY");
    assertThat(kraken.path("krakenSortUnavailableReason").asText()).isEqualTo("DISABLED");
    assertThat(kraken.path("supportOrderAvailable").asBoolean(true)).isFalse();
    assertThat(one.path("supportOrderAvailable").asBoolean(true)).isFalse();
    // 추천 순서 점수식은 스위치가 켜졌을 때만(꺼져 있으면 점수 계산 없음).
    assertThat(absent(one.path("krakenScoreRole"))).isTrue();
    assertThat(absent(kraken.path("krakenScore"))).isTrue();
    for (var step : kraken.path("steps"))
      assertThat(absent(step.path("deltaKrakenScore"))).isTrue();

    for (var query : List.of("sort=GOLD", "limit=0", "limit=31", "limit=abc"))
      assertThat(
              get("/api/v1/characters/spec-up/path?" + query + "&characterName=" + encode("스펙순서"))
                  .statusCode())
          .as(query)
          .isEqualTo(400);
    var missing = get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙없음"));
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(missing.body()).contains("CHARACTER_NOT_CACHED");
  }

  /**
   * 추천 순서 단계 상세(#840, 계산 검증 12-01 합의): n번째 단계는 앞 단계를 모두 적용한 상태 기준이다. 같은 칸을 이어 올린 둘째 단계(보석 9→10)는 지금
   * 장비 기준 후보 상세(8→10)가 아니라 그 단계 값 그대로: 전 = 앞 단계 후, Δ·후·단계 비용(extraCost)이 추천 순서 줄과 같고, 시세 줄은 9→10. 빈
   * 칸 채우기(#1212)는 BUY 하나, 채운 칸을 이어 올리면 BUY + 앞 단계에서 산 보석 SELL.
   */
  @Test
  void 추천_순서_단계_상세는_앞_단계를_적용한_상태_기준이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙단계");
    // 전투력 우선(DELTA): 빈 칸을 채운 뒤 0번 칸 8→9, 9→10을 잇는다.
    var path =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?sort=DELTA&characterName=" + encode("스펙단계"))
                    .body())
            .path("data");
    var steps = path.path("steps");
    int ten = order(steps, "GEM_LEVEL:0:10");
    assertThat(order(steps, "GEM_LEVEL:0:9")).isEqualTo(ten - 1);
    clearInvocations(simulator);

    var response =
        get(
            "/api/v1/characters/spec-up/path/steps/"
                + ten
                + "?sort=DELTA&characterName="
                + encode("스펙단계"));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-path-step.json", response.body());
    SiteNames.assertAbsent(response.body());
    var root = mapper.readTree(response.body());
    assertThat(root.path("code").asText()).isEqualTo("SPEC_UP_PATH_STEP_DETAIL_SUCCESS");
    var data = root.path("data");
    // 같은 추천 순서에서 왔다는 표시(웹이 비교해 다르면 추천 순서를 다시 부름).
    assertThat(data.path("fetchedAt")).isEqualTo(path.path("fetchedAt"));
    assertThat(data.path("pricesAt")).isEqualTo(path.path("pricesAt"));
    var row = steps.get(ten - 1);
    var previous = steps.get(ten - 2);
    var candidate = data.path("candidate");
    assertThat(candidate.path("id").asText()).isEqualTo("GEM_LEVEL:0:10");
    assertThat(candidate.path("from").asText()).isEqualTo("9레벨");
    assertThat(candidate.path("to").asText()).isEqualTo("10레벨");
    assertThat(candidate.path("status").asText()).isEqualTo("OK");
    assertThat(candidate.path("emptySlot").asBoolean(true)).isFalse();
    assertThat(candidate.path("deltaCombatPower").decimalValue())
        .isEqualByComparingTo(row.path("deltaCombatPower").decimalValue());
    // 단계 비용은 앞 단계와의 차이(10레벨 3,000,000 − 9레벨 1,000,000), 칸 누적(8→10) 2,600,000이 아니다.
    assertThat(row.at("/cost/amount").asLong()).isEqualTo(2_600_000);
    assertThat(candidate.at("/cost/amount").asLong())
        .isEqualTo(row.path("extraCost").asLong())
        .isEqualTo(2_000_000);
    assertThat(candidate.at("/cost/code").asText()).isEqualTo("GEM_UPGRADE");
    assertThat(candidate.path("combatPowerPer10kGold").decimalValue())
        .isEqualByComparingTo(row.path("combatPowerPer10kGold").decimalValue());
    assertThat(data.path("combatPowerBefore").decimalValue())
        .isEqualByComparingTo(previous.path("combatPowerAfter").decimalValue());
    assertThat(data.path("combatPowerAfter").decimalValue())
        .isEqualByComparingTo(row.path("combatPowerAfter").decimalValue());
    assertThat(data.at("/stats/0/before").decimalValue()).isEqualByComparingTo("1.00");
    assertThat(data.at("/stats/0/after").decimalValue()).isEqualByComparingTo("1.20");
    var market = data.path("market");
    assertThat(market.size()).isEqualTo(2);
    assertThat(market.get(0).path("role").asText()).isEqualTo("BUY");
    assertThat(market.get(0).path("itemName").asText()).startsWith("10레벨");
    assertThat(market.get(1).path("role").asText()).isEqualTo("SELL");
    assertThat(market.get(1).path("itemName").asText()).startsWith("9레벨");
    assertThat(market.get(0).path("price").asLong() - market.get(1).path("price").asLong())
        .isEqualTo(2_000_000);
    assertThat(data.path("materials").isNull()).isTrue();
    assertThat(data.path("refine").isNull()).isTrue();
    // 같은 추천 순서 캐시에서 만든다(시뮬레이터를 다시 부르지 않음).
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.anyList());
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CombatPowerSimulationService.Models.class),
            org.mockito.ArgumentMatchers.anyList());

    // 효율(기본): 1단계는 빈 칸 채우기(지금 전투력에서 시작, BUY 6레벨 하나, 기본 공격력 0 → 0.45).
    var efficiency =
        mapper
            .readTree(get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙단계")).body())
            .path("data")
            .path("steps");
    var first =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path/steps/1?characterName=" + encode("스펙단계"))
                    .body())
            .path("data");
    assertThat(first.path("combatPowerBefore").decimalValue())
        .isEqualByComparingTo(path.path("combatPower").decimalValue());
    assertThat(first.at("/candidate/from").asText()).isEqualTo("빈 칸");
    assertThat(first.at("/candidate/emptySlot").asBoolean()).isTrue();
    assertThat(first.at("/candidate/cost/amount").asLong()).isEqualTo(60_000);
    assertThat(first.path("market").size()).isEqualTo(1);
    assertThat(first.at("/market/0/itemName").asText()).startsWith("6레벨");
    assertThat(first.at("/stats/0/before").decimalValue()).isEqualByComparingTo("0");
    assertThat(first.at("/stats/0/after").decimalValue()).isEqualByComparingTo("0.45");
    // 채운 칸을 7레벨로: BUY 7 + 앞 단계에서 산 6레벨 SELL = 단계 비용 10,000(칸 누적 70,000이 아님).
    var filledId = efficiency.get(0).path("candidateId").asText().replaceFirst(":6$", ":7");
    int upgrade = order(efficiency, filledId);
    var raised =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path/steps/"
                        + upgrade
                        + "?characterName="
                        + encode("스펙단계"))
                    .body())
            .path("data");
    assertThat(raised.at("/candidate/from").asText()).isEqualTo("6레벨");
    assertThat(raised.at("/candidate/emptySlot").asBoolean(true)).isFalse();
    assertThat(raised.at("/candidate/cost/amount").asLong()).isEqualTo(10_000);
    assertThat(raised.path("market").size()).isEqualTo(2);
    assertThat(raised.at("/market/0/itemName").asText()).startsWith("7레벨");
    assertThat(raised.at("/market/1/itemName").asText()).startsWith("6레벨");
    assertThat(raised.at("/market/0/price").asLong() - raised.at("/market/1/price").asLong())
        .isEqualTo(10_000);

    // 비용을 모르는 단계(무기 품질)는 그 단계 값 그대로, 시세·재료 줄 없음(보석 정보를 받지 못한 캐릭터라 보석 단계 없음).
    search("스펙단계보석정보없음");
    var unknownSteps =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙단계보석정보없음")).body())
            .path("data")
            .path("steps");
    int quality = order(unknownSteps, "EQUIPMENT_QUALITY:0:100");
    var unknown =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path/steps/"
                        + quality
                        + "?characterName="
                        + encode("스펙단계보석정보없음"))
                    .body())
            .path("data");
    assertThat(unknown.at("/candidate/cost/status").asText()).isEqualTo("UNKNOWN");
    assertThat(unknown.path("market").isNull()).isTrue();
    // 전 전투력은 앞 단계 후(1단계면 지금 전투력).
    assertThat(unknown.path("combatPowerBefore").decimalValue())
        .isEqualByComparingTo(
            quality == 1
                ? mapper
                    .readTree(
                        get("/api/v1/characters/spec-up/path?characterName=" + encode("스펙단계보석정보없음"))
                            .body())
                    .at("/data/combatPower")
                    .decimalValue()
                : unknownSteps.get(quality - 2).path("combatPowerAfter").decimalValue());

    // 마지막 단계 뒤는 404, 형식이 틀리면 400.
    var past =
        get(
            "/api/v1/characters/spec-up/path/steps/"
                + (unknownSteps.size() + 1)
                + "?characterName="
                + encode("스펙단계보석정보없음"));
    assertThat(past.statusCode()).isEqualTo(404);
    ApiContractFixture.write("character-spec-up-path-step-not-found.json", past.body());
    assertThat(past.body()).contains("SPEC_UP_CANDIDATE_NOT_FOUND");
    for (var bad : List.of("0", "31", "abc"))
      assertThat(
              get("/api/v1/characters/spec-up/path/steps/"
                      + bad
                      + "?characterName="
                      + encode("스펙단계"))
                  .statusCode())
          .as(bad)
          .isEqualTo(400);
    assertThat(
            get("/api/v1/characters/spec-up/path/steps/1?sort=GOLD&characterName=" + encode("스펙단계"))
                .statusCode())
        .isEqualTo(400);
    var missing = get("/api/v1/characters/spec-up/path/steps/1?characterName=" + encode("스펙없음"));
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(missing.body()).contains("CHARACTER_NOT_CACHED");
  }

  /**
   * 목표 경로 단계 상세(PM 총괄 12-01, 추천 순서 단계 상세와 같은 규칙): 빈 칸을 채운 뒤 그 칸을 7레벨로 잇는 단계는 그 단계 값(BUY 7 + SELL 6
   * = 10,000, 칸 누적 70,000이 아님), 전 = 앞 단계 후. 목표 경로와 같은 캐시에서 만든다.
   */
  @Test
  void 목표_경로_단계_상세는_앞_단계를_적용한_상태_기준이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙목표단계");
    var goalPath =
        "/api/v1/characters/spec-up/goal?characterName="
            + encode("스펙목표단계")
            + "&targetCombatPower=5000";
    var goal = mapper.readTree(get(goalPath).body()).path("data");
    var steps = goal.path("steps");
    var firstId = steps.get(0).path("candidateId").asText();
    assertThat(firstId).matches("GEM_LEVEL:\\d+:6");
    int chained = order(steps, firstId.replaceFirst(":6$", ":7"));
    clearInvocations(simulator);

    var response =
        get(
            "/api/v1/characters/spec-up/goal/steps/"
                + chained
                + "?characterName="
                + encode("스펙목표단계")
                + "&targetCombatPower=5000");
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-goal-step.json", response.body());
    SiteNames.assertAbsent(response.body());
    var root = mapper.readTree(response.body());
    assertThat(root.path("code").asText()).isEqualTo("SPEC_UP_GOAL_STEP_DETAIL_SUCCESS");
    var data = root.path("data");
    assertThat(data.path("fetchedAt")).isEqualTo(goal.path("fetchedAt"));
    assertThat(data.path("pricesAt")).isEqualTo(goal.path("pricesAt"));
    var row = steps.get(chained - 1);
    var candidate = data.path("candidate");
    assertThat(candidate.path("from").asText()).isEqualTo("6레벨");
    assertThat(candidate.path("deltaCombatPower").decimalValue())
        .isEqualByComparingTo(row.path("deltaCombatPower").decimalValue());
    // 그 단계 비용은 차이 10,000(줄의 칸 누적 cost는 70,000).
    assertThat(row.at("/cost/amount").asLong()).isEqualTo(70_000);
    assertThat(candidate.at("/cost/amount").asLong())
        .isEqualTo(row.path("extraCost").asLong())
        .isEqualTo(10_000);
    assertThat(data.path("combatPowerBefore").decimalValue())
        .isEqualByComparingTo(steps.get(chained - 2).path("combatPowerAfter").decimalValue());
    assertThat(data.path("combatPowerAfter").decimalValue())
        .isEqualByComparingTo(row.path("combatPowerAfter").decimalValue());
    assertThat(data.at("/stats/0/before").decimalValue()).isEqualByComparingTo("0.45");
    assertThat(data.at("/stats/0/after").decimalValue()).isEqualByComparingTo("0.60");
    assertThat(data.path("market").size()).isEqualTo(2);
    assertThat(data.at("/market/0/itemName").asText()).startsWith("7레벨");
    assertThat(data.at("/market/1/itemName").asText()).startsWith("6레벨");
    // 같은 목표 경로 캐시에서 만든다.
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.anyList());
    verify(simulator, never())
        .simulate(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CharacterResult.class),
            org.mockito.ArgumentMatchers.any(
                com.loakraken.character.application.CombatPowerSimulationService.Models.class),
            org.mockito.ArgumentMatchers.anyList());

    // 1단계: 빈 칸 채우기, 지금 전투력에서 시작, BUY 6 하나.
    var first =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal/steps/1?characterName="
                        + encode("스펙목표단계")
                        + "&targetCombatPower=5000")
                    .body())
            .path("data");
    assertThat(first.path("combatPowerBefore").decimalValue())
        .isEqualByComparingTo(goal.path("combatPower").decimalValue());
    assertThat(first.at("/candidate/emptySlot").asBoolean()).isTrue();
    assertThat(first.path("market").size()).isEqualTo(1);

    // 마지막 단계 뒤 404, 형식 400, 목표가 2배를 넘으면 목표 경로와 같은 400.
    var past =
        get(
            "/api/v1/characters/spec-up/goal/steps/"
                + (steps.size() + 1)
                + "?characterName="
                + encode("스펙목표단계")
                + "&targetCombatPower=5000");
    assertThat(past.statusCode()).isEqualTo(404);
    ApiContractFixture.write("character-spec-up-goal-step-not-found.json", past.body());
    assertThat(past.body()).contains("SPEC_UP_CANDIDATE_NOT_FOUND");
    for (var bad : List.of("0", "31", "abc"))
      assertThat(
              get("/api/v1/characters/spec-up/goal/steps/"
                      + bad
                      + "?characterName="
                      + encode("스펙목표단계")
                      + "&targetCombatPower=5000")
                  .statusCode())
          .as(bad)
          .isEqualTo(400);
    assertThat(
            get("/api/v1/characters/spec-up/goal/steps/1?characterName="
                    + encode("스펙목표단계")
                    + "&targetCombatPower=5000.123")
                .statusCode())
        .isEqualTo(400);
    var far =
        get(
            "/api/v1/characters/spec-up/goal/steps/1?characterName="
                + encode("스펙목표단계")
                + "&targetCombatPower=7000");
    assertThat(far.statusCode()).isEqualTo(400);
    assertThat(far.body()).contains("SPEC_UP_GOAL_OUT_OF_RANGE");
  }

  /** 추천 순서 steps에서 그 후보 id 단계의 order(1부터). 없으면 실패. */
  private static int order(JsonNode steps, String id) {
    for (var step : steps)
      if (id.equals(step.path("candidateId").asText())) return step.path("order").asInt();
    throw new AssertionError(id + " 단계가 없습니다: " + steps);
  }

  @Test
  void 목표가_지금_이하면_빈_경로이고_2배를_넘거나_형식이_틀리면_400이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙목표셋");
    var already =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/goal?characterName="
                        + encode("스펙목표셋")
                        + "&targetCombatPower=2999.5")
                    .body())
            .path("data");
    assertThat(already.path("stopReasonCode").asText()).isEqualTo("ALREADY_REACHED");
    assertThat(already.path("reached").asBoolean()).isTrue();
    assertThat(already.path("steps").size()).isZero();
    assertThat(already.path("totalCost").asLong()).isZero();
    var tooFar =
        get(
            "/api/v1/characters/spec-up/goal?characterName="
                + encode("스펙목표셋")
                + "&targetCombatPower=6000.01");
    assertThat(tooFar.statusCode()).isEqualTo(400);
    assertThat(tooFar.body()).contains("SPEC_UP_GOAL_OUT_OF_RANGE");
    for (var target : List.of("0", "-1", "abc", "3100.123"))
      assertThat(
              get("/api/v1/characters/spec-up/goal?characterName="
                      + encode("스펙목표셋")
                      + "&targetCombatPower="
                      + target)
                  .statusCode())
          .as(target)
          .isEqualTo(400);
    var missing =
        get(
            "/api/v1/characters/spec-up/goal?characterName="
                + encode("스펙없음")
                + "&targetCombatPower=3100");
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(missing.body()).contains("CHARACTER_NOT_CACHED");
  }

  @Test
  void 광휘_보석은_효과와_같은_종류의_시세로_비용을_낸다() throws Exception {
    // 공식 경매장 보석 검색에는 광휘가 없다. 피해 증가 광휘 = 겁화 시세, 귀속이면 판매가를 빼지 않는다(P0 #455 B1).
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙광휘");
    var guide =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙광휘")).body())
            .path("data");
    var gem = find(guide.path("candidates"), "GEM_LEVEL:0:9");
    assertThat(gem.path("target").asText()).isEqualTo("테스트 스킬 · 8레벨 광휘");
    assertThat(gem.at("/cost/code").asText()).isEqualTo("GEM_UPGRADE");
    assertThat(gem.at("/cost/amount").asLong()).isEqualTo(600_000);
    // 추천 순서(DELTA)의 광휘 칸 이어 올리기도 겁화 시세: 9 → 10 단계의 칸 누적 = 10레벨 − 지금 8레벨.
    var path =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up/path?sort=DELTA&characterName=" + encode("스펙광휘"))
                    .body())
            .path("data");
    JsonNode ten = null;
    for (var step : path.path("steps"))
      if ("GEM_LEVEL:0:10".equals(step.path("candidateId").asText())) ten = step;
    assertThat(ten).as(path.toString()).isNotNull();
    assertThat(ten.at("/cost/code").asText()).isEqualTo("GEM_UPGRADE");
    assertThat(ten.at("/cost/amount").asLong()).isEqualTo(3_000_000 - 400_000);

    search("스펙광휘귀속");
    var bound =
        find(
            mapper
                .readTree(
                    get("/api/v1/characters/spec-up?characterName=" + encode("스펙광휘귀속")).body())
                .at("/data/candidates"),
            "GEM_LEVEL:0:9");
    assertThat(bound.at("/cost/code").asText()).isEqualTo("GEM_BUY_BOUND");
    assertThat(bound.at("/cost/amount").asLong()).isEqualTo(1_000_000);
  }

  @Test
  void 이름에_귀속_표시가_없어도_툴팁_거래_줄이_귀속이면_판매가를_빼지_않는다() throws Exception {
    // #560: 이름만 보면 팔 수 있다고 보고 지금 보석 값을 빼서 비용을 적게 보였다.
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙거래줄귀속");
    var gem =
        find(
            mapper
                .readTree(
                    get("/api/v1/characters/spec-up?characterName=" + encode("스펙거래줄귀속")).body())
                .at("/data/candidates"),
            "GEM_LEVEL:0:9");
    assertThat(gem.at("/cost/code").asText()).isEqualTo("GEM_BUY_BOUND");
    assertThat(gem.at("/cost/amount").asLong()).isEqualTo(1_000_000);
    // 줄 상세도 파는 줄 없이 사는 줄만.
    var market = mapper.readTree(detail("GEM_LEVEL:0:9", "스펙거래줄귀속").body()).at("/data/market");
    assertThat(market).hasSize(1);
    assertThat(market.at("/0/role").asText()).isEqualTo("BUY");
  }

  @Test
  void 줄_상세는_목록과_같은_후보에_보석_시세와_기본_공격력을_붙인다() throws Exception {
    // #544: 같은 캐릭터 캐시·같은 시세로 목록을 다시 만들어 찾는다(공식 호출 없음).
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙캐시");
    var listBody =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙캐시")).body())
            .path("data");
    var list = listBody.path("candidates");
    clearInvocations(detailsPort);
    var response = detail("GEM_LEVEL:0:9", "스펙캐시");
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-detail-gem.json", response.body());
    SiteNames.assertAbsent(response.body());
    var body = mapper.readTree(response.body());
    assertThat(body.path("code").asText()).isEqualTo("SPEC_UP_DETAIL_SUCCESS");
    var data = body.path("data");
    assertThat(data.path("candidate")).isEqualTo(find(list, "GEM_LEVEL:0:9"));
    assertThat(data.path("pricesAt").asText()).isEqualTo(listBody.path("pricesAt").asText());
    assertThat(data.path("combatPowerBefore").decimalValue()).isEqualByComparingTo("3000.00");
    assertThat(data.path("combatPowerAfter").decimalValue()).isEqualByComparingTo("3024.00");
    assertThat(data.path("stats")).hasSize(1);
    assertThat(data.at("/stats/0/name").asText()).isEqualTo("기본 공격력");
    assertThat(data.at("/stats/0/before").decimalValue()).isEqualByComparingTo("0.80");
    assertThat(data.at("/stats/0/after").decimalValue()).isEqualByComparingTo("1.00");
    assertThat(data.at("/stats/0/unit").asText()).isEqualTo("%");
    // 사는 9레벨 1,000,000 − 파는 8레벨 400,000 = 목록 비용 600,000. 판매 수수료 20,000은 비용 밖(sellFeeGold).
    var market = data.path("market");
    assertThat(market).hasSize(2);
    assertThat(market.at("/0/role").asText()).isEqualTo("BUY");
    assertThat(market.at("/0/itemName").asText()).isEqualTo("9레벨 겁화의 보석");
    assertThat(market.at("/0/price").asLong()).isEqualTo(1_000_000);
    assertThat(market.at("/0/quantity").asInt()).isEqualTo(1);
    assertThat(market.at("/0/listedCount").asLong()).isEqualTo(5);
    assertThat(market.at("/1/role").asText()).isEqualTo("SELL");
    assertThat(market.at("/1/price").asLong()).isEqualTo(400_000);
    assertThat(market.at("/1/expectedSalePrice").asLong()).isEqualTo(380_000);
    assertThat(market.at("/1/sellFeeGold").asLong()).isEqualTo(20_000);
    assertThat(market.at("/0/sellFeeGold").isNull()).isTrue();
    assertThat(market.at("/0/price").asLong() - market.at("/1/price").asLong())
        .isEqualTo(data.at("/candidate/cost/amount").asLong());
    assertThat(data.path("materials").isNull()).isTrue();
    assertThat(data.path("goldFee").isNull()).isTrue();
    assertThat(data.path("refine").isNull()).isTrue();

    // 빈 칸 10레벨: 사는 줄만(팔 보석 없음), 기본 공격력 0 → 1.20.
    var empty = mapper.readTree(detail("GEM_LEVEL:1:10", "스펙캐시").body()).path("data");
    assertThat(empty.path("candidate")).isEqualTo(find(list, "GEM_LEVEL:1:10"));
    assertThat(empty.path("market")).hasSize(1);
    assertThat(empty.at("/market/0/itemName").asText()).isEqualTo("10레벨 겁화의 보석");
    assertThat(empty.at("/market/0/price").asLong()).isEqualTo(3_000_000);
    assertThat(empty.at("/stats/0/before").decimalValue()).isEqualByComparingTo("0");
    assertThat(empty.at("/stats/0/after").decimalValue()).isEqualByComparingTo("1.20");

    // 근거가 없는 후보(품질)는 stats 빈 목록, 나머지 null.
    var quality = mapper.readTree(detail("EQUIPMENT_QUALITY:0:100", "스펙캐시").body()).path("data");
    assertThat(quality.path("stats")).isEmpty();
    assertThat(quality.path("market").isNull()).isTrue();
    assertThat(quality.path("refine").isNull()).isTrue();
    verifyNoInteractions(detailsPort);
  }

  @Test
  void 줄_상세_각인은_유물_각인서_5권_시세를_준다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙각인");
    marketCache.saveRelicBooks(
        new RelicBookScan(
            Instant.now(),
            1,
            List.of(
                new MarketPrice(
                    1,
                    "유물 원한 각인서",
                    "유물",
                    "https://cdn.example/use_9_25.png",
                    1,
                    null,
                    null,
                    null,
                    new BigDecimal("12000")))),
        Duration.ofMinutes(5));
    var data = mapper.readTree(detail("ENGRAVING_LEVEL:원한:4", "스펙각인").body()).path("data");
    assertThat(data.at("/candidate/cost/amount").asLong()).isEqualTo(60_000);
    assertThat(data.path("market")).hasSize(1);
    assertThat(data.at("/market/0/role").asText()).isEqualTo("BUY");
    assertThat(data.at("/market/0/itemName").asText()).isEqualTo("유물 원한 각인서");
    assertThat(data.at("/market/0/grade").asText()).isEqualTo("유물");
    assertThat(data.at("/market/0/icon").asText()).isEqualTo("https://cdn.example/use_9_25.png");
    assertThat(data.at("/market/0/price").asLong() * data.at("/market/0/quantity").asInt())
        .isEqualTo(60_000);
    assertThat(data.path("stats")).isEmpty();
    redis.delete("market:v1:relic-books");
  }

  @Test
  void 줄_상세_재련은_재료_내역_합이_목록_비용과_같고_시세가_없으면_PENDING이다() throws Exception {
    stubRefineOk();
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙업화");
    // 시세 예열 전: 기대 수량은 있고 단가·금액은 null, priceStatus PENDING.
    var pending = mapper.readTree(detail("EQUIPMENT_REFINE:0:21", "스펙업화").body()).path("data");
    assertThat(pending.at("/candidate/cost/status").asText()).isEqualTo("PENDING");
    assertThat(pending.path("materials")).isNotEmpty();
    for (var row : pending.path("materials")) {
      assertThat(row.path("priceStatus").asText()).isEqualTo("PENDING");
      assertThat(row.path("unitPrice").isNull()).isTrue();
      assertThat(row.path("gold").isNull()).isTrue();
    }
    assertThat(pending.at("/refine/fromStage").asInt()).isEqualTo(20);
    assertThat(pending.at("/refine/toStage").asInt()).isEqualTo(21);

    marketCache.saveRefiningMaterials(
        new com.loakraken.market.application.RefiningMaterialScan(
            Instant.parse("2026-10-12T02:00:00Z"),
            List.of(
                material(1, "운명의 파괴석", 100, "152"),
                material(2, "운명의 돌파석", 1, "4"),
                material(3, "아비도스 융화 재료", 1, "210"),
                material(4, "운명의 파편 주머니(소)", 1, "87"),
                material(5, "운명의 파편 주머니(대)", 1, "219"),
                material(6, "용암의 숨결", 1, "459"))),
        java.time.Duration.ofMinutes(5));
    var list =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙업화")).body())
            .at("/data/candidates");
    var response = detail("EQUIPMENT_REFINE:0:21", "스펙업화");
    assertThat(response.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-spec-up-detail-refine.json", response.body());
    SiteNames.assertAbsent(response.body());
    var data = mapper.readTree(response.body()).path("data");
    assertThat(data.path("candidate")).isEqualTo(find(list, "EQUIPMENT_REFINE:0:21"));
    assertThat(data.path("combatPowerAfter").decimalValue()).isEqualByComparingTo("3012.34");
    assertThat(data.at("/refine/breath").asText()).isIn("NONE", "OPTIMAL");
    assertThat(data.at("/refine/expectedAttempts").decimalValue()).isPositive();
    assertThat(data.at("/refine/firstAttemptSuccessRateBp").asInt()).isPositive();
    var sum = data.path("goldFee").decimalValue();
    for (var row : data.path("materials")) {
      assertThat(row.path("priceStatus").asText()).isEqualTo("OK");
      assertThat(row.path("priceBasis").asText()).isEqualTo("MARKET_MIN_UNIT");
      assertThat(row.path("icon").isNull()).isTrue();
      sum = sum.add(row.path("gold").decimalValue());
    }
    // 표시 값(소수 둘째 자리)의 합을 올림하면 목록 비용과 1골드 안쪽.
    long amount = data.at("/candidate/cost/amount").asLong();
    assertThat(Math.abs(sum.setScale(0, java.math.RoundingMode.CEILING).longValue() - amount))
        .isLessThanOrEqualTo(1);
    assertThat(data.path("market").isNull()).isTrue();
    org.mockito.Mockito.reset(simulator);
  }

  @Test
  void 줄_상세는_없는_후보면_404이고_id_형식이_틀리면_400이고_캐시가_없으면_CHARACTER_NOT_CACHED다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙캐시");
    var missing = detail("GEM_LEVEL:9:9", "스펙캐시");
    assertThat(missing.statusCode()).isEqualTo(404);
    ApiContractFixture.write("character-spec-up-detail-not-found.json", missing.body());
    assertThat(missing.body()).contains("SPEC_UP_CANDIDATE_NOT_FOUND");
    assertThat(detail("gem<9>", "스펙캐시").statusCode()).isEqualTo(400);
    var notCached = detail("GEM_LEVEL:0:9", "스펙없음");
    assertThat(notCached.statusCode()).isEqualTo(404);
    assertThat(notCached.body()).contains("CHARACTER_NOT_CACHED");
  }

  private HttpResponse<String> detail(String candidateId, String name) throws Exception {
    return get(
        "/api/v1/characters/spec-up/candidates/"
            + encode(candidateId).replace("+", "%20")
            + "?characterName="
            + encode(name));
  }

  @Test
  void KRAKEN을_요청해도_점수를_낼_수_없으면_효율_순으로_되돌리고_이유를_준다() throws Exception {
    // 이 테스트 컨텍스트는 크라켄 점수가 꺼져 있다(기본값).
    when(auctions.cachedGems()).thenReturn(gemCells(true));
    search("스펙캐시");
    var data =
        mapper
            .readTree(
                get("/api/v1/characters/spec-up?sort=KRAKEN&characterName=" + encode("스펙캐시"))
                    .body())
            .path("data");
    assertThat(data.path("sort").asText()).isEqualTo("EFFICIENCY");
    assertThat(data.path("krakenSortUnavailableReason").asText()).isEqualTo("DISABLED");
    assertThat(data.path("krakenScore").isNull()).isTrue();
    // 작열 포함 여부는 정렬과 따로: KRAKEN을 요청했으니 기본은 뺌, 실제 값을 돌려준다.
    assertThat(data.path("cooldownGemsIncluded").asBoolean()).isFalse();
    for (var candidate : data.path("candidates"))
      assertThat(candidate.path("deltaKrakenScore").isNull()).isTrue();
    var efficiency =
        mapper
            .readTree(get("/api/v1/characters/spec-up?characterName=" + encode("스펙캐시")).body())
            .path("data");
    assertThat(efficiency.path("cooldownGemsIncluded").asBoolean()).isTrue();
    assertThat(find(efficiency.path("candidates"), "GEM_LEVEL:0:9").path("gemType").asText())
        .isEqualTo("DAMAGE");
  }

  private void search(String name) throws Exception {
    when(detailsPort.fetch(anyString()))
        .thenAnswer(invocation -> fetched(invocation.getArgument(0)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(name)).statusCode())
        .isEqualTo(200);
  }

  private static List<GemCell> gemCells(boolean ready) {
    return gemCells(ready, java.util.Map.of());
  }

  /** prices: 레벨별 시세 덮어쓰기(거꾸로 시세 등). */
  private static List<GemCell> gemCells(boolean ready, java.util.Map<Integer, Long> prices) {
    var at = Instant.parse("2026-10-11T07:00:00Z");
    var cells = new ArrayList<GemCell>();
    for (var kind : List.of("겁화", "작열"))
      for (int level = 10; level >= 1; level--) {
        long price =
            prices.getOrDefault(
                level,
                level == 10
                    ? 3_000_000
                    : level == 9 ? 1_000_000 : level == 8 ? 400_000 : 10_000L * level);
        var cell = ready ? new AuctionCell(price, 5, at) : null;
        cells.add(
            new GemCell(
                kind,
                level,
                level + "레벨 " + kind + "의 보석",
                cell,
                null,
                ready ? MarketAuctionService.Status.READY : MarketAuctionService.Status.PENDING));
      }
    return cells;
  }

  private static JsonNode find(JsonNode candidates, String id) {
    for (var candidate : candidates) if (id.equals(candidate.path("id").asText())) return candidate;
    throw new AssertionError(id + " 후보가 없습니다");
  }

  /** 전투력 시뮬레이터 테스트와 같은 세팅(보석 8레벨 겁화, 스톤 보너스 1.50%, 완갑 1.00%). */
  private FetchedCharacter fetched(String name) {
    var profile =
        new CharacterProfile(
            name,
            SERVER,
            "버서커",
            70,
            new BigDecimal("1700"),
            new BigDecimal("3000"),
            null,
            null,
            null,
            null,
            List.of());
    var weapon =
        new CharacterLoadout.Equipment(
            "무기",
            name.contains("업화")
                ? "+20 운명의 업화 검"
                : name.contains("전율") ? "+20 운명의 전율 검" : "+20 테스트 무기",
            null,
            "고대",
            // 업화·전율 무기는 공식 툴팁처럼 상급 재련 단계(0)를 갖는다.
            name.contains("업화") || name.contains("전율")
                ? new CharacterLoadout.EquipmentDetail(
                    20, 90, 1700, 4, null, List.of(), List.of(), List.of(), List.of(), null,
                    List.of(), null, List.of(), 0)
                : new CharacterLoadout.EquipmentDetail(
                    20, 90, 1700, 4, null, List.of(), List.of(), List.of(), List.of()));
    var necklace =
        new CharacterLoadout.Equipment(
            "목걸이",
            "테스트 목걸이",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                80,
                null,
                4,
                null,
                List.of(),
                List.of(),
                List.of(new CharacterLoadout.PolishEffect("추가 피해", "+1.60%", EffectGrade.MID)),
                List.of()));
    var stone =
        new CharacterLoadout.Equipment(
            "어빌리티 스톤",
            "테스트 스톤",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                null,
                null,
                4,
                null,
                List.of(
                    new CharacterLoadout.EffectGroup(
                        "무작위 각인 효과", List.of("[원한] Lv.1", "[레벨 보너스] 기본 공격력 +1.50%"))),
                List.of(new CharacterLoadout.StoneEngraving("원한", 1)),
                List.of(),
                List.of()));
    var bracelet =
        new CharacterLoadout.Equipment(
            "팔찌",
            "테스트 팔찌",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                null,
                null,
                4,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(new CharacterLoadout.BraceletEffect("특화 +100", EffectGrade.LOW))));
    var armGuard =
        new CharacterLoadout.Equipment(
            "완갑",
            "+13 테스트 완갑",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                null,
                null,
                4,
                null,
                List.of(new CharacterLoadout.EffectGroup("추가 효과", List.of("기본 공격력 +1.00%"))),
                List.of(),
                List.of(),
                List.of()));
    var engravings =
        new CharacterLoadout.Engravings(
            List.of(),
            List.of(),
            List.of(
                new CharacterLoadout.PassiveEngraving(
                    1,
                    "유물",
                    3,
                    "원한",
                    // 원한 L3 S1 = 18 + 0.75 × 3 + 3 = 23.25(공식 설명 형식). 그 밖 캐릭터는 설명이 달라 UNSUPPORTED.
                    name.contains("각인") ? "적에게 주는 피해가 23.25% 증가한다." : "설명")));
    var gems =
        name.contains("보석정보없음")
            ? null
            : name.contains("저레벨")
                ? new CharacterLoadout.Gems(
                    List.of(new CharacterLoadout.Gem(0, "3레벨 겁화의 보석", null, 3, "희귀")),
                    new CharacterLoadout.GemEffects(
                        "",
                        List.of(
                            new CharacterLoadout.GemSkill(
                                0, "테스트 스킬", List.of("피해 9.60% 증가"), null, null))))
                : name.contains("빈칸")
                    ? new CharacterLoadout.Gems(
                        List.of(), new CharacterLoadout.GemEffects("", List.of()))
                    : new CharacterLoadout.Gems(
                        List.of(
                            new CharacterLoadout.Gem(
                                0,
                                // 광휘 보석(효과는 피해 증가), 이름에 "귀속"이 있으면 귀속 광휘.
                                name.contains("광휘")
                                    ? name.contains("귀속") ? "8레벨 광휘의 보석 (귀속)" : "8레벨 광휘의 보석"
                                    : "8레벨 겁화의 보석",
                                null,
                                8,
                                "고대",
                                List.of(),
                                null,
                                null,
                                null,
                                // 이름에 표시가 없어도 공식 툴팁 거래 줄이 귀속인 보석(#560).
                                name.contains("거래줄귀속") ? List.of("캐릭터 귀속됨") : List.of("거래가능"))),
                        new CharacterLoadout.GemEffects(
                            "기본 공격력 총합 : 0.80%",
                            List.of(
                                new CharacterLoadout.GemSkill(
                                    0,
                                    "테스트 스킬",
                                    List.of("피해 32.00% 증가"),
                                    "기본 공격력 0.80% 증가",
                                    null))));
    // 이름에 "포인트깨N"이 있으면 진화 140·도약 70(최대)에 깨달음 N(아크 패시브 포인트 줄 빼기 시험). 없으면 진화 100만.
    var enlightenment = java.util.regex.Pattern.compile("포인트깨(\\d+)").matcher(name);
    var arkPassive =
        enlightenment.find()
            ? new CharacterLoadout.ArkPassive(
                "깨달음",
                true,
                List.of(
                    new CharacterLoadout.PassivePoint("진화", 140, ""),
                    new CharacterLoadout.PassivePoint(
                        "깨달음", Integer.parseInt(enlightenment.group(1)), ""),
                    new CharacterLoadout.PassivePoint("도약", 70, "")),
                List.of())
            : new CharacterLoadout.ArkPassive(
                "진화", true, List.of(new CharacterLoadout.PassivePoint("진화", 100, "")), List.of());
    var arkGrid =
        new CharacterLoadout.ArkGrid(
            List.of(new CharacterLoadout.GridSlot(0, null, "질서의 해 코어", 17, "유물", List.of())),
            List.of());
    var loadout =
        new CharacterLoadout(
            List.of(weapon, necklace, stone, bracelet, armGuard),
            engravings,
            gems,
            null,
            arkPassive,
            arkGrid,
            List.of());
    return new FetchedCharacter(
        CharacterTestFixture.details(profile, loadout, List.of()), "{}", "[]");
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static boolean absent(JsonNode node) {
    return node.isNull() || node.isMissingNode();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
