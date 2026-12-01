package com.loakraken.stats.domain;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.StringJoiner;

/**
 * 정규화한 통계 조건. 응답의 conditions로 그대로 돌려주고 캐시 키로도 쓴다.
 *
 * @param representativeOnly 원정대(같은 서버·같은 계정)에서 아이템 레벨이 가장 높은 캐릭터만. 원정대를 아직 훑지 않은 캐릭터는 자기 자신이 대표다.
 * @param classNames 직업 여러 개(랭킹만, 직업군 필터, PM 총괄 12-01). 둘 이상일 때만 값이 있고 정렬·중복 없음이다. 하나면 className으로
 *     바꿔 지금과 같다(응답·캐시 키 그대로). classNames가 있으면 className은 null이다.
 * @param guild 길드 이름(랭킹만, 서버와 함께만, PM 총괄 12-01). 대소문자를 가리지 않고 맞춘다. 없으면 null(응답·캐시 키 그대로).
 */
public record StatsConditions(
    String server,
    StatsRules.Role role,
    String className,
    int activeDays,
    BigDecimal itemLevelMin,
    BigDecimal itemLevelMax,
    BigDecimal combatPowerMin,
    BigDecimal combatPowerMax,
    boolean representativeOnly,
    java.util.List<String> classNames,
    String guild) {
  public StatsConditions {
    server = blankToNull(server);
    guild = blankToNull(guild);
    className = blankToNull(className);
    if (classNames != null) {
      var names =
          classNames.stream()
              .map(StatsConditions::blankToNull)
              .filter(java.util.Objects::nonNull)
              .distinct()
              .sorted()
              .toList();
      if (names.size() > 1) {
        classNames = names;
        className = null;
      } else {
        classNames = null;
        if (names.size() == 1) className = names.getFirst();
      }
    }
    if (!StatsRules.ACTIVE_DAYS.contains(activeDays))
      throw new IllegalArgumentException("activeDays는 7, 30, 90 중 하나입니다.");
    if (itemLevelMin == null) itemLevelMin = StatsRules.DEFAULT_ITEM_LEVEL_MIN;
    itemLevelMin = strip(itemLevelMin);
    itemLevelMax = strip(itemLevelMax);
    combatPowerMin = strip(combatPowerMin);
    combatPowerMax = strip(combatPowerMax);
  }

  /** 직업 하나(또는 없음)의 조건. 지금까지의 모든 화면이 쓴다. */
  public StatsConditions(
      String server,
      StatsRules.Role role,
      String className,
      int activeDays,
      BigDecimal itemLevelMin,
      BigDecimal itemLevelMax,
      BigDecimal combatPowerMin,
      BigDecimal combatPowerMax,
      boolean representativeOnly) {
    this(
        server,
        role,
        className,
        activeDays,
        itemLevelMin,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        null,
        null);
  }

  /** 직업 여러 개(랭킹 직업군 필터). 하나면 className과 같다. */
  public StatsConditions withClassNames(java.util.List<String> values) {
    return new StatsConditions(
        server,
        role,
        className,
        activeDays,
        itemLevelMin,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        values,
        guild);
  }

  /** 길드(랭킹, 서버와 함께만). */
  public StatsConditions withGuild(String value) {
    return new StatsConditions(
        server,
        role,
        className,
        activeDays,
        itemLevelMin,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        classNames,
        value);
  }

  public static StatsConditions defaults() {
    return new StatsConditions(
        null, null, null, StatsRules.DEFAULT_ACTIVE_DAYS, null, null, null, null, false);
  }

  public boolean validRange() {
    return (itemLevelMax == null || itemLevelMin.compareTo(itemLevelMax) <= 0)
        && (combatPowerMin == null
            || combatPowerMax == null
            || combatPowerMin.compareTo(combatPowerMax) <= 0);
  }

  public Instant since(Instant now) {
    return now.minus(Duration.ofDays(activeDays));
  }

  public StatsConditions withServer(String value) {
    return new StatsConditions(
        value,
        role,
        className,
        activeDays,
        itemLevelMin,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        classNames,
        guild);
  }

  /** 직업 하나로 바꾼다(직업 여러 개는 지운다). */
  public StatsConditions withClassName(String value) {
    return new StatsConditions(
        server,
        role,
        value,
        activeDays,
        itemLevelMin,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        null,
        guild);
  }

  public StatsConditions withItemLevelMin(BigDecimal value) {
    return new StatsConditions(
        server,
        role,
        className,
        activeDays,
        value,
        itemLevelMax,
        combatPowerMin,
        combatPowerMax,
        representativeOnly,
        classNames,
        guild);
  }

  public String cacheKey() {
    var key = new StringJoiner("|");
    key.add(String.valueOf(server))
        .add(String.valueOf(role))
        .add(String.valueOf(className))
        .add(String.valueOf(activeDays))
        .add(itemLevelMin.toPlainString())
        .add(plain(itemLevelMax))
        .add(plain(combatPowerMin))
        .add(plain(combatPowerMax))
        .add(String.valueOf(representativeOnly));
    // 직업 여러 개일 때만 꼬리를 붙인다(하나·없음은 지금과 같은 키). 이미 정렬·중복 없음이다.
    if (classNames != null) key.add("cn=" + String.join(",", classNames));
    // 길드는 있을 때만 꼬리를 붙인다(없으면 지금과 같은 키).
    if (guild != null) key.add("g=" + guild);
    return key.toString();
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.strip();
  }

  /**
   * 소수 둘째 자리로 반올림한 뒤 끝의 0을 지운다(#108). 아이템 레벨·전투력은 공식 값이 소수 둘째 자리까지라 결과가 같고, 자릿수만 바꾼 요청이 캐시 키를 무한히
   * 늘리지 못한다.
   */
  public static BigDecimal strip(BigDecimal value) {
    return value == null
        ? null
        : value
            .setScale(StatsRules.VALUE_SCALE, java.math.RoundingMode.HALF_UP)
            .stripTrailingZeros();
  }

  private static String plain(BigDecimal value) {
    return value == null ? "null" : value.toPlainString();
  }
}
