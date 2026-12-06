package com.loakraken.market.application;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 경매장 스위치(2부 대비, PM 총괄 12-04). 2부 업데이트로 공식 경매장이 닫히면(공지 13608) 끈다. 꺼지면 경매장 공식 호출이 0이다: 예열·표 채우기·매물
 * 조회·보석 필터·장신구 검색·연마 시세 채우기 모두 부르지 않고, 다시 시도하지도 않는다. 보석 비용은 PRICE_PENDING, 표 칸은 PENDING, 매물 목록은 빈
 * 목록이다. 꺼진 동안은 캐시에 남은 경매장 값(마지막 관측 값 포함)도 쓰지 않는다(개편 전 시세를 지금 값처럼 보이지 않게).
 *
 * <p>기본은 켜짐(지금 동작). 값이 정확히 false(앞뒤 공백·대소문자 무시)일 때만 끈다. 빈 값·오타는 켜짐이다(다른 2부 스위치와 같은 방식).
 */
@Component
public class AuctionSwitch {
  /** 테스트와 기본값: 켜짐. */
  public static final AuctionSwitch ON = new AuctionSwitch(true);

  /** 테스트: 꺼짐. */
  public static final AuctionSwitch OFF = new AuctionSwitch(false);

  private static final Logger log = LoggerFactory.getLogger(AuctionSwitch.class);
  private final boolean on;

  @Autowired
  public AuctionSwitch(
      @Value("${market.auction.enabled:true}") String value, MeterRegistry registry) {
    this(parse(value));
    Gauge.builder("loakraken.market.auction.enabled", this, s -> s.on ? 1 : 0)
        .description("경매장 스위치(1 켜짐, 0 꺼짐: 경매장 공식 호출 0)")
        .register(registry);
    if (!on) log.warn("event=auction_off 경매장 스위치가 꺼져 있어 경매장 공식 호출을 하지 않습니다.");
  }

  private AuctionSwitch(boolean on) {
    this.on = on;
  }

  /** 정확히 false일 때만 꺼짐. */
  static boolean parse(String value) {
    return value == null || !value.strip().equalsIgnoreCase("false");
  }

  public boolean on() {
    return on;
  }
}
