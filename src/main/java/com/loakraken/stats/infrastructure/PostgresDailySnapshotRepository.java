package com.loakraken.stats.infrastructure;

import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.application.DailySnapshotPort;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules.Metric;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 랭킹·통계 일별 스냅숏(ranking_daily·class_share_daily·stats_daily_run). 순위는 /rankings와 같은 모집단({@link
 * PostgresStatsRepository#population})과 같은 순위 식({@link PostgresStatsRepository#rankOver})으로 센다(복사
 * 없음).
 *
 * <p>처리정지 목록(보안 12-02): 만들기는 한 스냅숏(REPEATABLE READ)에서 목록 값과 모집단을 함께 읽는다(만드는 사이 목록에서 빠졌다가 다시 든 캐릭터를
 * 세지 않음, 칭호 스냅숏 #864와 같음). 만들기와 목록 반영은 같은 잠금을 쓰고, 서비스가 만들기 바로 뒤에 목록 반영을 한 번 더 한다(만드는 사이 새로 든 캐릭터의
 * 줄을 지움). 목록 반영은 주기마다 목록 캐릭터 전부의 순위 줄을 지운다.
 *
 * <p>데이터 시기(2부 대비 12-04): 만들 때 지금 시기에 관측한 캐릭터만 센다(모집단의 last_observed_era). 그날의 시기는
 * stats_daily_run.game_era에 적고, ranking_daily·class_share_daily는 그날 줄의 시기를 따른다. 읽을 때는 한 시기의 날짜만
 * 읽는다('어제 순위'·추이가 시기를 넘지 않음).
 */
@Repository
class PostgresDailySnapshotRepository implements DailySnapshotPort {
  /** 스냅숏 쓰기·목록 반영을 인스턴스 사이에 한 번에 하나로(트랜잭션 잠금). 값은 이 작업 전용 임의 상수. */
  static final long LOCK = 0x6c6b5f6461696cL;

  static final String RANK = "RANK";
  static final String CLASS_SHARE = "CLASS_SHARE";

  /** 1~4명 칸은 저장하지 않는다(NULL, 보안 12-02). */
  static final int MIN_CELL = 5;

  private static final String CURRENT = "(" + StopListRevisionSql.REVISION + ")";

  private final JdbcClient jdbc;
  private final GameEra era;

  PostgresDailySnapshotRepository(JdbcClient jdbc, GameEra era) {
    this.jdbc = jdbc;
    this.era = era;
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public boolean built(LocalDate date) {
    return jdbc.sql(
                "SELECT COUNT(*) FROM stats_daily_run WHERE snapshot_date = :date"
                    + " AND game_era = :era AND exclusion_revision = "
                    + CURRENT)
            .param("date", date)
            .param("era", era.current())
            .query(Long.class)
            .single()
        == 2;
  }

  @Override
  @Transactional(isolation = Isolation.REPEATABLE_READ, timeout = 120)
  public Built build(
      LocalDate date,
      Instant builtAt,
      StatsConditions conditions,
      Instant since,
      LocalDate keepRanksFrom,
      LocalDate keepSharesFrom) {
    lock();
    var revision = revision();
    var purged = purge(revision);
    var gameEra = era.current();
    jdbc.sql("DELETE FROM ranking_daily WHERE snapshot_date = :date OR snapshot_date < :keep")
        .param("date", date)
        .param("keep", keepRanksFrom)
        .update();
    jdbc.sql("DELETE FROM class_share_daily WHERE snapshot_date = :date OR snapshot_date < :keep")
        .param("date", date)
        .param("keep", keepSharesFrom)
        .update();
    jdbc.sql(
            "DELETE FROM stats_daily_run WHERE snapshot_date = :date"
                + " OR (kind = 'RANK' AND snapshot_date < :keepRanks)"
                + " OR (kind = 'CLASS_SHARE' AND snapshot_date < :keepShares)")
        .param("date", date)
        .param("keepRanks", keepRanksFrom)
        .param("keepShares", keepSharesFrom)
        .update();
    long rankRows = 0;
    for (var metric : List.of(Metric.COMBAT_POWER, Metric.ITEM_LEVEL))
      // 전체·서버 안·직업 안 순위 = /rankings(필터 없음·server만·className 하나만)와 같은 순위.
      rankRows +=
          PostgresStatsRepository.population(conditions, since, null, gameEra)
              .statement(
                  "INSERT INTO ranking_daily"
                      + " (snapshot_date, metric, character_id, rank_all, rank_server, rank_class)"
                      + " SELECT :date, :metric, character_id, "
                      + PostgresStatsRepository.rankOver(metric, null)
                      + ", "
                      + PostgresStatsRepository.rankOver(metric, "server_name")
                      + ", "
                      + PostgresStatsRepository.rankOver(metric, "class_name")
                      + " FROM pop",
                  jdbc)
              .param("date", date)
              .param("metric", metric.name())
              .update();
    // 전체 서버만, 1~4명 칸은 NULL(딜러·서포터·역할 모름 가운데 하나라도 1~4면 딜러·서포터 둘 다, 보안 12-02).
    long shareRows =
        PostgresStatsRepository.population(conditions, since, null, gameEra)
            .statement(
                """
                , counted AS (SELECT class_name, COUNT(*) AS n,
                  COUNT(*) FILTER (WHERE position = 'DEALER') AS d,
                  COUNT(*) FILTER (WHERE position = 'SUPPORT') AS s FROM pop GROUP BY class_name)
                INSERT INTO class_share_daily (snapshot_date, class_name, characters, dealers, supports)
                SELECT :date, class_name,
                  CASE WHEN n BETWEEN 1 AND :small THEN NULL ELSE n END,
                  CASE WHEN d BETWEEN 1 AND :small OR s BETWEEN 1 AND :small
                    OR n - d - s BETWEEN 1 AND :small THEN NULL ELSE d END,
                  CASE WHEN d BETWEEN 1 AND :small OR s BETWEEN 1 AND :small
                    OR n - d - s BETWEEN 1 AND :small THEN NULL ELSE s END
                FROM counted
                """,
                jdbc)
            .param("date", date)
            .param("small", MIN_CELL - 1)
            .update();
    // 분모는 저장한 칸의 합이다(참 모집단이 아님, 보안 12-02 F1): 참 모집단을 두면 숨긴 칸이 하나뿐인 날 그 칸 = 모집단 − 보이는 칸 합으로 드러난다.
    long population =
        jdbc.sql(
                "SELECT COALESCE(SUM(characters), 0) FROM class_share_daily WHERE snapshot_date = :date")
            .param("date", date)
            .query(Long.class)
            .single();
    insertRun(date, RANK, builtAt, revision, rankRows, null, gameEra);
    insertRun(date, CLASS_SHARE, builtAt, revision, shareRows, population, gameEra);
    return new Built(rankRows, shareRows, purged);
  }

  @Override
  @Transactional(timeout = 30)
  public Purged applyExclusion() {
    lock();
    return purge(revision());
  }

  /** 목록 캐릭터 전부의 순위 줄을 지우고(목록이 그대로여도 매번) RANK 날짜의 목록 값을 지금 값으로 바꾼다. 직업 비율은 지난 목록 값으로 만든 날짜를 지운다. */
  private Purged purge(String revision) {
    long rankRows =
        jdbc.sql(
                "DELETE FROM ranking_daily r USING characters c WHERE r.character_id = c.character_id"
                    + " AND NOT "
                    + PostgresStatsRepository.NOT_EXCLUDED)
            .update();
    jdbc.sql(
            "UPDATE stats_daily_run SET exclusion_revision = :revision"
                + " WHERE kind = 'RANK' AND exclusion_revision <> :revision")
        .param("revision", revision)
        .update();
    var stale =
        jdbc.sql(
                "SELECT snapshot_date FROM stats_daily_run WHERE kind = 'CLASS_SHARE'"
                    + " AND exclusion_revision <> :revision")
            .param("revision", revision)
            .query(LocalDate.class)
            .list();
    if (!stale.isEmpty()) {
      jdbc.sql("DELETE FROM class_share_daily WHERE snapshot_date IN (:dates)")
          .param("dates", stale)
          .update();
      jdbc.sql(
              "DELETE FROM stats_daily_run WHERE kind = 'CLASS_SHARE' AND snapshot_date IN (:dates)")
          .param("dates", stale)
          .update();
    }
    return new Purged(rankRows, stale.size());
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public boolean rankBuilt(LocalDate date) {
    return jdbc.sql(
            "SELECT EXISTS (SELECT 1 FROM stats_daily_run WHERE snapshot_date = :date"
                + " AND kind = 'RANK' AND game_era = :era AND exclusion_revision = "
                + CURRENT
                + ")")
        .param("date", date)
        .param("era", era.current())
        .query(Boolean.class)
        .single();
  }

  /** 순위 열(호출하는 쪽이 고정 값만 준다 — 값을 SQL에 잇기 때문에 이 목록 밖이면 거절). */
  private static final java.util.Set<String> RANK_COLUMNS =
      java.util.Set.of("rank_all", "rank_server", "rank_class");

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public java.util.Map<java.util.UUID, Long> ranks(
      LocalDate date, String metric, String column, java.util.Collection<java.util.UUID> ids) {
    if (!RANK_COLUMNS.contains(column)) throw new IllegalArgumentException("순위 열: " + column);
    var result = new java.util.HashMap<java.util.UUID, Long>();
    if (ids.isEmpty()) return result;
    jdbc.sql(
            "SELECT character_id, "
                + column
                + " FROM ranking_daily WHERE snapshot_date = :date AND metric = :metric"
                + " AND character_id IN (:ids)")
        .param("date", date)
        .param("metric", metric)
        .param("ids", java.util.List.copyOf(ids))
        .query(
            (java.sql.ResultSet row) -> {
              result.put(row.getObject(1, java.util.UUID.class), row.getLong(2));
            });
    return result;
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public List<RankPoint> rankHistory(
      String characterName, String serverName, String metric, LocalDate from, int gameEra) {
    // 처리정지 목록은 같은 질의에서 바로 본다(NOT_EXCLUDED, 보안 12-03 조건 1). 날짜는 RANK가 지금 목록 값으로 있는 날만.
    return jdbc.sql(
            "SELECT d.snapshot_date, d.rank_all, d.rank_server, d.rank_class"
                + " FROM characters c JOIN ranking_daily d ON d.character_id = c.character_id"
                + " JOIN stats_daily_run r ON r.snapshot_date = d.snapshot_date AND r.kind = 'RANK'"
                + " AND r.game_era = :era AND r.exclusion_revision = "
                + CURRENT
                + " WHERE c.character_name = :name AND c.server_name = :server"
                + " AND d.metric = :metric AND d.snapshot_date >= :from AND "
                + PostgresStatsRepository.NOT_EXCLUDED
                + " ORDER BY d.snapshot_date")
        .param("name", characterName)
        .param("server", serverName)
        .param("metric", metric)
        .param("from", from)
        .param("era", gameEra)
        .query(
            (row, i) ->
                new RankPoint(
                    row.getObject(1, LocalDate.class),
                    row.getLong(2),
                    row.getLong(3),
                    row.getLong(4)))
        .list();
  }

  @Override
  @Transactional(readOnly = true, timeout = 10)
  public List<ShareDay> shares(LocalDate from, int gameEra) {
    var days = new java.util.LinkedHashMap<LocalDate, ShareDay>();
    jdbc.sql(
            "SELECT r.snapshot_date, r.population FROM stats_daily_run r"
                + " WHERE r.kind = 'CLASS_SHARE' AND r.snapshot_date >= :from AND r.game_era = :era"
                + " AND r.exclusion_revision = "
                + CURRENT
                + " ORDER BY r.snapshot_date")
        .param("from", from)
        .param("era", gameEra)
        .query(
            (java.sql.ResultSet row) -> {
              var date = row.getObject(1, LocalDate.class);
              days.put(date, new ShareDay(date, row.getLong(2), new java.util.ArrayList<>()));
            });
    if (days.isEmpty()) return List.of();
    jdbc.sql(
            "SELECT snapshot_date, class_name, characters, dealers, supports FROM class_share_daily"
                + " WHERE snapshot_date IN (:dates) ORDER BY snapshot_date, class_name")
        .param("dates", List.copyOf(days.keySet()))
        .query(
            (java.sql.ResultSet row) -> {
              var day = days.get(row.getObject(1, LocalDate.class));
              if (day != null)
                day.rows()
                    .add(
                        new ShareRow(
                            row.getString(2),
                            (Long) row.getObject(3),
                            (Long) row.getObject(4),
                            (Long) row.getObject(5)));
            });
    return days.values().stream()
        .map(day -> new ShareDay(day.date(), day.population(), List.copyOf(day.rows())))
        .toList();
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public List<BuiltDay> builtDays(int limit) {
    return jdbc.sql(
            "SELECT s.snapshot_date, GREATEST(r.built_at, s.built_at), s.population"
                + " FROM stats_daily_run s JOIN stats_daily_run r"
                + " ON r.snapshot_date = s.snapshot_date AND r.kind = 'RANK'"
                + " WHERE s.kind = 'CLASS_SHARE' AND s.game_era = :era AND r.game_era = :era"
                + " AND s.exclusion_revision = "
                + CURRENT
                + " AND r.exclusion_revision = "
                + CURRENT
                + " ORDER BY s.snapshot_date DESC LIMIT :limit")
        .param("limit", limit)
        .param("era", era.current())
        .query(
            (row, i) ->
                new BuiltDay(
                    row.getObject(1, LocalDate.class),
                    row.getObject(2, java.time.OffsetDateTime.class).toInstant(),
                    row.getLong(3)))
        .list();
  }

  private void insertRun(
      LocalDate date,
      String kind,
      Instant builtAt,
      String revision,
      long rows,
      Long population,
      int gameEra) {
    jdbc.sql(
            "INSERT INTO stats_daily_run"
                + " (snapshot_date, kind, built_at, exclusion_revision, row_count, population, game_era)"
                + " VALUES (:date, :kind, :builtAt, :revision, :rows, :population, :era)")
        .param("era", gameEra)
        .param("date", date)
        .param("kind", kind)
        .param("builtAt", builtAt.atOffset(ZoneOffset.UTC))
        .param("revision", revision)
        .param("rows", rows)
        .param("population", population)
        .update();
  }

  private String revision() {
    return jdbc.sql(StopListRevisionSql.REVISION).query(String.class).single();
  }

  /** 쓰기 잠금(트랜잭션 끝에 풀림). */
  private void lock() {
    jdbc.sql("SELECT 1 FROM (SELECT pg_advisory_xact_lock(:key)) l")
        .param("key", LOCK)
        .query(Integer.class)
        .single();
  }
}
