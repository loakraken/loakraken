package com.loakraken.market.application;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 경매장 칸 캐시·매물 캐시·일별 최저가 기록. 공식 검색은 {@link AuctionSearchPort}다. */
public interface AuctionPort {
  Optional<AuctionCell> findCell(String key);

  /**
   * 여러 칸을 한 번에 읽는다(있는 칸만, 키 → 칸). 값은 키마다 {@link #findCell}과 같다. 기본은 칸마다 findCell, 저장소는 왕복 한 번으로
   * 읽는다.
   */
  default Map<String, AuctionCell> findCells(List<String> keys) {
    var cells = new java.util.LinkedHashMap<String, AuctionCell>();
    for (var key : keys) findCell(key).ifPresent(cell -> cells.put(key, cell));
    return cells;
  }

  /**
   * {@link #findCells}와 같은 값이고, 저장소를 쓰지 못했으면 빈 값이다(요청 하나의 시세 읽기가 실패한 읽기를 두지 않게, PM 총괄 12-07 S9a).
   * 기본은 실패를 알 수 없어 findCells 그대로다.
   */
  default Optional<Map<String, AuctionCell>> findCellsUnlessError(List<String> keys) {
    return Optional.of(findCells(keys));
  }

  /**
   * {@link #findCellsUnlessError(List)}와 같은 값·실패이고, 요청 하나의 시세 스냅숏 묶음 batch를 아직 읽지 않았으면 칸들을 스냅숏 세 키와
   * 같은 저장소 왕복에 읽는다(요청 하나의 저장소 왕복 줄이기 (3a)). 기본은 batch를 쓰지 않는다.
   */
  default Optional<Map<String, AuctionCell>> findCellsUnlessError(
      List<String> keys, MarketSnapshotSource batch) {
    return findCellsUnlessError(keys);
  }

  void saveCell(String key, AuctionCell cell);

  /**
   * 시세 표 칸의 마지막 관측 값(만료 없음, 보석 20칸 + 장신구 예열 24칸 = 고정 44키). 3분 칸이 비었을 때 '집계 중' 대신 관측 시각과 함께 보인다.
   * 저장소를 쓰지 못하면 빈 값.
   */
  default Optional<AuctionCell> findLastCell(String key) {
    return Optional.empty();
  }

  /** {@link #findLastCell}과 같은 값을 안에 담고, 저장소를 쓰지 못했으면 바깥이 빈 값이다. 기본은 findLastCell 그대로다. */
  default Optional<Optional<AuctionCell>> findLastCellUnlessError(String key) {
    return Optional.of(findLastCell(key));
  }

  /**
   * 마지막 관측 값 여러 개를 한 번에 읽는다(값이 있는 키만, 키 → 칸). 값은 키마다 {@link #findLastCellUnlessError}의 안과 같고, 저장소를
   * 쓰지 못했으면 빈 값이다. 기본은 키마다 읽고 처음 실패에서 멈춘다. 저장소는 왕복 한 번으로 읽는다(보석 표의 빈 칸마다 HGET이던 것, 속도 조사 12-08).
   */
  default Optional<Map<String, AuctionCell>> findLastCellsUnlessError(List<String> keys) {
    var lasts = new java.util.LinkedHashMap<String, AuctionCell>();
    for (var key : keys) {
      var read = findLastCellUnlessError(key);
      if (read.isEmpty()) return Optional.empty();
      read.get().ifPresent(cell -> lasts.put(key, cell));
    }
    return Optional.of(lasts);
  }

  /** 시세 표 칸의 마지막 관측 값을 남긴다(만료 없음 — 키는 보석 20칸 + 장신구 예열 24칸, 고정 44개로 늘지 않음). */
  default void saveLastCell(String key, AuctionCell cell) {}

  Optional<AuctionPage> findListings(String key);

  void saveListings(String key, AuctionPage page);

  /** KST 날짜별 마지막 관측 최저가를 남긴다. */
  void recordDaily(String key, LocalDate day, AuctionCell cell);

  /** 각 칸의 전날 마지막 최저가. */
  Map<String, Long> previousDay(List<String> keys, LocalDate day);

  /** 칸 하나의 일별 마지막 관측 최저가 가운데 from 이후(포함), 최신순과 처음 저장한 날짜(기간과 상관없이, 없으면 null). 시세 기간 차트가 읽는다. */
  default AuctionDailyRange dailyRange(String key, LocalDate from) {
    return new AuctionDailyRange(List.of(), null);
  }

  /** 칸 하나의 저장된 하루(그날 마지막 관측). */
  record AuctionDailyDay(LocalDate date, long minBuyPrice, long totalCount, Instant observedAt) {}

  record AuctionDailyRange(List<AuctionDailyDay> days, LocalDate firstDate) {
    public AuctionDailyRange {
      days = List.copyOf(days);
    }
  }

