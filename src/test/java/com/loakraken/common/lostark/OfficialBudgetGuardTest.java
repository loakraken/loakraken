package com.loakraken.common.lostark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * 공식 한도 300 대비 시작 검사(보안 12-05): 분당 예산은 285(300의 95%), 동시 호출은 16을 넘지 못하고, 사용자 몫을 남기는 예약은 예산보다 작고 기능
 * 몫은 예산 이하여야 한다. 아니면 시작하지 않는다.
 */
class OfficialBudgetGuardTest {
  private static LostArkProperties properties(int perMinute, int concurrency) {
    return new LostArkProperties(
        URI.create("https://example.test"),
        "",
        Duration.ofSeconds(3),
        Duration.ofSeconds(5),
        perMinute,
        concurrency,
        Duration.ofMinutes(5));
  }

  @Test
  void 예산과_동시_호출에는_상한이_있다() {
    assertThatCode(() -> properties(285, 16)).doesNotThrowAnyException();
    assertThatThrownBy(() -> properties(286, 4)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> properties(90, 17)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> properties(0, 4)).isInstanceOf(IllegalArgumentException.class);
    // 동시 호출 경계: 1·16은 받고 0·17은 거절한다.
    assertThatCode(() -> properties(90, 1)).doesNotThrowAnyException();
    assertThatThrownBy(() -> properties(90, 0)).isInstanceOf(IllegalArgumentException.class);
  }

  /** 실제로 앱을 띄울 때도(설정 바인딩 + 시작 검사) 맞지 않는 값이면 시작하지 않는다(코드 리뷰 #1339 P3). 끄는 설정을 넣어도 마찬가지다. */
  @Test
  void 앱_시작에서도_맞지_않는_값이면_뜨지_않는다() {
    var runner =
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withUserConfiguration(Boot.class);
    runner.run(context -> assertThat(context).hasNotFailed());
    for (var bad :
        java.util.List.of(
            "lostark.requests-per-minute=286",
            "lostark.max-concurrent-requests=17",
            "stats.collector.reserve=90",
            "market.gem-filter.quota-per-minute=91",
            "market.volume-warmup.max-calls-per-day=21601",
            "market.warmup.boot-pass.max-calls-per-day=-1"))
      runner
          .withPropertyValues(bad, "lostark.budget-guard.enabled=false")
          .run(context -> assertThat(context).as(bad).hasFailed());
  }

  @org.springframework.boot.context.properties.EnableConfigurationProperties(
      LostArkProperties.class)
  @org.springframework.context.annotation.Import(OfficialBudgetGuard.class)
  static class Boot {}

  @Test
  void 기본값과_승인된_두_단계는_시작한다() {
    // 지금(90), 1단계(180), 2단계(270, 수집기 예약 120·기능 몫 올림).
    assertThatCode(() -> OfficialBudgetGuard.check(90, name -> null)).doesNotThrowAnyException();
    assertThatCode(() -> OfficialBudgetGuard.check(180, name -> null)).doesNotThrowAnyException();
    // PM 총괄 12-05 1단계: 180, 수집기 2s·예약 80, 재료 72, 장신구 40, 보석 20, 예열 30, 거래량 30.
    var step1 =
        Map.of(
            "stats.collector.reserve", 80,
            "lostark.client-limit.material-search-all-per-minute", 72,
            "market.auction-search.quota-per-minute", 40,
            "market.gem-filter.quota-per-minute", 20,
            "market.warmup.max-calls-per-minute", 30,
            "market.volume-warmup.max-calls-per-minute", 30);
    assertThatCode(() -> OfficialBudgetGuard.check(180, step1::get)).doesNotThrowAnyException();
    var step2 =
        Map.of(
            "stats.collector.reserve", 120,
            "lostark.client-limit.material-search-all-per-minute", 108,
            "market.auction-search.quota-per-minute", 40,
            "market.gem-filter.quota-per-minute", 20,
            "market.warmup.max-calls-per-minute", 30,
            "market.volume-warmup.max-calls-per-minute", 30);
    assertThatCode(() -> OfficialBudgetGuard.check(270, step2::get)).doesNotThrowAnyException();
  }

