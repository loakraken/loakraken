package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.MarketQueryService;
import com.loakraken.market.application.RelicBookPriceService;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.MarketPrice;
import com.loakraken.specup.domain.SpecUpCost;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 유물 각인서 최저가가 0 이하이면 매물이 없는 것으로 본다(아크 그리드 젬·아바타 시세와 같은 규칙). 그 각인 줄은 0골드가 아니라 PENDING이라 골드 효율 순위에 들지
 * 않는다. 저장한 공식 응답에는 매물 없는 각인서가 없어, 공식이 그런 품목을 0으로 주는지는 모른다. 그래서 이 규칙은 막아 두는 장치다.
 */
class RelicBookZeroPriceTest {
  private final MarketCache cache = mock(MarketCache.class);
  private final RelicBookPriceService books =
      new RelicBookPriceService(mock(MarketQueryService.class), cache);
  private final Instant at = Instant.parse("2026-12-08T00:00:00Z");

  @Test
  void 최저가가_0이면_매물_없음이라_각인_줄은_PENDING이고_1골드는_센다() {
    when(cache.findRelicBooks())
        .thenReturn(
            Optional.of(
                new RelicBookScan(
                    at,
                    3,
                    List.of(
                        book(1, "유물 원한 각인서", "0"),
                        book(2, "유물 아드레날린 각인서", "1"),
                        book(3, "유물 돌격대장 각인서", "0"),
                        book(4, "유물 돌격대장 각인서", "120000")))));
    var snapshot = books.snapshot();

    assertThat(snapshot.price("원한")).as("0골드 = 매물 없음").isEmpty();
    var zero = SpecUpService.bookCost("원한", "유물", snapshot::price, new Instant[1]);
    assertThat(zero).isEqualTo(SpecUpCost.BOOK_PRICE_PENDING);
    assertThat(zero.amount()).as("골드가 없어 골드 효율 순위에 들지 않음").isNull();

    // 경계: 1골드는 매물이 있는 값이다.
    assertThat(snapshot.price("아드레날린")).contains(new RelicBookPriceService.Price(1, at));
    assertThat(SpecUpService.bookCost("아드레날린", "유물", snapshot::price, new Instant[1]))
        .isEqualTo(SpecUpCost.engravingBooks(1));

    // 같은 이름에 0원 줄과 매물 있는 줄이 있으면 매물 있는 줄을 쓴다(0원 줄을 먼저 만나도).
    assertThat(snapshot.price("돌격대장")).contains(new RelicBookPriceService.Price(120000, at));
  }

  private static MarketPrice book(long id, String name, String min) {
    return new MarketPrice(id, name, "유물", null, 1, null, null, null, new BigDecimal(min));
  }
}
