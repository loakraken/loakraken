package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterErrorCode;
import com.loakraken.character.application.CharacterException;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "character.snapshots.enabled=true")
class CharacterSearchIntegrationTest {
  private static final String NAME = "통합테스트캐릭터";
  private static final String KEY = "character:v11:" + NAME + ":summary";
  @LocalServerPort private int port;
  @Autowired private StringRedisTemplate redis;
  @Autowired private JsonMapper mapper;
  @Autowired private JdbcClient jdbc;
  @Autowired private com.loakraken.character.application.CharacterCardPort cardPort;
  @MockitoBean private CharacterDetailsPort detailsPort;

  @BeforeEach
  @AfterEach
  void 캐시_정리() {
    redis.delete(KEY);
    redis.delete("character:v2:" + NAME + ":summary");
    redis.delete("character:v3:" + NAME + ":summary");
    redis.delete("character:v4:" + NAME + ":summary");
    redis.delete("character:v5:" + NAME + ":summary");
    redis.delete("character:v6:" + NAME + ":summary");
    redis.delete("character:v7:" + NAME + ":summary");
    redis.delete("character:v8:" + NAME + ":summary");
    redis.delete("character:v11:" + NAME + ":armory");
    redis.delete("character:v1:" + NAME + ":siblings");
    redis.delete("character:v1:" + NAME + ":missing");
    jdbc.sql(
            "DELETE FROM character_title_observation WHERE character_id IN (SELECT character_id FROM characters WHERE character_name = :name)")
        .param("name", NAME)
        .update();
    jdbc.sql(
            "DELETE FROM character_observation WHERE character_id IN (SELECT character_id FROM characters WHERE character_name = :name)")
        .param("name", NAME)
        .update();
    jdbc.sql(
            "DELETE FROM character_snapshot WHERE character_id IN (SELECT character_id FROM characters WHERE character_name = :name)")
        .param("name", NAME)
        .update();
    jdbc.sql("DELETE FROM characters WHERE character_name = :name").param("name", NAME).update();
  }

  @Test
  void 검색_결과를_Valkey에_저장하고_재조회에서_같은_수집시각을_반환한다() throws Exception {
    when(detailsPort.fetch(NAME))
        .thenAnswer(
            invocation -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return profile();
            });
    var first = request("/api/v1/characters/search?characterName=" + encode(NAME));
    var second = request("/api/v1/characters/search?characterName=" + encode(NAME));
    assertThat(first.statusCode()).isEqualTo(200);
    ApiContractFixture.write("character-search.json", first.body());
    assertThat(second.body()).isEqualTo(first.body());
    assertThat(
            jdbc.sql(
                    "SELECT COUNT(*) FROM character_observation o JOIN characters c ON c.character_id = o.character_id WHERE c.character_name = :name")
                .param("name", NAME)
                .query(Long.class)
                .single())
        .isEqualTo(1);
    var result = mapper.readTree(first.body());
    assertThat(result.path("code").asText()).isEqualTo("CHARACTER_SEARCH_SUCCESS");
    assertThat(result.at("/data/characterName").asText()).isEqualTo(NAME);
    assertThat(result.at("/data/itemLevel").decimalValue()).isEqualByComparingTo("1700.5");
    assertThat(result.at("/data/fetchedAt").asText()).isNotBlank();
    var fetchedAt = java.time.Instant.parse(result.at("/data/fetchedAt").asText());
    var refreshAt = java.time.Instant.parse(result.at("/data/refreshAvailableAt").asText());
    assertThat(java.time.Duration.between(fetchedAt, refreshAt))
        .isBetween(java.time.Duration.ofMinutes(5), java.time.Duration.ofMinutes(5).plusSeconds(1));
    assertThat(result.at("/data/loadout/equipment/0/name").asText()).isEqualTo("테스트 무기");
    assertThat(result.at("/data/loadout/gems").isNull()).isTrue();
    assertThat(result.at("/data/siblings").isArray()).isTrue();
    assertThat(result.at("/data/analysis/equipmentCount").intValue()).isEqualTo(1);
    assertThat(result.at("/data/analysis/equipment/detailUnavailableCount").intValue())
        .isEqualTo(1);
    assertThat(result.at("/data/analysis/equipment/averageQuality").isNull()).isTrue();
    assertThat(result.at("/data/loadout/equipment/0/detail").isNull()).isTrue();
    assertThat(result.at("/data/analysis/gems").isNull()).isTrue();
    assertThat(result.at("/data/analysis/diagnostics/ruleVersion").asText())
        .isEqualTo("observed-v3");
    for (var finding : result.at("/data/analysis/diagnostics/findings")) {
      assertThat(result.at(finding.path("evidencePath").asText()).isMissingNode()).isFalse();
    }
    assertThat(redis.getExpire(KEY)).isBetween(1L, 300L);
    verify(detailsPort, times(1)).fetch(NAME);
    assertThat(
            jdbc.sql(
                    "SELECT count(*) FROM character_snapshot s JOIN characters c USING (character_id) WHERE c.character_name = :name")
                .param("name", NAME)
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    assertThat(first.body()).doesNotContain("armoryJson", "siblingsJson", "원본툴팁");
    assertThat(redis.opsForValue().get(KEY)).doesNotContain("armoryJson", "siblingsJson", "원본툴팁");
  }

