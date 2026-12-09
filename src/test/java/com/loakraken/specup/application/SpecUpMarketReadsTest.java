package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.ArkGridGemPriceSource;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketSnapshotSource;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RelicBookPriceService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 요청 하나의 시세 읽기(PM 총괄 12-07 S9a): 저장소마다 처음 쓸 때 한 번 읽고 다시 쓴다. 쓰지 않은 저장소는 읽지 않는다. 읽다 실패하면 아무것도 두지 않고 그
 * 요청의 다음 읽기는 지금처럼 따로 읽는다(저장소가 다시 살아나면 그 값을 본다).
 */
class SpecUpMarketReadsTest {
  private static final Instant AT = Instant.parse("2026-12-07T06:00:00Z");

  private final MarketAuctionService auctions = mock(MarketAuctionService.class);
  private final RefiningMaterialPriceService materials = mock(RefiningMaterialPriceService.class);
  private final RelicBookPriceService books = mock(RelicBookPriceService.class);
  private final CorePointPricing core = mock(CorePointPricing.class);
  private final SpecUpMarketReads reads = new SpecUpMarketReads(auctions, materials, books, core);

  private static List<MarketAuctionService.GemCell> gems(long price) {
    return List.of(
        new MarketAuctionService.GemCell(
            "겁화",
            10,
            "10레벨 겁화의 보석",
            new AuctionCell(price, 5, AT),
            null,
            MarketAuctionService.Status.READY));
  }

  private static Optional<RefiningMaterialPriceService.Prices> prices(long minute) {
    return Optional.of(
        new RefiningMaterialPriceService.Prices(
            AT.plusSeconds(60 * minute), Map.of("운명의 파괴석", new java.math.BigDecimal("1.52"))));
  }

  private static List<ArkGridGemPriceService.Price> gemPrices(long unit) {
    return List.of(new ArkGridGemPriceService.Price(1, "질서", "영웅", unit, AT));
  }

  @Test
  void 저장소마다_처음_쓸_때_한_번만_읽는다() {
    when(auctions.cachedGemsUnlessError()).thenReturn(Optional.of(gems(3_000_000)));
    when(materials.cachedUnlessError()).thenReturn(Optional.of(prices(0)));
    when(core.gemPricesUnlessError()).thenReturn(Optional.of(gemPrices(900)));
    var snapshot = mock(RelicBookPriceService.Snapshot.class);
    when(books.snapshot()).thenReturn(snapshot);

    for (int i = 0; i < 3; i++) {
      assertThat(reads.gems()).isEqualTo(gems(3_000_000));
      assertThat(reads.materials()).isEqualTo(prices(0));
      assertThat(reads.gemPrices()).isEqualTo(gemPrices(900));
      assertThat(reads.books()).isSameAs(snapshot);
    }

    verify(auctions, times(1)).cachedGemsUnlessError();
    verify(materials, times(1)).cachedUnlessError();
    verify(core, times(1)).gemPricesUnlessError();
    verify(books, times(1)).snapshot();
    verify(auctions, never()).cachedGems();
    verify(materials, never()).cached();
    verify(core, never()).gemPrices();
  }

  @Test
  void 쓰지_않은_저장소는_읽지_않는다() {
    var unused = new SpecUpMarketReads(auctions, materials, books, core);
    verifyNoInteractions(auctions, materials, books, core);

    unused.gems();
    // 보석 칸은 시세 스냅숏 묶음과 같은 왕복에 읽으므로 묶음을 받는다(받을 때는 읽지 않음, 저장소 왕복 줄이기 (3a)). 재련 재료·각인서·코어 시세는 읽지
    // 않는다.
    verify(materials).snapshotBatch();
    org.mockito.Mockito.verifyNoMoreInteractions(materials);
    verifyNoInteractions(books, core);
  }

  @Test
  void 읽다_실패하면_두지_않고_다음_읽기는_지금처럼_따로_읽는다() {
    // 첫 확인 읽기는 실패, 지금 길의 읽기는 처음엔 빈 값(같은 실패) 다음엔 살아난 값.
    when(auctions.cachedGemsUnlessError()).thenReturn(Optional.empty());
    when(auctions.cachedGems()).thenReturn(List.of(), gems(3_100_000));
    when(materials.cachedUnlessError()).thenReturn(Optional.empty());
    when(materials.cached()).thenReturn(Optional.empty(), prices(1));
    when(core.gemPricesUnlessError()).thenReturn(Optional.empty());
    when(core.gemPrices()).thenReturn(List.of(), gemPrices(950));

    assertThat(reads.gems()).isEmpty();
    assertThat(reads.materials()).isEmpty();
    assertThat(reads.gemPrices()).isEmpty();
    // 실패를 두지 않았으므로 다음 읽기는 저장소의 지금 값을 본다.
    assertThat(reads.gems()).isEqualTo(gems(3_100_000));
    assertThat(reads.materials()).isEqualTo(prices(1));
    assertThat(reads.gemPrices()).isEqualTo(gemPrices(950));

    // 확인 읽기는 한 번뿐이고, 그 뒤는 부를 때마다 지금 길로 읽는다.
    verify(auctions, times(1)).cachedGemsUnlessError();
    verify(auctions, times(2)).cachedGems();
    verify(materials, times(1)).cachedUnlessError();
    verify(materials, times(2)).cached();
    verify(core, times(1)).gemPricesUnlessError();
    verify(core, times(2)).gemPrices();
  }

