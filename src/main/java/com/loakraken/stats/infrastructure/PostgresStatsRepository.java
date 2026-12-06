package com.loakraken.stats.infrastructure;

import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.application.StatsPort;
import com.loakraken.stats.application.StatsPort.GuildSort;
import com.loakraken.stats.application.StatsPort.RosterAggregate;
import com.loakraken.stats.application.StatsPort.RosterBasis;
import com.loakraken.stats.domain.ClassEngravingCatalog;
import com.loakraken.stats.domain.GuildDetail;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules.Metric;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * characters를 읽기 전용으로 집계한다. 모집단 = 프로필(전투력)을 확인했고 since 이후 갱신한 캐릭터. 모든 필터 값은 바인딩 파라미터이고, 열 이름은
 * Metric enum에서만 온다.
 */
@Repository
@Transactional(readOnly = true, timeout = 5)
class PostgresStatsRepository implements StatsPort {
  /** characters c가 처리정지 목록에 없다(B5). 모집단·커버리지·서버별 캐릭터 수에 같이 쓴다. */
  /** 처리정지 목록(public_exclusion)에 없는 캐릭터(별칭 c). 전체 인구 스냅샷도 같은 조건을 쓴다. */
  static final String NOT_EXCLUDED =
      "NOT EXISTS (SELECT 1 FROM public_exclusion e WHERE e.character_name = c.character_name"
          + " AND (e.server_name IS NULL OR e.server_name = c.server_name))";

  private final JdbcClient jdbc;
  private final JsonMapper mapper;
  private final GameEra era;

  PostgresStatsRepository(JdbcClient jdbc, JsonMapper mapper, GameEra era) {
    this.jdbc = jdbc;
    this.mapper = mapper;
    this.era = era;
  }

  @Override
  public Summary summary(StatsConditions conditions, Instant since) {
    var population = population(conditions, since);
    return population
        .statement(
            """
        SELECT COUNT(*) AS n, AVG(item_level) AS il_mean,
          percentile_cont(0.5) WITHIN GROUP (ORDER BY item_level) AS il_median,
          percentile_cont(0.5) WITHIN GROUP (ORDER BY combat_power) AS cp_median,
          percentile_cont(0.9) WITHIN GROUP (ORDER BY combat_power) AS cp_p90,
          COUNT(*) FILTER (WHERE position = 'DEALER') AS dealers,
          COUNT(*) FILTER (WHERE position = 'SUPPORT') AS supports,
          AVG(gem_mean_level) AS gem_mean, COUNT(gem_mean_level) AS gem_n
        FROM pop
        """,
            jdbc)
        .query(
            (row, index) ->
                new Summary(
                    row.getLong("n"),
                    round(row.getBigDecimal("il_mean")),
                    percentile(row.getBigDecimal("il_median")),
                    percentile(row.getBigDecimal("cp_median")),
                    percentile(row.getBigDecimal("cp_p90")),
                    row.getLong("dealers"),
                    row.getLong("supports"),
                    round(row.getBigDecimal("gem_mean")),
                    row.getLong("gem_n")))
        .single();
  }

  @Override
  public BestCombatPower bestCombatPower(StatsConditions conditions, Instant since) {
    // GROUPING SETS로 직업별 줄과 전체 줄(class_name 묶음 없음)을 한 번에 센다. class_name은 NOT NULL이라 GROUPING()으로 전체
    // 줄을 가린다.
    var rows =
        population(conditions, since)
            .statement(
                """
        SELECT class_name, GROUPING(class_name) AS whole, COUNT(*) AS n,
          AVG(best_combat_power) AS mean, MAX(best_combat_power) AS hi,
          percentile_cont(ARRAY[0.1, 0.25, 0.5, 0.75, 0.9]) WITHIN GROUP (ORDER BY best_combat_power) AS cp
        FROM pop WHERE best_combat_power IS NOT NULL
        GROUP BY GROUPING SETS ((class_name), ())
        """,
                jdbc)
            .query(
                (row, index) ->
                    Map.entry(
                        row.getInt("whole") == 1,
                        new BestCombatPowerRow(
                            row.getInt("whole") == 1 ? null : row.getString("class_name"),
                            row.getLong("n"),
                            round(row.getBigDecimal("mean")),
                            round(row.getBigDecimal("hi")),
                            percentiles(row.getArray("cp")))))
            .list();
    var overall =
        rows.stream()
            .filter(Map.Entry::getKey)
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(new BestCombatPowerRow(null, 0, null, null, List.of()));
    var classes =
        rows.stream()
            .filter(entry -> !entry.getKey())
            .map(Map.Entry::getValue)
            .sorted(
                java.util.Comparator.comparingLong(BestCombatPowerRow::count)
                    .reversed()
                    .thenComparing(BestCombatPowerRow::className))
            .toList();
    return new BestCombatPower(overall, classes);
  }

  @Override
  public List<ClassRow> classes(StatsConditions conditions, Instant since) {
    return population(conditions, since)
        .statement(
            """
        SELECT class_name, COUNT(*) AS n,
          COUNT(*) FILTER (WHERE position = 'DEALER') AS dealers,
          COUNT(*) FILTER (WHERE position = 'SUPPORT') AS supports,
          AVG(item_level) AS il_mean, AVG(gem_mean_level) AS gem_mean,
          percentile_cont(ARRAY[0.1, 0.25, 0.5, 0.75, 0.9]) WITHIN GROUP (ORDER BY combat_power) AS cp
        FROM pop GROUP BY class_name ORDER BY n DESC, class_name
        """,
            jdbc)
        .query(
            (row, index) ->
                new ClassRow(
                    row.getString("class_name"),
                    row.getLong("n"),
                    row.getLong("dealers"),
                    row.getLong("supports"),
                    round(row.getBigDecimal("il_mean")),
                    round(row.getBigDecimal("gem_mean")),
                    percentiles(row.getArray("cp"))))
        .list();
  }

  @Override
  public List<ClassEngravingRow> classEngravingTable(StatsConditions conditions, Instant since) {
    // 직업 표와 같은 집계를 직업 × 마지막 장비 요약의 직업 각인으로 나눈다. 빈 칭호는 직업 각인이 없는 것과 같다(null).
    return population(conditions, since)
        .statement(
            """
        SELECT p.class_name, NULLIF(BTRIM(s.ark_passive_title), '') AS title, COUNT(*) AS n,
          COUNT(*) FILTER (WHERE p.position = 'DEALER') AS dealers,
          COUNT(*) FILTER (WHERE p.position = 'SUPPORT') AS supports,
          AVG(p.item_level) AS il_mean, AVG(p.gem_mean_level) AS gem_mean,
          percentile_cont(ARRAY[0.1, 0.25, 0.5, 0.75, 0.9]) WITHIN GROUP (ORDER BY p.combat_power) AS cp
        FROM pop p LEFT JOIN LATERAL (SELECT e.ark_passive_title FROM character_equipment_summary e
          WHERE e.character_id = p.character_id AND e.game_era = :era ORDER BY e.observed_at DESC LIMIT 1) s ON TRUE
        GROUP BY p.class_name, 2 ORDER BY n DESC, p.class_name, 2
        """,
            jdbc)
        .query(
            (row, index) ->
                new ClassEngravingRow(
                    row.getString("title"),
                    new ClassRow(
                        row.getString("class_name"),
                        row.getLong("n"),
                        row.getLong("dealers"),
                        row.getLong("supports"),
                        round(row.getBigDecimal("il_mean")),
                        round(row.getBigDecimal("gem_mean")),
                        percentiles(row.getArray("cp")))))
        .list();
  }

  @Override
  public List<ServerRow> servers(StatsConditions conditions, Instant since) {
    // 모집단이 0명인 서버도 알고 있는 캐릭터·원정대 수는 보여 준다.
    var rows =
        population(conditions, since)
            .statement(
                """
            , known AS (
              SELECT server_name, COUNT(*) AS known, COUNT(DISTINCT roster_key) AS rosters
              FROM characters c WHERE %NOT_EXCLUDED% GROUP BY server_name),
            stat AS (
              SELECT server_name, COUNT(*) AS n,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY item_level) AS il_median,
                percentile_cont(0.5) WITHIN GROUP (ORDER BY combat_power) AS cp_median,
                COUNT(*) FILTER (WHERE position = 'DEALER') AS dealers,
                COUNT(*) FILTER (WHERE position = 'SUPPORT') AS supports,
                AVG(item_level) AS il_mean,
                percentile_cont(ARRAY[0.1, 0.25, 0.5, 0.75, 0.9]) WITHIN GROUP (ORDER BY combat_power) AS cp
              FROM pop GROUP BY server_name)
            SELECT k.server_name, COALESCE(s.n, 0) AS n, s.il_median, s.cp_median, k.known, k.rosters,
              COALESCE(s.dealers, 0) AS dealers, COALESCE(s.supports, 0) AS supports, s.il_mean, s.cp
            FROM known k LEFT JOIN stat s ON s.server_name = k.server_name
            ORDER BY n DESC, k.known DESC, k.server_name
            """
                    .replace("%NOT_EXCLUDED%", NOT_EXCLUDED),
                jdbc)
            .query(
                (row, index) ->
                    new ServerRow(
                        row.getString("server_name"),
                        row.getLong("n"),
                        percentile(row.getBigDecimal("il_median")),
                        percentile(row.getBigDecimal("cp_median")),
                        row.getLong("known"),
                        row.getLong("rosters"),
                        row.getLong("dealers"),
                        row.getLong("supports"),
                        round(row.getBigDecimal("il_mean")),
                        percentiles(row.getArray("cp"))))
            .list();
    if (conditions.server() == null) return rows;
    return rows.stream().filter(row -> row.serverName().equals(conditions.server())).toList();
  }

