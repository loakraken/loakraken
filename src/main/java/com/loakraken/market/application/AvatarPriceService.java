package com.loakraken.market.application;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 스펙업 아바타 등급 줄의 비용(PM 총괄·보안·계산 검증 12-04, 설계 메모 '아바타 비용').
 *
 * <p>읽기(요청 경로)는 저장소만 본다(공식 호출 0). 칸 값이 없거나 {@link #FRESH}보다 오래됐으면 PENDING이고 그 칸을 원함으로 남긴다(공식 호출 없음,
 * 예열이 채운다). 마지막 값으로 대신하지 않는다. 직업·부위·등급이 정해진 목록 밖이면 UNCONFIRMED(칸을 만들지 않음).
 *
 * <p>채우기({@link #fetch})는 예열만 부른다: 공식 거래소에서 그 직업·부위 하위 분류·등급을 즉시 구매 최저가 오름차순 1페이지 받아, 가격이 0보다 큰 첫
 * 매물(세트·상하의 이름은 뺌)을 칸 값으로 둔다. 계산 검증 캡처(12-04, 8회)에서 가격 0 매물은 나오지 않았고 1행이 최저가였다. 페이지가 다 찼는데 가격 있는
 * 매물이 없으면 PENDING(저장하지 않음, 매물 없음으로 단정하지 않음), 페이지가 덜 찼는데 없으면 매물 없음.
 */
@Service
public class AvatarPriceService {
  /** 줄이 칸 값을 쓰는 기간. 넘으면 PENDING. */
  public static final Duration FRESH = Duration.ofHours(6);

  /** 저장소 보관 기간(예열이 나이를 보고 다시 받을 수 있게 FRESH보다 조금 길게). */
  static final Duration KEEP = Duration.ofHours(7);

  /** 맞은 칸의 원함을 다시 남기는 나이(예열의 다시 받기 5시간보다 짧게). */
  static final Duration RENEW_AFTER = Duration.ofHours(1);

  public enum Status {
    OK,
    NO_LISTING,
    PENDING,
    UNCONFIRMED
  }

  /** price·observedAt은 OK일 때만(NO_LISTING은 observedAt만). */
  public record Lookup(Status status, Long price, Instant observedAt) {
    static final Lookup PENDING = new Lookup(Status.PENDING, null, null);
    static final Lookup UNCONFIRMED = new Lookup(Status.UNCONFIRMED, null, null);
  }

  private final AvatarPriceStorePort store;
  private final MarketQueryService markets;
  private final Clock clock;
  private final MeterRegistry registry;

  public AvatarPriceService(
      AvatarPriceStorePort store, MarketQueryService markets, Clock clock, MeterRegistry registry) {
    this.store = store;
    this.markets = markets;
    this.clock = clock;
    this.registry = registry;
  }

  /** 요청 경로: 저장소만 읽는다(공식 호출 0). 없거나 오래됐으면 원함으로 남기고 PENDING. */
  public Lookup lookup(String className, String part, String grade) {
    var key = AvatarPrice.key(className, part, grade);
    if (key.isEmpty()) return count(Lookup.UNCONFIRMED, "unconfirmed");
    var now = clock.instant();
    Optional<AvatarPrice.Entry> entry;
    try {
      entry = store.find(key.get());
    } catch (RuntimeException exception) {
      return count(Lookup.PENDING, "store_failed");
    }
    if (entry.isPresent() && !entry.get().observedAt().isBefore(now.minus(FRESH))) {
      var value = entry.get();
      // 맞은 칸도 1시간이 지났으면 원함을 다시 남긴다(코드 리뷰 #1315 P3): 원함은 7일 지나면 지워져, 맞기만 하는 칸이 예열에서 빠져 주마다 한 번
      // PENDING이 되지 않게. 1시간 안이면 쓰지 않는다(쓰기 줄이기).
      if (value.observedAt().isBefore(now.minus(RENEW_AFTER))) want(key.get(), now);
      return value.price() == null
          ? count(new Lookup(Status.NO_LISTING, null, value.observedAt()), "no_listing")
          : count(new Lookup(Status.OK, value.price(), value.observedAt()), "hit");
    }
    want(key.get(), now);
    return count(Lookup.PENDING, entry.isPresent() ? "stale" : "miss");
  }

  private void want(AvatarPrice.Key key, Instant now) {
    try {
      store.want(key, now);
    } catch (RuntimeException exception) {
      // 원함을 남기지 못해도 줄은 그대로다(다음 요청이 다시 남긴다).
    }
  }

  /** 목록 캐시 키용: 그 직업 여덟 칸의 관측 시각(공식 호출·원함 없음). 칸 값이 바뀌면 키가 바뀌어 이전 목록을 주지 않는다. 읽지 못하면 빈 문자열. */
  public String signature(String className) {
    if (className == null || !AvatarPrice.CLASSES.contains(className)) return "";
    var out = new StringBuilder();
    try {
      for (var part : AvatarPrice.Part.values())
        for (var grade : AvatarPrice.Grade.values()) {
          var entry = store.find(new AvatarPrice.Key(className, part, grade));
          out.append(entry.map(e -> String.valueOf(e.observedAt().toEpochMilli())).orElse("-"))
              .append(',');
        }
    } catch (RuntimeException exception) {
      return "";
    }
    return out.toString();
  }

  /** 예열 전용: 한 칸을 공식 거래소에서 받는다(1페이지). 값을 정하지 못하면(다 찬 페이지에 가격 없음) 빈 값. */
  public Optional<AvatarPrice.Entry> fetch(AvatarPrice.Key key) {
    var result = markets.refreshSearch(MarketSource.ACTIVE_LISTING, search(key));
    return entryOf(key, result.page(), result.observedAt());
  }

  /** 예열 전용: 받은 값을 저장한다. */
  public void save(AvatarPrice.Key key, AvatarPrice.Entry entry) {
    store.save(key, entry, KEEP);
  }

  static Optional<AvatarPrice.Entry> entryOf(
      AvatarPrice.Key key, MarketPage page, Instant observedAt) {
    Long best = null;
    for (var item : page.items()) {
      if (item.name().contains("세트") || item.name().contains("상하의")) continue;
      if (item.grade() != null && !key.grade().official().equals(item.grade())) continue;
      var price = item.currentMinPrice();
      if (price == null || price.signum() <= 0) continue;
      long value = price.setScale(0, java.math.RoundingMode.CEILING).longValue();
      if (best == null || value < best) best = value;
    }
    if (best != null) return Optional.of(new AvatarPrice.Entry(best, observedAt));
    // 페이지가 다 찼는데 가격 있는 매물이 없으면 뒤에 있을 수 있어 단정하지 않는다(계산 검증 12-04).
    boolean full = page.items().size() >= Math.max(1, page.pageSize());
    return full ? Optional.empty() : Optional.of(new AvatarPrice.Entry(null, observedAt));
  }

  public static MarketSearch search(AvatarPrice.Key key) {
    return new MarketSearch(
        key.part().categoryCode(),
        key.className(),
        null,
        key.grade().official(),
        "",
        1,
        MarketSearch.Sort.CURRENT_MIN_PRICE,
        MarketSearch.SortCondition.ASC);
  }

  private Lookup count(Lookup lookup, String outcome) {
    registry.counter("loakraken.spec_up.avatar_price", "outcome", outcome).increment();
    return lookup;
  }
}
