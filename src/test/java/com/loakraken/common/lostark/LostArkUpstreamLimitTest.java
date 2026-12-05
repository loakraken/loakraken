package com.loakraken.common.lostark;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 공식 응답의 분당 한도 헤더(X-RateLimit-Limit)는 지표로만 남긴다(보안 12-05). 숫자만 받고 1~100,000 밖이나 숫자가 아닌 값(소수점, 공백,
 * 부호)은 0(못 봄)으로 본다(코드 리뷰 #1339 P3 경계).
 */
class LostArkUpstreamLimitTest {
  @Test
  void 한도_헤더는_1부터_100000까지의_숫자만_받는다() {
    assertThat(LostArkRequestGate.upstreamLimit("300")).isEqualTo(300);
    assertThat(LostArkRequestGate.upstreamLimit("1")).isEqualTo(1);
    assertThat(LostArkRequestGate.upstreamLimit("100000")).isEqualTo(100_000);
    assertThat(LostArkRequestGate.upstreamLimit("100001")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("1234567")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("0")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("300.0")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit(" 300")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("300 ")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("-1")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("+300")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit("")).isZero();
    assertThat(LostArkRequestGate.upstreamLimit(null)).isZero();
  }
}