  @Override
  public Range range(StatsConditions conditions, Instant since, Metric metric) {
    String column = metric.column();
    return population(conditions, since)
        .statement(
            "SELECT COUNT(*) AS n, MIN(" + column + ") AS lo, MAX(" + column + ") AS hi FROM pop",
            jdbc)
        .query(
            (row, index) ->
                new Range(row.getLong("n"), row.getBigDecimal("lo"), row.getBigDecimal("hi")))
        .single();
  }

  @Override
  public List<Bin> histogram(
      StatsConditions conditions, Instant since, Metric metric, BigDecimal width) {
    String column = metric.column();
    return population(conditions, since)
        .statement(
            "SELECT FLOOR("
                + column
                + " / :width) * :width AS lower_bound, COUNT(*) AS n FROM pop GROUP BY 1 ORDER BY 1",
            jdbc)
        .param("width", width)
        .query(
            (row, index) ->
                new Bin(row.getBigDecimal("lower_bound").stripTrailingZeros(), row.getLong("n")))
        .list();
  }

  @Override
  public List<GemLevelCount> gemLevels(StatsConditions conditions, Instant since) {
    return population(conditions, since)
        .statement(
            """
            SELECT CASE WHEN gem_mean_level IS NULL THEN -1
                        WHEN gem_mean_level < 5 THEN 0
                        ELSE LEAST(FLOOR(gem_mean_level * 2), 20) END AS bucket,
                   COUNT(*) AS n
            FROM pop GROUP BY 1 ORDER BY 1
            """,
            jdbc)
        .query((row, index) -> new GemLevelCount(row.getInt("bucket"), row.getLong("n")))
        .list();
  }

  @Override
  public List<LevelCombatPowerRow> levelCombatPower(StatsConditions conditions, Instant since) {
    return population(conditions, since)
        .statement(
            """
            SELECT FLOOR(item_level / 5) * 5 AS lower_bound, COUNT(combat_power) AS n,
                   percentile_cont(0.5) WITHIN GROUP (ORDER BY combat_power) AS median
            FROM pop GROUP BY 1 ORDER BY 1
            """,
            jdbc)
        .query(
            (row, index) ->
                new LevelCombatPowerRow(
                    row.getBigDecimal("lower_bound").stripTrailingZeros(),
                    row.getLong("n"),
                    percentile(row.getBigDecimal("median"))))
        .list();
  }

  @Override
  public Standing standing(
      StatsConditions conditions, Instant since, Metric metric, BigDecimal value) {
    String column = metric.column();
    return population(conditions, since)
        .statement(
            "SELECT COUNT(*) FILTER (WHERE "
                + column
                + " > :value) AS greater, COUNT(*) AS n FROM pop",
            jdbc)
        .param("value", value)
        .query((row, index) -> new Standing(row.getLong("greater"), row.getLong("n")))
        .single();
  }

  @Override
  public BigDecimal nthHighest(StatsConditions conditions, Instant since, Metric metric, long k) {
    String column = metric.column();
    return population(conditions, since)
        .statement(
            "SELECT " + column + " FROM pop ORDER BY " + column + " DESC LIMIT 1 OFFSET :skip",
            jdbc)
        .param("skip", k - 1)
        .query(BigDecimal.class)
        .optional()
        .orElse(null);
  }

  @Override
  public List<Standing> standings(
      StatsConditions conditions, Instant since, List<StatsPort.Slice> slices) {
    if (slices.isEmpty()) return List.of();
    var params = new HashMap<String, Object>();
    return population(conditions, since)
        .statement(standingsSelect(slices, params), jdbc)
        .params(params)
        .query(
            (row, index) -> {
              var out = new ArrayList<Standing>(slices.size());
              for (int i = 0; i < slices.size(); i++)
                out.add(new Standing(row.getLong(2 * i + 1), row.getLong(2 * i + 2)));
              return out;
            })
        .single();
  }

  /**
   * {@link #standings}의 모집단 CTE 뒤 SELECT. 칸마다 모집단을 한 번 더 훑지 않고 한 번에서 칸 조건을 FILTER로 센다. 값은 params에
   * 넣는다.
   */
  static String standingsSelect(List<StatsPort.Slice> slices, Map<String, Object> params) {
    var select = new StringBuilder("SELECT ");
    for (int i = 0; i < slices.size(); i++) {
      var slice = slices.get(i);
      var scope = slice(slice.server(), slice.className(), slice.classNames(), i, params);
      if (i > 0) select.append(", ");
      select
          .append("COUNT(*) FILTER (WHERE ")
          .append(scope)
          .append(slice.metric().column())
          .append(" > :value")
          .append(i)
          .append("), COUNT(*) FILTER (WHERE ")
          .append(scope)
          .append("TRUE)");
      params.put("value" + i, slice.value());
    }
    return select.append(" FROM pop").toString();
  }

  @Override
  public List<BigDecimal> nthHighest(
      StatsConditions conditions, Instant since, List<StatsPort.Pick> picks) {
    if (picks.isEmpty()) return List.of();
    var params = new HashMap<String, Object>();
    return population(conditions, since)
        .statement(nthHighestSelect(picks, params), jdbc)
        .params(params)
        .query(
            (row, index) -> {
              var out = new ArrayList<BigDecimal>(picks.size());
              for (int i = 0; i < picks.size(); i++) out.add(row.getBigDecimal(i + 1));
              return out;
            })
        .single();
  }

  /**
   * {@link #nthHighest(StatsConditions, Instant, List)}의 SELECT: 칸마다 nthHighest와 같은 정렬(내림차순 k번째)을
   * 하위 질의로.
   */
  static String nthHighestSelect(List<StatsPort.Pick> picks, Map<String, Object> params) {
    var select = new StringBuilder("SELECT ");
    for (int i = 0; i < picks.size(); i++) {
      var pick = picks.get(i);
      String column = pick.metric().column();
      if (i > 0) select.append(", ");
      select
          .append("(SELECT ")
          .append(column)
          .append(" FROM pop WHERE ")
          .append(slice(pick.server(), pick.className(), pick.classNames(), i, params))
          .append("TRUE ORDER BY ")
          .append(column)
          .append(" DESC LIMIT 1 OFFSET :skip")
          .append(i)
          .append(')');
      params.put("skip" + i, pick.k() - 1);
    }
    return select.toString();
  }

  /**
   * 칸 i를 좁히는 조건(끝에 " AND "까지, 좁히지 않으면 빈 문자열). 값은 모두 params에 넣는다. 직업 여러 개는 모집단(population)과 같은 IN
   * 조건이다(Slice·Pick이 빈 목록을 null로 바꾼다).
   */
  private static String slice(
      String server, String className, List<String> classNames, int i, Map<String, Object> params) {
    var where = new StringBuilder();
    if (server != null) {
      where.append("server_name = :sliceServer").append(i).append(" AND ");
      params.put("sliceServer" + i, server);
    }
    if (className != null) {
      where.append("class_name = :sliceClass").append(i).append(" AND ");
      params.put("sliceClass" + i, className);
    }
    if (classNames != null) {
      where.append("class_name IN (:sliceClasses").append(i).append(") AND ");
      params.put("sliceClasses" + i, classNames);
    }
    return where.toString();
  }

  @Override
  public List<RankValue> valuesAtRanks(
      StatsConditions conditions, Instant since, Metric metric, java.util.Collection<Long> ranks) {
    if (ranks.isEmpty()) return List.of();
    String column = metric.column();
    // nthHighest와 같은 순서(내림차순)의 rank번째 값을 한 번의 정렬로. 같은 값이 여럿이면 어느 행이든 값은 같다.
    return population(conditions, since)
        .statement(
            "SELECT rn, v FROM (SELECT "
                + column
                + " AS v, row_number() OVER (ORDER BY "
                + column
                + " DESC) AS rn FROM pop) t WHERE rn IN (:ranks) ORDER BY rn",
            jdbc)
        .param("ranks", List.copyOf(ranks))
        .query((row, index) -> new RankValue(row.getLong("rn"), row.getBigDecimal("v")))
        .list();
  }

