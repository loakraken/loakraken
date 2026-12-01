package com.loakraken.market.application;

import java.util.List;

/**
 * 아크 그리드 젬 1개 시세 출처(스펙업 코어 줄 비용, PM 총괄 12-01). 쓰는 쪽은 이 인터페이스만 본다: 지금 구현은 거래소 보드 캐시({@link
 * ArkGridGemPriceService})이고, 게임 업데이트로 시세 출처가 바뀌면 이 구현만 바꾼다. 캐시만 읽고 공식 호출은 없다. 시세가 없으면 빈 목록이다.
 */
public interface ArkGridGemPriceSource {
  List<ArkGridGemPriceService.Price> cachedPrices();
}
