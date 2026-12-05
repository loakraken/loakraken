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
 * 장신구 시세 표 기본 필터 칸 예열(PM 총괄 11-16). 1분마다 마지막 관측이 주기(기본 60분)보다 오래된 칸 하나를 공식 경매장에서 다시 받는다 — 표 기본 필터
 * 24칸이면 한 시간에 24회(하루 약 576회). 보석 칸 예열과 같은 게이트 예약분·예열 전체 분당 상한·리더 잠금을 쓰므로 사용자 요청에 양보한다. 받은 값만 칸·마지막
 * 값·일별 기록에 남긴다.
 */
@Component
@ConditionalOnProperty(prefix = "market.warmup", name = "enabled", havingValue = "true")
class AccessoryCellWarmup {
  private final MarketAuctionService auctions;
  private final MarketHistoryWarmup warmup;
  private final AccessoryWarmupProperties properties;
  private final MarketWarmupProperties warmupProperties;
  private final LostArkProperties lostArk;
  private final LostArkRequestGate gate;
  private final LeaderLease lease;
  private final MeterRegistry registry;
  private final Clock clock;
  private final AtomicLong lastSuccess = new AtomicLong();

  /**
   * 기동 뒤 첫 판: 기동 뒤 아직 받지 않은 기본 보기 칸을 모두 받는다(보석 칸 예열과 같은 규칙, {@link GemCellWarmup}). 기동 뒤에 받은 칸은 새
   * 칸으로 보므로 분당 상한에 걸려 여러 틱에 나눠 받아도 같은 칸을 다시 받지 않는다.
   */
  private volatile boolean bootPass = true;

  private final java.time.Instant bootedAt;

  /** 앞 틱에서 다시 받은 칸 키. 이어진 두 틱이 같은 칸을 받으면 마지막 값 저장이 실패하고 있다는 뜻이다(보안 11-16 #985 메모). */
  private volatile String previousKey;

  /** 지금 같은 칸 반복이 이어지는 중인가(경고는 이어짐마다 한 번). */
  private volatile boolean repeating;

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(AccessoryCellWarmup.class);

  private final BootPassBudget budget;

  AccessoryCellWarmup(
      MarketAuctionService auctions,
      MarketHistoryWarmup warmup,
      AccessoryWarmupProperties properties,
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
    this.bootedAt = clock.instant();
    registry.gauge("loakraken.market.warmup_accessories", lastSuccess);
  }

  @Scheduled(fixedDelayString = "60s", initialDelayString = "${market.warmup.initial-delay:20s}")
  void warmAccessories() {
    org.slf4j.MDC.put("entryPoint", "warmup");
    try {
      warmAccessoryCells();
    } finally {
      org.slf4j.MDC.remove("entryPoint");
    }
  }

  private static java.time.Duration max(java.time.Duration a, java.time.Duration b) {
    return a.compareTo(b) >= 0 ? a : b;
  }

  void warmAccessoryCells() {
    if (!properties.enabled() || lostArk.apiKey().isBlank()) return;
    // 다른 예열과 같은 임대·같은 길이(보석 칸 예열과 같음).
    if (!lease.hold(MarketHistoryWarmup.LEASE, warmupProperties.interval().plusMinutes(1))) return;
    // 첫 판은 첫 판 하루 몫(Valkey)도 함께 잡는다(보안·PM 총괄 12-05).
    var capped = new java.util.concurrent.atomic.AtomicBoolean();
    var result =
        auctions.warmAccessories(
            bootPass ? MarketAuctionService.ACCESSORY_WARM_QUERIES.size() : 1,
            // 첫 판: 기동 전에 받았고 칸 캐시(3분)도 지난 칸만. 재시작이 이어져도 새로운 칸에는 호출이 없다(보안 12-05).
            bootPass
                ? max(java.time.Duration.between(bootedAt, clock.instant()), AuctionStore.CELL_TTL)
                : properties.interval(),
            bootPass ? budget.allow(warmup::allowCall, capped) : warmup::allowCall,
            search -> gate.withReserve(MarketHistoryWarmup.RESERVE, search));
    registry
        .counter("loakraken.market.warmup", "outcome", result.outcome(), "target", "accessories")
        .increment();
    if (result.refreshed() > 0) lastSuccess.set(clock.instant().getEpochSecond());
    // 기동 뒤 받지 않은 칸이 없으면(idle) 첫 판이 끝난다. 상한·잠금·실패면 다음 틱에 이어 받는다.
    if (bootPass && capped.get()) {
      // 첫 판 하루 몫을 다 썼거나 카운터를 읽지 못함: 첫 판을 끝내고 평소 속도로.
      bootPass = false;
      registry
          .counter("loakraken.market.warmup", "outcome", "boot_daily_cap", "target", "accessories")
          .increment();
      log.info("event=market_board_boot_warm_cap target=accessories");
    } else if (bootPass && BootPass.done(result.outcome())) {
      bootPass = false;
      log.info("event=market_board_boot_warm target=accessories");
    }
    var key = result.lastKey();
    if (key != null && key.equals(previousKey)) {
      // 같은 칸을 이어서 다시 받음: 마지막 값을 남기지 못해 늘 가장 오래된 칸으로 보인다(하루 최대 1,440회까지 같은 칸).
      // 지표는 매번 세고, 경고 로그는 이어짐의 첫 반복에만 남긴다(#997 리뷰 뒤속: 하루 1,440줄이 되지 않게).
      registry.counter("loakraken.market.warmup_repeat", "target", "accessories").increment();
      if (!repeating) log.warn("event=market_accessory_warmup_repeat key={}", key);
      repeating = true;
    } else if (key != null) repeating = false;
    if (key != null) {
      previousKey = key;
    } else {
      // 칸을 받지 않은 틱(쉼·호출 한도)이 끼면 이어짐이 끊긴다. 다음 틱이 같은 칸이어도 반복이 아니다(#997 코드 리뷰 P3).
      previousKey = null;
      repeating = false;
    }
  }
}
