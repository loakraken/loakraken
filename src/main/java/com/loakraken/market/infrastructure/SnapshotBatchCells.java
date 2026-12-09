package com.loakraken.market.infrastructure;

import java.util.List;

/**
 * 요청 하나의 시세 스냅숏 묶음({@link ValkeyMarketCache#snapshotBatch})이 다른 키의 글도 같은 MGET에 받는 곳(요청 하나의 저장소 왕복
 * 줄이기 (3a)). 보석 표 칸 읽기({@link AuctionStore})가 쓴다.
 */
interface SnapshotBatchCells {
  /**
   * 묶음을 아직 읽지 않았으면 스냅숏 세 키와 keys를 MGET 한 번으로 받고 keys의 글을 차례대로 준다(없는 키는 null). 세 키의 글은 묶음에 남아 스냅숏
   * 찾기가 쓴다. 묶음을 이미 읽었거나 받은 수가 다르면 null(부른 쪽이 지금처럼 읽는다). MGET이 실패하면 묶음을 실패로 두고 그 예외를 던진다(스냅숏 찾기는 키마다
   * GET).
   */
  List<String> takeWith(List<String> keys);
}
