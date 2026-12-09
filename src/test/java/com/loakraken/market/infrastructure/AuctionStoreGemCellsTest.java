package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.AuctionPort;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.AuctionSearchPort;
import com.loakraken.market.application.AuctionSwitch;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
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
 * 보석 표 캐시 읽기(PM 총괄 12-07): 20칸을 왕복 한 번(MGET)으로 읽고, 칸 값은 칸마다 GET으로 읽던 것과 같다 — 모두 있음, 일부 없음(마지막 값 또는
 * PENDING), 한 칸 JSON 깨짐, 저장소 장애, 경매장 스위치 꺼짐.
 */
class AuctionStoreGemCellsTest {
  private static final Instant NOW = Instant.parse("2026-12-07T03:00:00Z");
  private static final Instant OBSERVED = Instant.parse("2026-12-07T02:58:00Z");
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  @SuppressWarnings("unchecked")
  private final HashOperations<String, Object, Object> hashes = mock(HashOperations.class);

  /** 3분 칸(market:v1:auction-cell:키)과 마지막 값(market:v1:auction-last:키의 v). */
  private final Map<String, String> cells = new HashMap<>();

  private final Map<String, String> lasts = new HashMap<>();
  private boolean down;
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  /** 마지막 값 한 번에 읽기(스크립트)만 실패한다(칸마다 HGET은 된다). */
  private boolean batchDown;

  private final AuctionStore store = new AuctionStore(redis, mapper, mock(JdbcClient.class), clock);

  @BeforeEach
  void 저장소() {
    when(redis.opsForValue()).thenReturn(values);
    doReturn(hashes).when(redis).opsForHash();
    when(values.get(anyString()))
        .thenAnswer(
            invocation -> {
              if (down) throw new RedisConnectionFailureException("down");
              return cells.get(invocation.<String>getArgument(0));
            });
    when(values.multiGet(anyCollection()))
        .thenAnswer(
            invocation -> {
              if (down) throw new RedisConnectionFailureException("down");
              var result = new ArrayList<String>();
              for (var key : invocation.<Collection<String>>getArgument(0))
                result.add(cells.get(key));
              return result;
            });
    when(hashes.get(anyString(), eq("v")))
        .thenAnswer(
            invocation -> {
              if (down) throw new RedisConnectionFailureException("down");
              return lasts.get(invocation.<String>getArgument(0));
            });
    // 마지막 값 한 번에 읽기: 스크립트가 키마다 HGET v, 없으면 빈 글.
    when(redis.execute(any(RedisScript.class), anyList()))
        .thenAnswer(
            invocation -> {
              if (down || batchDown) throw new RedisConnectionFailureException("down");
              var result = new ArrayList<String>();
              for (var key : invocation.<List<String>>getArgument(1))
                result.add(lasts.getOrDefault(key, ""));
              return result;
            });
  }

  /**
   * 속도 조사 12-08: 3분 칸이 빈 칸들의 마지막 값은 빈 칸마다 HGET이 아니라 명령 하나(왕복 한 번)로 읽는다. 표 하나에 저장소 명령은 MGET 하나와 스크립트
   * 하나다. 값은 칸마다 읽던 것과 같다.
   */
  @Test
  void 빈_칸들의_마지막_값은_왕복_한_번에_읽는다() throws Exception {
    mixed();

    var gems = service(store, AuctionSwitch.ON).cachedGemsUnlessError().orElseThrow();

    assertThat(gems.stream().filter(MarketAuctionService.GemCell::stale)).hasSize(7);
    verify(values, times(1)).multiGet(anyCollection());
    verify(redis, times(1)).execute(any(RedisScript.class), anyList());
    verify(hashes, never()).get(any(), any());
    assertThat(gems).isEqualTo(service(perKey(), AuctionSwitch.ON).cachedGems());
  }

  /** 모든 칸이 있으면 마지막 값은 읽지 않는다(지금과 같음). */
  @Test
  void 빈_칸이_없으면_마지막_값을_읽지_않는다() throws Exception {
    for (var key : gemKeys()) putCell(key, 1_000L);

    service(store, AuctionSwitch.ON).cachedGemsUnlessError().orElseThrow();

    verify(redis, never()).execute(any(RedisScript.class), anyList());
    verifyNoInteractions(hashes);
  }

  /**
   * 한 번에 읽기가 실패하면: 요청 하나의 시세 읽기(cachedGemsUnlessError)는 빈 값이고(칸마다 읽다 실패하던 것과 같음), cachedGems는 칸마다
   * HGET으로 읽어 칸마다 읽던 것과 같은 표다.
   */
  @Test
  void 한_번에_읽기가_실패하면_칸마다_읽기로_돌아간다() throws Exception {
    mixed();
    batchDown = true;

    assertThat(service(store, AuctionSwitch.ON).cachedGemsUnlessError()).isEmpty();
    var gems = service(store, AuctionSwitch.ON).cachedGems();

    assertThat(gems.stream().filter(MarketAuctionService.GemCell::stale)).hasSize(7);
    verify(hashes, times(13)).get(anyString(), eq("v"));
    assertThat(gems).isEqualTo(service(perKey(), AuctionSwitch.ON).cachedGems());
  }

