package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 코어 표 구간(스펙업 코어 줄 목표, PM 총괄 12-01): 효과는 정해진 포인트에서 켜지고 쌓인다(계산 검증 D10 (ii)). 구간 시작은 코어 표의 키이고 등급
 * 상한까지, 계산하지 않는 코어는 빈 목록이다.
 */
class CombatPowerArkGridTiersTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final CombatPowerArkGridModel.Coefficients C = coefficients();

  private static CombatPowerArkGridModel.Coefficients coefficients() {
    try (InputStream in =
        new ClassPathResource("combat-power/ark-grid-coefficients.json").getInputStream()) {
      return MAPPER.readValue(in, CombatPowerArkGridModel.Coefficients.class);
    } catch (java.io.IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static CharacterLoadout.GridSlot slot(String name, String grade, Integer point) {
    return new CharacterLoadout.GridSlot(0, null, name, point, grade, null, null, null);
  }

  @Test
  void 구간_시작은_코어_표의_키이고_등급_상한까지다() {
    assertThat(CombatPowerArkGridModel.tiers(C, slot("질서의 해 코어 : 시험", "유물", 12)))
        .containsExactly(10, 14, 17, 18, 19, 20);
    assertThat(CombatPowerArkGridModel.tiers(C, slot("혼돈의 별 코어 : 공격", "고대", 17)))
        .containsExactly(10, 14, 17, 18, 19, 20);
    // 전설은 14, 영웅은 10까지.
    assertThat(CombatPowerArkGridModel.tiers(C, slot("질서의 별 코어 : 시험", "전설", 10)))
        .containsExactly(10, 14);
    assertThat(CombatPowerArkGridModel.tiers(C, slot("질서의 별 코어 : 시험", "영웅", 3)))
        .containsExactly(10);
  }

  @Test
  void 계산하지_않는_코어는_구간이_없다() {
    assertThat(CombatPowerArkGridModel.tiers(C, slot("혼돈의 별 코어 : 무기", "유물", 10))).isEmpty();
    assertThat(CombatPowerArkGridModel.tiers(C, slot("모르는 코어 : 시험", "유물", 10))).isEmpty();
    assertThat(CombatPowerArkGridModel.tiers(C, slot("질서의 해 코어 : 시험", "모르는 등급", 10))).isEmpty();
    assertThat(CombatPowerArkGridModel.tiers(C, slot("질서의 해 코어 : 시험", "유물", null))).isEmpty();
  }
}
