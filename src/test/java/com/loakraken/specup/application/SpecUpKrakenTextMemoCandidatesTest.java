package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.KrakenTextMemo;
import com.loakraken.character.domain.KrakenTextOldParse;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 목록 후보가 만드는 모든 글도 메모 값이 바꾸기 전 식과 비트까지 같다(PM 총괄 12-07 S2). 점수 고정 자료 20개마다 바탕 입력과 모든 후보 종류로 바꾼 입력에서
 * 엔진이 메모로 읽는 글(팔찌 옵션 줄, 각인 이름)을 모두 모아 견준다. 연마 후보는 팔찌 줄을 새로 만들고, 각인·스톤 후보는 각인 행을 바꾼다.
 */
class SpecUpKrakenTextMemoCandidatesTest {

  @Test
  void 모든_고정_자료와_후보_종류의_글은_바꾸기_전_식과_같은_값이다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var lines = new LinkedHashSet<String>();
    var names = new LinkedHashSet<String>();
    var kinds = new HashSet<String>();
    for (var id : IDS) {
      var sample = sample(id);
      var input = sample.input();
      collect(input, lines, names);
      for (var candidate : candidates(scorer, sample)) {
        ObjectNode edited =
            candidate.edit() != null
                ? SpecUpKrakenScore.edited((ObjectNode) input.deepCopy(), candidate.edit())
                : scorer.edited(
                    (ObjectNode) input.deepCopy(), sample.loadout(), candidate.change());
        if (edited == null) continue;
        collect(edited, lines, names);
        kinds.add(candidate.kind());
      }
    }
    assertThat(kinds).contains("GEM_LEVEL", "ENGRAVING_LEVEL", "Stone", "Polish", "Karma");
    assertThat(lines.size()).as("견준 팔찌 줄").isGreaterThan(30);
    assertThat(names.size()).as("견준 각인 이름").isGreaterThan(10);

    var memo = new KrakenTextMemo();
    for (int pass = 0; pass < 2; pass++) { // 둘째는 메모에서 꺼낸 값
      for (var raw : lines) KrakenTextOldParse.assertLine(memo, raw);
      for (var raw : names) KrakenTextOldParse.assertName(memo, raw);
    }
  }

  private static void collect(JsonNode input, Set<String> lines, Set<String> names) {
    for (var line : input.path("armory").path("accessory").path("bangle").path("option"))
      lines.add(line.asString(""));
    for (var item : input.path("engraving")) names.add(item.path("name").asString(""));
  }
}
