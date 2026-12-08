package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.ArkGridGemProcessing;
import com.loakraken.character.domain.ArkGridGemTables;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.ArkGridGemPriceSource;
import com.loakraken.specup.domain.SpecUpCost;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * 코어 포인트를 젬 교체로 맞추는 기대 비용(PM 총괄 12-01, 계획 '코어 줄 비용 (젬 교체)'). 젬 교체 순위(M49, {@link
 * GemRankingService})와 같은 끝 분포·같은 비용 식을 쓴다.
 *
 * <ul>
 *   <li>그 코어의 장착 젬 하나를 새 젬(그 계열의 세 종류, 영웅·희귀)으로 바꾼다. 새 젬을 '네 옵션 포인트 합 ≥ T면 완료'로 가공한 끝에서, 바꾼 뒤 코어
 *       포인트(의지력 효율에 따라 켜지는 뒤 젬 포함, 시뮬레이터와 같은 값) ≥ 목표 ∧ 의지력이 맞으면 성공. 효과 옵션은 보지 않는다.
 *   <li>T는 성공 확률이 가장 큰 것(젬 순위와 같음). 기대 젬 수 = 1 ÷ 확률, 비용 = 기대 젬 수 × (젬 1개 시세 + 기대 가공 골드). 페온은 골드에 넣지
 *       않고 기대 페온 수(등급별 1회 페온 × 기대 젬 수)로 따로 준다. 초기화는 쓰지 않는다(초기화권 가격이 없음).
 *   <li>기대 전투력 변화율 = 성공한 끝에 대한 조건부 기대값(같은 가중, 같은 T). 바꾸는 젬의 옵션이 빠지고 새 두 옵션이 들어가는 것까지 시뮬레이터와 같은 G1으로
 *       센다(PM 총괄 12-01 계획 (a) 1단계). 그래서 지금보다 낮거나 음수일 수 있다.
 *   <li>젬·종류·등급 가운데 골드당 기대 이득이 가장 큰 교체(이득이 있는 교체가 없으면 덜 잃는 교체, 같으면 싼 것). 시세가 없거나 성공할 수 없거나 성공한 끝의
 *       전투력을 셀 수 없으면 그 목표는 값이 없다(비용 미확정 그대로).
 *   <li>딜러만(젬 순위와 같음). 서포터·계산하지 못하는 캐릭터는 빈 값.
 * </ul>
 *
 * 끝 분포는 '합 ≥ T' 정책이라 포인트만 노리는 가공보다 비용이 크거나 같다(위쪽 추정, 기준 문장에 적음).
 */
@Component
class GemSwapCorePointPricing implements CorePointPricing {
  private final CombatPowerSimulationService simulator;
  private final ArkGridGemPriceSource prices;
  private final ArkGridGemTables tables = ArkGridGemTables.load();
  private final ArkGridGemProcessing processing =
      new ArkGridGemProcessing(ArkGridGemProcessing.rules());

  GemSwapCorePointPricing(CombatPowerSimulationService simulator, ArkGridGemPriceSource prices) {
    this.simulator = simulator;
    this.prices = prices;
  }

  private record Unit(long price, Instant observedAt) {}

  private record Best(
      double gold,
      double pheon,
      double gain,
      Instant observedAt,
      int gemIndex,
      String type,
      String grade,
      CombatPowerSimulationService.GemSwapEvaluator evaluator,
      ArkGridGemProcessing.Table table) {
    /** 이 교체가 다른 교체보다 나은가: 이득이 있는 교체끼리는 골드당 이득이 큰 것, 이득이 없으면 덜 잃는 것, 같으면 싼 것(PM 총괄 12-01 (1)). */
    boolean betterThan(Best other) {
      if (other == null) return true;
      boolean mine = gain > 0;
      boolean theirs = other.gain > 0;
      if (mine != theirs) return mine;
      double a = mine ? gain / gold : gain;
      double b = mine ? other.gain / other.gold : other.gain;
      if (Math.abs(a - b) > 1e-12 * Math.max(1, Math.abs(b))) return a > b;
      return gold < other.gold;
    }
  }

