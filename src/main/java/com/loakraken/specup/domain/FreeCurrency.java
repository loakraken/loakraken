package com.loakraken.specup.domain;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 스펙업 비용에서 0골드로 셀 재련 재료 묶음(#1157, PM 총괄 11-29 05:33). 사용자가 가진(직접 모으는) 재료라 사지 않는다는 뜻이다. 골드는 늘 비용이고
 * 은화는 지금 골드 비용에 넣지 않아 값에 없다. 묶음은 플레이어가 생각하는 단위(파괴석·결정을 함께).
 */
public enum FreeCurrency {
  SHARD(List.of("운명의 파편")),
  LAVA_BREATH(List.of("용암의 숨결")),
  GLACIER_BREATH(List.of("빙하의 숨결")),
  /** 재련 책(야금술·재봉술). 이름 앞부분으로도 맞춘다(단계 범위가 이름에 붙음). */
  BOOK(
      List.of(
          "야금술 : 업화 [11-14]",
          "야금술 : 업화 [15-18]",
          "야금술 : 업화 [19-20]",
          "야금술 : 전율 [12-15]",
          "야금술 : 전율 [16-19]",
          "재봉술 : 업화 [11-14]",
          "재봉술 : 업화 [15-18]",
          "재봉술 : 업화 [19-20]",
          "재봉술 : 전율 [12-15]",
          "재봉술 : 전율 [16-19]",
          // 상급 재련 책(코드 리뷰 #1162 P1 — 이름이 '장인의'로 시작).
          "장인의 야금술 : 1단계",
          "장인의 야금술 : 2단계",
          "장인의 야금술 : 3단계",
          "장인의 야금술 : 4단계",
          "장인의 재봉술 : 1단계",
          "장인의 재봉술 : 2단계",
          "장인의 재봉술 : 3단계",
          "장인의 재봉술 : 4단계")),
  FUSION(List.of("아비도스 융화 재료", "상급 아비도스 융화 재료")),
  DESTRUCTION(List.of("운명의 파괴석", "운명의 파괴석 결정")),
  GUARDIAN(List.of("운명의 수호석", "운명의 수호석 결정")),
  LEAPSTONE(List.of("운명의 돌파석", "위대한 운명의 돌파석"));

  private final List<String> names;

  FreeCurrency(List<String> names) {
    this.names = names;
  }

  public List<String> names() {
    return names;
  }

  private boolean covers(String name) {
    if (names.contains(name)) return true;
    return this == BOOK
        && (name.startsWith("야금술 :")
            || name.startsWith("재봉술 :")
            || name.startsWith("장인의 야금술 :")
            || name.startsWith("장인의 재봉술 :"));
  }

  /** 캐시 키·응답에 쓰는 정렬한 이름(enum 순서). 비면 빈 글. */
  public static String canonical(Set<FreeCurrency> free) {
    return free == null || free.isEmpty()
        ? ""
        : EnumSet.copyOf(free).stream().map(Enum::name).collect(Collectors.joining(","));
  }

  /** 정렬한 목록(enum 순서). */
  public static List<FreeCurrency> sorted(Set<FreeCurrency> free) {
    return free == null || free.isEmpty() ? List.of() : List.copyOf(EnumSet.copyOf(free));
  }

  /**
   * 재료 1개 값 표에서 고른 묶음의 재료를 0으로 덮는다. 시세가 없던 이름도 0을 넣는다(가진 재료는 살 값이 필요 없다). 비어 있으면 원래 표를 그대로 돌려준다(같은
   * 객체 — 파라미터가 없으면 지금과 같은 값).
   */
  public static Map<String, BigDecimal> apply(
      Map<String, BigDecimal> unitPrices, Set<FreeCurrency> free) {
    if (free == null || free.isEmpty()) return unitPrices;
    var result = new HashMap<>(unitPrices);
    for (var currency : free) {
      for (var name : currency.names) result.put(name, BigDecimal.ZERO);
      for (var name : unitPrices.keySet())
        if (currency.covers(name)) result.put(name, BigDecimal.ZERO);
    }
    return Map.copyOf(result);
  }
}
