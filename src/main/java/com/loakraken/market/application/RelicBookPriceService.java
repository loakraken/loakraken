package com.loakraken.market.application;

import com.loakraken.market.domain.MarketPrice;
import com.loakraken.market.domain.MarketTab;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 유물 각인서 시세(L30, 스펙업 각인서 비용). 읽기는 예열이 저장한 캐시만 쓰고 공식 API를 부르지 않는다. 공식 거래소 품목 이름은 "유물 {각인} 각인서"이고
 * 띄어쓰기가 각인 이름과 다른 품목이 있어(예: "실드관통") 공백을 빼고 맞춘다.
 */
@Service
public class RelicBookPriceService {
  public static final String GRADE = "유물";

  private final MarketQueryService markets;
  private final MarketCache cache;

  public RelicBookPriceService(MarketQueryService markets, MarketCache cache) {
    this.markets = markets;
    this.cache = cache;
  }

  /** 1권 즉시 구매 최저가(묶음이면 1권 값, 올림)와 관측 시각. */
  public record Price(long unitPrice, Instant observedAt) {}

  /** 캐시에 있으면 그 각인의 유물 각인서 1권 값. 없거나 캐시를 읽지 못하면 빈 값(공식 호출 없음). */
  public Optional<Price> price(String engravingName) {
    return snapshot().price(engravingName);
  }

  /**
   * 캐시에 있으면 그 각인의 유물 각인서 공식 아이콘 주소. 공식 각인 응답(아크 패시브 각인)에는 아이콘이 없어 스펙업 각인 줄 그림으로 쓴다. 없거나 캐시를 읽지 못하면
   * 빈 값(공식 호출 없음). 시세가 없는 매물이어도 아이콘은 쓴다.
   */
  public Optional<String> icon(String engravingName) {
    return snapshot().icon(engravingName);
  }

  /** 캐시된 유물 각인서 시세의 관측 시각. 캐시가 없거나 읽지 못하면 빈 값(공식 호출 없음). 결과 캐시 키에 넣어 시세가 바뀌면 다시 계산하게 한다. */
  public Optional<Instant> observedAt() {
    return snapshot().observedAt();
  }

  /**
   * 요청 하나가 쓰는 각인서 시세. 캐시는 처음 쓸 때 한 번만 읽어, 그 요청 안에서는 모든 각인이 같은 시세 스캔을 본다(후보를 만들 때마다 다시 읽지 않음, 공식 호출
   * 없음). price·icon·observedAt은 이 서비스의 같은 이름 메서드와 같은 값을 낸다.
   */
  public Snapshot snapshot() {
    return new Snapshot(cache, cache, lastIndex);
  }

  /** {@link #snapshot()}과 같고, 시세 스캔을 source(요청 하나의 스냅숏 묶음, #1418)에서 읽는다. 아이콘은 지금처럼 캐시에서 읽는다. */
  public Snapshot snapshot(MarketSnapshotSource source) {
    return new Snapshot(cache, source, lastIndex);
  }

  /** 마지막으로 만든 이름 색인(스캔 객체가 같으면 다시 씀). 시세 스냅숏 기억이 같은 글에 같은 스캔 객체를 주므로 예열 한 번에 한 번 만든다. */
  private final java.util.concurrent.atomic.AtomicReference<Index> lastIndex =
      new java.util.concurrent.atomic.AtomicReference<>();

  /**
   * 스캔 하나의 이름 색인(PM 총괄 12-07 (c)). 열쇠는 공백을 뺀 품목 이름이다. 스캔 차례대로 넣고 먼저 넣은 것을 두므로, 예전에 스캔을 차례로 훑어 처음 맞는
   * 품목을 고르던 것과 같은 품목이 나온다. 시세 칸은 등급이 없거나 유물이고 최저가가 0보다 큰 품목, 아이콘 칸은 등급이 없거나 유물이고 아이콘이 비지 않은 품목이다.
   */
  record Index(
      RelicBookScan scan,
      java.util.Map<String, MarketPrice> priced,
      java.util.Map<String, String> icons) {
    static Index of(RelicBookScan scan) {
      var priced = new java.util.HashMap<String, MarketPrice>();
      var icons = new java.util.HashMap<String, String>();
      for (var item : scan.items()) {
        if (item == null || !(item.grade() == null || GRADE.equals(item.grade()))) continue;
        var key = compact(item.name());
        // 최저가가 0 이하이면 매물이 없는 것으로 본다(아크 그리드 젬·아바타 시세와 같은 규칙). 그 각인 줄은 0골드가 아니라 PENDING이다.
        if (item.currentMinPrice() != null && item.currentMinPrice().signum() > 0)
          priced.putIfAbsent(key, item);
        if (item.icon() != null && !item.icon().isBlank()) icons.putIfAbsent(key, item.icon());
      }
      return new Index(scan, priced, icons);
    }
  }

  /** 요청 하나의 각인서 시세 스캔과 마지막으로 본 아이콘(처음 쓸 때 한 번 읽음). */
  public static class Snapshot {
    private final MarketCache cache;
    private final MarketSnapshotSource source;
    private final java.util.concurrent.atomic.AtomicReference<Index> shared;
    private boolean scanRead;
    private boolean scanFailed;
    private Optional<RelicBookScan> scan;
    private Index index;
    private boolean iconsRead;
    private boolean iconsFailed;
    private java.util.Map<String, String> icons;

