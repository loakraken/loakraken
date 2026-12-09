package com.loakraken.refining.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.refining.domain.OptimalStageCache;
import com.loakraken.refining.domain.OwnedPlanSearch;
import com.loakraken.refining.domain.RefiningOptimal;
import com.loakraken.refining.domain.RefiningPlan;
import com.loakraken.refining.domain.RefiningRules;
import com.loakraken.refining.domain.VambraceRules;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 가진 숨결·책 반영 계획(#799). 참 기대 비용은 정확한 분포의 합성곱으로 세고(옌센 하한으로 건너뛰어도 같은 답), 지금 계획보다 비싸지 않다. 팔 보호구는 지금 계획
 * 그대로지만 같은 숨결을 쓰는 수는 함께 센다(가진 숨결을 두 번 세지 않음, PM 총괄 12-10).
 */
class RefiningOwnedPlanTest {
  private static final RefiningRules RULES =
      read("/refining/t4-refining-rules.json", RefiningRules.class);
  private static final VambraceRules VAMBRACE =
      read("/refining/t4-vambrace-rules.json", VambraceRules.class);
  private static final String GLACIER = "빙하의 숨결";
  private static final String LAVA = "용암의 숨결";

  private final RefiningPlanService service =
      new RefiningPlanService(
          RULES, null, VAMBRACE, OptimalStageCache.NONE, new SimpleMeterRegistry(), 2);

  @Test
  void 방어구와_팔_보호구가_같은_숨결을_나눠_쓰면_팔_보호구가_쓰는_수도_함께_센다() {
    // 숨결이 싼 시세(숨결을 쓰는 단계가 많다).
    var prices = prices(0.5);
    // 방어구도 이 시세에서 빙하의 숨결을 쓰는 구간을 고른다.
    RefiningPlanService.OwnedPart armor = null;
    for (var grade : RefiningRules.Grade.values())
      for (int from = 10; from + 3 <= 25 && armor == null; from += 2) {
        var track = RULES.track(grade, RefiningRules.EquipmentType.ARMOR);
        if (from + 1 < track.minTargetStage() || from + 3 > track.maxTargetStage()) continue;
        var candidate = part(grade, RefiningRules.EquipmentType.ARMOR, from, from + 3);
        if (oracleMean(List.of(candidate), prices, GLACIER) > 1) armor = candidate;
      }
    assertThat(armor).as("빙하의 숨결을 쓰는 방어구 구간").isNotNull();
    // 팔 보호구는 이 시세에서 빙하의 숨결을 쓰는 단계 구간을 고른다(쓰지 않는 구간이면 시험이 뜻이 없다).
    RefiningPlanService.OwnedPart guard = null;
    for (int from = 0; from + 4 <= 25 && guard == null; from += 3) {
      var candidate = part(null, RefiningRules.EquipmentType.ARM_GUARD, from, from + 4);
      if (oracleMean(List.of(candidate), prices, GLACIER) > 1) guard = candidate;
    }
    assertThat(guard).as("빙하의 숨결을 쓰는 팔 보호구 구간").isNotNull();
    var parts = List.of(armor, guard);
    // 가진 빙하의 숨결은 두 부위가 지금 계획에서 쓰는 기대 수의 절반(일부만 덮는다).
    double armorUse = oracleMean(parts.subList(0, 1), prices, GLACIER);
    double guardUse = oracleMean(parts.subList(1, 2), prices, GLACIER);
    assertThat(armorUse).isPositive();
    long have = (long) Math.floor((armorUse + guardUse) / 2);
    var owned = Map.of(GLACIER, have);

    var outcome = service.ownedOptimal(parts, prices, owned);

    // 지금 계획의 참 비용 = 독립 계산(자르지 않은 합성곱, 팔 보호구 분포 포함)과 같다.
    double oracle = oracleTodayCost(parts, prices, owned, true);
    assertThat(outcome.todayCostGold())
        .isCloseTo(oracle, org.assertj.core.data.Offset.offset(1e-6));
    // 팔 보호구 분포를 빼고 세면 다른 값이다(두 번 세는 실수가 시험에 드러난다).
    assertThat(Math.abs(oracleTodayCost(parts, prices, owned, false) - oracle)).isGreaterThan(1);
    assertThat(outcome.costGold()).isLessThanOrEqualTo(outcome.todayCostGold() + 1e-6);
    // 팔 보호구는 지금 계획(시세로 푼 계획) 그대로다.
    assertThat(outcome.plans().get(1))
        .isEqualTo(
            RefiningPlan.optimal(
                VAMBRACE,
                options(guard.options().fromStage(), guard.options().toStage()),
                prices,
                OptimalStageCache.NONE));
  }

  @Test
  void 가진_숨결_책이_없으면_지금_계획_그대로다() {
    var prices = prices(1);
    var parts =
        List.of(
            part(RefiningRules.Grade.JEONYUL, RefiningRules.EquipmentType.WEAPON, 15, 18),
            part(RefiningRules.Grade.JEONYUL, RefiningRules.EquipmentType.ARMOR, 15, 18));
    var outcome = service.ownedOptimal(parts, prices, Map.of());
    assertThat(outcome.changed()).isFalse();
    assertThat(outcome.costGold()).isEqualTo(outcome.todayCostGold());
    for (int i = 0; i < parts.size(); i++) {
      var p = parts.get(i);
      assertThat(outcome.plans().get(i))
          .isEqualTo(
              RefiningPlan.optimal(
                  RULES.track(p.grade(), p.equipmentType()),
                  p.grade(),
                  p.options(),
                  null,
                  prices,
                  OptimalStageCache.NONE));
    }
  }

  @Test
  void 고른_계획은_지금_계획보다_비싸지_않고_가진_숨결이_많으면_계획을_바꾼다() {
    int changed = 0;
    for (double scale : new double[] {1, 0.3})
      for (var grade : RefiningRules.Grade.values())
        for (int[] range : new int[][] {{11, 14}, {15, 18}}) {
          var prices = prices(scale);
          var parts = new ArrayList<RefiningPlanService.OwnedPart>();
          parts.add(part(grade, RefiningRules.EquipmentType.WEAPON, range[0], range[1]));
          for (int i = 0; i < 2; i++)
            parts.add(part(grade, RefiningRules.EquipmentType.ARMOR, range[0], range[1]));
          for (long breaths : new long[] {5, 200, 3000}) {
            var owned = new LinkedHashMap<String, Long>();
            owned.put(GLACIER, breaths);
            owned.put(LAVA, breaths / 3);
            for (var stage : RULES.track(grade, RefiningRules.EquipmentType.ARMOR).stages())
              if (stage.book() != null) owned.put(stage.book().name(), 4L);
            var outcome = service.ownedOptimal(parts, prices, owned);
            assertThat(outcome.costGold())
                .as("%s %s 숨결 %d 시세×%s", grade, List.of(range[0], range[1]), breaths, scale)
                .isLessThanOrEqualTo(outcome.todayCostGold() + 1e-6);
            if (outcome.changed()) {
              changed++;
              assertThat(outcome.costGold()).isLessThan(outcome.todayCostGold());
            }
            // 단계 기대 비용은 시세 기준이다(그림자 값으로 푼 숨결·책 값을 시세로 다시 맞춤): 가진 것을 빼지 않은 값이라 고른 계획 비용 이상.
            double market = 0;
            double rebuilt = 0;
            double tolerance = 1;
            for (var plan : outcome.plans()) {
              for (var stage : plan.stages()) market += stage.expectedCostGold();
              // 독립: 단계 재련 골드 + 기대 재료(숨결·책 포함, 소수 둘째 자리) × 시세.
              for (var stage : plan.plan().stages()) {
                rebuilt += stage.expectedGold().doubleValue();
                for (var quantity : stage.expectedMaterials()) {
                  double price = prices.get(quantity.name()).doubleValue();
                  rebuilt += quantity.amount().doubleValue() * price;
                  tolerance += 0.005 * price;
                }
              }
            }
            assertThat(market).isCloseTo(rebuilt, org.assertj.core.data.Offset.offset(tolerance));
            assertThat(market).isGreaterThanOrEqualTo(outcome.costGold() - 1e-6);
          }
        }
    assertThat(changed).isPositive();
  }

  @Test
  void 시간_한도를_넘기면_그때까지_가장_싼_계획을_주고_일찍_멈췄다고_알린다() {
    var prices = prices(1);
    var parts = List.of(part(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR, 15, 18));
    var search =
        List.of(
            new OwnedPlanSearch.Part(
                (shadow, cache) ->
                    RefiningPlan.optimal(
                        RULES.track(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR),
                        RefiningRules.Grade.UPHWA,
                        parts.getFirst().options(),
                        null,
                        shadow,
                        cache),
                uses(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR, 15, 18),
                true));
    long[] clock = {0};
    // 읽을 때마다 1초씩 간다: 지금 계획만 세고 멈춘다.
    var outcome =
        OwnedPlanSearch.search(
            search,
            prices,
            Map.of(GLACIER, 3000L),
            OptimalStageCache.NONE,
            () -> clock[0] += 1_000_000_000L,
            500_000_000L);
    assertThat(outcome.cutShort()).isTrue();
    assertThat(outcome.changed()).isFalse();
    assertThat(outcome.evaluations()).isEqualTo(1);
    var free =
        OwnedPlanSearch.search(
            search, prices, Map.of(GLACIER, 3000L), OptimalStageCache.NONE, () -> 0, 500_000_000L);
    assertThat(free.cutShort()).isFalse();
    assertThat(free.evaluations()).isGreaterThan(1);
  }

  @Test
  void 그림자_값_풀이도_시간_한도를_넘기면_더_풀지_않는다() {
    var prices = prices(1);
    int[] computes = {0};
    var search = List.of(armorPart(15, 18, computes));
    int stages = 3;
    // 처음 두 번(시작, 첫 후보 앞 확인)은 0, 그 뒤로는 한도를 넘긴 시각: 첫 후보의 단계 풀이는 하나도 하지 않는다.
    int[] reads = {0};
    var outcome =
        OwnedPlanSearch.search(
            search,
            prices,
            Map.of(GLACIER, 3000L),
            OptimalStageCache.NONE,
            () -> reads[0]++ < 2 ? 0 : 1_000_000_000L,
            500_000_000L);
    assertThat(outcome.cutShort()).isTrue();
    assertThat(outcome.changed()).isFalse();
    assertThat(computes[0]).as("지금 계획 단계 풀이만").isEqualTo(stages);
  }

  @Test
  void 시세_풀이는_공유_캐시를_쓰고_그림자_값_풀이는_공유_캐시에_넣지_않는다() {
    // 값 형식이 섞인 시세(정수·소수): 공유 캐시 키는 /plans가 넘기는 값 그대로 만든다.
    var prices = prices(1);
    var shared = new LinkedHashMap<String, RefiningOptimal.Result>();
    OptimalStageCache sharedCache =
        (key, compute) -> Optional.ofNullable(shared.computeIfAbsent(key, k -> compute.get()));
    var owned = Map.of(GLACIER, 3000L);
    int[] guardSolves = {0};
    var search =
        List.of(
            armorPart(15, 18, new int[1]),
            new OwnedPlanSearch.Part(
                (shadow, cache) -> {
                  guardSolves[0]++;
                  return RefiningPlan.optimal(VAMBRACE, options(15, 20), shadow, cache);
                },
                guardUses(15, 20, prices),
                false));
    var outcome = OwnedPlanSearch.search(search, prices, owned, sharedCache, () -> 0, 500_000_000L);
    assertThat(outcome.evaluations()).as("그림자 값 풀이가 있었다").isGreaterThan(1);
    // 공유 캐시에는 /plans OPTIMAL이 시세로 푸는 단계 키만 들어간다(지금 계획·팔 보호구).
    var marketKeys = new java.util.HashSet<String>();
    OptimalStageCache keys =
        (key, compute) -> {
          marketKeys.add(key);
          return Optional.ofNullable(compute.get());
        };
    RefiningPlan.optimal(
        RULES.track(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR),
        RefiningRules.Grade.UPHWA,
        options(15, 18),
        null,
        prices,
        keys);
    RefiningPlan.optimal(VAMBRACE, options(15, 20), prices, keys);
    assertThat(shared.keySet()).containsExactlyInAnyOrderElementsOf(marketKeys);
    // 팔 보호구는 λ와 상관없어 요청마다 한 번만 푼다.
    assertThat(guardSolves[0]).isEqualTo(1);
    // 공유 캐시가 차 있으면 지금 계획 단계는 다시 풀지 않는다.
    int[] computes = {0};
    var warm =
        OwnedPlanSearch.search(
            List.of(armorPart(15, 18, computes), search.get(1)),
            prices,
            owned,
            sharedCache,
            () -> 0,
            500_000_000L);
    assertThat(warm.costGold()).isEqualTo(outcome.costGold());
    int lambdaOnly = computes[0];
    computes[0] = 0;
    OwnedPlanSearch.search(
        List.of(armorPart(15, 18, computes), search.get(1)),
        prices,
        owned,
        OptimalStageCache.NONE,
        () -> 0,
        500_000_000L);
    assertThat(computes[0]).as("차가운 요청은 지금 계획 3단계를 더 푼다").isEqualTo(lambdaOnly + 3);
  }

  /** 업화 방어구 부위. computes에 단계 풀이 수를 센다. */
  private static OwnedPlanSearch.Part armorPart(int from, int to, int[] computes) {
    var track = RULES.track(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR);
    return new OwnedPlanSearch.Part(
        (shadow, cache) ->
            RefiningPlan.optimal(
                track,
                RefiningRules.Grade.UPHWA,
                options(from, to),
                null,
                shadow,
                (key, compute) ->
                    cache.get(
                        key,
                        () -> {
                          computes[0]++;
                          return compute.get();
                        })),
        uses(RefiningRules.Grade.UPHWA, RefiningRules.EquipmentType.ARMOR, from, to),
        true);
  }

  private static List<OwnedPlanSearch.StageUse> guardUses(
      int from, int to, Map<String, ? extends Number> prices) {
    var out = new ArrayList<OwnedPlanSearch.StageUse>();
    for (int t = from + 1; t <= to; t++)
      out.add(OwnedPlanSearch.StageUse.of(VAMBRACE.stage(t), prices));
    return out;
  }

  @Test
  void 팔_보호구_숨결은_풀이와_같이_싼_것부터_나눈다() {
    for (double lava : new double[] {300, 600})
      for (var stage : VAMBRACE.stages()) {
        var prices = prices(1);
        prices.put(LAVA, lava);
        var result = RefiningOptimal.calculate(stage, prices, 0, 0);
        if (result == null || stage.breaths().isEmpty()) continue;
        var use = OwnedPlanSearch.StageUse.of(stage, prices);
        var dearer =
            stage.breaths().stream()
                .max(Comparator.comparingDouble(b -> prices.get(b.name()).doubleValue()))
                .orElseThrow()
                .name();
        double reach = 1;
        double total = 0;
        double second = 0;
        for (var step : result.steps()) {
          int sum = 0;
          for (var name : use.names()) sum += use.count(name, step);
          assertThat(sum).isEqualTo(step.breaths());
          total += reach * sum;
          second += reach * use.count(dearer, step);
          reach *= 1 - step.success();
        }
        assertThat(total)
            .isCloseTo(result.expectedBreaths(), org.assertj.core.data.Offset.offset(1e-9));
        assertThat(second)
            .as("%d단계 용암 %s", stage.targetStage(), lava)
            .isCloseTo(result.expectedSecondBreaths(), org.assertj.core.data.Offset.offset(1e-9));
      }
  }

  // ---- 독립 계산(자르지 않은 합성곱) ----

  private static double oracleTodayCost(
      List<RefiningPlanService.OwnedPart> parts,
      Map<String, Number> prices,
      Map<String, Long> owned,
      boolean withGuard) {
    double base = 0;
    var dists = new HashMap<String, List<double[]>>();
    var means = new HashMap<String, Double>();
    for (var part : parts)
      for (int t = part.options().fromStage() + 1; t <= part.options().toStage(); t++) {
        var stage = oracleStage(part, t, prices);
        base += stage.result().expectedGold();
        boolean guard = part.equipmentType() == RefiningRules.EquipmentType.ARM_GUARD;
        for (var entry : stage.counts().entrySet()) {
          var d = oracleDistribution(stage.result(), entry.getValue());
          double mean = 0;
          for (int x = 0; x < d.length; x++) mean += x * d[x];
          base -= prices.get(entry.getKey()).doubleValue() * mean;
          if (guard && !withGuard) {
            // 팔 보호구를 빼고 세면(잘못된 방법): 그 숨결은 가진 것과 상관없이 시세로 산다.
            base += prices.get(entry.getKey()).doubleValue() * mean;
            continue;
          }
          dists.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).add(d);
          means.merge(entry.getKey(), mean, Double::sum);
        }
      }
    double cost = base;
    for (var entry : dists.entrySet()) {
      double[] sum = {1};
      for (var d : entry.getValue()) sum = fullConvolve(sum, d);
      long have = owned.getOrDefault(entry.getKey(), 0L);
      double shortfall = 0;
      for (int x = 0; x < sum.length; x++) shortfall += Math.max(0, x - have) * sum[x];
      cost += prices.get(entry.getKey()).doubleValue() * shortfall;
    }
    return cost;
  }

  private static double oracleMean(
      List<RefiningPlanService.OwnedPart> parts, Map<String, Number> prices, String name) {
    double mean = 0;
    for (var part : parts)
      for (int t = part.options().fromStage() + 1; t <= part.options().toStage(); t++) {
        var stage = oracleStage(part, t, prices);
        var counts = stage.counts().get(name);
        if (counts == null) continue;
        var d = oracleDistribution(stage.result(), counts);
        for (int x = 0; x < d.length; x++) mean += x * d[x];
      }
    return mean;
  }

  /** 단계 풀이와 회차마다 이름별 쓰는 수(팔 보호구는 싼 숨결부터 최대 개수까지). */
  private record OracleStage(RefiningOptimal.Result result, Map<String, int[]> counts) {}

  private static OracleStage oracleStage(
      RefiningPlanService.OwnedPart part, int target, Map<String, Number> prices) {
    var counts = new LinkedHashMap<String, int[]>();
    if (part.equipmentType() == RefiningRules.EquipmentType.ARM_GUARD) {
      var stage = VAMBRACE.stage(target);
      var result =
          RefiningOptimal.calculate(
              stage,
              prices,
              target == part.options().fromStage() + 1 ? part.options().startFailedAttempts() : 0,
              0);
      var order =
          stage.breaths().stream()
              .sorted(Comparator.comparingDouble(b -> prices.get(b.name()).doubleValue()))
              .toList();
      for (var breath : order) counts.put(breath.name(), new int[result.steps().size()]);
      for (int i = 0; i < result.steps().size(); i++) {
        int left = result.steps().get(i).breaths();
        for (var breath : order) {
          int used = Math.min(left, breath.maxCount());
          counts.get(breath.name())[i] = used;
          left -= used;
        }
      }
      return new OracleStage(result, counts);
    }
    var rule = RULES.track(part.grade(), part.equipmentType()).stage(target);
    boolean book = part.options().useBook() && rule.book() != null;
    var result = RefiningOptimal.calculate(rule, 1, prices, true, book, 0, 0);
    var breaths = new int[result.steps().size()];
    var books = new int[result.steps().size()];
    for (int i = 0; i < breaths.length; i++) {
      breaths[i] = result.steps().get(i).breaths();
      books[i] = result.steps().get(i).book() ? 1 : 0;
    }
    counts.put(rule.breath().name(), breaths);
    if (book) counts.put(rule.book().name(), books);
    return new OracleStage(result, counts);
  }

  private static double[] oracleDistribution(RefiningOptimal.Result result, int[] counts) {
    var points = new LinkedHashMap<Integer, Double>();
    double alive = 1;
    int used = 0;
    for (int i = 0; i < counts.length; i++) {
      used += counts[i];
      double p = result.steps().get(i).success();
      points.merge(used, alive * p, Double::sum);
      alive *= 1 - p;
    }
    points.merge(used, alive, Double::sum);
    var out = new double[used + 1];
    points.forEach((x, p) -> out[x] += p);
    return out;
  }

  private static double[] fullConvolve(double[] a, double[] b) {
    var out = new double[a.length + b.length - 1];
    for (int i = 0; i < a.length; i++) for (int j = 0; j < b.length; j++) out[i + j] += a[i] * b[j];
    return out;
  }

  // ---- 입력 ----

  private static RefiningPlan.Options options(int from, int to) {
    return new RefiningPlan.Options(from, to, true, true, false, 0, 0, false, true);
  }

  private static RefiningPlanService.OwnedPart part(
      RefiningRules.Grade grade, RefiningRules.EquipmentType type, int from, int to) {
    return new RefiningPlanService.OwnedPart(grade, type, options(from, to));
  }

  private static List<OwnedPlanSearch.StageUse> uses(
      RefiningRules.Grade grade, RefiningRules.EquipmentType type, int from, int to) {
    var out = new ArrayList<OwnedPlanSearch.StageUse>();
    for (int t = from + 1; t <= to; t++)
      out.add(OwnedPlanSearch.StageUse.of(RULES.track(grade, type).stage(t), true));
    return out;
  }

  private static Map<String, Number> prices(double scale) {
    var prices = new HashMap<String, Number>();
    prices.put("운명의 수호석", 0.32);
    prices.put("운명의 파괴석", 1.0);
    prices.put("운명의 돌파석", 5);
    prices.put("아비도스 융화 재료", 197);
    prices.put("상급 아비도스 융화 재료", 268);
    prices.put("운명의 수호석 결정", 1.77);
    prices.put("운명의 파괴석 결정", 8.92);
    prices.put("위대한 운명의 돌파석", 18);
    prices.put(RefiningPlan.SHARD, 0.091);
    prices.put(GLACIER, 430 * scale);
    prices.put(LAVA, 476 * scale);
    for (var track : RULES.tracks())
      for (var stage : track.stages())
        if (stage.book() != null) prices.put(stage.book().name(), 20_000 * scale);
    return prices;
  }

  private static <T> T read(String path, Class<T> type) {
    try (var input = RefiningOwnedPlanTest.class.getResourceAsStream(path)) {
      return JsonMapper.builder().build().readValue(input, type);
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }
}
