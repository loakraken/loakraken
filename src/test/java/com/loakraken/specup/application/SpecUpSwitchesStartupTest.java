package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.application.CombatPowerGuard;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.ConversionFailedException;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;

/**
 * 스펙업 스위치는 api가 시작할 때 한 번 읽는다(PM 총괄 12-07 S12). 작은 맥락(ApplicationContextRunner)에 스펙업 서비스와 막기 객체만 올려
 * 본다.
 *
 * <ul>
 *   <li>참·거짓으로 읽을 수 없는 값이면 맥락이 뜨지 않는다(빠른 실패).
 *   <li>기본값이 아닌 값 한 벌이 시작할 때 읽힌다.
 *   <li>뜬 뒤 설정 원천을 더해도 스위치는 그대로다(다시 읽기는 시험 전용).
 * </ul>
 */
class SpecUpSwitchesStartupTest {

  /** 생성자는 값만 둔다. 스위치 읽기에는 설정과 막기 객체만 쓴다. */
  @Configuration(proxyBeanMethods = false)
  static class Beans {
    @Bean
    MeterRegistry meters() {
      return new SimpleMeterRegistry();
    }

    @Bean
    CombatPowerGuard guard(Environment environment, MeterRegistry meters) {
      return new CombatPowerGuard(environment, meters);
    }

    @Bean
    SpecUpService specUp(Environment environment, MeterRegistry meters) {
      return new SpecUpService(
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          null,
          true,
          false,
          environment,
          meters);
    }
  }

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(Beans.class);

  @ParameterizedTest
  @ValueSource(
      strings = {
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
        "combat-power.raw-shape-guard.enforce"
      })
  void 참_거짓으로_읽을_수_없는_값이면_시작하지_않는다(String key) {
    runner
        .withPropertyValues(key + "=maybe")
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(context.getStartupFailure())
                  .hasRootCauseInstanceOf(IllegalArgumentException.class);
              var failure = context.getStartupFailure();
              while (failure != null && !(failure instanceof ConversionFailedException))
                failure = failure.getCause();
              assertThat(failure).as(key).isInstanceOf(ConversionFailedException.class);
            });
  }

  @Test
  void 기본값이_아닌_값_한_벌을_시작할_때_읽는다() {
    runner
        .withPropertyValues(
            "spec-up.arm-guard.enabled=false",
            "spec-up.advanced-refine-cost.enabled=true",
            "spec-up.polish-cp.enabled=true",
            "spec-up.stone-cp.enabled=true",
            "spec-up.avatar-grade.enabled=true",
            "spec-up.karma-cp.enabled=true",
            "spec-up.polish-path.enabled=true",
            "spec-up.support-order.enabled=true",
            "spec-up.core-path.enabled=true",
            "spec-up.removed-kinds=POLISH,KARMA_LEVEL",
            "combat-power.kill.spec-up=true",
            "combat-power.raw-shape-guard.enforce=true")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var sw = context.getBean(SpecUpService.class).switches();
              assertThat(sw.armGuard()).isFalse();
              assertThat(sw.advancedRefineCost()).isTrue();
              assertThat(sw.polishCp()).isTrue();
              assertThat(sw.stoneCp()).isTrue();
              assertThat(sw.avatarGrade()).isTrue();
              assertThat(sw.karmaCp()).isTrue();
              assertThat(sw.polishPath()).isTrue();
              assertThat(sw.supportOrder()).isTrue();
              assertThat(sw.corePath()).isTrue();
              assertThat(sw.removed().kinds()).isEqualTo(Set.of("POLISH", "KARMA_LEVEL"));
              assertThat(sw.guard())
                  .isEqualTo(
                      new CombatPowerGuard.Read(CombatPowerGuard.Surface.SPEC_UP, true, true));
            });
  }

  @Test
  void 뜬_뒤_설정_원천을_더해도_스위치는_시작할_때_값이다() {
    runner.run(
        context -> {
          var specUp = context.getBean(SpecUpService.class);
          var atStart = specUp.switches();
          assertThat(atStart.armGuard()).isTrue();
          ((ConfigurableEnvironment) context.getEnvironment())
              .getPropertySources()
              .addFirst(
                  new MapPropertySource(
                      "late",
                      Map.of(
                          "spec-up.arm-guard.enabled", "false",
                          "combat-power.kill.spec-up", "true")));
          assertThat(specUp.switches()).isSameAs(atStart);
          // 시험 전용 다시 읽기만 새 값을 본다.
          specUp.rebindSwitchesForTest();
          assertThat(specUp.switches().armGuard()).isFalse();
          assertThat(specUp.switches().guard().killed()).isTrue();
        });
  }
}
