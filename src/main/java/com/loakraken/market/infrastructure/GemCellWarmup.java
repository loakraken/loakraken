package com.loakraken.market.infrastructure;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkProperties;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.MarketAuctionService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 보석 시세 표 칸 예열(스펙업 보석 비용, PM 총괄 10-25). 1분마다 오래된 칸부터 몇 칸을 공식 경매장에서 다시 받는다(칸 3분 캐시 + 마지막 값 저장은 표와 같은
 * 경로). 시세 예열과 같은 게이트·예열 전체 분당 상한·리더 잠금을 쓴다.
 */
@Component
@ConditionalOnProperty(prefix = "market.warmup", name = "enabled", havingValue = "true")
class GemCellWarmup {
  private final MarketAuctionService auctions;
  private final MarketHistoryWarmup warmup;
  private final GemWarmupProperties properties;
  private final MarketWarmupProperties warmupProperties;
  private final LostArkProperties lostArk;
  private final LostArkRequestGate gate;
  private final LeaderLease lease;
  private final MeterRegistry registry;
  private final Clock clock;
  private final AtomicLong lastSuccess = new AtomicLong();

  /**
   * 기동 뒤 첫 판(PM 총괄 12-05): 표 20칸을 한 번에 받는다(평소는 분당 몇 칸). 예열 분당 상한·예약 40·임대는 그대로라 상한에 걸리면 다음 틱에 이어
   * 받고, 한 판을 다 받으면 평소 속도로 돌아간다. 재시작 직후 첫 방문자가 빈 칸(집계 중)을 덜 보게 한다.
   */
  private volatile boolean bootPass = true;

  /** 첫 판에서 아직 받지 않은 칸 수(오래된 칸부터 받으므로 남은 칸이 먼저 온다). */
  private int bootLeft = MarketAuctionService.GEM_CELLS;

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(GemCellWarmup.class);

  private final BootPassBudget budget;

  GemCellWarmup(
      MarketAuctionService auctions,
      MarketHistoryWarmup warmup,
      GemWarmupProperties properties,
      MarketWarmupProperties warmupProperties,
      LostArkProperties lostArk,
      LostArkRequestGate gate,
      LeaderLease lease,
      MeterRegistry registry,
      Clock clock,
      BootPassBudget budget) {
    this.budget = budget;
    this.auctions = auctions;
    this.warmup = warmup;
    this.properties = properties;
    this.warmupProperties = warmupProperties;
    this.lostArk = lostArk;
    this.gate = gate;
    this.lease = lease;
    this.registry = registry;
    this.clock = clock;
    registry.gauge("loakraken.market.warmup_gems", lastSuccess);
  }

  @Scheduled(fixedDelayString = "60s", initialDelayString = "${market.warmup.initial-delay:20s}")
  void warmGems() {
    org.slf4j.MDC.put("entryPoint", "warmup");
    try {
      warmGemCells();
    } finally {
      org.slf4j.MDC.remove("entryPoint");
    }
  }

  void warmGemCells() {
    if (!properties.enabled() || lostArk.apiKey().isBlank()) return;
    // 다른 예열과 같은 임대·같은 길이로 잡는다(짧게 잡아 다른 예열의 임대를 줄이지 않게).
    if (!lease.hold(MarketHistoryWarmup.LEASE, warmupProperties.interval().plusMinutes(1))) return;
    int count = bootPass ? bootLeft : properties.cellsPerMinute(MarketAuctionService.GEM_CELLS);
    // 첫 판은 칸 캐시(3분)가 아직 살아 있는 칸을 다시 부르지 않고, 첫 판 하루 몫(Valkey)도 함께 잡는다(보안·PM 총괄 12-05).
    var capped = new java.util.concurrent.atomic.AtomicBoolean();
    var result =
        auctions.warmGems(
            count,
            bootPass ? AuctionStore.CELL_TTL : java.time.Duration.ZERO,
            bootPass ? budget.allow(warmup::allowCall, capped) : warmup::allowCall,
            search -> gate.withReserve(MarketHistoryWarmup.RESERVE, search));
    registry
        .counter("loakraken.market.warmup", "outcome", result.outcome(), "target", "gems")
        .increment();
    if (result.refreshed() > 0) lastSuccess.set(clock.instant().getEpochSecond());
    if (bootPass && capped.get()) {
      // 첫 판 하루 몫을 다 썼거나 카운터를 읽지 못함: 첫 판을 끝내고 평소 속도로.
      bootPass = false;
      registry
          .counter("loakraken.market.warmup", "outcome", "boot_daily_cap", "target", "gems")
          .increment();
      log.info("event=market_board_boot_warm_cap target=gems");
      return;
    }
    if (bootPass) {
      bootLeft -= result.refreshed();
      if (bootLeft <= 0 || BootPass.done(result.outcome())) {
        bootPass = false;
        log.info("event=market_board_boot_warm target=gems left={}", Math.max(bootLeft, 0));
      }
    }
  }
}
