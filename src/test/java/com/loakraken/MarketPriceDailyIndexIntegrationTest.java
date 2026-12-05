package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 거래소 일별 시세 표 날짜 색인(#1337, V38): 마이그레이션 뒤 쓸 수 있는 상태(INVALID 아님)여야 보관 작업이 표 전체를 읽지 않는다. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MarketPriceDailyIndexIntegrationTest {
  @Autowired JdbcClient jdbc;

  @Test
  void 날짜_색인은_마이그레이션_뒤_쓸_수_있는_상태다() {
    var valid =
        jdbc.sql(
                """
                SELECT i.indisvalid AND i.indisready FROM pg_class c
                JOIN pg_index i ON i.indexrelid = c.oid
                WHERE c.relname = 'idx_market_price_daily_kst_date'
                """)
            .query(Boolean.class)
            .list();
    assertThat(valid).containsExactly(true);
  }
}
