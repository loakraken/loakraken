package com.loakraken.specup.application;

import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RelicBookPriceService;
import java.util.List;
import java.util.Optional;

/**
 * 요청 하나의 시세 읽기(PM 총괄 12-07 S9a): 보석 칸, 재련 재료, 각인서, 아크 그리드 젬 시세를 저장소마다 처음 쓸 때 한 번 읽고 그 요청 안에서 다시 쓴다.
 * 스위치 한 벌({@link SpecUpSwitches})과 같이 요청마다 새로 만들어 아래로 넘기고, 요청 밖에서 나눠 쓰지 않는다.
 *
 * <ul>
 *   <li>쓰지 않은 저장소는 읽지 않는다. 만들 때는 아무것도 읽지 않으므로 막기 확인 뒤에 처음 읽힌다.
 *   <li>읽다 실패하면(저장소 오류·시간 초과) 그 저장소는 아무것도 두지 않고, 그 요청의 그 저장소 읽기는 지금처럼 부를 때마다 따로 읽는다.
 *   <li>만든 뒤 지문(guideSignature 4인자)은 이것을 쓰지 않고 새로 읽는다.
 *   <li>시세 스냅숏 세 개(재련 재료, 각인서 시세, 젬 교체 순위 스캔)는 그 가운데 하나를 처음 쓸 때 저장소 왕복 한 번에 함께 읽는다(#1418). 키마다
 *       값·지표·실패는 하나씩 읽을 때와 같고, 묶음 읽기가 실패하면 키마다 지금처럼 읽는다. 새 한 벌은 새 묶음을 쓴다(앞 한 벌의 묶음 읽기가 실패했으면 묶음 없이
 *       키마다 읽는다).
 * </ul>
 */
final class SpecUpMarketReads {
  private final MarketAuctionService auctions;
  private final RefiningMaterialPriceService materials;
  private final RelicBookPriceService books;
  private final CorePointPricing core;

  /** 이 한 벌의 시세 스냅숏 묶음(#1418). 처음 쓸 때 받는다. 재련 재료 서비스가 없거나 묶음을 주지 않으면 null(하나씩 읽음). */
  private com.loakraken.market.application.MarketSnapshotSource snapshots;

  private boolean snapshotsTaken;

  /** 이 요청의 앞 한 벌에서 묶음 읽기(MGET)가 실패했다. 이 한 벌은 묶음을 만들지 않고 키마다 읽는다. */
  private boolean batchFailed;

  private List<MarketAuctionService.GemCell> gems;
  private boolean gemsUncached;
  private Optional<RefiningMaterialPriceService.Prices> refine;
  private boolean refineUncached;
  private RelicBookPriceService.Snapshot bookPrices;
  private List<ArkGridGemPriceService.Price> gemPrices;
  private boolean gemPricesUncached;

  /** core는 없을 수 있다(코어 줄 비용이 없는 시험 객체). */
  SpecUpMarketReads(
      MarketAuctionService auctions,
      RefiningMaterialPriceService materials,
      RelicBookPriceService books,
      CorePointPricing core) {
    this.auctions = auctions;
    this.materials = materials;
    this.books = books;
    this.core = core;
  }

  /** 시세 스냅숏을 요청이 이미 받은 묶음 snapshots에서 읽는 한 벌(경로·목표, [B2]). 새 한 벌({@link #fresh})은 지금처럼 새 묶음을 쓴다. */
  SpecUpMarketReads(
      MarketAuctionService auctions,
      RefiningMaterialPriceService materials,
      RelicBookPriceService books,
      CorePointPricing core,
      com.loakraken.market.application.MarketSnapshotSource snapshots) {
    this(auctions, materials, books, core);
    this.snapshots = snapshots;
    this.snapshotsTaken = true;
  }

  /** 이 한 벌의 시세 스냅숏 묶음(처음 부를 때 받음, 받을 때는 읽지 않음). */
  private com.loakraken.market.application.MarketSnapshotSource snapshots() {
    if (!snapshotsTaken) {
      snapshotsTaken = true;
      snapshots = materials == null || batchFailed ? null : materials.snapshotBatch();
    }
    return snapshots;
  }

