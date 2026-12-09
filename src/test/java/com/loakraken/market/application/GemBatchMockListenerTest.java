package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/**
 * {@link GemBatchMockListener}가 모든 스프링 시험에 걸려 있는지 본다(META-INF/spring.factories). 빠지면
 * MarketAuctionService 가짜를 쓰는 시험들이 실패 없이 보석 단계를 잃으므로, 여기서 먼저 실패한다.
 */
@SpringJUnitConfig(GemBatchMockListenerTest.Empty.class)
class GemBatchMockListenerTest {
  @Configuration(proxyBeanMethods = false)
  static class Empty {}

  @MockitoBean MarketAuctionService auctions;

  private static final List<MarketAuctionService.GemCell> CELLS =
      List.of(
          new MarketAuctionService.GemCell(
              "겁화",
              7,
              "7레벨 겁화의 보석",
              new AuctionPort.AuctionCell(1000L, 0, Instant.parse("2026-12-09T00:00:00Z")),
              null,
              MarketAuctionService.Status.READY,
              false));

  @Test
  void 묶음_없는_읽기만_정해도_묶음_읽기가_같은_표를_준다() {
    var batch = mock(MarketSnapshotSource.class);
    when(auctions.cachedGems()).thenReturn(CELLS);
    when(auctions.cachedGemsUnlessError()).thenReturn(Optional.of(CELLS));

    assertThat(auctions.cachedGems(batch)).isSameAs(CELLS);
    assertThat(auctions.cachedGems(null)).isSameAs(CELLS);
    assertThat(auctions.cachedGemsUnlessError(batch)).contains(CELLS);
  }

  @Test
  void 시험이_묶음_읽기를_따로_정하면_그것을_쓴다() {
    when(auctions.cachedGems()).thenReturn(CELLS);
    when(auctions.cachedGems(any())).thenReturn(List.of());
    when(auctions.cachedGemsUnlessError(any())).thenReturn(Optional.empty());

    assertThat(auctions.cachedGems(mock(MarketSnapshotSource.class))).isEmpty();
    assertThat(auctions.cachedGemsUnlessError(mock(MarketSnapshotSource.class))).isEmpty();
  }

  @Test
  void 아무것도_정하지_않으면_묶음_읽기도_가짜의_기본값이다() {
    assertThat(auctions.cachedGems(mock(MarketSnapshotSource.class))).isEmpty();
    assertThat(auctions.cachedGemsUnlessError(mock(MarketSnapshotSource.class))).isEmpty();
  }
}
