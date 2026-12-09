package com.loakraken.market.infrastructure;

import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.*;
import com.loakraken.market.application.MarketMetrics.Kind;
import com.loakraken.market.application.MarketMetrics.Outcome;
import com.loakraken.market.domain.MarketTab;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class ValkeyMarketCache implements MarketCache {
  private static final String OPTIONS_KEY = "market:v1:options";
  private static final String RELIC_BOOKS_KEY = "market:v1:relic-books";
  private static final String RELIC_BOOK_ICONS_KEY = "market:v1:relic-book-icons";
  private static final String REFINING_MATERIALS_KEY = "market:v1:refining-materials";

  /** 뒤에 분류 코드를 붙인다(생활 90000·전투 용품 60000). */
  private static final String LIFE_MATERIALS_KEY = "market:v1:category-scan:";

  private final StringRedisTemplate redis;
  private final JsonMapper mapper;
  private final MarketCacheProperties properties;
  private final MarketMetrics metrics;
  private final Clock clock;
  private final MarketSnapshotMemo snapshots;

  @Autowired
  ValkeyMarketCache(
      StringRedisTemplate redis,
      JsonMapper mapper,
      MarketCacheProperties properties,
      MarketMetrics metrics,
      Clock clock,
      MarketSnapshotMemo snapshots) {
    this.redis = redis;
    this.mapper = mapper;
    this.properties = properties;
    this.metrics = metrics;
    this.clock = clock;
    this.snapshots = snapshots;
  }

  /** 시험용: 자기 스냅숏 메모를 쓴다. */
  ValkeyMarketCache(
      StringRedisTemplate redis,
      JsonMapper mapper,
      MarketCacheProperties properties,
      MarketMetrics metrics,
      Clock clock) {
    this(redis, mapper, properties, metrics, clock, new MarketSnapshotMemo());
  }

  public Optional<MarketResult> findPrices(MarketSource source, MarketSearch search) {
    return read(
        priceKey(source, search),
        MarketResult.class,
        Kind.PRICES,
        result ->
            result.source() == source
                && result.search().equals(search)
                && fresh(result.observedAt(), pricesTtl(search)));
  }

  public void savePrices(MarketResult result) {
    write(
        priceKey(result.source(), result.search()),
        result,
        pricesTtl(result.search()),
        Kind.PRICES);
  }

  /** 천천히 바뀌는 분류(아바타·장비 상자)는 가격 캐시를 길게 둔다(#11 공식 호출 예산). */
  private Duration pricesTtl(MarketSearch search) {
    return MarketTab.slowCategory(search.categoryCode())
        ? properties.slowPricesTtl()
        : properties.pricesTtl();
  }

  /** 천천히 바뀌는 탭은 탭 전체 스캔도 그 가격 캐시와 같은 시간 둔다. */
  private Duration boardScanTtl(MarketTab tab) {
    return tab.slowMoving() ? properties.slowPricesTtl() : properties.boardScanTtl();
  }

  public Optional<MarketOptionsResult> findOptions() {
    return read(
        OPTIONS_KEY,
        MarketOptionsResult.class,
        Kind.OPTIONS,
        result -> fresh(result.observedAt(), properties.optionsTtl()));
  }

  public void saveOptions(MarketOptionsResult result) {
    write(OPTIONS_KEY, result, properties.optionsTtl(), Kind.OPTIONS);
  }

  public Optional<MarketItemHistoryResult> findItemHistory(long itemId) {
    return read(
        historyKey(itemId),
        MarketItemHistoryResult.class,
        Kind.ITEM_HISTORY,
        result ->
            result.history() != null
                && result.history().itemId() == itemId
                && fresh(result.observedAt(), properties.historyTtl()));
  }

  public void saveItemHistory(MarketItemHistoryResult result) {
    write(
        historyKey(result.history().itemId()), result, properties.historyTtl(), Kind.ITEM_HISTORY);
  }

  @Override
  public Map<Long, MarketItemHistoryResult> findItemHistories(Collection<Long> itemIds) {
    var ids = itemIds.stream().distinct().toList();
    if (ids.isEmpty()) return Map.of();
    List<String> values;
    try {
      values =
          redis.opsForValue().multiGet(ids.stream().map(ValkeyMarketCache::historyKey).toList());
    } catch (DataAccessException exception) {
      metrics.cache(Kind.ITEM_HISTORY, Outcome.READ_ERROR);
      throw unavailable();
    }
    var result = new LinkedHashMap<Long, MarketItemHistoryResult>();
    for (int i = 0; i < ids.size(); i++) {
      var json = values == null ? null : values.get(i);
      if (json == null) {
        metrics.cache(Kind.ITEM_HISTORY, Outcome.MISS);
        continue;
      }
      try {
        var value = mapper.readValue(json, MarketItemHistoryResult.class);
        if (value != null
            && value.history() != null
            && value.history().itemId() == ids.get(i)
            && fresh(value.observedAt(), properties.historyTtl())) {
          metrics.cache(Kind.ITEM_HISTORY, Outcome.HIT);
          result.put(ids.get(i), value);
          continue;
        }
      } catch (JacksonException | IllegalArgumentException ignored) {
        // 보드 보강은 읽기 전용이다. 손상 항목은 단건 조회 경로가 정리한다.
      }
      metrics.cache(Kind.ITEM_HISTORY, Outcome.INVALID);
    }
    return result;
  }

  public Optional<MarketBoardScan> findBoardScan(MarketTab tab, Integer tier) {
    return read(
        boardKey(tab, tier),
        MarketBoardScan.class,
        Kind.BOARD_SCAN,
        scan ->
            scan.tab() == tab
                && Objects.equals(scan.tier(), tier)
                && fresh(scan.observedAt(), boardScanTtl(tab)));
  }

  public void saveBoardScan(MarketBoardScan scan) {
    write(boardKey(scan.tab(), scan.tier()), scan, boardScanTtl(scan.tab()), Kind.BOARD_SCAN);
    // 아크 그리드 탭 기본 티어 스캔은 젬 교체 순위용 스냅숏으로도 둔다(보드 화면은 3분 그대로 새롭게, 순위는 예열 사이에 비지 않게).
    if (scan.tab() == MarketTab.ARK_GRID
        && Objects.equals(scan.tier(), MarketTab.ARK_GRID.defaultTier()))
      write(ARK_GRID_GEM_SNAPSHOT_KEY, scan, ARK_GRID_GEM_SNAPSHOT_TTL, Kind.BOARD_SCAN);
  }

  /** 젬 교체 순위용 마지막 아크 그리드 탭 스캔(15분). 젬 순위 예열(10분마다)이 다음 예열까지 비지 않게 주기보다 길다. */
  static final Duration ARK_GRID_GEM_SNAPSHOT_TTL = Duration.ofMinutes(15);

  static final String ARK_GRID_GEM_SNAPSHOT_KEY = "market:v1:ark-grid-gem-snapshot";

  @Override
  public Optional<MarketBoardScan> findArkGridGemSnapshot() {
    return arkGridGemSnapshot(null);
  }

  private Optional<MarketBoardScan> arkGridGemSnapshot(Raw prefetched) {
    return readSnapshot(
        ARK_GRID_GEM_SNAPSHOT_KEY,
        MarketBoardScan.class,
        Kind.BOARD_SCAN,
        scan ->
            scan.tab() == MarketTab.ARK_GRID && fresh(scan.observedAt(), ARK_GRID_GEM_SNAPSHOT_TTL),
        prefetched);
  }

  /** 요청 하나가 쓰는 시세 스냅숏 세 키(#1418). 이 차례로 MGET한다. */
  static final List<String> SNAPSHOT_KEYS =
      List.of(REFINING_MATERIALS_KEY, RELIC_BOOKS_KEY, ARK_GRID_GEM_SNAPSHOT_KEY);

  @Override
  public MarketSnapshotSource snapshotBatch() {
    return new SnapshotBatch();
  }

  /** 묶음 읽기로 받은 키 하나의 글. 키가 없으면 json이 null이다. */
  private record Raw(String json) {}

  /**
   * 요청 하나의 시세 스냅숏 묶음(#1418). 만들 때는 읽지 않고, 세 키 가운데 하나를 처음 찾을 때 MGET 한 번으로 셋을 받는다. 키마다 받은 글은 한 번만
   * 쓰고(같은 키를 다시 찾으면 지금처럼 GET), 글을 다루는 길(푼 값 기억, 지표, 손상·만료 지우기)은 GET으로 받은 글과 같다. MGET이 실패하거나 받은 수가
   * 다르면 아무것도 두지 않고 키마다 지금처럼 GET한다(그 실패는 키마다의 GET이 read_error로 센다). MGET이 빈 값으로 준 키는 없는 키로 읽는다 (GET을
   * 더 하지 않음). MGET은 글이 아닌 다른 종류 값도 빈 값으로 주지만(GET이면 오류), 세 키는 이 클래스가 SET으로만 쓰므로 그런 값은 생기지 않는다. 생기더라도
   * 없는 키로 읽혀 스냅숏 없음과 같은 답이다.
   */
  private final class SnapshotBatch implements MarketSnapshotSource, SnapshotBatchCells {
    private boolean read;
    private boolean failed;
    private Map<String, Raw> raws;

    private synchronized Raw take(String key) {
      if (!read) {
        try {
          readAll(List.of());
        } catch (DataAccessException exception) {
          // 키마다 지금처럼 GET한다.
        }
      }
      return raws == null ? null : raws.remove(key);
    }

    /**
     * 묶음을 아직 읽지 않았으면 세 키와 keys를 MGET 한 번으로 받고 keys의 글(keys 차례, 없는 키는 null)을 준다. 세 키의 글은 묶음에 남아 뒤의
     * 스냅숏 찾기가 쓴다.
     *
     * <p>null은 두 경우다: 묶음을 이미 읽었거나(스냅숏을 먼저 찾은 요청), 받은 수가 달랐다. 두 경우 모두 부르는 쪽은 keys를 따로 읽으면 된다(뒤의 경우 세
     * 키도 키마다 GET). MGET이 실패하면 예외를 그대로 던지고 묶음을 실패로 둔다: 부르는 쪽은 그 읽기의 실패로 다루고, 세 키는 키마다 GET한다. 저장소가 잠깐
     * 흔들려 이 MGET 하나만 실패하면, 따로 읽던 때(칸 MGET만 실패하고 세 키 MGET은 됨)보다 왕복이 두 번 는다(세 키 MGET 하나 대신 GET 셋). 값은
     * 같다.
     */
    @Override
    public synchronized List<String> takeWith(List<String> keys) {
      if (read) return null;
      var values = readAll(keys);
      return values == null ? null : values.subList(SNAPSHOT_KEYS.size(), values.size());
    }

    /**
     * 세 키와 extra를 MGET 한 번으로 받는다. 세 키의 글은 raws에 두고, 받은 글 전체(세 키 다음 extra 차례)를 준다. 받은 수가 다르면 아무것도 두지
     * 않고 null. MGET이 실패하면 failed로 두고 그 예외를 다시 던진다.
     */
    private List<String> readAll(List<String> extra) {
      read = true;
      var keys = new java.util.ArrayList<String>(SNAPSHOT_KEYS);
      keys.addAll(extra);
      List<String> values;
      try {
        values = redis.opsForValue().multiGet(keys);
      } catch (DataAccessException exception) {
        failed = true;
        throw exception;
      }
      if (values == null || values.size() != keys.size()) return null;
      raws = new java.util.HashMap<>();
      for (int i = 0; i < SNAPSHOT_KEYS.size(); i++)
        raws.put(SNAPSHOT_KEYS.get(i), new Raw(values.get(i)));
      return values;
    }

    @Override
    public synchronized boolean failed() {
      return failed;
    }

    @Override
    public Optional<RefiningMaterialScan> findRefiningMaterials() {
      return refiningMaterials(take(REFINING_MATERIALS_KEY));
    }

    @Override
    public Optional<RelicBookScan> findRelicBooks() {
      return relicBooks(take(RELIC_BOOKS_KEY));
    }

    @Override
    public Optional<MarketBoardScan> findArkGridGemSnapshot() {
      return arkGridGemSnapshot(take(ARK_GRID_GEM_SNAPSHOT_KEY));
    }
  }

  /**
   * 거래량 지도 TTL: 보드가 거슬러 찾는 7일 + 하루 여유. 돌림 탭(아바타)은 한 바퀴에 약 5일이라 그 사이 값을 날짜와 함께 보이려고 늘렸다(PM 11-13,
   * 11-08의 ≤ 36시간에서 바꿈). 같은 공식 일별 거래량은 이미 일별 시세 표(market_price_daily)에 지우지 않고 남는다.
   */
  static final Duration VOLUME_TTL = Duration.ofDays(8);

  /** 하루 공식 호출 카운터 TTL(그날 + 여유). */
  static final Duration VOLUME_CALLS_TTL = Duration.ofHours(36);

  /** 돌림 탭 위치 TTL. 한 바퀴보다 넉넉히. 없어지면 1페이지부터 다시 돈다. */
  static final Duration VOLUME_CURSOR_TTL = Duration.ofDays(30);

  private static String volumeKey(java.time.LocalDate day) {
    return "market:v1:volume:" + day;
  }

  private static String volumeCallsKey(java.time.LocalDate day) {
    return "market:v1:volume-calls:" + day;
  }

  private static String bootPassCallsKey(java.time.LocalDate day) {
    return "market:v1:boot-pass-calls:" + day;
  }

  @Override
  public long addBootPassCalls(java.time.LocalDate day, int calls) {
    try {
      Long count = redis.opsForValue().increment(bootPassCallsKey(day), calls);
      redis.expire(bootPassCallsKey(day), VOLUME_CALLS_TTL);
      return count == null ? Long.MAX_VALUE : count;
    } catch (DataAccessException exception) {
      metrics.cache(Kind.AUCTION_SEARCH, Outcome.WRITE_ERROR);
      return Long.MAX_VALUE;
    }
  }

  @Override
  public Map<Long, com.loakraken.market.domain.MarketVolume> findVolumes(
      java.time.LocalDate day, Collection<Long> itemIds) {
    if (itemIds.isEmpty()) return Map.of();
    var ids = List.copyOf(itemIds);
    try {
      var values =
          redis
              .<String, String>opsForHash()
              .multiGet(volumeKey(day), ids.stream().map(String::valueOf).toList());
      var result = new LinkedHashMap<Long, com.loakraken.market.domain.MarketVolume>();
      for (int i = 0; i < ids.size(); i++) {
        var value = values.get(i);
        if (value == null) continue;
        var parts = value.split(",");
        if (parts.length != 3) continue;
        try {
          result.put(
              ids.get(i),
              new com.loakraken.market.domain.MarketVolume(
                  ids.get(i),
                  java.time.LocalDate.parse(parts[0]),
                  Long.parseLong(parts[1]),
                  Long.parseLong(parts[2])));
        } catch (RuntimeException ignored) {
          // 모양이 다른 값은 없는 것으로 본다.
        }
      }
      return result;
    } catch (DataAccessException exception) {
      metrics.cache(Kind.VOLUME, Outcome.READ_ERROR);
      return Map.of();
    }
  }

  @Override
  public void saveVolumes(
      java.time.LocalDate day, Collection<com.loakraken.market.domain.MarketVolume> volumes) {
    if (volumes.isEmpty()) return;
    var fields = new LinkedHashMap<String, String>();
    for (var volume : volumes)
      fields.put(
          String.valueOf(volume.itemId()),
          volume.volumeDate() + "," + volume.yesterday() + "," + volume.sevenDay());
    try {
      redis.opsForHash().putAll(volumeKey(day), fields);
      redis.expire(volumeKey(day), VOLUME_TTL);
    } catch (DataAccessException exception) {
      metrics.cache(Kind.VOLUME, Outcome.WRITE_ERROR);
    }
  }

  @Override
  public long addVolumeCalls(java.time.LocalDate day, int calls) {
    try {
      Long count = redis.opsForValue().increment(volumeCallsKey(day), calls);
      redis.expire(volumeCallsKey(day), VOLUME_CALLS_TTL);
      return count == null ? Long.MAX_VALUE : count;
    } catch (DataAccessException exception) {
      metrics.cache(Kind.VOLUME, Outcome.WRITE_ERROR);
      return Long.MAX_VALUE;
    }
  }

  private static String volumeCursorKey(com.loakraken.market.domain.MarketTab tab) {
    return "market:v1:volume-cursor:" + tab.name();
  }

  @Override
  public Optional<com.loakraken.market.application.MarketVolumeCursor> findVolumeCursor(
      com.loakraken.market.domain.MarketTab tab) {
    try {
      var value = redis.opsForValue().get(volumeCursorKey(tab));
      if (value == null) return Optional.empty();
      var parts = value.split(",");
      // "page,date" 또는 "page,date,attempts"(페이지 재시도 수, 없으면 0)
      if (parts.length != 2 && parts.length != 3) return Optional.empty();
      return Optional.of(
          new com.loakraken.market.application.MarketVolumeCursor(
              Integer.parseInt(parts[0]),
              java.time.LocalDate.parse(parts[1]),
              parts.length == 3 ? Integer.parseInt(parts[2]) : 0));
    } catch (DataAccessException exception) {
      metrics.cache(Kind.VOLUME, Outcome.READ_ERROR);
      return Optional.empty();
    } catch (RuntimeException exception) {
      // 모양이 다른 값은 없는 것으로 본다(1페이지부터).
      return Optional.empty();
    }
  }

  @Override
  public void saveVolumeCursor(
      com.loakraken.market.domain.MarketTab tab,
      com.loakraken.market.application.MarketVolumeCursor cursor) {
    try {
      redis
          .opsForValue()
          .set(
              volumeCursorKey(tab),
              cursor.page() + "," + cursor.cycleStartedOn() + "," + cursor.attempts(),
              VOLUME_CURSOR_TTL);
    } catch (DataAccessException exception) {
      metrics.cache(Kind.VOLUME, Outcome.WRITE_ERROR);
    }
  }

  @Override
  public Optional<RelicBookScan> findRelicBooks() {
    return relicBooks(null);
  }

  private Optional<RelicBookScan> relicBooks(Raw prefetched) {
    // 만료는 키 TTL(예열 주기 × 3)로 정한다.
    return readSnapshot(
        RELIC_BOOKS_KEY, RelicBookScan.class, Kind.RELIC_BOOKS, scan -> true, prefetched);
  }

  @Override
  public void saveRelicBooks(RelicBookScan scan, Duration ttl) {
    write(RELIC_BOOKS_KEY, scan, ttl, Kind.RELIC_BOOKS);
  }

  /**
   * 만료 없는 해시(volatile-lru에서 지워지지 않음). 없으면 빈 값. 읽다 실패하면 시세 스캔 읽기와 같이 예외를 낸다: 빈 값으로 넘기면 각인서 스냅숏이 실패를
   * 모르고, 아이콘 없이 만든 스펙업 목록이 캐시에 남는다(코드 리뷰 #1449 P3). 읽는 곳(각인서 스냅숏)은 예외를 실패로 세고 아이콘은 빈 값으로 둔다.
   */
  @Override
  public java.util.Map<String, String> findRelicBookIcons() {
    try {
      var result = new java.util.HashMap<String, String>();
      redis
          .opsForHash()
          .entries(RELIC_BOOK_ICONS_KEY)
          .forEach((name, icon) -> result.put(name.toString(), icon.toString()));
      return result;
    } catch (DataAccessException exception) {
      // 아이콘 읽기 실패도 각인서 묶음(relic_books)의 read_error로 센다(새 꼬리표 값을 만들지 않음).
      metrics.cache(Kind.RELIC_BOOKS, Outcome.READ_ERROR);
      throw unavailable();
    }
  }

  @Override
  public void saveRelicBookIcons(java.util.Map<String, String> icons) {
    if (icons.isEmpty()) return;
    try {
      redis.opsForHash().putAll(RELIC_BOOK_ICONS_KEY, icons);
    } catch (DataAccessException exception) {
      // 아이콘 저장 실패는 시세에 영향이 없다(다음 스캔에서 다시 씀).
    }
  }

  @Override
  public Optional<com.loakraken.market.application.RefiningMaterialScan> findRefiningMaterials() {
    return refiningMaterials(null);
  }

  private Optional<RefiningMaterialScan> refiningMaterials(Raw prefetched) {
    // 만료는 키 TTL(예열 주기 × 3)로 정한다.
    return readSnapshot(
        REFINING_MATERIALS_KEY,
        RefiningMaterialScan.class,
        Kind.REFINING_MATERIALS,
        scan -> true,
        prefetched);
  }

  @Override
  public void saveRefiningMaterials(
      com.loakraken.market.application.RefiningMaterialScan scan, Duration ttl) {
    write(REFINING_MATERIALS_KEY, scan, ttl, Kind.REFINING_MATERIALS);
  }

  @Override
  public Optional<com.loakraken.market.application.LifeMaterialScan> findLifeMaterials(
      int category) {
    // 만료는 키 TTL(예열 주기 × 3)로 정한다.
    return read(
        LIFE_MATERIALS_KEY + category,
        com.loakraken.market.application.LifeMaterialScan.class,
        Kind.LIFE_MATERIALS,
        scan -> true);
  }

  @Override
  public void saveLifeMaterials(
      int category, com.loakraken.market.application.LifeMaterialScan scan, Duration ttl) {
    write(LIFE_MATERIALS_KEY + category, scan, ttl, Kind.LIFE_MATERIALS);
  }

  private static String boardKey(MarketTab tab, Integer tier) {
    return "market:v1:board-scan:" + tab.name() + ":" + (tier == null ? "all" : tier);
  }

  private static String historyKey(long itemId) {
    return "market:v1:item-history:" + itemId;
  }

  private boolean fresh(Instant observedAt, Duration ttl) {
    var now = clock.instant();
    return !observedAt.isAfter(now) && observedAt.isAfter(now.minus(ttl));
  }

  private <T> Optional<T> read(String key, Class<T> type, Kind kind, Predicate<T> valid) {
    return read(key, type, kind, valid, false, null);
  }

  /**
   * 예열 때만 바뀌는 공유 스냅숏: 같은 글이면 푼 값을 다시 쓴다({@link MarketSnapshotMemo}). prefetched는 묶음 읽기로 이미 받은
   * 글이고(#1418), null이면 지금처럼 GET한다.
   */
  private <T> Optional<T> readSnapshot(
      String key, Class<T> type, Kind kind, Predicate<T> valid, Raw prefetched) {
    return read(key, type, kind, valid, true, prefetched);
  }

  private <T> Optional<T> read(
      String key, Class<T> type, Kind kind, Predicate<T> valid, boolean snapshot, Raw prefetched) {
    try {
      var json = prefetched != null ? prefetched.json() : redis.opsForValue().get(key);
      if (json == null) {
        // 만료로 비면 들고 있던 값도 버린다(코드 리뷰 #1393 P3-1).
        if (snapshot) snapshots.drop(key);
        metrics.cache(kind, Outcome.MISS);
        return Optional.empty();
      }
      try {
        T value;
        if (snapshot) {
          var parsed = new boolean[1];
          value =
              snapshots.parse(
                  key,
                  json,
                  type,
                  raw -> {
                    parsed[0] = true;
                    return mapper.readValue(raw, type);
                  });
          metrics.snapshotMemo(kind, parsed[0]);
        } else value = mapper.readValue(json, type);
        if (value != null && valid.test(value)) {
          metrics.cache(kind, Outcome.HIT);
          return Optional.of(value);
        }
      } catch (JacksonException | IllegalArgumentException ignored) {
        // 손상 데이터는 삭제 성공 후에만 미적중으로 처리한다.
      }
      metrics.cache(kind, Outcome.INVALID);
      if (snapshot) snapshots.drop(key);
      redis.delete(key);
      metrics.cache(kind, Outcome.MISS);
      return Optional.empty();
    } catch (DataAccessException exception) {
      metrics.cache(kind, Outcome.READ_ERROR);
      throw unavailable();
    }
  }

  private void write(String key, Object result, Duration ttl, Kind kind) {
    try {
      redis.opsForValue().set(key, mapper.writeValueAsString(result), ttl);
      metrics.cache(kind, Outcome.WRITE_SUCCESS);
    } catch (DataAccessException | JacksonException exception) {
      metrics.cache(kind, Outcome.WRITE_ERROR);
      throw unavailable();
    }
  }

  private String priceKey(MarketSource source, MarketSearch search) {
    try {
      var bytes = mapper.writeValueAsBytes(new PriceKey(source, search));
      return "market:v1:prices:"
          + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
    }
  }

  private BusinessException unavailable() {
    return new BusinessException(MarketErrorCode.MARKET_CACHE_UNAVAILABLE);
  }

  private record PriceKey(MarketSource source, MarketSearch search) {}
}
