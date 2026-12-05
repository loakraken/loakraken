package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * 젬 가공 횟수·1회 비용의 출처 문구(PM 총괄 12-06, 계산 검증 2026-12-06): 희귀·영웅의 가공 횟수와 900골드는 공식 가이드 「아크 그리드」 이미지에서
 * 확인했다. 고급의 1회 비용만 아직 공개 글 기준이다.
 */
class GemProcessingSourceCopyTest {
  @Test
  void 화면의_가정_문구는_공식_가이드를_출처로_적는다() {
    assertThat(GemRankingService.ASSUMPTIONS.get(0))
        .isEqualTo("가공 횟수(영웅 9 · 희귀 7)와 1회 900골드: 공식 가이드 「아크 그리드」 기준 값이에요.");
  }

  @Test
  void 가공_규칙_자료의_출처는_공식_가이드와_남은_공개_글_기준을_나눠_적는다() throws Exception {
    var json =
        new ClassPathResource("combat-power/ark-grid-gem-processing.json")
            .getContentAsString(StandardCharsets.UTF_8);
    assertThat(json)
        .contains(
            "가공 횟수(고급 5·희귀 7·영웅 9)와 희귀·영웅 1회 기본 비용 900골드는 공식 가이드 「아크 그리드」 이미지 기준(계산 검증 2026-12-06)."
                + " 고급 1회 900골드는 아직 공개 글 기준(계산 검증 G3, 2026-11-22).")
        .doesNotContain("공식 문서에 수치가 없어");
  }
}
