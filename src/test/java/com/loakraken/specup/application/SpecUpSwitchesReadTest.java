package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.character.application.CombatPowerGuard;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.mock.env.MockEnvironment;

/** 시작할 때 읽는 스펙업 스위치(PM 총괄 12-07 S12): 이름·기본값·해석이 S8의 요청마다 읽기와 같고, 읽을 수 없는 값이면 시작이 실패한다. */
class SpecUpSwitchesReadTest {

  private static final List<String> BOOLEAN_KEYS =
      List.of(
          "spec-up.arm-guard.enabled",
          "spec-up.advanced-refine-cost.enabled",
          "spec-up.polish-cp.enabled",
          "spec-up.stone-cp.enabled",
          "spec-up.avatar-grade.enabled",
          "spec-up.karma-cp.enabled",
          "spec-up.polish-path.enabled",
          "spec-up.support-order.enabled",
          "spec-up.core-path.enabled",
          "combat-power.kill.spec-up",
          "combat-power.raw-shape-guard.enforce");

  private static SpecUpSwitches read(MockEnvironment environment) {
    return SpecUpService.readSwitches(
        environment, new CombatPowerGuard(environment, new SimpleMeterRegistry()));
  }

  @Test
  void 값이_없으면_기본값이다_완갑만_켜짐() {
    var sw = read(new MockEnvironment());
    assertThat(sw.armGuard()).isTrue();
    assertThat(sw.advancedRefineCost()).isFalse();
    assertThat(sw.polishCp()).isFalse();
    assertThat(sw.stoneCp()).isFalse();
    assertThat(sw.avatarGrade()).isFalse();
    assertThat(sw.karmaCp()).isFalse();
    assertThat(sw.polishPath()).isFalse();
    assertThat(sw.supportOrder()).isFalse();
    assertThat(sw.corePath()).isFalse();
    assertThat(sw.removed()).isEqualTo(SpecUpRemovedKinds.NONE);
    assertThat(sw.guard())
        .isEqualTo(new CombatPowerGuard.Read(CombatPowerGuard.Surface.SPEC_UP, false, false));
  }

  @Test
  void 막기_객체가_없으면_끄기와_막기는_꺼짐이다() {
    var environment =
        new MockEnvironment()
            .withProperty("combat-power.kill.spec-up", "true")
            .withProperty("combat-power.raw-shape-guard.enforce", "true");
    assertThat(SpecUpService.readSwitches(environment, null).guard())
        .isEqualTo(CombatPowerGuard.Read.open(CombatPowerGuard.Surface.SPEC_UP));
  }

  @Test
  void 기본값이_아닌_값을_모두_읽는다() {
    var environment = new MockEnvironment();
    environment.setProperty("spec-up.arm-guard.enabled", "false");
    for (var key : BOOLEAN_KEYS)
      if (!key.equals("spec-up.arm-guard.enabled")) environment.setProperty(key, "true");
    environment.setProperty("spec-up.removed-kinds", " POLISH , KARMA_LEVEL,모름 ");
    var sw = read(environment);
    assertThat(
            List.of(
                sw.armGuard(),
                sw.advancedRefineCost(),
                sw.polishCp(),
                sw.stoneCp(),
                sw.avatarGrade(),
                sw.karmaCp(),
                sw.polishPath(),
                sw.supportOrder(),
                sw.corePath(),
                sw.guard().killed(),
                sw.guard().enforced()))
        .containsExactly(false, true, true, true, true, true, true, true, true, true, true);
    assertThat(sw.removed().kinds()).isEqualTo(Set.of("POLISH", "KARMA_LEVEL"));
    assertThat(sw.removed().ignored()).containsExactly("모름");
  }

  /** Spring이 참·거짓으로 읽는 다른 표기(on/off, yes/no, 1/0)도 S8과 같이 읽는다. */
  @ParameterizedTest
  @ValueSource(strings = {"on", "yes", "1", "TRUE"})
  void 켬의_다른_표기도_켬이다(String value) {
    for (var key : BOOLEAN_KEYS) {
      var environment = new MockEnvironment().withProperty(key, value);
      var on = read(environment);
      var off = read(new MockEnvironment().withProperty(key, "off"));
      assertThat(flag(on, key)).as(key).isTrue();
      assertThat(flag(off, key)).as(key).isFalse();
    }
  }

  /** 끔의 다른 표기(no/0/FALSE/off)도 S8과 같이 끔이다. 기본값이 켬인 완갑 스위치도 끔이 된다. */
  @ParameterizedTest
  @ValueSource(strings = {"no", "0", "FALSE", "off"})
  void 끔의_다른_표기도_끔이다(String value) {
    for (var key : BOOLEAN_KEYS)
      assertThat(flag(read(new MockEnvironment().withProperty(key, value)), key)).as(key).isFalse();
  }

  /** 앞뒤 공백은 무시한다(S8과 같음). */
  @Test
  void 앞뒤_공백이_있는_켬도_켬이다() {
    for (var key : BOOLEAN_KEYS)
      assertThat(flag(read(new MockEnvironment().withProperty(key, " YES ")), key))
          .as(key)
          .isTrue();
  }

  /** 빈 값은 값이 없을 때와 같이 기본값이다(완갑만 켬). */
  @ParameterizedTest
  @ValueSource(strings = {"", "  "})
  void 빈_값이면_기본값이다(String value) {
    for (var key : BOOLEAN_KEYS)
      assertThat(flag(read(new MockEnvironment().withProperty(key, value)), key))
          .as(key)
          .isEqualTo(key.equals("spec-up.arm-guard.enabled"));
  }

  /** 지금 코드가 요청에서 거절할 값은 시작할 때 거절한다(빠른 실패). */
  @ParameterizedTest
  @ValueSource(strings = {"maybe", "enabled", "2", "tru", "y"})
  void 참_거짓으로_읽을_수_없는_값이면_읽기가_실패한다(String value) {
    for (var key : BOOLEAN_KEYS)
      assertThatThrownBy(() -> read(new MockEnvironment().withProperty(key, value)))
          .as(key)
          .isInstanceOf(ConversionFailedException.class);
  }

  private static boolean flag(SpecUpSwitches sw, String key) {
    return switch (key) {
      case "spec-up.arm-guard.enabled" -> sw.armGuard();
      case "spec-up.advanced-refine-cost.enabled" -> sw.advancedRefineCost();
      case "spec-up.polish-cp.enabled" -> sw.polishCp();
      case "spec-up.stone-cp.enabled" -> sw.stoneCp();
      case "spec-up.avatar-grade.enabled" -> sw.avatarGrade();
      case "spec-up.karma-cp.enabled" -> sw.karmaCp();
      case "spec-up.polish-path.enabled" -> sw.polishPath();
      case "spec-up.support-order.enabled" -> sw.supportOrder();
      case "spec-up.core-path.enabled" -> sw.corePath();
      case "combat-power.kill.spec-up" -> sw.guard().killed();
      case "combat-power.raw-shape-guard.enforce" -> sw.guard().enforced();
      default -> throw new AssertionError(key);
    };
  }
}