  /**
   * 같은 요청의 새 읽기 한 벌(만든 뒤 지문, 줄 상세 다시 만들기): 값은 새로 읽지만, 이 요청에서 이미 실패한 저장소는 확인 읽기를 다시 하지 않고 바로 지금 길로
   * 읽는다. 저장소가 멈췄을 때 요청 하나의 저장소마다 더 드는 명령이 실패한 확인 읽기 하나를 넘지 않게 한다(PM 총괄·코드 리뷰 #1403 P2).
   */
  synchronized SpecUpMarketReads fresh() {
    var next = new SpecUpMarketReads(auctions, materials, books, core);
    next.gemsUncached = gemsUncached;
    next.refineUncached = refineUncached;
    next.gemPricesUncached = gemPricesUncached;
    next.batchFailed = batchFailed || (snapshots != null && snapshots.failed());
    return next;
  }

  /** 보석 시세 표({@link MarketAuctionService#cachedGems}와 같은 값). */
  synchronized List<MarketAuctionService.GemCell> gems() {
    if (gems != null) return gems;
    if (!gemsUncached) {
      // 보석 칸은 이 한 벌의 시세 스냅숏 묶음과 같은 저장소 왕복에 읽는다(묶음의 첫 읽기일 때, (3a)).
      var batch = snapshots();
      var read =
          batch == null ? auctions.cachedGemsUnlessError() : auctions.cachedGemsUnlessError(batch);
      if (read.isPresent()) return gems = read.get();
      gemsUncached = true;
    }
    return auctions.cachedGems();
  }

  /**
   * 이 요청에서 경매장 칸 저장소(보석 칸·연마 칸) 확인 읽기가 실패했는가. 연마 칸 미리 읽기와 캐시한 목록의 연마 칸 확인(MGET)은 실패했으면 건너뛰고 칸마다
   * 지금처럼 읽는다. 그래서 저장소가 멈춰도 요청 하나의 경매장 칸 실패 명령은 develop보다 하나까지 더다(코드 리뷰·PM 총괄 #1405 P3). 같은 요청의 새 한
   * 벌도 이 표시를 물려받는다.
   */
  synchronized boolean auctionFailed() {
    return gemsUncached;
  }

  /** 경매장 칸 저장소 확인 읽기(연마 칸 MGET)가 실패했다. 이 요청의 보석 칸 읽기도 지금 길로 간다(값은 같음). */
  synchronized void auctionFailedNow() {
    gemsUncached = true;
  }

  /** 재련 재료 시세({@link RefiningMaterialPriceService#cached}와 같은 값). */
  synchronized Optional<RefiningMaterialPriceService.Prices> materials() {
    if (refine != null) return refine;
    if (!refineUncached) {
      var batch = snapshots();
      var read = batch == null ? materials.cachedUnlessError() : materials.cachedUnlessError(batch);
      if (read.isPresent()) return refine = read.get();
      refineUncached = true;
    }
    return materials.cached();
  }

  /** 각인서 시세 스냅숏. 읽다 실패한 스냅숏은 다음 읽기에 넘기지 않고 새로 받는다. */
  synchronized RelicBookPriceService.Snapshot books() {
    if (bookPrices == null || bookPrices.failed()) {
      var batch = snapshots();
      bookPrices = batch == null ? books.snapshot() : books.snapshot(batch);
    }
    return bookPrices;
  }

  /**
   * 아크 그리드 젬 시세 읽기가 이 요청에서 한 번이라도 실패했는가. 실패하면 빈 시세가 되어 코어 줄 비용이 미확정으로 나오므로 그 목록을 캐시하지 않는다(코드 리뷰
   * #1403 P3-1). 다음 요청이 새로 읽는다. 보석 칸·재련 재료·각인서는 실패하면 그 줄 비용이 PENDING이 되고, PENDING 목록은 이미 캐시하지 않는다.
   */
  synchronized boolean failed() {
    return gemPricesUncached;
  }

  /** 아크 그리드 젬 1개 시세(코어 줄 비용·지문). 코어 줄 비용이 없으면 빈 목록(읽지 않음). */
  synchronized List<ArkGridGemPriceService.Price> gemPrices() {
    if (gemPrices != null) return gemPrices;
    if (core == null) return List.of();
    if (!gemPricesUncached) {
      var batch = snapshots();
      var read = batch == null ? core.gemPricesUnlessError() : core.gemPricesUnlessError(batch);
      if (read.isPresent()) return gemPrices = read.get();
      gemPricesUncached = true;
    }
    return core.gemPrices();
  }
}
