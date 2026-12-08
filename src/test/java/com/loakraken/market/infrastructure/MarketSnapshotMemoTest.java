package com.loakraken.market.infrastructure;

import static com.loakraken.market.infrastructure.ValkeyMarketCacheSnapshotParseTest.items;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.loakraken.market.application.*;
import com.loakraken.market.domain.MarketTab;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/** 스냅숏 메모(PM 총괄 12-07 S4): 글이 바뀌면 새로 풀고, 예열이 요청 도중 값을 바꿔도 먼저 읽은 값은 그대로이며, 손상·만료 값은 들고 있지 않는다. */
class MarketSnapshotMemoTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final JsonMapper plain = new JsonMapper();
  private final JsonMapper mapper = spy(new JsonMapper());
  private final Instant now = Instant.parse("2026-10-04T00:00:00Z");
  private final MutableClock clock = new MutableClock(now);
  private final MarketSnapshotMemo memo = new MarketSnapshotMemo();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final ValkeyMarketCache cache =
      new ValkeyMarketCache(
          redis,
          mapper,
          new MarketCacheProperties(
              Duration.ofSeconds(30),
              Duration.ofMinutes(10),
              Duration.ofMinutes(10),
              Duration.ofMinutes(3),
              Duration.ofMinutes(5)),
          new MarketMetrics(registry),
          clock,
          memo);

  static final class MutableClock extends Clock {
    volatile Instant instant;

    MutableClock(Instant instant) {
      this.instant = instant;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return instant;
    }
  }

  @BeforeEach
  void setUp() {
    when(redis.opsForValue()).thenReturn(values);
  }

  private String relic(Instant observedAt) {
    return plain.writeValueAsString(new RelicBookScan(observedAt, 2, items()));
  }

  @Test
  void 글이_바뀌면_새로_풀고_예전_값은_버린다() {
    var raw1 = relic(now.minusSeconds(60));
    var raw2 = relic(now.minusSeconds(30));
    when(values.get(anyString())).thenReturn(raw1, raw2, raw2);
    var first = cache.findRelicBooks().orElseThrow();
    var second = cache.findRelicBooks().orElseThrow();
    var third = cache.findRelicBooks().orElseThrow();
    assertThat(first.observedAt()).isEqualTo(now.minusSeconds(60));
    assertThat(second.observedAt()).isEqualTo(now.minusSeconds(30));
    assertThat(third).isSameAs(second);
    verify(mapper, times(1)).readValue(raw1, RelicBookScan.class);
    verify(mapper, times(1)).readValue(raw2, RelicBookScan.class);
    assertThat(memo.size()).isEqualTo(1);
    // 운영에서 메모 효과를 보는 지표(코드 리뷰 #1393 P3-2): 새로 푼 2번, 다시 쓴 1번.
    assertThat(memoCount("relic_books", "parsed")).isEqualTo(2);
    assertThat(memoCount("relic_books", "reused")).isEqualTo(1);
  }

  @Test
  void 만료로_비면_들고_있던_값도_버린다() {
    when(values.get(anyString())).thenReturn(relic(now), (String) null);
    assertThat(cache.findRelicBooks()).isPresent();
    assertThat(memo.size()).isEqualTo(1);
    assertThat(cache.findRelicBooks()).isEmpty();
    assertThat(memo.size()).isZero();
  }

  @Test
  void 메모_지표는_스냅숏_종류와_결과_두_꼬리표만_쓴다() {
    when(values.get("market:v1:relic-books")).thenReturn(relic(now));
    when(values.get("market:v1:refining-materials"))
        .thenReturn(plain.writeValueAsString(new RefiningMaterialScan(now, items())));
    when(values.get(ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_KEY))
        .thenReturn(
            plain.writeValueAsString(
                new MarketBoardScan(
                    MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), now, 2, items())));
    for (int n = 0; n < 2; n++) {
      cache.findRelicBooks();
      cache.findRefiningMaterials();
      cache.findArkGridGemSnapshot();
    }
    var meters = registry.find("loakraken.market.snapshot_memo").counters();
    assertThat(meters)
        .extracting(m -> m.getId().getTag("kind") + "/" + m.getId().getTag("outcome"))
        .containsExactlyInAnyOrder(
            "relic_books/parsed",
            "relic_books/reused",
            "refining_materials/parsed",
            "refining_materials/reused",
            "board_scan/parsed",
            "board_scan/reused");
    assertThat(meters)
        .allSatisfy(m -> assertThat(m.getId().getTags()).hasSize(2))
        .allSatisfy(m -> assertThat(m.count()).isEqualTo(1));
  }

  private double memoCount(String kind, String outcome) {
    var counter =
        registry
            .find("loakraken.market.snapshot_memo")
            .tags("kind", kind, "outcome", outcome)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void 예열이_요청_도중_값을_바꿔도_먼저_읽은_값은_그대로다() {
    var raw1 = relic(now.minusSeconds(60));
    var raw2 = relic(now.minusSeconds(30));
    when(values.get(anyString())).thenReturn(raw1, raw2);
    // 요청이 먼저 읽은 값
    var held = cache.findRelicBooks().orElseThrow();
    var heldText = plain.writeValueAsString(held);
    // 예열이 바꾼 뒤 다른 요청이 읽은 값
    var replaced = cache.findRelicBooks().orElseThrow();
    assertThat(replaced).isNotSameAs(held);
    // 먼저 읽은 값으로 끝까지 만든 응답은 바뀌지 않는다: 값이 그대로이고 처음 글을 새로 푼 값과 같다.
    assertThat(plain.writeValueAsString(held)).isEqualTo(heldText).isEqualTo(raw1);
    assertThat(held).isEqualTo(plain.readValue(raw1, RelicBookScan.class));
    // 함께 쓰는 값은 바꿀 수 없다.
    assertThatThrownBy(() -> held.items().add(items().get(0)))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> held.items().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void 여러_요청이_번갈아_바뀌는_글을_읽어도_각자_읽은_글의_값을_받는다() throws Exception {
    var raws = new String[] {relic(now.minusSeconds(90)), relic(now.minusSeconds(60))};
    var expected =
        new RelicBookScan[] {
          plain.readValue(raws[0], RelicBookScan.class),
          plain.readValue(raws[1], RelicBookScan.class)
        };
    var turn = new AtomicInteger();
    var lastRead = new ThreadLocal<Integer>();
    when(values.get(anyString()))
        .thenAnswer(
            invocation -> {
              int i = turn.getAndIncrement() % 2;
              lastRead.set(i);
              return raws[i];
            });
    var pool = Executors.newFixedThreadPool(8);
    try {
      var futures = new ArrayList<Future<Integer>>();
      for (int t = 0; t < 8; t++)
        futures.add(
            pool.submit(
                () -> {
                  int checked = 0;
                  for (int n = 0; n < 500; n++) {
                    var value = cache.findRelicBooks().orElseThrow();
                    assertThat(value).isEqualTo(expected[lastRead.get()]);
                    checked++;
                  }
                  return checked;
                }));
      int total = 0;
      for (var future : futures) total += future.get(60, TimeUnit.SECONDS);
      assertThat(total).isEqualTo(4000);
    } finally {
      pool.shutdownNow();
    }
    assertThat(memo.size()).isEqualTo(1);
  }

  @Test
  void 만료된_젬_교체_스냅숏은_버리고_지운다() {
    var raw =
        plain.writeValueAsString(
            new MarketBoardScan(
                MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), now, 2, items()));
    when(values.get(anyString())).thenReturn(raw);
    assertThat(cache.findArkGridGemSnapshot()).isPresent();
    assertThat(memo.size()).isEqualTo(1);
    // 같은 글이라도 신선도는 읽을 때마다 본다.
    clock.instant = now.plus(ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_TTL).plusSeconds(1);
    assertThat(cache.findArkGridGemSnapshot()).isEmpty();
    verify(redis).delete(ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_KEY);
    assertThat(memo.size()).isZero();
  }

  @Test
  void 손상된_글은_들고_있지_않는다() {
    when(values.get(anyString())).thenReturn("broken", "{}", "null");
    assertThat(cache.findRefiningMaterials()).isEmpty();
    assertThat(cache.findRefiningMaterials()).isEmpty();
    assertThat(cache.findRefiningMaterials()).isEmpty();
    verify(redis, times(3)).delete("market:v1:refining-materials");
    assertThat(memo.size()).isZero();
  }

  @Test
  void 키마다_한_벌만_둔다() {
    when(values.get("market:v1:relic-books")).thenReturn(relic(now));
    when(values.get("market:v1:refining-materials"))
        .thenReturn(plain.writeValueAsString(new RefiningMaterialScan(now, items())));
    when(values.get(ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_KEY))
        .thenReturn(
            plain.writeValueAsString(
                new MarketBoardScan(
                    MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), now, 2, items())));
    for (int n = 0; n < 3; n++) {
      cache.findRelicBooks();
      cache.findRefiningMaterials();
      cache.findArkGridGemSnapshot();
    }
    assertThat(memo.size()).isEqualTo(3);
    memo.clear();
    assertThat(memo.size()).isZero();
  }
}
