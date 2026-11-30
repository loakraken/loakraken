package com.loakraken.stats.application;

import java.util.function.Supplier;

/**
 * 통계 읽기 여러 개를 한 DB 스냅숏에서 한다(코드 리뷰 보안 #864 P3 후속): 처리정지 목록 값(캐시 열쇠)과 집계가 같은 시점을 보게 한다. 운영은
 * REPEATABLE READ 읽기 전용 트랜잭션이고, DB 없는 시험은 바로 실행한다.
 */
public interface StatsSnapshot {
  <T> T read(Supplier<T> work);

  /** 트랜잭션 없이 바로 실행(시험·DB 없는 구성). */
  StatsSnapshot DIRECT =
      new StatsSnapshot() {
        @Override
        public <T> T read(Supplier<T> work) {
          return work.get();
        }
      };
}
