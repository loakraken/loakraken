package com.loakraken.market.application;

import java.time.Instant;
import java.util.Optional;

/** 시험용: 목으로 만든 각인서 시세 서비스의 price·icon·observedAt을 그대로 쓰는 요청 스냅샷. */
public final class RelicBookSnapshots {
  private RelicBookSnapshots() {}

  public static RelicBookPriceService.Snapshot delegating(RelicBookPriceService books) {
    return delegating(books, false);
  }

  /** delegating과 같고, 스캔이나 아이콘을 읽다 실패한 스냅샷처럼 failed()가 참이다. */
  public static RelicBookPriceService.Snapshot failing(RelicBookPriceService books) {
    return delegating(books, true);
  }

  /** 실제 요청 스냅샷: 시세 스캔과 아이콘을 cache에서 읽고, 읽다 실패했는지를 실제 코드대로 센다. */
  public static RelicBookPriceService.Snapshot reading(MarketCache cache) {
    return new RelicBookPriceService.Snapshot(cache) {};
  }

  private static RelicBookPriceService.Snapshot delegating(
      RelicBookPriceService books, boolean failed) {
    return new RelicBookPriceService.Snapshot(null) {
      @Override
      public synchronized boolean failed() {
        return failed;
      }

      @Override
      public Optional<RelicBookPriceService.Price> price(String engravingName) {
        return books.price(engravingName);
      }

      @Override
      public Optional<String> icon(String engravingName) {
        return books.icon(engravingName);
      }

      @Override
      public Optional<Instant> observedAt() {
        return books.observedAt();
      }
    };
  }
}