  /** 수집품 랭킹 공통 CTE(#295). */
  private static final String COLLECTIBLE_RANKED =
      """
      WITH totals AS (
        SELECT roster_key, SUM(point) AS point, SUM(max_point) AS max_point, MAX(observed_at) AS observed_at
        FROM roster_collectible GROUP BY roster_key
        HAVING MAX(observed_at) >= :since AND SUM(point) > 0 AND SUM(max_point) > 0),
      members AS (
        SELECT c.roster_key, c.character_name, c.server_name, c.class_name, c.item_level, c.image_url,
          ROW_NUMBER() OVER (PARTITION BY c.roster_key ORDER BY c.item_level DESC NULLS LAST, c.character_name) AS rn,
          COUNT(*) OVER (PARTITION BY c.roster_key) AS member_count
        FROM characters c JOIN totals t ON t.roster_key = c.roster_key
        WHERE NOT EXISTS (
            SELECT 1 FROM public_exclusion e
            WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name))
          AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))),
      ranked AS (
        SELECT t.roster_key, t.point, t.max_point, t.observed_at, m.character_name, m.server_name, m.class_name,
          m.item_level, m.member_count, m.image_url,
          RANK() OVER (ORDER BY ROUND(t.point * 100.0 / t.max_point, 2) DESC, t.point DESC) AS rank
        FROM totals t JOIN members m ON m.roster_key = t.roster_key AND (:characterUnit OR m.rn = 1))
      """;

  @Override
  public CollectiblePage collectibleRanking(
      String server, Instant since, boolean characterUnit, int offset, int limit) {
    // 전체 수는 행과 같은 조회에서 COUNT(*) OVER()로 받는다. 페이지가 범위를 넘어 행이 없을 때만 따로 센다.
    var totals = new long[] {0};
    var rows =
        jdbc.sql(
                COLLECTIBLE_RANKED
                    + "SELECT *, COUNT(*) OVER () AS total FROM ranked ORDER BY rank, character_name LIMIT :limit OFFSET :offset")
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("characterUnit", characterUnit)
            .param("limit", limit)
            .param("offset", offset)
            .query(
                (row, index) -> {
                  totals[0] = row.getLong("total");
                  return new CollectibleRow(
                      row.getLong("rank"),
                      row.getObject("roster_key", java.util.UUID.class),
                      row.getString("character_name"),
                      row.getString("server_name"),
                      row.getString("class_name"),
                      row.getBigDecimal("item_level"),
                      row.getLong("member_count"),
                      row.getLong("point"),
                      row.getLong("max_point"),
                      row.getTimestamp("observed_at").toInstant(),
                      row.getString("image_url"));
                })
            .list();
    long total = totals[0];
    if (rows.isEmpty() && offset > 0)
      total =
          jdbc.sql(COLLECTIBLE_RANKED + "SELECT COUNT(*) FROM ranked")
              .param("since", since.atOffset(ZoneOffset.UTC))
              .param("server", server)
              .param("characterUnit", characterUnit)
              .query(Long.class)
              .single();
    return new CollectiblePage(total, rows);
  }

  /**
   * 원정대 랭킹 공통 CTE(#297). %VALUE%는 RosterBasis에서만 오는 고정 식이고 %KEYS%는 빈 문자열 또는 roster_key 바인딩 조건이다. 관측
   * = 검색·프로필 갱신·원정대 확인 중 가장 늦은 시각이 since 뒤.
   */
  private static final String ROSTER_VALUED =
      """
      WITH members AS (
        SELECT c.roster_key, c.character_name, c.server_name, c.class_name, c.item_level, c.combat_power,
          c.image_url, c.expedition_level, (c.combat_power IS NOT NULL
            AND GREATEST(c.profile_refreshed_at, c.last_synced_at) >= :since) AS cp_observed
        FROM characters c
        WHERE c.roster_key IS NOT NULL
          AND GREATEST(c.last_synced_at, c.profile_refreshed_at, c.roster_scanned_at) >= :since
          AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))
          AND c.last_observed_era = :era
          AND NOT EXISTS (
            SELECT 1 FROM public_exclusion e
            WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name))
          %KEYS%),
      home AS (
        SELECT DISTINCT ON (roster_key) roster_key, server_name AS home_server
        FROM members ORDER BY roster_key, item_level DESC NULLS LAST, character_name, server_name),
      levels AS (
        SELECT c.roster_key, MAX(c.expedition_level) AS roster_level, COUNT(c.expedition_level) AS used_level
        FROM characters c
        WHERE c.roster_key IN (SELECT roster_key FROM home)
          AND GREATEST(c.last_synced_at, c.profile_refreshed_at, c.roster_scanned_at) >= :since
          AND NOT EXISTS (
            SELECT 1 FROM public_exclusion e
            WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name))
        GROUP BY c.roster_key),
      valued AS (
        SELECT m.*, %VALUE% AS value,
          ROW_NUMBER() OVER (PARTITION BY m.roster_key
            ORDER BY m.item_level DESC NULLS LAST, m.character_name) AS irn
        FROM members m JOIN home h ON h.roster_key = m.roster_key AND m.server_name = h.home_server)
      """;

  /**
   * 원정대 값은 한 서버 기준이다(비교 기준 B와 같은 규칙, PM 판정 10-18): 서버 조건이 있으면 그 서버, 없으면 원정대 대표 캐릭터(아이템 레벨 최고)의
   * 서버(home)만 남기고 식스맨·전체 평균·인원·전투력 미관측 제외를 그 범위로 센다. 원정대 레벨만은 계정 공통 값이라 서버 조건과 상관없이 원정대 모든 캐릭터의
   * 최댓값이다(levels). 식스맨(TOP6)은 그 안의 아이템 레벨 상위 6명(irn ≤ 6)이고, 평균은 6명보다 적어도 늘 6으로 나눈다(PM 판정 10-15).
   * used_top6은 그 6명 중 값이 있는 수다.
   */
  private static final String ROSTER_RANKED =
      """
      , rosters AS (
        SELECT v.roster_key, COUNT(*) AS member_count,
          COUNT(value) FILTER (WHERE irn <= 6) AS used_top6, COUNT(value) AS used_all,
          SUM(value) FILTER (WHERE irn <= 6) / 6 AS top6_avg, SUM(value) FILTER (WHERE irn <= 6) AS top6_sum,
          AVG(value) AS all_avg, l.roster_level, l.used_level,
          BOOL_OR(item_level >= 1640 AND NOT cp_observed) AS cp_missing
        FROM valued v JOIN levels l ON l.roster_key = v.roster_key
        GROUP BY v.roster_key, l.roster_level, l.used_level),
      scored AS (
        SELECT r.*, %SCORE% AS score, %USED% AS used FROM rosters r WHERE NOT (:cpBasis AND r.cp_missing)),
      ranked AS (
        SELECT s.roster_key, s.member_count, s.used, s.score, v.character_name, v.server_name, v.class_name,
          v.item_level, v.combat_power, v.image_url, RANK() OVER (ORDER BY ROUND(s.score, 2) DESC) AS rank
        FROM scored s JOIN valued v ON v.roster_key = s.roster_key AND v.irn = 1
        WHERE s.score IS NOT NULL)
      """;

  private static String rosterValue(RosterBasis basis) {
    return switch (basis) {
      case ITEM_LEVEL, ROSTER_LEVEL -> "m.item_level";
      case COMBAT_POWER -> "CASE WHEN m.cp_observed THEN m.combat_power END";
    };
  }

  private static String rosterSql(RosterBasis basis, RosterAggregate aggregate) {
    String score;
    String used;
    if (basis == RosterBasis.ROSTER_LEVEL) {
      score = "r.roster_level";
      used = "r.used_level";
    } else {
      score =
          switch (aggregate) {
            case TOP6_AVG -> "r.top6_avg";
            case TOP6_SUM -> "r.top6_sum";
            case ALL_AVG -> "r.all_avg";
          };
      used = aggregate == RosterAggregate.ALL_AVG ? "r.used_all" : "r.used_top6";
    }
    return ROSTER_VALUED.replace("%KEYS%", "").replace("%VALUE%", rosterValue(basis))
        + ROSTER_RANKED.replace("%SCORE%", score).replace("%USED%", used);
  }