  @Test
  void 잘못된_캐릭터명은_외부_호출_전에_400을_반환한다() throws Exception {
    for (String query :
        List.of(
            "",
            "?characterName=",
            "?characterName=" + encode("../test"),
            "?characterName=" + "a".repeat(65))) {
      var response = request("/api/v1/characters/search" + query);
      assertThat(response.statusCode()).isEqualTo(400);
      ApiContractFixture.write("invalid-request.json", response.body());
      assertThat(mapper.readTree(response.body()).path("code").asText())
          .isEqualTo("INVALID_REQUEST");
    }
    verifyNoInteractions(detailsPort);
  }

  @Test
  void 원천_상태와_텍스트_정제와_장비_정보가_없던_구버전_캐시를_사용하지_않는다() throws Exception {
    for (var version : java.util.List.of("v2", "v3", "v4", "v5", "v6", "v7", "v8"))
      redis
          .opsForValue()
          .set(
              "character:" + version + ":" + NAME + ":summary",
              "old-cache",
              java.time.Duration.ofMinutes(5));
    when(detailsPort.fetch(NAME)).thenReturn(profile());
    var response = request("/api/v1/characters/search?characterName=" + encode(NAME));
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(mapper.readTree(response.body()).at("/data/coverage/gems/state").asText())
        .isEqualTo("NOT_PROVIDED");
    verify(detailsPort).fetch(NAME);
    assertThat(redis.hasKey(KEY)).isTrue();
  }

