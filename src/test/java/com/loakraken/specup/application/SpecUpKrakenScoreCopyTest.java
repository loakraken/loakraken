package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.outcome;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.tables;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.text;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreSupport;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 목록 후보의 Δ크라켄 점수를 낼 때 점수 입력 전체를 후보마다 깊게 복사하지 않는다(PM 총괄 12-07 S1). 값은 전체를 복사해 잰 것과 비트까지 같고, 원본 입력은
 * 채점과 후보 적용 뒤에도 그대로다(바꾸지 않은 부분을 함께 써도 되는 근거).
 */
class SpecUpKrakenScoreCopyTest {

  /** 깊은 복사 횟수를 세는 점수 입력(맨 위 객체만). */
  static final class CountingRoot extends ObjectNode {
    int deepCopies;

    CountingRoot(ObjectNode source) {
      super(JsonNodeFactory.instance);
      setAll(source);
    }

    @Override
    public ObjectNode deepCopy() {
      deepCopies++;
      return super.deepCopy();
    }
  }

  @Test
  void 후보마다_점수_입력_전체를_깊게_복사하지_않는다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var sample = sample("l01");
    var root = new CountingRoot(sample.input());
    var context =
        new SpecUpKrakenScore.Context(root, KrakenScoreEngine.dealerScore(root, tables()), null);
    root.deepCopies = 0;
    int scored = 0;
    for (var candidate : candidates(scorer, sample)) {
      var delta =
          candidate.edit() != null
              ? scorer.delta(context, candidate.edit())
              : scorer.delta(context, sample.loadout(), candidate.change());
      if (delta != null) scored++;
    }
    assertThat(scored).as("Δ를 낸 후보").isGreaterThan(20);
    assertThat(root.deepCopies).as("입력 전체 깊은 복사").isZero();
  }

  @Test
  void 모든_고정_자료에서_후보_Δ는_전체_복사로_잰_값과_같고_입력은_그대로다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var applied = new TreeMap<String, Integer>();
    for (var id : IDS) {
      var sample = sample(id);
      var input = sample.input();
      var before = input.deepCopy();
      var beforeText = text(input);
      for (boolean support : new boolean[] {false, true}) {
        double base = score(input, support);
        if (!usable(base)) continue;
        var context = new SpecUpKrakenScore.Context(input, base, null, support);
        for (var candidate : candidates(scorer, sample)) {
          var delta =
              candidate.edit() != null
                  ? scorer.delta(context, candidate.edit())
                  : scorer.delta(context, sample.loadout(), candidate.change());
          // 원본은 편집마다 그대로여야 한다(마지막에 한 번만 보면 쓰고 되돌린 것을 놓친다, 코드 리뷰 #1384 P3-1).
          assertThat(input).as("%s %s %s 뒤 입력 그대로", id, support, candidate).isEqualTo(before);
          // 기준은 손대지 않은 스냅숏에서 만든다.
          var expected = reference(scorer, sample.loadout(), before, base, support, candidate);
          assertThat(delta).as("%s %s %s", id, support, candidate).isEqualTo(expected);
          if (delta != null) applied.merge(candidate.kind(), 1, Integer::sum);
        }
        if (sample.loadout() != null && sample.loadout().arkGrid() != null)
          for (var slot : sample.loadout().arkGrid().slots()) {
            if (slot == null || slot.index() == null) continue;
            var out = outcome(support);
            var delta =
                scorer.coreSwapDelta(
                    context,
                    sample.loadout(),
                    slot.index(),
                    "고대",
                    Map.of(out, 1.0),
                    new HashMap<>());
            assertThat(input)
                .as("%s %s core %s 뒤 입력 그대로", id, support, slot.index())
                .isEqualTo(before);
            var copy = (ObjectNode) before.deepCopy();
            Double expected =
                SpecUpKrakenScore.arkGridCore(copy, sample.loadout(), slot.index(), "고대", 20)
                        && SpecUpKrakenScore.gemEffects(copy, out)
                    ? after(copy, base, support)
                    : null;
            assertThat(delta).as("%s %s core %s", id, support, slot.index()).isEqualTo(expected);
            if (delta != null) applied.merge("CORE_SWAP", 1, Integer::sum);
          }
      }
      // 점수 엔진 둘 다 입력을 읽기만 한다.
      score(input, false);
      score(input, true);
      assertThat(input).as(id + " 입력 그대로").isEqualTo(before);
      assertThat(text(input)).as(id + " 입력 순서까지 그대로").isEqualTo(beforeText);
    }
    // 편집 종류마다 실제로 적용된 후보가 있다(빈 비교가 아님).
    assertThat(applied)
        .containsKeys(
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

  /** 오늘의 방법: 입력 전체를 깊게 복사해 후보를 적용하고 다시 잰 Δ. */
  private static Double reference(
      SpecUpKrakenScore scorer,
      CharacterLoadout loadout,
      JsonNode input,
      double base,
      boolean support,
      SpecUpKrakenCopyFixtures.Candidate candidate) {
    var copy = (ObjectNode) input.deepCopy();
    boolean applied;
    if (candidate.edit() != null)
      applied =
          switch (candidate.edit()) {
            case SpecUpKrakenScore.Karma karma -> SpecUpKrakenScore.karma(copy, karma.level());
            case SpecUpKrakenScore.Stone stone -> SpecUpKrakenScore.stone(copy, stone.levels());
            case SpecUpKrakenScore.Polish polish ->
                SpecUpKrakenScore.polish(copy, polish.slot(), polish.option());
            case SpecUpKrakenScore.Avatar avatar -> SpecUpKrakenScore.avatar(copy, avatar);
          };
    else {
      var change = candidate.change();
      applied =
          switch (change.kind()) {
            case GEM_LEVEL -> SpecUpKrakenScore.gem(copy, loadout, change.slot(), change.level());
            case ENGRAVING_LEVEL ->
                SpecUpKrakenScore.engraving(copy, change.name(), change.level());
            case EQUIPMENT_QUALITY -> SpecUpKrakenScore.quality(copy, change.quality());
            case EQUIPMENT_REFINE -> scorer.refine(copy, loadout, change.index(), change.refine());
            case EQUIPMENT_ADVANCED_REFINE ->
                change.level() != null
                    && scorer.refineTo(copy, loadout, change.index(), null, change.level());
            case ARM_GUARD -> scorer.armGuard(copy, loadout, change.level(), change.grade());
            case ARK_GRID_CORE ->
                SpecUpKrakenScore.arkGridCore(
                    copy, loadout, change.slotIndex(), change.grade(), change.point());
            default -> false;
          };
    }
    return applied ? after(copy, base, support) : null;
  }

  private static Double after(JsonNode copy, double base, boolean support) {
    double after = score(copy, support);
    return usable(after) ? after - base : null;
  }

  private static double score(JsonNode input, boolean support) {
    try {
      return support
          ? KrakenScoreSupport.score(input, tables())
          : KrakenScoreEngine.dealerScore(input, tables());
    } catch (Exception exception) {
      return Double.NaN;
    }
  }

  private static boolean usable(double value) {
    return Double.isFinite(value) && value > 0;
  }
}
