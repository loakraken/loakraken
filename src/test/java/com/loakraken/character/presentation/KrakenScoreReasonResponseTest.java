package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.application.KrakenScoreService;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 크라켄 점수 응답의 이유 문장: 경우에 맞춘 문장(읽지 못한 부분)이 있으면 그것, 없으면 이유 코드의 문장(PM 총괄 11-30). */
class KrakenScoreReasonResponseTest {
  @Test
  void 읽지_못한_부분_문장이_있으면_그_문장을_준다() {
    var unreadable =
        new KrakenScoreService.KrakenScore(
            KrakenScoreService.Status.UNSUPPORTED,
            KrakenScoreService.Reason.CHARACTER_DATA_UNREADABLE,
            KrakenScoreService.Role.DEALER,
            null,
            null,
            List.of(),
            "v1",
            "팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");
    var response = CharacterResponse.KrakenScoreResponse.from(unreadable);
    assertThat(response.reasonCode()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(response.reason()).isEqualTo("팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");

    var negative =
        new KrakenScoreService.KrakenScore(
            KrakenScoreService.Status.UNSUPPORTED,
            KrakenScoreService.Reason.SCORE_UNAVAILABLE,
            KrakenScoreService.Role.DEALER,
            null,
            null,
            List.of(),
            "v1");
    assertThat(CharacterResponse.KrakenScoreResponse.from(negative).reason())
        .isEqualTo(KrakenScoreService.Reason.SCORE_UNAVAILABLE.text());
  }
}
