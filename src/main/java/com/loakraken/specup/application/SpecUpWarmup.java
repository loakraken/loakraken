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
 *   <li>끝나면 결과(ok·timeout·error·skipped)와 걸린 시간을 로그 한 줄로 남긴다. 실패해도 로그만 남기고 시작을 막지 않는다.
 * </ul>
 */
@Component
class SpecUpWarmup {
  private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(SpecUpWarmup.class);

  private final SpecUpGoalService goal;
  private final SpecUpService specUp;
  private final ObjectProvider<WarmupCharacterPort> sample;
  private final boolean enabled;
  private final Duration timeout;
  private LongSupplier nanoTime = System::nanoTime;

  @Autowired
  SpecUpWarmup(
      SpecUpGoalService goal,
      SpecUpService specUp,
      ObjectProvider<WarmupCharacterPort> sample,
      @Value("${spec-up.warmup.enabled:true}") boolean enabled,
      @Value("${spec-up.warmup.timeout:15s}") Duration timeout) {
    this.goal = goal;
    this.specUp = specUp;
    this.sample = sample;
    this.enabled = enabled;
    this.timeout = timeout;
  }

  /** 시험용: 시계. */
  void nanoTime(LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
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
        .start(this::run);
  }

  /** 예열 한 번. 결과 문자열(ok·timeout·error·skipped)을 돌려준다(시험용). */
  String run() {
    long started = nanoTime.getAsLong();
    try {
      var port = sample.getIfAvailable();
      if (port == null) {
        log.info("event=spec_up_warmup outcome=skipped reason=no_sample");
        return "skipped";
      }
      var snapshot = port.sample();
      var warmed = goal.warmUp(snapshot, started + timeout.toNanos());
      var outcome = warmed.deadlineReached() ? "timeout" : "ok";
      // 마감에 걸리면 덜 데워진 것이라(다룬 성능 저하) warn, 다 돌면 info.
      log.atLevel(
              warmed.deadlineReached() ? org.slf4j.event.Level.WARN : org.slf4j.event.Level.INFO)
          .log(
              "event=spec_up_warmup outcome={} runs={} steps={} stop={} elapsedMs={}",
              outcome,
              warmed.runs(),
              warmed.steps(),
              warmed.stopReasonCode(),
              (nanoTime.getAsLong() - started) / 1_000_000);
      return outcome;
    } catch (RuntimeException exception) {
      log.warn(
          "event=spec_up_warmup outcome=error type={} elapsedMs={}",
          exception.getClass().getSimpleName(),
          (nanoTime.getAsLong() - started) / 1_000_000);
      return "error";
    }
  }
}
