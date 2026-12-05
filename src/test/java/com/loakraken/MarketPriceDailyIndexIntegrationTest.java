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

  @Test
  void 표_설명은_보관_작업을_말한다() {
    // V38이 V33의 표 설명("지우지 않는다")을 바꾼다.
    var comment =
        jdbc.sql("SELECT obj_description('market_price_daily'::regclass, 'pg_class')")
            .query(String.class)
            .single();
    assertThat(comment).contains("보관 일수").doesNotContain("지우지 않는다");
  }
}
