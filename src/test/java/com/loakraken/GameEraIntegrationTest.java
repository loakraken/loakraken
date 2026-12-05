package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterHistoryPort;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.CharacterSibling;
import com.loakraken.stats.application.DailySnapshotPort;
import com.loakraken.stats.application.DailySnapshotService;
import com.loakraken.stats.application.PopulationSnapshotPort;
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
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 데이터 시기(2부 대비, PM 총괄 12-04, 설계 메모 '2부 데이터 시기 표시'). 이 앱은 시기 2(2부부터)로 뜬다. 시기 1 기록은 개편 전 값이라 지금 값과 섞지
 * 않는다: 순위·통계·인구는 지금 시기에 관측한 캐릭터만 세고, 추이·순위 기록·관측 이력은 기본이 지금 시기이며 era로 지난 시기를 따로 읽는다. 최고 전투력은 시기가
 * 바뀌면 새로 잡는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "game.era=2",
      "character.roster-combat-power.marker-secret=test-roster-marker-secret-0123456789"
    })
class GameEraIntegrationTest {
  private static final String SERVER = "시기서버";
  private static final String CLASS = "시기직업";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired CharacterHistoryPort history;
  @Autowired DailySnapshotPort snapshots;
  @Autowired PopulationSnapshotPort population;
  @MockitoBean CharacterDetailsPort detailsPort;
  private final JsonMapper mapper = new JsonMapper();
  private final Instant now = Instant.now();
  private final LocalDate today = LocalDate.now(DailySnapshotService.KST);

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM ranking_daily").update();
    jdbc.sql("DELETE FROM class_share_daily").update();
    jdbc.sql("DELETE FROM stats_daily_run").update();
    jdbc.sql("DELETE FROM stats_population_snapshot").update();
    jdbc.sql("DELETE FROM stats_population_snapshot_meta").update();
    for (var table : List.of("character_title_observation", "character_observation"))
      jdbc.sql(
              "DELETE FROM "
                  + table
                  + " WHERE character_id IN (SELECT character_id FROM characters WHERE server_name = :s)")
          .param("s", SERVER)
          .update();
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = new ArrayList<String>();
    for (var pattern :
        List.of(
            "stats:v1:*",
            "character:v11:시기*",
            "character:v1:시기*",
            "roster-cp:v1:refresh:*",
            "roster-cp:v1:transient:*",
            "roster-cp:v1:fetched:*",
            "lostark:client-limit:*")) {
      var found = redis.keys(pattern);
      if (found != null) keys.addAll(found);
    }
    if (!keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 시기가_바뀐_뒤_첫_관측은_최고_전투력을_새로_잡고_같은_값이어도_새_관측_줄을_만든다() {
    // 개편 전(시기 1) 기록: 최고 5000, 마지막 관측 3000.
    var id = insert("시기가", "3000.00", 1, now.minus(1, ChronoUnit.DAYS));
    best(id, "5000.00");
    observation(id, 1, "1690", "3000.00", now.minus(1, ChronoUnit.DAYS));
    // 개편 전 장비 관측 값(젬·팔찌·젬 효율·원본 형태·포지션).
    armoryValues(id, now.minus(1, ChronoUnit.DAYS));

    history.record(profile("시기가", "3000.00"), now);
    // 프로필만 읽은 기록이라 장비 관측 값은 새로 오지 않는다: 시기가 바뀐 첫 기록에서 비운다(계산 검증 #1325 지적).
    assertThat(armoryColumns(id)).containsOnlyNulls();
    // 같은 시기의 장비 관측이 다시 채우면, 같은 시기의 프로필 기록은 그 값을 그대로 둔다.
    armoryValues(id, now.plusSeconds(30));
    history.record(profile("시기가", "3000.00"), now.plusSeconds(40));
    assertThat(armoryColumns(id)).doesNotContainNull();

    var row =
        jdbc.sql(
                "SELECT best_combat_power, last_observed_era FROM characters WHERE character_id = :id")
            .param("id", id)
            .query((r, i) -> new Object[] {r.getBigDecimal(1), r.getInt(2)})
            .single();
    // 개편 전 최고(5000)와 섞지 않는다: 시기 2의 첫 관측 값.
    assertThat((BigDecimal) row[0]).isEqualByComparingTo("3000.00");
    assertThat(row[1]).isEqualTo(2);
    // 값이 같아도 시기가 다르면 이어 붙이지 않고 새 관측 줄(시기 2)을 만든다.
    assertThat(
            jdbc.sql(
                    "SELECT game_era FROM character_observation WHERE character_id = :id"
                        + " ORDER BY observed_at")
                .param("id", id)
                .query(Integer.class)
                .list())
        .containsExactly(1, 2);

    // 같은 시기 안에서는 지금처럼 GREATEST.
    history.record(profile("시기가", "3200.00"), now.plusSeconds(60));
    history.record(profile("시기가", "3100.00"), now.plusSeconds(120));
    assertThat(
            jdbc.sql("SELECT best_combat_power FROM characters WHERE character_id = :id")
                .param("id", id)
                .query(BigDecimal.class)
                .single())
        .isEqualByComparingTo("3200.00");
  }

  @Test
  void 관측_이력은_기본이_지금_시기이고_era로_지난_시기를_따로_읽는다() throws Exception {
    var id = insert("시기나", "3000.00", 2, now);
    observation(id, 1, "1680", "2900.00", now.minus(3, ChronoUnit.DAYS));
    observation(id, 2, "1700", "3000.00", now.minus(1, ChronoUnit.DAYS));
    var base =
        "/api/v1/characters/history?characterName=" + enc("시기나") + "&serverName=" + enc(SERVER);

    var current = data(base);
    assertThat(current.path("era").asInt()).isEqualTo(2);
    assertThat(current.path("points")).hasSize(1);
    assertThat(current.at("/points/0/itemLevel").decimalValue()).isEqualByComparingTo("1700");

    var past = data(base + "&era=1");
    assertThat(past.path("era").asInt()).isEqualTo(1);
    assertThat(past.path("points")).hasSize(1);
    assertThat(past.at("/points/0/itemLevel").decimalValue()).isEqualByComparingTo("1680");

    // era=2(지금)와 era 없음은 같은 답이다.
    assertThat(data(base + "&era=2")).isEqualTo(current);
    // 숫자만, 1..지금 시기. 그 밖은 늘 같은 400 본문이다(큰 수도 500이 아님).
    assertSameBadRequest(base, "3", "0", "abc", "%2B1", "99999999999", "1.0", "%201", "-1", "");
  }

  @Test
  void 일별_스냅숏은_지금_시기에_관측한_캐릭터만_세고_순위_기록과_직업_비율은_시기를_섞지_않는다() throws Exception {
    for (int i = 0; i < 5; i++)
      insert("시기순위" + i, "%d.00".formatted(3100 - i * 10), 2, now.minus(1, ChronoUnit.HOURS));
    // 아직 다시 관측하지 않은 개편 전 캐릭터: 전투력이 가장 높지만 세지 않는다.
    insert("시기옛", "9999.00", 1, now.minus(1, ChronoUnit.HOURS));
    스냅숏(1);
    var yesterday = today.minusDays(1);
    assertThat(
            jdbc.sql("SELECT DISTINCT game_era FROM stats_daily_run WHERE snapshot_date = :d")
                .param("d", yesterday)
                .query(Integer.class)
                .list())
        .containsExactly(2);
    assertThat(
            jdbc.sql(
                    "SELECT COUNT(*) FROM ranking_daily r JOIN characters c USING (character_id)"
                        + " WHERE c.character_name = '시기옛'")
                .query(Long.class)
                .single())
        .isZero();
    assertThat(
            jdbc.sql(
                    "SELECT characters FROM class_share_daily WHERE snapshot_date = :d AND class_name = :c")
                .param("d", yesterday)
                .param("c", CLASS)
                .query(Long.class)
                .single())
        .isEqualTo(5L);

    // 개편 전(시기 1) 날짜: 3일 전, 순위 7위.
    var old = today.minusDays(3);
    var revision =
        jdbc.sql("SELECT exclusion_revision FROM stats_daily_run LIMIT 1")
            .query(String.class)
            .single();
    run(old, "RANK", revision, null, 1);
    run(old, "CLASS_SHARE", revision, 6L, 1);
    jdbc.sql(
            "INSERT INTO ranking_daily (snapshot_date, metric, character_id, rank_all, rank_server, rank_class)"
                + " SELECT :d, 'COMBAT_POWER', character_id, 7, 7, 7 FROM characters"
                + " WHERE character_name = '시기순위0' AND server_name = :s")
        .param("d", old)
        .param("s", SERVER)
        .update();
    jdbc.sql(
            "INSERT INTO class_share_daily (snapshot_date, class_name, characters, dealers, supports)"
                + " VALUES (:d, :c, 6, 6, 0)")
        .param("d", old)
        .param("c", CLASS)
        .update();

    var rankBase =
        "/api/v1/characters/rank-history?characterName="
            + enc("시기순위0")
            + "&serverName="
            + enc(SERVER);
    var ranks = data(rankBase);
    assertThat(ranks.path("era").asInt()).isEqualTo(2);
    assertThat(dates(ranks.path("points"))).containsExactly(yesterday.toString());
    var pastRanks = data(rankBase + "&era=1");
    assertThat(pastRanks.path("era").asInt()).isEqualTo(1);
    assertThat(dates(pastRanks.path("points"))).containsExactly(old.toString());
    assertThat(pastRanks.at("/points/0/rankAll").asLong()).isEqualTo(7);
    assertSameBadRequest(rankBase, "3", "x");

    var trend = data("/api/v1/stats/class-share-trend");
    assertThat(trend.path("era").asInt()).isEqualTo(2);
    assertThat(dates(trend.path("dates"))).containsExactly(yesterday.toString());
    var pastTrend = data("/api/v1/stats/class-share-trend?era=1");
    assertThat(pastTrend.path("era").asInt()).isEqualTo(1);
    assertThat(dates(pastTrend.path("dates"))).containsExactly(old.toString());
    assertSameBadRequest("/api/v1/stats/class-share-trend?days=30", "3", "x");
  }

  @Test
  void 랭킹은_지난_시기_캐릭터를_빼고_어제가_다른_시기면_어제_순위와_비교하지_않는다() throws Exception {
    for (int i = 0; i < 3; i++)
      insert("시기랭킹" + i, "%d.00".formatted(3100 - i * 10), 2, now.minus(1, ChronoUnit.HOURS));
    insert("시기랭킹옛", "9999.00", 1, now.minus(1, ChronoUnit.HOURS));
    // 그제는 지금 시기로 만든 날(처리정지 목록 값을 얻으려고), 어제는 개편 전(시기 1)에 만든 날이다.
    스냅숏(2);
    var yesterday = today.minusDays(1);
    var revision =
        jdbc.sql("SELECT exclusion_revision FROM stats_daily_run LIMIT 1")
            .query(String.class)
            .single();
    run(yesterday, "RANK", revision, null, 1);
    jdbc.sql(
            "INSERT INTO ranking_daily (snapshot_date, metric, character_id, rank_all, rank_server, rank_class)"
                + " SELECT :d, 'COMBAT_POWER', character_id, 2, 2, 2 FROM characters"
                + " WHERE character_name = '시기랭킹0' AND server_name = :s")
        .param("d", yesterday)
        .param("s", SERVER)
        .update();

    var data = data("/api/v1/rankings?metric=COMBAT_POWER&server=" + enc(SERVER));
    var names = new ArrayList<String>();
    data.path("rows").forEach(row -> names.add(row.path("characterName").asText()));
    assertThat(names).containsExactly("시기랭킹0", "시기랭킹1", "시기랭킹2");
    assertThat(data.path("meta").has("previousSnapshotDate")).isFalse();
    assertThat(data.at("/rows/0").has("previousRank")).isFalse();
  }

  @Test
  void 전체_인구는_지금_시기에_관측한_캐릭터만_센다() throws Exception {
    for (int i = 0; i < 3; i++) insert("시기인구" + i, "3000.00", 2, now.minus(1, ChronoUnit.HOURS));
    insert("시기인구옛", "3000.00", 1, now.minus(1, ChronoUnit.HOURS));
    population.build(today, today.minusWeeks(12));

    var data = data("/api/v1/stats/population?server=" + enc(SERVER));
    assertThat(data.path("era").asInt()).isEqualTo(2);
    assertThat(data.path("total").asLong()).isEqualTo(3);
    assertThat(
            jdbc.sql("SELECT game_era FROM stats_population_snapshot_meta WHERE snapshot_date = :d")
                .param("d", today)
                .query(Integer.class)
                .single())
        .isEqualTo(2);
  }

  @Test
  void 원정대_전투력은_지난_시기_기록을_값으로_주지_않고_표시해_총합에_섞이지_않게_한다() throws Exception {
    when(detailsPort.fetchSiblings(anyString()))
        .thenReturn(
            List.of(
                new CharacterSibling("시기원정가", SERVER, "바드", 70, new BigDecimal("1700")),
                new CharacterSibling("시기원정나", SERVER, "바드", 70, new BigDecimal("1690"))));
    insert("시기원정가", "3100.00", 2, now.minus(1, ChronoUnit.HOURS));
    var old = insert("시기원정나", "3000.00", 1, now.minus(1, ChronoUnit.HOURS));
    best(old, "3500.00");

    var response = get("/api/v1/characters/roster-combat-power?characterName=" + enc("시기원정가"));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    // 웹 계약 고정용: previousEra=true 줄이 있는 응답(시기 2).
    ApiContractFixture.write("roster-combat-power-previous-era.json", response.body());
    var data = mapper.readTree(response.body()).path("data");
    var items = data.path("items");
    assertThat(items.at("/0/combatPower").decimalValue()).isEqualByComparingTo("3100.00");
    assertThat(items.at("/0/previousEra").asBoolean()).isFalse();
    assertThat(items.at("/1/combatPower").isNull()).isTrue();
    assertThat(items.at("/1/bestCombatPower").isNull()).isTrue();
    assertThat(items.at("/1/combatPowerObservedAt").isNull()).isTrue();
    assertThat(items.at("/1/previousEra").asBoolean()).isTrue();
    assertThat(data.path("missingCount").asInt()).isEqualTo(1);
  }

  private void assertSameBadRequest(String base, String... values) throws Exception {
    String first = null;
    for (var value : values) {
      var response = get(base + "&era=" + value);
      assertThat(response.statusCode()).as("era=" + value).isEqualTo(400);
      assertThat(response.body()).as("era=" + value).contains("INVALID_REQUEST");
      if (first == null) first = response.body();
      assertThat(response.body()).as("era=" + value).isEqualTo(first);
    }
  }

  private void run(LocalDate date, String kind, String revision, Long populationValue, int era) {
    jdbc.sql(
            "INSERT INTO stats_daily_run (snapshot_date, kind, built_at, exclusion_revision, row_count, population, game_era)"
                + " VALUES (:d, :k, now(), :r, 1, :p, :e)")
        .param("d", date)
        .param("k", kind)
        .param("r", revision)
        .param("p", populationValue)
        .param("e", era)
        .update();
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

  private UUID insert(String name, String combatPower, int era, Instant refreshed) {
    var id = UUID.randomUUID();
    jdbc.sql(
            """
        INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
          combat_power, last_synced_at, profile_refreshed_at, position, last_observed_era)
        VALUES (:id, :name, :server, :className, 1700, :combatPower, :at, :at, 'DEALER', :era)
        """)
        .param("id", id)
        .param("name", name)
        .param("server", SERVER)
        .param("className", CLASS)
        .param("combatPower", new BigDecimal(combatPower))
        .param("at", refreshed.atOffset(ZoneOffset.UTC))
        .param("era", era)
        .update();
    return id;
  }

  private void armoryValues(UUID id, Instant at) {
    jdbc.sql(
            """
        UPDATE characters SET gem_mean_level = 6.00, bracelet_efficiency_pct = 14.42,
          bracelet_rule_version = 'b', ark_grid_gem_pct = 4.27, ark_grid_rule_version = 'g',
          bracelet_real_pct = 12.00, bracelet_real_rule_version = 'br', ark_grid_real_pct = 3.00,
          ark_grid_real_rule_version = 'gr', shape_verdict = '', efficiency_observed_at = :at,
          position = 'DEALER', position_observed_at = :at
        WHERE character_id = :id
        """)
        .param("at", at.atOffset(ZoneOffset.UTC))
        .param("id", id)
        .update();
  }

  private List<Object> armoryColumns(UUID id) {
    return jdbc.sql(
            """
        SELECT gem_mean_level, bracelet_efficiency_pct, bracelet_rule_version, ark_grid_gem_pct,
          ark_grid_rule_version, bracelet_real_pct, bracelet_real_rule_version, ark_grid_real_pct,
          ark_grid_real_rule_version, shape_verdict, efficiency_observed_at, position, position_observed_at
        FROM characters WHERE character_id = :id
        """)
        .param("id", id)
        .query(
            (r, i) -> {
              var values = new ArrayList<Object>();
              for (int c = 1; c <= 13; c++) values.add(r.getObject(c));
              return (List<Object>) values;
            })
        .single();
  }

  private void best(UUID id, String combatPower) {
    jdbc.sql("UPDATE characters SET best_combat_power = :cp WHERE character_id = :id")
        .param("cp", new BigDecimal(combatPower))
        .param("id", id)
        .update();
  }

  private void observation(UUID id, int era, String itemLevel, String combatPower, Instant at) {
    jdbc.sql(
            """
        INSERT INTO character_observation (observation_id, character_id, observed_at, last_confirmed_at,
          class_name, character_level, item_level, combat_power, game_era)
        VALUES (:oid, :id, :at, :at, '바드', 70, :il, :cp, :era)
        """)
        .param("oid", UUID.randomUUID())
        .param("id", id)
        .param("at", at.atOffset(ZoneOffset.UTC))
        .param("il", new BigDecimal(itemLevel))
        .param("cp", new BigDecimal(combatPower))
        .param("era", era)
        .update();
  }

  private static CharacterProfile profile(String name, String combatPower) {
    return new CharacterProfile(
        name,
        SERVER,
        "바드",
        70,
        new BigDecimal("1690"),
        new BigDecimal(combatPower),
        null,
        null,
        null,
        null,
        List.of());
  }

  private static List<String> dates(JsonNode points) {
    var dates = new ArrayList<String>();
    points.forEach(point -> dates.add(point.path("date").asText()));
    return dates;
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
