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
import java.util.List;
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
 * 랭킹·통계 일별 스냅숏(일일 배치 ②, PM 총괄 12-02). 순위는 만든 시점의 /rankings 순위와 같다(전체·서버만·직업 하나만, 동률 포함). 직업 비율은 전체
 * 서버만, 1~4명 칸은 NULL. 처리정지 캐릭터의 순위 줄은 지우고, 보관 기간이 지난 날짜도 지운다. 만들기는 03:00~05:00(KST) 안에서만 한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DailySnapshotIntegrationTest {
  private static final String SERVER = "스냅숏서버";
  private static final String SERVER2 = "스냅숏서버둘";
  private static final String CLASS_A = "스냅숏직업가";
  private static final String CLASS_B = "스냅숏직업나";
  private static final String CLASS_C = "스냅숏직업다";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired DailySnapshotPort snapshotPort;
  private final JsonMapper mapper = new JsonMapper();
  private final Instant now = Instant.now();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM ranking_daily").update();
    jdbc.sql("DELETE FROM class_share_daily").update();
    jdbc.sql("DELETE FROM stats_daily_run").update();
    jdbc.sql("DELETE FROM public_exclusion WHERE character_name LIKE '스냅숏%'").update();
    jdbc.sql("DELETE FROM characters WHERE server_name LIKE :s").param("s", SERVER + "%").update();
    clearCache();
  }

  /** 창 안(오늘 03:30 KST) 시계를 쓰는 서비스. */
  private DailySnapshotService inWindow() {
    var today = LocalDate.now(DailySnapshotService.KST);
    var at = today.atTime(LocalTime.of(3, 30)).atZone(DailySnapshotService.KST).toInstant();
    return new DailySnapshotService(snapshotPort, Clock.fixed(at, ZoneOffset.UTC));
  }

  /**
   * 가 6명(딜러 5·서포터 1), 나 5명(모두 딜러), 다 2명. 두 서버에 나눈다. 전투력·아이템 레벨 동률을 넣는다(가0·나0 전투력 3500 같음, 가1·다0 아이템
   * 레벨 1720 같음).
   */
  private void 표본() {
    var day = now.minus(1, ChronoUnit.DAYS);
    insert(SERVER, "스냅숏가0", CLASS_A, "1710", "3500", "DEALER", day);
    insert(SERVER, "스냅숏가1", CLASS_A, "1720", "3400", "DEALER", day);
    insert(SERVER2, "스냅숏가2", CLASS_A, "1730", "3300", "DEALER", day);
    insert(SERVER2, "스냅숏가3", CLASS_A, "1705", "3200", "DEALER", day);
    insert(SERVER, "스냅숏가4", CLASS_A, "1700", "3100", "DEALER", day);
    insert(SERVER2, "스냅숏가5", CLASS_A, "1690", "3000", "SUPPORT", day);
    insert(SERVER, "스냅숏나0", CLASS_B, "1740", "3500", "DEALER", day);
    insert(SERVER2, "스냅숏나1", CLASS_B, "1680", "2900", "DEALER", day);
    insert(SERVER, "스냅숏나2", CLASS_B, "1670", "2800", "DEALER", day);
    insert(SERVER2, "스냅숏나3", CLASS_B, "1660", "2700", "DEALER", day);
    insert(SERVER, "스냅숏나4", CLASS_B, "1650", "2600", "DEALER", day);
    insert(SERVER, "스냅숏다0", CLASS_C, "1720", "2500", "SUPPORT", day);
    insert(SERVER2, "스냅숏다1", CLASS_C, "1645", "2400", "SUPPORT", day);
  }

  @Test
  void 순위는_만든_시점의_랭킹_순위와_같고_동률도_같다() throws Exception {
    표본();
    var built = inWindow().build();
    assertThat(built).isNotNull();
    assertThat(snapshotPort.built(inWindow().today())).isTrue();
    for (var metric : List.of("COMBAT_POWER", "ITEM_LEVEL")) {
      var stored = stored(metric);
      assertThat(stored).as(metric).hasSize(13);
      var all = liveRanks("metric=" + metric);
      var byServer = new HashMap<String, Map<String, Long>>();
      for (var server : List.of(SERVER, SERVER2))
        byServer.put(server, liveRanks("metric=" + metric + "&server=" + encode(server)));
      var byClass = new HashMap<String, Map<String, Long>>();
      for (var className : List.of(CLASS_A, CLASS_B, CLASS_C))
        byClass.put(className, liveRanks("metric=" + metric + "&className=" + encode(className)));
      for (var row : stored) {
        var name = row.name();
        assertThat(row.rankAll()).as(metric + " 전체 " + name).isEqualTo(all.get(name));
        assertThat(row.rankServer())
            .as(metric + " 서버 " + name)
            .isEqualTo(byServer.get(row.server()).get(name));
        assertThat(row.rankClass())
            .as(metric + " 직업 " + name)
            .isEqualTo(byClass.get(row.className()).get(name));
      }
    }
    // 동률은 같은 순위다(전투력 3500 둘, 아이템 레벨 1720 둘).
    var cp = byName(stored("COMBAT_POWER"));
    assertThat(cp.get("스냅숏가0").rankAll()).isEqualTo(cp.get("스냅숏나0").rankAll());
    var il = byName(stored("ITEM_LEVEL"));
    assertThat(il.get("스냅숏가1").rankAll()).isEqualTo(il.get("스냅숏다0").rankAll());

    // 같은 날 다시 만들면 바꿔 쓴다(줄이 늘지 않음).
    inWindow().build();
    assertThat(stored("COMBAT_POWER")).hasSize(13);
  }

  @Test
  void 직업_비율은_전체_서버만이고_1에서_4명_칸은_비운다() {
    표본();
    // 라: 5명 가운데 4명 딜러·1명 역할 모름 → 역할 모름이 1~4라 딜러·서포터 둘 다 비움.
    var day = now.minus(1, ChronoUnit.DAYS);
    for (int i = 0; i < 5; i++)
      insert(SERVER, "스냅숏라" + i, "스냅숏직업라", "1700", "2000", i < 4 ? "DEALER" : null, day);
    inWindow().build();
    var shares = new HashMap<String, Long[]>();
    jdbc.sql(
            "SELECT class_name, characters, dealers, supports FROM class_share_daily"
                + " WHERE snapshot_date = :d")
        .param("d", inWindow().today())
        .query(
            (java.sql.ResultSet row) -> {
              shares.put(
                  row.getString(1),
                  new Long[] {
                    (Long) row.getObject(2), (Long) row.getObject(3), (Long) row.getObject(4)
                  });
            });
    // 가: 6명, 서포터 1명이라 딜러·서포터 둘 다 비움.
    assertThat(shares.get(CLASS_A)).containsExactly(6L, null, null);
    // 나: 5명 모두 딜러(서포터 0은 그대로).
    assertThat(shares.get(CLASS_B)).containsExactly(5L, 5L, 0L);
    // 다: 2명이라 인원도 비움(서포터 2명도 비움).
    assertThat(shares.get(CLASS_C)).containsExactly(null, null, null);
    assertThat(shares.get("스냅숏직업라")).containsExactly(5L, null, null);
    // 서버별 줄은 없다(표에 서버 열이 없음). 분모는 저장한 칸의 합이다(보안 12-02 F1): 숨긴 칸(다 2명)을 분모 − 보이는 칸
    // 합으로 되살릴 수 없다(늘 0).
    long population =
        jdbc.sql(
                "SELECT population FROM stats_daily_run WHERE snapshot_date = :d"
                    + " AND kind = 'CLASS_SHARE'")
            .param("d", inWindow().today())
            .query(Long.class)
            .single();
    long visible =
        jdbc.sql(
                "SELECT COALESCE(SUM(characters), 0) FROM class_share_daily WHERE snapshot_date = :d")
            .param("d", inWindow().today())
            .query(Long.class)
            .single();
    assertThat(population).isEqualTo(visible);
    clearCache();
    long truePopulation = data("/api/v1/rankings?size=1").at("/meta/population").asLong();
    assertThat(truePopulation - population).isGreaterThanOrEqualTo(2);
  }

  @Test
  void 처리정지_캐릭터의_순위_줄은_지우고_직업_비율은_지난_목록_날짜를_지운다() {
    표본();
    var service = inWindow();
    service.build();
    var yesterday = service.today().minusDays(1);
    jdbc.sql("INSERT INTO stats_daily_run VALUES (:d, 'RANK', now(), 'old', 1, NULL)")
        .param("d", yesterday)
        .update();
    jdbc.sql(
            "INSERT INTO ranking_daily SELECT :d, 'COMBAT_POWER', character_id, 1, 1, 1"
                + " FROM characters WHERE character_name = '스냅숏나0' AND server_name = :s")
        .param("d", yesterday)
        .param("s", SERVER)
        .update();
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code)"
                + " VALUES ('스냅숏나0', :s, 'PRIVACY_STOP')")
        .param("s", SERVER)
        .update();

    var purged = service.applyExclusion();
    // 그 캐릭터의 줄(오늘 두 지표 + 어제 하나)만 지운다. 다른 캐릭터 줄은 그대로.
    assertThat(purged.rankRows()).isEqualTo(3);
    assertThat(rowsOf("스냅숏나0")).isZero();
    assertThat(rowsOf("스냅숏가0")).isEqualTo(2);
    // 직업 비율 오늘(지난 목록 값)은 지워져 오늘은 다시 만들어야 한다. 순위 날짜는 지금 목록 값으로 남는다.
    assertThat(purged.shareDays()).isEqualTo(1);
    assertThat(snapshotPort.built(service.today())).isFalse();
    assertThat(
            jdbc.sql(
                    "SELECT COUNT(*) FROM stats_daily_run WHERE kind = 'RANK' AND exclusion_revision = 'old'")
                .query(Long.class)
                .single())
        .isZero();

    // 다시 만들면 그 캐릭터는 세지 않는다(나 4명 → 인원 비움).
    service.build();
    assertThat(snapshotPort.built(service.today())).isTrue();
    assertThat(rowsOf("스냅숏나0")).isZero();
    assertThat(
            jdbc.sql(
                    "SELECT characters IS NULL FROM class_share_daily WHERE snapshot_date = :d"
                        + " AND class_name = :c")
                .param("d", service.today())
                .param("c", CLASS_B)
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void 보관_기간이_지난_날짜는_만들_때_지우고_캐릭터를_지우면_순위_줄도_지운다() {
    표본();
    var service = inWindow();
    var today = service.today();
    var keep = today.minusDays(10);
    // 오늘을 넣어 35개·365개 날짜: 가장 오래 남는 날은 34일 전·364일 전, 그 하루 전은 지운다.
    var edgeRank = today.minusDays(DailySnapshotService.KEEP_RANK_DAYS - 1);
    var oldRank = today.minusDays(DailySnapshotService.KEEP_RANK_DAYS);
    var edgeShare = today.minusDays(DailySnapshotService.KEEP_SHARE_DAYS - 1);
    var oldShare = today.minusDays(DailySnapshotService.KEEP_SHARE_DAYS);
    for (var date : List.of(keep, edgeRank, oldRank))
      jdbc.sql(
              "INSERT INTO ranking_daily SELECT :d, 'COMBAT_POWER', character_id, 1, 1, 1"
                  + " FROM characters WHERE character_name = '스냅숏가0' AND server_name = :s")
          .param("d", date)
          .param("s", SERVER)
          .update();
    for (var date : List.of(keep, edgeShare, oldShare))
      jdbc.sql("INSERT INTO class_share_daily VALUES (:d, :c, 5, 5, 0)")
          .param("d", date)
          .param("c", CLASS_A)
          .update();
    service.build();
    assertThat(dates("ranking_daily")).contains(keep, edgeRank, today).doesNotContain(oldRank);
    assertThat(dates("class_share_daily"))
        .contains(keep, edgeShare, today)
        .doesNotContain(oldShare);

    // 캐릭터 행을 지우면(보관 정리·삭제 요청) 그 캐릭터의 순위 줄도 함께 지워진다.
    jdbc.sql("DELETE FROM characters WHERE character_name = '스냅숏가0' AND server_name = :s")
        .param("s", SERVER)
        .update();
    assertThat(rowsOf("스냅숏가0")).isZero();
    assertThat(
            jdbc.sql("SELECT COUNT(*) FROM ranking_daily WHERE snapshot_date = :d")
                .param("d", keep)
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void 창_밖이면_만들지_않는다() {
    표본();
    var today = LocalDate.now(DailySnapshotService.KST);
    for (var time : List.of(LocalTime.of(2, 59), LocalTime.of(5, 0), LocalTime.of(12, 0))) {
      var at = today.atTime(time).atZone(DailySnapshotService.KST).toInstant();
      var service = new DailySnapshotService(snapshotPort, Clock.fixed(at, ZoneOffset.UTC));
      assertThat(service.build()).as(time.toString()).isNull();
    }
    assertThat(jdbc.sql("SELECT COUNT(*) FROM stats_daily_run").query(Long.class).single())
        .isZero();
  }

  private record Stored(
      String name,
      String server,
      String className,
      long rankAll,
      long rankServer,
      long rankClass) {}

  private List<Stored> stored(String metric) {
    return jdbc.sql(
            "SELECT c.character_name, c.server_name, c.class_name, r.rank_all, r.rank_server,"
                + " r.rank_class FROM ranking_daily r JOIN characters c ON c.character_id = r.character_id"
                + " WHERE r.metric = :m AND c.server_name LIKE :s")
        .param("m", metric)
        .param("s", SERVER + "%")
        .query(
            (row, i) ->
                new Stored(
                    row.getString(1),
                    row.getString(2),
                    row.getString(3),
                    row.getLong(4),
                    row.getLong(5),
                    row.getLong(6)))
        .list();
  }

  private static Map<String, Stored> byName(List<Stored> rows) {
    var result = new HashMap<String, Stored>();
    for (var row : rows) result.put(row.name(), row);
    return result;
  }

  private long rowsOf(String name) {
    return jdbc.sql(
            "SELECT COUNT(*) FROM ranking_daily r JOIN characters c ON c.character_id = r.character_id"
                + " WHERE c.character_name = :n")
        .param("n", name)
        .query(Long.class)
        .single();
  }

  private List<LocalDate> dates(String table) {
    return jdbc.sql("SELECT DISTINCT snapshot_date FROM " + table).query(LocalDate.class).list();
  }

  /** /rankings를 끝까지 넘겨 이 시험 캐릭터의 순위(이름 → rank). */
  private Map<String, Long> liveRanks(String query) throws Exception {
    clearCache();
    var result = new HashMap<String, Long>();
    for (int page = 1; page <= 201; page++) {
      var data = data("/api/v1/rankings?size=100&page=" + page + "&" + query);
      var rows = data.path("rows");
      for (var row : rows)
        if (row.path("serverName").asText().startsWith(SERVER))
          result.put(row.path("characterName").asText(), row.path("rank").asLong());
      if (rows.size() < 100) break;
    }
    return result;
  }

  private void clearCache() {
    var keys = redis.keys("stats:v1:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  private void insert(
      String server,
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
        .param("server", server)
        .param("className", className)
        .param("itemLevel", new BigDecimal(itemLevel))
        .param("combatPower", new BigDecimal(combatPower))
        .param("at", refreshed.atOffset(ZoneOffset.UTC))
        .param("position", position)
        .update();
  }

  private JsonNode data(String path) {
    try (var client = HttpClient.newHttpClient()) {
      var response =
          client.send(
              HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(path + " " + response.body()).isEqualTo(200);
      return mapper.readTree(response.body()).path("data");
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
