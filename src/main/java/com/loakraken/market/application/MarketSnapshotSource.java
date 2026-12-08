package com.loakraken.market.application;

import java.util.Optional;

/**
 * 예열 때만 바뀌는 시세 스냅숏 세 개(재련 재료, 유물 각인서, 젬 교체 순위용 아크 그리드 스캔)를 읽는 곳. {@link MarketCache}가 이것이고, 요청 하나가
 * 쓰는 묶음({@link MarketCache#snapshotBatch})도 이것이다(#1418). 값과 읽기 실패는 어느 쪽이든 같다.
 */
public interface MarketSnapshotSource {
  Optional<RefiningMaterialScan> findRefiningMaterials();

  Optional<RelicBookScan> findRelicBooks();

  Optional<MarketBoardScan> findArkGridGemSnapshot();
}
