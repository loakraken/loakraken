package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.stats.application.DailySnapshotPort;
import com.loakraken.stats.application.DailySnapshotService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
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

/**
 * 일별 스냅숏 읽기(v0.3.20, PM 총괄 12-02). /rankings는 비교하는 보기(필터 없음·server만·className 하나만)에서 어제(KST) 스냅숏
 * 순위를 previousRank로 주고, 그 밖 보기·어제 스냅숏이 없을 때·처리정지 목록이 바뀐 뒤(반영 전)에는 주지 않는다. 직업 비율 추이와 기준일 목록도 만든 날만
 * 준다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DailySnapshotReadIntegrationTest {
  private static final String SERVER = "읽기스냅숏서버";
  private static final String CLASS_A = "읽기스냅숏직업가";
  private static final String CLASS_B = "읽기스냅숏직업나";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired DailySnapshotPort snapshots;
  private final JsonMapper mapper = new JsonMapper();
  private final Instant now = Instant.now();
  private final LocalDate yesterday = LocalDate.now(DailySnapshotService.KST).minusDays(1);

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM ranking_daily").update();
    jdbc.sql("DELETE FROM class_share_daily").update();
    jdbc.sql("DELETE FROM stats_daily_run").update();
    jdbc.sql("DELETE FROM public_exclusion WHERE character_name LIKE '읽기스냅숏%'").update();
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    clearCache();
  }

  /** 가 6명(딜러), 나 5명(서포터). 전투력 3000~3100. */
  private void 표본() {
    var day = now.minus(2, ChronoUnit.DAYS);
    for (int i = 0; i < 6; i++)
      insert("읽기스냅숏가" + i, CLASS_A, "17" + (10 + i), String.valueOf(3100 - i * 10), "DEALER", day);
    for (int i = 0; i < 5; i++)
      insert("읽기스냅숏나" + i, CLASS_B, "17" + (20 + i), String.valueOf(3055 - i * 10), "SUPPORT", day);
  }

  /** 어제 03:30(KST) 시계로 어제 스냅숏을 만든다. */
  private void 어제_스냅숏() {
    var at = yesterday.atTime(LocalTime.of(3, 30)).atZone(DailySnapshotService.KST).toInstant();
    new DailySnapshotService(snapshots, Clock.fixed(at, ZoneOffset.UTC)).build();
  }

  @Test
  void 비교하는_보기는_어제_같은_보기의_순위를_주고_새_캐릭터는_빈다() throws Exception {
    표본();
    어제_스냅숏();
    // 오늘 순위를 바꾼다: 가5가 맨 위로.
    jdbc.sql("UPDATE characters SET combat_power = 9999 WHERE character_name = '읽기스냅숏가5'").update();
    insert("읽기스냅숏새", CLASS_A, "1700", "2000", "DEALER", now.minus(1, ChronoUnit.HOURS));
    clearCache();

    var byServer = data("/api/v1/rankings?size=100&server=" + encode(SERVER));
    assertThat(byServer.at("/meta/previousSnapshotDate").asText()).isEqualTo(yesterday.toString());
    var stored = stored("rank_server");
    for (var row : byServer.path("rows")) {
      var name = row.path("characterName").asText();
      if (name.equals("읽기스냅숏새")) assertThat(row.has("previousRank")).as(name).isFalse();
      else assertThat(row.path("previousRank").asLong()).as(name).isEqualTo(stored.get(name));
    }
    // 가5는 어제 서버 안 6위(가0~가4·나0이 앞)에서 오늘 1위.
    assertThat(byServer.at("/rows/0/characterName").asText()).isEqualTo("읽기스냅숏가5");
    assertThat(byServer.at("/rows/0/previousRank").asLong()).isEqualTo(stored.get("읽기스냅숏가5"));

    var byClass = data("/api/v1/rankings?size=100&className=" + encode(CLASS_B));
    var storedClass = stored("rank_class");
    for (var row : byClass.path("rows"))
      assertThat(row.path("previousRank").asLong())
          .as(row.path("characterName").asText())
          .isEqualTo(storedClass.get(row.path("characterName").asText()));

    // 전체 보기: 이 시험 캐릭터의 previousRank = rank_all.
    var storedAll = stored("rank_all");
    var all = data("/api/v1/rankings?size=100");
    assertThat(all.at("/meta/previousSnapshotDate").asText()).isEqualTo(yesterday.toString());
    for (var row : all.path("rows"))
      if (storedAll.containsKey(row.path("characterName").asText()))
        assertThat(row.path("previousRank").asLong())
            .isEqualTo(storedAll.get(row.path("characterName").asText()));

    // 비교하지 않는 보기(역할·서버+직업·길드 등)는 두 필드 모두 없다.
    for (var query :
        new String[] {
          "&role=SUPPORT&server=" + encode(SERVER),
          "&server=" + encode(SERVER) + "&className=" + encode(CLASS_A),
          "&server=" + encode(SERVER) + "&itemLevelMin=1700"
        }) {
      var other = data("/api/v1/rankings?size=100" + query);
      assertThat(other.path("meta").has("previousSnapshotDate")).as(query).isFalse();
      for (var row : other.path("rows")) assertThat(row.has("previousRank")).as(query).isFalse();
    }
  }

  @Test
  void 어제_스냅숏이_없거나_처리정지_목록이_바뀐_뒤에는_비교하지_않는다() throws Exception {
    표본();
    var none = data("/api/v1/rankings?size=100&server=" + encode(SERVER));
    assertThat(none.path("meta").has("previousSnapshotDate")).isFalse();
    for (var row : none.path("rows")) assertThat(row.has("previousRank")).isFalse();

    어제_스냅숏();
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code)"
                + " VALUES ('읽기스냅숏가0', :s, 'PRIVACY_STOP')")
        .param("s", SERVER)
        .update();
    clearCache();
    // 목록이 바뀐 뒤 반영(10분 주기) 전: 어제 순위의 목록 값이 지금과 달라 비교하지 않는다(fail-closed). 처리정지 캐릭터는 행에도 없다.
    var stale = data("/api/v1/rankings?size=100&server=" + encode(SERVER));
    assertThat(stale.path("meta").has("previousSnapshotDate")).isFalse();
    for (var row : stale.path("rows")) {
      assertThat(row.path("characterName").asText()).isNotEqualTo("읽기스냅숏가0");
      assertThat(row.has("previousRank")).isFalse();
    }
    // 반영 뒤: 그 캐릭터 줄은 지워지고 나머지는 다시 비교한다.
    snapshots.applyExclusion();
    clearCache();
    var after = data("/api/v1/rankings?size=100&server=" + encode(SERVER));
    assertThat(after.at("/meta/previousSnapshotDate").asText()).isEqualTo(yesterday.toString());
    assertThat(stored("rank_server")).doesNotContainKey("읽기스냅숏가0");
  }

  @Test
  void 직업_비율_추이와_기준일_목록은_만든_날만_준다() throws Exception {
    표본();
    어제_스냅숏();
    var trend = data("/api/v1/stats/class-share-trend?days=7");
    assertThat(trend.path("days").asInt()).isEqualTo(7);
    assertThat(trend.path("dates").size()).isEqualTo(1);
    var day = trend.at("/dates/0");
    assertThat(day.path("date").asText()).isEqualTo(yesterday.toString());
    var classes = new HashMap<String, JsonNode>();
    for (var row : day.path("classes")) classes.put(row.path("className").asText(), row);
    // 가 6명 모두 딜러(서포터 0, 역할 모름 0), 나 5명 모두 서포터.
    assertThat(classes.get(CLASS_A).path("characters").asLong()).isEqualTo(6);
    assertThat(classes.get(CLASS_A).path("dealers").asLong()).isEqualTo(6);
    assertThat(classes.get(CLASS_B).path("supports").asLong()).isEqualTo(5);
    long population = day.path("population").asLong();
    var expected =
        BigDecimal.valueOf(600)
            .divide(BigDecimal.valueOf(population), 2, java.math.RoundingMode.HALF_UP);
    assertThat(classes.get(CLASS_A).path("share").decimalValue()).isEqualByComparingTo(expected);

    assertThat(get("/api/v1/stats/class-share-trend?days=6").statusCode()).isEqualTo(400);
    assertThat(get("/api/v1/stats/class-share-trend?days=366").statusCode()).isEqualTo(400);

    var list = data("/api/v1/stats/snapshots").path("snapshots");
    assertThat(list.at("/0/snapshot").asText()).isEqualTo("latest");
    assertThat(list.at("/1/snapshot").asText()).isEqualTo(yesterday.toString());
    assertThat(list.at("/1/population").asLong()).isEqualTo(population);
  }

  private Map<String, Long> stored(String column) {
    var result = new HashMap<String, Long>();
    jdbc.sql(
            "SELECT c.character_name, r."
                + column
                + " FROM ranking_daily r JOIN characters c ON c.character_id = r.character_id"
                + " WHERE r.metric = 'COMBAT_POWER' AND r.snapshot_date = :d AND c.server_name = :s")
        .param("d", yesterday)
        .param("s", SERVER)
        .query(
            (java.sql.ResultSet row) -> {
              result.put(row.getString(1), row.getLong(2));
            });
    return result;
  }

  private void clearCache() {
    var keys = redis.keys("stats:v1:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  private void insert(
      String name,
      String className,
      String itemLevel,
      String combatPower,
      String position,
      Instant refreshed) {
    jdbc.sql(
            """
        INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
          combat_power, last_synced_at, profile_refreshed_at, position)
        VALUES (:id, :name, :server, :className, :itemLevel, :combatPower, :at, :at, :position)
        """)
        .param("id", UUID.randomUUID())
        .param("name", name)
        .param("server", SERVER)
        .param("className", className)
        .param("itemLevel", new BigDecimal(itemLevel))
        .param("combatPower", new BigDecimal(combatPower))
        .param("at", refreshed.atOffset(ZoneOffset.UTC))
        .param("position", position)
        .update();
  }

  private HttpResponse<String> get(String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }

  private JsonNode data(String path) throws Exception {
    var response = get(path);
    assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(200);
    return mapper.readTree(response.body()).path("data");
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