  @Test
  void 예약이_예산_이상이거나_몫이_예산을_넘으면_시작하지_않는다() {
    // 수집기 예약 120을 예산 90에 넣으면(2단계 값을 1단계 전에 넣은 실수) 수집기가 한 번도 부르지 못한다.
    assertThatThrownBy(
            () -> OfficialBudgetGuard.check(90, Map.of("stats.collector.reserve", 120)::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("stats.collector.reserve");
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("lostark.client-limit.material-search-all-per-minute", 108)::get))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(90, Map.of("market.gem-filter.quota-per-minute", 0)::get))
        .isInstanceOf(IllegalStateException.class);
    // 코드에 고정된 예약 40보다 예산이 작으면 예열이 한 번도 부르지 못한다.
    assertThatThrownBy(() -> OfficialBudgetGuard.check(40, name -> null))
        .isInstanceOf(IllegalStateException.class);
  }

  /** 코드 리뷰 #1339 P3: 검사를 끄는 설정은 없다(운영에서 꺼지지 않게). 예산을 일부러 작게 둔 시험은 검사 빈을 바꿔 끼운다. */
  @Test
  void 시작할_때_환경_값으로_검사하고_끄는_설정은_없다() {
    var environment = new MockEnvironment().withProperty("stats.collector.reserve", "120");
    assertThatThrownBy(() -> new OfficialBudgetGuard(environment, properties(90, 4)))
        .isInstanceOf(IllegalStateException.class);
    environment.setProperty("lostark.budget-guard.enabled", "false");
    assertThatThrownBy(() -> new OfficialBudgetGuard(environment, properties(90, 4)))
        .isInstanceOf(IllegalStateException.class);
  }

  /** 경계(코드 리뷰 #1339 P3): 예약은 예산 미만(같으면 거절), 몫은 예산 이하(같으면 통과, 넘으면 거절). */
  @Test
  void 예약과_몫의_경계() {
    assertThatCode(() -> OfficialBudgetGuard.check(90, Map.of("stats.collector.reserve", 89)::get))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () -> OfficialBudgetGuard.check(90, Map.of("stats.collector.reserve", 90)::get))
        .isInstanceOf(IllegalStateException.class);
    assertThatCode(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.auction-search.quota-per-minute", 90)::get))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.auction-search.quota-per-minute", 91)::get))
        .isInstanceOf(IllegalStateException.class);
  }

  /**
   * 하루 상한의 위쪽 경계(보안 #1339·#1341 메모): 거래량 예열과 첫 판의 하루 상한은 자기 분당 상한 × 1,440(하루 분 수)을 넘지 못한다. 넘는 값은 하루
   * 상한이 아무 일도 하지 않는 오타다.
   */
  @Test
  void 하루_상한은_분당_상한_곱하기_하루_분_수를_넘지_못한다() {
    assertThatCode(() -> OfficialBudgetGuard.check(90, name -> null)).doesNotThrowAnyException();
    assertThatCode(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.volume-warmup.max-calls-per-day", 15 * 1440)::get))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.volume-warmup.max-calls-per-day", 15 * 1440 + 1)::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("market.volume-warmup.max-calls-per-day");
    // 분당 상한을 올리면 하루 상한도 그만큼 올릴 수 있다.
    assertThatCode(
            () ->
                OfficialBudgetGuard.check(
                    90,
                    Map.of(
                            "market.volume-warmup.max-calls-per-minute",
                            30,
                            "market.volume-warmup.max-calls-per-day",
                            30 * 1440)
                        ::get))
        .doesNotThrowAnyException();
    assertThatCode(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.warmup.boot-pass.max-calls-per-day", 15 * 1440)::get))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.warmup.boot-pass.max-calls-per-day", 15 * 1440 + 1)::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("market.warmup.boot-pass.max-calls-per-day");
    // 하루 상한마다 자기 분당 상한만 따른다(코드 리뷰 #1350 nit): 첫 판은 예열 분당 상한, 거래량 예열은 거래량 분당 상한.
    assertThatCode(
            () ->
                OfficialBudgetGuard.check(
                    90,
                    Map.of(
                            "market.warmup.max-calls-per-minute",
                            30,
                            "market.warmup.boot-pass.max-calls-per-day",
                            15 * 1440 + 1)
                        ::get))
        .doesNotThrowAnyException();
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90,
                    Map.of(
                            "market.volume-warmup.max-calls-per-minute",
                            30,
                            "market.warmup.boot-pass.max-calls-per-day",
                            15 * 1440 + 1)
                        ::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("market.warmup.boot-pass.max-calls-per-day");
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90,
                    Map.of(
                            "market.warmup.max-calls-per-minute",
                            30,
                            "market.volume-warmup.max-calls-per-day",
                            15 * 1440 + 1)
                        ::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("market.volume-warmup.max-calls-per-day");
    // 음수는 '< 0'으로 알린다.
    assertThatThrownBy(
            () ->
                OfficialBudgetGuard.check(
                    90, Map.of("market.warmup.boot-pass.max-calls-per-day", -1)::get))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("market.warmup.boot-pass.max-calls-per-day=-1 < 0");
  }
}
