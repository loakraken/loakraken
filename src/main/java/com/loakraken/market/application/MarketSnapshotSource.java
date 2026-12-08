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

  /**
   * 묶음 읽기(MGET)가 저장소 오류로 실패했는가. 실패한 묶음의 찾기는 키마다 지금처럼 읽는다. 같은 요청의 다음 한 벌은 이것을 보고 묶음을 다시 만들지 않는다(저장소가
   * 멈췄을 때 실패한 MGET을 요청 하나에 한 번만). 하나씩 읽는 곳은 늘 false다.
   */
  default boolean failed() {
    return false;
  }
}
