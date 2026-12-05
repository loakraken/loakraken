package com.loakraken.character.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 젬 교체 평가표의 기대 전투력 변화율(meanGainPct)은 표를 넣은 순서와 상관없이 비트까지 같다(PM 총괄 12-05). 표를 도는 순서대로 더하므로, 운영의
 * Map.copyOf처럼 순서가 JVM마다 다른 맵이면 마지막 비트가 흔들려 같은 두 교체의 순서가 다시 띄울 때마다 바뀔 수 있었다.
 */
class GemSwapEvaluatorSumOrderTest {
  private static final List<String> OPTIONS = List.of("공격력", "추가 피해", "보스 피해", "낙인력");

  /** 이름 쌍 6개의 표(값은 정해진 씨앗의 난수라 더하는 순서에 따라 마지막 비트가 갈린다). 같은 표를 앞→뒤 또는 뒤→앞 순서로 넣는다. */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(boolean reversed) {
    var random = new Random(20261205L);
    var pairs = new ArrayList<Map.Entry<String, double[][]>>();
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = i + 1; j < OPTIONS.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++)
          for (int b = 1; b <= 5; b++) table[a][b] = 0.95 + 0.3 * random.nextDouble();
        pairs.add(
            Map.entry(
                CombatPowerSimulationService.GemSwapEvaluator.pairKey(
                    OPTIONS.get(i), OPTIONS.get(j)),
                table));
      }
    var core = new double[6];
    for (int p = 1; p <= 5; p++) core[p] = 1 + 0.0137 * p + 0.001 * random.nextDouble();
    var gems = new LinkedHashMap<String, double[][]>();
    for (int k = 0; k < pairs.size(); k++) {
      var entry = pairs.get(reversed ? pairs.size() - 1 - k : k);
      gems.put(entry.getKey(), entry.getValue());
    }
    return new CombatPowerSimulationService.GemSwapEvaluator(
        0, 0, "질서", OPTIONS, 1, new int[6], List.of(core), List.of(gems), new int[] {10}, null);
  }

  /** 이름 쌍 순서(pairKey 사전순)로 표를 도는 합: 평가표가 지켜야 하는 정해진 순서. */
  private static double canonicalMean(int p, int e1, int e2) {
    var random = new Random(20261205L);
    var tables = new java.util.TreeMap<String, double[][]>();
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = i + 1; j < OPTIONS.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++)
          for (int b = 1; b <= 5; b++) table[a][b] = 0.95 + 0.3 * random.nextDouble();
        tables.put(
            CombatPowerSimulationService.GemSwapEvaluator.pairKey(OPTIONS.get(i), OPTIONS.get(j)),
            table);
      }
    var core = new double[6];
    for (int k = 1; k <= 5; k++) core[k] = 1 + 0.0137 * k + 0.001 * random.nextDouble();
    double sum = 0;
    for (var table : tables.values())
      sum += (table[e1][e2] * core[p] - 1) * 100 + (table[e2][e1] * core[p] - 1) * 100;
    return sum / (2 * tables.size());
  }

  @Test
  void 표를_넣은_순서가_달라도_기대_변화율은_비트까지_같다() {
    var forward = evaluator(false);
    var backward = evaluator(true);
    // 상태(의지력 효율 w가 고르는 표 묶음)는 하나이고, 인자 묶음 (w, p, e1, e2) 625개를 모두 본다.
    int tuples = 0;
    for (int w = 1; w <= 5; w++)
      for (int p = 1; p <= 5; p++)
        for (int e1 = 1; e1 <= 5; e1++)
          for (int e2 = 1; e2 <= 5; e2++) {
            long expected = Double.doubleToRawLongBits(canonicalMean(p, e1, e2));
            assertThat(Double.doubleToRawLongBits(forward.meanGainPct(w, p, e1, e2)))
                .as("forward w=%d p=%d e1=%d e2=%d", w, p, e1, e2)
                .isEqualTo(expected);
            assertThat(Double.doubleToRawLongBits(backward.meanGainPct(w, p, e1, e2)))
                .as("backward w=%d p=%d e1=%d e2=%d", w, p, e1, e2)
                .isEqualTo(expected);
            tuples++;
          }
    assertThat(tuples).isEqualTo(625);
  }

  @Test
  void 이름_쌍으로_표를_찾는_값은_그대로다() {
    var forward = evaluator(false);
    var backward = evaluator(true);
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = 0; j < OPTIONS.size(); j++) {
        if (i == j) continue;
        assertThat(
                Double.doubleToRawLongBits(
                    backward.ratio(1, 3, OPTIONS.get(i), 2, OPTIONS.get(j), 4)))
            .isEqualTo(
                Double.doubleToRawLongBits(
                    forward.ratio(1, 3, OPTIONS.get(i), 2, OPTIONS.get(j), 4)));
      }
  }
}
