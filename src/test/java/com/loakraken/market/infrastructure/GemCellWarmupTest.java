package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkProperties;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.MarketAuctionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 보석 칸 예열: 10분 한 바퀴면 1분에 2칸, 꺼져 있거나 임대가 없으면 부르지 않는다(PM 총괄 10-25). */
class GemCellWarmupTest {
  private final MarketAuctionService auctions = mock(MarketAuctionService.class);
  private final com.loakraken.market.application.MarketCache cache =
      mock(com.loakraken.market.application.MarketCache.class);
  private final BootPassBudget budget =
      new BootPassBudget(
          cache,
          new BootPassProperties(200),
          Clock.fixed(Instant.parse("2026-12-05T03:00:00Z"), ZoneOffset.UTC));
  private final LeaderLease lease = mock(LeaderLease.class);
  private final MarketWarmupProperties warmupProperties = mock(MarketWarmupProperties.class);

  private final MarketHistoryWarmup history = mock(MarketHistoryWarmup.class);

  private GemCellWarmup warmup(boolean enabled, String apiKey) {
    return warmup(enabled, apiKey, new SimpleMeterRegistry());
  }

  private GemCellWarmup warmup(boolean enabled, String apiKey, SimpleMeterRegistry registry) {
    when(warmupProperties.interval()).thenReturn(Duration.ofMinutes(9));
    when(history.allowCall()).thenReturn(true);
    when(auctions.warmGems(anyInt(), any(), any(), any()))
        .thenReturn(new MarketAuctionService.GemWarm(2, "refreshed"));
    return new GemCellWarmup(
        auctions,
        history,
        new GemWarmupProperties(enabled, Duration.ofMinutes(10)),
        warmupProperties,
        new LostArkProperties(
            java.net.URI.create("https://example.com"),
            apiKey,
            Duration.ofSeconds(3),
            Duration.ofSeconds(5),
            90,
            4,
            Duration.ofMinutes(5)),
        mock(LostArkRequestGate.class),
        lease,
        registry,
        Clock.fixed(Instant.parse("2026-10-25T09:00:00Z"), ZoneOffset.UTC),
        budget);
  }

  @Test
  void 열분_한_바퀴면_1분에_두_칸을_다른_예열과_같은_임대로_받는다() {
    when(lease.hold(eq(MarketHistoryWarmup.LEASE), any())).thenReturn(true);
    var warmup = warmup(true, "key");
    // 기동 뒤 첫 틱은 첫 판(표 20칸), 그 뒤는 평소 속도(1분에 2칸).
    warmup.warmGemCells();
    warmup.warmGemCells();
    var order = org.mockito.Mockito.inOrder(auctions);
    order.verify(auctions).warmGems(eq(20), eq(AuctionStore.CELL_TTL), any(), any());
    order.verify(auctions).warmGems(eq(2), eq(Duration.ZERO), any(), any());
    verify(lease, org.mockito.Mockito.times(2))
        .hold(MarketHistoryWarmup.LEASE, Duration.ofMinutes(10));
  }

  /**
   * 기동 뒤 첫 판(PM 총괄 12-05): 분당 상한에 걸리면 남은 칸만 다음 틱에 이어 받고(같은 칸을 다시 받지 않음), 다 받으면 평소 속도로 돌아간다. 예열 분당
   * 상한·예약·임대는 평소와 같다.
   */
  @Test
  void 첫_판은_상한에_걸리면_남은_칸만_이어_받고_끝나면_평소_속도다() {
    when(lease.hold(eq(MarketHistoryWarmup.LEASE), any())).thenReturn(true);
    var warmup = warmup(true, "key");
    when(auctions.warmGems(anyInt(), any(), any(), any()))
        .thenReturn(
            new MarketAuctionService.GemWarm(15, "capped"),
            new MarketAuctionService.GemWarm(5, "refreshed"),
            new MarketAuctionService.GemWarm(2, "refreshed"));
    warmup.warmGemCells();
    warmup.warmGemCells();
    warmup.warmGemCells();
    var order = org.mockito.Mockito.inOrder(auctions);
    order.verify(auctions).warmGems(eq(20), eq(AuctionStore.CELL_TTL), any(), any());
    order.verify(auctions).warmGems(eq(5), eq(AuctionStore.CELL_TTL), any(), any());
    order.verify(auctions).warmGems(eq(2), eq(Duration.ZERO), any(), any());
  }

