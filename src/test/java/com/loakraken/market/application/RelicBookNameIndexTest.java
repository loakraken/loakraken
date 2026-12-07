package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.market.domain.MarketPrice;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * 각인서 이름 색인(PM 총괄 12-07 (c)). 찾을 때마다 스캔을 차례로 훑던 예전 방식(이 시험의 {@link #linearPrice}·{@link
 * #linearIcon})과 시세·아이콘·관측 시각이 늘 같아야 한다. 고정 자료 값에 기대지 않게, 같은 이름·다른 띄어쓰기·등급 없음·다른 등급·최저가 없음·빈 아이콘이
 * 섞인 품목 묶음을 여러 차례로 섞어 모든 이름을 물어본다.
 */
class RelicBookNameIndexTest {
  private static final Instant AT = Instant.parse("2026-12-07T12:00:00Z");

  /** 같은 이름(공백만 다름)·등급·최저가·아이콘이 엇갈리는 품목들. */
  private static final List<MarketPrice> POOL =
      List.of(
          item(1, "유물 원한 각인서", "유물", "https://cdn.example/a1.png", 1, "300"),
          item(2, "유물  원한 각인서", "유물", "https://cdn.example/a2.png", 3, "100"),
          item(3, "유물 원한 각인서", "전설", "https://cdn.example/a3.png", 1, "5"),
          item(4, "유물 원한 각인서", null, " ", 1, null),
          item(5, "유물 실드관통 각인서", null, null, 1, "2"),
          item(6, "유물 실드 관통 각인서", "유물", "https://cdn.example/s.png", 5, "11"),
          item(7, "유물 저주받은 인형 각인서", "유물", "", 1, null),
          item(8, "유물 저주받은인형 각인서", "유물", "https://cdn.example/d.png", 1, null),
          item(9, "유물 아드레날린 각인서", "유물", "https://cdn.example/r.png", 1, "999"),
          item(10, "전설 아드레날린 각인서", "전설", "https://cdn.example/l.png", 1, "50"),
          item(11, "유물\t예리한 둔기 각인서", "유물", null, 2, "7"),
          item(12, "유물 예리한 둔기 각인서", "유물", "https://cdn.example/k.png", 1, "8"),
          item(13, "유물 아드레날린 각인서", "유물", "https://cdn.example/z.png", 1, "0"),
          item(14, "유물 기습의 대가 각인서", "유물", null, 1, "0"));

  private static final List<String> NAMES =
      List.of(
          "원한", "실드 관통", "실드관통", "저주받은 인형", "아드레날린", "예리한 둔기", "예리한둔기", "기습의 대가", "없는 각인", " ", "");

  @Test
  void 섞은_모든_차례에서_색인이_차례로_훑은_답과_같다() {
    var random = new Random(20261207L);
    int compared = 0;
    for (int round = 0; round < 200; round++) {
      var items = new ArrayList<>(POOL);
      java.util.Collections.shuffle(items, random);
      int size = 1 + random.nextInt(items.size());
      var scan = new RelicBookScan(AT, size, List.copyOf(items.subList(0, size)));
      var cache = mock(MarketCache.class);
      when(cache.findRelicBooks()).thenReturn(Optional.of(scan));
      when(cache.findRelicBookIcons()).thenReturn(java.util.Map.of());
      var snapshot = new RelicBookPriceService(mock(MarketQueryService.class), cache).snapshot();
      for (var name : NAMES) {
        assertThat(snapshot.price(name)).as(round + " " + name).isEqualTo(linearPrice(scan, name));
        assertThat(snapshot.icon(name)).as(round + " " + name).isEqualTo(linearIcon(scan, name));
        compared++;
      }
      assertThat(snapshot.price(null)).isEmpty();
      assertThat(snapshot.observedAt()).contains(AT);
    }
    assertThat(compared).isEqualTo(200 * NAMES.size());
  }

  @Test
  void 같은_스캔_객체면_요청마다_색인을_다시_만들지_않고_새_스캔이면_새_값을_쓴다() {
    var cache = mock(MarketCache.class);
    var service = new RelicBookPriceService(mock(MarketQueryService.class), cache);
    var first = new RelicBookScan(AT, 1, List.of(item(1, "유물 원한 각인서", "유물", null, 1, "100")));
    when(cache.findRelicBooks()).thenReturn(Optional.of(first));
    var a = service.snapshot();
    var b = service.snapshot();
    assertThat(a.price("원한")).contains(new RelicBookPriceService.Price(100, AT));
    assertThat(b.price("원한")).contains(new RelicBookPriceService.Price(100, AT));
    assertThat(index(b)).isSameAs(index(a));
    var later = AT.plusSeconds(60);
    var second = new RelicBookScan(later, 1, List.of(item(1, "유물 원한 각인서", "유물", null, 1, "120")));
    when(cache.findRelicBooks()).thenReturn(Optional.of(second));
    var c = service.snapshot();
    assertThat(c.price("원한")).contains(new RelicBookPriceService.Price(120, later));
    assertThat(index(c)).isNotSameAs(index(a));
    verify(cache, times(3)).findRelicBooks();
  }

  @Test
  void 공백_빼기는_예전_replaceAll과_같다() {
    for (var value : List.of("유물 원한 각인서", " a\tb\nc  d ", "", "공백없음", "　전각", "a b")) {
      assertThat(RelicBookPriceService.compact(value)).isEqualTo(value.replaceAll("\\s+", ""));
    }
    assertThat(RelicBookPriceService.compact(null)).isEmpty();
  }

  private static Object index(RelicBookPriceService.Snapshot snapshot) {
    try {
      var field = RelicBookPriceService.Snapshot.class.getDeclaredField("index");
      field.setAccessible(true);
      return field.get(snapshot);
    } catch (ReflectiveOperationException exception) {
      throw new AssertionError(exception);
    }
  }

  /** 예전 price: 스캔을 차례로 훑어 이름·등급이 맞고 최저가가 0보다 큰 첫 품목. */
  private static Optional<RelicBookPriceService.Price> linearPrice(
      RelicBookScan scan, String name) {
    if (name == null || name.isBlank()) return Optional.empty();
    var target = ("유물 " + name + " 각인서").replaceAll("\\s+", "");
    return scan.items().stream()
        .filter(item -> target.equals(item.name().replaceAll("\\s+", "")))
        .filter(item -> item.grade() == null || "유물".equals(item.grade()))
        // 최저가가 0 이하이면 매물 없음(아크 그리드 젬·아바타 시세와 같은 규칙).
        .filter(item -> item.currentMinPrice() != null && item.currentMinPrice().signum() > 0)
        .findFirst()
        .map(
            item ->
                new RelicBookPriceService.Price(
                    item.currentMinPrice()
                        .divide(BigDecimal.valueOf(item.bundleCount()), 0, RoundingMode.CEILING)
                        .longValue(),
                    scan.observedAt()));
  }

  /** 예전 icon(스캔에서 찾은 것; 마지막으로 본 아이콘은 이 시험에서 비어 있음). */
  private static Optional<String> linearIcon(RelicBookScan scan, String name) {
    if (name == null || name.isBlank()) return Optional.empty();
    var target = ("유물 " + name + " 각인서").replaceAll("\\s+", "");
    return scan.items().stream()
        .filter(item -> target.equals(item.name().replaceAll("\\s+", "")))
        .filter(item -> item.grade() == null || "유물".equals(item.grade()))
        .map(MarketPrice::icon)
        .filter(icon -> icon != null && !icon.isBlank())
        .findFirst();
  }

  private static MarketPrice item(
      long id, String name, String grade, String icon, int bundle, String minPrice) {
    return new MarketPrice(
        id,
        name,
        grade,
        icon,
        bundle,
        null,
        null,
        null,
        minPrice == null ? null : new BigDecimal(minPrice));
  }
}
