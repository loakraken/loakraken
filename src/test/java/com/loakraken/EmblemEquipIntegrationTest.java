package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.application.CharacterHistoryPort;
import com.loakraken.character.domain.CharacterProfile;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 휘장 장착 분포: 프로필 관측으로 휘장을 기록하고(정규화한 공식 주소만), 캐릭터 단위로 센다. 공식 호출은 없다. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "ranking.titles.enabled=true")
class EmblemEquipIntegrationTest {
  private static final String SERVER = "휘장서버";
  private static final String CDN = "https://cdn-lostark.game.onstove.com/efui_iconatlas/";
  private static final String A = CDN + "playerinfodecobrooch/playerinfodecobrooch_97.png";
  private static final String B = CDN + "playerinfodecobrooch/playerinfodecobrooch_98.png";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired CharacterHistoryPort history;
  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    jdbc.sql("DELETE FROM public_exclusion WHERE character_name LIKE '휘장%'").update();
    var keys = redis.keys("stats:v1:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  private void record(String name, CharacterProfile.Decorations decorations) {
    var inner =
        decorations == null
            ? null
            : new CharacterProfile.Inner(List.of(), decorations, null, null, null, null);
    history.record(
        new CharacterProfile(
            name,
            SERVER,
            "블레이드",
            70,
            new BigDecimal("1700"),
            new BigDecimal("3000"),
            null,
            null,
            null,
            null,
            List.of(),
            null,
            inner),
        Instant.now());
  }

  private static final String C = CDN + "playerinfodecobrooch/playerinfodecobrooch_99.png";
  private static final String D = CDN + "playerinfodecobrooch/playerinfodecobrooch_100.png";

  private void many(String prefix, int count, List<String> emblems) {
    for (int i = 0; i < count; i++)
      record(prefix + i, new CharacterProfile.Decorations(null, emblems));
  }

  @Test
  void 휘장마다_장착한_캐릭터_수와_비율을_주고_모르는_캐릭터는_세지_않는다() throws Exception {
    // 같은 그림의 쿼리 붙은 주소는 같은 휘장, 공식 서버가 아닌 주소는 버린다. 한 칸이 보이려면 5명 이상(PM 총괄 12-02).
    record("휘장가", new CharacterProfile.Decorations(null, List.of(A + "?v=2", B)));
    many("휘장A", 5, List.of(A));
    many("휘장B", 4, List.of(B));
    record("휘장다", new CharacterProfile.Decorations(null, List.of("https://example.com/x.png")));
    record("휘장없음", new CharacterProfile.Decorations(null, List.of()));
    // 장식 구역을 모르는 관측은 모집단에 넣지 않는다.
    record("휘장모름", null);
    // 처리정지 목록은 뺀다.
    record("휘장제외", new CharacterProfile.Decorations(null, List.of(B)));
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code) VALUES ('휘장제외', NULL, 'USER_REQUEST')")
        .update();

    var data = data(get("/api/v1/emblems/equipped?server=" + encode(SERVER)));
    // 휘장가 1 + A 5 + B 4 + 휘장다 + 휘장없음 = 12명.
    assertThat(data.at("/meta/population").asLong()).isEqualTo(12);
    assertThat(data.path("withoutEmblem").asLong()).isEqualTo(2);
    assertThat(data.at("/emblems/0/iconUrl").asText()).isEqualTo(A);
    assertThat(data.at("/emblems/0/characters").asLong()).isEqualTo(6);
    assertThat(data.at("/emblems/0/percent").decimalValue()).isEqualByComparingTo("50.00");
    assertThat(data.at("/emblems/1/iconUrl").asText()).isEqualTo(B);
    assertThat(data.at("/emblems/1/characters").asLong()).isEqualTo(5);
    assertThat(data.path("emblems").size()).isEqualTo(2);
    assertThat(data.at("/hidden/characters").asLong()).isZero();
    assertThat(data.path("limit").asInt()).isEqualTo(20);
    assertThat(data.path("minCell").asInt()).isEqualTo(5);

