package com.loakraken.refining.domain;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * 회차별 최적 계산 결과 캐시(#292). 키는 트랙·단계·성장 지원·책 허용과 그 단계 재료 시세 값이라 시세가 바뀌면 새로 계산한다. 운영 구현은 요청 사이에 나눠 쓰는
 * Spring 빈이고(크기·적중률 지표), {@link #NONE}은 캐시 없이 매번 계산한다.
 */
public interface OptimalStageCache {
  Optional<RefiningOptimal.Result> get(String key, Supplier<RefiningOptimal.Result> compute);

  /**
   * 요청 밖에서 미리 푸는 조회(단계 풀이 다시 채우기). 같은 키·같은 계산·같은 저장이지만 요청의 적중·계산 지표에는 세지 않는다(미리 푼 수는 그 일의 지표가 센다).
   * 지표가 없는 구현은 {@link #get}과 같다.
   */
  default Optional<RefiningOptimal.Result> warm(
      String key, Supplier<RefiningOptimal.Result> compute) {
    return get(key, compute);
  }

  OptimalStageCache NONE = (key, compute) -> Optional.ofNullable(compute.get());
}
