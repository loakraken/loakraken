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
 * 아바타 등급과 방어구 재련을 한 요청에 넣는 섞인 경우(명세 §2 섞인 규칙: 재련 모델이 새 mS로 S 항을 다시 쌓음). 방어구 재련 전투력은 방어구 전투력 문이 켜져
 * 있을 때만 계산하므로(운영 11-28부터 켬) 이 시험만 그 스위치를 켠다. 실제 원문(2026-11-29, 중립 이름): 투구 +23 → +24와 네 부위 영웅을 함께 =
 * 3,385.20(계산 검증 비교 기준 확인 §4i, 두 순서 모두 0.00). 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "combat-power-sim.enabled=true",
      "combat-power-sim.avatar-grade.enabled=true",
      "spec-up.armor-cp-gate.enabled=true"
    })
class SimulateAvatarGradeArmorGateIntegrationTest {
  private static final String SERVER = "아바타방어구서버";
  private static final String DEALER = "아바타방어구딜러";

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
    var keys = redis.keys("*아바타방어구*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 투구_재련과_네_부위_영웅을_함께_바꾸면_비교_기준과_같다() throws Exception {
    var raw =
        mapper.readTree(
            new ClassPathResource("combat-power/avatar-grade-mid-20261129.json")
                .getContentAsString(StandardCharsets.UTF_8));
    var body = search(raw);
    var equipment = mapper.readTree(body).at("/data/loadout/equipment");
    String helmet = null;
    for (int i = 0; i < equipment.size(); i++)
      if ("투구".equals(equipment.get(i).path("type").asString())) {
        assertThat(equipment.get(i).at("/detail/refineLevel").asInt()).isEqualTo(23);
        helmet = "{\"kind\":\"EQUIPMENT_REFINE\",\"index\":" + i + ",\"refine\":24}";
      }
    assertThat(helmet).isNotNull();
    var all = "{\"kind\":\"AVATAR_GRADE\",\"part\":\"ALL\",\"grade\":\"HERO\"}";
    for (var changes : List.of("[" + helmet + "," + all + "]", "[" + all + "," + helmet + "]")) {
      var result = data(simulate(changes));
      assertThat(result.path("partial").asBoolean()).as(changes + " " + result).isFalse();
      assertThat(result.path("after").decimalValue().subtract(new BigDecimal("3385.20")).abs())
          .as(changes + " " + result.path("after"))
          .isLessThanOrEqualTo(new BigDecimal("0.01"));
    }
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return mapper.readTree(response.body()).path("data");
  }

  private String search(JsonNode raw) throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var profile =
        new CharacterProfile(
            DEALER,
            SERVER,
            raw.at("/ArmoryProfile/CharacterClassName").asString(),
            70,
            new BigDecimal("1770.00"),
            new BigDecimal(raw.at("/ArmoryProfile/CombatPower").asString().replace(",", "")),
            null,
            null,
            null,
            null,
            stats(raw));
    var details = CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    정리();
    var response = get("/api/v1/characters/search?characterName=" + encode(DEALER));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return response.body();
  }

  /** 원문 프로필 특성(툴팁의 글꼴 태그는 수집 경로처럼 뗀다). */
  private static List<CharacterProfile.Stat> stats(JsonNode raw) {
    var stats = new java.util.ArrayList<CharacterProfile.Stat>();
    for (var stat : raw.path("ArmoryProfile").path("Stats")) {
      var tooltip = new java.util.ArrayList<String>();
      for (var line : stat.path("Tooltip")) tooltip.add(line.asString().replaceAll("<[^>]*>", ""));
      stats.add(
          new CharacterProfile.Stat(
              stat.path("Type").asString(), stat.path("Value").asString(), tooltip));
    }
    return stats;
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> simulate(String changes) throws Exception {
    var body = "{\"characterName\": \"" + DEALER + "\", \"changes\": " + changes + "}";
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
