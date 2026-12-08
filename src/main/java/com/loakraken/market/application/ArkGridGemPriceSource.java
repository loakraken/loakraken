package com.loakraken.market.application;

import java.util.List;
import java.util.Optional;

/**
 * 아크 그리드 젬 1개 시세 출처(스펙업 코어 줄 비용, PM 총괄 12-01). 쓰는 쪽은 이 인터페이스만 본다: 지금 구현은 거래소 보드 캐시({@link
 * ArkGridGemPriceService})이고, 게임 업데이트로 시세 출처가 바뀌면 이 구현만 바꾼다. 캐시만 읽고 공식 호출은 없다. 시세가 없으면 빈 목록이다.
 */
public interface ArkGridGemPriceSource {
  List<ArkGridGemPriceService.Price> cachedPrices();

  /**
   * cachedPrices와 같고, 캐시를 읽지 못했으면 빈 값이다(요청 하나의 시세 읽기가 실패한 읽기를 두지 않게, PM 총괄 12-07 S9a). 기본은 실패를 알 수
   * 없어 cachedPrices 그대로다.
   */
  default Optional<List<ArkGridGemPriceService.Price>> cachedPricesUnlessError() {
    return Optional.of(cachedPrices());
  }

  /**
   * cachedPricesUnlessError와 같고, 젬 교체 순위 스캔을 source(요청 하나의 스냅숏 묶음, #1418)에서 읽는다. 기본은 source를 쓰지
   * 않는다.
   */
  default Optional<List<ArkGridGemPriceService.Price>> cachedPricesUnlessError(
      MarketSnapshotSource source) {
    return cachedPricesUnlessError();
  }
}
