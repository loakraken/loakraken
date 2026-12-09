package com.loakraken.refining.application;

import com.loakraken.common.api.BusinessException;
import com.loakraken.refining.domain.GrowthCosts;
import com.loakraken.refining.domain.OptimalStageCache;
import com.loakraken.refining.domain.OwnedPlanSearch;
import com.loakraken.refining.domain.RefiningOptimal;
import com.loakraken.refining.domain.RefiningPlan;
import com.loakraken.refining.domain.RefiningRules;
import com.loakraken.refining.domain.VambraceRules;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class RefiningPlanService {
  /** 자리가 없으면 기다리지 않고 바로 429(기다리는 요청이 서버 스레드를 붙잡지 않게, PM-프론트 10-25). 잠시 뒤 다시. */
  static final Duration RETRY_AFTER = Duration.ofSeconds(2);

  private final RefiningRules rules;
  private final GrowthCosts growthCosts;
  private final OptimalStageCache cache;

  /** 팔 보호구(완갑) 단계표. 없으면(일부 테스트) ARM_GUARD 계획은 만들 수 없다. */
  private final VambraceRules vambrace;

  /**
   * OPTIMAL 단계 풀이(캐시에 없을 때만, 단계 하나 수~수십 ms)를 동시에 몇 개까지 할지. 웹이 털려 OPTIMAL을 마구 보내도 api CPU를 이 수만큼만
   * 쓴다(PM 총괄 10-25).
   */
  private final Semaphore solves;

  private final int maxSolves;

  /**
   * 지표(운영에서 물을 것: OPTIMAL이 얼마나 자주 자리가 없어 거절되나, 캐시에 없는 단계 풀이가 얼마나 걸리나, 자리가 얼마나 찼나). 거절은 {@code
   * loakraken.refining.optimal.rejected}, 풀이 시간은 {@code loakraken.refining.optimal.solve}(히스토그램 버킷,
   * 서버에서 p50·p95·p99), 지금 풀이 수는 {@code loakraken.refining.optimal.solving}(최대는 {@code
   * ...solving.max}). 라벨 없음. 거절마다 로그는 남기지 않는다(몰릴 때 로그가 넘치지 않게, 수는 지표로).
   */
  private final Counter rejected;

  private final Timer solveTime;

  /**
   * 가진 숨결·책 반영 찾기(#799) 한 번에 걸린 시간 {@code
   * loakraken.refining.optimal.owned.search{outcome=changed|unchanged|cut_short}}. 운영에서 물을 것: 찾기가
   * 300ms(p95) 안에 끝나나, 시간 한도로 멈추는 경우가 있나, 가진 숨결·책이 계획을 얼마나 자주 바꾸나. 라벨은 세 값뿐이고 가진 수량은 남기지 않는다.
   */
  private final Timer ownedChanged;

  private final Timer ownedUnchanged;
  private final Timer ownedCutShort;

  /** 가진 숨결·책 반영 찾기의 시간 한도(PM 총괄 12-09: p95 300ms, 최대 500ms). 넘기면 그때까지 가장 싼 계획. */
  static final Duration OWNED_BUDGET = Duration.ofMillis(500);

  /**
   * 현재 성공 확률로 첫 단계 실패 횟수를 정한 결과 수 {@code
   * loakraken.refining.start_failures{result=matched|rate_mismatch|energy_mismatch}}. 운영에서 물을 것: 화면
   * 성공 확률·장인의 기운이 우리 규칙(기본 × (1 + 0.1k), ÷ 2.15)과 맞지 않아 거절되는 요청이 늘었나(게임 규칙이 바뀌었거나 화면 값을 다르게 읽는 경우).
   * 라벨은 세 값뿐이다.
   */
  private final Counter startMatched;

  private final Counter startRateMismatch;
  private final Counter startEnergyMismatch;

  public RefiningPlanService(
      RefiningRules rules,
      GrowthCosts growthCosts,
      OptimalStageCache cache,
      MeterRegistry registry,
      int maxConcurrentSolves) {
    this(rules, growthCosts, null, cache, registry, maxConcurrentSolves);
  }

  @Autowired
  public RefiningPlanService(
      RefiningRules rules,
      GrowthCosts growthCosts,
      VambraceRules vambrace,
      OptimalStageCache cache,
      MeterRegistry registry,
      @Value("${refining.optimal.max-concurrent-solves:2}") int maxConcurrentSolves) {
    this.rules = rules;
    this.growthCosts = growthCosts;
    this.vambrace = vambrace;
    this.cache = cache;
    this.maxSolves = Math.max(1, maxConcurrentSolves);
    this.solves = new Semaphore(maxSolves);
    this.rejected =
        Counter.builder("loakraken.refining.optimal.rejected")
            .description("OPTIMAL 단계 풀이 자리가 없어 429 REFINING_SOLVE_BUSY로 돌려준 수")
            .register(registry);
    this.startMatched = startFailures(registry, "matched");
    this.startRateMismatch = startFailures(registry, "rate_mismatch");
    this.startEnergyMismatch = startFailures(registry, "energy_mismatch");
    this.solveTime =
        Timer.builder("loakraken.refining.optimal.solve")
            .description("캐시에 없는 OPTIMAL 단계 풀이 하나에 걸린 시간")
            // 히스토그램 버킷(서버에서 기간 p95·p99를 정확히, PM 총괄 12-01).
            .publishPercentileHistogram()
            .register(registry);
    this.ownedChanged = ownedTimer(registry, "changed");
    this.ownedUnchanged = ownedTimer(registry, "unchanged");
    this.ownedCutShort = ownedTimer(registry, "cut_short");
    Gauge.builder("loakraken.refining.optimal.solving", this, RefiningPlanService::solving)
        .description("지금 진행 중인 OPTIMAL 단계 풀이 수")
        .register(registry);
    Gauge.builder("loakraken.refining.optimal.solving.max", this, service -> service.maxSolves)
        .description("동시에 할 수 있는 OPTIMAL 단계 풀이 수(refining.optimal.max-concurrent-solves)")
        .register(registry);
  }

  private static Timer ownedTimer(MeterRegistry registry, String outcome) {
    return Timer.builder("loakraken.refining.optimal.owned.search")
        .description("가진 숨결·책을 반영한 계획 찾기 한 번에 걸린 시간(changed·unchanged·cut_short)")
        .tag("outcome", outcome)
        .publishPercentileHistogram()
        .register(registry);
  }

  private static Counter startFailures(MeterRegistry registry, String result) {
    return Counter.builder("loakraken.refining.start_failures")
        .description("현재 성공 확률로 첫 단계 실패 횟수를 정한 결과(matched·rate_mismatch·energy_mismatch)")
        .tag("result", result)
        .register(registry);
  }

  /** 지금 풀이 중인 자리 수. */
  int solving() {
    return maxSolves - solves.availablePermits();
  }

  public RefiningPlanService(RefiningRules rules, GrowthCosts growthCosts) {
    this(rules, growthCosts, null);
  }

  public RefiningPlanService(RefiningRules rules, GrowthCosts growthCosts, VambraceRules vambrace) {
    this(
        rules,
        growthCosts,
        vambrace,
        OptimalStageCache.NONE,
        new io.micrometer.core.instrument.simple.SimpleMeterRegistry(),
        2);
  }

  public VambraceRules vambrace() {
    return vambrace;
  }

  public GrowthCosts growthCosts() {
    return growthCosts;
  }

  public RefiningRules rules() {
    return rules;
  }

  /**
   * 첫 단계(targetStage)의 현재 성공 확률(숨결·책 전, 만분율)에서 이미 실패한 횟수. 그 단계 기본 확률 × (1 + 0.1k)와 같은 k가 없으면 400
   * REFINING_SUCCESS_RATE_MISMATCH. 장인의 기운(0.01%p)이 그 횟수만큼 실패해 쌓일 수 있는 범위({@link
   * RefiningPlan#energyRange}, 숨결·책을 쓴 이력은 모르니 매 시도 없음 ~ 매 시도 최대) 밖이면 400
   * REFINING_ARTISAN_ENERGY_MISMATCH.
   */
  public int failuresFromSuccessRate(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType equipmentType,
      int targetStage,
      int rateBp,
      int energyBp) {
    double base;
    double auxMax = 0;
    if (equipmentType == RefiningRules.EquipmentType.ARM_GUARD) {
      var stage = vambrace.stage(targetStage);
      base = stage.baseRateBp();
      for (var breath : stage.breaths()) auxMax += breath.rateBp() * breath.maxCount();
    } else {
      var stage = rules.track(grade, equipmentType).stage(targetStage);
      base = stage.baseRateBp();
      if (stage.breath() != null)
        auxMax += (double) stage.breath().rateBp() * stage.breath().maxCount();
      if (stage.book() != null) auxMax += stage.book().rateBp();
    }
    int failures = RefiningPlan.failuresFromRate(base, rateBp);
    if (failures < 0) {
      startRateMismatch.increment();
      throw new BusinessException(RefiningErrorCode.REFINING_SUCCESS_RATE_MISMATCH);
    }
    var range = RefiningPlan.energyRange(base, auxMax, failures);
    if (energyBp < range[0] || energyBp > range[1]) {
      startEnergyMismatch.increment();
      throw new BusinessException(RefiningErrorCode.REFINING_ARTISAN_ENERGY_MISMATCH);
    }
    startMatched.increment();
    return failures;
  }

  /** 회차별 최적 계획. 필요한 시세가 하나라도 없으면 null. */
  public RefiningPlan.Optimal optimal(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType equipmentType,
      RefiningPlan.Options options,
      java.util.Map<String, ? extends Number> prices) {
    return optimalWith(
        grade,
        equipmentType,
        options,
        prices,
        (key, compute) -> cache.get(key, () -> bounded(compute)));
  }

  /**
   * 공유 캐시·계산 자리 대신 {@code solver}(캐시와 계산 자리를 함께 맡는다)로 푸는 회차별 최적 계획. 사용자 가격 풀이가 /plans OPTIMAL의 자리를
   * 붙잡거나 공유 캐시를 밀어내지 않게 따로 둔다(#1099 리뷰 P2, {@link UserPriceSolvePool}).
   */
  public RefiningPlan.Optimal optimalWith(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType equipmentType,
      RefiningPlan.Options options,
      java.util.Map<String, ? extends Number> prices,
      OptimalStageCache solver) {
    if (equipmentType == RefiningRules.EquipmentType.ARM_GUARD)
      return RefiningPlan.optimal(vambrace, options, prices, solver);
    return RefiningPlan.optimal(
        rules.track(grade, equipmentType), grade, options, growthCosts, prices, solver);
  }

  /** 가진 숨결·책 반영 찾기에 넣는 부위 하나(요청 순서). */
  public record OwnedPart(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType equipmentType,
      RefiningPlan.Options options) {}

  /**
   * 가진 숨결·책을 반영한 여러 부위 회차별 최적 계획(#799, {@link OwnedPlanSearch}). 무기·방어구는 다시 풀고, 팔 보호구는 지금 계획 그대로 두되
   * 같은 숨결을 쓰는 수는 함께 센다. 요청 하나에 풀이 자리 하나를 잡고(없으면 기다리지 않고 429), 단계 풀이는 요청 안에서만 다시 쓴다(공유 캐시에 그림자 값 풀이를
   * 넣지 않음). prices는 OPTIMAL과 같은 즉시 구매 최저가, owned는 숨결·책 가진 수. 값이 모자라면 null.
   */
  public OwnedPlanSearch.Outcome ownedOptimal(
      java.util.List<OwnedPart> parts,
      java.util.Map<String, ? extends Number> prices,
      java.util.Map<String, Long> owned) {
    var search = new java.util.ArrayList<OwnedPlanSearch.Part>();
    for (var part : parts) {
      var options = part.options();
      var uses = new java.util.ArrayList<OwnedPlanSearch.StageUse>();
      if (part.equipmentType() == RefiningRules.EquipmentType.ARM_GUARD) {
        for (int target = options.fromStage() + 1; target <= options.toStage(); target++)
          uses.add(OwnedPlanSearch.StageUse.of(vambrace.stage(target), prices));
        search.add(
            new OwnedPlanSearch.Part(
                (shadow, stageCache) -> RefiningPlan.optimal(vambrace, options, shadow, stageCache),
                uses,
                false));
        continue;
      }
      var track = rules.track(part.grade(), part.equipmentType());
      for (int target = options.fromStage() + 1; target <= options.toStage(); target++)
        uses.add(OwnedPlanSearch.StageUse.of(track.stage(target), options.useBook()));
      search.add(
          new OwnedPlanSearch.Part(
              (shadow, stageCache) ->
                  RefiningPlan.optimal(
                      track, part.grade(), options, growthCosts, shadow, stageCache),
              uses,
              true));
    }
    if (!solves.tryAcquire()) {
      rejected.increment();
      throw new BusinessException(RefiningErrorCode.REFINING_SOLVE_BUSY, RETRY_AFTER);
    }
    long started = System.nanoTime();
    OwnedPlanSearch.Outcome outcome;
    try {
      outcome =
          OwnedPlanSearch.search(
              search, prices, owned, cache, System::nanoTime, OWNED_BUDGET.toNanos());
    } finally {
      solves.release();
    }
    if (outcome != null)
      (outcome.cutShort() ? ownedCutShort : outcome.changed() ? ownedChanged : ownedUnchanged)
          .record(Duration.ofNanos(System.nanoTime() - started));
    return outcome;
  }

  /** 캐시에 없는 단계 풀이만 자리를 받는다. 빈 자리가 없으면 기다리지 않고 429 REFINING_SOLVE_BUSY(Retry-After). */
  RefiningOptimal.Result bounded(Supplier<RefiningOptimal.Result> compute) {
    if (!solves.tryAcquire()) {
      rejected.increment();
      throw new BusinessException(RefiningErrorCode.REFINING_SOLVE_BUSY, RETRY_AFTER);
    }
    var sample = Timer.start();
    try {
      return compute.get();
    } finally {
      sample.stop(solveTime);
      solves.release();
    }
  }

  public RefiningPlan plan(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType equipmentType,
      RefiningPlan.Options options) {
    if (equipmentType == RefiningRules.EquipmentType.ARM_GUARD)
      return RefiningPlan.calculate(vambrace, options);
    return RefiningPlan.calculate(rules.track(grade, equipmentType), grade, options, growthCosts);
  }
}
