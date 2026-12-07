package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.loakraken.market.application.*;
import com.loakraken.market.domain.MarketPrice;
import com.loakraken.market.domain.MarketTab;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * 공유 시세 스냅숏은 같은 글이면 한 번만 푼다(PM 총괄 12-07 S4). 젬 교체 순위용 아크 그리드 스캔, 유물 각인서, 재련 재료를 두 번씩 읽어 푼 횟수를 센다.
 * 다른 캐시 읽기는 예전처럼 읽을 때마다 푼다.
 */
class ValkeyMarketCacheSnapshotParseTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final JsonMapper plain = new JsonMapper();
  private final JsonMapper mapper = spy(new JsonMapper());
  private final Instant now = Instant.parse("2026-10-04T00:00:00Z");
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
          new MarketMetrics(new SimpleMeterRegistry()),
          Clock.fixed(now, ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    when(redis.opsForValue()).thenReturn(values);
  }

  static List<MarketPrice> items() {
    return List.of(
        new MarketPrice(
            65200001L,
            "시험 품목 가",
            "유물",
            null,
            1,
            null,
            new BigDecimal("1200"),
            new BigDecimal("1150"),
            new BigDecimal("1100")),
        new MarketPrice(
            65200002L,
            "시험 품목 나",
            "전설",
            null,
            10,
            3,
            new BigDecimal("40.5"),
            null,
            new BigDecimal("39")));
  }

  @Test
  void 같은_글의_젬_교체_스냅숏은_한_번만_푼다() {
    var raw =
        plain.writeValueAsString(
            new MarketBoardScan(
                MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), now, 2, items()));
    when(values.get(anyString())).thenReturn(raw);
    var first = cache.findArkGridGemSnapshot().orElseThrow();
    var second = cache.findArkGridGemSnapshot().orElseThrow();
    assertThat(second).isEqualTo(first).isSameAs(first);
    verify(mapper, times(1)).readValue(raw, MarketBoardScan.class);
  }

  @Test
  void 같은_글의_유물_각인서_스냅숏은_한_번만_푼다() {
    var raw = plain.writeValueAsString(new RelicBookScan(now, 2, items()));
    when(values.get(anyString())).thenReturn(raw);
    var first = cache.findRelicBooks().orElseThrow();
    var second = cache.findRelicBooks().orElseThrow();
    assertThat(second).isEqualTo(first).isSameAs(first);
    verify(mapper, times(1)).readValue(raw, RelicBookScan.class);
  }

  @Test
  void 같은_글의_재련_재료_스냅숏은_한_번만_푼다() {
    var raw = plain.writeValueAsString(new RefiningMaterialScan(now, items()));
    when(values.get(anyString())).thenReturn(raw);
    var first = cache.findRefiningMaterials().orElseThrow();
    var second = cache.findRefiningMaterials().orElseThrow();
    assertThat(second).isEqualTo(first).isSameAs(first);
    verify(mapper, times(1)).readValue(raw, RefiningMaterialScan.class);
  }

  @Test
  void 스냅숏이_아닌_읽기는_읽을_때마다_푼다() {
    var raw = plain.writeValueAsString(new LifeMaterialScan(now, items(), List.of(90000)));
    when(values.get(anyString())).thenReturn(raw);
    cache.findLifeMaterials(90000);
    cache.findLifeMaterials(90000);
    verify(mapper, times(2)).readValue(raw, LifeMaterialScan.class);
  }
}