  @Override
  public Map<Integer, Swap> swaps(
      CharacterResult snapshot, CharacterLoadout.GridSlot core, List<Integer> targetPoints) {
    return swaps(snapshot, core, targetPoints, null);
  }

  /**
   * 서포터(PM 총괄·계산 검증 12-04): 시뮬레이터 전투력이 없어 supportValuer(성공한 끝의 기대 Δ서포터 점수)로 고른다. 비용 쪽(성공 조건·표·기대 젬
   * 수·가공 골드·페온)은 딜러와 같다(역할과 상관없음). 끝의 가중도 딜러와 같고 열쇠만 서포터 젬 효과(아군 공격 강화·아군 피해 강화·낙인력)다. 고르기는 딜러 규칙과
   * 같이 골드당 기대 Δ가 큰 것(이득이 없으면 덜 잃는 것, 같으면 싼 것). supportValuer가 없거나 서포터가 아닌 다른 이유로 막힌 캐릭터는 빈 값.
   */
  @Override
  public Map<Integer, Swap> swaps(
      CharacterResult snapshot,
      CharacterLoadout.GridSlot core,
      List<Integer> targetPoints,
      SupportValuer supportValuer) {
    return swaps(snapshot, core, targetPoints, supportValuer, prices::cachedPrices);
  }

  @Override
  public Optional<List<ArkGridGemPriceService.Price>> gemPricesUnlessError() {
    return prices.cachedPricesUnlessError();
  }

  @Override
  public Optional<List<ArkGridGemPriceService.Price>> gemPricesUnlessError(
      com.loakraken.market.application.MarketSnapshotSource source) {
    return prices.cachedPricesUnlessError(source);
  }

  @Override
  public List<ArkGridGemPriceService.Price> gemPrices() {
    return prices.cachedPrices();
  }