    protected Snapshot(MarketCache cache) {
      this(cache, cache, new java.util.concurrent.atomic.AtomicReference<>());
    }

    private Snapshot(
        MarketCache cache,
        MarketSnapshotSource source,
        java.util.concurrent.atomic.AtomicReference<Index> shared) {
      this.cache = cache;
      this.source = source;
      this.shared = shared;
    }

    /** 읽은 스캔의 이름 색인. 같은 스캔 객체면 서비스가 들고 있는 것을 다시 쓴다. */
    private synchronized Index index(RelicBookScan value) {
      if (index != null && index.scan() == value) return index;
      var held = shared.get();
      if (held == null || held.scan() != value) {
        held = Index.of(value);
        shared.set(held);
      }
      return index = held;
    }

    /** 시세 스캔이나 아이콘을 읽다 실패했는가(요청 하나의 시세 읽기는 실패한 스냅숏을 다음 읽기에 넘기지 않는다, PM 총괄 12-07 S9a). */
    public synchronized boolean failed() {
      return scanFailed || iconsFailed;
    }

    /** 시세 스캔(처음 한 번 읽음). 읽지 못했으면 scanFailed. */
    private synchronized Optional<RelicBookScan> scan() {
      if (!scanRead) {
        scanRead = true;
        try {
          scan = source.findRelicBooks();
        } catch (RuntimeException exception) {
          scanFailed = true;
        }
      }
      return scan;
    }

    /** 마지막으로 본 아이콘(처음 한 번 읽음). 읽지 못했으면 빈 값. */
    private synchronized Optional<String> lastIcon(String target) {
      if (!iconsRead) {
        iconsRead = true;
        try {
          icons = cache.findRelicBookIcons();
        } catch (RuntimeException exception) {
          iconsFailed = true;
        }
      }
      if (iconsFailed) return Optional.empty();
      try {
        return Optional.ofNullable(icons.get(target));
      } catch (RuntimeException exception) {
        return Optional.empty();
      }
    }

    public Optional<Price> price(String engravingName) {
      if (engravingName == null || engravingName.isBlank()) return Optional.empty();
      var read = scan();
      if (scanFailed) return Optional.empty();
      var target = compact(GRADE + " " + engravingName + " 각인서");
      return read.flatMap(
          value ->
              Optional.ofNullable(index(value).priced().get(target))
                  .map(
                      item ->
                          new Price(
                              item.currentMinPrice()
                                  .divide(
                                      BigDecimal.valueOf(item.bundleCount()),
                                      0,
                                      RoundingMode.CEILING)
                                  .longValue(),
                              value.observedAt())));
    }

    public Optional<String> icon(String engravingName) {
      if (engravingName == null || engravingName.isBlank()) return Optional.empty();
      var read = scan();
      if (scanFailed) return Optional.empty();
      var target = compact(GRADE + " " + engravingName + " 각인서");
      var fromScan = read.flatMap(value -> Optional.ofNullable(index(value).icons().get(target)));
      if (fromScan.isPresent()) return fromScan;
      // 시세 스캔이 없거나(예열 꺼짐·만료) 그 품목이 없으면 마지막으로 본 아이콘(만료 없음).
      return lastIcon(target);
    }

    public Optional<Instant> observedAt() {
      var read = scan();
      // 읽기가 실패했거나 빈 값(null)을 돌려주면 관측 시각 없음(예전에는 같은 try 안에서 null도 빈 값이 되었다).
      if (scanFailed || read == null) return Optional.empty();
      return read.map(RelicBookScan::observedAt);
    }
  }

  /** 예열용: 한 페이지를 공식 API에서 새로 받는다. */
  public MarketResult fetchPage(int page) {
    return markets.refreshSearch(MarketSource.ACTIVE_LISTING, search(page));
  }

  /** 예열용: 다 모은 스캔을 저장한다. ttl은 예열 주기보다 넉넉하게 준다. */
  public void save(RelicBookScan scan, Duration ttl) {
    cache.saveRelicBooks(scan, ttl);
    var icons = new java.util.HashMap<String, String>();
    for (var item : scan.items())
      if ((item.grade() == null || GRADE.equals(item.grade()))
          && item.icon() != null
          && !item.icon().isBlank()) icons.put(compact(item.name()), item.icon());
    cache.saveRelicBookIcons(icons);
  }

  public static MarketSearch search(int page) {
    return new MarketSearch(
        MarketTab.ENGRAVING_BOOK.categoryCode(),
        "",
        null,
        GRADE,
        "",
        page,
        MarketSearch.Sort.GRADE,
        MarketSearch.SortCondition.DESC);
  }

  /** 공백(정규식 \s+)을 모두 뺀다. 식은 한 번만 만든다(예전 String.replaceAll과 같은 식·같은 결과). */
  private static final java.util.regex.Pattern SPACES = java.util.regex.Pattern.compile("\\s+");

  static String compact(String value) {
    return value == null ? "" : SPACES.matcher(value).replaceAll("");
  }
}
