package com.loakraken.market.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 거래소 일별 시세 표 보관 기간(#1337, PM 총괄·보안 12-05). 기본 꺼짐: 값이 정확히 true 또는 on일 때만 켜진다(빈 값·오타는 꺼짐, 지우는 작업이라
 * 실패하면 닫히는 쪽). 보관 일수는 차트의 가장 긴 기간(1년)보다 길어야 해서 366일 이상만 받고, 아니면 시작하지 않는다.
 *
 * @param enabled 정확히 true·on일 때만 켜짐
 * @param days 오늘(KST)에서 이만큼 전보다 오래된 날짜를 지운다
 */
@ConfigurationProperties("market.price-retention")
record MarketPriceRetentionProperties(
    @DefaultValue("off") String enabled, @DefaultValue("400") int days) {
  /** 보관 일수 하한: 차트의 가장 긴 기간(365일)보다 길게. */
  static final int MIN_DAYS = 366;

  MarketPriceRetentionProperties {
    if (days < MIN_DAYS)
      throw new IllegalArgumentException("시세 표 보관 일수는 " + MIN_DAYS + "일 이상이어야 합니다.");
  }

  boolean on() {
    return "true".equals(enabled) || "on".equals(enabled);
  }
}