  @Override
  public RosterPage rosterRanking(
      String server,
      Instant since,
      RosterBasis basis,
      RosterAggregate aggregate,
      int offset,
      int limit) {
    String base = rosterSql(basis, aggregate);
    boolean cpBasis = basis == RosterBasis.COMBAT_POWER;
    // 전체 수·제외 수는 행과 같은 조회에서 받는다. 행이 없을 때만 따로 센다.
    var counts = new long[] {0, 0};
    var rows =
        jdbc.sql(
                base
                    + """
                SELECT ranked.*, COUNT(*) OVER () AS total,
                  (SELECT COUNT(*) FROM rosters WHERE :cpBasis AND cp_missing) AS excluded
                FROM ranked ORDER BY rank, character_name LIMIT :limit OFFSET :offset
                """)
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("cpBasis", cpBasis)
            .param("era", era.current())
            .param("limit", limit)
            .param("offset", offset)
            .query(
                (row, index) -> {
                  counts[0] = row.getLong("total");
                  counts[1] = row.getLong("excluded");
                  return new RosterRow(
                      row.getLong("rank"),
                      row.getObject("roster_key", java.util.UUID.class),
                      row.getString("character_name"),
                      row.getString("server_name"),
                      row.getString("class_name"),
                      row.getBigDecimal("item_level"),
                      row.getBigDecimal("combat_power"),
                      row.getLong("member_count"),
                      row.getLong("used"),
                      row.getBigDecimal("score"),
                      row.getString("image_url"));
                })
            .list();
    if (rows.isEmpty())
      jdbc.sql(
              base
                  + "SELECT (SELECT COUNT(*) FROM ranked), (SELECT COUNT(*) FROM rosters WHERE :cpBasis AND cp_missing)")
          .param("since", since.atOffset(ZoneOffset.UTC))
          .param("server", server)
          .param("cpBasis", cpBasis)
          .param("era", era.current())
          .query(
              (ResultSet row) -> {
                counts[0] = row.getLong(1);
                counts[1] = row.getLong(2);
              });
    return new RosterPage(counts[0], counts[1], rows);
  }

  @Override
  public java.util.Map<java.util.UUID, List<RosterMember>> rosterComposition(
      java.util.Collection<java.util.UUID> rosterKeys,
      String server,
      Instant since,
      RosterBasis basis) {
    var result = new java.util.LinkedHashMap<java.util.UUID, List<RosterMember>>();
    if (rosterKeys.isEmpty()) return result;
    jdbc.sql(
            ROSTER_VALUED
                    .replace("%KEYS%", "AND c.roster_key IN (:keys)")
                    .replace("%VALUE%", rosterValue(basis))
                + "SELECT roster_key, character_name, class_name, value FROM valued"
                + " WHERE irn <= 6 AND value IS NOT NULL ORDER BY roster_key, irn")
        .param("since", since.atOffset(ZoneOffset.UTC))
        .param("server", server)
        .param("keys", rosterKeys)
        .param("era", era.current())
        .query(
            (ResultSet row) -> {
              result
                  .computeIfAbsent(row.getObject(1, java.util.UUID.class), key -> new ArrayList<>())
                  .add(new RosterMember(row.getString(2), row.getString(3), row.getBigDecimal(4)));
            });
    return result;
  }

  @Override
  public GuildMembers guildMembers(String server, String guild, Instant since) {
    // 원정대 키는 묶음 번호를 매길 때만 쓰고 응답에 내보내지 않는다(K28).
    var rosterKeys = new java.util.HashMap<String, java.util.UUID>();
    var rows =
        jdbc.sql(
                """
            SELECT c.character_name, c.class_name, c.item_level, c.combat_power, c.guild_name,
              c.guild_member_grade, c.profile_refreshed_at, c.roster_key
            FROM characters c
            WHERE c.server_name = :server AND c.guild_name IS NOT NULL
              AND lower(c.guild_name) = lower(:guild)
              AND c.item_level IS NOT NULL AND c.profile_refreshed_at >= :since
              AND %s
            """
                    .formatted(NOT_EXCLUDED))
            .param("server", server)
            .param("guild", guild)
            .param("since", since.atOffset(ZoneOffset.UTC))
            .query(
                (row, index) -> {
                  var key = row.getObject("roster_key", java.util.UUID.class);
                  if (key != null) rosterKeys.put(row.getString("character_name"), key);
                  return Map.entry(
                      row.getString("guild_name"),
                      new GuildDetail.Member(
                          row.getString("character_name"),
                          row.getString("class_name"),
                          row.getBigDecimal("item_level"),
                          row.getBigDecimal("combat_power"),
                          row.getString("guild_member_grade"),
                          instant(row.getObject("profile_refreshed_at", OffsetDateTime.class)),
                          null));
                })
            .list();
    if (rows.isEmpty()) return new GuildMembers(null, List.of());
    // 철자가 여럿이면 길드 랭킹에서 따로 세는 길드라 하나만 고른다. 요청과 정확히 같은 철자가 있으면 그것(랭킹의 그 줄에서 들어온 경우),
    // 없으면 길드원이 가장 많은 철자.
    var bySpelling = new java.util.TreeMap<String, List<GuildDetail.Member>>();
    for (var row : rows)
      bySpelling.computeIfAbsent(row.getKey(), key -> new ArrayList<>()).add(row.getValue());
    var exact = bySpelling.get(guild);
    if (exact != null) return new GuildMembers(guild, List.copyOf(exact), Map.copyOf(rosterKeys));
    var chosen =
        bySpelling.entrySet().stream()
            .max(
                java.util.Comparator.<Map.Entry<String, List<GuildDetail.Member>>>comparingInt(
                        entry -> entry.getValue().size())
                    .thenComparing(Map.Entry::getKey, java.util.Comparator.reverseOrder()))
            .orElseThrow();
    return new GuildMembers(
        chosen.getKey(), List.copyOf(chosen.getValue()), Map.copyOf(rosterKeys));
  }

  /**
   * 길드 랭킹 공통 CTE(#301). 길드 이름은 관측 이력 기록(profile_refreshed_at도 함께 갱신)에서만 쓰므로, 관측 =
   * profile_refreshed_at이 since 뒤(검색 스냅숏만 갱신된 행은 길드 이름이 오래됐을 수 있어 뺀다). %ORDER%는 GuildSort에서만 오는 고정
   * 식이다.
   */
  private static final String GUILD_RANKED =
      """
      WITH guilds AS (
        SELECT c.server_name, c.guild_name, COUNT(*) AS member_count, AVG(c.item_level) AS il_avg,
          SUM(c.item_level) AS il_sum,
          AVG(c.combat_power) FILTER (WHERE c.combat_power IS NOT NULL) AS cp_avg,
          COUNT(c.combat_power) AS cp_count,
          AVG(c.combat_power) FILTER (WHERE c.combat_power IS NOT NULL AND c.item_level >= :topItemLevel) AS cp_avg_top,
          COUNT(c.combat_power) FILTER (WHERE c.item_level >= :topItemLevel) AS cp_top_count,
          SUM(c.combat_power) AS cp_sum
        FROM characters c
        WHERE c.guild_name IS NOT NULL AND c.item_level IS NOT NULL
          AND c.profile_refreshed_at >= :since
          AND c.last_observed_era = :era
          AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))
          AND NOT EXISTS (
            SELECT 1 FROM public_exclusion e
            WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name))
        GROUP BY c.server_name, c.guild_name),
      ranked AS (
        SELECT g.*, RANK() OVER (ORDER BY ROUND(%ORDER%, 2) DESC NULLS LAST) AS rank
        FROM guilds g WHERE g.member_count >= :minMembers)
      """;

  /**
   * 길드 이름 일부(대소문자 무시). guild는 글자·숫자만 받으므로(컨트롤러 검증) LIKE 특수문자가 없다. 순위(ranked)를 먼저 매긴 뒤 이 조건으로 줄만
   * 고르므로 rank는 전체 순위 그대로다.
   */
  private static final String GUILD_MATCH =
      "(CAST(:guild AS VARCHAR) IS NULL OR guild_name ILIKE '%' || CAST(:guild AS VARCHAR) || '%')";

