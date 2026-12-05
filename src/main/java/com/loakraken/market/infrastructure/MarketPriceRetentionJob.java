package com.loakraken.market.infrastructure;

import com.loakraken.common.lostark.LeaderLease;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 거래소 일별 시세 표(market_price_daily) 보관 기간(#1337). 하루 한 번, 임대를 잡은 인스턴스 하나만 오늘(KST)에서 보관 일수(기본 400) 전보다
 * 오래된 날짜의 행을 작은 묶음으로 지운다. 차트의 가장 긴 기간(1년)은 그대로 남는다. 기본 꺼짐.
 *
 * <ul>
 *   <li>이 표만 지운다. 요청 값은 받지 않고, 기준 날짜는 서버가 정한다.
 *   <li>묶음마다 짧은 트랜잭션에 문장·잠금 대기 상한을 둔다(오래 잡거나 기다리지 않음). 하루 최대 {@value #MAX_BATCHES}묶음.
 *   <li>날짜 색인(V38)이 없거나 INVALID면 표 전체를 읽게 되므로 지우지 않고 건너뛴다.
 *   <li>로그·지표는 수만 남긴다.
 * </ul>
 */
@Component
class MarketPriceRetentionJob {
  private static final Logger log = LoggerFactory.getLogger(MarketPriceRetentionJob.class);
  static final String LEASE = "market-price-retention";
  static final String INDEX = "idx_market_price_daily_kst_date";
  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 한 묶음에서 지우는 행 수. */
  static final int BATCH = 5_000;

  /** 하루에 지우는 묶음 상한(최대 100만 행). 남으면 다음 날 이어 지운다. */
  static final int MAX_BATCHES = 200;

  private final MarketPriceRetentionProperties properties;
  private final JdbcClient jdbc;
  private final TransactionTemplate transactions;
  private final LeaderLease lease;
  private final MeterRegistry registry;
  private final Clock clock;

  MarketPriceRetentionJob(
      MarketPriceRetentionProperties properties,
      JdbcClient jdbc,
      TransactionTemplate transactions,
      LeaderLease lease,
      MeterRegistry registry,
      Clock clock) {
    this.properties = properties;
    this.jdbc = jdbc;
    this.transactions = transactions;
    this.lease = lease;
    this.registry = registry;
    this.clock = clock;
  }

  @Scheduled(cron = "${market.price-retention.cron:0 40 4 * * *}", zone = "Asia/Seoul")
  void tick() {
    org.slf4j.MDC.put("entryPoint", "schedule");
    try {
      run();
    } finally {
      org.slf4j.MDC.remove("entryPoint");
    }
  }

  /** 지운 행 수. 하지 않았으면 0. outcome은 지표 태그(고정 값). */
  long run() {
    if (!properties.on()) return outcome("off", 0);
    if (!lease.hold(LEASE, Duration.ofHours(1))) return outcome("not_leader", 0);
    long deleted = 0;
    try {
      if (!indexValid()) {
        log.warn("event=market_price_retention_skipped reason=index_invalid");
        return outcome("index_invalid", 0);
      }
      var cutoff = LocalDate.now(clock.withZone(KST)).minusDays(properties.days());
      for (int batch = 0; batch < MAX_BATCHES; batch++) {
        var rows = deleteBatch(cutoff);
        deleted += rows;
        // 묶음마다 센다: 중간에 실패해도 이미 커밋된 행은 지표에 남는다.
        registry.counter("loakraken.market.price_retention_rows").increment(rows);
        if (rows < BATCH) break;
      }
      log.info("event=market_price_retention deleted={}", deleted);
      return outcome("deleted", deleted);
    } catch (DataAccessException | TransactionException exception) {
      // 트랜잭션을 열지 못한 경우(TransactionException)도 같은 실패로 센다. 예외는 유형 이름만 남긴다.
      log.warn(
          "event=market_price_retention_failed deleted={} exceptionType={}",
          deleted,
          exception.getClass().getSimpleName());
      return outcome("failed", deleted);
    }
  }

  private long deleteBatch(LocalDate cutoff) {
    Integer rows =
        transactions.execute(
            status -> {
              jdbc.sql("SET LOCAL statement_timeout = '10s'").update();
              jdbc.sql("SET LOCAL lock_timeout = '2s'").update();
              return jdbc.sql(
                      """
                  DELETE FROM market_price_daily WHERE ctid IN (
                    SELECT ctid FROM market_price_daily WHERE kst_date < :cutoff LIMIT :batch)
                  """)
                  .param("cutoff", cutoff)
                  .param("batch", BATCH)
                  .update();
            });
    return rows == null ? 0 : rows;
  }

  /** 날짜 색인이 이 표에 있고 쓸 수 있는가(누가 지웠거나 손으로 다시 만들다 INVALID로 남은 경우를 막는다). */
  boolean indexValid() {
    return jdbc.sql(
            """
            SELECT COALESCE(bool_and(i.indisvalid AND i.indisready), false)
            FROM pg_index i
            WHERE i.indexrelid = to_regclass(CAST(:name AS text))
              AND i.indrelid = 'market_price_daily'::regclass
            """)
        .param("name", INDEX)
        .query(Boolean.class)
        .single();
  }

  private long outcome(String outcome, long deleted) {
    registry.counter("loakraken.market.price_retention", "outcome", outcome).increment();
    return deleted;
  }
}
