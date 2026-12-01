package com.loakraken.stats.infrastructure;

import com.loakraken.stats.application.StatsSnapshot;
import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 REPEATABLE READ 읽기 전용 트랜잭션 안에서 통계 읽기를 한다. 안의 통계 질의(PostgresStatsRepository, 클래스 단위 readOnly
 * 트랜잭션)는 이 트랜잭션에 참여해 같은 스냅숏을 본다. 연결은 안의 일(캐시 확인 포함)이 끝날 때까지 쥔다 — 캐시에 없을 때만 들어온다.
 *
 * <p>질의 하나의 상한: 참여한 질의는 자기 트랜잭션 timeout(5초)을 쓰지 못하고 바깥의 남은 시간(최대 15초)을 받는다. 그래서 시작할 때 이 트랜잭션에만
 * statement_timeout을 5초로 둔다(SET LOCAL, 끝나면 연결에서 풀림). 느린 집계 하나는 5초에 끊기고 트랜잭션이 되돌려져 연결을 돌려준다(#1199 전과
 * 같은 상한, 보안 v0.3.18 지적). 실패는 예전처럼 STATS_UNAVAILABLE이다.
 */
@Component
class PostgresStatsSnapshot implements StatsSnapshot {
  /** 질의 하나의 상한(밀리초). 스냅숏 전에 질의마다 쓰던 @Transactional(timeout = 5)과 같다. */
  static final int STATEMENT_TIMEOUT_MS = 5_000;

  private final JdbcClient jdbc;

  PostgresStatsSnapshot(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
  public <T> T read(Supplier<T> work) {
    // SET은 바인드 변수를 받지 않는다. 값은 이 클래스의 상수다.
    jdbc.sql("SET LOCAL statement_timeout = " + STATEMENT_TIMEOUT_MS).update();
    return work.get();
  }

  /** 바깥 트랜잭션을 잠시 멈추고 실행한다. 안의 통계 질의는 자기 트랜잭션을 새로 연다(실패해도 바깥은 그대로). */
  @Override
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public <T> T isolated(Supplier<T> work) {
    return work.get();
  }
}
