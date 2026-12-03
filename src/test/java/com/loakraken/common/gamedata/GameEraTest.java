package com.loakraken.common.gamedata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.Test;

/** 데이터 시기 값(2부 대비 12-04): 설정은 숫자 1..HIGHEST만, 아니면 시작하지 않는다. 요청 era는 숫자 1..지금 시기만, 아니면 고정된 400이다. */
class GameEraTest {
  @Test
  void 설정은_1과_2만_받고_지표로_보인다() {
    var registry = new SimpleMeterRegistry();
    assertThat(new GameEra("1", registry).current()).isEqualTo(1);
    var second = new GameEra(" 2 ", new SimpleMeterRegistry());
    assertThat(second.current()).isEqualTo(2);
    assertThat(registry.get("loakraken.game.era").gauge().value()).isEqualTo(1.0);
  }

  @Test
  void 빈_값_오타_범위_밖이면_시작하지_않는다() {
    for (var value : new String[] {null, "", " ", "0", "3", "-1", "+1", "1.0", "one", "007"})
      assertThatThrownBy(() -> new GameEra(value, new SimpleMeterRegistry()))
          .as("game.era=" + value)
          .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void 요청_era는_없으면_지금_시기이고_숫자_1부터_지금_시기까지만_받는다() {
    var era = GameEra.of(2);
    assertThat(era.requested(null)).isEqualTo(2);
    assertThat(era.requested("1")).isEqualTo(1);
    assertThat(era.requested("2")).isEqualTo(2);
    for (var value : new String[] {"", "0", "3", "-1", "+1", " 1", "1 ", "1.0", "x", "99999999999"})
      assertThatThrownBy(() -> era.requested(value))
          .as("era=" + value)
          .isInstanceOf(ConstraintViolationException.class);
    // 개편 전에는 지난 시기가 없다: 2는 아직 없는 시기라 400.
    assertThatThrownBy(() -> GameEra.FIRST.requested("2"))
        .isInstanceOf(ConstraintViolationException.class);
  }
}
