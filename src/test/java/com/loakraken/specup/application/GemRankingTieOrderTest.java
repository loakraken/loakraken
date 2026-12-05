package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 젬 순위에서 값이 같은 줄은 코어 칸·젬 칸·젬 종류·정책·초기화(안 함 먼저)·목표 합 순서로 놓인다(PM 총괄 12-06). 전에는 줄을 만든 순서(요청의 정책·초기화
 * 순서)를 그대로 두어, 정책 순서만 다른 두 요청이 캐시를 함께 쓰면 먼저 들어온 요청의 순서가 보였다.
 */
class GemRankingTieOrderTest {
  private static GemRankingService.Row row(
      int slot,
      int gem,
      String type,
      String policy,
      boolean reset,
      int target,
      BigDecimal goldPerPercent) {
    return new GemRankingService.Row(
        0,
        slot,
        gem,
        "코어",
        null,
        type,
        "영웅",
        policy,
        reset,
        target,
        new BigDecimal("0.25"),
        BigDecimal.ONE,
        new BigDecimal("1.50"),
        List.of(),
        BigDecimal.ONE,
        BigDecimal.ONE,
        null,
        goldPerPercent,
        List.of());
  }

  /** 비용이 있는 줄(1% 골드·확률이 모두 같음)과 비용이 없는 줄(Δ% × 확률이 모두 같음)을 섞은 목록. */
  private static List<GemRankingService.Row> ties() {
    var policies = GemRankingService.Policy.values();
    var rows = new ArrayList<GemRankingService.Row>();
    for (var gold : new BigDecimal[] {new BigDecimal("1200"), null})
      for (int slot : new int[] {2, 0})
        for (int gem : new int[] {1, 0})
          for (var type : List.of("견고", "안정"))
            for (int p = policies.length - 1; p >= 0; p--)
              for (boolean reset : new boolean[] {true, false})
                for (int target : new int[] {9, 8})
                  rows.add(row(slot, gem, type, policies[p].name(), reset, target, gold));
    return rows;
  }

  private static List<GemRankingService.Row> sorted(List<GemRankingService.Row> rows) {
    var out = new ArrayList<>(rows);
    out.sort(GemRankingService.ORDER);
    return out;
  }

  @Test
  void 값이_같은_줄은_넣은_순서와_상관없이_같은_순서로_놓인다() {
    var forward = ties();
    var backward = new ArrayList<>(forward);
    Collections.reverse(backward);
    var shuffled = new ArrayList<>(forward);
    Collections.shuffle(shuffled, new java.util.Random(20261206L));
    assertThat(sorted(backward)).isEqualTo(sorted(forward));
    assertThat(sorted(shuffled)).isEqualTo(sorted(forward));
  }

  @Test
  void 동점은_코어_칸_젬_칸_종류_정책_초기화_목표_합_순서다() {
    var policies = GemRankingService.Policy.values();
    var order = sorted(ties());
    // 비용이 있는 줄이 먼저, 그 안에서 코어 0의 젬 0, 종류 이름순, 정책 이름순, 초기화 안 함 먼저, 목표 합 작은 쪽.
    var first = order.get(0);
    assertThat(first.goldPerPercent()).isNotNull();
    assertThat(List.of(first.slotIndex(), first.gemIndex())).containsExactly(0, 0);
    assertThat(first.gemType()).isEqualTo("견고");
    assertThat(first.policy())
        .isEqualTo(
            java.util.Arrays.stream(policies).map(Enum::name).sorted().findFirst().orElseThrow());
    assertThat(first.reset()).isFalse();
    assertThat(first.targetTotal()).isEqualTo(8);
    var second = order.get(1);
    assertThat(List.of(second.slotIndex(), second.gemIndex(), second.targetTotal()))
        .containsExactly(0, 0, 9);
    assertThat(second.reset()).isFalse();
    assertThat(order.get(2).reset()).isTrue();
    var last = order.get(order.size() - 1);
    assertThat(last.goldPerPercent()).isNull();
    assertThat(List.of(last.slotIndex(), last.gemIndex(), last.targetTotal()))
        .containsExactly(2, 1, 9);
    assertThat(last.gemType()).isEqualTo("안정");
    assertThat(last.reset()).isTrue();
  }
}
