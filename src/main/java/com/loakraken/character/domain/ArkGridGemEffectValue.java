package com.loakraken.character.domain;

import java.util.List;
import java.util.Map;

/**
 * 아크 그리드 젬 효과 레벨 → 공식 툴팁 값(%). 값 = ⌊레벨 × 비율 × 100⌋ ÷ 100(소수 둘째 자리 버림). 비율은 공격력 11/300, 추가 피해
 * 97/1200, 보스 피해 1/12다. 저장 원문 전부(효과 1,746개, (이름, 레벨) 91칸, 레벨 2~107)에서 불일치 0이고, 계산 검증이 따로 7,764개(레벨
 * 1~107)로 확인했다(PM 총괄 12-02 계획 (a) 2단계). 크라켄 점수 입력 arkGrid.gemEffects[].effect가 이 값을 읽는다.
 */
public final class ArkGridGemEffectValue {
  /** 크라켄 점수 엔진이 읽는 젬 효과 이름(이 순서). */
  public static final List<String> NAMES = List.of("공격력", "추가 피해", "보스 피해");

  /**
   * 서포터 젬 효과(서포터 점수식이 읽음, 서포터 코어 젬 교체 PM 총괄 12-04): 아군 공격 강화 13/100, 아군 피해 강화 21/400, 낙인력 1/6. 저장
   * 원문과 계산 검증 원문의 (이름, 레벨) 43칸에서 불일치 0(같은 버림 식). 딜러 셋은 그대로다.
   */
  private static final Map<String, long[]> RATES =
      Map.of(
          "공격력", new long[] {11, 300},
          "추가 피해", new long[] {97, 1200},
          "보스 피해", new long[] {1, 12},
          "아군 공격 강화", new long[] {13, 100},
          "아군 피해 강화", new long[] {21, 400},
          "낙인력", new long[] {1, 6});

  private ArkGridGemEffectValue() {}

  /** 그 이름·레벨의 툴팁 값(%). 모르는 이름이거나 레벨이 음수면 null. */
  public static Double value(String name, int level) {
    var rate = name == null ? null : RATES.get(name);
    if (rate == null || level < 0) return null;
    return Math.floorDiv(level * rate[0] * 100, rate[1]) / 100.0;
  }
}
