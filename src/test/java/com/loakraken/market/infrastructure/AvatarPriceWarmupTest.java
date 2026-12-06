package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkProperties;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.AvatarPrice;
import com.loakraken.market.application.AvatarPriceService;
import com.loakraken.market.application.AvatarPriceStorePort;
import com.loakraken.market.application.MarketPage;
import com.loakraken.market.application.MarketQueryService;
import com.loakraken.market.application.MarketResult;
import com.loakraken.market.application.MarketSearch;
import com.loakraken.market.application.MarketSource;
import com.loakraken.market.domain.MarketPrice;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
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
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * 아바타 칸 시세 채우기(PM 총괄·보안 12-04): 원한 칸만, 없는 칸 먼저, 분당 칸 수·예열 분당 상한·하루 페이지 상한(cap_reached), 스위치·화면
 * 스위치·스펙업 끄기 스위치가 하나라도 막으면 공식 검색 0.
 */
class AvatarPriceWarmupTest {
  private static final Instant NOW = Instant.parse("2026-12-04T05:00:00Z");
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final Store store = new Store();
  private final MarketQueryService markets = mock(MarketQueryService.class);
  private final MarketHistoryWarmup history = mock(MarketHistoryWarmup.class);
  private final LostArkRequestGate gate = mock(LostArkRequestGate.class);
  private final LeaderLease lease = mock(LeaderLease.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final MockEnvironment environment =
      new MockEnvironment()
          .withProperty("spec-up.enabled", "true")
          .withProperty("spec-up.avatar-grade.enabled", "true")
          .withProperty("combat-power-sim.avatar-grade.enabled", "true");
  private final List<MarketSearch> searches = new ArrayList<>();

  @BeforeEach
  @SuppressWarnings("unchecked")
  void setUp() {
    when(lease.hold(anyString(), any())).thenReturn(true);
    when(history.allowCall()).thenReturn(true);
    when(gate.withReserve(anyInt(), any()))
        .thenAnswer(call -> ((Supplier<Object>) call.getArgument(1)).get());
    when(markets.refreshSearch(any(), any()))
        .thenAnswer(
            call -> {
              MarketSearch search = call.getArgument(1);
              searches.add(search);
              return new MarketResult(
                  MarketSource.ACTIVE_LISTING,
                  NOW,
                  search,
                  new MarketPage(
                      1,
                      10,
                      1,
                      List.of(
                          new MarketPrice(
                              1,
                              "어느 아바타",
                              search.itemGrade(),
                              null,
                              1,
                              null,
                              null,
                              null,
                              BigDecimal.valueOf(70_000)))));
            });
  }

  private AvatarPriceWarmup warmup(boolean enabled, int perMinute, int maxPagesPerDay) {
    return new AvatarPriceWarmup(
        new AvatarPriceService(store, markets, clock, registry),
        store,
        history,
        new AvatarPriceWarmupProperties(
            enabled, perMinute, maxPagesPerDay, Duration.ofHours(5), Duration.ofDays(7)),
        warmupProperties(),
        new LostArkProperties(
            URI.create("https://example.com"),
            "key",
            Duration.ofSeconds(3),
            Duration.ofSeconds(5),
            90,
            4,
            Duration.ofMinutes(5)),
        gate,
        lease,
        environment,
        registry,
        clock);
  }

  private static MarketWarmupProperties warmupProperties() {
    var properties = mock(MarketWarmupProperties.class);
    when(properties.interval()).thenReturn(Duration.ofMinutes(9));
    return properties;
  }

  private static AvatarPrice.Key key(String className, AvatarPrice.Part part) {
    return new AvatarPrice.Key(className, part, AvatarPrice.Grade.LEGENDARY);
  }

  @Test
  void 원한_칸만_없는_칸_먼저_분당_칸_수까지_받고_페이지를_센다() {
    var fresh = key("블레이드", AvatarPrice.Part.TOP);
    var stale = key("블레이드", AvatarPrice.Part.HEAD);
    var missing = key("바드", AvatarPrice.Part.WEAPON);
    var old = key("리퍼", AvatarPrice.Part.BOTTOM);
    store.cells.put(fresh.id(), new AvatarPrice.Entry(1L, NOW.minus(Duration.ofHours(1))));
    store.cells.put(
        stale.id(), new AvatarPrice.Entry(1L, NOW.minus(Duration.ofHours(5)).minusSeconds(1)));
    for (var k : List.of(fresh, stale, missing)) store.wants.put(k.id(), NOW.minusSeconds(60));
    store.wants.put(old.id(), NOW.minus(Duration.ofDays(8)));
    warmup(true, 1, 300).warmAvatarPrices();
    // 없는 칸 먼저(1칸만).
    assertThat(searches).hasSize(1);
    assertThat(searches.getFirst().characterClass()).isEqualTo("바드");
    assertThat(store.cells.get(missing.id())).isEqualTo(new AvatarPrice.Entry(70_000L, NOW));
    assertThat(store.pages(LocalDate.of(2026, 12, 4))).isEqualTo(1);
    // 7일 넘게 원하지 않은 칸은 지운다.
    assertThat(store.wants).doesNotContainKey(old.id());
    var next = warmup(true, 2, 300);
    next.warmAvatarPrices();
    // 다음 틱: 오래된 칸만(신선한 칸은 받지 않음).
    assertThat(searches).hasSize(2);
    assertThat(searches.get(1).categoryCode()).isEqualTo(20010);
    assertThat(
            registry
                .counter(
                    "loakraken.market.warmup", "outcome", "refreshed", "target", "avatar_prices")
                .count())
        .isEqualTo(2.0);
  }

  @Test
  void 하루_페이지_상한이면_받지_않고_cap_reached를_센다() {
    store.wants.put(key("바드", AvatarPrice.Part.WEAPON).id(), NOW);
    store.pages.put(LocalDate.of(2026, 12, 4), 300L);
    warmup(true, 2, 300).warmAvatarPrices();
    assertThat(searches).isEmpty();
    assertThat(
            registry
                .counter(
                    "loakraken.market.warmup", "outcome", "cap_reached", "target", "avatar_prices")
                .count())
        .isEqualTo(1.0);
  }

  @Test
  void 스위치나_화면_스위치나_끄기_스위치가_막으면_공식_검색이_0이다() {
    store.wants.put(key("바드", AvatarPrice.Part.WEAPON).id(), NOW);
    warmup(false, 2, 300).warmAvatarPrices();
    for (var blocked :
        List.of(
            Map.of("spec-up.enabled", "false"),
            Map.of("spec-up.avatar-grade.enabled", "false"),
            Map.of("combat-power-sim.avatar-grade.enabled", "false"),
            Map.of("combat-power.kill.spec-up", "true"))) {
      var env =
          new MockEnvironment()
              .withProperty("spec-up.enabled", "true")
              .withProperty("spec-up.avatar-grade.enabled", "true")
              .withProperty("combat-power-sim.avatar-grade.enabled", "true");
      blocked.forEach(env::setProperty);
      var warm =
          new AvatarPriceWarmup(
              new AvatarPriceService(store, markets, clock, registry),
              store,
              history,
              new AvatarPriceWarmupProperties(
                  true, 2, 300, Duration.ofHours(5), Duration.ofDays(7)),
              warmupProperties(),
              new LostArkProperties(
                  URI.create("https://example.com"),
                  "key",
                  Duration.ofSeconds(3),
                  Duration.ofSeconds(5),
                  90,
                  4,
                  Duration.ofMinutes(5)),
              gate,
              lease,
              env,
              registry,
              clock);
      warm.warmAvatarPrices();
    }
    assertThat(searches).isEmpty();
    verify(lease, never()).hold(anyString(), any());
  }

  @Test
  void 예열_분당_상한이면_멈추고_실패면_그_틱을_멈춘다() {
    store.wants.put(key("바드", AvatarPrice.Part.WEAPON).id(), NOW);
    store.wants.put(key("리퍼", AvatarPrice.Part.TOP).id(), NOW);
    when(history.allowCall()).thenReturn(false);
    warmup(true, 2, 300).warmAvatarPrices();
    assertThat(searches).isEmpty();
    when(history.allowCall()).thenReturn(true);
    org.mockito.Mockito.doThrow(new IllegalStateException("x"))
        .when(markets)
        .refreshSearch(any(), any());
    warmup(true, 2, 300).warmAvatarPrices();
    verify(markets, times(1)).refreshSearch(any(), any());
    assertThat(
            registry
                .counter("loakraken.market.warmup", "outcome", "failed", "target", "avatar_prices")
                .count())
        .isEqualTo(1.0);
  }

  static final class Store implements AvatarPriceStorePort {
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
              .ifPresent(k -> out.add(new AvatarPrice.Want(k, entry.getValue())));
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
