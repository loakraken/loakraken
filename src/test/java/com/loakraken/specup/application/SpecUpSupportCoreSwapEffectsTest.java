package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.ArkGridGemEffectValue;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서포터 코어 젬 교체 끝(계산 검증 12-04): 점수 입력의 서포터 젬 효과 셋(아군 공격 강화·아군 피해 강화·낙인력)을 레벨 합과 툴팁 값으로 바꾼다. 툴팁 값은 저장
 * 원문에서 확인한 비율(13/100, 21/400, 1/6)과 같은 버림 식이다. 딜러 효과는 건드리지 않는다.
 */
class SpecUpSupportCoreSwapEffectsTest {
  private final JsonMapper mapper = new JsonMapper();

  @Test
  void 서포터_젬_효과_툴팁_값은_원문과_같다() {
    // 원문에서 본 (레벨, 값): 아군 공격 강화 82 → 10.66, 아군 피해 강화 65 → 3.41·3 → 0.15, 낙인력 48 → 8.0·2 → 0.33.
    assertThat(ArkGridGemEffectValue.value("아군 공격 강화", 82)).isEqualTo(10.66);
    assertThat(ArkGridGemEffectValue.value("아군 피해 강화", 65)).isEqualTo(3.41);
    assertThat(ArkGridGemEffectValue.value("아군 피해 강화", 3)).isEqualTo(0.15);
    assertThat(ArkGridGemEffectValue.value("낙인력", 48)).isEqualTo(8.0);
    assertThat(ArkGridGemEffectValue.value("낙인력", 2)).isEqualTo(0.33);
    // 딜러 비율은 그대로.
    assertThat(ArkGridGemEffectValue.value("공격력", 82)).isEqualTo(3.0);
  }

  @Test
  void 서포터_끝은_서포터_젬_효과만_바꾸고_딜러_효과는_그대로다() {
    var input = mapper.createObjectNode();
    var effects = input.putObject("arkGrid").putArray("gemEffects");
    effects.addObject().put("name", "공격력").put("level", 19).put("effect", 0.69);
    effects.addObject().put("name", "아군 공격 강화").put("level", 66).put("effect", 8.58);
    assertThat(
            SpecUpKrakenScore.gemEffects(input, CorePointPricing.Outcome.support(19, 70, 60, 41)))
        .isTrue();
    var byName = new java.util.HashMap<String, tools.jackson.databind.JsonNode>();
    for (var effect : input.at("/arkGrid/gemEffects"))
      byName.put(effect.path("name").asString(), effect);
    assertThat(byName.get("공격력").path("level").asInt()).isEqualTo(19);
    assertThat(byName.get("공격력").path("effect").asDouble()).isEqualTo(0.69);
    assertThat(byName.get("아군 공격 강화").path("level").asInt()).isEqualTo(70);
    assertThat(byName.get("아군 공격 강화").path("effect").asDouble()).isEqualTo(9.1);
    assertThat(byName.get("아군 피해 강화").path("effect").asDouble()).isEqualTo(3.15);
    assertThat(byName.get("낙인력").path("effect").asDouble()).isEqualTo(6.83);
  }
}
