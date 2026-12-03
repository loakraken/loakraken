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
 * 캐릭터 순위 기록(v0.3.20, PM 총괄 12-03, 보안 12-03 조건 넷). 일별 스냅숏(ranking_daily)에서 이 캐릭터의 날짜별 전체·서버·직업 순위를
 * 준다. 날짜는 지금 처리정지 목록 값으로 만든 날만, 처리정지 목록은 요청마다 바로 본다. 모르는 캐릭터·처리정지 캐릭터·기록 없는 캐릭터는 바이트까지 같은 빈
 * 200이다(있는지 없는지를 드러내지 않음).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CharacterRankHistoryIntegrationTest {
  private static final String SERVER = "순위기록서버";
  private static final String OTHER_SERVER = "순위기록다른서버";
  private static final String CLASS_A = "순위기록직업가";
  private static final String PATH = "/api/v1/characters/rank-history";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired DailySnapshotPort snapshots;
  private final JsonMapper mapper = new JsonMapper();
  private final Instant now = Instant.now();
  private final LocalDate today = LocalDate.now(DailySnapshotService.KST);

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM ranking_daily").update();
    jdbc.sql("DELETE FROM class_share_daily").update();
    jdbc.sql("DELETE FROM stats_daily_run").update();
    jdbc.sql("DELETE FROM public_exclusion WHERE character_name LIKE '순위기록%'").update();
    jdbc.sql("DELETE FROM characters WHERE server_name IN (:s)")
        .param("s", java.util.List.of(SERVER, OTHER_SERVER))
        .update();
    var keys = redis.keys("stats:v1:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  /** 가0~가5(전투력 3100부터 10씩 낮게), 다른 서버에 같은 이름 가0 하나. */
  private void 표본() {
    var day = now.minus(5, ChronoUnit.DAYS);
    for (int i = 0; i < 6; i++) insert("순위기록가" + i, SERVER, String.valueOf(3100 - i * 10), day);
    insert("순위기록가0", OTHER_SERVER, "1000", day);
  }

  /** daysAgo일 전 03:30(KST) 시계로 그날 스냅숏을 만든다. */
  private void 스냅숏(int daysAgo) {
    var at =
        today
            .minusDays(daysAgo)
            .atTime(LocalTime.of(3, 30))
            .atZone(DailySnapshotService.KST)
            .toInstant();
    new DailySnapshotService(snapshots, Clock.fixed(at, ZoneOffset.UTC)).build();
  }

  @Test
  void 만든_날마다_그_캐릭터의_전체_서버_직업_순위를_날짜순으로_준다() throws Exception {
    표본();
    스냅숏(3);
    // 가5가 맨 위로 올라간 뒤 하루 더.
    jdbc.sql(
            "UPDATE characters SET combat_power = 9999 WHERE character_name = '순위기록가5'"
                + " AND server_name = :s")
        .param("s", SERVER)
        .update();
    스냅숏(1);

    var data = data(PATH + "?characterName=" + enc("순위기록가5") + "&serverName=" + enc(SERVER));
    assertThat(data.path("metric").asText()).isEqualTo("COMBAT_POWER");
    var points = data.path("points");
    assertThat(points).hasSize(2);
    assertThat(points.get(0).path("date").asText()).isEqualTo(today.minusDays(3).toString());
    assertThat(points.get(1).path("date").asText()).isEqualTo(today.minusDays(1).toString());
    for (var point : points) {
      var date = LocalDate.parse(point.path("date").asText());
      var stored = stored("순위기록가5", SERVER, date, "COMBAT_POWER");
      assertThat(point.path("rankAll").asLong()).isEqualTo(stored[0]);
      assertThat(point.path("rankServer").asLong()).isEqualTo(stored[1]);
      assertThat(point.path("rankClass").asLong()).isEqualTo(stored[2]);
    }
    // 서버 안 6위 → 1위.
    assertThat(points.get(0).path("rankServer").asLong()).isEqualTo(6);
    assertThat(points.get(1).path("rankServer").asLong()).isEqualTo(1);
    // 응답에 이름·서버·직업을 되돌려 주지 않는다(빈 답과 모양이 같게).
    assertThat(data.has("characterName")).isFalse();
    assertThat(data.has("serverName")).isFalse();

    // 아이템 레벨 지표, 같은 이름 다른 서버는 그 서버 캐릭터의 기록.
    var itemLevel =
        data(
            PATH
                + "?characterName="
                + enc("순위기록가5")
                + "&serverName="
                + enc(SERVER)
                + "&metric=ITEM_LEVEL");
    assertThat(itemLevel.path("metric").asText()).isEqualTo("ITEM_LEVEL");
    assertThat(itemLevel.path("points")).hasSize(2);
    var other = data(PATH + "?characterName=" + enc("순위기록가0") + "&serverName=" + enc(OTHER_SERVER));
    assertThat(other.at("/points/0/rankServer").asLong()).isEqualTo(1);
    assertThat(other.at("/points/0/rankAll").asLong())
        .isEqualTo(stored("순위기록가0", OTHER_SERVER, today.minusDays(3), "COMBAT_POWER")[0]);
  }

  @Test
  void 모르는_캐릭터_처리정지_캐릭터_기록_없는_캐릭터는_바이트까지_같은_빈_답이다() throws Exception {
    표본();
    insert("순위기록새", SERVER, "2000", now.minus(1, ChronoUnit.HOURS));
    스냅숏(2);
    // 서버를 비운 처리정지 항목(모든 서버)과 서버를 준 항목.
    exclude("순위기록가1", null);
    exclude("순위기록가2", SERVER);

    var unknown = get(PATH + "?characterName=" + enc("순위기록없음") + "&serverName=" + enc(SERVER));
    var excludedAll = get(PATH + "?characterName=" + enc("순위기록가1") + "&serverName=" + enc(SERVER));
    var excludedServer =
        get(PATH + "?characterName=" + enc("순위기록가2") + "&serverName=" + enc(SERVER));
    // 스냅숏 뒤에 처음 본 캐릭터(그날 줄 없음).
    var noRows = get(PATH + "?characterName=" + enc("순위기록새") + "&serverName=" + enc(SERVER));
    // 이름은 있지만 다른 서버.
    var wrongServer =
        get(PATH + "?characterName=" + enc("순위기록가3") + "&serverName=" + enc(OTHER_SERVER));
    for (var response : java.util.List.of(excludedAll, excludedServer, noRows, wrongServer)) {
      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).isEqualTo(unknown.body());
      assertThat(response.headers().firstValue("Cache-Control"))
          .isEqualTo(unknown.headers().firstValue("Cache-Control"));
    }
    assertThat(unknown.statusCode()).isEqualTo(200);
    assertThat(mapper.readTree(unknown.body()).at("/data/points")).isEmpty();
  }

  @Test
  void 처리정지_목록은_요청마다_바로_보고_목록이_바뀐_뒤_반영_전_날짜는_주지_않는다() throws Exception {
    표본();
    스냅숏(2);
    var before = data(PATH + "?characterName=" + enc("순위기록가3") + "&serverName=" + enc(SERVER));
    assertThat(before.path("points")).hasSize(1);

    // 목록에 넣으면 지우기 작업 전에도 바로 빈 답(줄은 아직 있음).
    exclude("순위기록가3", SERVER);
    assertThat(
            jdbc.sql(
                    "SELECT COUNT(*) FROM ranking_daily r JOIN characters c USING (character_id)"
                        + " WHERE c.character_name = '순위기록가3'")
                .query(Long.class)
                .single())
        .isPositive();
    var excluded = data(PATH + "?characterName=" + enc("순위기록가3") + "&serverName=" + enc(SERVER));
    assertThat(excluded.path("points")).isEmpty();

    // 목록이 바뀌면(반영 전) 그 전 목록 값으로 만든 날짜는 다른 캐릭터에게도 주지 않는다.
    var other = data(PATH + "?characterName=" + enc("순위기록가4") + "&serverName=" + enc(SERVER));
    assertThat(other.path("points")).isEmpty();

    // 반영하면 다시 준다(다른 캐릭터), 처리정지 캐릭터는 여전히 빈 답.
    snapshots.applyExclusion();
    assertThat(
            data(PATH + "?characterName=" + enc("순위기록가4") + "&serverName=" + enc(SERVER))
                .path("points"))
        .hasSize(1);
    assertThat(
            data(PATH + "?characterName=" + enc("순위기록가3") + "&serverName=" + enc(SERVER))
                .path("points"))
        .isEmpty();
  }

  @Test
  void 보관_기간_밖_날짜는_없고_입력이_틀리면_400이다() throws Exception {
    표본();
    스냅숏(1);
    // 보관 기간(35일)보다 오래된 줄을 손으로 넣어도 주지 않는다.
    var old = today.minusDays(DailySnapshotService.KEEP_RANK_DAYS);
    jdbc.sql(
            "INSERT INTO stats_daily_run (snapshot_date, kind, built_at, exclusion_revision,"
                + " row_count) SELECT :d, 'RANK', built_at, exclusion_revision, 0"
                + " FROM stats_daily_run WHERE kind = 'RANK' LIMIT 1")
        .param("d", old)
        .update();
    jdbc.sql(
            "INSERT INTO ranking_daily (snapshot_date, metric, character_id, rank_all,"
                + " rank_server, rank_class) SELECT :d, metric, character_id, rank_all,"
                + " rank_server, rank_class FROM ranking_daily WHERE snapshot_date = :y")
        .param("d", old)
        .param("y", today.minusDays(1))
        .update();
    var data = data(PATH + "?characterName=" + enc("순위기록가0") + "&serverName=" + enc(SERVER));
    assertThat(data.path("points")).hasSize(1);
    assertThat(data.at("/points/0/date").asText()).isEqualTo(today.minusDays(1).toString());

    var tooLong = "가".repeat(65);
    for (var query :
        new String[] {
          "?characterName=" + enc("순위기록가0") + "&serverName=" + enc(SERVER) + "&metric=SCORE",
          "?characterName=" + enc("순위기록가0"),
          "?serverName=" + enc(SERVER),
          "?characterName=" + enc(tooLong) + "&serverName=" + enc(SERVER),
          "?characterName=" + enc("순위기록%") + "&serverName=" + enc(SERVER)
        }) assertThat(get(PATH + query).statusCode()).as(query).isEqualTo(400);
  }

  private long[] stored(String name, String server, LocalDate date, String metric) {
    return jdbc.sql(
            "SELECT r.rank_all, r.rank_server, r.rank_class FROM ranking_daily r"
                + " JOIN characters c USING (character_id) WHERE c.character_name = :n"
                + " AND c.server_name = :s AND r.snapshot_date = :d AND r.metric = :m")
        .param("n", name)
        .param("s", server)
        .param("d", date)
        .param("m", metric)
        .query((row, i) -> new long[] {row.getLong(1), row.getLong(2), row.getLong(3)})
        .single();
  }

  private void exclude(String name, String server) {
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code)"
                + " VALUES (:n, :s, 'PRIVACY_STOP')")
        .param("n", name)
        .param("s", server)
        .update();
  }

  private void insert(String name, String server, String combatPower, Instant refreshed) {
    jdbc.sql(
            """
        INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
          combat_power, last_synced_at, profile_refreshed_at, position)
        VALUES (:id, :name, :server, :className, :itemLevel, :combatPower, :at, :at, 'DEALER')
        """)
        .param("id", UUID.randomUUID())
        .param("name", name)
        .param("server", server)
        .param("className", CLASS_A)
        .param("itemLevel", new BigDecimal("1700"))
        .param("combatPower", new BigDecimal(combatPower))
        .param("at", refreshed.atOffset(ZoneOffset.UTC))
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

  private static String enc(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
