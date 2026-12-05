package com.loakraken.common.lostark;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/** 태그는 고정된 열거형만 사용하며 이름, URL, 키, 예외 메시지를 받지 않는다. */
@Component
public class LostArkMetrics {
  private final MeterRegistry registry;

  /** 공식 응답의 X-RateLimit-Limit 마지막 정상 값. 0 = 아직 못 봄. */
  private final AtomicLong upstreamLimit = new AtomicLong();

  /** 설정한 분당 예산(lostark.requests-per-minute). */
  private final AtomicLong budget = new AtomicLong();

  public LostArkMetrics(MeterRegistry registry) {
    this.registry = registry;
    Gauge.builder("loakraken.lostark.upstream.limit", upstreamLimit, AtomicLong::get)
        .description("공식 응답이 알려 준 분당 한도(X-RateLimit-Limit, 새 호출 없음). 0 = 아직 못 봄")
        .register(registry);
    Gauge.builder("loakraken.lostark.gate.budget", budget, AtomicLong::get)
        .description("공유 게이트의 분당 예산(설정 값)")
        .register(registry);
  }

  /** 공식 응답의 분당 한도. */
  public void upstreamLimit(long limit) {
    upstreamLimit.set(limit);
  }

  /** 설정한 분당 예산. */
  public void budget(long value) {
    budget.set(value);
  }

  public Timer.Sample startApi() {
    return Timer.start(registry);
  }

  public void finishApi(Timer.Sample sample, Endpoint endpoint, ApiOutcome outcome) {
    sample.stop(
        registry.timer(
            "loakraken.lostark.requests", "endpoint", tag(endpoint), "outcome", tag(outcome)));
  }

  public void gate(GateEvent event) {
    registry.counter("loakraken.lostark.gate", "event", tag(event)).increment();
  }

  /** 게이트가 허가한 공식 호출 1회를 경로별로 센다(거절은 세지 않음). */
  public void call(CallOrigin origin) {
    registry.counter("loakraken.lostark.calls", "origin", tag(origin)).increment();
  }

  private String tag(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }

  public enum Endpoint {
    ARMORY,
    PROFILE,
    SIBLINGS,
    MARKET_ITEMS,
    MARKET_TRADES,
    MARKET_OPTIONS,
    MARKET_ITEM_HISTORY,
    AUCTION_ITEMS,
    GAME_CALENDAR,
    NEWS_NOTICES,
    NEWS_EVENTS
  }

  public enum ApiOutcome {
    SUCCESS,
    NOT_FOUND,
    RATE_LIMITED,
    TIMEOUT,
    ERROR
  }

  /**
   * 공식 호출 경로. USER: 사용자 요청, USER_RESERVE: 사용자 요청 중 사용자 몫을 남기는 호출, BACKGROUND: 수집기·예열(클라이언트 한도 안 셈).
   */
  public enum CallOrigin {
    USER,
    USER_RESERVE,
    BACKGROUND,
    /** 사용자 공식 API 키(BYOK)로 부른 호출. 서버 예산을 쓰지 않는다. */
    USER_KEY
  }

  public enum GateEvent {
    BUDGET_REJECT,
    CONCURRENCY_REJECT,
    UPSTREAM_429,
    UPSTREAM_BACKOFF_REJECT,
    GATE_UNAVAILABLE,
    /** 사용자 키(BYOK)의 분당·동시 상한 또는 공식 429로 거절. 키별 라벨은 없다. */
    USER_KEY_REJECT
  }
}
