package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 점수 문맥이 바탕 입력의 요소 11개를 가지고 있어 후보가 다시 쓸 수 있다(PM 총괄 12-07 (5) 요소 다음). 팔찌 PR 위에서도 컴파일되도록 기록 칸을 리플렉션으로
 * 읽는다(팔찌 PR의 문맥에는 이 칸이 없어 단언으로 실패한다). 다시 쓴 값이 맞는지는 SpecUpKrakenFactorReuseTest가 본다.
 */
class SpecUpKrakenFactorContextTest {

  @Test
  void 점수_문맥이_바탕_요소를_가진다() {
    var names =
        Arrays.stream(SpecUpKrakenScore.Context.class.getRecordComponents())
            .map(RecordComponent::getName)
            .toList();
    assertThat(names).as("점수 문맥의 칸").contains("factors");
  }
}
