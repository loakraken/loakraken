package com.loakraken.refining.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.refining.domain.AdvancedRefineChain.Ancestor;
import com.loakraken.refining.domain.AdvancedRefineChain.Odds;
import com.loakraken.refining.domain.AdvancedRefineChain.Policy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 상급 재련 선조 표는 넣은 순서와 상관없이 선조 순서(열거 순서)로 돌고, 기대 턴 수는 비트까지 같다(PM 총괄 12-06). 기대 턴 수는 표를 도는 순서대로 가중 합을
 * 더하므로, 운영의 Map.copyOf처럼 도는 순서가 JVM마다 다른 맵이면 서버마다 마지막 자리가 갈리고 거의 같은 두 정책 가운데 고르는 쪽이 바뀔 수 있었다.
 */
class AdvancedRefineOddsOrderTest {
  private static Map<Ancestor, Double> table(Map<Ancestor, Double> source, boolean reversed) {
    var keys = new ArrayList<>(source.keySet());
    keys.sort(null);
    if (reversed) java.util.Collections.reverse(keys);
    var map = new LinkedHashMap<Ancestor, Double>();
    for (var key : keys) map.put(key, source.get(key));
    return map;
  }

  private static Odds odds(boolean reversed) {
    var base = AdvancedRefineChainTest.ODDS;
    return new Odds(
        base.outcome(),
        table(base.ancestorsLow(), reversed),
        table(base.ancestorsHigh(), reversed),
        table(base.enhanced(), reversed));
  }

  @Test
  void 선조_표는_넣은_순서와_상관없이_선조_순서로_돈다() {
    for (boolean reversed : new boolean[] {false, true}) {
      var odds = odds(reversed);
      for (var table : List.of(odds.ancestorsLow(), odds.ancestorsHigh(), odds.enhanced()))
        assertThat(List.copyOf(table.keySet())).isSortedAccordingTo(Enum::compareTo);
    }
  }

  @Test
  void 넣은_순서가_달라도_기대_턴_수는_비트까지_같다() {
    var forward = odds(false);
    var backward = odds(true);
    for (int band : new int[] {0, 20})
      for (var policy : Policy.family(band >= 20)) {
        var a = AdvancedRefineChain.expected(forward, band, 0, 1000, policy);
        var b = AdvancedRefineChain.expected(backward, band, 0, 1000, policy);
        assertThat(
                new long[] {
                  Double.doubleToRawLongBits(b.paid()),
                  Double.doubleToRawLongBits(b.free()),
                  Double.doubleToRawLongBits(b.ancestor()),
                  Double.doubleToRawLongBits(b.enhanced())
                })
            .as("band=%d policy=%s", band, policy)
            .containsExactly(
                Double.doubleToRawLongBits(a.paid()),
                Double.doubleToRawLongBits(a.free()),
                Double.doubleToRawLongBits(a.ancestor()),
                Double.doubleToRawLongBits(a.enhanced()));
      }
  }
}
