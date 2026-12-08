package com.loakraken.specup.application;

import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RefiningMaterialPricesStored;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 단계 풀이 다시 채우기(PM 총괄 12-09 컷 3 [A]). 예열이 재련 재료 시세를 저장하면(기본 10분마다) 지난 실행 뒤에 목록·줄 상세가 쓴 단계를 새 시세로 미리
 * 풀어 공유 캐시에 둔다: 시세가 바뀐 뒤 첫 목록이 단계를 직접 풀지 않게.
 *
 * <ul>
 *   <li>스위치 spec-up.stage-rewarm.enabled: 정확히 on일 때만 켠다. 그 밖의 값(없음 포함)은 지금과 같다(적지도 풀지도 않고 스레드도 없다).
 *   <li>데몬 스레드 하나. 실행은 한 번에 하나만 돌고, 도는 동안 온 알림은 하나만 기다리게 두고 나머지는 버린다(기다린 실행이 가장 새 시세를 읽는다). 알림을 받는
 *       쪽은 일을 넘기기만 해 예열을 막지 않고, 요청도 이 일을 기다리지 않는다. 종료할 때 멈춘다.
 *   <li>한도: 실행마다 푼 수(max-solves)와 걸린 시간(max-time) 가운데 먼저 닿는 쪽에서 멈추고 남은 단계 수를 센다. 남은 단계는 요청이 지금처럼 직접
 *       푼다.
 *   <li>기동 뒤 첫 실행: 아직 적힌 단계가 없어도 단계표 전체를 함께 푼다(적힌 단계 먼저, 그다음 나머지). 배포 뒤 첫 목록이 단계를 직접 풀지 않게. 같은 한도
 *       안에서 돌고, 저장된 시세가 없어 못 풀었으면 다음 실행에서 다시 한다.
 *   <li>공식 호출 없음: 예열이 저장한 시세만 읽는다.
 *   <li>지표: loakraken.spec_up.stage_rewarm.keys(outcome = solved, cached, pending, failed, capped),
 *       loakraken.spec_up.stage_rewarm.run(실행 시간).
 * </ul>
 *
 * <p>예열은 리더 한 곳에서만 돌아, 이 일도 그 인스턴스에서만 돈다(다른 인스턴스는 지금처럼 요청이 직접 푼다).
 */
@Component
class StageOptimumRewarm {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(StageOptimumRewarm.class);

  private final SpecUpService specUp;
  private final RefiningMaterialPriceService materials;
  private final int maxSolves;
  private final Duration maxTime;
  private final LongSupplier nanos;
  private final ThreadPoolExecutor executor;
  private final Counter solved;
  private final Counter cached;
  private final Counter pending;
  private final Counter failed;
  private final Counter capped;
  private final Timer run;

  /** 기동 뒤 단계표 전체를 아직 풀지 않았다. 시세가 있는 실행을 한 번 하면 내린다. 실행 스레드 하나만 읽고 쓴다. */
  private volatile boolean seedPending;

  @Autowired
  StageOptimumRewarm(
      SpecUpService specUp,
      RefiningMaterialPriceService materials,
      MeterRegistry meters,
      @Value("${spec-up.stage-rewarm.max-solves:85}") int maxSolves,
      @Value("${spec-up.stage-rewarm.max-time:4s}") Duration maxTime) {
    this(specUp, materials, meters, maxSolves, maxTime, System::nanoTime, true);
  }