  /** 보석 매물 직업·스킬 필터(#542)의 이번 분 기능 몫에서 공식 호출 하나를 가져온다. 넘었거나 저장소 장애면 false(공식 예산 보호). */
  /**
   * 보석 필터 기능 몫 하나를 얻는다(#542, 모든 사용자·인스턴스 공유 분당 카운터). 얻으면 돌려줄 때 쓰는 그 분의 키, 몫을 다 썼거나 저장소를 쓰지 못하면 빈
   * 값이다.
   */
  Optional<String> acquireGemFilterQuota(int limit);

  /** 공식 호출 전에 거절된 요청의 몫을 돌려준다(#553). 0 아래로는 내리지 않는다. 실패해도 예외를 내지 않는다(그 분이 지나면 키가 사라짐). */
  void releaseGemFilterQuota(String key);

  /**
   * @param etcOptions 연마 효과 필터. min·max는 공식 값(×100 정수)
   * @param characterClass 공식 직업 이름(보석 매물 직업 필터). 없으면 null
   * @param skillOptions 공식 SkillOptions(보석 매물 스킬 필터). 없으면 빈 목록
   */
  record AuctionQuery(
      int categoryCode,
      int itemTier,
      String itemGrade,
      String itemName,
      Integer minQuality,
      List<EtcFilter> etcOptions,
      int pageNo,
      String characterClass,
      List<SkillFilter> skillOptions) {
    public AuctionQuery {
      etcOptions = etcOptions == null ? List.of() : List.copyOf(etcOptions);
      skillOptions = skillOptions == null ? List.of() : List.copyOf(skillOptions);
    }

    public AuctionQuery(
        int categoryCode,
        int itemTier,
        String itemGrade,
        String itemName,
        Integer minQuality,
        List<EtcFilter> etcOptions,
        int pageNo) {
      this(categoryCode, itemTier, itemGrade, itemName, minQuality, etcOptions, pageNo, null, null);
    }

    /** 직업·스킬 조건이 붙은 검색인가(결과를 시세판 칸에 저장하지 않는다). */
    public boolean filtered() {
      return characterClass != null || !skillOptions.isEmpty();
    }

    /** 캐시·일별 기록 키. 같은 조건이면 같다. */
    public String key() {
      var text = new StringBuilder();
      text.append(categoryCode)
          .append('|')
          .append(itemTier)
          .append('|')
          .append(itemGrade)
          .append('|')
          .append(itemName)
          .append('|')
          .append(minQuality);
      for (var option : etcOptions)
        text.append('|')
            .append(option.first())
            .append(':')
            .append(option.second())
            .append(':')
            .append(option.min())
            .append(':')
            .append(option.max());
      // 조건 없는 검색의 키는 예전과 같다(시세판 칸·일별 기록 키 유지).
      if (characterClass != null) text.append("|class:").append(characterClass);
      for (var option : skillOptions)
        text.append("|skill:").append(option.first()).append(':').append(option.second());
      try {
        var digest =
            MessageDigest.getInstance("SHA-256")
                .digest(text.toString().getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest, 0, 16);
      } catch (NoSuchAlgorithmException exception) {
        throw new IllegalStateException(exception);
      }
    }

    public AuctionQuery page(int value) {
      return new AuctionQuery(
          categoryCode,
          itemTier,
          itemGrade,
          itemName,
          minQuality,
          etcOptions,
          value,
          characterClass,
          skillOptions);
    }
  }

  record EtcFilter(int first, int second, int min, int max) {}

  /** 공식 SkillOptions 한 줄: first = 스킬 코드, second = 트라이포드 값(보석 종류). 레벨은 아이템 이름으로 거르므로 범위는 비운다. */
  record SkillFilter(int first, int second) {}

  record AuctionPage(long totalCount, List<AuctionListing> items, Instant observedAt) {
    public AuctionPage {
      items = items == null ? List.of() : List.copyOf(items);
    }

    /** 즉시 구매가가 있는 매물 중 최저가. */
    public Long minBuyPrice() {
      return items.stream()
          .map(AuctionListing::buyPrice)
          .filter(price -> price != null && price > 0)
          .min(Long::compare)
          .orElse(null);
    }
  }

  record AuctionListing(
      String name,
      String grade,
      Integer quality,
      Long buyPrice,
      Long bidPrice,
      Long bidStartPrice,
      Instant endDate,
      Integer tradeAllowCount,
      List<ListingOption> options,
      String icon) {
    // icon이 없는 생성자는 두지 않는다 — 공식 Icon을 읽고도 그 생성자를 불러 이미지가 빠진 적이 있다(#609).
    public AuctionListing {
      options = options == null ? List.of() : List.copyOf(options);
    }
  }

  /**
   * @param type 공식 Type(ACCESSORY_UPGRADE, STAT, GEM_SKILL_DAMAGE 등)
   * @param className 보석이면 대상 직업
   */
  record ListingOption(
      String type, String name, BigDecimal value, boolean percentage, String className) {}

  record AuctionCell(Long minBuyPrice, long totalCount, Instant observedAt) {}
}
