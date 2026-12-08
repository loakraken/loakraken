package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.KrakenCountingTables;
import com.loakraken.character.domain.KrakenScoreEngine;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 목록 후보마다 다시 재는 딜러 점수도 점수 한 번에 속도를 많아야 한 번만 잰다(PM 총괄 12-07 S5a). 점수 고정 자료 20개마다 바탕 입력과 모든 후보 종류로 바꾼
 * 입력에서 센다.
 */
class SpecUpKrakenSpeedsOnceTest {

  @Test
  void 모든_고정_자료와_후보_종류에서_점수_한_번에_속도는_많아야_한_번만_잰다() throws Exception {
    var shared = SpecUpKrakenCopyFixtures.tables();
    var counting = new KrakenCountingTables((ObjectNode) shared.tables());
    var tables = new KrakenScoreEngine.Tables(shared.savedAt(), counting);
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var kinds = new TreeMap<String, Integer>();
    for (var id : IDS) {
      var sample = sample(id);
      var input = sample.input();
      check(id + " 바탕", input, tables, counting);
      for (var candidate : candidates(scorer, sample)) {
        ObjectNode edited =
            candidate.edit() != null
                ? SpecUpKrakenScore.edited((ObjectNode) input.deepCopy(), candidate.edit())
                : scorer.edited(
                    (ObjectNode) input.deepCopy(), sample.loadout(), candidate.change());
        if (edited == null) continue;
        check(id + " " + candidate, edited, tables, counting);
        kinds.merge(candidate.kind(), 1, Integer::sum);
      }
    }
    assertThat(kinds)
        .containsKeys(
            "GEM_LEVEL",
            "ENGRAVING_LEVEL",
            "EQUIPMENT_QUALITY",
            "EQUIPMENT_REFINE",
            "EQUIPMENT_ADVANCED_REFINE",
            "ARM_GUARD",
            "ARK_GRID_CORE",
            "Karma",
            "Stone",
            "Polish",
            "Avatar");
  }

  private static void check(
      String label,
      JsonNode input,
      KrakenScoreEngine.Tables tables,
      KrakenCountingTables counting) {
    int cores = input.path("arkGrid").path("core").size();
    counting.speedReads = 0;
    KrakenScoreEngine.dealerScore(input, tables);
    assertThat(counting.speedReads).as(label).isIn(0, cores);
  }
}
