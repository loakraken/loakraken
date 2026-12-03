package com.loakraken.home.infrastructure;

import com.loakraken.home.application.OfficialWatchPort;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 공식 소식 감시 표. 넣기는 ON CONFLICT DO UPDATE로 마지막으로 본 시각만 고치고, 새로 든 줄(xmax = 0)만 돌려준다(여러 인스턴스가 같은 것을 봐도
 * 알림 한 번, 코드 리뷰 #1285 P3: 목록에 계속 있는 공지는 보관 기간이 지나도 지우지 않아 다시 알리지 않음).
 */
@Repository
class PostgresOfficialWatchRepository implements OfficialWatchPort {
  private final JdbcClient jdbc;

  PostgresOfficialWatchRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public boolean noticesEmpty() {
    return !jdbc.sql("SELECT EXISTS (SELECT 1 FROM official_notice_watch)")
        .query(Boolean.class)
        .single();
  }

  @Override
  @Transactional(readOnly = true, timeout = 5)
  public boolean eventsEmpty() {
    return !jdbc.sql("SELECT EXISTS (SELECT 1 FROM official_event_watch)")
        .query(Boolean.class)
        .single();
  }

  @Override
  @Transactional(timeout = 10)
  public List<NoticeRow> insertNotices(List<NoticeRow> rows, Instant seenAt) {
    var inserted = new ArrayList<NoticeRow>();
    for (var row : rows)
      jdbc
          .sql(
              """
              INSERT INTO official_notice_watch
                (notice_id, title, official_type, published_at, kinds, first_seen_at, last_seen_at)
              VALUES (:id, :title, :type, :published, :kinds, :seen, :seen)
              ON CONFLICT (notice_id) DO UPDATE SET last_seen_at =
                GREATEST(official_notice_watch.last_seen_at, EXCLUDED.last_seen_at)
              RETURNING notice_id, title, official_type, published_at, kinds, (xmax = 0) AS inserted
              """)
          .param("id", row.noticeId())
          .param("title", row.title())
          .param("type", row.officialType())
          .param("published", row.publishedAt())
          .param("kinds", String.join(",", row.kinds()))
          .param("seen", seenAt.atOffset(ZoneOffset.UTC))
          .query((rs, i) -> rs.getBoolean("inserted") ? notice(rs, i) : null)
          .list()
          .stream()
          .filter(java.util.Objects::nonNull)
          .forEach(inserted::add);
    return inserted;
  }

  @Override
  @Transactional(timeout = 10)
  public List<EventRow> insertEvents(List<EventRow> rows, Instant seenAt) {
    var inserted = new ArrayList<EventRow>();
    for (var row : rows)
      jdbc
          .sql(
              """
              INSERT INTO official_event_watch
                (event_key, title, start_at, end_at, reward_at, first_seen_at, last_seen_at)
              VALUES (:key, :title, :start, :end, :reward, :seen, :seen)
              ON CONFLICT (event_key) DO UPDATE SET last_seen_at =
                GREATEST(official_event_watch.last_seen_at, EXCLUDED.last_seen_at)
              RETURNING event_key, title, start_at, end_at, reward_at, (xmax = 0) AS inserted
              """)
          .param("key", row.eventKey())
          .param("title", row.title())
          .param("start", row.startAt())
          .param("end", row.endAt())
          .param("reward", row.rewardAt())
          .param("seen", seenAt.atOffset(ZoneOffset.UTC))
          .query((rs, i) -> rs.getBoolean("inserted") ? event(rs, i) : null)
          .list()
          .stream()
          .filter(java.util.Objects::nonNull)
          .forEach(inserted::add);
    return inserted;
  }

  @Override
  @Transactional(timeout = 10)
  public List<EventRow> markEnding(LocalDateTime from, LocalDateTime until, Instant alertedAt) {
    return jdbc.sql(
            """
            UPDATE official_event_watch SET end_alerted_at = :alerted
            WHERE end_alerted_at IS NULL AND end_at > :from AND end_at <= :until
            RETURNING event_key, title, start_at, end_at, reward_at
            """)
        .param("alerted", alertedAt.atOffset(ZoneOffset.UTC))
        .param("from", from)
        .param("until", until)
        .query(PostgresOfficialWatchRepository::event)
        .list();
  }

  @Override
  @Transactional(timeout = 10)
  public int purge(Instant before) {
    var at = before.atOffset(ZoneOffset.UTC);
    return jdbc.sql("DELETE FROM official_notice_watch WHERE last_seen_at < :at")
            .param("at", at)
            .update()
        + jdbc.sql("DELETE FROM official_event_watch WHERE last_seen_at < :at")
            .param("at", at)
            .update();
  }

  private static NoticeRow notice(ResultSet row, int index) throws SQLException {
    var kinds = row.getString("kinds");
    return new NoticeRow(
        row.getLong("notice_id"),
        row.getString("title"),
        row.getString("official_type"),
        local(row.getTimestamp("published_at")),
        kinds == null || kinds.isBlank() ? List.of() : Arrays.asList(kinds.split(",")));
  }

  private static EventRow event(ResultSet row, int index) throws SQLException {
    return new EventRow(
        row.getString("event_key"),
        row.getString("title"),
        local(row.getTimestamp("start_at")),
        local(row.getTimestamp("end_at")),
        local(row.getTimestamp("reward_at")));
  }

  private static LocalDateTime local(Timestamp value) {
    return value == null ? null : value.toLocalDateTime();
  }
}
