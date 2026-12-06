package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.KrakenScoreEngine;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 후보마다 점수를 다시 재도 팔찌 옵션 줄과 각인 이름은 서로 다른 글마다 한 번만 정규식으로 푼다(PM 총괄 12-07 S2). 후보 가운데 새 글을 만드는 것은 팔찌 연마
 * 후보의 두 줄뿐이다(각인·스톤 후보는 레벨만 바꾼다). 그래서 모든 후보를 잰 뒤에는 바탕 점수 때보다 많아야 2번 더 풀고, 같은 후보를 한 번 더 재면 더 풀지 않는다.
 * 메모는 표가 가지므로 이 시험은 새 표를 만들어 쓴다(다른 시험과 섞이지 않게). develop에서도 컴파일되도록 메모는 리플렉션으로 읽는다.
 */
class SpecUpKrakenTextParseCountTest {

  @Test
  void 후보를_모두_재도_글은_서로_다른_글마다_한_번만_푼다() throws Exception {
    var shared = SpecUpKrakenCopyFixtures.tables();
    var tables = new KrakenScoreEngine.Tables(shared.savedAt(), shared.tables());
    var scorer = new SpecUpKrakenScore(tables, SpecUpKrakenCopyFixtures.refine(), true);
    var sample = sample("l01");
    double base = KrakenScoreEngine.dealerScore(sample.input(), tables);
    long once = parsed(tables);
    assertThat(once).as("바탕 점수 한 번에 푼 글 수").isPositive();

    var context = new SpecUpKrakenScore.Context(sample.input(), base, null);
    assertThat(scoreAll(scorer, context, sample)).as("Δ를 낸 후보").isGreaterThan(20);
    long first = parsed(tables);
    assertThat(first - once).as("후보를 모두 잰 뒤 더 푼 글 수(연마 두 줄)").isBetween(0L, 2L);
    scoreAll(scorer, context, sample);
    assertThat(parsed(tables)).as("같은 후보를 다시 잰 뒤").isEqualTo(first);
  }

  private static int scoreAll(
      SpecUpKrakenScore scorer,
      SpecUpKrakenScore.Context context,
      SpecUpKrakenCopyFixtures.Sample sample)
      throws Exception {
    int scored = 0;
    for (var candidate : candidates(scorer, sample)) {
      var delta =
          candidate.edit() != null
              ? scorer.delta(context, candidate.edit())
              : scorer.delta(context, sample.loadout(), candidate.change());
      if (delta != null) scored++;
    }
    return scored;
  }

  /** 표가 가진 글 메모의 푼 횟수(리플렉션: develop의 표에는 메모가 없어 단언으로 실패한다). */
  private static long parsed(KrakenScoreEngine.Tables tables) throws Exception {
    var names =
        Arrays.stream(KrakenScoreEngine.Tables.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList();
    assertThat(names).as("표의 글 메모").contains("text");
    var memo = KrakenScoreEngine.Tables.class.getMethod("text").invoke(tables);
    var method = memo.getClass().getDeclaredMethod("parsed");
    method.setAccessible(true);
    return (long) method.invoke(memo);
  }
}
