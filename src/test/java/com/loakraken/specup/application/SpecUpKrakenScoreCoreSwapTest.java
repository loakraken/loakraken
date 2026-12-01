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

  /**
   * PM 총괄 12-01 18시 결정: Δ크라켄 점수에는 바꾼 뒤 실제 코어 포인트를 넣고, 구간 사이 포인트(11~13·15~16)의 코어는 비교 기준처럼 엔진이 뺀다.
   * 목표 14에서 15P로 끝나는 교체는 14P처럼 세지 않고 그 코어를 뺀 값이다(16P와 같음). 젬 효과 레벨은 그대로라 17P(지금)는 Δ 0이다.
   */
  @Test
  void 구간_사이_포인트로_끝나는_교체는_그_코어를_뺀_값이다() throws Exception {
    var raw =
        MAPPER
            .readTree(
                new org.springframework.core.io.ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
            .path("raw");
    var doc =
        MAPPER.readTree(
            new org.springframework.core.io.ClassPathResource("kraken-score/reference-tables.json")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    var tables =
        new com.loakraken.character.domain.KrakenScoreEngine.Tables(
            doc.path("savedAt").asString(""), doc.path("tables"));
    var input = com.loakraken.character.domain.KrakenScoreInputMapper.from(raw);
    var context =
        new SpecUpKrakenScore.Context(
            input,
            com.loakraken.character.domain.KrakenScoreEngine.dealerScore(input, tables),
            null,
            false);
    var old = com.loakraken.character.infrastructure.ArmoryRawFixtures.loadout(raw);
    var slot =
        new com.loakraken.character.domain.CharacterLoadout.GridSlot(
            5, null, "혼돈의 해 코어 : 현란한 공격", 17, "유물", java.util.List.of(), null, null);
    var loadout =
        new com.loakraken.character.domain.CharacterLoadout(
            old.equipment(),
            old.engravings(),
            old.gems(),
            old.cards(),
            old.arkPassive(),
            new com.loakraken.character.domain.CharacterLoadout.ArkGrid(
                java.util.List.of(slot), java.util.List.of()),
            old.skills());
    var score = new SpecUpKrakenScore(tables, null, true);
    java.util.function.IntFunction<Double> at =
        point ->
            score.coreSwapDelta(
                context,
                loadout,
                5,
                "유물",
                java.util.Map.of(new CorePointPricing.Outcome(point, 28, 51, 4), 1.0),
                new java.util.HashMap<>());

    assertThat(at.apply(17)).isZero();
    assertThat(at.apply(15)).isEqualTo(at.apply(16));
    assertThat(at.apply(15)).isNotEqualTo(at.apply(14));
  }

  @Test
  void 아크_그리드가_없으면_고치지_않는다() {
    var input = (ObjectNode) MAPPER.readTree("{\"profile\":{}}");
    assertThat(SpecUpKrakenScore.gemEffects(input, new CorePointPricing.Outcome(18, 1, 1, 1)))
        .isFalse();
  }
}
