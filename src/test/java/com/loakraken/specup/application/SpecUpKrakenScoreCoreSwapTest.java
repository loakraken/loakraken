package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 코어 젬 교체 줄 Δ크라켄 점수의 점수 입력 고치기(PM 총괄 12-02 계획 (a) 2단계). */
class SpecUpKrakenScoreCoreSwapTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  @Test
  void 세_젬_효과를_레벨_합과_툴팁_값으로_바꾸고_없는_효과는_레벨이_있을_때만_더한다() {
    var input =
        (ObjectNode)
            MAPPER.readTree(
                """
                {"arkGrid":{"core":[],"gemEffects":[
                  {"name":"공격력","level":34,"effect":1.24},
                  {"name":"낙인력","level":39,"effect":6.5},
                  {"name":"보스 피해","level":4,"effect":0.33}]}}
                """);

    var applied = SpecUpKrakenScore.gemEffects(input, new CorePointPricing.Outcome(18, 31, 8, 0));

    assertThat(applied).isTrue();
    var effects = input.at("/arkGrid/gemEffects");
    assertThat(effects.toString())
        .isEqualTo(
            "[{\"name\":\"공격력\",\"level\":31,\"effect\":1.13},"
                + "{\"name\":\"낙인력\",\"level\":39,\"effect\":6.5},"
                + "{\"name\":\"보스 피해\",\"level\":0,\"effect\":0.0},"
                + "{\"name\":\"추가 피해\",\"level\":8,\"effect\":0.64}]");
  }

  @Test
  void 아크_그리드가_없으면_고치지_않는다() {
    var input = (ObjectNode) MAPPER.readTree("{\"profile\":{}}");
    assertThat(SpecUpKrakenScore.gemEffects(input, new CorePointPricing.Outcome(18, 1, 1, 1)))
        .isFalse();
  }
}