    // 다음 관측이 휘장을 바꾸면 그 집합으로 바뀐다: 휘장A0이 B로 → A 5, B 6.
    redis.delete(redis.keys("stats:v1:*"));
    record("휘장A0", new CharacterProfile.Decorations(null, List.of(B)));
    var again = data(get("/api/v1/emblems/equipped?server=" + encode(SERVER)));
    assertThat(again.at("/emblems/0/iconUrl").asText()).isEqualTo(B);
    assertThat(again.at("/emblems/0/characters").asLong()).isEqualTo(6);
  }

  /** 5명 미만 휘장은 목록에서 빼고 hidden에 합친다. limit은 많은 순으로 정렬한 뒤 자른다(잘린 휘장은 hidden에 들지 않음). */
  @Test
  void 다섯_명_미만_휘장은_숨기고_limit은_정렬_뒤에_자른다() throws Exception {
    many("휘장A", 7, List.of(A));
    many("휘장B", 6, List.of(B));
    many("휘장C", 5, List.of(C));
    many("휘장D", 4, List.of(D));

    var all = data(get("/api/v1/emblems/equipped?server=" + encode(SERVER)));
    assertThat(all.at("/meta/population").asLong()).isEqualTo(22);
    assertThat(all.path("emblems").size()).isEqualTo(3);
    assertThat(all.at("/emblems/2/iconUrl").asText()).isEqualTo(C);
    // 4명 휘장 D는 숨긴다.
    for (var row : all.path("emblems")) assertThat(row.path("iconUrl").asText()).isNotEqualTo(D);
    assertThat(all.at("/hidden/characters").asLong()).isEqualTo(4);
    assertThat(all.at("/hidden/percent").decimalValue()).isEqualByComparingTo("18.18");

    var top2 = data(get("/api/v1/emblems/equipped?limit=2&server=" + encode(SERVER)));
    assertThat(top2.path("emblems").size()).isEqualTo(2);
    assertThat(top2.at("/emblems/0/iconUrl").asText()).isEqualTo(A);
    assertThat(top2.at("/emblems/1/iconUrl").asText()).isEqualTo(B);
    assertThat(top2.path("limit").asInt()).isEqualTo(2);
    // limit으로 잘린 C(5명)는 hidden에 들지 않는다.
    assertThat(top2.at("/hidden/characters").asLong()).isEqualTo(4);

    for (var bad : List.of("0", "51"))
      assertThat(get("/api/v1/emblems/equipped?limit=" + bad).statusCode()).as(bad).isEqualTo(400);
  }

  /**
   * QA P2-1(12-05): 휘장 표본은 위 공통 필터 상자와 같은 모집단(헤더)에서 센다. 기본 조건에서 아이템 레벨 1,640 미만은 빠지고, 역할·레벨 같은 필터가
   * 휘장 목록에도 적용되며, 휘장 표본은 같은 조건의 헤더 표본을 넘지 않는다. 적용한 필터는 appliedFilters로 알린다.
   */
  @Test
  void 휘장_표본은_헤더와_같은_모집단에서_세고_모든_필터가_적용된다() throws Exception {
    many("휘장딜", 6, List.of(A));
    many("휘장폿", 5, List.of(B));
    many("휘장높", 5, List.of(C));
    jdbc.sql(
            "UPDATE characters SET position = CASE WHEN character_name LIKE '휘장폿%' THEN 'SUPPORT' ELSE 'DEALER' END"
                + " WHERE server_name = :s")
        .param("s", SERVER)
        .update();
    jdbc.sql(
            "UPDATE characters SET item_level = 1720 WHERE server_name = :s AND character_name LIKE '휘장높%'")
        .param("s", SERVER)
        .update();
    // 아이템 레벨 1,640 미만: 헤더 모집단 밖이라 휘장 표본에도 들지 않는다.
    record("휘장낮음", new CharacterProfile.Decorations(null, List.of(A)));
    jdbc.sql("UPDATE characters SET item_level = 1600 WHERE character_name = '휘장낮음'").update();

    var base = "?server=" + encode(SERVER);
    for (var filter : List.of("", "&role=SUPPORT", "&role=DEALER", "&itemLevelMin=1710")) {
      redis.delete(redis.keys("stats:v1:*"));
      var emblems = data(get("/api/v1/emblems/equipped" + base + filter));
      var header = data(get("/api/v1/stats/summary" + base + filter));
      assertThat(emblems.at("/meta/population").asLong())
          .as("emblems%s ≤ header", filter)
          .isLessThanOrEqualTo(header.at("/meta/population").asLong());
    }
    assertThat(data(get("/api/v1/emblems/equipped" + base)).at("/meta/population").asLong())
        .isEqualTo(16);
    var supports = data(get("/api/v1/emblems/equipped" + base + "&role=SUPPORT"));
    assertThat(supports.at("/meta/population").asLong()).isEqualTo(5);
    assertThat(supports.at("/emblems/0/iconUrl").asText()).isEqualTo(B);
    var high = data(get("/api/v1/emblems/equipped" + base + "&itemLevelMin=1710"));
    assertThat(high.at("/meta/population").asLong()).isEqualTo(5);
    assertThat(high.at("/emblems/0/iconUrl").asText()).isEqualTo(C);
    assertThat(supports.path("appliedFilters"))
        .extracting(JsonNode::asText)
        .containsExactly(
            "server",
            "role",
            "className",
            "activeDays",
            "itemLevelMin",
            "itemLevelMax",
            "combatPowerMin",
            "combatPowerMax",
            "representativeOnly");
  }

  /** 칭호 표는 원정대 단위·일별 스냅숏이라 서버·기간만 적용한다. 화면이 그 둘만 보이게 appliedFilters로 알린다(QA P2-1). */
  @Test
  void 칭호_표는_서버와_기간만_적용한다고_알린다() throws Exception {
    var titles = data(get("/api/v1/titles/equipped?server=" + encode(SERVER)));
    assertThat(titles.path("appliedFilters"))
        .extracting(JsonNode::asText)
        .containsExactly("server", "activeDays");
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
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
