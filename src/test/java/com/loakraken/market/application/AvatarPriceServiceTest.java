package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.loakraken.market.domain.MarketPrice;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 아바타 칸 시세 읽기·고르기(PM 총괄·보안·계산 검증 12-04). 읽기는 저장소만 보고(공식 호출 0) 없거나 6시간 지났으면 PENDING + 원함을 남긴다. 정해진
 * 목록 밖이면 미확정이고 원함도 남기지 않는다. 고르기는 가격 0보다 큰 최저가(세트 이름 뺌), 다 찬 페이지에 가격이 없으면 정하지 않는다.
 */
class AvatarPriceServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-04T05:00:00Z");
  private final FakeStore store = new FakeStore();
  private final MarketQueryService markets = mock(MarketQueryService.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final AvatarPriceService service =
      new AvatarPriceService(store, markets, Clock.fixed(NOW, ZoneOffset.UTC), registry);
  private final AvatarPrice.Key top =
      new AvatarPrice.Key("블레이드", AvatarPrice.Part.TOP, AvatarPrice.Grade.LEGENDARY);

  @Test
  void 신선한_값은_그대로_주고_매물_없음도_그대로다() {
    store.cells.put(top.id(), new AvatarPrice.Entry(70_000L, NOW.minus(Duration.ofMinutes(30))));
    var ok = service.lookup("블레이드", "TOP", "LEGENDARY");
    assertThat(ok.status()).isEqualTo(AvatarPriceService.Status.OK);
    assertThat(ok.price()).isEqualTo(70_000L);
    assertThat(ok.observedAt()).isEqualTo(NOW.minus(Duration.ofMinutes(30)));
    var head = new AvatarPrice.Key("블레이드", AvatarPrice.Part.HEAD, AvatarPrice.Grade.HERO);
    store.cells.put(head.id(), new AvatarPrice.Entry(null, NOW.minus(Duration.ofMinutes(59))));
    assertThat(service.lookup("블레이드", "HEAD", "HERO").status())
        .isEqualTo(AvatarPriceService.Status.NO_LISTING);
    // 1시간 안 값은 원함을 다시 쓰지 않는다(쓰기 줄이기).
    assertThat(store.wants).isEmpty();
    verifyNoInteractions(markets);
  }

  /**
   * 맞은 칸도 1시간이 지났으면 원함을 다시 남긴다(코드 리뷰 #1315 P3): 원함은 7일 지나면 지워지므로, 맞기만 하는 칸이 원함에서 빠져 예열이 다시 받지 않아
   * 주마다 한 번 PENDING이 되지 않게.
   */
  @Test
  void 맞은_칸도_1시간이_지났으면_원함을_다시_남긴다() {
    store.cells.put(top.id(), new AvatarPrice.Entry(70_000L, NOW.minus(Duration.ofHours(5))));
    var head = new AvatarPrice.Key("블레이드", AvatarPrice.Part.HEAD, AvatarPrice.Grade.HERO);
    store.cells.put(head.id(), new AvatarPrice.Entry(null, NOW.minus(Duration.ofHours(2))));
    assertThat(service.lookup("블레이드", "TOP", "LEGENDARY").status())
        .isEqualTo(AvatarPriceService.Status.OK);
    assertThat(service.lookup("블레이드", "HEAD", "HERO").status())
        .isEqualTo(AvatarPriceService.Status.NO_LISTING);
    assertThat(store.wants).containsEntry(top.id(), NOW).containsEntry(head.id(), NOW);
    verifyNoInteractions(markets);
  }

  @Test
  void 없거나_6시간이_지난_값은_PENDING이고_원함을_남기며_마지막_값을_쓰지_않는다() {
    var missing = service.lookup("블레이드", "TOP", "LEGENDARY");
    assertThat(missing.status()).isEqualTo(AvatarPriceService.Status.PENDING);
    assertThat(missing.price()).isNull();
    assertThat(store.wants).containsEntry(top.id(), NOW);
    store.cells.put(
        top.id(), new AvatarPrice.Entry(70_000L, NOW.minus(Duration.ofHours(6)).minusSeconds(1)));
    var stale = service.lookup("블레이드", "TOP", "LEGENDARY");
    assertThat(stale.status()).isEqualTo(AvatarPriceService.Status.PENDING);
    assertThat(stale.price()).isNull();
    assertThat(registry.counter("loakraken.spec_up.avatar_price", "outcome", "stale").count())
        .isEqualTo(1.0);
    verifyNoInteractions(markets);
  }

  @Test
  void 목록_밖_직업_부위_등급은_미확정이고_원함을_남기지_않는다() {
    for (var args :
        List.of(
            List.of("모르는직업", "TOP", "LEGENDARY"),
            List.of("블레이드", "FACE", "LEGENDARY"),
            List.of("블레이드", "TOP", "RARE"),
            List.of("블레이드:TOP", "TOP", "LEGENDARY")))
      assertThat(service.lookup(args.get(0), args.get(1), args.get(2)).status())
          .as(args.toString())
          .isEqualTo(AvatarPriceService.Status.UNCONFIRMED);
    assertThat(service.lookup(null, "TOP", "HERO").status())
        .isEqualTo(AvatarPriceService.Status.UNCONFIRMED);
    assertThat(store.wants).isEmpty();
    assertThat(AvatarPrice.Key.parse("모르는직업:TOP:HERO")).isEmpty();
    assertThat(AvatarPrice.Key.parse(top.id())).contains(top);
  }

  @Test
  void 고르기는_가격_있는_최저가이고_세트와_다른_등급은_뺀다() {
    var page =
        new MarketPage(
            1,
            10,
            5,
            List.of(
                item(1, "어느 상하의 세트", "전설", 10_000),
                item(2, "어느 상의", "영웅", 20_000),
                item(3, "어느 상의", "전설", 0),
                item(4, "다른 상의", "전설", 65_000),
                item(5, "또 다른 상의", "전설", 61_500)));
    assertThat(AvatarPriceService.entryOf(top, page, NOW))
        .contains(new AvatarPrice.Entry(61_500L, NOW));
  }

  @Test
  void 덜_찬_페이지에_가격이_없으면_매물_없음이고_다_찬_페이지면_정하지_않는다() {
    var short_ = new MarketPage(1, 10, 1, List.of(item(1, "어느 상의", "전설", 0)));
    assertThat(AvatarPriceService.entryOf(top, short_, NOW))
        .contains(new AvatarPrice.Entry(null, NOW));
    var empty = new MarketPage(1, 10, 0, List.of());
    assertThat(AvatarPriceService.entryOf(top, empty, NOW))
        .contains(new AvatarPrice.Entry(null, NOW));
    var full = new ArrayList<MarketPrice>();
    for (int i = 1; i <= 10; i++) full.add(item(i, "어느 상의 " + i, "전설", 0));
    assertThat(AvatarPriceService.entryOf(top, new MarketPage(1, 10, 30, full), NOW)).isEmpty();
  }

  @Test
  void 검색은_그_직업_부위_분류_등급의_최저가_오름차순_1페이지다() {
    var search = AvatarPriceService.search(top);
    assertThat(search.categoryCode()).isEqualTo(20050);
    assertThat(search.characterClass()).isEqualTo("블레이드");
    assertThat(search.itemGrade()).isEqualTo("전설");
    assertThat(search.pageNo()).isEqualTo(1);
    assertThat(search.sort()).isEqualTo(MarketSearch.Sort.CURRENT_MIN_PRICE);
    assertThat(search.sortCondition()).isEqualTo(MarketSearch.SortCondition.ASC);
    assertThat(
            AvatarPriceService.search(
                    new AvatarPrice.Key("바드", AvatarPrice.Part.WEAPON, AvatarPrice.Grade.HERO))
                .categoryCode())
        .isEqualTo(20005);
  }

  private static MarketPrice item(long id, String name, String grade, long price) {
    return new MarketPrice(id, name, grade, null, 1, null, null, null, BigDecimal.valueOf(price));
  }

  static final class FakeStore implements AvatarPriceStorePort {
    final Map<String, AvatarPrice.Entry> cells = new HashMap<>();
    final Map<String, Instant> wants = new HashMap<>();
    final Map<LocalDate, Long> pages = new HashMap<>();

    @Override
    public Optional<AvatarPrice.Entry> find(AvatarPrice.Key key) {
      return Optional.ofNullable(cells.get(key.id()));
    }

    @Override
    public void save(AvatarPrice.Key key, AvatarPrice.Entry entry, Duration ttl) {
      cells.put(key.id(), entry);
    }

    @Override
    public void want(AvatarPrice.Key key, Instant at) {
      wants.put(key.id(), at);
    }

    @Override
    public List<AvatarPrice.Want> wantedSince(Instant since) {
      var out = new ArrayList<AvatarPrice.Want>();
      for (var entry : wants.entrySet())
        if (!entry.getValue().isBefore(since))
          AvatarPrice.Key.parse(entry.getKey())
              .ifPresent(key -> out.add(new AvatarPrice.Want(key, entry.getValue())));
      return out;
    }

    @Override
    public void dropWantsBefore(Instant since) {
      wants.values().removeIf(at -> at.isBefore(since));
    }

    @Override
    public long addPages(LocalDate day, int count) {
      return pages.merge(day, (long) count, Long::sum);
    }

    @Override
    public long pages(LocalDate day) {
      return pages.getOrDefault(day, 0L);
    }
  }
}
