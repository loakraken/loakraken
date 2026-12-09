package com.loakraken.refining.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 줄인 격자(#799): 시작 기운과 모든 기운 증가량의 최대공약수마다 한 칸만 풀어도 모든 칸을 푼 것과 결과가 똑같다. 최대공약수가 1이면 모든 칸을 푼다. */
class RefiningOptimalGridTest {
  private static final RefiningRules RULES =
      read("/refining/t4-refining-rules.json", RefiningRules.class);
  private static final VambraceRules VAMBRACE =
      read("/refining/t4-vambrace-rules.json", VambraceRules.class);

  /** 시작 상태(실패 횟수, 기운 0.001%p 단위). 12,345는 10의 배수가 아니라 간격 5로 푼다. */
  // 시작 상태(실패 횟수, 기운). 경계: 기운 100%에서 시작, 100% 바로 아래, 100%를 넘는 값(100%로 자른다).
  private static final int[][] STARTS = {
    {0, 0}, {3, 12_340}, {10, 50_000}, {2, 12_345}, {0, 100_000}, {10, 99_990}, {4, 123_456}
  };

  @Test
  void 모든_단계에서_줄인_격자와_모든_칸의_결과가_같다() {
    int checked = 0;
    for (double scale : new double[] {1, 0.2, 0.05})
      for (var grade : RefiningRules.Grade.values())
        for (var type :
            List.of(RefiningRules.EquipmentType.WEAPON, RefiningRules.EquipmentType.ARMOR))
          for (var stage : RULES.track(grade, type).stages()) {
            var prices = prices(scale);
            for (var start : STARTS) {
              var reduced = solve(stage, prices, start, false, RefiningOptimal.ENERGY_GAIN);
              var full = solve(stage, prices, start, true, RefiningOptimal.ENERGY_GAIN);
              assertThat(reduced)
                  .as(
                      "%s %s %d단계 시세×%s 시작 %d/%d",
                      grade, type, stage.targetStage(), scale, start[0], start[1])
                  .isEqualTo(full);
              checked++;
            }
          }
    assertThat(checked).isEqualTo(3 * 60 * STARTS.length);
  }

  @Test
  void 팔_보호구_단계도_줄인_격자와_모든_칸의_결과가_같다() {
    for (double scale : new double[] {1, 0.1})
      for (var stage : VAMBRACE.stages())
        for (var start : STARTS) {
          var prices = vambracePrices(scale);
          assertThat(RefiningOptimal.calculate(stage, prices, start[0], start[1], false))
              .as("팔 보호구 %d단계 시세×%s 시작 %d/%d", stage.targetStage(), scale, start[0], start[1])
              .isEqualTo(RefiningOptimal.calculate(stage, prices, start[0], start[1], true));
        }
  }

  @Test
  void 격자_간격은_시작_기운과_증가량의_최대공약수이고_1이면_모든_칸이다() {
    int full = RefiningOptimal.FULL_ENERGY;
    // 지금 규칙의 증가량은 0.01%p(= 10) 단위다.
    assertThat(RefiningOptimal.gridStep(0, new int[][] {{4650, 930}, {460, 0}})).isEqualTo(10);
    assertThat(RefiningOptimal.gridStep(12_340, new int[][] {{4650, 930}})).isEqualTo(10);
    // 10의 배수가 아닌 증가량·시작 기운이 하나라도 있으면 간격이 줄고, 서로소면 모든 칸(1)이다.
    assertThat(RefiningOptimal.gridStep(12_345, new int[][] {{4650, 930}})).isEqualTo(5);
    assertThat(RefiningOptimal.gridStep(0, new int[][] {{4650, 937}})).isEqualTo(1);
    assertThat(RefiningOptimal.gridStep(12_347, new int[][] {{4650, 930}})).isEqualTo(1);
    // 증가량이 모두 0이고 시작이 0이면 100% 하나(간격 = 100%)다.
    assertThat(RefiningOptimal.gridStep(0, new int[][] {{0, 0}})).isEqualTo(full);
  }

  @Test
  void 간격이_1이면_모든_칸을_풀고_결과가_같다() {
    // 시작 기운 12,347은 다른 수와 서로소라 간격 1(모든 칸)로 푼다.
    var stage =
        RULES.track(RefiningRules.Grade.JEONYUL, RefiningRules.EquipmentType.WEAPON).stage(19);
    var prices = prices(1);
    int[] start = {1, 12_347};
    assertThat(solve(stage, prices, start, false, RefiningOptimal.ENERGY_GAIN))
        .isEqualTo(solve(stage, prices, start, true, RefiningOptimal.ENERGY_GAIN));
  }

  @Test
  void 증가량이_10의_배수가_아니게_바뀌어도_결과가_모든_칸과_같다() {
    // 가정: 규칙 자료가 바뀌어 기운을 0.001%p에서 버린다(증가량이 10의 배수가 아님). 간격이 줄거나 1이 되어 모든 칸과 같은 결과다.
    java.util.function.DoubleToIntFunction finer = rateBp -> (int) Math.floor(rateBp * 1000 / 215);
    int differs = 0;
    for (var grade : RefiningRules.Grade.values())
      for (var type :
          List.of(RefiningRules.EquipmentType.WEAPON, RefiningRules.EquipmentType.ARMOR))
        for (var stage : RULES.track(grade, type).stages())
          for (var start : new int[][] {{0, 0}, {2, 12_345}}) {
            var prices = prices(0.2);
            var reduced = solve(stage, prices, start, false, finer);
            assertThat(reduced)
                .as("%s %s %d단계 시작 %d/%d", grade, type, stage.targetStage(), start[0], start[1])
                .isEqualTo(solve(stage, prices, start, true, finer));
            if (!reduced.equals(solve(stage, prices, start, false, RefiningOptimal.ENERGY_GAIN)))
              differs++;
          }
    // 대조가 의미 있으려면 바뀐 증가량이 실제로 결과를 바꿔야 한다.
    assertThat(differs).isPositive();
  }

  private static RefiningOptimal.Result solve(
      RefiningRules.Stage stage,
      Map<String, Number> prices,
      int[] start,
      boolean fullGrid,
      java.util.function.DoubleToIntFunction gain) {
    return RefiningOptimal.calculate(
        stage, 1, prices, true, stage.book() != null, start[0], start[1], fullGrid, gain);
  }

  /** 가정 시세(재료 1개 값). scale은 숨결·책 값 배수(숨결·책을 많이 쓰는 경우까지 보려고). */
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
    prices.put("빙하의 숨결", 430 * scale);
    prices.put("용암의 숨결", 476 * scale);
    for (var track : RULES.tracks())
      for (var stage : track.stages())
        if (stage.book() != null) prices.put(stage.book().name(), 20_000 * scale);
    return prices;
  }

  private static Map<String, Number> vambracePrices(double scale) {
    var prices = new HashMap<String, Number>();
    prices.put("운명의 파괴석 결정", 8.92);
    prices.put("운명의 수호석 결정", 1.77);
    prices.put("위대한 운명의 돌파석", 18);
    prices.put("상급 아비도스 융화 재료", 268);
    prices.put(RefiningPlan.SHARD, 0.091);
    prices.put("빙하의 숨결", 414 * scale);
    prices.put("용암의 숨결", 476 * scale);
    return prices;
  }

  private static <T> T read(String path, Class<T> type) {
    try (var input = RefiningOptimalGridTest.class.getResourceAsStream(path)) {
      return JsonMapper.builder().build().readValue(input, type);
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }
}
