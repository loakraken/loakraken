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
  }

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

  @Test
  void 시작할_때_환경_값으로_검사하고_시험만_끌_수_있다() {
    var environment = new MockEnvironment().withProperty("stats.collector.reserve", "120");
    assertThatThrownBy(() -> new OfficialBudgetGuard(environment, properties(90, 4)))
        .isInstanceOf(IllegalStateException.class);
    environment.setProperty("lostark.budget-guard.enabled", "false");
    assertThatCode(() -> new OfficialBudgetGuard(environment, properties(90, 4)))
        .doesNotThrowAnyException();
    assertThat(new MockEnvironment().getProperty("lostark.budget-guard.enabled")).isNull();
  }
}
