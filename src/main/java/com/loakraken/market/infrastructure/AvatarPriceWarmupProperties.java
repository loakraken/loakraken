package com.loakraken.market.infrastructure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 아바타 칸 시세 채우기(스펙업 아바타 비용, PM 총괄·보안 12-04). 시세 예열(market.warmup)이 켜진 인스턴스에서만 돌고, 예열 임대·관문 예약분·예열 전체
 * 분당 상한을 함께 쓴다. 스펙업이 원한 칸(최근 wantFor 안)만 채운다. 240칸을 다 돌지 않는다.
 *
 * @param enabled 기능 플래그(기본 꺼짐). 꺼지면 공식 검색 0
 * @param perMinute 1분 틱마다 받을 칸 수(칸당 1페이지)
 * @param maxPagesPerDay 하루(KST) 공식 검색 페이지 상한. 넘으면 cap_reached
 * @param refreshAfter 이보다 오래된 칸을 다시 받는다(줄이 쓰는 기간 6시간보다 짧게)
 * @param wantFor 이 기간 안에 원한 칸만 채운다
 */
@ConfigurationProperties("market.warmup.avatar-prices")
public record AvatarPriceWarmupProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("2") int perMinute,
    @DefaultValue("300") int maxPagesPerDay,
    @DefaultValue("5h") Duration refreshAfter,
    @DefaultValue("7d") Duration wantFor) {
  public AvatarPriceWarmupProperties {
    if (perMinute < 1 || perMinute > 10)
      throw new IllegalArgumentException("아바타 시세 채우기 분당 칸 수는 1~10이어야 합니다.");
    if (maxPagesPerDay < 0) throw new IllegalArgumentException("아바타 시세 하루 페이지 상한은 0 이상이어야 합니다.");
    if (refreshAfter == null
        || refreshAfter.isNegative()
        || refreshAfter.compareTo(com.loakraken.market.application.AvatarPriceService.FRESH) >= 0)
      throw new IllegalArgumentException("아바타 시세 다시 받기 기간은 6시간보다 짧아야 합니다.");
    if (wantFor == null || wantFor.isNegative() || wantFor.isZero())
      throw new IllegalArgumentException("아바타 시세 원함 기간은 0보다 커야 합니다.");
  }
}
