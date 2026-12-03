package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 젬 효과 레벨 → 툴팁 값(PM 총괄 12-02 계획 (a) 2단계). 저장 원문에서 읽은 실제 값(버림이 드러나는 레벨 포함)과 같다. 모르는 이름·음수 레벨은 null.
 */
class ArkGridGemEffectValueTest {
  @ParameterizedTest
  @CsvSource({
    "공격력, 2, 0.07",
    "공격력, 31, 1.13",
    "공격력, 34, 1.24",
    "공격력, 82, 3.00",
    "추가 피해, 8, 0.64",
    "추가 피해, 26, 2.10",
    "추가 피해, 92, 7.43",
    "보스 피해, 4, 0.33",
    "보스 피해, 73, 6.08",
    "보스 피해, 107, 8.91",
    "보스 피해, 0, 0.00"
  })
  void 저장_원문의_툴팁_값과_같다(String name, int level, double shown) {
    assertThat(ArkGridGemEffectValue.value(name, level)).isEqualTo(shown);
  }

  @org.junit.jupiter.api.Test
  void 모르는_이름이나_음수_레벨은_값이_없다() {
    // 낙인력은 서포터 젬 효과로 값이 생겼다(서포터 코어 젬 교체 12-04). 모르는 이름은 다른 이름으로 본다.
    assertThat(ArkGridGemEffectValue.value("치명타 피해", 10)).isNull();
    assertThat(ArkGridGemEffectValue.value("낙인력", 10)).isEqualTo(1.66);
    assertThat(ArkGridGemEffectValue.value(null, 10)).isNull();
    assertThat(ArkGridGemEffectValue.value("공격력", -1)).isNull();
  }
}
