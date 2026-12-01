package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.ArkGridGemProcessing;
import com.loakraken.character.domain.ArkGridGemTables;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.market.application.ArkGridGemPriceSource;
import com.loakraken.specup.domain.SpecUpCost;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li>젬·종류·등급 가운데 가장 싼 것. 시세가 없거나 성공할 수 없으면 그 목표는 값이 없다(비용 미확정 그대로).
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

  private record Best(double gold, double pheon, Instant observedAt) {}

  @Override
  public Map<Integer, SpecUpCost> costs(
      CharacterResult snapshot, CharacterLoadout.GridSlot core, List<Integer> targetPoints) {
    var result = new LinkedHashMap<Integer, SpecUpCost>();
    if (targetPoints.isEmpty()
        || core == null
        || core.index() == null
        || core.name() == null
        || core.gems() == null
        || CombatPowerSimulationService.roleReason(snapshot) != null) return result;
    var series = core.name().strip();
    var types =
        series.startsWith("질서")
            ? GemRankingService.ORDER_TYPES
            : series.startsWith("혼돈") ? GemRankingService.CHAOS_TYPES : null;
    if (types == null) return result;
    var unitPrices = new HashMap<String, Unit>();
    for (var price : prices.cachedPrices())
      if (price.unitPrice() > 0)
        unitPrices.put(
            price.grade() + "|" + price.type(), new Unit(price.unitPrice(), price.observedAt()));
    if (unitPrices.isEmpty()) return result;
    var best = new HashMap<Integer, Best>();
    for (var gem : core.gems()) {
      if (gem == null || gem.index() == null) continue;
      for (var type : types) {
        var evaluator = simulator.gemSwapEvaluator(snapshot, core.index(), gem.index(), type);
        if (evaluator == null || evaluator.reason() != null) continue;
        for (var grade : GemRankingService.Grade.values()) {
          var unit = unitPrices.get(grade.label + "|" + type);
          if (unit == null) continue;
          for (var target : targetPoints) {
            var chosen = bestTable(evaluator, grade, target);
            if (chosen == null) continue;
            double gems = 1 / chosen.p();
            double gold = gems * (unit.price() + chosen.table().expectedGold());
            double pheon = gems * grade.pheon;
            var now = best.get(target);
            if (now == null || gold < now.gold())
              best.put(target, new Best(gold, pheon, unit.observedAt()));
          }
        }
      }
    }
    for (var target : targetPoints) {
      var chosen = best.get(target);
      if (chosen != null)
        result.put(
            target, SpecUpCost.coreGemSwap(chosen.gold(), chosen.pheon(), chosen.observedAt()));
    }
    return result;
  }

  @Override
  public String signature() {
    var parts = new java.util.TreeMap<String, String>();
    for (var price : prices.cachedPrices())
      parts.put(
          price.grade() + "|" + price.type(),
          price.unitPrice()
              + "@"
              + (price.observedAt() == null ? "-" : price.observedAt().toEpochMilli()));
    // 목록 캐시 키는 이 지문 전체의 SHA-256이라 시세 글을 그대로 붙인다.
    return parts.isEmpty() ? "" : ":ag" + parts;
  }

  private record Chosen(ArkGridGemProcessing.Table table, double p) {}

  /** 초기화 없이 T마다 성공 확률을 구해 가장 큰 것(같으면 앞 T). 성공할 수 없으면 null. */
  private Chosen bestTable(
      CombatPowerSimulationService.GemSwapEvaluator evaluator,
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
      for (int i = 0; i < success.length; i++)
        if (success[i]) p += terminal[tuple[i]] / processing.permutations(tuple[i]);
      if (p <= 0) continue;
      if (chosen == null || p > chosen.p() + 1e-15) chosen = new Chosen(table, p);
    }
    return chosen;
  }
}
