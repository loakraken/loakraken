package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.MarketQueryService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RefiningMaterialPricesStored;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.domain.MarketPrice;
import com.loakraken.refining.application.RefiningPlanService;
import com.loakraken.refining.domain.OptimalStageCache;
import com.loakraken.refining.domain.RefiningOptimal;
import com.loakraken.refining.domain.RefiningPlan;
import com.loakraken.refining.domain.RefiningRules;
import com.loakraken.refining.domain.VambraceRules;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

/**
 * 단계 풀이 다시 채우기(PM 총괄 12-09 컷 3 [A]). 재련 재료 시세가 바뀐 뒤 예열이 저장을 알리면, 지난 실행 뒤에 쓴 단계를 새 시세로 미리 풀어 첫 목록이
 * 단계를 직접 풀지 않는다. 값은 빈 캐시로 직접 푼 값과 같다.
 */
class StageOptimumRewarmTest {
  private static final RefiningRules RULES =
      read("/refining/t4-refining-rules.json", RefiningRules.class);
  private static final VambraceRules VAMBRACE =
      read("/refining/t4-vambrace-rules.json", VambraceRules.class);
  private static final Instant AT = Instant.parse("2026-12-09T01:00:00Z");

  /** 공유 단계 캐시를 흉내 낸다: 직접 푼 수와 요청 조회·다시 채우기 조회 수를 따로 센다(운영 캐시처럼 푸는 동안 잠그지 않음). */
  static final class CountingCache implements OptimalStageCache {
    final Map<String, Optional<RefiningOptimal.Result>> entries = new ConcurrentHashMap<>();
    final AtomicInteger solves = new AtomicInteger();
    final AtomicInteger requestLookups = new AtomicInteger();
    final AtomicInteger warmLookups = new AtomicInteger();

    @Override
    public Optional<RefiningOptimal.Result> get(
        String key, Supplier<RefiningOptimal.Result> compute) {
      requestLookups.incrementAndGet();
      return lookup(key, compute);
    }

    @Override
    public Optional<RefiningOptimal.Result> warm(
        String key, Supplier<RefiningOptimal.Result> compute) {
      warmLookups.incrementAndGet();
      return lookup(key, compute);
    }

    private Optional<RefiningOptimal.Result> lookup(
        String key, Supplier<RefiningOptimal.Result> compute) {
      var hit = entries.get(key);
      if (hit != null) return hit;
      solves.incrementAndGet();
      var result = Optional.ofNullable(compute.get());
      entries.put(key, result);
      return result;
    }
  }

  private final MarketQueryService markets = mock(MarketQueryService.class);
  private final MarketCache store = mock(MarketCache.class);
  private final AtomicReference<RefiningMaterialScan> stored = new AtomicReference<>();
  private final RefiningMaterialPriceService materials =
      new RefiningMaterialPriceService(markets, store);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  {
    when(store.findRefiningMaterials()).thenAnswer(invocation -> Optional.ofNullable(stored.get()));
  }

  @Test
  void 시세가_바뀐_뒤_다시_채우면_첫_목록은_단계를_직접_풀지_않고_빈_캐시로_푼_값과_같다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
    store(1);
    list(specUp);
    assertThat(cache.solves.get()).as("처음 목록은 직접 푼다").isPositive();

    // 시세가 바뀌고 예열이 저장을 알린다(여기서는 실행을 바로 부른다).
    store(2);
    rewarm.runOnce();
    int background = cache.solves.get();
    cache.solves.set(0);
    assertThat(count("solved")).isPositive();

