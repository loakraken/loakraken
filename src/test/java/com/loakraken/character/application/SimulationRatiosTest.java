package com.loakraken.character.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * 계산 모델 하나의 단계 기억(PM 총괄 12-08 컷 2). 같은 장비·같은 앞 상태 번호·같은 효과(값으로 같음)면 한 번만 계산하고 같은 번호의 다음 상태를 준다. 다른
 * 장비나 번호 없는 앞 상태에서는 기억을 쓰지 않고, 한도가 차면 더 넣지 않으며 있던 것은 지우지 않는다. 시험용 확인 기억은 꺼낼 때마다 다시 계산해 다르면 실패한다.
 */
class SimulationRatiosTest {
  private record Effect(int value) {}

  private final AtomicInteger calls = new AtomicInteger();

  private Supplier<CombatPowerSimulationService.Ratios.Step> made(String state, BigDecimal ratio) {
    return () -> {
      calls.incrementAndGet();
      return new CombatPowerSimulationService.Ratios.Step(-1, state, null, ratio);
    };
  }

  private static CombatPowerSimulationService.Ratios ratios(int cap) {
    return new CombatPowerSimulationService.Ratios(null, null, null, cap, false);
  }

  private static final int ROOT = CombatPowerSimulationService.Ratios.ROOT;

  @Test
  void 같은_앞_상태와_같은_효과면_한_번만_계산하고_같은_번호를_준다() {
    var ratios = ratios(10);
    var loadout = new Object();

    var first = ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.TWO));
    // 값이 같은 다른 효과 객체도 같은 효과다.
    var again = ratios.step(loadout, ROOT, new Effect(1), made("b", BigDecimal.TEN));

    assertThat(again).isSameAs(first);
    assertThat(first.node()).isPositive();
    assertThat(first.state()).isEqualTo("a");
    assertThat(first.ratio()).isEqualTo(BigDecimal.TWO);
    assertThat(calls).hasValue(1);
    assertThat(ratios.computed()).isEqualTo(1);
    assertThat(ratios.hits()).isEqualTo(1);
    assertThat(ratios.size()).isEqualTo(1);
  }

  @Test
  void 앞_상태가_다르면_같은_효과도_따로_계산한다() {
    var ratios = ratios(10);
    var loadout = new Object();
    var first = ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.ONE));

    var second = ratios.step(loadout, first.node(), new Effect(1), made("aa", BigDecimal.TWO));
    var third = ratios.step(loadout, second.node(), new Effect(2), made("aab", BigDecimal.TEN));

    assertThat(second.state()).isEqualTo("aa");
    assertThat(java.util.List.of(first.node(), second.node(), third.node()))
        .doesNotHaveDuplicates()
        .allMatch(node -> node > ROOT);
    assertThat(calls).hasValue(3);
  }

  @Test
  void 계산할_수_없는_단계도_기억한다() {
    var ratios = ratios(10);
    var loadout = new Object();

    assertThat(ratios.step(loadout, ROOT, new Effect(1), made("a", null)).ratio()).isNull();
    assertThat(ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.ONE)).ratio())
        .isNull();

    assertThat(calls).hasValue(1);
  }

  @Test
  void 처음과_다른_장비로_부르면_기억을_쓰지_않는다() {
    var ratios = ratios(10);
    var first = new Object();
    var other = new Object();
    ratios.step(first, ROOT, new Effect(1), made("a", BigDecimal.ONE));

    var foreign = ratios.step(other, ROOT, new Effect(1), made("x", BigDecimal.TWO));
    var mine = ratios.step(first, ROOT, new Effect(1), made("b", BigDecimal.TEN));

    assertThat(foreign.state()).isEqualTo("x");
    assertThat(foreign.node()).isEqualTo(-1);
    assertThat(mine.state()).isEqualTo("a");
    assertThat(calls).hasValue(2);
    assertThat(ratios.size()).isEqualTo(1);
  }

  @Test
  void 장비가_없으면_기억을_쓰지_않고_주인도_되지_않는다() {
    var ratios = ratios(10);
    var loadout = new Object();

    var none = ratios.step(null, ROOT, new Effect(1), made("a", BigDecimal.ONE));
    var noneAgain = ratios.step(null, ROOT, new Effect(1), made("b", BigDecimal.ONE));
    var mine = ratios.step(loadout, ROOT, new Effect(1), made("c", BigDecimal.TWO));
    var mineAgain = ratios.step(loadout, ROOT, new Effect(1), made("d", BigDecimal.TEN));

    assertThat(none.node()).isEqualTo(-1);
    assertThat(noneAgain.state()).isEqualTo("b");
    assertThat(noneAgain.node()).isEqualTo(-1);
    assertThat(mine.state()).isEqualTo("c");
    assertThat(mine.node()).isPositive();
    assertThat(mineAgain).isSameAs(mine);
    assertThat(calls).hasValue(3);
    assertThat(ratios.size()).isEqualTo(1);
  }

  @Test
  void 번호_없는_앞_상태에서는_기억을_쓰지_않는다() {
    var ratios = ratios(10);
    var loadout = new Object();

    ratios.step(loadout, -1, new Effect(1), made("a", BigDecimal.ONE));
    var again = ratios.step(loadout, -1, new Effect(1), made("b", BigDecimal.ONE));

    assertThat(again.state()).isEqualTo("b");
    assertThat(again.node()).isEqualTo(-1);
    assertThat(calls).hasValue(2);
    assertThat(ratios.size()).isZero();
  }

  @Test
  void 한도가_차면_번호_없이_계산하고_있던_것은_지우지_않는다() {
    var ratios = ratios(2);
    var loadout = new Object();
    var one = ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.ONE));
    var two = ratios.step(loadout, ROOT, new Effect(2), made("b", BigDecimal.TWO));

    var three = ratios.step(loadout, ROOT, new Effect(3), made("c", BigDecimal.TEN));
    var threeAgain = ratios.step(loadout, ROOT, new Effect(3), made("c", BigDecimal.TEN));

    assertThat(three.node()).isEqualTo(-1);
    assertThat(threeAgain.node()).isEqualTo(-1);
    assertThat(ratios.step(loadout, ROOT, new Effect(1), made("z", null))).isSameAs(one);
    assertThat(ratios.step(loadout, ROOT, new Effect(2), made("z", null))).isSameAs(two);
    assertThat(calls).hasValue(4);
    assertThat(ratios.size()).isEqualTo(2);
  }

  @Test
  void 확인_기억은_꺼낼_때마다_다시_계산해_다르면_실패한다() {
    var ratios = CombatPowerSimulationService.Ratios.checked(null, null, null);
    var loadout = new Object();
    ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.ONE));

    ratios.step(loadout, ROOT, new Effect(1), made("a", BigDecimal.ONE));
    assertThat(calls).hasValue(2);
    assertThatThrownBy(
            () -> ratios.step(loadout, ROOT, new Effect(1), made("a", new BigDecimal("1.0"))))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> ratios.step(loadout, ROOT, new Effect(1), made("b", BigDecimal.ONE)))
        .isInstanceOf(IllegalStateException.class);
  }
}
