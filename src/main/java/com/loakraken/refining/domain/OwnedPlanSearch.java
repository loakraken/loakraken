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
 * <p>searched가 아닌 부위(팔 보호구)는 지금 계획(시세로 푼 계획) 그대로지만, 같은 숨결을 쓰므로 그 분포도 합성곱에 넣는다(가진 숨결을 두 번 세지 않게). 그
 * 부위는 λ와 상관없으므로 요청마다 한 번만 풀고, 이름별 분포를 가진 수에서 자른 묶음 하나로 미리 합성곱해 모든 후보에 다시 쓴다.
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
   * market: 시세(1개 값). owned: 가진 수(숨결·책 이름, 0보다 큰 것만 찾는다). shared: 시세로 푸는 단계 풀이(지금 계획·팔 보호구)를 읽고 넣는
   * 공유 캐시(/plans와 같은 키, 값은 market 그대로 넘겨 같은 키가 되게). 그림자 값 풀이는 요청 안에만 둔다. 값이 모자라 지금 계획을 못 풀면 null.
   * budgetNanos를 넘기면 그때까지 가장 싼 계획(그림자 값 풀이도 한도를 넘기면 더 풀지 않는다).
   */
  public static Outcome search(
      List<Part> parts,
      Map<String, ? extends Number> market,
      Map<String, Long> owned,
      OptimalStageCache shared,
      LongSupplier nanoTime,
      long budgetNanos) {
    long start = nanoTime.getAsLong();
    var prices = new HashMap<String, Double>();
    var solveMarket = new HashMap<String, Number>();
    market.forEach(
        (name, value) -> {
          if (value != null) {
            prices.put(name, value.doubleValue());
            solveMarket.put(name, value);
          }
        });
    var memo = new HashMap<String, RefiningOptimal.Result>();
    var trueMemo = new HashMap<String, Double>();
    boolean[] late = {false};
    OptimalStageCache marketStages =
        (key, compute) -> {
          var result = memo.get(key);
          if (result == null) {
            // 시세 풀이는 /plans와 같은 키: 공유 캐시를 읽고, 없으면 풀어 넣는다(이 요청이 자리를 잡고 있으니 compute를 바로 부른다).
            result = shared.get(key, compute).orElse(null);
            if (result != null) memo.put(key, result);
          }
          return Optional.ofNullable(result);
        };
    OptimalStageCache shadowStages =
        (key, compute) -> {
          var result = memo.get(key);
          if (result == null) {
            // 그림자 값 풀이는 공유 캐시에 넣지 않는다. 한도를 넘겼으면 더 풀지 않는다(후보 하나가 자리를 오래 잡지 않게).
            if (budgetNanos < nanoTime.getAsLong() - start) {
              late[0] = true;
              return Optional.empty();
            }
            result = compute.get();
            if (result != null) memo.put(key, result);
          }
          return Optional.ofNullable(result);
        };
    var fixed = new ArrayList<PartEval>();
    for (var part : parts) {
      if (part.searched()) {
        fixed.add(null);
        continue;
      }
      var eval = fixed(part, solveMarket, prices, owned, marketStages);
      if (eval == null) return null;
      fixed.add(eval);
    }
    var today = evaluate(parts, fixed, solveMarket, prices, Map.of(), owned, marketStages);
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
          var candidate = evaluate(parts, fixed, solveMarket, prices, lambda, owned, shadowStages);
          evaluations++;
          if (candidate == null) {
            cutShort = late[0];
            break search;
          }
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

  /** 부위 하나를 푼 결과: 계획, 단계별 시세 보정, 숨결·책 뺀 기대 골드, 이름별 쓰는 수 분포·기대 수, 경로. */
  private record PartEval(
      RefiningPlan.Optimal plan,
      List<Double> deltas,
      double base,
      Map<String, List<double[]>> distributions,
      Map<String, Double> means,
      String signature) {}

  /**
   * searched가 아닌 부위: 시세로 한 번 풀고, 이름별 분포를 가진 수에서 자른 묶음 하나로 미리 합성곱한다(≥가진 수는 한 칸, shortfall과 같은 자르기라
   * 정확하다). 가진 수가 없는 이름은 합성곱하지 않으므로 그대로 둔다.
   */
  private static PartEval fixed(
      Part part,
      Map<String, Number> solveMarket,
      Map<String, Double> market,
      Map<String, Long> owned,
      OptimalStageCache stages) {
    var eval = evaluatePart(part, solveMarket, market, stages);
    if (eval == null) return null;
    var folded = new LinkedHashMap<String, List<double[]>>();
    for (var entry : eval.distributions().entrySet()) {
      long have = owned.getOrDefault(entry.getKey(), 0L);
      if (have <= 0) {
        folded.put(entry.getKey(), entry.getValue());
        continue;
      }
      double[] sum = {1};
      for (var distribution : entry.getValue()) sum = convolve(sum, distribution, (int) have);
      folded.put(entry.getKey(), List.of(sum));
    }
    return new PartEval(
        eval.plan(), eval.deltas(), eval.base(), folded, eval.means(), eval.signature());
  }

  private static Candidate evaluate(
      List<Part> parts,
      List<PartEval> fixed,
      Map<String, Number> solveMarket,
      Map<String, Double> market,
      Map<String, Double> lambda,
      Map<String, Long> owned,
      OptimalStageCache stages) {
    // λ가 없는 이름은 시세 값을 그대로 둔다(같은 단계 풀이 키가 되게).
    var shadow = new HashMap<String, Number>(solveMarket);
    shadow.putAll(lambda);
    var plans = new ArrayList<RefiningPlan.Optimal>();
    var reprice = new ArrayList<List<Double>>();
    var distributions = new LinkedHashMap<String, List<double[]>>();
    var means = new LinkedHashMap<String, Double>();
    var signature = new StringBuilder();
    double base = 0;
    for (int p = 0; p < parts.size(); p++) {
      var part = parts.get(p);
      var eval = part.searched() ? evaluatePart(part, shadow, market, stages) : fixed.get(p);
      if (eval == null) return null;
      plans.add(eval.plan());
      reprice.add(eval.deltas());
      base += eval.base();
      for (var entry : eval.distributions().entrySet())
        distributions
            .computeIfAbsent(entry.getKey(), key -> new ArrayList<>())
            .addAll(entry.getValue());
      for (var entry : eval.means().entrySet())
        means.merge(entry.getKey(), entry.getValue(), Double::sum);
      signature.append(eval.signature());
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

  /** 부위 하나를 used 값으로 푼다(단계 풀이는 stages로). 값이 모자라거나 한도로 풀지 않았으면 null. */
  private static PartEval evaluatePart(
      Part part,
      Map<String, ? extends Number> used,
      Map<String, Double> market,
      OptimalStageCache stages) {
    var distributions = new LinkedHashMap<String, List<double[]>>();
    var means = new LinkedHashMap<String, Double>();
    var signature = new StringBuilder();
    double base = 0;
    var recorded = new ArrayList<RefiningOptimal.Result>();
    OptimalStageCache cache =
        (key, compute) -> {
          var result = stages.get(key, compute);
          result.ifPresent(recorded::add);
          return result;
        };
    var plan = part.solver().solve(used, cache);
    if (plan == null || recorded.size() != part.stages().size()) return null;
    var deltas = new ArrayList<Double>();
    for (int s = 0; s < recorded.size(); s++) {
      var result = recorded.get(s);
      var use = part.stages().get(s);
      base += result.expectedGold();
      double delta = 0;
      for (var name : use.names()) {
        var value = used.get(name);
        if (value == null) continue;
        double price = value.doubleValue();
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
    signature.append('#');
    return new PartEval(plan, deltas, base, distributions, means, signature.toString());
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
   * Σ_{x<have}(have − x)·P(X = x). have가 X의 최댓값보다 크면 0. 분포가 이미 have에서 잘려 있을 수 있으므로(팔 보호구 묶음) 길이로 센
   * 최댓값이 have와 같으면 0으로 끊지 않고 끝까지 센다(그때도 식은 정확하다).
   */
  static double shortfall(List<double[]> distributions, double mean, long have) {
    if (have <= 0) return mean;
    long max = 0;
    for (var distribution : distributions) max += distribution.length - 1;
    if (have > max) return 0;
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
