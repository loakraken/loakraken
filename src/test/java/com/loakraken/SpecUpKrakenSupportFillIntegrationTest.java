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
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 서포터 빈 보석 칸 채우기(계산 검증 12-01 W-SO P1·P2, PM 총괄 (a)). 서포터 점수식은 이름이 정해진 스킬(공증 A·B, 아피강 묶음)의 피해 보석 레벨을
 * 읽는다. 그래서 서포터는 그 스킬을 넣어 보고 점수로 고른다. 기준 서포터 원문(l07, 모든 칸 10레벨)에서 음파 진동 피해 보석을 빼면, 채우기가 음파 진동에 넣는다고
 * 보고 셈해 KRAKEN 추천 순서 마지막 점수가 원래 캐릭터와 같아진다(10레벨로 되돌리면 원래 캐릭터). 목록의 빈 칸 줄 Δ크라켄 점수는 추천 순서가 같은 칸을 처음 채울
 * 때의 Δ와 같다. 공식 호출 0.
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
class SpecUpKrakenSupportFillIntegrationTest {
  private static final String SERVER = "서폿채우기서버";
  private static final String NAME = "서폿채우기";
  private static final String SKILL = "음파 진동";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*서폿채우기*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 서포터_빈_칸은_점수식이_읽는_스킬에_넣어_보고_고른다() throws Exception {
    prices();
    search(false);
    var real = path();
    assertThat(real.path("krakenScoreRole").asText()).isEqualTo("SUPPORT");
    var realFinal = real.path("finalKrakenScore").decimalValue();

    정리();
    search(true);
    var synthetic = path();
    assertThat(synthetic.path("krakenScoreRole").asText()).isEqualTo("SUPPORT");
    // 음파 진동 10레벨 피해 보석을 빼서 점수가 내려간다.
    assertThat(synthetic.path("krakenScore").decimalValue())
        .isLessThan(real.path("krakenScore").decimalValue());

    JsonNode first = null;
    var fills = new ArrayList<JsonNode>();
    for (var step : synthetic.path("steps"))
      if (step.path("candidateId").asText().startsWith("GEM_LEVEL:0:")) {
        if (first == null) first = step;
        fills.add(step);
      }
    assertThat(fills).as(synthetic.path("steps").toString()).isNotEmpty();
    // 채우기가 음파 진동에 넣는다고 보고 셈한다(기본 공격력만이 아님).
    for (var fill : fills)
      assertThat(fill.path("krakenScoreNote").asText())
          .isEqualTo("크라켄 점수는 이 보석을 " + SKILL + "에 넣는다고 보고 셈해요.");
    assertThat(fills.getLast().path("to").asText()).startsWith("10레벨");
    // 10레벨로 되돌리면 원래 캐릭터라, 같은 추천 순서 끝 점수다.
    assertThat(synthetic.path("finalKrakenScore").decimalValue()).isEqualByComparingTo(realFinal);

    // 목록 KRAKEN: 빈 칸 줄은 이유 대신 Δ크라켄 점수를 주고, 추천 순서가 처음 채운 단계와 같은 줄이면 같은 Δ다(첫 단계일 때).
    var list = guide();
    JsonNode row = null;
    for (var candidate : list.path("candidates"))
      if (candidate.path("emptySlot").asBoolean(false)) {
        assertThat(candidate.path("krakenScoreReasonCode").isNull())
            .as(candidate.toString())
            .isTrue();
        assertThat(candidate.path("deltaKrakenScore").decimalValue())
            .as(candidate.path("id").asText())
            .isPositive();
        if (candidate.path("id").asText().equals(first.path("candidateId").asText()))
          row = candidate;
      }
    assertThat(row).as(first.toString()).isNotNull();
    if (first.path("order").asInt() == 1)
      assertThat(row.path("deltaKrakenScore").decimalValue())
          .isEqualByComparingTo(first.path("deltaKrakenScore").decimalValue());
    SiteNames.assertAbsent(list.toString());
  }

  /**
   * 계산 시간(#1222·#1228 기준 유지, PM 총괄 12-01): 서포터 채우기는 기억을 쓰지 않고 후보가 직업마다 두셋이라, 빈 칸이 있는 서포터 KRAKEN 추천
   * 순서(30단계)를 캐시 없이 20번 재도 p95가 1초 안이다.
   */
  @Test
  void 서포터_빈_칸_추천_순서는_캐시_없이도_1초_안이다() throws Exception {
    prices();
    search(true);
    path();
    var millis = new ArrayList<Long>();
    for (int i = 0; i < 20; i++) {
      // 앞 요청이 남긴 추천 순서 캐시를 지운다(지울 것이 있어야 캐시 없이 잰 것이다).
      var keys = redis.keys("spec-up:v2:path:*서폿채우기*");
      assertThat(keys).isNotEmpty();
      redis.delete(keys);
      long start = System.nanoTime();
      path();
      millis.add((System.nanoTime() - start) / 1_000_000);
    }
    millis.sort(Long::compare);
    long p50 = millis.get(9);
    long p95 = millis.get(18);
    System.out.println(
        "[measure] support KRAKEN path 20회 p50="
            + p50
            + "ms p95="
            + p95
            + "ms max="
            + millis.getLast()
            + "ms");
    assertThat(p95).isLessThan(1_000);
  }

  private void prices() {
    var at = Instant.parse("2026-11-15T05:00:00Z");
    var cells = new ArrayList<MarketAuctionService.GemCell>();
    for (int level = 1; level <= 10; level++)
      cells.add(
          new MarketAuctionService.GemCell(
              "겁화",
              level,
              level + "레벨 겁화의 보석",
              new com.loakraken.market.application.AuctionPort.AuctionCell(
                  10_000L * level * level, 5, at),
              null,
              MarketAuctionService.Status.READY));
    when(auctions.cachedGems()).thenReturn(cells);
  }

  /** removeSonic이면 음파 진동 피해 보석(보석·효과 줄 둘 다)을 뺀다. */
  private void search(boolean removeSonic) throws Exception {
    var raw =
        (ObjectNode)
            mapper
                .readTree(
                    new ClassPathResource("kraken-score/l07.json")
                        .getContentAsString(StandardCharsets.UTF_8))
                .path("raw");
    if (removeSonic) {
      var gem = raw.path("ArmoryGem");
      var skills = (ArrayNode) gem.path("Effects").path("Skills");
      Integer slot = null;
      for (int i = skills.size() - 1; i >= 0; i--) {
        var skill = skills.get(i);
        if (SKILL.equals(skill.path("Name").asText())
            && !skill.path("Description").toString().contains("재사용")) {
          slot = skill.path("GemSlot").asInt();
          skills.remove(i);
        }
      }
      assertThat(slot).isEqualTo(0);
      var gems = (ArrayNode) gem.path("Gems");
      for (int i = gems.size() - 1; i >= 0; i--)
        if (gems.get(i).path("Slot").asInt() == slot) gems.remove(i);
      assertThat(gems.size()).isEqualTo(10);
    }
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            "바드",
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("3000.00"),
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

  private JsonNode path() throws Exception {
    var response =
        get("/api/v1/characters/spec-up/path?sort=KRAKEN&limit=30&characterName=" + encode(NAME));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    var data = mapper.readTree(response.body()).path("data");
    assertThat(data.path("sort").asText()).isEqualTo("KRAKEN");
    return data;
  }

  private JsonNode guide() throws Exception {
    var response =
        get("/api/v1/characters/spec-up?sort=KRAKEN&limit=200&characterName=" + encode(NAME));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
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
