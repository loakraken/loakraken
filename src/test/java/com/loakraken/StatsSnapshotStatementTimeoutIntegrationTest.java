package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.stats.application.StatsSnapshot;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 실시간 통계 스냅숏(운영 빈)의 질의 하나 상한(보안 v0.3.18 지적, #1199 뒤속). 스냅숏 안의 질의는 자기 timeout(5초)을 쓰지 못하고 바깥의 15초를
 * 받았다. 이제 스냅숏이 statement_timeout을 5초로 두어 느린 집계 하나가 5초에 끊기고 연결을 돌려준다. 이 설정은 그 트랜잭션에만 있고 연결 풀로 새지
 * 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class StatsSnapshotStatementTimeoutIntegrationTest {
  @Autowired StatsSnapshot snapshot;
  @Autowired JdbcClient jdbc;
  @Autowired DataSource dataSource;

  @Test
  void 느린_집계_하나는_5초에_끊기고_연결을_돌려준다() throws java.sql.SQLException {
    long started = System.nanoTime();
    assertThatThrownBy(
            () -> snapshot.read(() -> jdbc.sql("SELECT pg_sleep(9)").query(String.class).single()))
        .isInstanceOf(DataAccessException.class);
    long elapsedMs = (System.nanoTime() - started) / 1_000_000;
    // 5초 상한(바깥 15초나 질의 9초가 아니라).
    assertThat(elapsedMs).isBetween(4_500L, 7_500L);
    assertThat(
            dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections())
        .isZero();
  }

  @Test
  void 상한은_스냅숏_안에만_있고_연결_풀로_새지_않는다() {
    var inside =
        snapshot.read(() -> jdbc.sql("SHOW statement_timeout").query(String.class).single());
    assertThat(inside).isEqualTo("5s");
    // 스냅숏 밖(같은 풀의 연결)에서는 기본값 그대로다.
    for (int i = 0; i < 3; i++)
      assertThat(jdbc.sql("SHOW statement_timeout").query(String.class).single()).isEqualTo("0");
  }
}