  /**
   * PM 총괄 12-09: 표 읽기마다 3분 칸 상태를 센다(full·empty·read_error). empty면 빈 칸 수를 남긴다. 스위치가 꺼지면 읽지 않으니 세지
   * 않는다. 태그는 outcome 하나다.
   */
  @Test
  void 보석_표_읽기마다_빈_칸_상태와_빈_칸_수를_센다() throws Exception {
    for (var key : gemKeys()) putCell(key, 1_000L);
    service(store, AuctionSwitch.ON).cachedGems();
    cells.clear();
    mixed();
    service(store, AuctionSwitch.ON).cachedGemsUnlessError().orElseThrow();
    service(store, AuctionSwitch.ON).cachedGems();
    down = true;
    assertThat(service(store, AuctionSwitch.ON).cachedGemsUnlessError()).isEmpty();
    service(store, AuctionSwitch.ON).cachedGems();
    service(store, AuctionSwitch.OFF).cachedGems();

    assertThat(
            meters.get("loakraken.market.gem_cells.read").tag("outcome", "full").counter().count())
        .isEqualTo(1.0);
    assertThat(
            meters.get("loakraken.market.gem_cells.read").tag("outcome", "empty").counter().count())
        .isEqualTo(2.0);
    assertThat(
            meters
                .get("loakraken.market.gem_cells.read")
                .tag("outcome", "read_error")
                .counter()
                .count())
        .isEqualTo(2.0);
    var empty = meters.get("loakraken.market.gem_cells.empty").summary();
    assertThat(empty.count()).isEqualTo(2);
    assertThat(empty.totalAmount()).isEqualTo(26.0);
    assertThat(meters.get("loakraken.market.gem_cells.read").counters())
        .allMatch(counter -> counter.getId().getTags().size() == 1);
  }

  /** 7칸은 3분 칸, 7칸은 마지막 값만, 6칸은 아무것도 없음(PENDING). 빈 칸은 13칸. */
  private void mixed() throws Exception {
    var keys = gemKeys();
    for (int i = 0; i < keys.size(); i++) {
      if (i % 3 == 0) putCell(keys.get(i), 10_000L + i);
      else if (i % 3 == 1) putLast(keys.get(i), 20_000L + i);
    }
  }

  @Test
  void 보석_표는_20칸을_왕복_한_번에_읽는다() throws Exception {
    for (var key : gemKeys()) putCell(key, 1_000L);

    var gems = service(store, AuctionSwitch.ON).cachedGems();

    assertThat(gems).hasSize(20).allMatch(cell -> cell.cell() != null && !cell.stale());
    verify(values, times(1)).multiGet(anyCollection());
    verify(values, never()).get(any());
    verifyNoInteractions(hashes);
  }

  @Test
  void 모든_칸이_있으면_칸마다_읽던_것과_같다() throws Exception {
    long price = 1_000L;
    for (var key : gemKeys()) putCell(key, price += 1_000L);

    assertSameAsPerKey();
  }

  @Test
  void 없는_칸은_마지막_값이나_PENDING으로_칸마다_읽던_것과_같다() throws Exception {
    var keys = gemKeys();
    for (int i = 0; i < keys.size(); i++) {
      if (i % 3 == 0) putCell(keys.get(i), 10_000L + i);
      else if (i % 3 == 1) putLast(keys.get(i), 20_000L + i);
    }

    var gems = assertSameAsPerKey();
    assertThat(gems).anyMatch(MarketAuctionService.GemCell::stale);
    assertThat(gems).anyMatch(cell -> cell.status() == MarketAuctionService.Status.PENDING);
    assertThat(gems).anyMatch(cell -> cell.cell() != null && !cell.stale());
  }

  @Test
  void JSON이_깨진_칸만_비고_나머지는_칸마다_읽던_것과_같다() throws Exception {
    var keys = gemKeys();
    for (var key : keys) putCell(key, 5_000L);
    cells.put(AuctionStore.CELL_PREFIX + keys.get(3), "{not json");
    putLast(keys.get(3), 4_000L);
    cells.put(AuctionStore.CELL_PREFIX + keys.get(7), "{not json");

    var gems = assertSameAsPerKey();
    assertThat(gems.get(3).stale()).isTrue();
    assertThat(gems.get(7).status()).isEqualTo(MarketAuctionService.Status.PENDING);
    assertThat(gems.stream().filter(cell -> cell.cell() != null && !cell.stale())).hasSize(18);
  }