  /** 젬 시세는 값을 매길 수 있는 코어에서만 gemPrices로 받는다(지금처럼 그 전에 끝나면 읽지 않음). */
  @Override
  public Map<Integer, Swap> swaps(
      CharacterResult snapshot,
      CharacterLoadout.GridSlot core,
      List<Integer> targetPoints,
      SupportValuer supportValuer,
      Supplier<List<ArkGridGemPriceService.Price>> gemPrices) {
    var result = new LinkedHashMap<Integer, Swap>();
    var roleReason = CombatPowerSimulationService.roleReason(snapshot);
    boolean support = roleReason != null && supportValuer != null;
    if (targetPoints.isEmpty()
        || core == null
        || core.index() == null
        || core.name() == null
        || core.gems() == null
        || (roleReason != null && !support)) return result;
    var series = core.name().strip();
    var types =
        series.startsWith("질서")
            ? GemRankingService.ORDER_TYPES
            : series.startsWith("혼돈") ? GemRankingService.CHAOS_TYPES : null;
    if (types == null) return result;
    var unitPrices = new HashMap<String, Unit>();
    for (var price : gemPrices.get())
      if (price.unitPrice() > 0)
        unitPrices.put(
            price.grade() + "|" + price.type(), new Unit(price.unitPrice(), price.observedAt()));
    if (unitPrices.isEmpty()) return result;
    var best = new HashMap<Integer, Best>();
    // 성공한 끝의 열쇠는 (젬, 종류)마다 한 번만 만든다(보안 v0.3.20 LOW): 등급·목표마다 다시 만들지 않는다. 가중·합은 그대로라 결과는 같다.
    var ends = new java.util.IdentityHashMap<CombatPowerSimulationService.GemSwapEvaluator, Ends>();
    for (var gem : core.gems()) {
      if (gem == null || gem.index() == null) continue;
      for (var type : types) {
        var evaluator = simulator.gemSwapEvaluator(snapshot, core.index(), gem.index(), type);
        if (evaluator == null || evaluator.reason() != null) continue;
        // 서포터는 전투력 변화를 쓰지 않는다(표 고르기는 성공 확률만 본다).
        var gains = support ? new double[625] : stateGains(evaluator);
        for (var grade : GemRankingService.Grade.values()) {
          var unit = unitPrices.get(grade.label + "|" + type);
          if (unit == null) continue;
          for (var target : targetPoints) {
            var chosen = bestTable(evaluator, gains, grade, target);
            if (chosen != null && support) {
              // 서포터의 이득 = 성공한 끝의 기대 Δ서포터 점수(끝마다 한 번만 잰다, supportValuer의 기억).
              var reached =
                  outcomes(
                      ends.computeIfAbsent(evaluator, e -> new Ends(e, true)),
                      chosen.table(),
                      target);
              var delta = reached == null ? null : supportValuer.expectedDelta(reached);
              chosen =
                  delta == null
                      ? null
                      : new Chosen(chosen.table(), chosen.p(), delta.doubleValue());
            }
            // 성공할 수 없거나 성공한 끝 가운데 전투력(서포터는 점수)을 셀 수 없는 곳이 있으면 이 교체는 쓰지 않는다(추측한 Δ를 내지 않음).
            if (chosen == null || Double.isNaN(chosen.gain())) continue;
            double gems = 1 / chosen.p();
            double gold = gems * (unit.price() + chosen.table().expectedGold());
            double pheon = gems * grade.pheon;
            var candidate =
                new Best(
                    gold,
                    pheon,
                    chosen.gain(),
                    unit.observedAt(),
                    gem.index(),
                    type,
                    grade.name(),
                    evaluator,
                    chosen.table());
            if (candidate.betterThan(best.get(target))) best.put(target, candidate);
          }
        }
      }
    }
    for (var target : targetPoints) {
      var chosen = best.get(target);
      if (chosen != null)
        result.put(
            target,
            new Swap(
                support
                    ? SpecUpCost.coreGemSwapSupport(
                        chosen.gold(), chosen.pheon(), chosen.observedAt())
                    : SpecUpCost.coreGemSwap(chosen.gold(), chosen.pheon(), chosen.observedAt()),
                // 서포터는 기대 전투력 변화율이 없다(줄은 역할 이유로 전투력 UNSUPPORTED, 순위는 크라켄 점수로).
                support ? 0 : chosen.gain(),
                chosen.gemIndex(),
                chosen.type(),
                chosen.grade(),
                outcomes(
                    ends.computeIfAbsent(chosen.evaluator(), e -> new Ends(e, support)),
                    chosen.table(),
                    target)));
    }
    return result;
  }

  /**
   * 순서 있는 네 레벨(w, p, e1, e2)마다 바꾼 뒤 전투력 변화율(%)의 평균: 두 효과 옵션 이름은 그 종류의 네 옵션 가운데 순서 있는 쌍 12가지에 고르게
   * 나눈다(젬 순위와 같은 가중). 비율은 시뮬레이터와 같은 G1(옛 젬 옵션을 빼고 새 두 옵션·켜지는 젬·새 코어 포인트). 하나라도 셀 수 없으면 NaN.
   */
  private static double[] stateGains(CombatPowerSimulationService.GemSwapEvaluator evaluator) {
    var gains = new double[625];
    int s = 0;
    for (int w = 1; w <= 5; w++)
      for (int p = 1; p <= 5; p++)
        for (int e1 = 1; e1 <= 5; e1++)
          for (int e2 = 1; e2 <= 5; e2++) gains[s++] = evaluator.meanGainPct(w, p, e1, e2);
    return gains;
  }

