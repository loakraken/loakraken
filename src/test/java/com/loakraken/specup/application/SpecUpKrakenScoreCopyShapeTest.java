package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.outcome;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.text;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 후보가 쓰는 곳만 새로 복사한 사본(copyFor)이 오늘의 전체 깊은 복사와 같은 사본인가(PM 총괄 12-07 S1): 편집 종류마다 모든 고정 자료에서, 적용 여부와
 * 적용한 사본(순서까지)이 같고, 원본 입력은 그대로이며, 쓰지 않는 부분은 안쪽 가지까지 원본과 같은 노드를 함께 쓴다.
 */
class SpecUpKrakenScoreCopyShapeTest {

  @Test
  void 편집_종류마다_쓰는_곳만_복사한_사본은_전체_복사와_같다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var kinds = new HashSet<String>();
    for (var id : IDS) {
      var sample = sample(id);
      var input = sample.input();
      var before = input.deepCopy();
      for (var candidate : candidates(scorer, sample)) {
        String[][] writes;
        ObjectNode full;
        ObjectNode part;
        if (candidate.edit() != null) {
          writes = SpecUpKrakenScore.writes(candidate.edit());
          full = SpecUpKrakenScore.edited((ObjectNode) input.deepCopy(), candidate.edit());
          part =
              SpecUpKrakenScore.edited(SpecUpKrakenScore.copyFor(input, writes), candidate.edit());
        } else {
          writes = SpecUpKrakenScore.writes(candidate.change());
          full = scorer.edited((ObjectNode) input.deepCopy(), sample.loadout(), candidate.change());
          part =
              scorer.edited(
                  SpecUpKrakenScore.copyFor(input, writes), sample.loadout(), candidate.change());
        }
        same(id + " " + candidate, input, full, part, writes);
        if (part != null) kinds.add(candidate.kind());
      }
      if (sample.loadout() != null && sample.loadout().arkGrid() != null)
        for (var slot : sample.loadout().arkGrid().slots()) {
          if (slot == null || slot.index() == null) continue;
          for (boolean support : new boolean[] {false, true}) {
            var out = outcome(support);
            var full = (ObjectNode) input.deepCopy();
            boolean fullApplied =
                SpecUpKrakenScore.arkGridCore(full, sample.loadout(), slot.index(), "고대", 20)
                    && SpecUpKrakenScore.gemEffects(full, out);
            var writes = new String[][] {{"arkGrid"}};
            var part = SpecUpKrakenScore.copyFor(input, writes);
            boolean partApplied =
                SpecUpKrakenScore.arkGridCore(part, sample.loadout(), slot.index(), "고대", 20)
                    && SpecUpKrakenScore.gemEffects(part, out);
            same(
                id + " core " + slot.index(),
                input,
                fullApplied ? full : null,
                partApplied ? part : null,
                writes);
            if (partApplied) kinds.add("CORE_SWAP");
          }
        }
      assertThat(input).as(id + " 입력 그대로").isEqualTo(before);
    }
    assertThat(kinds)
        .contains(
            "GEM_LEVEL",
            "ENGRAVING_LEVEL",
            "EQUIPMENT_QUALITY",
            "EQUIPMENT_REFINE",
            "EQUIPMENT_ADVANCED_REFINE",
            "ARM_GUARD",
            "ARK_GRID_CORE",
            "CORE_SWAP",
            "Karma",
            "Stone",
            "Polish",
            "Avatar");
  }

  private static void same(
      String label, ObjectNode input, ObjectNode full, ObjectNode part, String[][] writes) {
    assertThat(part == null).as(label + " 적용 여부").isEqualTo(full == null);
    if (part == null) return;
    assertThat(part).as(label + " 사본").isEqualTo(full);
    assertThat(text(part)).as(label + " 사본 순서").isEqualTo(text(full));
    identity(label, input, part, java.util.Arrays.asList(writes), 0);
  }

  /**
   * 쓰는 경로 위의 노드는 새 노드이고, 그 옆 가지는 안쪽까지 원본과 같은 노드다(코드 리뷰 #1384 P3-2). 경로 끝이나 객체가 아닌 곳은 통째로 깊게 복사하므로
   * 거기서 멈춘다.
   */
  private static void identity(
      String label, JsonNode input, JsonNode part, List<String[]> paths, int depth) {
    for (var name : input.propertyNames()) {
      var on = paths.stream().filter(p -> p.length > depth && p[depth].equals(name)).toList();
      var in = input.get(name);
      var out = part.get(name);
      var at =
          label
              + " "
              + String.join(
                  ".", java.util.Arrays.copyOf(on.isEmpty() ? new String[0] : on.get(0), depth))
              + "/"
              + name;
      if (on.isEmpty()) {
        assertThat(out).as(at + " 함께 씀").isSameAs(in);
        continue;
      }
      assertThat(out).as(at + " 새로 복사함").isNotSameAs(in);
      boolean end = on.stream().anyMatch(p -> p.length == depth + 1);
      if (!end && in.isObject() && out != null && out.isObject())
        identity(label, in, out, on, depth + 1);
    }
  }
}