  @Override
  public GuildPage guildRanking(
      String server,
      Instant since,
      GuildSort sort,
      int minMembers,
      int offset,
      int limit,
      String guild) {
    String base =
        GUILD_RANKED.replace(
            "%ORDER%",
            switch (sort) {
              case AVG -> "g.il_avg";
              case SUM -> "g.il_sum";
              case CP_AVG -> "g.cp_avg_top";
              case CP_SUM -> "g.cp_sum";
            });
    var counts = new long[] {0, 0, 0, 0};
    var rows =
        jdbc.sql(
                base
                    + """
                SELECT ranked.*, (SELECT COUNT(*) FROM ranked) AS total,
                  (SELECT COUNT(*) FROM guilds WHERE member_count < :minMembers) AS excluded,
                  (SELECT COUNT(*) FROM guilds WHERE member_count < :minMembers AND %MATCH%) AS excluded_matches,
                  (SELECT COUNT(*) FROM ranked WHERE %MATCH%) AS matches
                FROM ranked WHERE %MATCH%
                ORDER BY rank, server_name, guild_name LIMIT :limit OFFSET :offset
                """
                        .replace("%MATCH%", GUILD_MATCH))
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("minMembers", minMembers)
            .param("topItemLevel", com.loakraken.stats.domain.GuildDetail.TOP_ITEM_LEVEL)
            .param("era", era.current())
            .param("guild", guild)
            .param("limit", limit)
            .param("offset", offset)
            .query(
                (row, index) -> {
                  counts[0] = row.getLong("total");
                  counts[1] = row.getLong("excluded");
                  counts[2] = row.getLong("excluded_matches");
                  counts[3] = row.getLong("matches");
                  return new GuildRow(
                      row.getLong("rank"),
                      row.getString("server_name"),
                      row.getString("guild_name"),
                      row.getLong("member_count"),
                      row.getBigDecimal("il_avg"),
                      row.getBigDecimal("il_sum"),
                      row.getBigDecimal("cp_avg"),
                      row.getLong("cp_count"),
                      row.getBigDecimal("cp_avg_top"),
                      row.getLong("cp_top_count"),
                      row.getBigDecimal("cp_sum"));
                })
            .list();
    if (rows.isEmpty())
      jdbc.sql(
              base
                  + "SELECT (SELECT COUNT(*) FROM ranked), (SELECT COUNT(*) FROM guilds WHERE member_count < :minMembers),"
                  + " (SELECT COUNT(*) FROM guilds WHERE member_count < :minMembers AND "
                  + GUILD_MATCH
                  + "), (SELECT COUNT(*) FROM ranked WHERE "
                  + GUILD_MATCH
                  + ")")
          .param("since", since.atOffset(ZoneOffset.UTC))
          .param("server", server)
          .param("minMembers", minMembers)
          .param("topItemLevel", com.loakraken.stats.domain.GuildDetail.TOP_ITEM_LEVEL)
          .param("era", era.current())
          .param("guild", guild)
          .query(
              (ResultSet row) -> {
                counts[0] = row.getLong(1);
                counts[1] = row.getLong(2);
                counts[2] = row.getLong(3);
                counts[3] = row.getLong(4);
              });
    return new GuildPage(
        counts[0],
        counts[1],
        guild == null ? null : counts[2],
        guild == null ? null : counts[3],
        rows);
  }

  /** 보유율 분모 원정대(#305): since 뒤 항목 관측 + 공개 캐릭터가 있음(server가 있으면 그 서버). */
  private static final String OWNERSHIP_ROSTERS =
      """
      WITH rosters AS (
        SELECT r.roster_key, r.item_ids, r.points FROM roster_collectible_item r
        WHERE r.observed_at >= :since
          AND EXISTS (
            SELECT 1 FROM characters c
            WHERE c.roster_key = r.roster_key
              AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))
              AND NOT EXISTS (
                SELECT 1 FROM public_exclusion e
                WHERE e.character_name = c.character_name
                  AND (e.server_name IS NULL OR e.server_name = c.server_name))))
      """;

  @Override
  public List<String> collectibleServers() {
    return jdbc.sql(
            """
        SELECT DISTINCT c.server_name FROM roster_collectible_item r
        JOIN characters c ON c.roster_key = r.roster_key ORDER BY c.server_name
        """)
        .query(String.class)
        .list();
  }

  @Override
  public CollectibleOwnership collectibleOwnership(String server, Instant since, String type) {
    long population =
        jdbc.sql(OWNERSHIP_ROSTERS + "SELECT COUNT(*) FROM rosters")
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .query(Long.class)
            .single();
    var items =
        jdbc.sql(
                OWNERSHIP_ROSTERS
                    + """
                , held AS (
                  SELECT u.item_id, u.point FROM rosters r
                  CROSS JOIN LATERAL unnest(r.item_ids, r.points) AS u(item_id, point))
                SELECT i.type, i.name, i.type_order, i.sort_order, i.max_point,
                  COUNT(h.item_id) FILTER (WHERE h.point > 0) AS owned,
                  COUNT(h.item_id) FILTER (WHERE h.point >= i.max_point) AS completed
                FROM collectible_item i LEFT JOIN held h ON h.item_id = i.item_id
                WHERE (CAST(:type AS VARCHAR) IS NULL OR i.type = CAST(:type AS VARCHAR))
                  AND i.last_seen_at >= :since
                GROUP BY i.item_id, i.type, i.name, i.type_order, i.sort_order, i.max_point
                ORDER BY i.type_order, i.type, i.sort_order, i.name
                """)
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("type", type)
            .query(
                (row, index) ->
                    new CollectibleOwnershipRow(
                        row.getString("type"),
                        row.getString("name"),
                        row.getInt("sort_order"),
                        row.getInt("max_point"),
                        row.getLong("owned"),
                        row.getLong("completed")))
            .list();
    return new CollectibleOwnership(population, items);
  }

  @Override
  public CollectibleStanding collectibleStanding(
      String characterName, String server, Instant since, boolean characterUnit) {
    var owner =
        jdbc.sql(
                """
            SELECT c.character_name, c.server_name, c.roster_key,
              (SELECT MAX(r.observed_at) FROM roster_collectible r WHERE r.roster_key = c.roster_key) AS observed_at,
              (SELECT SUM(r.point) FROM roster_collectible r WHERE r.roster_key = c.roster_key) AS point
            FROM characters c
            WHERE c.character_name = :name
              AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))
            ORDER BY c.server_name LIMIT 1
            """)
            .param("name", characterName)
            .param("server", server)
            .query(
                (row, index) ->
                    new Object[] {
                      row.getString(1),
                      row.getString(2),
                      row.getObject(3, java.util.UUID.class),
                      row.getObject(4, OffsetDateTime.class),
                      row.getObject(5, Long.class)
                    })
            .optional();
    long total =
        jdbc.sql(COLLECTIBLE_RANKED + "SELECT COUNT(*) FROM ranked")
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("characterUnit", characterUnit)
            .query(Long.class)
            .single();
    // 처리정지 목록 캐릭터는 관측이 없는 이름과 같은 응답이다(#363, EXCLUDED는 더 이상 쓰지 않음).
    boolean excluded =
        jdbc.sql(
                """
            SELECT EXISTS (SELECT 1 FROM public_exclusion e WHERE e.character_name = :name
              AND (e.server_name IS NULL OR CAST(:server AS VARCHAR) IS NULL
                   OR e.server_name = CAST(:server AS VARCHAR)))
            """)
            .param("name", characterName)
            .param("server", server)
            .query(Boolean.class)
            .single();
    if (excluded)
      return new CollectibleStanding("NOT_OBSERVED", characterName, null, null, total, null, null);
    if (owner.isEmpty())
      return new CollectibleStanding("NOT_OBSERVED", characterName, null, null, total, null, null);
    var found = owner.get();
    String name = (String) found[0];
    String serverName = (String) found[1];
    var rosterKey = (java.util.UUID) found[2];
    var observedAt = (OffsetDateTime) found[3];
    if (rosterKey == null || observedAt == null)
      return new CollectibleStanding("NOT_OBSERVED", name, serverName, null, total, null, null);
    if (observedAt.toInstant().isBefore(since))
      return new CollectibleStanding("INACTIVE", name, serverName, null, total, null, null);
    if (found[4] == null || (Long) found[4] <= 0)
      return new CollectibleStanding("NO_COLLECTIBLES", name, serverName, null, total, null, null);
    return jdbc.sql(
            COLLECTIBLE_RANKED
                + "SELECT rank, point, max_point FROM ranked WHERE roster_key = :roster"
                + " AND (NOT :characterUnit OR character_name = :name) LIMIT 1")
        .param("since", since.atOffset(ZoneOffset.UTC))
        .param("server", server)
        .param("characterUnit", characterUnit)
        .param("roster", rosterKey)
        .param("name", name)
        .query(
            (row, index) ->
                new CollectibleStanding(
                    null, name, serverName, row.getLong(1), total, row.getLong(2), row.getLong(3)))
        .optional()
        // 원정대의 공개 캐릭터가 모두 서버 필터 밖이면 순위에 없다.
        .orElse(new CollectibleStanding("NOT_OBSERVED", name, serverName, null, total, null, null));
  }