  @Test
  void 읽다_실패한_각인서_스냅숏은_다음_읽기에_넘기지_않는다() {
    var failed = mock(RelicBookPriceService.Snapshot.class);
    when(failed.failed()).thenReturn(true);
    var good = mock(RelicBookPriceService.Snapshot.class);
    when(books.snapshot()).thenReturn(failed, good);

    assertThat(reads.books()).isSameAs(failed);
    assertThat(reads.books()).isSameAs(good);
    assertThat(reads.books()).isSameAs(good);
    verify(books, times(2)).snapshot();
  }

  @Test
  void 코어_시세_읽기가_실패하면_그_요청은_실패로_남고_다른_저장소_실패는_세지_않는다() {
    // 보석 칸·재련 재료·각인서 실패는 그 줄 비용이 PENDING이 되어 목록을 이미 캐시하지 않는다.
    when(auctions.cachedGemsUnlessError()).thenReturn(Optional.empty());
    when(materials.cachedUnlessError()).thenReturn(Optional.empty());
    var failedBooks = mock(RelicBookPriceService.Snapshot.class);
    when(failedBooks.failed()).thenReturn(true);
    when(books.snapshot()).thenReturn(failedBooks);
    when(core.gemPricesUnlessError()).thenReturn(Optional.of(gemPrices(900)));
    reads.gems();
    reads.materials();
    reads.books();
    reads.gemPrices();
    assertThat(reads.failed()).isFalse();

    // 코어 시세가 한 번 실패하면 살아나도(다음 읽기는 지금 길) 그 요청은 실패로 남고, 같은 요청의 새 한 벌도 같다.
    var one = new SpecUpMarketReads(auctions, materials, books, core);
    when(core.gemPricesUnlessError()).thenReturn(Optional.empty());
    when(core.gemPrices()).thenReturn(List.of(), gemPrices(950));
    one.gemPrices();
    assertThat(one.gemPrices()).isEqualTo(gemPrices(950));
    assertThat(one.failed()).isTrue();
    assertThat(one.fresh().failed()).isTrue();
  }

  @Test
  void 같은_요청의_새_한_벌은_새로_읽고_이미_실패한_저장소는_확인_읽기를_다시_하지_않는다() {
    when(auctions.cachedGemsUnlessError()).thenReturn(Optional.empty());
    when(auctions.cachedGems()).thenReturn(gems(3_000_000));
    when(materials.cachedUnlessError()).thenReturn(Optional.empty());
    when(materials.cached()).thenReturn(prices(0));
    when(core.gemPricesUnlessError())
        .thenReturn(Optional.of(gemPrices(900)), Optional.of(gemPrices(950)));
    reads.gems();
    reads.materials();
    reads.gemPrices();

    var next = reads.fresh();
    assertThat(next.gems()).isEqualTo(gems(3_000_000));
    assertThat(next.materials()).isEqualTo(prices(0));
    // 실패하지 않은 저장소는 새로 읽는다(만든 뒤 지문은 새 값을 본다).
    assertThat(next.gemPrices()).isEqualTo(gemPrices(950));
    // 다음 한 벌도 같다.
    next.fresh().gems();
    // 보석 칸·재련 재료 실패는 요청 실패로 세지 않는다(그 줄은 PENDING이라 이미 캐시하지 않음).
    assertThat(next.failed()).isFalse();

    // 저장소가 멈춰도 요청 하나의 저장소마다 확인 읽기(실패)는 한 번뿐이다.
    verify(auctions, times(1)).cachedGemsUnlessError();
    verify(materials, times(1)).cachedUnlessError();
    verify(core, times(2)).gemPricesUnlessError();
    verify(auctions, times(3)).cachedGems();
    verify(materials, times(2)).cached();
  }

  @Test
  void 시세_스냅숏_셋은_한_벌의_묶음에서_읽고_새_한_벌은_새_묶음을_쓴다() {
    var batch = mock(MarketSnapshotSource.class);
    var next = mock(MarketSnapshotSource.class);
    when(materials.snapshotBatch()).thenReturn(batch, next);
    when(materials.cachedUnlessError(batch)).thenReturn(Optional.of(prices(0)));
    when(core.gemPricesUnlessError(batch)).thenReturn(Optional.of(gemPrices(900)));
    var snapshot = mock(RelicBookPriceService.Snapshot.class);
    when(books.snapshot(batch)).thenReturn(snapshot);

    assertThat(reads.materials()).isEqualTo(prices(0));
    assertThat(reads.books()).isSameAs(snapshot);
    assertThat(reads.gemPrices()).isEqualTo(gemPrices(900));
    // 한 벌에 묶음 하나: 세 저장소가 같은 묶음을 쓰고, 하나씩 읽는 길은 부르지 않는다.
    verify(materials, times(1)).snapshotBatch();
    verify(materials, never()).cachedUnlessError();
    verify(books, never()).snapshot();
    verify(core, never()).gemPricesUnlessError();

    when(materials.cachedUnlessError(next)).thenReturn(Optional.of(prices(1)));
    assertThat(reads.fresh().materials()).as("새 한 벌은 새 묶음으로 새로 읽는다").isEqualTo(prices(1));
    verify(materials, times(2)).snapshotBatch();
  }

