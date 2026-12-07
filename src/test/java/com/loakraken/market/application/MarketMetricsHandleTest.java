package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

/**
 * 시세 캐시·스냅숏 기억 카운터는 조합마다 처음 한 번만 찾고 다시 쓴다(정리 PR, PM 총괄 12-07). 계열 이름·태그·세는 값은 예전과 같고, 쓰지 않은 조합은 만들지
 * 않는다.
 */
class MarketMetricsHandleTest {

  /**
   * MarketMetrics가 부르는 registry.counter(이름, 태그...)를 부른 횟수. 스파이에 들어온 호출 가운데 그 모양(String, String[])만
   * 센다(안에서 이어 부르는 다른 counter는 세지 않음).
   */
  private static long lookups(SimpleMeterRegistry spy) {
    return Mockito.mockingDetails(spy).getInvocations().stream()
        .filter(i -> i.getMethod().getName().equals("counter"))
        .filter(
            i ->
                java.util.Arrays.equals(
                    i.getMethod().getParameterTypes(),
                    new Class<?>[] {String.class, String[].class}))
        .count();
  }

  @Test
  void 같은_조합은_한_번만_찾고_값은_예전처럼_센다() {
    var registry = Mockito.spy(new SimpleMeterRegistry());
    var metrics = new MarketMetrics(registry);
    for (int i = 0; i < 50; i++) {
      metrics.cache(MarketMetrics.Kind.RELIC_BOOKS, MarketMetrics.Outcome.HIT);
      metrics.cache(MarketMetrics.Kind.BOARD_SCAN, MarketMetrics.Outcome.MISS);
      metrics.snapshotMemo(MarketMetrics.Kind.RELIC_BOOKS, false);
      metrics.snapshotMemo(MarketMetrics.Kind.RELIC_BOOKS, true);
    }
    assertThat(lookups(registry)).as("조합 넷, 처음 한 번씩").isEqualTo(4L);
    assertThat(count(registry, "loakraken.market.cache.operations", "relic_books", "hit"))
        .isEqualTo(50);
    assertThat(count(registry, "loakraken.market.cache.operations", "board_scan", "miss"))
        .isEqualTo(50);
    assertThat(count(registry, "loakraken.market.snapshot_memo", "relic_books", "reused"))
        .isEqualTo(50);
    assertThat(count(registry, "loakraken.market.snapshot_memo", "relic_books", "parsed"))
        .isEqualTo(50);
    // 쓰지 않은 조합은 없다(예전처럼 처음 쓸 때 만듦).
    assertThat(registry.getMeters()).hasSize(4);
  }

  @Test
  void 모든_종류와_결과_조합이_제_이름과_태그로_간다() {
    var registry = new SimpleMeterRegistry();
    var metrics = new MarketMetrics(registry);
    for (var kind : MarketMetrics.Kind.values()) {
      for (var outcome : MarketMetrics.Outcome.values()) metrics.cache(kind, outcome);
      metrics.snapshotMemo(kind, true);
      metrics.snapshotMemo(kind, false);
    }
    for (var kind : MarketMetrics.Kind.values()) {
      var k = kind.name().toLowerCase(java.util.Locale.ROOT);
      for (var outcome : MarketMetrics.Outcome.values())
        assertThat(
                count(
                    registry,
                    "loakraken.market.cache.operations",
                    k,
                    outcome.name().toLowerCase(java.util.Locale.ROOT)))
            .as(kind + " " + outcome)
            .isEqualTo(1);
      assertThat(count(registry, "loakraken.market.snapshot_memo", k, "parsed")).isEqualTo(1);
      assertThat(count(registry, "loakraken.market.snapshot_memo", k, "reused")).isEqualTo(1);
    }
  }

  private static double count(
      SimpleMeterRegistry registry, String name, String kind, String outcome) {
    var counter = registry.find(name).tag("kind", kind).tag("outcome", outcome).counter();
    return counter == null ? -1 : counter.count();
  }
}
