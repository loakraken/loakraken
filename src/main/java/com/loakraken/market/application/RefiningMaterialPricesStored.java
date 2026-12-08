package com.loakraken.market.application;

import java.time.Instant;
import java.util.Objects;

/**
 * 예열이 T4 재련 재료 시세를 저장소에 저장한 직후 알린다(주기 기본 10분). 듣는 쪽(스펙업 단계 풀이 다시 채우기)은 저장된 값만 읽고 공식 API를 부르지 않는다.
 * 듣는 쪽 실패가 예열을 멈추지 않게 발행하는 쪽이 예외를 삼킨다.
 *
 * @param observedAt 저장한 스캔의 관측 시각
 */
public record RefiningMaterialPricesStored(Instant observedAt) {
  public RefiningMaterialPricesStored {
    Objects.requireNonNull(observedAt);
  }
}