  @Test
  void 보석_칸은_한_벌의_묶음으로_읽고_스냅숏도_같은_묶음을_쓴다() {
    // 요청 하나의 저장소 왕복 줄이기 (3a): 보석 칸을 먼저 읽으면 그 읽기가 시세 스냅숏 묶음의 MGET에 실린다.
    var batch = mock(MarketSnapshotSource.class);
    when(materials.snapshotBatch()).thenReturn(batch);
    when(auctions.cachedGemsUnlessError(batch)).thenReturn(Optional.of(gems(3_000_000)));
    when(materials.cachedUnlessError(batch)).thenReturn(Optional.of(prices(0)));

    assertThat(reads.gems()).isEqualTo(gems(3_000_000));
    assertThat(reads.gems()).isEqualTo(gems(3_000_000));
    assertThat(reads.materials()).isEqualTo(prices(0));
    verify(materials, times(1)).snapshotBatch();
    verify(auctions, times(1)).cachedGemsUnlessError(batch);
    verify(auctions, never()).cachedGemsUnlessError();
  }

  @Test
  void 묶음_읽기가_실패한_한_벌의_새_한_벌은_묶음을_다시_만들지_않고_키마다_읽는다() {
    // 저장소가 멈추면 MGET 하나가 시간 초과까지 간다. 같은 요청의 새 한 벌은 그것을 다시 치르지 않는다(코드 리뷰 #1462 P3, PM 총괄 (c)).
    var batch = mock(MarketSnapshotSource.class);
    when(batch.failed()).thenReturn(true);
    when(materials.snapshotBatch()).thenReturn(batch);
    when(materials.cachedUnlessError(batch)).thenReturn(Optional.of(prices(0)));
    assertThat(reads.materials()).isEqualTo(prices(0));

    var snapshot = mock(RelicBookPriceService.Snapshot.class);
    when(books.snapshot()).thenReturn(snapshot);
    when(materials.cachedUnlessError()).thenReturn(Optional.of(prices(1)));
    var next = reads.fresh();
    assertThat(next.books()).isSameAs(snapshot);
    assertThat(next.materials()).isEqualTo(prices(1));
    assertThat(next.fresh().materials()).as("그다음 한 벌도").isEqualTo(prices(1));
    verify(materials, times(1)).snapshotBatch();
    verify(books, never()).snapshot(batch);
  }

  @Test
  void 요청이_받은_묶음으로_만든_한_벌은_묶음을_새로_받지_않고_그_묶음에서_읽는다() {
    // 경로·목표는 재료·각인서를 읽은 묶음을 코어 교체 단계 읽기에 그대로 준다([B2]).
    var batch = mock(MarketSnapshotSource.class);
    when(core.gemPricesUnlessError(batch)).thenReturn(Optional.of(gemPrices(900)));
    var given = new SpecUpMarketReads(auctions, materials, books, core, batch);

    assertThat(given.gemPrices()).isEqualTo(gemPrices(900));
    verify(materials, never()).snapshotBatch();
    verify(core, never()).gemPricesUnlessError();

    // 새 한 벌은 지금처럼 새 묶음을 받고, 받은 묶음 읽기가 실패했으면 묶음 없이 키마다 읽는다.
    var next = mock(MarketSnapshotSource.class);
    when(materials.snapshotBatch()).thenReturn(next);
    when(materials.cachedUnlessError(next)).thenReturn(Optional.of(prices(1)));
    assertThat(given.fresh().materials()).isEqualTo(prices(1));
    when(batch.failed()).thenReturn(true);
    when(materials.cachedUnlessError()).thenReturn(Optional.of(prices(2)));
    assertThat(given.fresh().materials()).isEqualTo(prices(2));
    verify(materials, times(1)).snapshotBatch();
  }

  @Test
  void 젬_교체_코어_비용은_묶음을_젬_시세_출처에_넘긴다() {
    var source = mock(ArkGridGemPriceSource.class);
    var batch = mock(MarketSnapshotSource.class);
    when(source.cachedPricesUnlessError(batch)).thenReturn(Optional.of(gemPrices(900)));

    assertThat(new GemSwapCorePointPricing(null, source).gemPricesUnlessError(batch))
        .contains(gemPrices(900));
    verify(source, never()).cachedPricesUnlessError();
  }

  @Test
  void 코어_줄_비용이_없으면_젬_시세는_빈_목록이고_읽지_않는다() {
    var withoutCore = new SpecUpMarketReads(auctions, materials, books, null);

    assertThat(withoutCore.gemPrices()).isEmpty();
    verifyNoInteractions(auctions, materials, books, core);
  }
}
