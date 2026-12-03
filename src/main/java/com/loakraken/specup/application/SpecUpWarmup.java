package com.loakraken.specup.application;

import com.loakraken.character.application.WarmupCharacterPort;
import java.time.Duration;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 스펙업 추천 순서 예열(PM 총괄 12-01). 서버가 막 뜬 뒤 첫 KRAKEN 추천 순서 요청이 JIT 전이라 시간 상한(2초)에 잘리는 일을 줄인다(계산 검증 #1228
 * 판정: 첫 호출 26단계에서 멈춤).
 *
 * <ul>
 *   <li>준비 완료(ApplicationReadyEvent) 때 한 번, 낮은 우선순위 데몬 스레드 하나에서 돈다. 준비·헬스체크를 막지 않는다.
 *   <li>마감(spec-up.warmup.timeout)이 지나면 다음 순서를 시작하지 않는다. 한 순서는 시간 상한 안에서 끝난다.
 *   <li>묶음 캐릭터(WarmupCharacterPort)만 쓴다. 공식 호출·결과 캐시·DB 쓰기 없음.
 *   <li>끝나면 결과(ok·timeout·error·skipped)와 걸린 시간, 그때 있던 보석·재련 시세를 로그 한 줄로 남긴다. 실패해도 로그만 남기고 시작을 막지
 *       않는다.
 *   <li>보석·재련 시세 캐시가 비어 있었으면(공유 캐시까지 막 비었을 때) 보석·재련 단계 계산이 데워지지 않는다. 그때는 시세 채우기가 돈 뒤
 *       (spec-up.warmup.retry-delay, 0이면 안 함) 같은 스레드에서 한 번만 다시 돈다(#1234 P3).
 * </ul>
 */
@Component
class SpecUpWarmup {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SpecUpWarmup.class);

  /** 한 번 돈 결과. 실패·건너뜀이면 warmed가 null. */
  record Attempt(String outcome, SpecUpGoalService.Warmed warmed) {
    boolean retryForPrices() {
      return warmed != null && warmed.pricesMissing();
    }
  }

  /** 시험용: 기다리기. 끊기면 false. */
  interface Sleeper {
    boolean sleep(Duration duration);
  }

  private final SpecUpGoalService goal;
  private final SpecUpService specUp;
  private final ObjectProvider<WarmupCharacterPort> sample;
  private final boolean enabled;
  private final Duration timeout;
  private final Duration retryDelay;
  private LongSupplier nanoTime = System::nanoTime;
  private Sleeper sleeper = SpecUpWarmup::sleepQuietly;

  @Autowired
  SpecUpWarmup(
      SpecUpGoalService goal,
      SpecUpService specUp,
      ObjectProvider<WarmupCharacterPort> sample,
      @Value("${spec-up.warmup.enabled:true}") boolean enabled,
      @Value("${spec-up.warmup.timeout:15s}") Duration timeout,
      @Value("${spec-up.warmup.retry-delay:90s}") Duration retryDelay) {
    this.goal = goal;
    this.specUp = specUp;
    this.sample = sample;
    this.enabled = enabled;
    this.timeout = timeout;
    this.retryDelay = retryDelay;
  }

  /** 시험용: 시계. */
  void nanoTime(LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
  }

  /** 시험용: 기다리기. */
  void sleeper(Sleeper sleeper) {
    this.sleeper = sleeper;
  }

  @EventListener(ApplicationReadyEvent.class)
  void onReady() {
    if (!enabled || !specUp.enabled()) {
      log.info("event=spec_up_warmup outcome=skipped");
      return;
    }
    Thread.ofPlatform()
        .name("spec-up-warmup")
        .daemon(true)
        .priority(Thread.MIN_PRIORITY)
        .start(this::warm);
  }

  /** 예열 전체: 한 번 돌고, 시세가 비어 있었으면 기다렸다가 한 번만 다시 돈다. 돈 횟수를 돌려준다(시험용). */
  int warm() {
    var first = attempt(0);
    if (!first.retryForPrices() || retryDelay.isZero() || retryDelay.isNegative()) return 1;
    if (!sleeper.sleep(retryDelay)) return 1;
    attempt(1);
    return 2;
  }

  /** 예열 한 번. 결과 문자열(ok·timeout·error·skipped)을 돌려준다(시험용). */
  String run() {
    return attempt(0).outcome();
  }

  private Attempt attempt(int retry) {
    long started = nanoTime.getAsLong();
    try {
      var port = sample.getIfAvailable();
      if (port == null) {
        log.info("event=spec_up_warmup outcome=skipped reason=no_sample retry={}", retry);
        return new Attempt("skipped", null);
      }
      var snapshot = port.sample();
      var warmed = goal.warmUp(snapshot, started + timeout.toNanos());
      var outcome = warmed.deadlineReached() ? "timeout" : "ok";
      // 마감에 걸리면 덜 데워진 것이라(다룬 성능 저하) warn, 다 돌면 info.
      log.atLevel(
              warmed.deadlineReached() ? org.slf4j.event.Level.WARN : org.slf4j.event.Level.INFO)
          .log(
              "event=spec_up_warmup outcome={} runs={} steps={} stop={} gemCells={} refinePriced={}"
                  + " retry={} elapsedMs={}",
              outcome,
              warmed.runs(),
              warmed.steps(),
              warmed.stopReasonCode(),
              warmed.gemCells(),
              warmed.refinePriced(),
              retry,
              (nanoTime.getAsLong() - started) / 1_000_000);
      return new Attempt(outcome, warmed);
    } catch (RuntimeException exception) {
      log.warn(
          "event=spec_up_warmup outcome=error type={} retry={} elapsedMs={}",
          exception.getClass().getSimpleName(),
          retry,
          (nanoTime.getAsLong() - started) / 1_000_000);
      return new Attempt("error", null);
    }
  }

  private static boolean sleepQuietly(Duration duration) {
    try {
      Thread.sleep(duration);
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
