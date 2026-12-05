package com.loakraken.common.lostark;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 클라이언트별 유입 제한(#108). 모든 값은 분당 횟수이고, 1분 고정 창으로 센다.
 *
 * @param enabled 끄면 어떤 버킷도 세지 않는다
 * @param officialPerMinute 한 클라이언트 요청이 실제로 일으킨 공식 API 호출 수. 캐시 적중·단일 비행 합류는 세지 않는다
 * @param statsPerMinute /stats/**·/rankings·/rankings/**·/characters/rank·/characters/rank-history
 *     요청 수(DB 집계)
 * @param generalPerMinute /api/v1/** 전체 요청 수
 * @param botPerMinute 검색봇 표시 요청 수(봇 주소별). 봇 표시는 흉내 낼 수 있으므로 generalPerMinute보다 클 수 없다
 * @param rosterRefreshPerMinute 원정대 전투력 불러오기(POST /api/v1/characters/roster-combat-power/refresh)
 *     요청 수(L19)
 * @param auctionSearchPerMinute 악세 경매 검색기(N13)가 일으키는 공식 호출(페이지) 수. 캐시에 맞는 검색은 세지 않는다
 * @param botOfficialPerMinute 크롤러로 확인된 검색봇 요청이 모두 함께 일으킬 수 있는 공식 API 호출 수(전체 상한)
 * @param botAddressOfficialPerMinute 검색봇 표시 요청 한 주소가 일으킬 수 있는 공식 API 호출 수. 한 주소가 전체 상한을 혼자 다 쓰지
 *     못하도록 botOfficialPerMinute보다 작아야 한다. 확인된 봇은 사람 클라이언트의 officialPerMinute 대신, 확인되지 않은 표시 요청은 그것과
 *     함께 쓴다
 * @param alertSubscribePerMinute 시세 알림 구독 만들기(POST /api/v1/alerts/subscriptions) 요청 수(M33)
 * @param materialPricesPerMinute 재료 시세(POST /api/v1/markets/material-prices) 가운데 예열 캐시에 없는 이름이 있어
 *     공식 조회를 일으킨 요청 수. 그 안의 공식 조회는 officialPerMinute가 아니라 materialSearchPerMinute에 매긴다
 * @param gemFilterPerMinute 보석 매물 직업·스킬 필터에서 캐시에 없는 조건을 찾은 요청 수. 기능 전용 분당 몫(모두가 함께 씀)을 한 클라이언트가
 *     독점하지 못하게 몫보다 작게 둔다
 * @param materialSearchPerMinute 재료 시세 요청 안의 공식 검색 수(공식 호출마다 셈, officialPerMinute와 따로). 한 클라이언트가 공유
 *     예산을 혼자 쓰지 못하게 한다. 넘으면 그 이름부터 지금 알 수 없음(429 아님)
 * @param materialSearchAllPerMinute 재료 시세 검색이 모든 클라이언트를 합쳐 분당 일으킬 수 있는 공식 호출 수(공유 예산 90의 40%).
 *     수집기·예열이 공유 예산을 얼마나 쓰든 재료 검색 자신의 사용만 센다
 * @param unverifiedBotOfficialPerMinute 검색봇 표시가 붙었지만 주소가 공식 크롤러로 확인되지 않은 요청이 모두 함께 일으킬 수 있는 공식 API
 *     호출 수(전체 상한). 확인된 크롤러의 botOfficialPerMinute와 따로 세어, 흉내 낸 요청이 진짜 크롤러 몫을 쓰지 못하게 한다. 그런 요청은 주소마다
 *     botAddressOfficialPerMinute도 받으므로 그보다 커야 한다
 * @param boardFillPerMinute 경매장 시세 표(보석·장신구)의 빈 칸 채우기가 한 클라이언트 요청 중 일으킬 수 있는 공식 호출 수. 채운 칸은 모두가 함께
 *     쓰므로(3분 캐시) 방문자의 officialPerMinute에 매기지 않는다(재시작 직후 표를 몇 번 보면 매물 목록이 막히던 문제, PM 총괄 12-05)
 * @param boardFillAllPerMinute 경매장 시세 표 칸 채우기가 모든 클라이언트를 합쳐 분당 일으킬 수 있는 공식 호출 수
 * @param exemptInternal 연결 상대(소켓)가 루프백이면 세지 않는다(같은 호스트의 점검·도구). 신뢰 프록시를 거친 요청은 X-Forwarded-For 값과
 *     관계없이 세고, 프록시가 주소 없이 보낸 요청은 프록시 주소 하나로 센다
 */
@ConfigurationProperties("lostark.client-limit")
public record ClientLimitProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("20") int officialPerMinute,
    @DefaultValue("60") int statsPerMinute,
    @DefaultValue("240") int generalPerMinute,
    @DefaultValue("120") int botPerMinute,
    @DefaultValue("true") boolean exemptInternal,
    @DefaultValue("2") int rosterRefreshPerMinute,
    @DefaultValue("5") int auctionSearchPerMinute,
    @DefaultValue("20") int botOfficialPerMinute,
    @DefaultValue("5") int botAddressOfficialPerMinute,
    @DefaultValue("5") int alertSubscribePerMinute,
    @DefaultValue("10") int materialPricesPerMinute,
    @DefaultValue("3") int gemFilterPerMinute,
    @DefaultValue("15") int materialSearchPerMinute,
    @DefaultValue("36") int materialSearchAllPerMinute,
    @DefaultValue("20") int unverifiedBotOfficialPerMinute,
    @DefaultValue("10") int boardFillPerMinute,
    @DefaultValue("40") int boardFillAllPerMinute) {
  @org.springframework.boot.context.properties.bind.ConstructorBinding
  public ClientLimitProperties {
    if (enabled && botPerMinute > generalPerMinute)
      throw new IllegalArgumentException("봇 한도는 일반 클라이언트 한도보다 클 수 없습니다.");
    if (enabled && botAddressOfficialPerMinute >= botOfficialPerMinute)
      throw new IllegalArgumentException("봇 주소별 공식 호출 한도는 모든 봇 합계 상한보다 작아야 합니다.");
    if (enabled && botAddressOfficialPerMinute >= unverifiedBotOfficialPerMinute)
      throw new IllegalArgumentException("봇 주소별 공식 호출 한도는 확인되지 않은 봇 표시 합계 상한보다 작아야 합니다.");
    if (enabled && (boardFillPerMinute < 1 || boardFillPerMinute > boardFillAllPerMinute))
      throw new IllegalArgumentException("표 칸 채우기 클라이언트 한도는 1 이상, 전체 상한 이하여야 합니다.");
  }

  /** 표 칸 채우기 한도를 기본값(10·40)으로 둔다(기존 호출·테스트 호환). */
  public ClientLimitProperties(
      boolean enabled,
      int officialPerMinute,
      int statsPerMinute,
      int generalPerMinute,
      int botPerMinute,
      boolean exemptInternal,
      int rosterRefreshPerMinute,
      int auctionSearchPerMinute,
      int botOfficialPerMinute,
      int botAddressOfficialPerMinute,
      int alertSubscribePerMinute,
      int materialPricesPerMinute,
      int gemFilterPerMinute,
      int materialSearchPerMinute,
      int materialSearchAllPerMinute,
      int unverifiedBotOfficialPerMinute) {
    this(
        enabled,
        officialPerMinute,
        statsPerMinute,
        generalPerMinute,
        botPerMinute,
        exemptInternal,
        rosterRefreshPerMinute,
        auctionSearchPerMinute,
        botOfficialPerMinute,
        botAddressOfficialPerMinute,
        alertSubscribePerMinute,
        materialPricesPerMinute,
        gemFilterPerMinute,
        materialSearchPerMinute,
        materialSearchAllPerMinute,
        unverifiedBotOfficialPerMinute,
        10,
        40);
  }

  /** 확인되지 않은 봇 표시 합계 상한을 기본값(20)으로 둔다(기존 호출·테스트 호환). */
  public ClientLimitProperties(
      boolean enabled,
      int officialPerMinute,
      int statsPerMinute,
      int generalPerMinute,
      int botPerMinute,
      boolean exemptInternal,
      int rosterRefreshPerMinute,
      int auctionSearchPerMinute,
      int botOfficialPerMinute,
      int botAddressOfficialPerMinute,
      int alertSubscribePerMinute,
      int materialPricesPerMinute,
      int gemFilterPerMinute,
      int materialSearchPerMinute,
      int materialSearchAllPerMinute) {
    this(
        enabled,
        officialPerMinute,
        statsPerMinute,
        generalPerMinute,
        botPerMinute,
        exemptInternal,
        rosterRefreshPerMinute,
        auctionSearchPerMinute,
        botOfficialPerMinute,
        botAddressOfficialPerMinute,
        alertSubscribePerMinute,
        materialPricesPerMinute,
        gemFilterPerMinute,
        materialSearchPerMinute,
        materialSearchAllPerMinute,
        20);
  }

  /** 재료 시세·보석 필터·재료 검색·재료 검색 전체 한도를 기본값(10·3·15·36)으로 둔다(기존 호출·테스트 호환). */
  public ClientLimitProperties(
      boolean enabled,
      int officialPerMinute,
      int statsPerMinute,
      int generalPerMinute,
      int botPerMinute,
      boolean exemptInternal,
      int rosterRefreshPerMinute,
      int auctionSearchPerMinute,
      int botOfficialPerMinute,
      int botAddressOfficialPerMinute,
      int alertSubscribePerMinute) {
    this(
        enabled,
        officialPerMinute,
        statsPerMinute,
        generalPerMinute,
        botPerMinute,
        exemptInternal,
        rosterRefreshPerMinute,
        auctionSearchPerMinute,
        botOfficialPerMinute,
        botAddressOfficialPerMinute,
        alertSubscribePerMinute,
        10,
        3,
        15,
        36,
        20);
  }

  public int limit(ClientLimiter.Bucket bucket) {
    return switch (bucket) {
      case OFFICIAL -> officialPerMinute;
      case STATS -> statsPerMinute;
      case GENERAL -> generalPerMinute;
      case BOT -> botPerMinute;
      case ROSTER_REFRESH -> rosterRefreshPerMinute;
      case AUCTION_SEARCH -> auctionSearchPerMinute;
      case BOT_OFFICIAL -> botOfficialPerMinute;
      case BOT_ADDRESS_OFFICIAL -> botAddressOfficialPerMinute;
      case ALERT_SUBSCRIBE -> alertSubscribePerMinute;
      case MATERIAL_PRICES -> materialPricesPerMinute;
      case GEM_FILTER -> gemFilterPerMinute;
      case MATERIAL_SEARCH -> materialSearchPerMinute;
      case MATERIAL_SEARCH_ALL -> materialSearchAllPerMinute;
      case UNVERIFIED_BOT_OFFICIAL -> unverifiedBotOfficialPerMinute;
      case BOARD_FILL -> boardFillPerMinute;
      case BOARD_FILL_ALL -> boardFillAllPerMinute;
    };
  }
}
