package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.MarketAuctionService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 스펙업 비용에서 가진 재련 재료를 0골드로 세기(freeCurrencies, #1157). 파라미터가 없으면 지금과 같다(필드도 없음). 묶음을 고르면 그 재료 1개 값만
 * 0이 되고(골드는 그대로), 목록 비용과 줄 상세 내역이 같은 값으로 맞는다. 모르는 값·같은 값 두 번은 400. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"spec-up.enabled=true", "kraken-score.enabled=true"})
class SpecUpFreeCurrencyIntegrationTest {
  private static final String SERVER = "재화가치서버";
  private static final String NAME = "재화가치";
  private static final String ALL =
      "SHARD,LAVA_BREATH,GLACIER_BREATH,BOOK,FUSION,DESTRUCTION,GUARDIAN,LEAPSTONE";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry meters;
  @Autowired com.loakraken.market.application.MarketCache marketCache;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*재화가치*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
    redis.delete("market:v1:refining-materials");
  }

  @Test
  void 파라미터가_없으면_필드가_없고_묶음을_고르면_정렬해_되돌려_준다() throws Exception {
    setUp();
    double used = freeCount("list");
    var plain = get(list(null));
    assertThat(plain.statusCode()).as(plain.body()).isEqualTo(200);
    assertThat(mapper.readTree(plain.body()).path("data").has("freeCurrencies")).isFalse();
    assertThat(freeCount("list")).isEqualTo(used);
    var free = data(get(list("GUARDIAN,LAVA_BREATH")));
    assertThat(free.path("freeCurrencies").toString()).isEqualTo("[\"LAVA_BREATH\",\"GUARDIAN\"]");
    // 쓴 요청만 센다(태그는 endpoint 하나, 조합은 태그로 두지 않음).
    assertThat(freeCount("list")).isEqualTo(used + 1);
  }

  private double freeCount(String endpoint) {
    var counter =
        meters.find("loakraken.spec_up.free_currencies").tag("endpoint", endpoint).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void 모든_재료를_고르면_재련_비용은_골드뿐이고_줄_상세와_같다() throws Exception {
    setUp();
    var plain = refineCosts(data(get(list(null))));
    var free = refineCosts(data(get(list(ALL))));
    assertThat(plain).isNotEmpty();
    assertThat(free.keySet()).isEqualTo(plain.keySet());
    for (var id : plain.keySet()) {
      assertThat(free.get(id)).as(id).isLessThan(plain.get(id));
      // 줄 상세: 같은 값으로 만든 목록과 금액이 맞아야 200(#554). 재료 몫이 모두 0이라 비용 = 골드 수수료(올림).
      var detail = get(detail(id, ALL));
      assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
      var body = mapper.readTree(detail.body()).path("data");
      for (var material : body.path("materials"))
        assertThat(material.path("gold").decimalValue()).as(id + " " + material).isZero();
      double gold = body.path("goldFee").asDouble();
      assertThat((double) free.get(id)).as(id + " 골드").isBetween(gold - 0.01, gold + 1);
    }
  }

  @Test
  void 묶음_하나는_그_재료만_0으로_센다() throws Exception {
    setUp();
    var plain = refineCosts(data(get(list(null))));
    var lava = refineCosts(data(get(list("LAVA_BREATH"))));
    var all = refineCosts(data(get(list(ALL))));
    for (var id : plain.keySet()) {
      // 숨결은 시도마다 고르는 재료라 0이면 더 쓰고 비용은 같거나 줄어든다. 다른 재료 몫은 남는다.
      assertThat(lava.get(id)).as(id).isLessThanOrEqualTo(plain.get(id));
      assertThat(lava.get(id)).as(id).isGreaterThan(all.get(id));
    }
  }

  @Test
  void 모르는_값과_같은_값_두_번은_400이다() throws Exception {
    setUp();
    var name = URLEncoder.encode(NAME, StandardCharsets.UTF_8);
    for (var value : List.of("SILVER", "GOLD", "shard", "SHARD,SHARD", "SHARD,", ",SHARD", "")) {
      var encoded = URLEncoder.encode(value, StandardCharsets.UTF_8);
      // 네 API 같은 규칙(보안 #1162). 400 본문은 고정 문구 — 보낸 값을 되돌려 보이지 않는다.
      for (var path :
          List.of(
              list(value),
              detail("EQUIPMENT_REFINE:0:20", value),
              "/api/v1/characters/spec-up/path?characterName="
                  + name
                  + "&freeCurrencies="
                  + encoded,
              "/api/v1/characters/spec-up/goal?characterName="
                  + name
                  + "&targetCombatPower=5000&freeCurrencies="
                  + encoded)) {
        var response = get(path);
        assertThat(response.statusCode()).as(path).isEqualTo(400);
        assertThat(mapper.readTree(response.body()).path("code").asText())
            .isEqualTo("INVALID_REQUEST");
        if (!value.isEmpty() && !value.equals("SHARD,") && !value.equals(",SHARD"))
          assertThat(response.body()).as(path).doesNotContain(value);
      }
    }
  }

  @Autowired com.loakraken.refining.domain.AdvancedRefineRules advancedRules;

  /**
   * 코드 리뷰 #1162 P1: BOOK은 상급 재련 책('장인의 야금술·재봉술 : n단계')도 0으로 센다 — 시세가 없던 이름도 0으로 넣는다. 상급 재련 비용(스위치를
   * 켰을 때 스펙업이 쓰는 계산)이 책 값을 손으로 0으로 둔 것과 같고, 책 값이 있을 때보다 크지 않다.
   */
  @Test
  void BOOK은_상급_재련_책도_0으로_세고_상급_재련_비용이_책_0과_같다() {
    var prices = new java.util.HashMap<String, BigDecimal>();
    prices.put("운명의 수호석", new BigDecimal("0.6"));
    prices.put("운명의 파괴석", new BigDecimal("1.52"));
    prices.put("운명의 돌파석", new BigDecimal("4"));
    prices.put("아비도스 융화 재료", new BigDecimal("210"));
    prices.put("운명의 파편", new BigDecimal("0.5"));
    prices.put("빙하의 숨결", new BigDecimal("180"));
    prices.put("용암의 숨결", new BigDecimal("459"));
    var books = new ArrayList<String>();
    for (int step = 1; step <= 4; step++) {
      books.add("장인의 야금술 : " + step + "단계");
      books.add("장인의 재봉술 : " + step + "단계");
    }
    // 시세가 없던 책도 0으로 들어간다.
    var inserted =
        com.loakraken.specup.domain.FreeCurrency.apply(
            Map.copyOf(prices), java.util.Set.of(com.loakraken.specup.domain.FreeCurrency.BOOK));
    for (var book : books) assertThat(inserted.get(book)).as(book).isEqualByComparingTo("0");
    for (var book : books) prices.put(book, new BigDecimal("3000"));
    var free =
        com.loakraken.specup.domain.FreeCurrency.apply(
            Map.copyOf(prices), java.util.Set.of(com.loakraken.specup.domain.FreeCurrency.BOOK));
    var manual = new java.util.HashMap<>(prices);
    for (var book : books) manual.put(book, BigDecimal.ZERO);
    for (var type : List.of("WEAPON", "ARMOR")) {
      var priced =
          com.loakraken.refining.domain.AdvancedRefineCost.expected(
              advancedRules, type, 0, 40, prices::get);
      var withFree =
          com.loakraken.refining.domain.AdvancedRefineCost.expected(
              advancedRules, type, 0, 40, free::get);
      var zero =
          com.loakraken.refining.domain.AdvancedRefineCost.expected(
              advancedRules, type, 0, 40, manual::get);
      assertThat(withFree).as(type).isNotNull();
      assertThat(withFree.expectedGold()).as(type).isEqualByComparingTo(zero.expectedGold());
      assertThat(withFree.expectedGold()).as(type).isLessThanOrEqualTo(priced.expectedGold());
    }
    // 시장 품목·골드는 그대로(책만 0).
    assertThat(free.get("운명의 파괴석")).isEqualByComparingTo("1.52");
  }

  /** EQUIPMENT_REFINE 줄의 비용(OK인 것만). */
  private static Map<String, Long> refineCosts(JsonNode data) {
    var costs = new LinkedHashMap<String, Long>();
    for (var candidate : data.path("candidates"))
      if (candidate.path("id").asText().startsWith("EQUIPMENT_REFINE:")
          && "OK".equals(candidate.at("/cost/status").asText()))
        costs.put(candidate.path("id").asText(), candidate.at("/cost/amount").asLong());
    return costs;
  }

  private String list(String free) {
    return "/api/v1/characters/spec-up?limit=200&characterName="
        + URLEncoder.encode(NAME, StandardCharsets.UTF_8)
        + (free == null
            ? ""
            : "&freeCurrencies=" + URLEncoder.encode(free, StandardCharsets.UTF_8));
  }

  private String detail(String id, String free) {
    return "/api/v1/characters/spec-up/candidates/"
        + URLEncoder.encode(id, StandardCharsets.UTF_8)
        + "?characterName="
        + URLEncoder.encode(NAME, StandardCharsets.UTF_8)
        + (free == null
            ? ""
            : "&freeCurrencies=" + URLEncoder.encode(free, StandardCharsets.UTF_8));
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return mapper.readTree(response.body()).path("data");
  }

  private void setUp() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            "블레이드",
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
    assertThat(
            get("/api/v1/characters/search?characterName="
                    + URLEncoder.encode(NAME, StandardCharsets.UTF_8))
                .statusCode())
        .isEqualTo(200);
    marketCache.saveRefiningMaterials(
        new com.loakraken.market.application.RefiningMaterialScan(
            Instant.parse("2026-11-29T00:00:00Z"),
            List.of(
                material(1, "운명의 파괴석", 100, "152"),
                material(2, "운명의 수호석", 100, "60"),
                material(3, "운명의 돌파석", 1, "4"),
                material(4, "아비도스 융화 재료", 1, "210"),
                material(5, "운명의 파편 주머니(소)", 1, "87"),
                material(6, "운명의 파편 주머니(중)", 1, "150"),
                material(7, "운명의 파편 주머니(대)", 1, "219"),
                material(8, "용암의 숨결", 1, "459"),
                material(9, "빙하의 숨결", 1, "180"),
                material(10, "운명의 파괴석 결정", 100, "450"),
                material(11, "운명의 수호석 결정", 100, "180"),
                material(12, "위대한 운명의 돌파석", 1, "40"),
                material(13, "상급 아비도스 융화 재료", 1, "520"))),
        java.time.Duration.ofMinutes(5));
  }

  private static com.loakraken.market.domain.MarketPrice material(
      long id, String name, int bundle, String currentMin) {
    return new com.loakraken.market.domain.MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }

  private static List<MarketAuctionService.GemCell> gemCells() {
    var at = Instant.parse("2026-11-29T00:00:00Z");
    var cells = new ArrayList<MarketAuctionService.GemCell>();
    for (var kind : List.of("겁화", "작열"))
      for (int level = 10; level >= 1; level--) {
        long price =
            level == 10
                ? 3_000_000
                : level == 9 ? 1_000_000 : level == 8 ? 400_000 : 10_000L * level;
        cells.add(
            new MarketAuctionService.GemCell(
                kind,
                level,
                level + "레벨 " + kind + "의 보석",
                new AuctionCell(price, 5, at),
                null,
                MarketAuctionService.Status.READY,
                false));
      }
    return cells;
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .header("X-Forwarded-For", "203.0.113.51")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