  /**
   * 고른 교체의 성공한 끝을 크라켄 점수가 읽는 값으로 묶는다: 가중은 기대 변화율과 같다(terminal ÷ permutations, 이름 쌍 12가지 고르게, 합 1로
   * 나눔). 바꾼 뒤 공격력·추가 피해·보스 피해 젬 효과 레벨 합은 평가표의 상태별 옵션 레벨에 새 두 옵션을 더한 값. 하나라도 읽지 못하면 null. 코어 포인트는 바꾼
   * 뒤 실제 포인트 그대로다(구간 시작으로 내리지 않음): 크라켄 점수는 비교 기준처럼 구간 사이 포인트의 코어를 빼므로(PM 총괄 12-01 18시 결정) 그 동작을 엔진에
   * 맡긴다. 전투력(ΔCP)의 구간 내림(#1259 D10)과 다르다.
   */
  private Map<CorePointPricing.Outcome, Double> outcomes(
      Ends ends, ArkGridGemProcessing.Table table, int target) {
    var terminal = table.terminal();
    var sums = new HashMap<CorePointPricing.Outcome, Double>();
    double total = 0;
    for (int w = 1; w <= 5; w++)
      for (int p = 1; p <= 5; p++) {
        var after = ends.after(w, p);
        if (!ends.fits(w) || after == null || after < target) continue;
        for (int e1 = 1; e1 <= 5; e1++)
          for (int e2 = 1; e2 <= 5; e2++) {
            int s = Ends.state(w, p, e1, e2);
            int t = ends.tuple[s];
            double weight = terminal[t] / processing.permutations(t) / 12;
            if (weight == 0) continue;
            var row = ends.row(s);
            for (var key : row) {
              if (key == null) return null;
              sums.merge(key, weight, Double::sum);
              total += weight;
            }
          }
      }
    if (total <= 0) return null;
    // 크라켄 점수는 이 분포를 도는 순서대로 더한다: 끝의 값 순서로 고정한다(PM 총괄 12-06).
    var out =
        new java.util.TreeMap<CorePointPricing.Outcome, Double>(CorePointPricing.Outcome.ORDER);
    for (var entry : sums.entrySet()) out.put(entry.getKey(), entry.getValue() / total);
    return java.util.Collections.unmodifiableMap(out);
  }

  /**
   * 한 평가표(젬, 종류)의 성공한 끝 열쇠(보안 v0.3.20 LOW: 등급·목표마다 다시 만들지 않게). 상태(w, p, e1, e2)마다 순서 있는 이름 쌍의 열쇠를
   * 처음 필요할 때 한 번 만들고, 읽지 못한 쌍은 null로 둔다(그 상태를 지나면 분포가 null인 것은 전과 같다). 쌍의 순서와 더하는 순서가 전과 같아 결과가
   * 글자까지 같다.
   */
  private final class Ends {
    private final CombatPowerSimulationService.GemSwapEvaluator evaluator;
    private final boolean support;
    private final List<String> options;
    private final Integer[] after = new Integer[25];
    private final boolean[] fits = new boolean[6];
    final int[] tuple = new int[625];
    private final CorePointPricing.Outcome[][] rows = new CorePointPricing.Outcome[625][];

    Ends(CombatPowerSimulationService.GemSwapEvaluator evaluator, boolean support) {
      this.evaluator = evaluator;
      this.support = support;
      this.options = evaluator.options();
      for (int w = 1; w <= 5; w++) {
        fits[w] = evaluator.willFits(w);
        for (int p = 1; p <= 5; p++) after[(w - 1) * 5 + (p - 1)] = evaluator.corePointAfter(w, p);
      }
      for (int w = 1; w <= 5; w++)
        for (int p = 1; p <= 5; p++)
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++)
              tuple[state(w, p, e1, e2)] = processing.index(new int[] {w, p, e1, e2});
    }

    static int state(int w, int p, int e1, int e2) {
      return (((w - 1) * 5 + (p - 1)) * 5 + (e1 - 1)) * 5 + (e2 - 1);
    }

    Integer after(int w, int p) {
      return after[(w - 1) * 5 + (p - 1)];
    }

    boolean fits(int w) {
      return fits[w];
    }

