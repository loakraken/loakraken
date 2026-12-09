package com.loakraken.market.application;

import com.loakraken.common.api.BusinessException;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.AuctionPort.AuctionPage;
import com.loakraken.market.application.AuctionPort.AuctionQuery;
import com.loakraken.market.application.AuctionPort.EtcFilter;
import com.loakraken.market.domain.AuctionCatalog;
import com.loakraken.market.domain.AuctionCatalog.Grade;
import com.loakraken.market.domain.AuctionCatalog.Level;
import com.loakraken.market.domain.AuctionCatalog.PolishOption;
import com.loakraken.market.domain.AuctionCatalog.Role;
import com.loakraken.market.domain.AuctionCatalog.Slot;
import com.loakraken.market.domain.GemSkillCatalog;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * 경매장 보석·장신구 시세 표(auction-board-v1).
 *
 * <p>표의 칸마다 공식 검색이 1회 든다(보석 20칸, 장신구 표 19~24칸). 사용자 검색을 보호하기 위해 칸을 따로 3분 캐시하고, 비어 있는 칸만 {@code
 * gate.withClientBucket(RESERVE, BOARD_FILL, BOARD_FILL_ALL, …)}로 채운다. 공유 게이트가 사용자 몫(reserve)을 남기는지
 * 판정과 기록을 한 번에 하므로, 다른 요청·인스턴스가 끼어들어도 사용자 몫을 파고들지 않는다(#130). 칸 채우기는 방문자의 공식 호출 한도(OFFICIAL)가 아니라 표
 * 채우기 몫(클라이언트당 10·전체 40)에 매긴다(PM 총괄 12-05: 재시작 직후 표를 몇 번 보면 그 방문자의 매물 목록이 막혔다). 한도에 걸리면 남은 칸은 다음
 * 요청으로 미룬다. 한 요청에 최대 {@link #MAX_FETCH_PER_REQUEST}칸, 동시에 한 요청만 채운다. 채우지 못한 칸은 PENDING으로 준다. 전일 대비는
 * 우리가 관측한 KST 날짜별 마지막 최저가로 계산한다.
 *
 * <p>한 요청이 채우는 칸을 적게 둔다(#526): 캐시가 빈 순간의 방문 한 번이 표 전체(보석 20칸)를 한꺼번에 부르면 몇 명만 와도 사용자 몫을 다 쓴다. 남은 칸은
 * PENDING으로 두고 다음 요청이 이어서 채운다.
 */
@Service
public class MarketAuctionService {
  public static final int MAX_FETCH_PER_REQUEST = 5;
  public static final int RESERVE = 40;

  private static final com.loakraken.common.lostark.ClientLimiter.Bucket BOARD_FILL =
      com.loakraken.common.lostark.ClientLimiter.Bucket.BOARD_FILL;
  private static final com.loakraken.common.lostark.ClientLimiter.Bucket BOARD_FILL_ALL =
      com.loakraken.common.lostark.ClientLimiter.Bucket.BOARD_FILL_ALL;
  public static final ZoneId KST = ZoneId.of("Asia/Seoul");
  private static final Logger log = LoggerFactory.getLogger(MarketAuctionService.class);
  private final AuctionPort auctions;
  private final AuctionSearchPort search;
  private final LostArkRequestGate gate;
  private final Clock clock;
  private final ReentrantLock fillLock = new ReentrantLock();
  private final MarketMetrics metrics;
  private final AuctionSwitch auctionSwitch;

  // 일별 최저가 기록(최대 24회)은 요청 밖 단일 작업자가 쓴다(PM-백엔드 #139 P2). 대기열이 차면 버리고 다음 관측에서 다시 쓴다.
  private final java.util.concurrent.Executor dailyWriter;

  @org.springframework.beans.factory.annotation.Autowired
  public MarketAuctionService(
      AuctionPort auctions,
      AuctionSearchPort search,
      LostArkRequestGate gate,
      Clock clock,
      MarketMetrics metrics,
      AuctionSwitch auctionSwitch) {
    this(
        auctions,
        search,
        gate,
        clock,
        metrics,
        new java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(200),
            Thread.ofVirtual().name("auction-daily-", 0).factory(),
            new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy()),
        auctionSwitch);
  }

  @jakarta.annotation.PreDestroy
  void shutdown() {
    if (dailyWriter instanceof java.util.concurrent.ExecutorService executor) executor.shutdown();
  }

  /** 테스트: 일별 기록 작업자를 바꾼다(예: Runnable::run). */
  MarketAuctionService(
      AuctionPort auctions,
      AuctionSearchPort search,
      LostArkRequestGate gate,
      Clock clock,
      MarketMetrics metrics,
      java.util.concurrent.Executor dailyWriter) {
    this(auctions, search, gate, clock, metrics, dailyWriter, AuctionSwitch.ON);
  }

  /** 테스트: 일별 기록 작업자와 경매장 스위치를 바꾼다. */
  MarketAuctionService(
      AuctionPort auctions,
      AuctionSearchPort search,
      LostArkRequestGate gate,
      Clock clock,
      MarketMetrics metrics,
      java.util.concurrent.Executor dailyWriter,
      AuctionSwitch auctionSwitch) {
    this.auctionSwitch = auctionSwitch;
    this.dailyWriter = dailyWriter;
    this.metrics = metrics;
    this.auctions = auctions;
    this.search = search;
    this.gate = gate;
    this.clock = clock;
  }

  public enum Status {
    READY,
    PENDING
  }

  public List<GemCell> gems() {
    if (!auctionSwitch.on()) return pendingGems();
    var cells = new LinkedHashMap<String, GemSpec>();
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--)
        cells.put(
            gemQuery(kind, level, 1).key(), new GemSpec(kind, level, gemQuery(kind, level, 1)));
    // 한 요청 안에서는 '전날'을 한 날짜로 본다(자정을 넘는 요청에서 칸마다 다른 전날을 쓰지 않게, 코드 리뷰 10-25).
    var today = LocalDate.now(clock.withZone(KST));
    var filled = fill(cells.values().stream().map(GemSpec::query).toList(), today);
    // 3분 칸이 비었고 이번에 채우지 못했으면 마지막 관측 값을 그 시각과 함께 보인다(PENDING 대신, PM 총괄 승인 10-25).
    var lasts = new LinkedHashMap<String, AuctionCell>();
    for (var key : cells.keySet())
      if (filled.get(key).cell() == null)
        auctions.findLastCell(key).ifPresent(cell -> lasts.put(key, cell));
    var previous = previousOf(List.copyOf(lasts.keySet()), today);
    var result = new ArrayList<GemCell>();
    for (var spec : cells.values()) {
      var value = filled.get(spec.query().key());
      var last = lasts.get(spec.query().key());
      var cell = value.cell() != null ? value.cell() : last;
      result.add(
          new GemCell(
              spec.kind(),
              spec.level(),
              AuctionCatalog.gemName(spec.kind(), spec.level()),
              cell,
              last != null
                  ? changeRate(last, previous.get(spec.query().key()))
                  : value.previousDayChangeRate(),
              cell == null ? Status.PENDING : Status.READY,
              last != null));
    }
    return result;
  }

  /**
   * 보석 시세 표를 캐시에서만 읽는다(#315 스펙업 가이드). 빈 칸을 채우려고 공식 API를 부르지 않으므로, 아직 관측하지 못한 칸은 PENDING이다. 전일 대비는
   * 주지 않는다(null).
   */
  public List<GemCell> cachedGems() {
    return readGems(false, null).orElseThrow();
  }

  /**
   * {@link #cachedGems}와 같은 표이고, 칸 20개를 요청의 시세 스냅숏 묶음 batch와 같은 저장소 왕복에 읽는다(묶음의 첫 읽기일 때, (3a)).
   * batch가 null이면 cachedGems와 같다. 시험의 이 서비스 가짜(@MockitoBean)는 이 읽기에 {@link #cachedGems()}의 답을 준다(시험
   * 쪽 GemBatchMockListener): 이 읽기의 뜻을 바꾸면 그 시험 도우미도 같이 본다.
   */
  public List<GemCell> cachedGems(MarketSnapshotSource batch) {
    return readGems(false, batch).orElseThrow();
  }

  /**
   * {@link #cachedGems}와 같은 표이고, 칸이나 마지막 값을 읽다 저장소를 쓰지 못했으면 빈 값이다. 요청 하나의 시세 읽기는 빈 값이면 그 표를 두지 않고
   * cachedGems로 읽는다(PM 총괄 12-07 S9a).
   */
  public Optional<List<GemCell>> cachedGemsUnlessError() {
    return readGems(true, null);
  }

  /**
   * {@link #cachedGemsUnlessError()}와 같고, 칸은 {@link #cachedGems(MarketSnapshotSource)}처럼 묶음과 같이
   * 읽는다. 시험의 이 서비스 가짜는 이 읽기에 {@link #cachedGemsUnlessError()}의 답을 준다(시험 쪽 GemBatchMockListener).
   */
  public Optional<List<GemCell>> cachedGemsUnlessError(MarketSnapshotSource batch) {
    return readGems(true, batch);
  }

  /**
   * checked면 저장소 실패에서 빈 값, 아니면 지금처럼 실패한 칸을 비운 표(빈 값이 되지 않음). batch가 있으면 칸 읽기를 그 묶음과 같은 왕복에
   * 싣는다(값·실패는 같음).
   */
  private Optional<List<GemCell>> readGems(boolean checked, MarketSnapshotSource batch) {
    if (!auctionSwitch.on()) return Optional.of(pendingGems());
    // 20칸을 왕복 한 번으로 읽는다(칸마다 GET이면 목록 하나에 왕복 60번, PM 총괄 12-07). 값은 칸마다 읽던 것과 같다.
    var keys = new ArrayList<String>();
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--)
        keys.add(gemQuery(kind, level, 1).key());
    // 칸 읽기(MGET)가 실패하면 checked는 빈 값, 아니면 빈 표(findCells와 같음).
    var read =
        batch == null
            ? auctions.findCellsUnlessError(keys)
            : auctions.findCellsUnlessError(keys, batch);
    if (read.isEmpty()) metrics.gemCellsReadError();
    if (checked && read.isEmpty()) return Optional.empty();
    Map<String, AuctionCell> cells = read.orElseGet(LinkedHashMap::new);
    // 3분 칸이 없으면 마지막 관측 값을 stale로(그 관측 시각과 함께 — 지금 시세처럼 보이지 않게, PM 총괄 10-25). 빈 칸들의 마지막 값은
    // 왕복 한 번으로 읽는다(빈 칸마다 HGET이면 요청 하나에 왕복 14번 안팎, 속도 조사 12-08). 값은 칸마다 읽던 것과 같다.
    var empty = keys.stream().filter(key -> !cells.containsKey(key)).toList();
    if (read.isPresent()) metrics.gemCellsRead(empty.size());
    var lasts = lastCells(empty, checked, read.isEmpty());
    if (lasts.isEmpty()) return Optional.empty();
    var result = new ArrayList<GemCell>();
    int index = 0;
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--) {
        var key = keys.get(index++);
        var cell = cells.get(key);
        AuctionCell last = cell == null ? lasts.get().get(key) : null;
        result.add(
            new GemCell(
                kind,
                level,
                AuctionCatalog.gemName(kind, level),
                cell != null ? cell : last,
                null,
                cell == null && last == null ? Status.PENDING : Status.READY,
                last != null));
      }
    return Optional.of(result);
  }

  /**
   * 빈 칸들의 마지막 관측 값(키 → 칸, 값이 있는 칸만). 한 번에 읽기가 실패하면 checked는 빈 값(칸마다 읽다 처음 실패에서 멈추던 것과 같음), 아니면 칸마다
   * 읽는다(실패한 칸만 빔 — 지금 길 그대로). 같은 표의 칸 읽기가 이미 실패했으면(cellsFailed, checked가 아닐 때만) 한 번에 읽기를 건너뛰고 바로
   * 칸마다 읽는다: 저장소가 멈췄을 때 실패 명령이 지금보다 늘지 않게(요청 하나의 저장소마다 실패 명령 상한, #1403·#1405).
   */
  private Optional<Map<String, AuctionCell>> lastCells(
      List<String> keys, boolean checked, boolean cellsFailed) {
    if (keys.isEmpty()) return Optional.of(Map.of());
    var read =
        cellsFailed
            ? Optional.<Map<String, AuctionCell>>empty()
            : auctions.findLastCellsUnlessError(keys);
    if (read.isPresent() || checked) return read;
    var lasts = new LinkedHashMap<String, AuctionCell>();
    for (var key : keys) auctions.findLastCell(key).ifPresent(cell -> lasts.put(key, cell));
    return Optional.of(lasts);
  }

  /**
   * 경매장 스위치가 꺼졌을 때의 보석 표: 20칸 모두 PENDING, 값·전일 대비·마지막 값 없음(캐시도 읽지 않음). 스펙업 보석 비용은 이 칸으로
   * PRICE_PENDING이 된다.
   */
  private static List<GemCell> pendingGems() {
    var result = new ArrayList<GemCell>();
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--)
        result.add(
            new GemCell(
                kind, level, AuctionCatalog.gemName(kind, level), null, null, Status.PENDING));
    return result;
  }

  public List<AccessorySlot> accessories(Grade grade, Role role, Integer minQuality) {
    var specs = new ArrayList<AccessorySpec>();
    for (var slot : Slot.values()) {
      var options = AuctionCatalog.options(role, slot);
      for (var levels : AuctionCatalog.combinations(options.size()))
        specs.add(
            new AccessorySpec(
                slot,
                options,
                levels,
                accessoryQuery(grade, slot, options, levels, minQuality, 1)));
    }
    // 표에 보이는 칸을 먼저 채우고, 표에서 뺀 중하·하중은 그 뒤에 채운다(스펙업 연마 비용이 같은 칸을 읽는다).
    var queries = new ArrayList<AuctionQuery>();
    for (var spec : specs) if (AuctionCatalog.shown(spec.levels())) queries.add(spec.query());
    for (var spec : specs) if (!AuctionCatalog.shown(spec.levels())) queries.add(spec.query());
    // 경매장 스위치가 꺼지면 칸을 채우지도, 캐시를 읽지도 않는다(모두 PENDING).
    Map<String, Filled> filled;
    if (auctionSwitch.on()) filled = fill(queries, LocalDate.now(clock.withZone(KST)));
    else {
      filled = new LinkedHashMap<>();
      for (var query : queries) filled.put(query.key(), new Filled(null, null));
    }
    var slots = new ArrayList<AccessorySlot>();
    for (var slot : Slot.values()) {
      var cells = new ArrayList<AccessoryCell>();
      for (var spec : specs) {
        if (spec.slot() != slot || !AuctionCatalog.shown(spec.levels())) continue;
        var value = filled.get(spec.query().key());
        cells.add(
            new AccessoryCell(
                spec.levels(),
                AuctionCatalog.label(spec.levels()),
                AuctionCatalog.optionLabels(spec.options(), spec.levels()),
                value.cell(),
                value.previousDayChangeRate(),
                value.cell() == null ? Status.PENDING : Status.READY));
      }
      slots.add(new AccessorySlot(slot, AuctionCatalog.options(role, slot), cells));
    }
    return slots;
  }

  public AuctionPage gemListings(String kind, int level, int page) {
    return listings(gemQuery(kind, level, page));
  }

  public AuctionPage accessoryListings(
      Grade grade, Role role, Slot slot, List<Level> levels, Integer minQuality, int page) {
    var options = AuctionCatalog.options(role, slot);
    if (levels.size() != options.size())
      throw new BusinessException(MarketErrorCode.INVALID_AUCTION_LEVELS);
    return listings(accessoryQuery(grade, slot, options, levels, minQuality, page));
  }

  /** 매물 목록은 1회 검색이다. 1분 캐시하고 사용자 요청과 같은 게이트를 쓴다. */
  private AuctionPage listings(AuctionQuery query) {
    // 경매장 스위치가 꺼지면 공식 호출·캐시 없이 빈 목록이다(입력 검사는 위에서 이미 했다).
    if (!auctionSwitch.on()) return new AuctionPage(0, List.of(), clock.instant());
    String key = query.key() + ":" + query.pageNo();
    var cached = auctions.findListings(key);
    if (cached.isPresent()) return cached.get();
    var page = search.search(query);
    auctions.saveListings(key, page);
    // 조건 붙은 검색(#542)은 GemSkillFilterService가 따로 하지만, 걸러진 최저가가 칸에 들어가지 않게 여기서도 막는다.
    if (query.pageNo() == 1 && !query.filtered()) remember(query.key(), toCell(page));
    return page;
  }

  private Map<String, Filled> fill(List<AuctionQuery> queries, LocalDate today) {
    var cells = new LinkedHashMap<String, AuctionCell>();
    for (var query : queries) cells.put(query.key(), auctions.findCell(query.key()).orElse(null));
    int fetched = 0;
    if (cells.containsValue(null) && fillLock.tryLock()) {
      try {
        for (var query : queries) {
          if (cells.get(query.key()) != null) continue;
          if (fetched == MAX_FETCH_PER_REQUEST) break;
          try {
            // 사용자 요청 중 호출이지만 채운 칸은 모두가 함께 쓰므로(3분 캐시) 방문자의 공식 호출 한도(OFFICIAL)가 아니라 표 채우기 몫에 매긴다
            // (클라이언트당·전체, 봇은 봇 상한도 함께, PM 총괄 12-05). 한도에 걸리면 남은 칸은 PENDING으로 두고 다음 요청으로 미룬다.
            var cell =
                toCell(
                    gate.withClientBucket(
                        RESERVE, BOARD_FILL, BOARD_FILL_ALL, () -> search.search(query)));
            fetched++;
            cells.put(query.key(), cell);
            remember(query.key(), cell);
          } catch (BusinessException exception) {
            // 호출 한도·오류는 남은 칸을 다음 요청으로 미룬다.
            log.debug("경매장 칸을 채우지 못했습니다. 코드={}", exception.errorCode().code());
            break;
          }
        }
      } finally {
        fillLock.unlock();
      }
    }
    Map<String, Long> previous;
    try {
      previous = auctions.previousDay(List.copyOf(cells.keySet()), today);
    } catch (DataAccessException exception) {
      previous = Map.of();
    }
    var result = new LinkedHashMap<String, Filled>();
    for (var entry : cells.entrySet())
      result.put(
          entry.getKey(),
          new Filled(entry.getValue(), changeRate(entry.getValue(), previous.get(entry.getKey()))));
    return result;
  }

  /** 마지막 값으로 보이는 칸들의 전날 마지막 최저가(한 번에). 저장소 장애면 빈 값. */
  private Map<String, Long> previousOf(List<String> keys, LocalDate today) {
    if (keys.isEmpty()) return Map.of();
    try {
      return auctions.previousDay(keys, today);
    } catch (DataAccessException exception) {
      return Map.of();
    }
  }

  /** 보석 시세 표 칸 수(겁화·작열 × 1~10레벨). */
  public static final int GEM_CELLS =
      AuctionCatalog.GEM_KINDS.size() * AuctionCatalog.MAX_GEM_LEVEL;

  /** 예열 한 번의 결과. outcome: refreshed·capped·failed·idle(지표 태그). */
  /** lastKey: 마지막으로 다시 받은 칸 키(장신구 예열의 같은 칸 반복 감지용, 없으면 null). */
  public record GemWarm(int refreshed, String outcome, String lastKey) {
    public GemWarm(int refreshed, String outcome) {
      this(refreshed, outcome, null);
    }
  }

  /**
   * 보석 시세 표 칸 예열: 마지막 관측이 오래된 칸(없는 칸이 먼저)부터 count칸을 공식 경매장에서 다시 받아 칸(3분)·마지막 값·일별 기록에 남긴다(표 채우기와 같은
   * 저장 경로). allow는 예열 전체 분당 상한, call은 예열 게이트로 공식 호출을 감싼다. 한도·실패면 거기서 멈춘다.
   */
  public GemWarm warmGems(
      int count,
      java.util.function.BooleanSupplier allow,
      java.util.function.Function<java.util.function.Supplier<AuctionPage>, AuctionPage> call) {
    return warmGems(count, java.time.Duration.ZERO, allow, call);
  }

  /**
   * 3인자 warmGems와 같되, 마지막 관측이 fresh 안인 칸은 받지 않는다(기동 뒤 첫 판: 재시작이 이어져도 아직 새로운 칸은 다시 부르지 않게, 보안
   * 12-05). fresh가 0이면 모든 칸이 대상이다.
   */
  public GemWarm warmGems(
      int count,
      java.time.Duration fresh,
      java.util.function.BooleanSupplier allow,
      java.util.function.Function<java.util.function.Supplier<AuctionPage>, AuctionPage> call) {
    if (!auctionSwitch.on()) return new GemWarm(0, "off");
    var queries = new ArrayList<AuctionQuery>();
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--)
        queries.add(gemQuery(kind, level, 1));
    var last = new java.util.HashMap<String, Instant>();
    for (var query : queries)
      last.put(
          query.key(),
          auctions.findLastCell(query.key()).map(AuctionCell::observedAt).orElse(Instant.EPOCH));
    queries.sort(java.util.Comparator.comparing((AuctionQuery query) -> last.get(query.key())));
    var newer = fresh.isZero() ? null : clock.instant().minus(fresh);
    // 사용자 표 채우기와 같은 잠금(#997 리뷰 뒤속, 장신구 예열과 같음): 같은 칸을 같은 순간 두 번 받지 않게. 사용자 채우기 중이면 이번 틱은 넘긴다.
    if (!fillLock.tryLock()) return new GemWarm(0, "busy");
    try {
      int refreshed = 0;
      for (var query : queries) {
        if (refreshed >= count) break;
        // 오래된 순이라 이 칸이 아직 새로우면 나머지도 새롭다.
        if (newer != null && last.get(query.key()).isAfter(newer)) break;
        // 잠금을 기다리는 사이 사용자 채우기가 받았으면 다시 받지 않는다(장신구 예열과 같음, 코드 리뷰 #1341).
        if (newer != null) {
          var now = auctions.findLastCell(query.key()).map(AuctionCell::observedAt);
          if (now.isPresent() && now.get().isAfter(newer)) continue;
        }
        if (!allow.getAsBoolean()) return new GemWarm(refreshed, "capped");
        try {
          var cell = toCell(call.apply(() -> search.search(query)));
          remember(query.key(), cell);
          refreshed++;
        } catch (BusinessException exception) {
          log.debug("보석 시세 칸 예열 실패. 코드={}", exception.errorCode().code());
          return new GemWarm(refreshed, "failed");
        }
      }
      return new GemWarm(refreshed, refreshed > 0 ? "refreshed" : "idle");
    } finally {
      fillLock.unlock();
    }
  }

  /** 보석 시세 표 20칸의 키(마지막 값을 남기는 칸). */
  private static final java.util.Set<String> GEM_KEYS = gemKeys();

  private static java.util.Set<String> gemKeys() {
    var keys = new java.util.HashSet<String>();
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = 1; level <= AuctionCatalog.MAX_GEM_LEVEL; level++)
        keys.add(gemQuery(kind, level, 1).key());
    return java.util.Set.copyOf(keys);
  }

  /** 장신구 예열 칸: 표 기본 필터(고대·딜러·품질 70)의 부위 × 등급 조합 전부(표·스펙업 연마 비용이 읽는 칸). */
  public static final List<AuctionQuery> ACCESSORY_WARM_QUERIES = accessoryWarmQueries();

  private static final java.util.Set<String> ACCESSORY_WARM_KEYS =
      ACCESSORY_WARM_QUERIES.stream()
          .map(AuctionQuery::key)
          .collect(java.util.stream.Collectors.toUnmodifiableSet());

  private static List<AuctionQuery> accessoryWarmQueries() {
    var queries = new ArrayList<AuctionQuery>();
    for (var slot : Slot.values()) {
      var options = AuctionCatalog.options(Role.DEALER, slot);
      for (var levels : AuctionCatalog.combinations(options.size()))
        queries.add(accessoryQuery(Grade.ANCIENT, slot, options, levels, 70, 1));
    }
    return List.copyOf(queries);
  }

  /**
   * 장신구 기본 필터 칸 예열(PM 총괄 11-16): 마지막 관측이 maxAge보다 오래된 칸(없는 칸이 먼저)부터 최대 max칸을 공식 경매장에서 다시 받아 칸·마지막
   * 값·일별 기록에 남긴다(받은 값만 기록, 없는 날을 만들지 않음). allow는 예열 전체 분당 상한, call은 예열 게이트(예약분)로 공식 호출을 감싼다.
   */
  public GemWarm warmAccessories(
      int max,
      java.time.Duration maxAge,
      java.util.function.BooleanSupplier allow,
      java.util.function.Function<java.util.function.Supplier<AuctionPage>, AuctionPage> call) {
    if (!auctionSwitch.on()) return new GemWarm(0, "off");
    var queries = new ArrayList<>(ACCESSORY_WARM_QUERIES);
    var last = new java.util.HashMap<String, Instant>();
    for (var query : queries)
      last.put(
          query.key(),
          auctions.findLastCell(query.key()).map(AuctionCell::observedAt).orElse(Instant.EPOCH));
    queries.sort(java.util.Comparator.comparing((AuctionQuery query) -> last.get(query.key())));
    var stale = clock.instant().minus(maxAge);
    if (queries.isEmpty() || last.get(queries.getFirst().key()).isAfter(stale))
      return new GemWarm(0, "idle");
    // 사용자 표 채우기와 같은 잠금(보안 11-16 #985 메모): 같은 칸을 같은 순간 두 번 받지 않게. 사용자 채우기 중이면 이번 틱은 넘긴다.
    if (!fillLock.tryLock()) return new GemWarm(0, "busy");
    try {
      int refreshed = 0;
      String lastKey = null;
      for (var query : queries) {
        if (refreshed >= max) break;
        // 오래된 순이라 이 칸이 아직 새로우면 나머지도 새롭다.
        if (last.get(query.key()).isAfter(stale)) break;
        // 잠금을 기다리는 사이 사용자 채우기가 받았으면 다시 받지 않는다.
        var now = auctions.findLastCell(query.key()).map(AuctionCell::observedAt);
        if (now.isPresent() && now.get().isAfter(stale)) continue;
        if (!allow.getAsBoolean()) return new GemWarm(refreshed, "capped", lastKey);
        try {
          var cell = toCell(call.apply(() -> search.search(query)));
          remember(query.key(), cell);
          refreshed++;
          lastKey = query.key();
        } catch (BusinessException exception) {
          log.debug("장신구 시세 칸 예열 실패. 코드={}", exception.errorCode().code());
          return new GemWarm(refreshed, "failed", lastKey);
        }
      }
      return new GemWarm(refreshed, refreshed > 0 ? "refreshed" : "idle", lastKey);
    } finally {
      fillLock.unlock();
    }
  }

  private void remember(String key, AuctionCell cell) {
    auctions.saveCell(key, cell);
    if (GEM_KEYS.contains(key) || ACCESSORY_WARM_KEYS.contains(key))
      auctions.saveLastCell(key, cell);
    if (cell.minBuyPrice() == null) return;
    dailyWriter.execute(() -> recordDaily(key, cell));
  }

  private void recordDaily(String key, AuctionCell cell) {
    try {
      auctions.recordDaily(key, LocalDate.ofInstant(cell.observedAt(), KST), cell);
    } catch (DataAccessException exception) {
      log.warn("경매장 일별 최저가를 남기지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
  }

  /** 스펙업 연마 비용에 쓰는 연마 줄 하나(옵션 이름, % 줄인가, 값 글자 예: "+2.60%"). */
  public record PolishLine(String name, boolean percent, String value) {}

  /**
   * OK: 값 있음(minBuyPrice null이면 매물 없음), MISSING: 캐시에 없고 이번에 채우지 않음, UNSUPPORTED: 경매장 옵션으로 나타낼 수 없는
   * 줄.
   */
  public enum PolishStatus {
    OK,
    MISSING,
    UNSUPPORTED
  }

  public record PolishPrice(PolishStatus status, Long minBuyPrice, Instant observedAt) {
    static final PolishPrice MISSING = new PolishPrice(PolishStatus.MISSING, null, null);
    static final PolishPrice UNSUPPORTED = new PolishPrice(PolishStatus.UNSUPPORTED, null, null);
  }

  /** 연마 시세를 한 번 읽은 기록(어느 칸을 어떤 값으로 봤는지). 결과를 캐시하는 쪽이 같은 칸이 그대로인지 다시 볼 때 쓴다. */
  public record PolishRead(String part, List<PolishLine> lines, PolishPrice price) {
    public PolishRead {
      lines = List.copyOf(lines);
    }
  }

  /**
   * 요청 하나의 연마 시세 채우기 몫. 스위치가 꺼져 있으면 0칸(캐시만 읽음). 공식 호출이 한도·장애로 실패하면 남은 몫을 쓰지 않는다. 이 몫으로 읽은 칸은 {@link
   * #reads()}에 남는다(한 요청 안, 한 스레드).
   */
  public static final class PolishFill {
    private final boolean enabled;
    private int left;
    private final List<PolishRead> reads = new ArrayList<>();

    /**
     * 이 요청에서 저장소로 이미 본 연마 칸(키 → 칸, 없던 칸은 빈 값). {@link #prefetchPolish}가 MGET 한 번으로 채우고, 이 몫으로 채운 칸도
     * 남는다. 없는 키는 아직 보지 않은 칸이라 지금처럼 저장소에서 읽는다(PM 총괄 12-07 S9b).
     */
    private final Map<String, Optional<AuctionCell>> seen = new java.util.HashMap<>();

    public PolishFill(boolean enabled) {
      this.enabled = enabled;
      this.left = enabled ? MAX_FETCH_PER_REQUEST : 0;
    }

    /** 이 몫으로 읽은 연마 칸(읽은 순서). */
    public List<PolishRead> reads() {
      return List.copyOf(reads);
    }

    /** 이 몫으로 읽은 칸을 남긴다(읽는 쪽이 polishPrice 결과를 받은 뒤 부른다). */
    public void read(String part, List<PolishLine> lines, PolishPrice price) {
      reads.add(new PolishRead(part, lines == null ? List.of() : lines, price));
    }

    /** 스위치가 켜져 있었는가(몫을 다 써도 true). */
    boolean enabled() {
      return enabled;
    }

    boolean take() {
      if (left <= 0) return false;
      left--;
      return true;
    }

    void stop() {
      left = 0;
    }

    /** 이 요청에서 본 칸(없던 칸은 빈 값). 아직 보지 않았으면 null. */
    Optional<AuctionCell> seen(String key) {
      return seen.get(key);
    }

    void saw(String key, Optional<AuctionCell> cell) {
      seen.put(key, cell);
    }

    void forget(String key) {
      seen.remove(key);
    }
  }

  /** 읽을 연마 칸 하나(장신구 부위와 시세 키 줄). */
  public record PolishWant(String part, List<PolishLine> lines) {
    public PolishWant {
      lines = List.copyOf(lines);
    }
  }

  /**
   * 요청 하나가 읽을 연마 칸을 MGET 한 번으로 미리 읽어 fill에 둔다(없는 칸도 없음으로 둔다). 공식 호출·채우기·채우기 지표는 없다. 경매장 스위치가 꺼져 있거나
   * 칸으로 나타낼 수 없는 줄은 읽지 않는다. 저장소 오류면 아무것도 두지 않는다 — 그 칸은 읽을 때마다 지금처럼 저장소에서 읽는다.
   *
   * @return 저장소 오류면 false(읽을 칸이 없어 읽지 않았으면 true)
   */
  public boolean prefetchPolish(PolishFill fill, List<PolishWant> wants) {
    if (fill == null || wants == null || wants.isEmpty() || !auctionSwitch.on()) return true;
    var keys = new java.util.LinkedHashSet<String>();
    for (var want : wants) {
      var query = polishQuery(slotOf(want.part()), want.lines());
      if (query != null && fill.seen(query.key()) == null) keys.add(query.key());
    }
    if (keys.isEmpty()) return true;
    var cells = auctions.findCellsUnlessError(List.copyOf(keys));
    if (cells.isEmpty()) return false;
    for (var key : keys) fill.saw(key, Optional.ofNullable(cells.get().get(key)));
    return true;
  }

  /**
   * reads의 칸마다 {@link #cachedPolishPrice}와 같은 값을 MGET 한 번으로 본다(같은 순서). 저장소 오류면 빈 값 — 부르는 쪽이 칸마다
   * 지금처럼 읽는다.
   */
  public Optional<List<PolishPrice>> cachedPolishPricesUnlessError(List<PolishRead> reads) {
    if (!auctionSwitch.on())
      return Optional.of(reads.stream().map(read -> PolishPrice.MISSING).toList());
    var keys = new ArrayList<String>();
    for (var read : reads) {
      var query = polishQuery(slotOf(read.part()), read.lines());
      keys.add(query == null ? null : query.key());
    }
    var wanted = keys.stream().filter(java.util.Objects::nonNull).distinct().toList();
    Map<String, AuctionCell> cells = Map.of();
    if (!wanted.isEmpty()) {
      var read = auctions.findCellsUnlessError(wanted);
      if (read.isEmpty()) return Optional.empty();
      cells = read.get();
    }
    var prices = new ArrayList<PolishPrice>();
    for (var key : keys) {
      if (key == null) prices.add(PolishPrice.UNSUPPORTED);
      else {
        var cell = cells.get(key);
        prices.add(cell == null ? PolishPrice.MISSING : price(cell));
      }
    }
    return Optional.of(List.copyOf(prices));
  }

  /**
   * 장신구 연마 옵션 조합의 즉시 구매 최저가(스펙업 연마 비용). 비교 기준 B와 같은 칸: 고대·4티어·품질 조건 없음, 그 연마 값들이 있는 매물(다른 줄 허용, 계산
   * 검증 10-25 공식 경매장 대조). 캐시된 칸이 있으면 그 값, 없으면 fill 몫 안에서 사용자 요청 한도로 채운다(보석·장신구 표와 같은 게이트·몫). 줄이
   * 1~3개가 아니거나, 경매장 연마 옵션이 아닌 줄(고정값·파티원 효과 등)이 있거나, 세 줄인데 모두 상이 아니면(B 키에 없는 조합) UNSUPPORTED.
   */
  public PolishPrice polishPrice(String part, List<PolishLine> lines, PolishFill fill) {
    var result = lookupPolish(slotOf(part), lines, fill);
    metrics.polishFill(result.event());
    return result.price();
  }

  /**
   * 지금 캐시에 있는 연마 칸만 본다(채우지 않음, 공식 호출 없음, 채우기 지표를 세지 않음). 캐시한 결과가 읽었던 칸이 그대로인지 다시 볼 때 쓴다 — 없으면
   * MISSING.
   */
  public PolishPrice cachedPolishPrice(String part, List<PolishLine> lines) {
    return lookupPolish(slotOf(part), lines, null).price();
  }

  /** 연마 시세를 찾은 결과와 지표 사건 이름(MarketMetrics.polishFill). */
  private record PolishLookup(PolishPrice price, String event) {}

  /** 연마 줄을 나타내는 경매장 칸. 줄이 1~3개가 아니거나, 경매장 연마 옵션이 아닌 줄이 있거나, 세 줄인데 모두 상이 아니면 null(UNSUPPORTED). */
  private AuctionQuery polishQuery(Slot slot, List<PolishLine> lines) {
    if (slot == null || lines == null || lines.isEmpty() || lines.size() > 3) return null;
    var pairs = new ArrayList<java.util.Map.Entry<PolishOption, Level>>();
    for (var line : lines) {
      var option = line.percent() ? POLISH_OPTIONS.get(line.name()) : null;
      if (option == null || !AuctionCatalog.fits(slot, option)) return null;
      BigDecimal value;
      try {
        value = new BigDecimal(line.value().replace("+", "").replace("%", "").strip());
      } catch (NumberFormatException exception) {
        return null;
      }
      var level = option.levelOf(value).orElse(null);
      if (level == null) return null;
      pairs.add(java.util.Map.entry(option, level));
    }
    if (pairs.size() == 3 && pairs.stream().anyMatch(pair -> pair.getValue() != Level.HIGH))
      return null;
    // 보석·장신구 표 칸과 같은 키가 되게 표의 옵션 순서(딜러 → 서포터 → 코드)로 줄을 세운다.
    pairs.sort(java.util.Comparator.comparingInt(pair -> boardOrder(slot, pair.getKey())));
    return accessoryQuery(
        Grade.ANCIENT,
        slot,
        pairs.stream().map(java.util.Map.Entry::getKey).toList(),
        pairs.stream().map(java.util.Map.Entry::getValue).toList(),
        null,
        1);
  }

  private PolishLookup lookupPolish(Slot slot, List<PolishLine> lines, PolishFill fill) {
    // 경매장 스위치가 꺼지면 캐시도 읽지 않고 MISSING이다(스펙업 연마 비용은 PENDING).
    if (!auctionSwitch.on()) return new PolishLookup(PolishPrice.MISSING, "auction_off");
    var query = polishQuery(slot, lines);
    if (query == null) return new PolishLookup(PolishPrice.UNSUPPORTED, "unsupported");
    // 이 요청에서 이미 본 칸이면 그 값(없던 칸도 다시 읽지 않음). 아직 보지 않은 칸만 저장소에서 읽는다.
    var seen = fill == null ? null : fill.seen(query.key());
    var cached = seen != null ? seen : auctions.findCell(query.key());
    if (cached.isPresent()) return new PolishLookup(price(cached.get()), "cache_hit");
    if (fill == null || !fill.enabled()) return new PolishLookup(PolishPrice.MISSING, "fill_off");
    // 표 채우기와 같은 잠금: 동시에 같은 칸을 두 번 부르지 않게(잠금을 못 잡으면 이번엔 채우지 않음, 코드 리뷰 10-25). 몫은 잠금을 잡은 뒤에만
    // 쓴다(잠금을 못 잡아 몫만 버리지 않게).
    if (!fillLock.tryLock()) return new PolishLookup(PolishPrice.MISSING, "lock_busy");
    try {
      // 잠근 뒤 다시 보기는 미리 읽은 값을 쓰지 않고 저장소를 읽는다 — 요청 중에 다른 쪽이 채운 칸을 본다.
      var again = auctions.findCell(query.key());
      if (again.isPresent()) {
        fill.saw(query.key(), again);
        return new PolishLookup(price(again.get()), "cache_hit");
      }
      if (!fill.take()) return new PolishLookup(PolishPrice.MISSING, "no_budget");
      var cell =
          toCell(
              gate.withClientBucket(
                  RESERVE, BOARD_FILL, BOARD_FILL_ALL, () -> search.search(query)));
      remember(query.key(), cell);
      // 채운 칸은 다음에 저장소에서 다시 읽는다(지금과 같은 값: 저장소에 남긴 칸).
      fill.forget(query.key());
      return new PolishLookup(price(cell), "filled");
    } catch (BusinessException exception) {
      fill.stop();
      log.info(
          "event=polish_fill_failed code={} 연마 시세 칸을 채우지 못했습니다(이번 요청은 더 채우지 않음)",
          exception.errorCode().code());
      return new PolishLookup(PolishPrice.MISSING, "official_failed");
    } finally {
      fillLock.unlock();
    }
  }

  private static PolishPrice price(AuctionCell cell) {
    return new PolishPrice(PolishStatus.OK, cell.minBuyPrice(), cell.observedAt());
  }

  /** 연마 줄 이름(% 줄) → 경매장 연마 옵션. */
  private static final Map<String, PolishOption> POLISH_OPTIONS =
      Map.of(
          "추가 피해", PolishOption.ADDITIONAL_DAMAGE,
          "적에게 주는 피해", PolishOption.ENEMY_DAMAGE,
          "무기 공격력", PolishOption.WEAPON_ATTACK_PERCENT,
          "공격력", PolishOption.ATTACK_PERCENT,
          "치명타 피해", PolishOption.CRIT_DAMAGE,
          "치명타 적중률", PolishOption.CRIT_RATE,
          "낙인력", PolishOption.BRAND,
          "세레나데, 신앙, 조화 게이지 획득량", PolishOption.IDENTITY_GAUGE,
          "아군 피해량 강화 효과", PolishOption.ALLY_DAMAGE,
          "아군 공격력 강화 효과", PolishOption.ALLY_ATTACK);

  private static Slot slotOf(String part) {
    for (var slot : Slot.values()) if (slot.label().equals(part)) return slot;
    return null;
  }

  private static int boardOrder(Slot slot, PolishOption option) {
    int dealer = AuctionCatalog.options(Role.DEALER, slot).indexOf(option);
    if (dealer >= 0) return dealer;
    int support = AuctionCatalog.options(Role.SUPPORT, slot).indexOf(option);
    if (support >= 0) return 10 + support;
    return 100 + option.code();
  }

  private AuctionCell toCell(AuctionPage page) {
    return new AuctionCell(page.minBuyPrice(), page.totalCount(), page.observedAt());
  }

  /** 전날 마지막 최저가 대비 변화율(%, 소수 첫째 자리). 어느 한쪽이 없으면 null. */
  static BigDecimal changeRate(AuctionCell cell, Long previous) {
    if (cell == null || cell.minBuyPrice() == null || previous == null || previous <= 0)
      return null;
    return BigDecimal.valueOf(cell.minBuyPrice() - previous)
        .multiply(BigDecimal.valueOf(100))
        .divide(BigDecimal.valueOf(previous), 1, RoundingMode.HALF_UP);
  }

  static AuctionQuery gemQuery(String kind, int level, int page) {
    if (!AuctionCatalog.GEM_KINDS.contains(kind)
        || level < 1
        || level > AuctionCatalog.MAX_GEM_LEVEL)
      throw new BusinessException(MarketErrorCode.INVALID_AUCTION_LEVELS);
    return new AuctionQuery(
        AuctionCatalog.GEM_CATEGORY,
        AuctionCatalog.TIER,
        null,
        AuctionCatalog.gemName(kind, level),
        null,
        List.of(),
        page);
  }

  static AuctionQuery gemQuery(String kind, int level, int page, GemSkillCatalog.Filter filter) {
    var base = gemQuery(kind, level, page);
    return new AuctionQuery(
        base.categoryCode(),
        base.itemTier(),
        base.itemGrade(),
        base.itemName(),
        base.minQuality(),
        base.etcOptions(),
        base.pageNo(),
        filter.className(),
        filter.skill() == null
            ? List.of()
            : List.of(new AuctionPort.SkillFilter(filter.skill().code(), filter.secondOption())));
  }

  static AuctionQuery accessoryQuery(
      Grade grade,
      Slot slot,
      List<PolishOption> options,
      List<Level> levels,
      Integer minQuality,
      int page) {
    var filters = new ArrayList<EtcFilter>();
    for (int i = 0; i < options.size(); i++) {
      int value = options.get(i).value(levels.get(i));
      filters.add(new EtcFilter(AuctionCatalog.POLISH_OPTION, options.get(i).code(), value, value));
    }
    return new AuctionQuery(
        slot.categoryCode(),
        AuctionCatalog.TIER,
        grade.official(),
        null,
        minQuality == null || minQuality == 0 ? null : minQuality,
        filters,
        page);
  }

  private record GemSpec(String kind, int level, AuctionQuery query) {}

  private record AccessorySpec(
      Slot slot, List<PolishOption> options, List<Level> levels, AuctionQuery query) {}

  private record Filled(AuctionCell cell, BigDecimal previousDayChangeRate) {}

  /** cell이 null이면 아직 관측하지 못한 칸(PENDING)이다. */
  /** stale이면 cell은 3분 칸이 비어 대신 보이는 마지막 관측 값이다(observedAt이 그 시각). */
  public record GemCell(
      String kind,
      int level,
      String itemName,
      AuctionCell cell,
      BigDecimal previousDayChangeRate,
      Status status,
      boolean stale) {
    public GemCell(
        String kind,
        int level,
        String itemName,
        AuctionCell cell,
        BigDecimal previousDayChangeRate,
        Status status) {
      this(kind, level, itemName, cell, previousDayChangeRate, status, false);
    }
  }

  public record AccessoryCell(
      List<Level> levels,
      String label,
      List<String> optionLabels,
      AuctionCell cell,
      BigDecimal previousDayChangeRate,
      Status status) {}

  public record AccessorySlot(Slot slot, List<PolishOption> options, List<AccessoryCell> cells) {}
}
