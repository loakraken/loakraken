package com.loakraken.market.infrastructure;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkProperties;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.AvatarPrice;
import com.loakraken.market.application.AvatarPriceService;
import com.loakraken.market.application.AvatarPriceStorePort;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 아바타 칸 시세 채우기(PM 총괄·보안 12-04). 1분마다 스펙업이 원한 칸 가운데 값이 없거나 오래된 칸(없는 칸 먼저, 다음은 오래된 칸)을 perMinute칸까지
 * 공식 거래소에서 받는다(칸당 1페이지).
 *
 * <p>호출을 막는 조건(하나라도 걸리면 공식 검색 0): 이 스위치 꺼짐, 공식 키 없음, 스펙업·스펙업 아바타 줄·시뮬레이터 아바타 등급 스위치 꺼짐, 스펙업 끄기
 * 스위치(combat-power.kill.spec-up) 켜짐(값을 쓸 화면이 없으면 받지 않음), 리더 임대 없음, 예열 전체 분당 상한, 하루 페이지
 * 상한(cap_reached). 관문 예약분은 다른 시세 예열과 같다. 지표 태그와 로그에 직업 이름을 남기지 않는다.
 */
@Component
@ConditionalOnProperty(prefix = "market.warmup", name = "enabled", havingValue = "true")
class AvatarPriceWarmup {
  static final ZoneId KST = ZoneId.of("Asia/Seoul");

  /** 값을 정하지 못한 칸(다 찬 페이지에 가격 없음·실패)을 다시 받기 전까지 쉬는 시간. */
  static final Duration RETRY_AFTER = Duration.ofMinutes(30);

  private static final Logger log = LoggerFactory.getLogger(AvatarPriceWarmup.class);
  private final AvatarPriceService prices;
  private final AvatarPriceStorePort store;
  private final MarketHistoryWarmup warmup;
  private final AvatarPriceWarmupProperties properties;
  private final MarketWarmupProperties warmupProperties;
  private final LostArkProperties lostArk;
  private final LostArkRequestGate gate;
  private final LeaderLease lease;
  private final Environment environment;
  private final MeterRegistry registry;
  private final Clock clock;
  private final AtomicLong lastSuccess = new AtomicLong();
  private final Map<String, Instant> lastTried = new HashMap<>();

  AvatarPriceWarmup(
      AvatarPriceService prices,
      AvatarPriceStorePort store,
      MarketHistoryWarmup warmup,
      AvatarPriceWarmupProperties properties,
      MarketWarmupProperties warmupProperties,
      LostArkProperties lostArk,
      LostArkRequestGate gate,
      LeaderLease lease,
      Environment environment,
      MeterRegistry registry,
      Clock clock) {
    this.prices = prices;
    this.store = store;
    this.warmup = warmup;
    this.properties = properties;
    this.warmupProperties = warmupProperties;
    this.lostArk = lostArk;
    this.gate = gate;
    this.lease = lease;
    this.environment = environment;
    this.registry = registry;
    this.clock = clock;
    registry.gauge("loakraken.market.warmup_avatar_prices", lastSuccess);
  }

  @Scheduled(fixedDelayString = "60s", initialDelayString = "${market.warmup.initial-delay:20s}")
  void warm() {
    org.slf4j.MDC.put("entryPoint", "warmup");
    try {
      warmAvatarPrices();
    } finally {
      org.slf4j.MDC.remove("entryPoint");
    }
  }

  /** 값을 쓸 화면이 켜져 있고 이 스위치가 켜져 있을 때만 받는다. */
  boolean active() {
    return properties.enabled()
        && !lostArk.apiKey().isBlank()
        && flag("spec-up.enabled", false)
        && flag("spec-up.avatar-grade.enabled", false)
        && flag("combat-power-sim.avatar-grade.enabled", false)
        && !flag("combat-power.kill.spec-up", false);
  }

  synchronized void warmAvatarPrices() {
    if (!active()) return;
    var now = clock.instant();
    var since = now.minus(properties.wantFor());
    var due = due(now, since);
    if (due.isEmpty()) return;
    if (!lease.hold(MarketHistoryWarmup.LEASE, warmupProperties.interval().plusMinutes(1))) return;
    var today = LocalDate.ofInstant(now, KST);
    int done = 0;
    for (var key : due) {
      if (done >= properties.perMinute()) break;
      if (store.pages(today) >= properties.maxPagesPerDay()) {
        record("cap_reached");
        return;
      }
      if (!warmup.allowCall()) {
        record("capped");
        return;
      }
      lastTried.put(key.id(), now);
      try {
        store.addPages(today, 1);
        var entry = gate.withReserve(MarketHistoryWarmup.RESERVE, () -> prices.fetch(key));
        if (entry.isPresent()) {
          prices.save(key, entry.get());
          lastSuccess.set(clock.instant().getEpochSecond());
          record(entry.get().price() == null ? "no_listing" : "refreshed");
        } else record("pending");
      } catch (RuntimeException exception) {
        // 칸(직업 이름)은 남기지 않는다. 예외 유형만.
        log.warn(
            "event=avatar_price_warmup_failed exceptionType={}",
            exception.getClass().getSimpleName());
        record("failed");
        return;
      }
      done++;
    }
  }

  /** 받을 칸: 최근 원한 칸 가운데 값이 없거나 refreshAfter보다 오래된 칸, 없는 칸 먼저·다음은 오래된 칸. 방금 받아 보지 못한 칸은 잠시 쉰다. */
  java.util.List<AvatarPrice.Key> due(Instant now, Instant since) {
    store.dropWantsBefore(since);
    lastTried.values().removeIf(at -> at.isBefore(now.minus(RETRY_AFTER)));
    var rows = new ArrayList<Map.Entry<AvatarPrice.Key, Instant>>();
    for (var want : store.wantedSince(since)) {
      if (lastTried.containsKey(want.key().id())) continue;
      var entry = store.find(want.key());
      if (entry.isPresent()
          && entry.get().observedAt().isAfter(now.minus(properties.refreshAfter()))) continue;
      rows.add(
          Map.entry(want.key(), entry.map(AvatarPrice.Entry::observedAt).orElse(Instant.EPOCH)));
    }
    rows.sort(Comparator.comparing(Map.Entry::getValue));
    return rows.stream().map(Map.Entry::getKey).toList();
  }

  private boolean flag(String name, boolean fallback) {
    return environment.getProperty(name, Boolean.class, fallback);
  }

  private void record(String outcome) {
    registry
        .counter("loakraken.market.warmup", "outcome", outcome, "target", "avatar_prices")
        .increment();
  }
}