  StageOptimumRewarm(
      SpecUpService specUp,
      RefiningMaterialPriceService materials,
      MeterRegistry meters,
      int maxSolves,
      Duration maxTime,
      LongSupplier nanos,
      boolean bootSeed) {
    this.seedPending = bootSeed;
    this.specUp = specUp;
    this.materials = materials;
    this.maxSolves = maxSolves;
    this.maxTime = maxTime;
    this.nanos = nanos;
    this.solved = keys(meters, "solved");
    this.cached = keys(meters, "cached");
    this.pending = keys(meters, "pending");
    this.failed = keys(meters, "failed");
    this.capped = keys(meters, "capped");
    this.run = Timer.builder("loakraken.spec_up.stage_rewarm.run").register(meters);
    boolean enabled = specUp.stageRewarmEnabled();
    this.executor =
        enabled
            ? new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1),
                runnable -> {
                  var thread = new Thread(runnable, "spec-up-stage-rewarm");
                  thread.setDaemon(true);
                  return thread;
                },
                new ThreadPoolExecutor.DiscardPolicy())
            : null;
    log.info(
        "event=spec_up_stage_rewarm enabled={} max_solves={} max_time_ms={}",
        enabled,
        maxSolves,
        maxTime.toMillis());
  }

  private static Counter keys(MeterRegistry meters, String outcome) {
    return Counter.builder("loakraken.spec_up.stage_rewarm.keys")
        .tag("outcome", outcome)
        .register(meters);
  }

  /** 예열이 재련 재료 시세를 저장했다: 일을 넘기기만 한다(예열 스레드에서 풀지 않음). */
  @EventListener
  void onStored(RefiningMaterialPricesStored event) {
    trigger();
  }

  /** 실행 하나를 넘긴다. 꺼져 있거나 이미 하나가 기다리고 있거나 멈춘 뒤면 버린다. */
  void trigger() {
    if (executor != null) executor.execute(this::runOnce);
  }

  /** 종료할 때 스레드를 멈춘다(도는 실행은 다음 단계 앞에서 멈춘다). */
  @jakarta.annotation.PreDestroy
  void stop() {
    if (executor != null) executor.shutdownNow();
  }

  /** 시험용: 스레드가 다 멈출 때까지 기다린다. */
  boolean awaitStopped(Duration timeout) throws InterruptedException {
    return executor == null || executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
  }

  /** 한 번 실행: 지난번 뒤에 쓴 단계를 꺼내 저장된 새 시세로 미리 푼다. 한도에 닿으면 멈추고 남은 수를 센다. */
  void runOnce() {
    long start = nanos.getAsLong();
    long deadline = start + maxTime.toNanos();
    var recent = specUp.drainRecentStages();
    boolean seeding = seedPending;
    if (seeding) recent = withTable(recent, specUp.allStages());
    int done = 0;
    int solves = 0;
    try {
      var prices = materials.cached();
      if (prices.isEmpty()) {
        pending.increment(recent.size());
        done = recent.size();
        return;
      }
      if (seeding) {
        seedPending = false;
        log.info("event=spec_up_stage_rewarm_seed stages={}", recent.size());
      }
      for (; done < recent.size(); done++) {
        if (solves >= maxSolves
            || nanos.getAsLong() - deadline >= 0
            || Thread.currentThread().isInterrupted()) break;
        try {
          switch (specUp.rewarmStage(recent.get(done), prices.get())) {
            case SOLVED -> {
              solves++;
              solved.increment();
            }
            case CACHED -> cached.increment();
            case PENDING -> pending.increment();
          }
        } catch (RuntimeException exception) {
          failed.increment();
          log.warn(
              "event=spec_up_stage_rewarm_failed exceptionType={}", exception.getClass().getName());
        }
      }
    } finally {
      if (done < recent.size()) capped.increment(recent.size() - done);
      run.record(nanos.getAsLong() - start, TimeUnit.NANOSECONDS);
    }
  }

  /** 적힌 단계(많이 쓴 순서) 뒤에 단계표의 나머지를 붙인다. 같은 단계는 한 번만. */
  private static java.util.List<SpecUpService.StageRecipe> withTable(
      java.util.List<SpecUpService.StageRecipe> recent,
      java.util.List<SpecUpService.StageRecipe> table) {
    var all = new java.util.LinkedHashSet<>(recent);
    all.addAll(table);
    return java.util.List.copyOf(all);
  }
}