  /**
   * 첫 판 하루 몫(보안·PM 총괄 12-05): 하루 몫에서 막히면 그 첫 판을 끝내고 평소 속도로 돌아간다. 막힌 호출은 공식 검색을 하지 않는다. 지표
   * outcome=boot_daily_cap.
   */
  @Test
  void 첫_판은_하루_몫에서_막히면_끝나고_평소_속도다() {
    when(lease.hold(eq(MarketHistoryWarmup.LEASE), any())).thenReturn(true);
    var registry = new SimpleMeterRegistry();
    var warmup = warmup(true, "key", registry);
    // 하루 카운터: 199, 200은 몫 안, 201은 넘음(되돌림).
    when(cache.addBootPassCalls(any(), eq(1))).thenReturn(199L, 200L, 201L);
    var searches = new java.util.concurrent.atomic.AtomicInteger();
    when(auctions.warmGems(anyInt(), any(), any(), any()))
        .thenAnswer(
            call -> {
              java.util.function.BooleanSupplier allow = call.getArgument(2);
              int refreshed = 0;
              for (int i = 0; i < (int) call.getArgument(0); i++) {
                if (!allow.getAsBoolean()) {
                  return new MarketAuctionService.GemWarm(refreshed, "capped");
                }
                searches.incrementAndGet();
                refreshed++;
              }
              return new MarketAuctionService.GemWarm(refreshed, "refreshed");
            });
    warmup.warmGemCells();
    assertThat(searches.get()).isEqualTo(2);
    verify(cache).addBootPassCalls(any(), eq(-1));
    assertThat(
            registry
                .get("loakraken.market.warmup")
                .tag("outcome", "boot_daily_cap")
                .tag("target", "gems")
                .counter()
                .count())
        .isEqualTo(1.0);
    // 다음 틱은 평소 속도(2칸, 새 칸도 다시 받는 평소 규칙)이고 하루 몫을 쓰지 않는다.
    warmup.warmGemCells();
    var order = org.mockito.Mockito.inOrder(auctions);
    order.verify(auctions).warmGems(eq(20), eq(AuctionStore.CELL_TTL), any(), any());
    order.verify(auctions).warmGems(eq(2), eq(Duration.ZERO), any(), any());
    assertThat(searches.get()).isEqualTo(4);
    verify(cache, org.mockito.Mockito.times(3)).addBootPassCalls(any(), eq(1));
  }

  /** 하루 카운터를 읽지 못하면 첫 판을 건너뛴다(공식 검색 0, 닫히는 쪽). */
  @Test
  void 하루_카운터를_읽지_못하면_첫_판은_부르지_않는다() {
    var unreadable = mock(com.loakraken.market.application.MarketCache.class);
    when(unreadable.addBootPassCalls(any(), anyInt())).thenReturn(Long.MAX_VALUE);
    var budget =
        new BootPassBudget(
            unreadable, new BootPassProperties(200), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
    assertThat(budget.take()).isFalse();
    // 되돌리지 않는다(INCR이 실패했을 수 있음).
    verify(unreadable, never()).addBootPassCalls(any(), eq(-1));
    var capped = new java.util.concurrent.atomic.AtomicBoolean();
    assertThat(budget.allow(() -> true, capped).getAsBoolean()).isFalse();
    assertThat(capped).isTrue();
    // 분당 상한에서 먼저 막히면 하루 몫을 건드리지 않는다.
    var minute = new java.util.concurrent.atomic.AtomicBoolean();
    assertThat(budget.allow(() -> false, minute).getAsBoolean()).isFalse();
    assertThat(minute).isFalse();
    // 상한 0이면 첫 판 없음(카운터도 건드리지 않음).
    var off = mock(com.loakraken.market.application.MarketCache.class);
    assertThat(
            new BootPassBudget(
                    off, new BootPassProperties(0), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC))
                .take())
        .isFalse();
    verify(off, never()).addBootPassCalls(any(), anyInt());
  }

  @Test
  void 꺼져_있거나_키가_없거나_임대가_없으면_부르지_않는다() {
    when(lease.hold(any(), any())).thenReturn(true);
    warmup(false, "key").warmGemCells();
    warmup(true, "").warmGemCells();
    when(lease.hold(any(), any())).thenReturn(false);
    warmup(true, "key").warmGemCells();
    verify(auctions, never()).warmGems(anyInt(), any(), any(), any());
  }
}
