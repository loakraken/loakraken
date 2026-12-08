package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CombatPowerRefineModel;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스톤 줄은 배치를 고를 때 잰 Δ점수(반올림 전)를 줄 id로 넘기고, 목록은 그 값을 다시 재지 않는다(정리 PR, PM 총괄 12-07). 넘긴 값은 같은 문맥에서 그
 * 줄을 새로 잰 값과 비트까지 같아야 하고, 줄은 넘기지 않는 예전 stone과 같아야 한다. 원문이 있는 점수 고정 자료 전부로 본다.
 */
class SpecUpStoneScoresTest {
  private static final JsonMapper MAPPER = new JsonMapper();
  private static final List<String> IDS =
      List.of("l01", "l02", "l03", "l04", "l05", "l06", "l07", "m01", "m02", "m03", "m04", "m05");

  @Test
  void 넘긴_스톤_Δ점수는_다시_잰_값과_비트까지_같다() throws Exception {
    var scorer = new SpecUpKrakenScore(tables(), refine(), true);
    int rows = 0;
    int characters = 0;
    for (var id : IDS) {
      var raw = raw(id);
      if (raw.isMissingNode()) continue;
      var input = KrakenScoreInputMapper.from(raw);
      var context =
          new SpecUpKrakenScore.Context(
              input, KrakenScoreEngine.dealerScore(input, tables()), null);
      var loadout = ArmoryRawFixtures.loadout(raw);
      var scores = new HashMap<String, Double>();
      var withScores = SpecUpScoreCandidates.stone(scorer, context, loadout, scores);
      var plain = SpecUpScoreCandidates.stone(scorer, context, loadout);
      if (plain == null) {
        assertThat(withScores).as(id).isNull();
        assertThat(scores).as(id).isEmpty();
        continue;
      }
      characters++;
      assertThat(withScores).as(id + " 줄은 예전 stone과 같다").isEqualTo(plain);
      assertThat(scores.keySet())
          .as(id + " 줄마다 하나")
          .containsExactlyInAnyOrderElementsOf(
              withScores.stream().map(SpecUpService.Planned::id).toList());
      for (var row : withScores) {
        var again = scorer.delta(context, row.kraken());
        assertThat(again).as(id + " " + row.id()).isNotNull();
        assertThat(Double.doubleToRawLongBits(scores.get(row.id())))
            .as(id + " " + row.id())
            .isEqualTo(Double.doubleToRawLongBits(again));
        rows++;
      }
    }
    assertThat(characters).as("스톤 줄이 나오는 고정 자료").isGreaterThanOrEqualTo(2);
    assertThat(rows).isGreaterThanOrEqualTo(7);
  }

  private static KrakenScoreEngine.Tables tables() throws Exception {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/reference-tables.json")
                .getContentAsString(StandardCharsets.UTF_8));
    return new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
  }

  private static CombatPowerRefineModel.Coefficients refine() throws Exception {
    try (var stream =
        new ClassPathResource("combat-power/refine-coefficients.json").getInputStream()) {
      return MAPPER.readValue(stream, CombatPowerRefineModel.Coefficients.class);
    }
  }

  private static JsonNode raw(String id) throws Exception {
    return MAPPER
        .readTree(
            new ClassPathResource("kraken-score/" + id + ".json")
                .getContentAsString(StandardCharsets.UTF_8))
        .path("raw");
  }
}