    var after = list(specUp);
    assertThat(cache.solves.get()).as("바뀐 뒤 첫 목록이 직접 푼 단계 수").isZero();
    assertThat(after).isEqualTo(list(specUp("on", new CountingCache())));
    assertThat(count("capped")).isZero();
    assertThat(count("pending")).isZero();
    assertThat(count("failed")).isZero();
    assertThat(meters.get("loakraken.spec_up.stage_rewarm.run").timer().count()).isEqualTo(1);
    assertThat(background).isPositive();
  }

  @Test
  void 다시_채우기의_캐시_조회는_요청_조회로_세지_않고_요청_조회는_다시_채우기로_세지_않는다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
    store(1);
    list(specUp);
    assertThat(cache.requestLookups.get()).as("목록은 요청 조회").isPositive();
    assertThat(cache.warmLookups.get()).as("목록은 다시 채우기 조회가 아님").isZero();
    store(2);
    int requests = cache.requestLookups.get();
    rewarm.runOnce();
    assertThat(cache.warmLookups.get())
        .as("다시 채우기 조회 수 = 푼 수 + 캐시에 있던 수")
        .isEqualTo((int) (count("solved") + count("cached")))
        .isPositive();
    assertThat(cache.requestLookups.get()).as("다시 채우기는 요청 조회를 늘리지 않음").isEqualTo(requests);
  }

  @Test
  void 시세가_그대로면_다시_채우기는_풀지_않고_캐시에_있다고_센다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    list(specUp);
    int first = cache.solves.get();
    rewarm(specUp, 1_000, Duration.ofMinutes(1)).runOnce();
    assertThat(cache.solves.get()).isEqualTo(first);
    assertThat(count("solved")).isZero();
    assertThat(count("cached")).isPositive();
  }

  @Test
  void 스위치는_정확히_on일_때만_켜지고_그_밖에는_적지도_풀지도_않는다() {
    for (var value : new String[] {null, "", "true", "ON", "On", " on", "on ", "off", "1"}) {
      var cache = new CountingCache();
      var specUp = specUp(value, cache);
      assertThat(specUp.stageRewarmEnabled()).as("값 [%s]", value).isFalse();
      store(1);
      list(specUp);
      assertThat(specUp.drainRecentStages()).as("값 [%s]", value).isEmpty();
      var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
      rewarm.trigger();
      rewarm.onStored(new RefiningMaterialPricesStored(AT));
      store(2);
      cache.solves.set(0);
      list(specUp);
      assertThat(cache.solves.get()).as("꺼져 있으면 바뀐 뒤 첫 목록이 지금처럼 직접 푼다").isPositive();
    }
    assertThat(specUp("on", new CountingCache()).stageRewarmEnabled()).isTrue();
  }

  @Test
  void 다시_채우기는_공식_호출을_하지_않고_저장된_시세만_읽는다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    list(specUp);
    store(2);
    clearInvocations(store);
    rewarm(specUp, 1_000, Duration.ofMinutes(1)).runOnce();
    assertThat(count("solved")).isPositive();
    verifyNoInteractions(markets);
    verify(store, atLeastOnce()).findRefiningMaterials();
    verifyNoMoreInteractions(store);
  }

  @Test
  void 저장된_시세가_없으면_풀지_않고_못_푼_단계로_센다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    list(specUp);
    int recent = specUpRecent(specUp, cache);
    stored.set(null);
    int before = cache.solves.get();
    rewarm(specUp, 1_000, Duration.ofMinutes(1)).runOnce();
    assertThat(cache.solves.get()).isEqualTo(before);
    assertThat(count("pending")).isEqualTo(recent);
  }

  @Test
  void 푼_수_한도에_닿으면_멈추고_남은_단계를_센다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    list(specUp);
    int recent = specUpRecent(specUp, cache);
    store(2);
    rewarm(specUp, 2, Duration.ofMinutes(1)).runOnce();
    assertThat(count("solved")).isEqualTo(2);
    assertThat(count("capped")).isEqualTo(recent - 2);
  }

  @Test
  void 시간_한도에_닿으면_멈추고_남은_단계를_센다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    list(specUp);
    int recent = specUpRecent(specUp, cache);
    store(2);
    // 시계를 읽을 때마다 1초: 시작 0초, 한도 2.5초 → 1초·2초에 하나씩 풀고 3초에 멈춘다.
    var clock = new AtomicLong();
    var rewarm =
        new StageOptimumRewarm(
            specUp,
            materials,
            meters,
            1_000,
            Duration.ofMillis(2_500),
            () -> clock.getAndAdd(TimeUnit.SECONDS.toNanos(1)),
            false);
    rewarm.runOnce();
    assertThat(count("solved") + count("cached")).isEqualTo(2);
    assertThat(count("capped")).isEqualTo(recent - 2);
  }

  @Test
  void 지난_실행_뒤에_쓴_단계만_다시_푼다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
    store(1);
    weapon(specUp);
    armor(specUp);
    rewarm.runOnce();
    // 실행 뒤에는 방어구만 쓴다.
    armor(specUp);
    store(2);
    rewarm.runOnce();
    cache.solves.set(0);
    armor(specUp);
    assertThat(cache.solves.get()).as("방어구는 미리 풀림").isZero();
    weapon(specUp);
    assertThat(cache.solves.get()).as("지난 실행 전에만 쓴 무기는 직접 푼다").isPositive();
  }

  @Test
  void 알림은_데몬_스레드_하나로_넘기고_도는_동안_온_알림은_하나만_기다리며_종료하면_멈춘다() throws Exception {
    var specUp = mock(SpecUpService.class);
    when(specUp.stageRewarmEnabled()).thenReturn(true);
    var release = new CountDownLatch(1);
    var started = new CountDownLatch(1);
    var runs = new AtomicInteger();
    var threads = new ConcurrentHashMap<String, Boolean>();
    when(specUp.drainRecentStages())
        .thenAnswer(
            invocation -> {
              threads.put(Thread.currentThread().getName(), Thread.currentThread().isDaemon());
              if (runs.incrementAndGet() == 1) {
                started.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
              return List.of();
            });
    var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
    rewarm.onStored(new RefiningMaterialPricesStored(AT));
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    // 도는 동안 온 알림 다섯: 알림을 보낸 쪽은 기다리지 않고, 하나만 남는다.
    long begin = System.nanoTime();
    for (int i = 0; i < 5; i++) rewarm.onStored(new RefiningMaterialPricesStored(AT));
    assertThat(System.nanoTime() - begin).isLessThan(TimeUnit.SECONDS.toNanos(1));
    release.countDown();
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (runs.get() < 2 && System.nanoTime() < deadline) Thread.sleep(10);
    Thread.sleep(200);
    assertThat(runs.get()).as("도는 실행 하나 + 기다린 실행 하나").isEqualTo(2);
    rewarm.stop();
    assertThat(rewarm.awaitStopped(Duration.ofSeconds(10))).isTrue();
    rewarm.trigger();
    Thread.sleep(100);
    assertThat(runs.get()).as("멈춘 뒤에는 돌지 않는다").isEqualTo(2);
    assertThat(threads).containsOnlyKeys("spec-up-stage-rewarm");
    assertThat(threads.get("spec-up-stage-rewarm")).isTrue();
  }

  @Test
  void 알림_사이에_한_번만_돈다() throws Exception {
    var specUp = mock(SpecUpService.class);
    when(specUp.stageRewarmEnabled()).thenReturn(true);
    var runs = new CountDownLatch(3);
    when(specUp.drainRecentStages())
        .thenAnswer(
            invocation -> {
              runs.countDown();
              return List.of();
            });
    var rewarm = rewarm(specUp, 1_000, Duration.ofMinutes(1));
    for (int i = 0; i < 3; i++) {
      rewarm.onStored(new RefiningMaterialPricesStored(AT));
      Thread.sleep(50);
    }
    assertThat(runs.await(10, TimeUnit.SECONDS)).as("알림마다 한 번").isTrue();
    rewarm.stop();
    assertThat(rewarm.awaitStopped(Duration.ofSeconds(10))).isTrue();
  }

  /** 지금 적힌 단계 수(꺼내지 않고 세려고 꺼낸 뒤 같은 목록을 다시 적는다). */
  private int specUpRecent(SpecUpService specUp, CountingCache cache) {
    int before = cache.solves.get();
    var recent = specUp.drainRecentStages();
    list(specUp);
    assertThat(cache.solves.get()).isEqualTo(before);
    return recent.size();
  }

  private List<SpecUpService.RefineBreakdown> list(SpecUpService specUp) {
    var all = new ArrayList<SpecUpService.RefineBreakdown>();
    all.addAll(weapon(specUp));
    all.addAll(armor(specUp));
    all.add(specUp.armGuardBreakdown(2, 7, materials.cached()));
    return all;
  }

  /** 업화 무기: 성장 지원(골드 80%)이 붙는 단계와 붙지 않는 단계를 모두 지난다. */
  private List<SpecUpService.RefineBreakdown> weapon(SpecUpService specUp) {
    var item = new CharacterLoadout.Equipment("무기", "+16 업화 무기", null, "고대", null);
    return List.of(specUp.refineBreakdown(item, 16, 21, materials.cached()));
  }

  private List<SpecUpService.RefineBreakdown> armor(SpecUpService specUp) {
    var track = RULES.track(RefiningRules.Grade.JEONYUL, RefiningRules.EquipmentType.ARMOR);
    int from = track.minTargetStage() - 1;
    var item = new CharacterLoadout.Equipment("상의", "+11 전율 상의", null, "고대", null);
    return List.of(specUp.refineBreakdown(item, from, from + 4, materials.cached()));
  }

  private SpecUpService specUp(String value, OptimalStageCache cache) {
    var environment = new MockEnvironment();
    if (value != null) environment.setProperty(SpecUpService.STAGE_REWARM, value);
    return new SpecUpService(
        null,
        null,
        null,
        new RefiningPlanService(RULES, null, VAMBRACE),
        materials,
        null,
        null,
        null,
        cache,
        VAMBRACE,
        null,
        true,
        false,
        environment,
        new SimpleMeterRegistry());
  }

  /** 기동 뒤 단계표 채우기 없이(적힌 단계만 다시 푸는 시험). */
  private StageOptimumRewarm rewarm(SpecUpService specUp, int maxSolves, Duration maxTime) {
    return new StageOptimumRewarm(
        specUp, materials, meters, maxSolves, maxTime, System::nanoTime, false);
  }

  /** 운영과 같다: 기동 뒤 첫 실행이 단계표 전체를 함께 푼다. */
  private StageOptimumRewarm booted(SpecUpService specUp, int maxSolves) {
    return new StageOptimumRewarm(
        specUp, materials, meters, maxSolves, Duration.ofMinutes(1), System::nanoTime, true);
  }

  /** 규칙 파일에서 직접 센 단계표 크기: 업화·전율의 무기·방어구 목표 단계 + 팔 보호구 단계. */
  private static int tableSize() {
    int size = VAMBRACE.stages().size();
    for (var grade : RefiningRules.Grade.values())
      for (var type :
          new RefiningRules.EquipmentType[] {
            RefiningRules.EquipmentType.WEAPON, RefiningRules.EquipmentType.ARMOR
          }) size += RULES.track(grade, type).stages().size();
    return size;
  }

  @Test
  void 단계표는_등급_트랙의_모든_목표_단계와_팔_보호구_단계이고_겹치지_않는다() {
    var table = specUp("on", new CountingCache()).allStages();
    assertThat(table).hasSize(tableSize()).doesNotHaveDuplicates();
    assertThat(table).contains(SpecUpService.StageRecipe.vambrace(25));
  }

  @Test
  void 기동_뒤_첫_실행은_적힌_단계가_없어도_단계표_전체를_미리_풀어_첫_목록이_직접_풀지_않는다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    var rewarm = booted(specUp, 1_000);
    store(1);
    rewarm.runOnce();
    assertThat(count("solved") + count("cached") + count("pending")).isEqualTo(tableSize());
    assertThat(count("solved")).isPositive();
    assertThat(count("capped")).isZero();
    assertThat(count("failed")).isZero();
    cache.solves.set(0);
    var first = list(specUp);
    assertThat(cache.solves.get()).as("기동 뒤 첫 목록이 직접 푼 단계 수").isZero();
    assertThat(first).isEqualTo(list(specUp("on", new CountingCache())));
    // 단계표는 한 번만: 다음 실행은 적힌 단계만 다시 본다.
    double solved = count("solved");
    double cached = count("cached");
    specUp.drainRecentStages();
    rewarm.runOnce();
    assertThat(count("solved")).isEqualTo(solved);
    assertThat(count("cached")).isEqualTo(cached);
  }

  @Test
  void 기동_뒤_첫_실행은_적힌_단계를_먼저_풀고_한도에_닿으면_단계표의_나머지를_남은_수로_센다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    store(1);
    weapon(specUp);
    // 적힌 수를 센 뒤 같은 무기 단계를 다시 적는다(캐시에 있어 풀지 않음).
    int recorded = specUp.drainRecentStages().size();
    int before = cache.solves.get();
    weapon(specUp);
    assertThat(cache.solves.get()).isEqualTo(before);
    store(2);
    booted(specUp, recorded).runOnce();
    assertThat(count("solved")).isEqualTo(recorded);
    assertThat(count("capped")).isEqualTo(tableSize() - recorded);
    cache.solves.set(0);
    weapon(specUp);
    assertThat(cache.solves.get()).as("적힌 무기 단계가 먼저 풀림").isZero();
  }

  @Test
  void 기동_뒤_저장된_시세가_없으면_단계표는_다음_실행에서_푼다() {
    var cache = new CountingCache();
    var specUp = specUp("on", cache);
    var rewarm = booted(specUp, 1_000);
    rewarm.runOnce();
    assertThat(count("pending")).isEqualTo(tableSize());
    assertThat(cache.solves.get()).isZero();
    store(1);
    rewarm.runOnce();
    assertThat(count("solved") + count("cached")).isPositive();
    cache.solves.set(0);
    list(specUp);
    assertThat(cache.solves.get()).isZero();
  }

  @Test
  void 스위치가_꺼져_있으면_단계표를_읽지도_풀지도_않는다() {
    var specUp = mock(SpecUpService.class);
    when(specUp.stageRewarmEnabled()).thenReturn(false);
    var rewarm = new StageOptimumRewarm(specUp, materials, meters, 1_000, Duration.ofMinutes(1));
    rewarm.trigger();
    rewarm.onStored(new RefiningMaterialPricesStored(AT));
    verify(specUp).stageRewarmEnabled();
    verifyNoMoreInteractions(specUp);
  }

  private double count(String outcome) {
    return meters
        .get("loakraken.spec_up.stage_rewarm.keys")
        .tag("outcome", outcome)
        .counter()
        .count();
  }

  /** 모든 재련 재료에 서로 다른 값을 둔 스캔을 저장한다. round가 바뀌면 모든 값이 바뀐다. */
  private void store(int round) {
    var items = new ArrayList<MarketPrice>();
    long id = 1;
    for (var name : names()) {
      var price =
          BigDecimal.valueOf(3 + 17 * id + 7L * round * id, 2).add(BigDecimal.valueOf(round));
      items.add(new MarketPrice(id++, name, "일반", null, 1, null, null, null, price));
    }
    stored.set(new RefiningMaterialScan(AT.plusSeconds(round), items));
  }

  private static TreeSet<String> names() {
    var names = new TreeSet<String>();
    names.add(RefiningPlan.SHARD);
    for (var grade : RefiningRules.Grade.values())
      for (var type :
          List.of(RefiningRules.EquipmentType.WEAPON, RefiningRules.EquipmentType.ARMOR)) {
        RefiningRules.Track track;
        try {
          track = RULES.track(grade, type);
        } catch (IllegalArgumentException exception) {
          continue;
        }
        for (var stage : track.stages()) {
          stage.materials().forEach(material -> names.add(material.name()));
          if (stage.breath() != null) names.add(stage.breath().name());
          if (stage.book() != null) names.add(stage.book().name());
        }
      }
    for (var stage : VAMBRACE.stages()) {
      stage.materials().forEach(material -> names.add(material.name()));
      stage.breaths().forEach(breath -> names.add(breath.name()));
    }
    return names;
  }

  private static <T> T read(String resource, Class<T> type) {
    try (var input = StageOptimumRewarmTest.class.getResourceAsStream(resource)) {
      return JsonMapper.builder().build().readValue(input, type);
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }
}
