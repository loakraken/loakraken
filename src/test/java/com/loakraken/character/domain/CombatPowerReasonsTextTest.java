package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 화면에 그대로 나가는 이유 문장에는 '출처'를 쓰지 않는다(웹 규칙 A13, 프론트2 11-22). 코드 분류는 그대로. */
class CombatPowerReasonsTextTest {
  @Test
  void 기본_공격력_이유_문장에_출처가_없고_코드_분류는_그대로다() {
    assertThat(CombatPowerReasons.BASE_ATTACK_SOURCE_UNKNOWN.text()).doesNotContain("출처");
    var modelSentence = "확인하지 않은 기본 공격력 % 효과(「기본 공격력 +0.80%」)가 있어 보석 변화는 계산하지 않습니다.";
    assertThat(CombatPowerReasons.classify(modelSentence))
        .isEqualTo(CombatPowerReasons.BASE_ATTACK_SOURCE_UNKNOWN);
    assertThat(CombatPowerReasons.classify(CombatPowerReasons.BASE_ATTACK_SOURCE_UNKNOWN.text()))
        .isEqualTo(CombatPowerReasons.BASE_ATTACK_SOURCE_UNKNOWN);
  }

  /**
   * 캐릭터 공식 정보를 읽지 못한 이유는 CHARACTER_DATA_UNREADABLE(QA v0.3.17 P2-2, PM 총괄 11-30 (A), 프론트 11-30 17:10 정확한 문자열).
   * 계산식 확인 중은 MODEL_UNCONFIRMED 그대로, 무기 추가 피해는 기존 코드 그대로.
   */
  @Test
  void 캐릭터_정보를_읽지_못한_이유는_따로_코드를_준다() {
    assertThat(CombatPowerReasons.CHARACTER_DATA_UNREADABLE.code())
        .isEqualTo("CHARACTER_DATA_UNREADABLE");
    for (var sentence :
        java.util.List.of(
            // 완갑 기본 공격력 +N(상세 없음·줄 없음·'+,'·완갑 둘, #1171·#1172)
            "팔 보호구의 기본 공격력(+N)을 읽지 못해 계산하지 않았습니다.",
            // 아바타 %(툴팁 줄 없음·'+1.2.3%'·두 배가 아닌 상의, #1169·#1172)
            "적용 중인 아바타의 힘·민첩·지능 %를 툴팁에서 읽지 못해 계산하지 않았습니다.",
            "이 부위 아바타의 힘·민첩·지능 %를 읽지 못해 계산하지 않았습니다.",
            // 재련 모델 입력
            "공식 기본 공격력(공격력 Tooltip)을 읽지 못해 계산하지 않았습니다.",
            "무기 공격력(무기 Tooltip 기본 효과)을 읽지 못해 계산하지 않았습니다.",
            "장비(투구)의 힘·민첩·지능을 읽지 못해 계산하지 않았습니다.",
            "깨달음 아크 패시브 레벨을 읽지 못해 계산하지 않았습니다.",
            "장신구 무기 공격력 연마 값(+,)을 읽지 못해 계산하지 않았습니다.",
            // 시뮬레이터
            "전투 특성 합이나 도약 포인트를 읽지 못해 계산하지 않았습니다.",
            "도약 포인트 합을 읽지 못해 계산하지 않았습니다.",
            "아크 패시브 포인트 합을 읽지 못해 계산하지 않았습니다.",
            "젬 포인트·필요 의지력·옵션을 읽지 못해 계산하지 않았습니다.",
            "카르마 랭크를 읽지 못해 계산하지 않았습니다.",
            "무기 품질을 읽지 못해 계산하지 않았습니다.",
            "팔찌 효과 줄을 읽지 못해 계산하지 않았습니다.",
            "보석(10레벨 겁화의 보석)의 레벨을 읽지 못했습니다."))
      assertThat(CombatPowerReasons.classify(sentence).code())
          .as(sentence)
          .isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(CombatPowerReasons.classify(CombatPowerReasons.MODEL_UNCONFIRMED.text()))
        .isEqualTo(CombatPowerReasons.MODEL_UNCONFIRMED);
    assertThat(
            CombatPowerReasons.classify("방어구 재련·상급 재련의 전투력 계산식을 아직 확인하고 있어 계산하지 않았습니다.")
                .code())
        .isEqualTo("MODEL_UNCONFIRMED");
    assertThat(CombatPowerReasons.classify("무기 추가 피해(공식 툴팁)를 읽지 못해 계산하지 않았습니다."))
        .isEqualTo(CombatPowerReasons.WEAPON_ADD_DAMAGE_UNREADABLE);
  }
}
