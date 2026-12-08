package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.KrakenScoreBracelet;
import com.loakraken.character.domain.KrakenScoreEngine;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 정리 PR(PM 총괄 12-07)의 모양: 요소용 팔찌 뺀 공격력만 재는 메서드, 한 번만 만드는 보주 식·치명 각인 표, 스톤 줄 Δ점수를 넘기는 길. develop에서도
 * 컴파일되도록 리플렉션으로 본다(develop에는 없어 단언으로 실패한다). 값이 예전과 같은지는
 * KrakenScoreSideFindsTest·SpecUpStoneScoresTest가 본다.
 */
class SpecUpSideFindsPresenceTest {

  @Test
  void 정리_PR의_메서드와_상수가_있다() {
    assertThat(names(KrakenScoreEngine.class.getDeclaredMethods()))
        .as("요소 계산용 공격력")
        .contains("attackNoBracelet");
    assertThat(
            Arrays.stream(KrakenScoreEngine.class.getDeclaredFields())
                .map(f -> f.getName())
                .toList())
        .as("보주 이름 식")
        .contains("ORB_20", "ORB_14");
    assertThat(
            Arrays.stream(KrakenScoreBracelet.class.getDeclaredFields())
                .map(f -> f.getName())
                .toList())
        .as("치명 각인 표")
        .contains("ADRENALINE_LEGEND", "DAGGER_RELIC", "DAGGER_STONE", "BLUNT_STONE");
    assertThat(
            Arrays.stream(SpecUpScoreCandidates.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("stone"))
                .map(Method::getParameterCount)
                .toList())
        .as("스톤 줄 Δ점수를 넘기는 stone")
        .contains(4);
  }

  private static java.util.List<String> names(Method[] methods) {
    return Arrays.stream(methods).map(Method::getName).toList();
  }
}
