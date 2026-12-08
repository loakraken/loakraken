package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.specup.domain.SpecUpCost;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 목록 캐시 조건의 미확정 판단(#1385, 코드 리뷰 #1449 P3). 각인서 시세 스캔을 읽었을 때 매물 없는 각인서 줄({@link
 * SpecUpCost#BOOK_PRICE_PENDING})만 미확정으로 세지 않는다. 같은 코드(PRICE_PENDING)를 쓰는 다른 미확정 줄은 그대로 센다.
 */
class SpecUpPricePendingTest {
  private static final SpecUpCost PRICED = SpecUpCost.engravingBooks(12_000L);

  /** 각인서와 같은 코드(PRICE_PENDING)를 쓰는 다른 미확정 비용(보석, 재련 재료, 장신구 연마, 아바타). */
  private static final List<SpecUpCost> OTHER_PENDING =
      List.of(
          SpecUpCost.PRICE_PENDING,
          SpecUpCost.REFINE_PRICE_PENDING,
          SpecUpCost.POLISH_PRICE_PENDING,
          SpecUpCost.AVATAR_PRICE_PENDING);

  private static SpecUpService.Candidate row(String id, SpecUpCost cost) {
    return new SpecUpService.Candidate(
        id, "TEST", null, null, null, null, null, null, null, null, null, null, null, cost, null,
        null, null, null, null, null, null, null, null, null, null, null, null, null);
  }

  private static SpecUpService.Guide guide(SpecUpCost... costs) {
    var rows = new ArrayList<SpecUpService.Candidate>();
    for (int i = 0; i < costs.length; i++) rows.add(row("row" + i, costs[i]));
    return new SpecUpService.Guide(
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        "DELTA",
        rows.size(),
        rows.size(),
        List.copyOf(rows),
        null,
        null,
        false,
        null,
        false,
        null);
  }

  @Test
  void 매물_없는_각인서_줄만_미확정이면_스캔을_읽었을_때만_캐시할_수_있다() {
    var list = guide(PRICED, SpecUpCost.BOOK_PRICE_PENDING, null);
    assertThat(SpecUpService.pricePending(list, true)).as("스캔 읽음").isFalse();
    assertThat(SpecUpService.pricePending(list, false)).as("스캔 없음·실패").isTrue();
  }

  @Test
  void 각인서_줄에_다른_미확정_줄이_섞이면_스캔을_읽었어도_캐시하지_않는다() {
    for (var other : OTHER_PENDING) {
      assertThat(other.code()).isEqualTo(SpecUpCost.BOOK_PRICE_PENDING.code());
      var mixed = guide(PRICED, SpecUpCost.BOOK_PRICE_PENDING, other);
      assertThat(SpecUpService.pricePending(mixed, true)).as("섞임: " + other.code()).isTrue();
      assertThat(SpecUpService.pricePending(guide(other), true))
          .as("다른 미확정만: " + other.code())
          .isTrue();
    }
  }

  @Test
  void 미확정_줄이_없으면_캐시할_수_있다() {
    var list = guide(PRICED, null);
    assertThat(SpecUpService.pricePending(list, true)).isFalse();
    assertThat(SpecUpService.pricePending(list, false)).isFalse();
  }
}