  /** 칭호 장착 확인 공통 CTE(#311): 프로필을 관측한 공개 캐릭터(원정대 키가 있는). */
  private static final String TITLE_MEMBERS =
      """
      WITH members AS (
        SELECT c.character_id, c.roster_key FROM characters c
        WHERE c.roster_key IS NOT NULL AND c.profile_refreshed_at >= :since
          AND (CAST(:server AS VARCHAR) IS NULL OR c.server_name = CAST(:server AS VARCHAR))
          AND NOT EXISTS (
            SELECT 1 FROM public_exclusion e
            WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name)))
      """;

  @Override
  public TitleEquip titleEquip(String server, Instant since, Instant recentSince, String title) {
    long population =
        jdbc.sql(TITLE_MEMBERS + "SELECT COUNT(DISTINCT roster_key) FROM members")
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .query(Long.class)
            .single();
    // 모집단 원정대(members)의 모든 공개 캐릭터 기록으로 원정대·칭호마다 기간 안 장착 여부, 처음 기록한 때를 모은다.
    var titles =
        jdbc.sql(
                TITLE_MEMBERS
                    + """
                , rosters AS (SELECT DISTINCT roster_key FROM members),
                roster_titles AS (
                  SELECT c.roster_key, t.title,
                    BOOL_OR(m.character_id IS NOT NULL AND t.last_observed_at >= :since) AS equipped,
                    MIN(t.first_observed_at) AS first_at, COUNT(DISTINCT t.character_id) AS chars
                  FROM character_title_observation t
                  JOIN characters c ON c.character_id = t.character_id
                  JOIN rosters r ON r.roster_key = c.roster_key
                  LEFT JOIN members m ON m.character_id = t.character_id
                  WHERE (CAST(:title AS VARCHAR) IS NULL OR t.title = CAST(:title AS VARCHAR))
                    AND NOT EXISTS (
                      SELECT 1 FROM public_exclusion e
                      WHERE e.character_name = c.character_name AND (e.server_name IS NULL OR e.server_name = c.server_name))
                  GROUP BY c.roster_key, t.title)
                SELECT title, COUNT(*) FILTER (WHERE equipped) AS rosters, COUNT(*) AS observed,
                  COUNT(*) FILTER (WHERE first_at >= :recent) AS recent, SUM(chars) AS characters
                FROM roster_titles GROUP BY title
                ORDER BY rosters DESC, observed DESC, title COLLATE "C"
                """)
            .param("since", since.atOffset(ZoneOffset.UTC))
            .param("recent", recentSince.atOffset(ZoneOffset.UTC))
            .param("server", server)
            .param("title", title)
            .query(
                (row, index) ->
                    new TitleEquipRow(
                        row.getString(1),
                        row.getLong(2),
                        row.getLong(3),
                        row.getLong(4),
                        row.getLong(5)))
            .list();
    return new TitleEquip(population, titles);
  }

  @Override
  public EmblemEquip emblemEquip(StatsConditions conditions, Instant since) {
    // 모집단 = 다른 통계·헤더와 같은 공통 모집단(조건 전부, 지금 시기) 가운데 휘장 정보를 관측한(emblems_observed_at) 캐릭터(QA P2-1).
    // 그래서 휘장 표본은 같은 조건의 헤더 표본을 넘지 않고, 역할·직업·레벨·대표만 같은 필터가 모두 적용된다.
    String members =
        ", members AS (SELECT p.character_id FROM pop p JOIN characters c ON c.character_id = p.character_id"
            + " WHERE c.emblems_observed_at IS NOT NULL) ";
    long[] counts = {0, 0};
    population(conditions, since)
        .statement(
            members
                + """
            SELECT COUNT(*),
              COUNT(*) FILTER (WHERE NOT EXISTS (SELECT 1 FROM character_emblem x WHERE x.character_id = m.character_id))
            FROM members m
            """,
            jdbc)
        .query(
            (ResultSet row) -> {
              counts[0] = row.getLong(1);
              counts[1] = row.getLong(2);
            });
    var emblems =
        population(conditions, since)
            .statement(
                members
                    + """
                SELECT x.icon_url, COUNT(*) AS n FROM character_emblem x JOIN members m ON m.character_id = x.character_id
                GROUP BY x.icon_url ORDER BY n DESC, x.icon_url COLLATE "C"
                """,
                jdbc)
            .query((row, index) -> new EmblemRow(row.getString(1), row.getLong(2)))
            .list();
    return new EmblemEquip(counts[0], counts[1], emblems);
  }

  @Override
  public java.util.Map<java.util.UUID, List<CollectibleType>> collectibleTypes(
      java.util.Collection<java.util.UUID> rosterKeys) {
    var result = new java.util.LinkedHashMap<java.util.UUID, List<CollectibleType>>();
    if (rosterKeys.isEmpty()) return result;
    jdbc.sql(
            "SELECT roster_key, type, point, max_point FROM roster_collectible WHERE roster_key IN (:keys) ORDER BY roster_key, sort_order")
        .param("keys", rosterKeys)
        .query(
            (java.sql.ResultSet row) -> {
              result
                  .computeIfAbsent(row.getObject(1, java.util.UUID.class), key -> new ArrayList<>())
                  .add(new CollectibleType(row.getString(2), row.getInt(3), row.getInt(4)));
            });
    return result;
  }

  @Override
  public RankingPage ranking(
      StatsConditions conditions,
      Instant since,
      Metric metric,
      int offset,
      int limit,
      String classEngraving) {
    String column = metric.column();
    String tie = metric == Metric.COMBAT_POWER ? "item_level" : "combat_power";
    var rows = new ArrayList<RankingRow>();
    long[] total = {0};
    String order = column + " DESC, " + tie + " DESC, character_name, server_name";
    // 순위를 먼저 매겨 한 페이지만 자른 뒤, 그 행에만 마지막 장비 요약(아크 패시브 K32)을 붙인다.
    population(conditions, since, classEngraving, era.current())
        .statement(
            ", ranked AS (SELECT character_id, character_name, server_name, class_name, position,"
                + " item_level, combat_power, best_combat_power, image_url, guild_name, "
                + rankOver(metric, null)
                + " AS rnk, COUNT(*) OVER () AS total FROM pop ORDER BY "
                + order
                + " LIMIT :limit OFFSET :offset)"
                + " SELECT r.*, s.ark_passive_title,"
                + " CAST(s.features -> 'arkPassive' -> 'points' ->> 'evolution' AS INTEGER) AS ap_evolution,"
                + " CAST(s.features -> 'arkPassive' -> 'points' ->> 'enlightenment' AS INTEGER) AS ap_enlightenment,"
                + " CAST(s.features -> 'arkPassive' -> 'points' ->> 'leap' AS INTEGER) AS ap_leap,"
                + " s.features -> 'weapon' -> 'esther' IS NOT NULL AS esther,"
                + " CAST(s.features -> 'weapon' -> 'esther' ->> 'refineLevel' AS INTEGER) AS esther_refine,"
                + " CAST(s.features -> 'weapon' -> 'esther' ->> 'ellaStage' AS INTEGER) AS esther_ella"
                + " FROM ranked r LEFT JOIN LATERAL (SELECT e.ark_passive_title, e.features"
                + " FROM character_equipment_summary e WHERE e.character_id = r.character_id AND e.game_era = :era"
                + " ORDER BY e.observed_at DESC LIMIT 1) s ON TRUE ORDER BY "
                + order,
            jdbc)
        .param("limit", limit)
        .param("offset", offset)
        .query(
            (ResultSet row) -> {
              total[0] = row.getLong("total");
              rows.add(
                  new RankingRow(
                      row.getLong("rnk"),
                      row.getString("character_name"),
                      row.getString("server_name"),
                      row.getString("class_name"),
                      row.getString("position"),
                      row.getBigDecimal("item_level"),
                      row.getBigDecimal("combat_power"),
                      row.getBigDecimal("best_combat_power"),
                      arkPassive(row),
                      estherWeapon(row),
                      row.getString("image_url"),
                      row.getString("guild_name"),
                      row.getObject("character_id", java.util.UUID.class)));
            });
    // 요청 페이지가 범위를 넘으면 행이 없어 total을 따로 센다.
    if (rows.isEmpty())
      total[0] =
          population(conditions, since, classEngraving, era.current())
              .statement("SELECT COUNT(*) FROM pop", jdbc)
              .query(Long.class)
              .single();
    return new RankingPage(total[0], rows);
  }

