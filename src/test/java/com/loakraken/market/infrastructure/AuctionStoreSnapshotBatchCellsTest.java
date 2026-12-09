package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.AuctionPort;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.AuctionSearchPort;
import com.loakraken.market.application.AuctionSwitch;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketBoardScan;
import com.loakraken.market.application.MarketMetrics;
import com.loakraken.market.application.MarketSnapshotSource;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.MarketTab;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요청 하나의 저장소 왕복 줄이기 (3a): 보석 표 칸 20개를 요청의 시세 스냅숏 묶음과 같은 MGET으로 읽는다. 묶음의 첫 읽기가 칸이면 MGET 하나에 스냅숏 세 키와
 * 칸 20개를 받고, 칸 값과 스냅숏 값은 따로 읽을 때와 같다. 스냅숏을 먼저 읽었으면 지금처럼 따로 읽는다. 같은 MGET이 실패하면 칸 읽기는 칸 MGET이 실패한 것과
 * 같고 스냅숏은 키마다 GET이다(#1418 묶음 실패와 같음).
 */
class AuctionStoreSnapshotBatchCellsTest {
  private static final Instant NOW = Instant.parse("2026-12-09T03:00:00Z");
  private static final Instant OBSERVED = Instant.parse("2026-12-09T02:58:00Z");
  private static final JsonMapper PLAIN = new JsonMapper();

  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  @SuppressWarnings("unchecked")
  private final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);

  /** 저장소의 글(전체 키 → 글, 마지막 값은 그 해시의 v). */
  private final Map<String, String> data = new HashMap<>();

  /** MGET이 저장소 오류로 실패한다(GET은 된다). */
  private boolean mgetDown;

  /** 다음 MGET 한 번이 받은 수가 다른 답을 준다. */
  private boolean shortOnce;

  private final AuctionStore store = new AuctionStore(redis, PLAIN, mock(JdbcClient.class), clock);
  private final ValkeyMarketCache cache =
      new ValkeyMarketCache(
          redis,
          new JsonMapper(),
          new MarketCacheProperties(
              Duration.ofSeconds(30),
              Duration.ofMinutes(10),
              Duration.ofMinutes(10),
              Duration.ofMinutes(3),
              Duration.ofMinutes(5)),
          new MarketMetrics(new SimpleMeterRegistry()),
          clock);
  private final MarketAuctionService service =
      new MarketAuctionService(
          store,
          mock(AuctionSearchPort.class),
          mock(LostArkRequestGate.class),
          clock,
          new MarketMetrics(new SimpleMeterRegistry()),
          AuctionSwitch.ON);

  @BeforeEach
  void 저장소() throws Exception {
    when(redis.opsForValue()).thenReturn(values);
    doReturn(hashes).when(redis).opsForHash();
    when(hashes.get(anyString(), eq("v")))
        .thenAnswer(invocation -> data.get(invocation.<String>getArgument(0)));
    when(values.get(anyString()))
        .thenAnswer(invocation -> data.get(invocation.<String>getArgument(0)));
    when(values.multiGet(anyCollection()))
        .thenAnswer(
            invocation -> {
              if (mgetDown) throw new RedisConnectionFailureException("down");
              var result = new ArrayList<String>();
              for (var key : invocation.<Collection<String>>getArgument(0))
                result.add(data.get(key));
              if (shortOnce) {
                shortOnce = false;
                result.remove(result.size() - 1);
              }
              return result;
            });
    // 빈 칸의 마지막 값 한 번에 읽기: 없으면 빈 글.
    when(redis.execute(any(RedisScript.class), anyList()))
        .thenAnswer(
            invocation -> {
              var result = new ArrayList<String>();
              for (var key : invocation.<List<String>>getArgument(1))
                result.add(data.getOrDefault(key, ""));
              return result;
            });
    // 칸: 15칸은 3분 칸, 1칸은 깨진 글, 4칸은 없음(마지막 값은 2칸만).
    var keys = gemKeys();
    for (int i = 0; i < keys.size(); i++) {
      if (i < 15) data.put(AuctionStore.CELL_PREFIX + keys.get(i), cell(1_000L + i, OBSERVED));
      else if (i == 15) data.put(AuctionStore.CELL_PREFIX + keys.get(i), "{not json");
      else if (i < 18)
        data.put(
            AuctionStore.LAST_PREFIX + keys.get(i), cell(900L + i, OBSERVED.minusSeconds(600)));
    }
    var items = ValkeyMarketCacheSnapshotParseTest.items();
    data.put(
        "market:v1:refining-materials",
        PLAIN.writeValueAsString(new RefiningMaterialScan(NOW, items)));
    data.put("market:v1:relic-books", PLAIN.writeValueAsString(new RelicBookScan(NOW, 2, items)));
    data.put(
        ValkeyMarketCache.ARK_GRID_GEM_SNAPSHOT_KEY,
        PLAIN.writeValueAsString(
            new MarketBoardScan(
                MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), NOW, 2, items)));
  }

  @Test
  void 칸이_묶음의_첫_읽기면_칸과_스냅숏_세_키를_MGET_하나로_읽고_값은_따로_읽을_때와_같다() throws Exception {
    var gems = service.cachedGemsUnlessError().orElseThrow();
    var snapshots = snapshots(cache);
    clearInvocations(values);

    var batch = cache.snapshotBatch();
    assertThat(service.cachedGemsUnlessError(batch)).contains(gems);
    assertThat(snapshots(batch)).isEqualTo(snapshots);

    // 명령은 MGET 하나: 스냅숏 세 키 다음 칸 20개. GET은 없다.
    assertThat(commands()).containsExactly("multiGet");
    var keys = new ArrayList<String>(ValkeyMarketCache.SNAPSHOT_KEYS);
    for (var key : gemKeys()) keys.add(AuctionStore.CELL_PREFIX + key);
    assertThat(mgetKeys(0)).isEqualTo(keys);
    assertThat(gems.stream().filter(MarketAuctionService.GemCell::stale)).hasSize(2);
    assertThat(service.cachedGems(cache.snapshotBatch())).isEqualTo(service.cachedGems());
  }

  @Test
  void 스냅숏을_먼저_읽었으면_칸은_지금처럼_따로_MGET한다() throws Exception {
    var gems = service.cachedGemsUnlessError().orElseThrow();
    var books = cache.findRelicBooks();
    clearInvocations(values);

    var batch = cache.snapshotBatch();
    assertThat(batch.findRelicBooks()).isEqualTo(books);
    assertThat(service.cachedGemsUnlessError(batch)).contains(gems);

    assertThat(commands()).containsExactly("multiGet", "multiGet");
    assertThat(mgetKeys(0)).isEqualTo(ValkeyMarketCache.SNAPSHOT_KEYS);
    assertThat(mgetKeys(1))
        .isEqualTo(gemKeys().stream().map(key -> AuctionStore.CELL_PREFIX + key).toList());
  }

  @Test
  void 같은_MGET이_실패하면_칸_읽기는_칸_MGET_실패와_같고_스냅숏은_키마다_GET이다() throws Exception {
    var snapshots = snapshots(cache);
    mgetDown = true;
    assertThat(service.cachedGemsUnlessError()).isEmpty();
    var gems = service.cachedGems();
    clearInvocations(values);

    var batch = cache.snapshotBatch();
    assertThat(service.cachedGemsUnlessError(batch)).isEmpty();
    assertThat(batch.failed()).isTrue();
    assertThat(snapshots(batch)).isEqualTo(snapshots);
    // 실패한 MGET 하나, 그다음 스냅숏마다 GET(#1418 묶음 실패와 같음). 칸 MGET을 다시 하지 않는다.
    assertThat(commands()).containsExactly("multiGet", "get", "get", "get");

    mgetDown = true;
    assertThat(service.cachedGems(cache.snapshotBatch())).isEqualTo(gems);
  }

  @Test
  void 받은_수가_다르면_칸은_따로_MGET하고_스냅숏은_키마다_GET이다() throws Exception {
    var gems = service.cachedGemsUnlessError().orElseThrow();
    var snapshots = snapshots(cache);
    clearInvocations(values);

    shortOnce = true;
    var batch = cache.snapshotBatch();
    assertThat(service.cachedGemsUnlessError(batch)).contains(gems);
    assertThat(batch.failed()).isFalse();
    assertThat(snapshots(batch)).isEqualTo(snapshots);
    assertThat(commands()).containsExactly("multiGet", "multiGet", "get", "get", "get");
  }

  @Test
  void 저장소_묶음이_아니면_칸만_MGET한다() throws Exception {
    var keys = gemKeys();
    var expected = store.findCellsUnlessError(keys);
    clearInvocations(values);

    MarketSnapshotSource notBatch = cache;
    assertThat(store.findCellsUnlessError(keys, notBatch)).isEqualTo(expected);
    assertThat(store.findCellsUnlessError(List.of(), cache.snapshotBatch())).contains(Map.of());

    assertThat(commands()).containsExactly("multiGet");
    assertThat(mgetKeys(0))
        .isEqualTo(keys.stream().map(key -> AuctionStore.CELL_PREFIX + key).toList());
  }

  /** 스냅숏 세 개(재련 재료, 각인서, 젬 교체 순위 스캔)를 그 출처에서 읽은 값. */
  private static List<Object> snapshots(MarketSnapshotSource source) {
    return List.of(
        source.findRefiningMaterials(), source.findRelicBooks(), source.findArkGridGemSnapshot());
  }

  /** 값 저장소에 보낸 명령 이름(차례대로). */
  private List<String> commands() {
    var result = new ArrayList<String>();
    for (var invocation : mockingDetails(values).getInvocations())
      result.add(invocation.getMethod().getName());
    return result;
  }

  /** n번째 MGET의 키. */
  private List<String> mgetKeys(int n) {
    var calls =
        mockingDetails(values).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("multiGet"))
            .toList();
    return new ArrayList<>(calls.get(n).<Collection<String>>getArgument(0));
  }

  private static String cell(long price, Instant at) {
    return PLAIN.writeValueAsString(new AuctionCell(price, 5, at));
  }

  /** 보석 표 칸의 캐시 키(표 순서). */
  private static List<String> gemKeys() throws Exception {
    var gemQuery =
        MarketAuctionService.class.getDeclaredMethod(
            "gemQuery", String.class, int.class, int.class);
    gemQuery.setAccessible(true);
    var keys = new ArrayList<String>();
    for (var kind : List.of("겁화", "작열"))
      for (int level = 10; level >= 1; level--)
        keys.add(((AuctionPort.AuctionQuery) gemQuery.invoke(null, kind, level, 1)).key());
    return keys;
  }
}
