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
import com.loakraken.specup.domain.SpecUpCost;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서포터 코어 젬 교체 비용(PM 총괄·계산 검증 12-04). 서포터는 시뮬레이터 전투력이 없어(역할 이유 UNSUPPORTED) 교체를 성공한 끝의 기대 Δ서포터 점수로
 * 고르고, 비용 식은 딜러와 같다. 코어 줄 비용은 CORE_GEM_SWAP_EXPECTED_SUPPORT(서포터 기준 문장)이고 KRAKEN 정렬에서만 ① 10만 골드당
 * 순위에 든다. 시세가 없으면 예전처럼 CORE_COST_UNCONFIRMED. 기준 원문 l07(바드)에 젬 교체 순위 시험과 같은 모양의 질서의 해 코어(18P, 툴팁 값
 * 있음)를 넣는다. 공식 호출 0.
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
class SpecUpSupportCoreSwapIntegrationTest {
  private static final String SERVER = "서폿코어서버";
  private static final String NAME = "서폿코어";
  private static final String CORE = "질서의 해 코어 : 브레이브 엑센트";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  @MockitoBean ArkGridGemPriceService gemPrices;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    for (var pattern : List.of("*서폿코어*", "spec-up*")) {
      var keys = redis.keys(pattern);
      if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }
  }

  @Test
  void 젬_시세가_있으면_서포터_코어_줄이_교체_비용과_기대_Δ서포터_점수를_받고_KRAKEN에서만_순위에_든다() throws Exception {
    prices(true);
    search();
    var kraken = guide("KRAKEN");
    assertThat(kraken.path("krakenScoreRole").asString()).isEqualTo("SUPPORT");
    var cores = new ArrayList<JsonNode>();
    for (var row : kraken.path("candidates"))
      if ("ARK_GRID_CORE".equals(row.path("kind").asString())) cores.add(row);
    assertThat(cores).isNotEmpty();
    var priced =
        cores.stream()
            .filter(row -> "CORE_GEM_SWAP_EXPECTED_SUPPORT".equals(row.at("/cost/code").asString()))
            .toList();
    assertThat(priced).as(cores.toString()).isNotEmpty();
    for (var row : priced) {
      var id = row.path("id").asString();
      // 서포터: 전투력은 역할 이유로 UNSUPPORTED 그대로(전투력 Δ 없음).
      assertThat(row.path("status").asString()).as(id).isEqualTo("UNSUPPORTED");
      assertThat(row.path("deltaCombatPower").isNull()).as(id).isTrue();
      assertThat(row.at("/cost/status").asString()).as(id).isEqualTo("OK");
      assertThat(row.at("/cost/amount").asLong()).as(id).isPositive();
      assertThat(row.at("/cost/pheonCount").decimalValue()).as(id).isPositive();
      assertThat(row.at("/cost/basis").asString())
          .as(id)
          .isEqualTo(SpecUpCost.CORE_GEM_SWAP_SUPPORT_BASIS)
          .doesNotContain("전투력");
      assertThat(row.path("coreGemSwap").isObject()).as(id).isTrue();
      assertThat(row.path("deltaKrakenScore").isNull()).as(id).isFalse();
      var delta = row.path("deltaKrakenScore").decimalValue();
      if (delta.signum() > 0) {
        // ①: 10만 골드당 = 반올림 전 Δ ÷ 비용 × 100,000(응답 Δ는 둘째 자리 반올림).
        var per100k = row.path("krakenScorePer100kGold");
        assertThat(per100k.isNull()).as(id).isFalse();
        var cost = row.at("/cost/amount").asLong();
        var expected =
            delta
                .multiply(BigDecimal.valueOf(100_000))
                .divide(BigDecimal.valueOf(cost), 2, RoundingMode.HALF_UP);
        var tolerance =
            BigDecimal.valueOf(500)
                .divide(BigDecimal.valueOf(cost), 4, RoundingMode.UP)
                .add(new BigDecimal("0.01"));
        assertThat(per100k.decimalValue().subtract(expected).abs())
            .as(id)
            .isLessThanOrEqualTo(tolerance);
      } else assertThat(row.path("krakenScorePer100kGold").isNull()).as(id).isTrue();
    }
    // 적어도 한 줄은 이득이 있어 ① 순위에 든다(이 코어는 18P, 목표 19·20).
    assertThat(priced).anyMatch(row -> !row.path("krakenScorePer100kGold").isNull());

    // EFFICIENCY: 서포터 줄은 전투력이 없어 효율이 없다(꼬리 그대로).
    for (var row : guide("EFFICIENCY").path("candidates"))
      if ("ARK_GRID_CORE".equals(row.path("kind").asString()))
        assertThat(row.path("combatPowerPer10kGold").isNull())
            .as(row.path("id").asString())
            .isTrue();
  }

  @Test
  void 젬_시세가_없으면_서포터_코어_줄은_예전처럼_비용_미확정이다() throws Exception {
    prices(false);
    search();
    var cores = new ArrayList<JsonNode>();
    for (var row : guide("KRAKEN").path("candidates"))
      if ("ARK_GRID_CORE".equals(row.path("kind").asString())) cores.add(row);
    assertThat(cores).isNotEmpty();
    for (var row : cores) {
      assertThat(row.at("/cost/code").asString()).isNotEqualTo("CORE_GEM_SWAP_EXPECTED_SUPPORT");
      assertThat(row.path("coreGemSwap").isMissingNode() || row.path("coreGemSwap").isNull())
          .as(row.path("id").asString())
          .isTrue();
    }
  }

  private void prices(boolean present) {
    when(auctions.cachedGems()).thenReturn(List.of());
    var missing =
        new MarketAuctionService.PolishPrice(MarketAuctionService.PolishStatus.MISSING, null, null);
    when(auctions.polishPrice(any(), any(), any())).thenReturn(missing);
    when(auctions.cachedPolishPrice(any(), any())).thenReturn(missing);
    var at = Instant.parse("2026-12-04T06:00:00Z");
    var rows = new ArrayList<ArkGridGemPriceService.Price>();
    if (present) {
      long id = 1;
      for (var type : List.of("안정", "견고", "불변", "침식", "왜곡", "붕괴")) {
        rows.add(new ArkGridGemPriceService.Price(id++, type, "영웅", 300_000, at));
        rows.add(new ArkGridGemPriceService.Price(id++, type, "희귀", 40_000, at));
      }
    }
    when(gemPrices.cachedPrices()).thenReturn(rows);
  }

  /** l07(바드) 원문 + 툴팁 값이 있는 질서의 해 코어 하나(18P, 공급 의지력 17, 젬 필요 의지력 3+4+3+7, 서포터 옵션). */
  private void search() throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/l07.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            "바드",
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
        new CharacterLoadout(
            old.equipment(),
            old.engravings(),
            old.gems(),
            old.cards(),
            old.arkPassive(),
            grid(),
            old.skills());
    var details = CharacterTestFixture.details(profile, loadout, List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(NAME)).statusCode())
        .isEqualTo(200);
  }

  private static CharacterLoadout.ArkGrid grid() {
    var gems =
        List.of(
            gem(0, 4, 3, 8, 5, "질서의 젬 : 안정", "아군 피해 강화", 3, "낙인력", 1),
            gem(1, 4, 4, 8, 4, "질서의 젬 : 안정", "아군 피해 강화", 2, "낙인력", 5),
            gem(2, 4, 3, 9, 6, "질서의 젬 : 견고", "아군 피해 강화", 3, "아군 공격 강화", 2),
            gem(3, 6, 7, 10, 3, "질서의 젬 : 불변", "낙인력", 4, "아군 공격 강화", 3));
    var core =
        new CharacterLoadout.GridSlot(
            0,
            null,
            CORE,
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
            "질서",
            point + 11,
            will,
            baseWill,
            efficiency,
            point,
            List.of(
                new CharacterLoadout.GemOption(first, firstLevel, null, null),
                new CharacterLoadout.GemOption(second, secondLevel, null, null))));
  }

  private JsonNode guide(String sort) throws Exception {
    var response =
        get("/api/v1/characters/spec-up?sort=" + sort + "&limit=200&characterName=" + encode(NAME));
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

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
