package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.MarketBoardScan;
import com.loakraken.market.application.MarketMetrics;
import com.loakraken.market.application.MarketSnapshotSource;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.MarketTab;
import io.micrometer.core.instrument.Measurement;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 하나의 시세 스냅숏 묶음(#1418): 세 키를 처음 찾을 때 MGET 한 번으로 받고, 키마다 값·지표·지우기는 GET으로 하나씩 읽을 때와 같다. MGET이
 * 실패하거나 받은 수가 다르면 키마다 지금처럼 GET한다. MGET이 빈 값으로 준 키는 없는 키로 읽는다(GET을 더 하지 않음).
 */
class ValkeyMarketCacheSnapshotBatchTest {
  private static final Instant NOW = Instant.parse("2026-10-04T00:00:00Z");
  private static final String REFINING = "market:v1:refining-materials";
  private static final String RELIC = "market:v1:relic-books";
  private static final String GEM = ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_KEY;
  private static final JsonMapper PLAIN = new JsonMapper();

  /** 키 하나의 저장소 상태. STALE은 관측 시각이 오래된 글이다(젬 교체 순위 스캔만 15분이 지나면 맞지 않는 값). */
  enum State {
    VALID,
    MISSING,
    CORRUPT,
    STALE
  }

  /** 시험용 저장소 하나: 자기 모의 저장소, 지표, 캐시. */
  private static final class Store {
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> values = mock(ValueOperations.class);

    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final ValkeyMarketCache cache =
        new ValkeyMarketCache(
            redis,
            new JsonMapper(),
            new MarketCacheProperties(
                Duration.ofSeconds(30),
                Duration.ofMinutes(10),
                Duration.ofMinutes(10),
                Duration.ofMinutes(3),
                Duration.ofMinutes(5)),
            new MarketMetrics(registry),
            Clock.fixed(NOW, ZoneOffset.UTC));

    Store() {
      when(redis.opsForValue()).thenReturn(values);
    }

    /** 지표 이름·꼬리표 → 값. */
    Map<String, Double> meters() {
      var result = new TreeMap<String, Double>();
      for (Meter meter : registry.getMeters()) {
        double sum = 0;
        for (Measurement measurement : meter.measure()) sum += measurement.getValue();
        result.put(meter.getId().getName() + meter.getId().getTags(), sum);
      }
      return result;
    }

    /** 지운 키(차례대로). */
    List<Object> deleted() {
      var result = new ArrayList<Object>();
      for (var invocation : mockingDetails(redis).getInvocations())
        if (invocation.getMethod().getName().equals("delete"))
          result.add(invocation.getArguments()[0]);
      return result;
    }
  }

  private static String raw(String key, State state) {
    if (state == State.MISSING) return null;
    if (state == State.CORRUPT) return "{\"observedAt\": [깨진 글";
    var at = state == State.STALE ? NOW.minus(Duration.ofMinutes(20)) : NOW;
    var items = ValkeyMarketCacheSnapshotParseTest.items();
    if (key.equals(REFINING)) return PLAIN.writeValueAsString(new RefiningMaterialScan(at, items));
    if (key.equals(RELIC)) return PLAIN.writeValueAsString(new RelicBookScan(at, 2, items));
    return PLAIN.writeValueAsString(
        new MarketBoardScan(MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), at, 2, items));
  }

  private record Read(
      Optional<RefiningMaterialScan> refining,
      Optional<RelicBookScan> relic,
      Optional<MarketBoardScan> gem) {
    static Read of(MarketSnapshotSource source) {
      return new Read(
          source.findRefiningMaterials(), source.findRelicBooks(), source.findArkGridGemSnapshot());
    }
  }

  @Test
  void 키마다_값_지표_지우기가_하나씩_읽을_때와_같다() {
    int combinations = 0;
    for (var refining : State.values())
      for (var relic : State.values())
        for (var gem : State.values()) {
          var raws = Arrays.asList(raw(REFINING, refining), raw(RELIC, relic), raw(GEM, gem));
          var one = new Store();
          when(one.values.get(REFINING)).thenReturn(raws.get(0));
          when(one.values.get(RELIC)).thenReturn(raws.get(1));
          when(one.values.get(GEM)).thenReturn(raws.get(2));
          var batch = new Store();
          when(batch.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS)).thenReturn(raws);

          var expected = Read.of(one.cache);
          var actual = Read.of(batch.cache.snapshotBatch());

          var label = refining + "/" + relic + "/" + gem;
          assertThat(actual).as(label).isEqualTo(expected);
          assertThat(batch.meters()).as(label).isEqualTo(one.meters());
          assertThat(batch.deleted()).as(label).isEqualTo(one.deleted());
          verify(batch.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
          verify(batch.values, never()).get(anyString());
          combinations++;
        }
    assertThat(combinations).isEqualTo(64);
  }

  @Test
  void 만들_때는_읽지_않고_처음_찾을_때_세_키를_MGET_한_번으로_받는다() {
    var store = new Store();
    when(store.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenReturn(
            Arrays.asList(
                raw(REFINING, State.VALID), raw(RELIC, State.VALID), raw(GEM, State.VALID)));
    var batch = store.cache.snapshotBatch();
    verifyNoInteractions(store.redis);

    assertThat(batch.findArkGridGemSnapshot()).isPresent();
    assertThat(batch.findRelicBooks()).isPresent();
    assertThat(batch.findRefiningMaterials()).isPresent();
    verify(store.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
    verify(store.values, never()).get(anyString());
    assertThat(ValkeyMarketCache.SNAPSHOT_KEYS).containsExactly(REFINING, RELIC, GEM);
    assertThat(batch.failed()).as("읽기 성공은 실패가 아님").isFalse();
  }

  @Test
  void 같은_키를_다시_찾으면_지금처럼_GET한다() {
    var store = new Store();
    var first = raw(REFINING, State.VALID);
    when(store.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenReturn(Arrays.asList(first, null, null));
    when(store.values.get(REFINING)).thenReturn(null);
    var batch = store.cache.snapshotBatch();

    assertThat(batch.findRefiningMaterials()).isPresent();
    // 다시 찾으면 저장소의 지금 값(여기서는 만료로 빔)을 본다.
    assertThat(batch.findRefiningMaterials()).isEmpty();
    verify(store.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
    verify(store.values, times(1)).get(REFINING);
  }

  @Test
  void 다른_종류_값은_MGET이_빈_값으로_주어_없는_키로_읽고_GET을_더_하지_않는다() {
    // 세 키는 저장소 어댑터가 SET으로만 쓴다. 다른 종류 값은 손으로 넣어야 생기고, 그때 묶음은 스냅숏 없음으로 읽는다(GET이면 오류).
    var missing = new Store();
    when(missing.values.get(REFINING)).thenReturn(raw(REFINING, State.VALID));
    when(missing.values.get(GEM)).thenReturn(raw(GEM, State.VALID));
    var batch = new Store();
    when(batch.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenReturn(Arrays.asList(raw(REFINING, State.VALID), null, raw(GEM, State.VALID)));

    var actual = Read.of(batch.cache.snapshotBatch());

    assertThat(actual.relic()).isEmpty();
    assertThat(actual).as("각인서 키가 없을 때와 같음").isEqualTo(Read.of(missing.cache));
    assertThat(batch.meters()).isEqualTo(missing.meters());
    verify(batch.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
    verify(batch.values, never()).get(anyString());
  }

  @Test
  void MGET이_실패하면_키마다_지금처럼_GET한다() {
    var store = new Store();
    when(store.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenThrow(new RedisConnectionFailureException("down"));
    when(store.values.get(REFINING)).thenReturn(raw(REFINING, State.VALID));
    when(store.values.get(RELIC)).thenReturn(raw(RELIC, State.VALID));
    when(store.values.get(GEM)).thenReturn(raw(GEM, State.VALID));

    var source = store.cache.snapshotBatch();
    assertThat(source.failed()).as("읽기 전").isFalse();
    var actual = Read.of(source);

    assertThat(actual.refining()).isPresent();
    assertThat(actual.relic()).isPresent();
    assertThat(actual.gem()).isPresent();
    // 다음 한 벌이 묶음을 다시 만들지 않게 실패를 알린다(코드 리뷰 #1462 P3).
    assertThat(source.failed()).isTrue();
    verify(store.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
    verify(store.values, times(1)).get(REFINING);
    verify(store.values, times(1)).get(RELIC);
    verify(store.values, times(1)).get(GEM);
  }

  @Test
  void MGET이_받은_수가_다르면_키마다_지금처럼_GET한다() {
    var store = new Store();
    when(store.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenReturn(Arrays.asList(raw(REFINING, State.VALID), raw(RELIC, State.VALID)));
    when(store.values.get(REFINING)).thenReturn(raw(REFINING, State.VALID));
    when(store.values.get(RELIC)).thenReturn(null);
    when(store.values.get(GEM)).thenReturn(raw(GEM, State.VALID));

    var source = store.cache.snapshotBatch();
    var actual = Read.of(source);

    assertThat(source.failed()).as("받은 수가 다른 것은 저장소 오류가 아님").isFalse();
    assertThat(actual.refining()).isPresent();
    assertThat(actual.relic()).isEmpty();
    assertThat(actual.gem()).isPresent();
    verify(store.values, times(3)).get(anyString());
  }

  @Test
  void 저장소가_멈추면_키마다_하나씩_읽을_때와_같은_실패와_지표다() {
    var one = new Store();
    when(one.values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));
    var batch = new Store();
    when(batch.values.multiGet(ValkeyMarketCache.SNAPSHOT_KEYS))
        .thenThrow(new RedisConnectionFailureException("down"));
    when(batch.values.get(anyString())).thenThrow(new RedisConnectionFailureException("down"));
    var source = batch.cache.snapshotBatch();

    assertThatThrownBy(one.cache::findRefiningMaterials).isInstanceOf(BusinessException.class);
    assertThatThrownBy(one.cache::findRelicBooks).isInstanceOf(BusinessException.class);
    assertThatThrownBy(one.cache::findArkGridGemSnapshot).isInstanceOf(BusinessException.class);
    assertThatThrownBy(source::findRefiningMaterials).isInstanceOf(BusinessException.class);
    assertThatThrownBy(source::findRelicBooks).isInstanceOf(BusinessException.class);
    assertThatThrownBy(source::findArkGridGemSnapshot).isInstanceOf(BusinessException.class);
    assertThat(batch.meters()).isEqualTo(one.meters());
    // 실패한 MGET은 한 번뿐이다(그 뒤 키마다 지금처럼 GET).
    verify(batch.values, times(1)).multiGet(ValkeyMarketCache.SNAPSHOT_KEYS);
    assertThat(source.failed()).isTrue();
    assertThat(one.cache.failed()).as("하나씩 읽는 곳").isFalse();
  }
}