    /** 그 상태의 순서 있는 이름 쌍 열쇠(쌍 순서 a, b). 읽지 못한 쌍부터는 null로 끝낸다. */
    CorePointPricing.Outcome[] row(int s) {
      var row = rows[s];
      if (row != null) return row;
      int e2 = s % 5 + 1;
      int e1 = s / 5 % 5 + 1;
      int p = s / 25 % 5 + 1;
      int w = s / 125 + 1;
      var after = after(w, p);
      var keys = new ArrayList<CorePointPricing.Outcome>();
      for (int a = 0; a < options.size(); a++)
        for (int b = 0; b < options.size(); b++) {
          if (a == b) continue;
          var levels = evaluator.levelsAfter(w, options.get(a), e1, options.get(b), e2);
          if (levels == null) {
            keys.add(null);
            rows[s] = keys.toArray(CorePointPricing.Outcome[]::new);
            return rows[s];
          }
          keys.add(
              support
                  ? CorePointPricing.Outcome.support(
                      after,
                      levels.getOrDefault("아군 공격 강화", 0),
                      levels.getOrDefault("아군 피해 강화", 0),
                      levels.getOrDefault("낙인력", 0))
                  : new CorePointPricing.Outcome(
                      after,
                      levels.getOrDefault("공격력", 0),
                      levels.getOrDefault("추가 피해", 0),
                      levels.getOrDefault("보스 피해", 0)));
        }
      rows[s] = keys.toArray(CorePointPricing.Outcome[]::new);
      return rows[s];
    }
  }

  @Override
  public String signature() {
    return signature(prices.cachedPrices());
  }

  @Override
  public String signature(List<ArkGridGemPriceService.Price> gemPrices) {
    var parts = new java.util.TreeMap<String, String>();
    for (var price : gemPrices)
      parts.put(
          price.grade() + "|" + price.type(),
          price.unitPrice()
              + "@"
              + (price.observedAt() == null ? "-" : price.observedAt().toEpochMilli()));
    // 목록 캐시 키는 이 지문 전체의 SHA-256이라 시세 글을 그대로 붙인다.
    return parts.isEmpty() ? "" : ":ag" + parts;
  }

  /** gain: 성공한 끝에 대한 조건부 기대 전투력 변화율(%). 성공한 끝 가운데 셀 수 없는 곳이 있으면 NaN. */
  private record Chosen(ArkGridGemProcessing.Table table, double p, double gain) {}

  /** 초기화 없이 T마다 성공 확률을 구해 가장 큰 것(같으면 앞 T)과 그 T의 기대 변화율. 성공할 수 없으면 null. */
  private Chosen bestTable(
      CombatPowerSimulationService.GemSwapEvaluator evaluator,
      double[] gains,
      GemRankingService.Grade grade,
      int target) {
    // 순서 있는 네 레벨(의지력 효율 w, 포인트 p, 효과 둘)마다 성공인지: 끝 분포는 순서 없는 묶음이라 순서 있는 배치마다 똑같이 나눈다(젬 순위와 같음).
    var success = new boolean[625];
    var tuple = new int[625];
    int s = 0;
    boolean any = false;
    for (int w = 1; w <= 5; w++)
      for (int p = 1; p <= 5; p++)
        for (int e1 = 1; e1 <= 5; e1++)
          for (int e2 = 1; e2 <= 5; e2++) {
            var after = evaluator.corePointAfter(w, p);
            success[s] = evaluator.willFits(w) && after != null && after >= target;
            any |= success[s];
            tuple[s] = processing.index(new int[] {w, p, e1, e2});
            s++;
          }
    if (!any) return null;
    Chosen chosen = null;
    for (var table : tables.all(grade.name(), false)) {
      var terminal = table.terminal();
      double p = 0;
      double gainSum = 0;
      for (int i = 0; i < success.length; i++) {
        if (!success[i]) continue;
        double weight = terminal[tuple[i]] / processing.permutations(tuple[i]);
        if (weight == 0) continue;
        p += weight;
        gainSum += weight * gains[i];
      }
      if (p <= 0) continue;
      if (chosen == null || p > chosen.p() + 1e-15) chosen = new Chosen(table, p, gainSum / p);
    }
    return chosen;
  }
}