  @Override
  public Map<String, Long> classEngravingCounts(StatsConditions conditions, Instant since) {
    var counts = new HashMap<String, Long>();
    population(conditions, since)
        .statement(
            "SELECT NULLIF(BTRIM(s.ark_passive_title), '') AS title, COUNT(*) AS n FROM pop p"
                + " LEFT JOIN LATERAL (SELECT e.ark_passive_title FROM character_equipment_summary e"
                + " WHERE e.character_id = p.character_id AND e.game_era = :era ORDER BY e.observed_at DESC LIMIT 1) s ON TRUE"
                + " GROUP BY 1",
            jdbc)
        .query(
            (ResultSet row) -> {
              counts.merge(row.getString("title"), row.getLong("n"), Long::sum);
            });
    return counts;
  }

  /** 마지막 장비 요약의 아크 패시브(K32). 요약이 없거나 모든 값이 없으면 null. */
  private static ArkPassiveSummary arkPassive(ResultSet row) throws java.sql.SQLException {
    // 빈 칭호는 직업 각인이 없는 것과 같다(null).
    var title = row.getString("ark_passive_title");
    if (title != null && title.isBlank()) title = null;
    var evolution = (Integer) row.getObject("ap_evolution", Integer.class);
    var enlightenment = (Integer) row.getObject("ap_enlightenment", Integer.class);
    var leap = (Integer) row.getObject("ap_leap", Integer.class);
    if (title == null && evolution == null && enlightenment == null && leap == null) return null;
    return new ArkPassiveSummary(evolution, enlightenment, leap, title);
  }

  /** 마지막 장비 요약의 에스더 무기(K32). 에스더 무기가 아니면 요약에 값이 없어 null. */
  private static EstherWeapon estherWeapon(ResultSet row) throws java.sql.SQLException {
    if (!row.getBoolean("esther")) return null;
    return new EstherWeapon(
        (Integer) row.getObject("esther_refine", Integer.class),
        (Integer) row.getObject("esther_ella", Integer.class));
  }

  @Override
  public EfficiencyPage efficiencyRanking(
      StatsConditions conditions, Instant since, EfficiencyColumns columns, int offset, int limit) {
    String column = columns.column();
    String versionColumn = columns.versionColumn();
    // 지금 규칙 버전(공통 상수) 값만 센다. 모델이 바뀌면 다음 관측 때 다시 저장된 캐릭터부터 들어간다.
    var version = columns.ruleVersion();
    var rows = new ArrayList<EfficiencyRow>();
    long[] total = {0};
    String filter =
        " WHERE "
            + column
            + " IS NOT NULL AND "
            + versionColumn
            + " = :version"
            + (columns.dealersOnly() ? " AND position = 'DEALER'" : "")
            // 2부 대비 막기: 판정이 있는 행(막기 켜짐) 또는 전부(카드 끄기 켜짐)를 뺀다. NULL·빈 문자열은 통과.
            + switch (columns.shapeFilter()) {
              case NONE -> "";
              case FAILED -> " AND (shape_verdict IS NULL OR shape_verdict = '')";
              case ALL -> " AND FALSE";
            };
    population(conditions, since)
        .statement(
            "SELECT character_name, server_name, class_name, position, item_level, combat_power, "
                + column
                + " AS value, efficiency_observed_at, image_url, RANK() OVER (ORDER BY "
                + column
                + " DESC) AS rnk, COUNT(*) OVER () AS total FROM pop"
                + filter
                + " ORDER BY "
                + column
                + " DESC, combat_power DESC, character_name, server_name LIMIT :limit OFFSET :offset",
            jdbc)
        .param("version", version)
        .param("limit", limit)
        .param("offset", offset)
        .query(
            (ResultSet row) -> {
              total[0] = row.getLong("total");
              var observed =
                  row.getObject("efficiency_observed_at", java.time.OffsetDateTime.class);
              rows.add(
                  new EfficiencyRow(
                      row.getLong("rnk"),
                      row.getString("character_name"),
                      row.getString("server_name"),
                      row.getString("class_name"),
                      row.getString("position"),
                      row.getBigDecimal("item_level"),
                      row.getBigDecimal("combat_power"),
                      row.getBigDecimal("value"),
                      observed == null ? null : observed.toInstant(),
                      row.getString("image_url")));
            });
    // 요청 페이지가 범위를 넘으면 행이 없어 total을 따로 센다.
    if (rows.isEmpty())
      total[0] =
          population(conditions, since)
              .statement("SELECT COUNT(*) FROM pop" + filter, jdbc)
              .param("version", version)
              .query(Long.class)
              .single();
    return new EfficiencyPage(total[0], version, rows);
  }

  @Override
  public ClassBuildSamples classBuildSamples(StatsConditions conditions, Instant since) {
    long population =
        population(conditions, since)
            .statement("SELECT COUNT(*) FROM pop", jdbc)
            .query(Long.class)
            .single();
    // 캐릭터마다 마지막 장비 요약 1행에서 집계에 쓰는 부분만 꺼낸다(M12). 상위 목록(M26)용 이름·서버·전투력·확인 시각도 함께.
    var samples = new ArrayList<com.loakraken.stats.domain.ClassBuilds.Sample>();
    var characters = new ArrayList<ClassBuildCharacter>();
    population(conditions, since)
        .statement(
            """
            SELECT p.item_level, s.ark_passive_title, p.character_name, p.server_name, p.combat_power,
              (SELECT c.profile_refreshed_at FROM characters c WHERE c.character_id = p.character_id)
                AS observed_at,
              CAST(jsonb_build_object(
                'engravings', s.features -> 'engravings',
                'gems', s.features -> 'gems',
                'cards', s.features -> 'cards',
                'points', s.features -> 'arkPassive' -> 'points',
                'stats', s.features -> 'stats',
                'bracelet', s.features -> 'braceletLines',
                'schema', s.schema_version,
                'cores', s.features -> 'arkGrid' -> 'cores',
                'skills', s.features -> 'skills') AS TEXT) AS parts
            FROM pop p JOIN LATERAL (
              SELECT e.ark_passive_title, e.features, e.schema_version
              FROM character_equipment_summary e
              WHERE e.character_id = p.character_id AND e.game_era = :era
              ORDER BY e.observed_at DESC LIMIT 1) s ON TRUE
            """,
            jdbc)
        .query(
            (ResultSet row) -> {
              samples.add(
                  com.loakraken.stats.application.ClassBuildSampleReader.fromParts(
                      row.getBigDecimal("item_level"),
                      row.getString("ark_passive_title"),
                      row.getString("parts")));
              var observed = row.getObject("observed_at", OffsetDateTime.class);
              characters.add(
                  new ClassBuildCharacter(
                      row.getString("character_name"),
                      row.getString("server_name"),
                      row.getBigDecimal("item_level"),
                      row.getBigDecimal("combat_power"),
                      observed == null ? null : observed.toInstant()));
            });
    return new ClassBuildSamples(population, List.copyOf(samples), List.copyOf(characters));
  }

  @Override
  public Coverage coverage() {
    return jdbc.sql(
            """
        SELECT COUNT(*) FILTER (WHERE combat_power IS NOT NULL AND last_observed_era = :era) AS observed,
          COUNT(*) AS known, COUNT(DISTINCT roster_key) AS accounts
        FROM characters c WHERE %s
        """
                .formatted(NOT_EXCLUDED))
        .param("era", era.current())
        .query(
            (row, index) ->
                new Coverage(
                    row.getLong("observed"), row.getLong("known"), row.getLong("accounts")))
        .single();
  }

  @Override
  public Optional<Target> target(String characterName) {
    return jdbc.sql(
            """
        SELECT character_name, server_name, class_name, position, item_level, combat_power,
          profile_refreshed_at
        FROM characters WHERE character_name = :name AND combat_power IS NOT NULL
          AND last_observed_era = :era
        ORDER BY profile_refreshed_at DESC NULLS LAST LIMIT 1
        """)
        .param("name", characterName)
        .param("era", era.current())
        .query(
            (row, index) ->
                new Target(
                    row.getString("character_name"),
                    row.getString("server_name"),
                    row.getString("class_name"),
                    row.getString("position"),
                    row.getBigDecimal("item_level"),
                    row.getBigDecimal("combat_power"),
                    instant(row.getObject("profile_refreshed_at", OffsetDateTime.class))))
        .optional();
  }

  @Override
  public boolean excluded(Target target) {
    return jdbc.sql(
            """
        SELECT EXISTS (SELECT 1 FROM public_exclusion e
          WHERE e.character_name = :name AND (e.server_name IS NULL OR e.server_name = :server))
        """)
        .param("name", target.characterName())
        .param("server", target.serverName())
        .query(Boolean.class)
        .single();
  }

  @Override
  public String exclusionRevision() {
    return jdbc.sql(StopListRevisionSql.REVISION).query(String.class).single();
  }

