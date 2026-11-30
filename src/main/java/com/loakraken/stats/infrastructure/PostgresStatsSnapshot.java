package com.loakraken.stats.infrastructure;

import com.loakraken.stats.application.StatsSnapshot;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 REPEATABLE READ 읽기 전용 트랜잭션 안에서 통계 읽기를 한다. 안의 통계 질의(PostgresStatsRepository, 클래스 단위 readOnly
 * 트랜잭션)는 이 트랜잭션에 참여해 같은 스냅숏을 본다. 참여한 질의는 각자의 5초 대신 이 트랜잭션 하나의 15초 안에서 함께 돈다(집계 질의가 여럿일 수 있음). 연결은
 * 안의 일(캐시 확인 포함)이 끝날 때까지 쥔다 — 캐시에 없을 때만 들어온다.
 */
@Component
class PostgresStatsSnapshot implements StatsSnapshot {
  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
  public <T> T read(Supplier<T> work) {
    return work.get();
  }

  /** 바깥 트랜잭션을 잠시 멈추고 실행한다. 안의 통계 질의는 자기 트랜잭션을 새로 연다(실패해도 바깥은 그대로). */
  @Override
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public <T> T isolated(Supplier<T> work) {
    return work.get();
  }
}
