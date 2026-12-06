package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 아바타 등급 줄의 점수 입력 편집(PM 총괄·계산 검증 12-04): avatar.avatarStats를 (목표 % − 지금 %)만큼 바꾼다. 점수 입력의 합이 시뮬레이터가
 * 읽은 네 부위 합과 0.01 넘게 다르면 바꾸지 않는다(덧입기만 있는 부위 등, 지금 값에서 잴 수 없음). 딜러·서포터 공식이 같은 칸을 읽으므로 편집은 하나다.
 */
class SpecUpKrakenScoreAvatarTest {
  private final JsonMapper mapper = new JsonMapper();

  private ObjectNode input(double avatarStats) {
    var input = mapper.createObjectNode();
    input.putObject("avatar").put("avatarStats", avatarStats);
    return input;
  }

  @Test
  void 합이_같으면_그_부위의_목표에서_지금을_뺀_만큼_바꾼다() {
    var copy = input(5.5);
    assertThat(SpecUpKrakenScore.avatar(copy, new SpecUpKrakenScore.Avatar(1.5, 5.5))).isTrue();
    assertThat(copy.at("/avatar/avatarStats").asDouble()).isEqualTo(7.0);
    var down = input(8.0);
    assertThat(SpecUpKrakenScore.avatar(down, new SpecUpKrakenScore.Avatar(-1.0, 8.0))).isTrue();
    assertThat(down.at("/avatar/avatarStats").asDouble()).isEqualTo(7.0);
  }

  @Test
  void 합이_다르면_바꾸지_않고_입력이_없어도_바꾸지_않는다() {
    // 덧입기만 있는 부위: 점수 입력은 겉 아바타 1%를 세고(7%), 시뮬레이터는 0%로 읽는다(6%).
    var copy = input(7.0);
    assertThat(SpecUpKrakenScore.avatar(copy, new SpecUpKrakenScore.Avatar(1.0, 6.0))).isFalse();
    assertThat(copy.at("/avatar/avatarStats").asDouble()).isEqualTo(7.0);
    assertThat(
            SpecUpKrakenScore.avatar(
                mapper.createObjectNode(), new SpecUpKrakenScore.Avatar(1.0, 0.0)))
        .isFalse();
    // 0.01 안은 같다(소수 표기 차).
    assertThat(SpecUpKrakenScore.avatarMatches(5.5, 5.505)).isTrue();
    assertThat(SpecUpKrakenScore.avatarMatches(5.5, 5.52)).isFalse();
  }
}