  @Override
  public java.util.Set<Named> stopListed(java.util.Collection<Named> characters) {
    var names =
        characters.stream()
            .map(Named::characterName)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    if (names.isEmpty()) return java.util.Set.of();
    var listed = new java.util.ArrayList<Named>();
    jdbc.sql(
            "SELECT character_name, server_name FROM public_exclusion WHERE character_name IN (:names)")
        .param("names", names)
        .query(
            (ResultSet row) -> {
              listed.add(new Named(row.getString("character_name"), row.getString("server_name")));
            });
    // 서버를 비운 항목은 모든 서버의 같은 이름이다.
    var hits = new java.util.HashSet<Named>();
    for (var character : characters)
      for (var entry : listed)
        if (entry.characterName().equals(character.characterName())
            && (entry.serverName() == null || entry.serverName().equals(character.serverName())))
          hits.add(character);
    return java.util.Set.copyOf(hits);
  }

  @Override
  public boolean contains(StatsConditions conditions, Instant since, Target target) {
    return population(conditions, since)
        .statement(
            "SELECT EXISTS (SELECT 1 FROM pop WHERE server_name = :tServer AND character_name = :tName)",
            jdbc)
        .param("tServer", target.serverName())
        .param("tName", target.characterName())
        .query(Boolean.class)
        .single();
  }

  /**
   * 모집단 CTE와 그 바인딩 값. 처리정지 목록(public_exclusion)의 캐릭터는 모든 통계·랭킹에서 뺀다(B5). 집계마다 모집단이 같아야 응답 사이의 차이로
   * 처리정지 수를 거꾸로 셀 수 없다(M12 판정, 2026-10-09 '집계는 포함' 결정을 바꿈).
   */
  /** 지금 데이터 시기의 모집단. */
  private Population population(StatsConditions c, Instant since) {
    return population(c, since, null, era.current());
  }

  /**
   * classEngraving(공백을 뺀 값)이 있으면 마지막 장비 요약의 직업 각인이 같은(공백 무시) 캐릭터만 남긴다(#618). 요약이 없는 캐릭터는 빠진다. 장비 요약
   * 인덱스(character_id, observed_at DESC)로 캐릭터마다 한 행만 읽는다.
   */
  /**
   * 랭킹 순위 식(동률은 같은 순위). /rankings와 일별 스냅숏(DailySnapshot)이 같이 쓴다. partition이 null이면 모집단 전체, 아니면 그 열
   * 안에서 센다(서버·직업 필터를 준 /rankings와 같은 순위).
   */
  static String rankOver(Metric metric, String partition) {
    return "RANK() OVER ("
        + (partition == null ? "" : "PARTITION BY " + partition + " ")
        + "ORDER BY "
        + metric.column()
        + " DESC)";
  }

  /**
   * 모집단: gameEra 시기에 관측한 캐릭터만(last_observed_era, 2부 대비 12-04). 아직 다시 관측하지 않은 개편 전 캐릭터는 개편 뒤 순위·통계에
   * 들어가지 않는다. 처리정지 목록 조건(NOT_EXCLUDED)은 그대로 함께 건다(대신하지 않음). 장비 요약도 같은 시기의 요약만 읽는다(:era).
   */
  static Population population(
      StatsConditions c, Instant since, String classEngraving, int gameEra) {
    var where =
        new StringBuilder(
            "c.combat_power IS NOT NULL AND c.profile_refreshed_at >= :since AND c.item_level >= :ilMin"
                + " AND c.last_observed_era = :era");
    var params = new HashMap<String, Object>();
    params.put("era", gameEra);
    params.put("since", since.atOffset(ZoneOffset.UTC));
    params.put("ilMin", c.itemLevelMin());
    if (c.itemLevelMax() != null) {
      where.append(" AND c.item_level <= :ilMax");
      params.put("ilMax", c.itemLevelMax());
    }
    if (c.combatPowerMin() != null) {
      where.append(" AND c.combat_power >= :cpMin");
      params.put("cpMin", c.combatPowerMin());
    }
    if (c.combatPowerMax() != null) {
      where.append(" AND c.combat_power <= :cpMax");
      params.put("cpMax", c.combatPowerMax());
    }
    if (c.server() != null) {
      where.append(" AND c.server_name = :server");
      params.put("server", c.server());
    }
    if (c.role() != null) {
      where.append(" AND c.position = :role");
      params.put("role", c.role().name());
    }
    if (c.className() != null) {
      where.append(" AND c.class_name = :className");
      params.put("className", c.className());
    }
    // 직업 여러 개(랭킹 직업군 필터): 정렬·중복 없는 알려진 직업 이름(컨트롤러가 검증, 최대 직업 수).
    if (c.classNames() != null) {
      where.append(" AND c.class_name IN (:classNames)");
      params.put("classNames", c.classNames());
    }
    // 길드(랭킹, 서버와 함께만 — 컨트롤러가 검사): 대소문자 없이(색인 (server_name, lower(guild_name))).
    if (c.guild() != null) {
      where.append(" AND lower(c.guild_name) = lower(:guild)");
      params.put("guild", c.guild());
    }
    if (c.representativeOnly())
      // 같은 원정대(같은 서버·같은 roster_key)에서 아이템 레벨이 가장 높은 캐릭터. 동률이면 이름순 첫 캐릭터.
      // 처리정지 목록 캐릭터는 대표 후보에서도 빠진다(목록 캐릭터가 대표면 그 원정대는 다음 캐릭터가 대표).
      // 텍스트 블록은 앞 공백을 지우므로 구분 공백을 따로 붙인다.
      where
          .append(' ')
          .append(
              """
           AND (c.roster_key IS NULL OR NOT EXISTS (
             SELECT 1 FROM characters o
             WHERE o.roster_key = c.roster_key AND o.server_name = c.server_name
               AND (o.item_level > c.item_level
                    OR (o.item_level = c.item_level AND o.character_name < c.character_name))
               AND NOT EXISTS (SELECT 1 FROM public_exclusion oe WHERE oe.character_name = o.character_name
                    AND (oe.server_name IS NULL OR oe.server_name = o.server_name))))""");
    if (classEngraving != null) {
      where.append(
          " AND REGEXP_REPLACE((SELECT e.ark_passive_title FROM character_equipment_summary e"
              + " WHERE e.character_id = c.character_id AND e.game_era = :era ORDER BY e.observed_at DESC LIMIT 1),"
              + " '\\s', '', 'g') = :classEngraving");
      params.put("classEngraving", ClassEngravingCatalog.compact(classEngraving));
    }
    where.append(" AND ").append(NOT_EXCLUDED);
    String cte =
        "WITH pop AS (SELECT c.character_id, c.character_name, c.server_name, c.class_name, c.item_level,"
            + " c.combat_power, c.best_combat_power, c.position, c.gem_mean_level, c.bracelet_efficiency_pct,"
            + " c.bracelet_rule_version, c.ark_grid_gem_pct, c.ark_grid_rule_version,"
            + " c.bracelet_real_pct, c.bracelet_real_rule_version, c.ark_grid_real_pct,"
            + " c.ark_grid_real_rule_version, c.efficiency_observed_at, c.shape_verdict, c.image_url,"
            + " c.guild_name FROM characters c WHERE "
            + where
            + ") ";
    return new Population(cte, params);
  }

  record Population(String cte, Map<String, Object> params) {
    JdbcClient.StatementSpec statement(String sql, JdbcClient jdbc) {
      return jdbc.sql(cte + sql).params(params);
    }
  }

  private static List<BigDecimal> percentiles(Array array) throws SQLException {
    if (array == null) return List.of();
    var values = (Object[]) array.getArray();
    var result = new ArrayList<BigDecimal>();
    for (var value : values) result.add(value == null ? null : percentile(value.toString()));
    return result;
  }

  /**
   * percentile_cont 결과(double precision)를 소수 둘째 자리로. 정확한 값이 x.xx5인데 double로 x.xx4999…가 되면 그대로 반올림하면
   * 한 자리 낮아진다(L5 대조: 1853.265 → 1853.26). 값이 소수 둘째 자리 원본의 보간이라 double 오차는 1e-10보다 훨씬 작으므로, 먼저 소수 열째
   * 자리에서 잡음을 지운 뒤 반올림한다.
   */
  static BigDecimal percentile(String doubleText) {
    return percentile(new BigDecimal(doubleText));
  }

  /** {@link #percentile(String)}와 같다. JDBC가 double 열을 BigDecimal로 준 값(요약·서버 중앙값·p90)에 쓴다. */
  static BigDecimal percentile(BigDecimal value) {
    return value == null
        ? null
        : value
            .setScale(10, java.math.RoundingMode.HALF_UP)
            .setScale(2, java.math.RoundingMode.HALF_UP);
  }

  private static BigDecimal round(BigDecimal value) {
    return value == null ? null : value.setScale(2, java.math.RoundingMode.HALF_UP);
  }

  private static Instant instant(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }
}
