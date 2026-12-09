package com.loakraken.refining.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * 가진 숨결·책을 반영한 회차별 최적 계획(#799). 가진 숨결·책은 여러 부위가 함께 쓰므로, 숨결·책마다 그림자 값 λ(0 ~ 시세)를 두고 그 값으로 다시 푼 계획을
 * 후보로 삼는다. 후보는 모두 참 기대 비용으로 비교한다:
 *
 * <p>참 기대 비용 = Σ 단계 기대 골드(숨결·책 뺀 재련 골드·재료·파편) + Σ 숨결·책 시세 × E[max(0, 쓰는 수 − 가진 수)]
 *
 * <p>쓰는 수는 계획마다 정확한 분포다(단계마다 실패 경로를 따라 멈추는 회차마다 한 점). 부위·단계 분포를 가진 수에서 자른 묶음(≥가진 수 한 칸)으로 합성곱해
 * E[max(0, X − k)] = E[X] − k + Σ_{x<k}(k − x)·P(X = x)로 정확히 구한다. 지금 계획(λ = 시세)도 후보라 결과는 지금 계획보다
 * 비싸지 않다.
 *
 * <p>빠르게: 기대 수로 센 비용(Σ 시세 × max(0, E[X] − k))은 참 비용보다 크지 않으므로(옌센), 그 값이 지금까지 가장 싼 참 비용보다 작을 때만
 * 합성곱한다. 같은 계획(경로가 같음)은 한 번만 센다. 두 번째 바퀴는 첫 바퀴에서 바뀐 것이 있을 때만 돈다. 시간 한도를 넘기면 그때까지 가장 싼 계획을 주고
 * cutShort를 켠다.
 *
 * <p>searched가 아닌 부위(팔 보호구)는 지금 계획(시세로 푼 계획) 그대로지만, 같은 숨결을 쓰므로 그 분포도 합성곱에 넣는다(가진 숨결을 두 번 세지 않게).
 */
public final class OwnedPlanSearch {
  /** 숨결·책 하나의 λ를 반으로 나누는 횟수. */
  static final int ITERATIONS = 6;

  /** 숨결·책을 차례로 한 번씩 도는 바퀴 수(앞 바퀴에서 바뀐 것이 없으면 멈춘다). */
  static final int PASSES = 2;

  private OwnedPlanSearch() {}

  /** 시세로 한 부위의 회차별 최적 계획을 푼다. 단계 풀이는 cache로만 한다(요청 안에서 같은 풀이를 다시 쓰게). 값이 모자라면 null. */
  @FunctionalInterface
  public interface Solver {
    RefiningPlan.Optimal solve(Map<String, ? extends Number> prices, OptimalStageCache cache);
  }

  /** 단계 하나에서 회차 선택이 쓰는 숨결·책 개수(이름별). names는 그 단계가 쓸 수 있는 숨결·책 이름. */
  public interface StageUse {
    List<String> names();

    int count(String name, RefiningOptimal.Step step);

    /** 무기·방어구 단계: 숨결 하나와 쓸 수 있으면 책 하나. */
    static StageUse of(RefiningRules.Stage rule, boolean bookAllowed) {
      var names = new ArrayList<String>();
      String breath = rule.breath() == null ? null : rule.breath().name();
      String book = bookAllowed && rule.book() != null ? rule.book().name() : null;
      if (breath != null) names.add(breath);
      if (book != null) names.add(book);
      var copy = List.copyOf(names);
      return new StageUse() {
        @Override
        public List<String> names() {
          return copy;
        }

        @Override
        public int count(String name, RefiningOptimal.Step step) {
          if (name.equals(breath)) return step.breaths();
          if (name.equals(book)) return step.book() ? 1 : 0;
          return 0;
        }
      };
    }

    /** 팔 보호구 단계: 숨결 두 가지를 풀이와 같이 싼 것부터 채운다(prices는 그 단계를 푼 시세). */
    static StageUse of(VambraceRules.Stage rule, Map<String, ? extends Number> prices) {
      var names = rule.breaths().stream().map(VambraceRules.Breath::name).toList();
      return new StageUse() {
        @Override
        public List<String> names() {
          return names;
        }

        @Override
        public int count(String name, RefiningOptimal.Step step) {
          return RefiningOptimal.vambraceBreaths(rule, prices, step.breaths())
              .getOrDefault(name, 0);
        }
      };
    }
  }

  /** 부위 하나. searched면 λ로 다시 풀고, 아니면 시세로 푼 지금 계획 그대로 둔다(분포는 함께 센다). */
  public record Part(Solver solver, List<StageUse> stages, boolean searched) {
    public Part {
      stages = List.copyOf(stages);
    }
  }

  /**
   * plans: 부위별 고른 계획(요청 순서, 단계 기대 비용은 시세 기준으로 다시 맞춤). costGold·todayCostGold: 고른 계획·지금 계획의 참 기대 비용.
   * changed: 고른 계획이 지금 계획과 다름. cutShort: 시간 한도로 찾기를 멈춤.
   */
  public record Outcome(
      List<RefiningPlan.Optimal> plans,
      double costGold,
      double todayCostGold,
      boolean changed,
      boolean cutShort,
      int evaluations) {
    public Outcome {
      plans = List.copyOf(plans);
    }
  }

  /**
   * market: 시세(1개 값). owned: 가진 수(숨결·책 이름, 0보다 큰 것만 찾는다). 값이 모자라 지금 계획을 못 풀면 null. budgetNanos를 넘기면
   * 그때까지 가장 싼 계획.
   */
  public static Outcome search(
      List<Part> parts,
      Map<String, ? extends Number> market,
      Map<String, Long> owned,
      LongSupplier nanoTime,
      long budgetNanos) {
    long start = nanoTime.getAsLong();
    var prices = new HashMap<String, Double>();
    market.forEach(
        (name, value) -> {
          if (value != null) prices.put(name, value.doubleValue());
        });
    var memo = new HashMap<String, RefiningOptimal.Result>();
    var trueMemo = new HashMap<String, Double>();
    var today = evaluate(parts, prices, Map.of(), owned, memo);
    if (today == null) return null;
    double todayCost = trueCost(today, prices, owned, trueMemo);
    var names = new ArrayList<String>();
    for (var part : parts)
      if (part.searched())
        for (var stage : part.stages())
          for (var name : stage.names())
            if (owned.getOrDefault(name, 0L) > 0
                && prices.get(name) != null
                && !names.contains(name)) names.add(name);
    var best = today;
    double bestCost = todayCost;
    int evaluations = 1;
    boolean cutShort = false;
    var lambda = new HashMap<String, Double>();
    search:
    for (int pass = 0; pass < PASSES; pass++) {
      var before = best;
      for (var name : names) {
        double lo = 0;
        double hi = prices.get(name);
        for (int it = 0; it < ITERATIONS; it++) {
          if (nanoTime.getAsLong() - start > budgetNanos) {
            cutShort = true;
            break search;
          }
          double mid = (lo + hi) / 2;
          lambda.put(name, mid);
          var candidate = evaluate(parts, prices, lambda, owned, memo);
          evaluations++;
          if (candidate == null) break search;
          if (candidate.naive() < bestCost - 1e-9) {
            double cost = trueCost(candidate, prices, owned, trueMemo);
            if (cost < bestCost - 1e-9) {
              best = candidate;
              bestCost = cost;
            }
          }
          // 기대 수가 가진 수를 넘으면 λ를 올려(덜 쓰게), 아니면 내린다.
          if (candidate.means().getOrDefault(name, 0.0) > owned.get(name)) lo = mid;
          else hi = mid;
        }
        lambda.clear();
        lambda.putAll(best.lambda());
      }
      if (best == before) break;
    }
    return new Outcome(
        best.repriced(),
        bestCost,
        todayCost,
        !best.signature().equals(today.signature()),
        cutShort,
        evaluations);
  }

  /** 후보 하나: 부위별 계획, 숨결·책 뺀 기대 골드, 이름별 쓰는 수 분포·기대 수, 경로(같은 계획 찾기), 기대 수로 센 비용(참 비용 이하). */
  private record Candidate(
      List<RefiningPlan.Optimal> plans,
      List<List<Double>> reprice,
      Map<String, Double> lambda,
      double base,
      Map<String, List<double[]>> distributions,
      Map<String, Double> means,
      String signature,
      double naive) {
    /** 단계 기대 비용을 시세 기준으로(λ로 푼 숨결·책 값을 시세로 바꿔) 다시 맞춘 계획. */
    List<RefiningPlan.Optimal> repriced() {
      var out = new ArrayList<RefiningPlan.Optimal>();
      for (int p = 0; p < plans.size(); p++) {
        var plan = plans.get(p);
        var delta = reprice.get(p);
        var stages = new ArrayList<RefiningPlan.OptimalStage>();
        for (int s = 0; s < plan.stages().size(); s++) {
          var stage = plan.stages().get(s);
          stages.add(
              delta.get(s) == 0
                  ? stage
                  : new RefiningPlan.OptimalStage(
                      stage.breathPath(),
                      stage.expectedBreaths(),
                      stage.expectedBooks(),
                      stage.expectedCostGold() + delta.get(s)));
        }
        out.add(new RefiningPlan.Optimal(plan.plan(), stages));
      }
      return out;
    }
  }

  private static Candidate evaluate(
      List<Part> parts,
      Map<String, Double> market,
      Map<String, Double> lambda,
      Map<String, Long> owned,
      Map<String, RefiningOptimal.Result> memo) {
    var shadow = new HashMap<>(market);
    shadow.putAll(lambda);
    var plans = new ArrayList<RefiningPlan.Optimal>();
    var reprice = new ArrayList<List<Double>>();
    var distributions = new LinkedHashMap<String, List<double[]>>();
    var means = new LinkedHashMap<String, Double>();
    var signature = new StringBuilder();
    double base = 0;
    for (var part : parts) {
      var used = part.searched() ? shadow : market;
      var recorded = new ArrayList<RefiningOptimal.Result>();
      OptimalStageCache cache =
          (key, compute) -> {
            var result = memo.get(key);
            if (result == null) {
              result = compute.get();
              if (result != null) memo.put(key, result);
            }
            if (result != null) recorded.add(result);
            return Optional.ofNullable(result);
          };
      var plan = part.solver().solve(used, cache);
      if (plan == null || recorded.size() != part.stages().size()) return null;
      plans.add(plan);
      var deltas = new ArrayList<Double>();
      for (int s = 0; s < recorded.size(); s++) {
        var result = recorded.get(s);
        var use = part.stages().get(s);
        base += result.expectedGold();
        double delta = 0;
        for (var name : use.names()) {
          var price = used.get(name);
          if (price == null) continue;
          var distribution = distribution(result, use, name);
          double mean = mean(distribution);
          base -= price * mean;
          delta += (market.get(name) - price) * mean;
          distributions.computeIfAbsent(name, key -> new ArrayList<>()).add(distribution);
          means.merge(name, mean, Double::sum);
        }
        deltas.add(delta);
        signature.append(result.path()).append('|');
      }
      reprice.add(deltas);
      signature.append('#');
    }
    double naive = base;
    for (var entry : means.entrySet())
      naive +=
          market.get(entry.getKey())
              * Math.max(0, entry.getValue() - owned.getOrDefault(entry.getKey(), 0L));
    return new Candidate(
        plans,
        reprice,
        new HashMap<>(lambda),
        base,
        distributions,
        means,
        signature.toString(),
        naive);
  }

  /** 한 단계에서 이름 하나를 쓰는 수의 분포(실패 경로에서 멈추는 회차마다 한 점, 기운 100% 확정 회차는 쓰지 않음). */
  static double[] distribution(RefiningOptimal.Result result, StageUse use, String name) {
    var reach = new ArrayList<double[]>();
    int cumulative = 0;
    double alive = 1;
    for (var step : result.steps()) {
      cumulative += use.count(name, step);
      double p = step.success();
      reach.add(new double[] {alive * p, cumulative});
      alive *= 1 - p;
    }
    reach.add(new double[] {alive, cumulative});
    var out = new double[cumulative + 1];
    for (var point : reach) out[(int) point[1]] += point[0];
    return out;
  }

  static double mean(double[] distribution) {
    double sum = 0;
    for (int i = 0; i < distribution.length; i++) sum += i * distribution[i];
    return sum;
  }

  /** 참 기대 비용: 숨결·책마다 시세 × E[max(0, X − 가진 수)]를 정확히 더한다(같은 경로면 한 번만 센다). */
  private static double trueCost(
      Candidate candidate,
      Map<String, Double> market,
      Map<String, Long> owned,
      Map<String, Double> trueMemo) {
    var hit = trueMemo.get(candidate.signature());
    if (hit != null) return hit;
    double cost = candidate.base();
    for (var entry : candidate.distributions().entrySet()) {
      var name = entry.getKey();
      double mean = candidate.means().get(name);
      double price = market.get(name);
      long have = owned.getOrDefault(name, 0L);
      cost += price * shortfall(entry.getValue(), mean, have);
    }
    trueMemo.put(candidate.signature(), cost);
    return cost;
  }

  /**
   * E[max(0, X − have)], X = 분포들의 합(서로 독립). have까지 자른 합성곱(have 이상은 한 칸)으로 정확히: E[X] − have +
   * Σ_{x<have}(have − x)·P(X = x). have가 X의 최댓값 이상이면 0.
   */
  static double shortfall(List<double[]> distributions, double mean, long have) {
    if (have <= 0) return mean;
    long max = 0;
    for (var distribution : distributions) max += distribution.length - 1;
    if (have >= max) return 0;
    int cap = (int) have;
    double[] sum = {1};
    for (var distribution : distributions) sum = convolve(sum, distribution, cap);
    double below = 0;
    for (int x = 0; x < cap && x < sum.length; x++) below += (cap - x) * sum[x];
    return Math.max(0, mean - cap + below);
  }

  /** a·b 합성곱, cap 이상은 cap 한 칸에 모은다. */
  static double[] convolve(double[] a, double[] b, int cap) {
    var out = new double[Math.min(cap, a.length - 1 + b.length - 1) + 1];
    for (int i = 0; i < a.length; i++) {
      if (a[i] == 0) continue;
      for (int j = 0; j < b.length; j++) {
        if (b[j] == 0) continue;
        out[Math.min(cap, i + j)] += a[i] * b[j];
      }
    }
    return out;
  }
}
