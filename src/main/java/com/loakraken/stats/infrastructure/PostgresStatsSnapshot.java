package com.loakraken.stats.infrastructure;

import com.loakraken.stats.application.StatsSnapshot;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 한 REPEATABLE READ 읽기 전용 트랜잭션 안에서 통계 읽기를 한다. 안의 통계 질의(PostgresStatsRepository, 클래스 단위 readOnly
 * 트랜잭션)는 이 트랜잭션에 참여해 같은 스냅숏을 본다. 집계 질의 여러 개가 한 번에 돌 수 있어 질의 하나(5초)보다 넉넉히 둔다.
 */
@Component
class PostgresStatsSnapshot implements StatsSnapshot {
  @Override
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 15)
  public <T> T read(Supplier<T> work) {
    return work.get();
  }
}
