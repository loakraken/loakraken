package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.market.domain.MarketPrice;
import com.loakraken.market.domain.MarketTab;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 시세 스냅숏을 묶음(요청 하나의 스냅숏 묶음, #1418)에서 읽는 서비스 길: 재련 재료, 유물 각인서, 젬 교체 순위 스캔은 넘겨받은 곳에서 읽고 캐시에서 따로 읽지
 * 않는다. 묶음에 없는 읽기(각인서 아이콘, 보드 캐시)는 지금처럼 캐시에서 읽는다.
 */
class MarketSnapshotSourceReadsTest {
  private static final Instant AT = Instant.parse("2026-12-09T03:00:00Z");

  private final MarketCache cache = mock(MarketCache.class);
  private final MarketSnapshotSource source = mock(MarketSnapshotSource.class);

  private static MarketPrice item(long id, String name, String grade, String price) {
    return new MarketPrice(id, name, grade, null, 1, null, null, null, new BigDecimal(price));
  }

  @Test
  void 재련_재료는_넘겨받은_곳에서_읽는다() {
    when(source.findRefiningMaterials())
        .thenReturn(
            Optional.of(new RefiningMaterialScan(AT, List.of(item(1, "운명의 파괴석", "일반", "1.5")))));
    var materials = new RefiningMaterialPriceService(null, cache);

    var read = materials.cachedUnlessError(source).orElseThrow().orElseThrow();

    assertThat(read.observedAt()).isEqualTo(AT);
    verify(cache, never()).findRefiningMaterials();
  }

  @Test
  void 재련_재료_서비스는_캐시의_묶음을_준다() {
    when(cache.snapshotBatch()).thenReturn(source);
    assertThat(new RefiningMaterialPriceService(null, cache).snapshotBatch()).isSameAs(source);
    assertThat(new RefiningMaterialPriceService(null, null).snapshotBatch()).isNull();
  }

  @Test
  void 각인서_시세_스캔은_넘겨받은_곳에서_읽고_아이콘은_캐시에서_읽는다() {
    when(source.findRelicBooks()).thenReturn(Optional.of(new RelicBookScan(AT, 1, List.of())));
    when(cache.findRelicBookIcons()).thenReturn(Map.of());
    var books = new RelicBookPriceService(null, cache);

    var snapshot = books.snapshot(source);

    assertThat(snapshot.observedAt()).contains(AT);
    snapshot.icon("원한");
    verify(cache, never()).findRelicBooks();
    verify(cache).findRelicBookIcons();
  }

  @Test
  void 젬_교체_순위_스캔은_넘겨받은_곳에서_읽고_없으면_보드_캐시는_캐시에서_읽는다() {
    var prices = new ArkGridGemPriceService(cache);
    when(source.findArkGridGemSnapshot())
        .thenReturn(
            Optional.of(
                new MarketBoardScan(
                    MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), AT, 1, List.of())));

    assertThat(prices.cachedPricesUnlessError(source)).isPresent();
    verify(cache, never()).findArkGridGemSnapshot();
    verify(cache, never()).findBoardScan(MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier());

    when(source.findArkGridGemSnapshot()).thenReturn(Optional.empty());
    when(cache.findBoardScan(MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier()))
        .thenReturn(Optional.empty());
    assertThat(prices.cachedPricesUnlessError(source)).contains(List.of());
    verify(cache).findBoardScan(MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier());
    verify(cache, never()).findArkGridGemSnapshot();
  }
}
