package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.common.lostark.LeaderLease;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 거래소 일별 시세 표 보관 기간(#1337, 보안 12-05 조건): 기본 꺼짐(정확히 true·on만 켜짐), 켜면 오늘(KST)에서 400일보다 오래된 날짜만 이 표에서
 * 지우고(400일 날은 남음), 임대가 없으면 하지 않고, 날짜 색인이 없으면 지우지 않고 건너뛴다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MarketPriceRetentionJobIntegrationTest {
  private static final long ITEM = 990_001_337L;
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");
  @Autowired JdbcClient jdbc;
  @Autowired TransactionTemplate transactions;
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final LocalDate today = LocalDate.now(KST);

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM market_price_daily WHERE item_id = :id").param("id", ITEM).update();
    jdbc.sql(
            "CREATE INDEX IF NOT EXISTS idx_market_price_daily_kst_date ON market_price_daily (kst_date)")
        .update();
  }

  private MarketPriceRetentionJob job(String enabled, boolean leader) {
    LeaderLease lease =
        new LeaderLease() {
          @Override
          public boolean hold(String name, Duration ttl) {
            return leader;
          }

          @Override
          public void release(String name) {}
        };
    return new MarketPriceRetentionJob(
        new MarketPriceRetentionProperties(enabled, 400),
        jdbc,
        transactions,
        lease,
        registry,
        Clock.system(KST));
  }

  private void seed() {
    for (int days : List.of(1, 365, 399, 400, 401, 500)) {
      jdbc.sql(
              """
              INSERT INTO market_price_daily (item_id, trade_remain_key, bundle_key, kst_date, item_name,
                avg_price, trade_count, observed_at)
              VALUES (:id, -1, -1, :day, '보관 시험', :price, 1, :at)
              """)
          .param("id", ITEM)
          .param("day", today.minusDays(days))
          .param("price", new BigDecimal("10"))
          .param("at", OffsetDateTime.now(ZoneOffset.UTC))
          .update();
    }
  }

  private List<LocalDate> dates() {
    return jdbc.sql(
            "SELECT kst_date FROM market_price_daily WHERE item_id = :id ORDER BY kst_date DESC")
        .param("id", ITEM)
        .query(LocalDate.class)
        .list();
  }

  @Test
  void 켜면_400일보다_오래된_날짜만_지우고_400일_날은_남긴다() {
    seed();
    assertThat(job("on", true).run()).isEqualTo(2);
    assertThat(dates())
        .containsExactly(
            today.minusDays(1), today.minusDays(365), today.minusDays(399), today.minusDays(400));
    assertThat(
            registry
                .get("loakraken.market.price_retention")
                .tag("outcome", "deleted")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(registry.get("loakraken.market.price_retention_rows").counter().count())
        .isEqualTo(2.0);
    // 다시 돌리면 지울 행이 없다.
    assertThat(job("on", true).run()).isZero();
    // 정확히 true도 켜짐이다(처음 상태로 다시 심고 본다).
    정리();
    seed();
    assertThat(job("true", true).run()).isEqualTo(2);
  }

  /** 트랜잭션을 열지 못해도(DataAccessException이 아닌 TransactionException) 실패로 세고, 예외를 밖으로 내지 않는다. */
  @Test
  void 트랜잭션을_열지_못하면_failed로_센다() {
    seed();
    var broken =
        new TransactionTemplate() {
          @Override
          public <T> T execute(
              org.springframework.transaction.support.TransactionCallback<T> action) {
            throw new org.springframework.transaction.CannotCreateTransactionException("시험");
          }
        };
    var job =
        new MarketPriceRetentionJob(
            new MarketPriceRetentionProperties("on", 400),
            jdbc,
            broken,
            new LeaderLease() {
              @Override
              public boolean hold(String name, Duration ttl) {
                return true;
              }

              @Override
              public void release(String name) {}
            },
            registry,
            Clock.system(KST));
    assertThat(job.run()).isZero();
    assertThat(
            registry
                .get("loakraken.market.price_retention")
                .tag("outcome", "failed")
                .counter()
                .count())
        .isEqualTo(1.0);
    assertThat(dates()).hasSize(6);
  }

  @Test
  void 꺼져_있거나_정확한_값이_아니거나_임대가_없으면_지우지_않는다() {
    seed();
    for (var value : List.of("off", "", "ON", "True", "yes", " on"))
      assertThat(job(value, true).run()).as("enabled=[%s]", value).isZero();
    assertThat(job("on", false).run()).isZero();
    assertThat(dates()).hasSize(6);
  }

  @Test
  void 날짜_색인이_없으면_지우지_않고_건너뛴다() {
    seed();
    jdbc.sql("DROP INDEX IF EXISTS idx_market_price_daily_kst_date").update();
    assertThat(job("on", true).indexValid()).isFalse();
    assertThat(job("on", true).run()).isZero();
    assertThat(dates()).hasSize(6);
    assertThat(
            registry
                .get("loakraken.market.price_retention")
                .tag("outcome", "index_invalid")
                .counter()
                .count())
        .isEqualTo(1.0);
  }
}