  @Test
  void 저장소를_못_쓰면_모든_칸이_PENDING으로_칸마다_읽던_것과_같다() throws Exception {
    for (var key : gemKeys()) putCell(key, 5_000L);
    down = true;

    var gems = assertSameAsPerKey();
    assertThat(gems)
        .hasSize(20)
        .allMatch(cell -> cell.status() == MarketAuctionService.Status.PENDING);
    // 칸 읽기(MGET)가 이미 실패했으면 마지막 값 한 번에 읽기(스크립트)를 건너뛴다: 실패 명령 수가 칸마다 읽던 때와 같다.
    verify(redis, never()).execute(any(RedisScript.class), anyList());
  }

  @Test
  void 경매장_스위치가_꺼지면_캐시를_읽지_않는다() throws Exception {
    for (var key : gemKeys()) putCell(key, 5_000L);

    var gems = service(store, AuctionSwitch.OFF).cachedGems();

    assertThat(gems).isEqualTo(service(perKey(), AuctionSwitch.OFF).cachedGems());
    assertThat(gems)
        .hasSize(20)
        .allMatch(cell -> cell.status() == MarketAuctionService.Status.PENDING);
    verifyNoInteractions(redis);
  }

  /** 칸 글이 지난번과 똑같으면 다시 풀지 않고 들고 있는 칸을 준다(PM 총괄 12-07 (4)). 저장소는 읽을 때마다 MGET 한 번이다. */
  @Test
  void 같은_글이면_다시_풀지_않고_같은_칸을_준다() throws Exception {
    var keys = gemKeys();
    long price = 1_000L;
    for (var key : keys) putCell(key, price += 1_000L);

    var first = store.findCellsUnlessError(keys).orElseThrow();
    var second = store.findCellsUnlessError(keys).orElseThrow();

    assertThat(second).hasSize(20).isEqualTo(first);
    for (var key : keys) assertThat(second.get(key)).as(key).isSameAs(first.get(key));
    verify(values, times(2)).multiGet(anyCollection());
  }

  /** 칸이 새로 저장되거나, 만료되거나, 읽지 못하는 글로 바뀌면 들고 있던 칸을 주지 않고 칸마다 읽던 것과 같다. */
  @Test
  void 칸이_바뀌거나_없어지거나_깨지면_새로_읽은_값이다() throws Exception {
    var keys = gemKeys();
    for (var key : keys) putCell(key, 5_000L);
    var first = store.findCellsUnlessError(keys).orElseThrow();

    putCell(keys.get(0), 7_000L);
    cells.remove(AuctionStore.CELL_PREFIX + keys.get(1));
    cells.put(AuctionStore.CELL_PREFIX + keys.get(2), "{not json");
    var second = store.findCellsUnlessError(keys).orElseThrow();

    assertThat(second.get(keys.get(0)).minBuyPrice()).isEqualTo(7_000L);
    assertThat(second).doesNotContainKeys(keys.get(1), keys.get(2)).hasSize(18);
    for (var key : keys.subList(3, 20)) assertThat(second.get(key)).isSameAs(first.get(key));
    assertSameAsPerKey();
  }

  /** 저장소(MGET)로 읽은 표가 칸마다 findCell·findLastCell로 읽은 표와 같다. */
  private List<MarketAuctionService.GemCell> assertSameAsPerKey() {
    var gems = service(store, AuctionSwitch.ON).cachedGems();
    assertThat(gems).hasSize(20).isEqualTo(service(perKey(), AuctionSwitch.ON).cachedGems());
    return gems;
  }

  /** 칸마다 읽는 기준: findCell·findLastCell만 같은 저장소로 보내고, 그 밖은 포트의 기본 동작. */
  private AuctionPort perKey() {
    var port = mock(AuctionPort.class, CALLS_REAL_METHODS);
    doAnswer(invocation -> store.findCell(invocation.getArgument(0)))
        .when(port)
        .findCell(anyString());
    doAnswer(invocation -> store.findLastCell(invocation.getArgument(0)))
        .when(port)
        .findLastCell(anyString());
    return port;
  }

  private MarketAuctionService service(AuctionPort port, AuctionSwitch auctionSwitch) {
    return new MarketAuctionService(
        port,
        mock(AuctionSearchPort.class),
        mock(LostArkRequestGate.class),
        clock,
        new MarketMetrics(meters),
        auctionSwitch);
  }

  /** 보석 표 칸의 캐시 키(겁화·작열 10 → 1레벨, 표 순서). */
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

  private void putCell(String key, long price) {
    cells.put(
        AuctionStore.CELL_PREFIX + key,
        mapper.writeValueAsString(new AuctionCell(price, 5, OBSERVED)));
  }

  private void putLast(String key, long price) {
    lasts.put(
        AuctionStore.LAST_PREFIX + key,
        mapper.writeValueAsString(new AuctionCell(price, 3, OBSERVED.minusSeconds(600))));
  }
}