  @Test
  void 미존재_캐릭터는_404이고_정상_캐시에_저장하지_않는다() throws Exception {
    when(detailsPort.fetch(anyString()))
        .thenThrow(new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND));
    var response = request("/api/v1/characters/search?characterName=" + encode(NAME));
    assertThat(response.statusCode()).isEqualTo(404);
    assertThat(mapper.readTree(response.body()).path("code").asText())
        .isEqualTo("CHARACTER_NOT_FOUND");
    assertThat(redis.hasKey(KEY)).isFalse();
  }

  @Test
  void 손상된_캐시는_다시_조회한_정상_결과로_교체한다() throws Exception {
    redis.opsForValue().set(KEY, "invalid-json");
    when(detailsPort.fetch(NAME)).thenReturn(profile());
    assertThat(request("/api/v1/characters/search?characterName=" + encode(NAME)).statusCode())
        .isEqualTo(200);
    assertThat(mapper.readTree(redis.opsForValue().get(KEY)).path("details").isObject()).isTrue();
    verify(detailsPort).fetch(NAME);
  }

  @Test
  void 지원하지_않는_응답_형식은_406_공통_오류다() throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              HttpRequest.newBuilder(
                      URI.create(
                          "http://localhost:"
                              + port
                              + "/api/v1/characters/search?characterName="
                              + encode(NAME)))
                  .header("Accept", "application/xml")
                  .GET()
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).isEqualTo(406);
      ApiContractFixture.write("not-acceptable.json", response.body());
      assertThat(mapper.readTree(response.body()).path("code").asText())
          .isEqualTo("NOT_ACCEPTABLE");
    }
    verifyNoInteractions(detailsPort);
  }

  @Test
  void Swagger에_검색_파라미터와_성공_오류_응답이_생성된다() throws Exception {
    var document = mapper.readTree(request("/v3/api-docs").body());
    var operation = document.at("/paths/~1api~1v1~1characters~1search/get");
    assertThat(operation.isMissingNode()).isFalse();
    assertThat(operation.path("parameters").toString()).contains("characterName");
    for (String status : List.of("200", "400", "404", "429", "502", "503", "504")) {
      assertThat(operation.path("responses").has(status)).isTrue();
    }
    assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
        .isNotBlank();
    assertThat(document.toString()).doesNotContain("apiKey", "Authorization");
    assertThat(document.at("/components/schemas/CharacterResponse/properties").has("loadout"))
        .isTrue();
    assertThat(document.at("/components/schemas/CharacterResponse/properties").has("siblings"))
        .isTrue();
    assertThat(document.at("/components/schemas/CharacterResponse/properties").has("analysis"))
        .isTrue();
    assertThat(document.at("/components/schemas/CharacterAnalysisResponse/properties").has("gems"))
        .isTrue();
    assertThat(
            document.at("/components/schemas/CharacterLoadoutResponse/properties").has("arkGrid"))
        .isTrue();
  }

  @Test
  void 원정대_제외_검색은_전투정보만_수집하고_원정대를_null로_반환한다() throws Exception {
    var armoryOnly =
        new FetchedCharacter(
            com.loakraken.CharacterTestFixture.details(
                profile().details().profile(), profile().details().loadout(), null),
            "{}",
            null);
    when(detailsPort.fetchArmory(NAME)).thenReturn(armoryOnly);
    var path = "/api/v1/characters/search?includeSiblings=false&characterName=" + encode(NAME);
    var first = request(path);
    var second = request(path);
    assertThat(first.statusCode()).isEqualTo(200);
    assertThat(second.body()).isEqualTo(first.body());
    ApiContractFixture.write("character-search-armory.json", first.body());
    var result = mapper.readTree(first.body());
    assertThat(result.at("/data/siblings").isNull()).isTrue();
    assertThat(result.at("/data/coverage/siblings").isNull()).isTrue();
    assertThat(result.at("/data/loadout/equipment/0/name").asText()).isEqualTo("테스트 무기");
    verify(detailsPort, times(1)).fetchArmory(NAME);
    verify(detailsPort, never()).fetch(anyString());
    assertThat(redis.hasKey("character:v11:" + NAME + ":armory")).isTrue();
    assertThat(redis.hasKey(KEY)).isFalse();
  }

  /**
   * 원정대 조회의 캐릭터마다 관측한 역할(position)을 붙인다(L80, PM 총괄 11-30): 관측 때 저장한 전투력 판정 값(SUPPORT)이 있으면 그 값, 관측한
   * 적 없는 캐릭터는 null. 공식 호출은 원정대 하나뿐이고, 역할은 캐시하지 않아 관측이 바뀌면 다음 조회에 바로 보인다.
   */
  @Test
  void 원정대_조회는_관측한_역할을_붙이고_모르면_null이다() throws Exception {
    var other = NAME + "부캐";
    when(detailsPort.fetchSiblings(NAME))
        .thenReturn(
            List.of(
                new com.loakraken.character.domain.CharacterSibling(
                    NAME, "루페온", "바드", 70, new BigDecimal("1700.5")),
                new com.loakraken.character.domain.CharacterSibling(
                    other, "루페온", "블레이드", 70, new BigDecimal("1680"))));
    var path = "/api/v1/characters/siblings?characterName=" + encode(NAME);
    var before = mapper.readTree(request(path).body());
    assertThat(before.at("/data/siblings/0/position").isNull()).isTrue();
    jdbc.sql(
            """
        INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
          last_synced_at, profile_refreshed_at, position, position_observed_at)
        VALUES (:id, :n, '루페온', '바드', 1700, :at, :at, 'SUPPORT', :at)
        """)
        .param("id", java.util.UUID.randomUUID())
        .param("n", NAME)
        .param("at", java.time.OffsetDateTime.now())
        .update();
    // 원정대는 캐시에서 나오지만 역할은 응답 때 붙인다.
    var after = mapper.readTree(request(path).body());
    assertThat(after.at("/data/siblings/0/characterName").asText()).isEqualTo(NAME);
    assertThat(after.at("/data/siblings/0/position").asText()).isEqualTo("SUPPORT");
    assertThat(after.at("/data/siblings/1/position").isNull()).isTrue();
    verify(detailsPort, times(1)).fetchSiblings(NAME);
    // 검색 응답의 원정대에도 같은 값(웹 원정대 탭이 이것을 먼저 쓴다, 프론트 11-30).
    var fetched = profile();
    when(detailsPort.fetch(NAME))
        .thenReturn(
            new FetchedCharacter(
                com.loakraken.CharacterTestFixture.details(
                    fetched.details().profile(),
                    fetched.details().loadout(),
                    List.of(
                        new com.loakraken.character.domain.CharacterSibling(
                            NAME, "루페온", "바드", 70, new BigDecimal("1700.5")),
                        new com.loakraken.character.domain.CharacterSibling(
                            other, "루페온", "블레이드", 70, new BigDecimal("1680")))),
                "{}",
                "[]"));
    var search =
        mapper.readTree(request("/api/v1/characters/search?characterName=" + encode(NAME)).body());
    assertThat(search.at("/data/siblings/0/position").asText()).isEqualTo("SUPPORT");
    assertThat(search.at("/data/siblings/1/position").isNull()).isTrue();
  }

  /**
   * 제외 목록 캐릭터는 저장된 역할이 있어도 원정대 응답에 역할이 없다(#1201 코드 리뷰 P3): 서버를 정한 항목과 모든 서버 항목 둘 다, 원정대 조회와 검색 응답 둘
   * 다. 제외 목록에 없는 캐릭터는 그대로 붙는다.
   */
  @Test
  void 제외_목록_캐릭터는_저장된_역할이_있어도_원정대_역할이_없다() throws Exception {
    var oneServer = NAME + "정지일";
    var allServers = NAME + "정지모두";
    var names = List.of(NAME, oneServer, allServers);
    try {
      var siblings =
          List.of(
              new com.loakraken.character.domain.CharacterSibling(
                  NAME, "루페온", "바드", 70, new BigDecimal("1700.5")),
              new com.loakraken.character.domain.CharacterSibling(
                  oneServer, "루페온", "홀리나이트", 70, new BigDecimal("1690")),
              new com.loakraken.character.domain.CharacterSibling(
                  allServers, "루페온", "도화가", 70, new BigDecimal("1680")));
      when(detailsPort.fetchSiblings(NAME)).thenReturn(siblings);
      for (var name : names)
        jdbc.sql(
                """
            INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
              last_synced_at, profile_refreshed_at, position, position_observed_at)
            VALUES (:id, :n, '루페온', '바드', 1700, :at, :at, 'SUPPORT', :at)
            """)
            .param("id", java.util.UUID.randomUUID())
            .param("n", name)
            .param("at", java.time.OffsetDateTime.now())
            .update();
      jdbc.sql(
              "INSERT INTO public_exclusion (character_name, server_name, reason_code) VALUES (:n, '루페온', 'PRIVACY_STOP')")
          .param("n", oneServer)
          .update();
      jdbc.sql(
              "INSERT INTO public_exclusion (character_name, server_name, reason_code) VALUES (:n, NULL, 'PRIVACY_STOP')")
          .param("n", allServers)
          .update();
      var roster =
          mapper.readTree(
              request("/api/v1/characters/siblings?characterName=" + encode(NAME)).body());
      assertThat(roster.at("/data/siblings/0/position").asText()).isEqualTo("SUPPORT");
      assertThat(roster.at("/data/siblings/1/characterName").asText()).isEqualTo(oneServer);
      assertThat(roster.at("/data/siblings/1/position").isNull()).isTrue();
      assertThat(roster.at("/data/siblings/2/characterName").asText()).isEqualTo(allServers);
      assertThat(roster.at("/data/siblings/2/position").isNull()).isTrue();
      var fetched = profile();
      when(detailsPort.fetch(NAME))
          .thenReturn(
              new FetchedCharacter(
                  com.loakraken.CharacterTestFixture.details(
                      fetched.details().profile(), fetched.details().loadout(), siblings),
                  "{}",
                  "[]"));
      var search =
          mapper.readTree(
              request("/api/v1/characters/search?characterName=" + encode(NAME)).body());
      assertThat(search.at("/data/siblings/0/position").asText()).isEqualTo("SUPPORT");
      assertThat(search.at("/data/siblings/1/position").isNull()).isTrue();
      assertThat(search.at("/data/siblings/2/position").isNull()).isTrue();
    } finally {
      jdbc.sql("DELETE FROM public_exclusion WHERE character_name IN (:names)")
          .param("names", names)
          .update();
      jdbc.sql("DELETE FROM characters WHERE character_name IN (:names)")
          .param("names", names)
          .update();
    }
  }

  /**
   * 역할 질의 하나가 묶는 이름 수에는 상한이 있다(#1201 코드 리뷰 P3). 상한을 넘는 이름은 원정대 차례로 앞에서부터 상한까지만 읽고, 나머지는 관측한 적 없는
   * 캐릭터처럼 역할이 없다.
   */
  @Test
  void 역할_질의는_이름을_상한까지만_묶는다() {
    int cap = com.loakraken.character.application.CharacterCardPort.MAX_POSITION_NAMES;
    var names = new java.util.ArrayList<String>();
    for (int i = 0; i <= cap; i++) names.add("역할상한" + i);
    try {
      for (var name : names)
        jdbc.sql(
                """
            INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
              last_synced_at, profile_refreshed_at, position, position_observed_at)
            VALUES (:id, :n, '루페온', '바드', 1700, :at, :at, 'SUPPORT', :at)
            """)
            .param("id", java.util.UUID.randomUUID())
            .param("n", name)
            .param("at", java.time.OffsetDateTime.now())
            .update();
      var roles = cardPort.positions("루페온", new java.util.LinkedHashSet<>(names));
      assertThat(roles).hasSize(cap);
      assertThat(roles).containsKey(names.getFirst()).doesNotContainKey(names.getLast());
    } finally {
      jdbc.sql("DELETE FROM characters WHERE character_name IN (:names)")
          .param("names", names)
          .update();
    }
  }

  @Test
  void 원정대_조회는_별도_API로_캐시하고_없는_캐릭터는_404다() throws Exception {
    when(detailsPort.fetchSiblings(NAME))
        .thenReturn(
            List.of(
                new com.loakraken.character.domain.CharacterSibling(
                    NAME, "루페온", "바드", 70, new BigDecimal("1700.5"))));
    var path = "/api/v1/characters/siblings?characterName=" + encode(NAME);
    var first = request(path);
    var second = request(path);
    assertThat(first.statusCode()).isEqualTo(200);
    assertThat(second.body()).isEqualTo(first.body());
    ApiContractFixture.write("character-siblings.json", first.body());
    var result = mapper.readTree(first.body());
    assertThat(result.path("code").asText()).isEqualTo("CHARACTER_SIBLINGS_SUCCESS");
    assertThat(result.at("/data/characterName").asText()).isEqualTo(NAME);
    assertThat(result.at("/data/siblings/0/itemLevel").decimalValue())
        .isEqualByComparingTo("1700.5");
    assertThat(result.at("/data/fetchedAt").asText()).isNotBlank();
    assertThat(result.at("/data/refreshAvailableAt").asText()).isNotBlank();
    verify(detailsPort, times(1)).fetchSiblings(NAME);
    verify(detailsPort, never()).fetch(anyString());

    when(detailsPort.fetchSiblings("없는캐릭터"))
        .thenThrow(new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND));
    var missing = request("/api/v1/characters/siblings?characterName=" + encode("없는캐릭터"));
    assertThat(missing.statusCode()).isEqualTo(404);
    assertThat(request("/api/v1/characters/siblings?characterName=").statusCode()).isEqualTo(400);
    assertThat(
            request("/api/v1/characters/search?includeSiblings=maybe&characterName=" + encode(NAME))
                .statusCode())
        .isEqualTo(400);
  }

  private FetchedCharacter profile() {
    var profile =
        new CharacterProfile(
            NAME,
            "루페온",
            "바드",
            70,
            new BigDecimal("1700.5"),
            new BigDecimal("12345"),
            300,
            null,
            null,
            null,
            List.of());
    var loadout =
        new CharacterLoadout(
            List.of(new CharacterLoadout.Equipment("무기", "테스트 무기", "icon", "고대", null)),
            null,
            null,
            null,
            null,
            null);
    return new FetchedCharacter(
        com.loakraken.CharacterTestFixture.details(profile, loadout, List.of()),
        "{\"Tooltip\":\"원본툴팁\"}",
        "[]");
  }

  private String encode(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }

  private HttpResponse<String> request(String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }
}
