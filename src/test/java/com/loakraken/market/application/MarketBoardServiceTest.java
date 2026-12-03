package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.loakraken.market.domain.MarketBoardRules;
import com.loakraken.market.domain.MarketItemHistory;
import com.loakraken.market.domain.MarketPrice;
import com.loakraken.market.domain.MarketTab;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MarketBoardServiceTest {
  private static final Instant OBSERVED = Instant.parse("2026-10-08T03:00:00Z");
  private final MarketQueryService markets = mock(MarketQueryService.class);
  private final MarketCache cache = mock(MarketCache.class);
  private final MarketBoardService service = new MarketBoardService(markets, cache);

  @BeforeEach
  void noCache() {
    when(cache.findBoardScan(any(), any())).thenReturn(Optional.empty());
    when(cache.findItemHistories(any())).thenReturn(Map.of());
  }

  @Test
  void 기본_고가_저가는_공식_정렬_한_페이지를_그대로_쓴다() {
    stubPages(MarketTab.REFINING, 4, 11);
    var board = service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.HIGH, 2);
    var captor = ArgumentCaptor.forClass(MarketSearch.class);
    verify(markets).search(eq(MarketSource.ACTIVE_LISTING), captor.capture());
    var search = captor.getValue();
    assertThat(search.categoryCode()).isEqualTo(50010);
    assertThat(search.itemTier()).isEqualTo(4);
    assertThat(search.pageNo()).isEqualTo(2);
    assertThat(search.sort()).isEqualTo(MarketSearch.Sort.CURRENT_MIN_PRICE);
    assertThat(search.sortCondition()).isEqualTo(MarketSearch.SortCondition.DESC);
    assertThat(board.totalItems()).isEqualTo(11);
    assertThat(board.scannedItems()).isEqualTo(1);
    assertThat(board.complete()).isTrue();
    verify(cache, never()).findBoardScan(any(), any());

    stubPages(MarketTab.ARK_GRID, null, 5);
    service.board(MarketTab.ARK_GRID, null, MarketBoardRules.Sort.LOW, 1);
    service.board(MarketTab.ARK_GRID, 3, MarketBoardRules.Sort.DEFAULT, 1);
    var all = ArgumentCaptor.forClass(MarketSearch.class);
    verify(markets, times(3)).search(any(), all.capture());
    assertThat(all.getAllValues().get(1).sortCondition()).isEqualTo(MarketSearch.SortCondition.ASC);
    assertThat(all.getAllValues().get(1).itemTier()).isNull();
    assertThat(all.getAllValues().get(2).sort()).isEqualTo(MarketSearch.Sort.GRADE);
    assertThat(all.getAllValues().get(2).itemTier()).isEqualTo(3);
  }

  /** 즐겨찾기 묶음 시세: 캐시에 있는 묶음은 공식 호출 없이, 새 묶음은 요청당 2개까지만 스캔하고 나머지는 PENDING. */
  @Test
  void 묶음_시세는_새_탭_스캔을_요청당_2묶음까지만_하고_나머지는_PENDING이다() {
    var cachedScan = new MarketBoardScan(MarketTab.FOOD, null, OBSERVED, 1, List.of(item(7)));
    when(cache.findBoardScan(MarketTab.FOOD, null)).thenReturn(Optional.of(cachedScan));
    for (var tab :
        List.of(
            MarketTab.LIFE, MarketTab.BATTLE_ITEM, MarketTab.ARK_GRID, MarketTab.ENGRAVING_BOOK))
      stubPages(tab, null, 3);
    var result =
        service.prices(
            List.of(
                new MarketBoardService.PriceRequest(7, MarketTab.FOOD, null),
                new MarketBoardService.PriceRequest(1, MarketTab.LIFE, null),
                new MarketBoardService.PriceRequest(2, MarketTab.BATTLE_ITEM, null),
                new MarketBoardService.PriceRequest(3, MarketTab.ARK_GRID, null),
                new MarketBoardService.PriceRequest(5, MarketTab.ENGRAVING_BOOK, null),
                new MarketBoardService.PriceRequest(1, MarketTab.WEAPON_EVOLUTION, null)));
    assertThat(result)
        .extracting(MarketBoardService.ItemPrice::status)
        // 셋째·넷째 새 묶음(ARK_GRID·ENGRAVING_BOOK)은 스캔하지 않고 PENDING이다. 같은 itemId(마지막 1)는 처음 것만.
        .containsExactly(
            MarketBoardService.PriceStatus.READY,
            MarketBoardService.PriceStatus.READY,
            MarketBoardService.PriceStatus.READY,
            MarketBoardService.PriceStatus.PENDING,
            MarketBoardService.PriceStatus.PENDING);
    // 새 묶음 2개 × 1페이지 = 공식 검색 2번(FOOD는 캐시). 묶음당 최대 10번이라 요청당 최대 20번 = 방문자 한도(분당 20).
    verify(markets, times(2)).search(any(), any());
    assertThat(MarketBoardService.MAX_COLD_GROUPS * MarketBoardService.MAX_SCAN_PAGES)
        .isLessThanOrEqualTo(20);
    assertThat(result.get(0).price().currentMinPrice()).isEqualByComparingTo("107");
  }

  @Test
  void 묶음_시세의_새_스캔이_한도에_걸리면_그_묶음과_뒤_새_묶음은_PENDING이고_캐시_묶음은_그대로다() {
    when(markets.search(
            any(), argThat(s -> s != null && s.categoryCode() == MarketTab.LIFE.categoryCode())))
        .thenThrow(
            new com.loakraken.common.api.BusinessException(
                com.loakraken.common.lostark.LostArkErrorCode.CLIENT_RATE_LIMITED));
    stubPages(MarketTab.BATTLE_ITEM, null, 3);
    var cachedScan = new MarketBoardScan(MarketTab.FOOD, null, OBSERVED, 1, List.of(item(7)));
    when(cache.findBoardScan(MarketTab.FOOD, null)).thenReturn(Optional.of(cachedScan));
    var result =
        service.prices(
            List.of(
                new MarketBoardService.PriceRequest(1, MarketTab.LIFE, null),
                new MarketBoardService.PriceRequest(2, MarketTab.BATTLE_ITEM, null),
                new MarketBoardService.PriceRequest(7, MarketTab.FOOD, null),
                new MarketBoardService.PriceRequest(9, MarketTab.FOOD, null)));
    assertThat(result)
        .extracting(MarketBoardService.ItemPrice::status)
        .containsExactly(
            MarketBoardService.PriceStatus.PENDING,
            MarketBoardService.PriceStatus.PENDING,
            MarketBoardService.PriceStatus.READY,
            MarketBoardService.PriceStatus.NOT_FOUND);
    assertThat(result.get(0).observedAt()).isNull();
    assertThat(result.get(3).observedAt()).isEqualTo(OBSERVED);
    // 한도에 걸린 뒤 BATTLE_ITEM은 부르지 않는다.
    verify(markets, times(1)).search(any(), any());
  }

  @Test
  void 묶음_시세의_새_스캔이_업무_예외가_아닌_오류로_실패해도_500_대신_그_묶음과_뒤_새_묶음은_PENDING이다() {
    when(markets.search(
            any(), argThat(s -> s != null && s.categoryCode() == MarketTab.LIFE.categoryCode())))
        .thenThrow(new IllegalStateException("예상하지 못한 오류"));
    stubPages(MarketTab.BATTLE_ITEM, null, 3);
    var cachedScan = new MarketBoardScan(MarketTab.FOOD, null, OBSERVED, 1, List.of(item(7)));
    when(cache.findBoardScan(MarketTab.FOOD, null)).thenReturn(Optional.of(cachedScan));
    var result =
        service.prices(
            List.of(
                new MarketBoardService.PriceRequest(1, MarketTab.LIFE, null),
                new MarketBoardService.PriceRequest(2, MarketTab.BATTLE_ITEM, null),
                new MarketBoardService.PriceRequest(7, MarketTab.FOOD, null)));
    assertThat(result)
        .extracting(MarketBoardService.ItemPrice::status)
        .containsExactly(
            MarketBoardService.PriceStatus.PENDING,
            MarketBoardService.PriceStatus.PENDING,
            MarketBoardService.PriceStatus.READY);
    verify(markets, times(1)).search(any(), any());
  }

  @Test
  void 기본_보드_예열은_사용자_기본_보드와_같은_검색_키를_강제_갱신한다() {
    stubPages(MarketTab.REFINING, 4, 11);
    service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1);
    var userKey = ArgumentCaptor.forClass(MarketSearch.class);
    verify(markets).search(eq(MarketSource.ACTIVE_LISTING), userKey.capture());
    service.refreshDefaultPage(MarketTab.REFINING);
    var warmKey = ArgumentCaptor.forClass(MarketSearch.class);
    verify(markets).refreshSearch(eq(MarketSource.ACTIVE_LISTING), warmKey.capture());
    assertThat(warmKey.getValue()).isEqualTo(userKey.getValue());
    assertThat(warmKey.getValue().itemTier()).isEqualTo(4);
  }

  @Test
  void 상승_정렬은_탭_전체를_순차_스캔해_등락률로_정렬하고_스캔을_저장한다() {
    stubPages(MarketTab.ENGRAVING_BOOK, null, 23);
    var board = service.board(MarketTab.ENGRAVING_BOOK, null, MarketBoardRules.Sort.RISE, 1);
    verify(markets, times(3)).search(eq(MarketSource.ACTIVE_LISTING), any());
    assertThat(board.totalItems()).isEqualTo(23);
    assertThat(board.scannedItems()).isEqualTo(23);
    assertThat(board.complete()).isTrue();
    assertThat(board.rows()).hasSize(10);
    // 품목 i의 등락률은 i%라 가장 큰 23부터 내려간다.
    assertThat(board.rows()).extracting(row -> row.price().id()).startsWith(23L, 22L, 21L);
    assertThat(board.rows().getFirst().changeDay()).isEqualByComparingTo("23.0");
    var saved = ArgumentCaptor.forClass(MarketBoardScan.class);
    verify(cache).saveBoardScan(saved.capture());
    assertThat(saved.getValue().items()).hasSize(23);

    var last = service.board(MarketTab.ENGRAVING_BOOK, null, MarketBoardRules.Sort.FALL, 3);
    assertThat(last.rows()).extracting(row -> row.price().id()).containsExactly(21L, 22L, 23L);
  }

  @Test
  void 캐시된_스캔은_외부_조회_없이_쓰고_페이지_상한을_넘으면_미완료로_표시한다() {
    var items = IntStream.rangeClosed(1, 5).mapToObj(MarketBoardServiceTest::item).toList();
    when(cache.findBoardScan(MarketTab.FOOD, null))
        .thenReturn(Optional.of(new MarketBoardScan(MarketTab.FOOD, null, OBSERVED, 150, items)));
    var board = service.board(MarketTab.FOOD, null, MarketBoardRules.Sort.FALL, 1);
    verifyNoInteractions(markets);
    assertThat(board.complete()).isFalse();
    assertThat(board.totalItems()).isEqualTo(150);
    assertThat(board.scannedItems()).isEqualTo(5);

    stubPages(MarketTab.LIFE, null, 150);
    var capped = service.board(MarketTab.LIFE, null, MarketBoardRules.Sort.RISE, 1);
    verify(markets, times(MarketBoardService.MAX_SCAN_PAGES)).search(any(), any());
    assertThat(capped.scannedItems()).isEqualTo(100);
    assertThat(capped.complete()).isFalse();
  }

  @Test
  void 이력_캐시가_있으면_주간_등락률과_7일_스파크를_오래된_날부터_채운다() {
    stubPages(MarketTab.REFINING, 4, 1);
    var today = LocalDate.ofInstant(OBSERVED, ZoneId.of("Asia/Seoul"));
    var days = new ArrayList<MarketItemHistory.DailyStat>();
    days.add(new MarketItemHistory.DailyStat(today, new BigDecimal("999"), 1)); // 부분 집계
    for (int i = 1; i <= 9; i++)
      days.add(new MarketItemHistory.DailyStat(today.minusDays(i), BigDecimal.valueOf(100), 10));
    var history =
        new MarketItemHistoryResult(
            OBSERVED,
            new MarketItemHistory(
                1L,
                List.of(
                    new MarketItemHistory.Variant("품목1", 3, 1, List.of()),
                    new MarketItemHistory.Variant("품목1", null, 1, days))));
    when(cache.findItemHistories(List.of(1L))).thenReturn(Map.of(1L, history));
    var row =
        service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1).rows().getFirst();
    assertThat(row.historyAvailable()).isTrue();
    // 현재 최저가 101 ÷ 7일 가중 평균 100 − 1
    assertThat(row.changeWeek()).isEqualByComparingTo("1.0");
    assertThat(row.spark7()).hasSize(7);
    assertThat(row.spark7().getFirst().date()).isEqualTo(today.minusDays(7));
    assertThat(row.spark7().getLast().date()).isEqualTo(today.minusDays(1));
  }

  @Test
  void 거래량_정렬은_탭_전체_스캔을_거래량_지도로_정렬하고_오늘_없으면_어제_값을_날짜와_함께_쓴다() {
    var clock = java.time.Clock.fixed(OBSERVED, java.time.ZoneOffset.UTC);
    var withClock = new MarketBoardService(markets, cache, clock);
    var today = LocalDate.ofInstant(OBSERVED, ZoneId.of("Asia/Seoul"));
    var items = IntStream.rangeClosed(1, 5).mapToObj(MarketBoardServiceTest::item).toList();
    when(cache.findBoardScan(MarketTab.FOOD, null))
        .thenReturn(Optional.of(new MarketBoardScan(MarketTab.FOOD, null, OBSERVED, 5, items)));
    when(cache.findVolumes(eq(today), any()))
        .thenReturn(
            Map.of(
                2L, new com.loakraken.market.domain.MarketVolume(2, today.minusDays(1), 5, 50),
                4L, new com.loakraken.market.domain.MarketVolume(4, today.minusDays(1), 1, 90)));
    when(cache.findVolumes(eq(today.minusDays(1)), any()))
        .thenReturn(
            Map.of(5L, new com.loakraken.market.domain.MarketVolume(5, today.minusDays(2), 9, 50)));

    var board = withClock.board(MarketTab.FOOD, null, MarketBoardRules.Sort.VOLUME, 1);

    verifyNoInteractions(markets);
    assertThat(board.sort()).isEqualTo(MarketBoardRules.Sort.VOLUME);
    assertThat(board.scannedItems()).isEqualTo(5);
    assertThat(board.rows())
        .extracting(row -> row.price().id())
        .containsExactly(4L, 5L, 2L, 1L, 3L);
    assertThat(board.rows().getFirst().volume().sevenDay()).isEqualTo(90);
    assertThat(board.rows().get(1).volume().volumeDate()).isEqualTo(today.minusDays(2));
    assertThat(board.rows().get(3).volume()).isNull();
    // 어제 지도는 오늘 지도에 없는 품목만 찾는다.
    @SuppressWarnings("unchecked")
    ArgumentCaptor<java.util.Collection<Long>> missing =
        ArgumentCaptor.forClass(java.util.Collection.class);
    verify(cache, atLeastOnce()).findVolumes(eq(today.minusDays(1)), missing.capture());
    assertThat(missing.getAllValues().getFirst()).containsExactly(1L, 3L, 5L);

    // 이름 검색도 같은 거래량 정렬을 쓴다.
    var searched = withClock.board(MarketTab.FOOD, null, MarketBoardRules.Sort.VOLUME, 1, "품목");
    assertThat(searched.rows())
        .extracting(row -> row.price().id())
        .containsExactly(4L, 5L, 2L, 1L, 3L);
  }

  @Test
  void 돌림_탭처럼_며칠_전에_받은_거래량도_7일_안이면_그_날짜와_함께_쓰고_더_오래되면_쓰지_않는다() {
    var clock = java.time.Clock.fixed(OBSERVED, java.time.ZoneOffset.UTC);
    var withClock = new MarketBoardService(markets, cache, clock);
    var today = LocalDate.ofInstant(OBSERVED, ZoneId.of("Asia/Seoul"));
    var items = IntStream.rangeClosed(1, 3).mapToObj(MarketBoardServiceTest::item).toList();
    when(cache.findBoardScan(MarketTab.AVATAR, null))
        .thenReturn(Optional.of(new MarketBoardScan(MarketTab.AVATAR, null, OBSERVED, 3, items)));
    // 1번은 5일 전 지도에만, 2번은 8일 전 지도에만 있다.
    when(cache.findVolumes(eq(today.minusDays(5)), any()))
        .thenReturn(
            Map.of(1L, new com.loakraken.market.domain.MarketVolume(1, today.minusDays(6), 4, 30)));
    when(cache.findVolumes(eq(today.minusDays(8)), any()))
        .thenReturn(
            Map.of(2L, new com.loakraken.market.domain.MarketVolume(2, today.minusDays(9), 9, 90)));

    var board = withClock.board(MarketTab.AVATAR, null, MarketBoardRules.Sort.VOLUME, 1);

    verifyNoInteractions(markets);
    assertThat(board.rows()).extracting(row -> row.price().id()).containsExactly(1L, 2L, 3L);
    assertThat(board.rows().getFirst().volume()).as("5일 전 지도의 거래량").isNotNull();
    assertThat(board.rows().getFirst().volume().volumeDate()).isEqualTo(today.minusDays(6));
    assertThat(board.rows().get(1).volume()).isNull();
    verify(cache, never()).findVolumes(eq(today.minusDays(8)), any());
  }

  @Test
  void 거래량_지도가_없으면_행의_거래량은_이력_캐시의_완료일로_채우고_맞는_변형이_없으면_null이다() {
    stubPages(MarketTab.REFINING, 4, 1);
    var today = LocalDate.ofInstant(OBSERVED, ZoneId.of("Asia/Seoul"));
    var days = new ArrayList<MarketItemHistory.DailyStat>();
    days.add(new MarketItemHistory.DailyStat(today, new BigDecimal("999"), 4)); // 부분 집계
    for (int i = 1; i <= 9; i++)
      days.add(new MarketItemHistory.DailyStat(today.minusDays(i), BigDecimal.valueOf(100), i));
    var history =
        new MarketItemHistory(1L, List.of(new MarketItemHistory.Variant("품목1", null, 1, days)));
    when(cache.findItemHistories(List.of(1L)))
        .thenReturn(Map.of(1L, new MarketItemHistoryResult(OBSERVED, history)));

    var row =
        service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1).rows().getFirst();

    // 완료일 최신순 1~7번째: 거래량 1+2+...+7 = 28, 전일 = 1
    assertThat(row.volume().volumeDate()).isEqualTo(today.minusDays(1));
    assertThat(row.volume().yesterday()).isEqualTo(1);
    assertThat(row.volume().sevenDay()).isEqualTo(28);
    var otherBundle =
        new MarketPrice(1, "품목1", "일반", null, 10, null, BigDecimal.TEN, null, BigDecimal.TEN);
    assertThat(MarketBoardService.volumeOf(history, otherBundle, today)).isNull();
    assertThat(MarketBoardService.volumeOf(history, item(1), today.minusDays(9))).isNull();
    assertThat(MarketBoardService.volumeOf(null, item(1), today)).isNull();
  }

  @Test
  void 이름_검색은_등락_정렬과_같은_스캔_캐시에서_이름_초성으로_거른_뒤_정렬_페이지를_적용한다() {
    var items =
        List.of(
            named(1, "운명의 파괴석", "30"),
            named(2, "운명의 수호석", "10"),
            named(3, "정제된 파괴강석", "50"),
            named(4, "Abydos Item", null),
            named(5, "아비도스 융화 재료", "70"));
    when(cache.findBoardScan(MarketTab.REFINING, 4))
        .thenReturn(Optional.of(new MarketBoardScan(MarketTab.REFINING, 4, OBSERVED, 150, items)));
    var board = service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1, "파괴");
    // 캐시가 있으면 공식 호출 0, 기본 정렬은 스캔 순서.
    verifyNoInteractions(markets);
    assertThat(board.rows()).extracting(row -> row.price().id()).containsExactly(1L, 3L);
    assertThat(board.totalItems()).isEqualTo(2);
    assertThat(board.scannedItems()).isEqualTo(5);
    assertThat(board.complete()).isFalse();
    assertThat(board.observedAt()).isEqualTo(OBSERVED);
    assertThat(service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.HIGH, 1, "파괴").rows())
        .extracting(row -> row.price().id())
        .containsExactly(3L, 1L);
    assertThat(service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.LOW, 1, "ㅍㄱ").rows())
        .extracting(row -> row.price().id())
        .containsExactly(1L, 3L);
    // 초성은 앞이 아니어도 일치, 영문은 대소문자·공백 무시, 가격 없는 품목은 고가·저가에서 맨 뒤.
    assertThat(
            service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1, "ㅁㅇㅍ").rows())
        .extracting(row -> row.price().id())
        .containsExactly(1L);
    assertThat(
            service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.LOW, 1, "abydosi").rows())
        .extracting(row -> row.price().id())
        .containsExactly(4L);
    assertThat(service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.HIGH, 1, "ㅇ").rows())
        .extracting(row -> row.price().id())
        .containsExactly(5L, 1L, 2L);
    // 없는 이름은 빈 페이지, 범위를 넘는 페이지도 빈 페이지.
    var none = service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 1, "없는품목");
    assertThat(none.rows()).isEmpty();
    assertThat(none.totalItems()).isZero();
    assertThat(
            service.board(MarketTab.REFINING, null, MarketBoardRules.Sort.DEFAULT, 3, "파괴").rows())
        .isEmpty();
    verifyNoInteractions(markets);
  }

  @Test
  void 이름_검색은_스캔이_없으면_등락_정렬과_같은_키로_한_번_스캔하고_저장한다() {
    stubPages(MarketTab.ENGRAVING_BOOK, null, 23);
    var board = service.board(MarketTab.ENGRAVING_BOOK, null, MarketBoardRules.Sort.RISE, 1, "품목2");
    verify(markets, times(3)).search(eq(MarketSource.ACTIVE_LISTING), any());
    // 품목2·품목20~23, 등락률 큰 순.
    assertThat(board.rows())
        .extracting(row -> row.price().id())
        .containsExactly(23L, 22L, 21L, 20L, 2L);
    assertThat(board.complete()).isTrue();
    var saved = ArgumentCaptor.forClass(MarketBoardScan.class);
    verify(cache).saveBoardScan(saved.capture());
    assertThat(saved.getValue().tab()).isEqualTo(MarketTab.ENGRAVING_BOOK);
    assertThat(saved.getValue().tier()).isNull();
    assertThat(saved.getValue().items()).hasSize(23);
  }

  private static MarketPrice named(long id, String name, String current) {
    return new MarketPrice(
        id,
        name,
        "일반",
        null,
        1,
        null,
        BigDecimal.valueOf(100),
        null,
        current == null ? null : new BigDecimal(current));
  }

  /**
   * 젬 순위 예열(#1119 코덱스 P2): 탭 스캔을 새로 받을 때 쪽마다 시세 캐시를 건너뛴다. 시세 캐시 TTL이 예열 주기보다 길어도 옛 관측을 다시 저장하지 않는다.
   * 보드 화면 스캔은 그대로 시세 캐시를 쓴다(아래 다른 시험들).
   */
  @Test
  void 예열_스캔은_쪽마다_시세_캐시를_건너뛰고_보드_스캔은_캐시를_쓴다() {
    // 시세 캐시를 거치는 검색도 답한다 — 고치기 전 코드는 이쪽을 불러 스캔을 만든다(그래서 아래 never() 단언에서 실패한다).
    stubPages(MarketTab.ARK_GRID, MarketTab.ARK_GRID.defaultTier(), 15);
    when(markets.refreshSearch(eq(MarketSource.ACTIVE_LISTING), any()))
        .thenAnswer(
            invocation -> {
              MarketSearch search = invocation.getArgument(1);
              int from = (search.pageNo() - 1) * 10 + 1;
              var items =
                  IntStream.rangeClosed(from, Math.min(15, from + 9))
                      .mapToObj(MarketBoardServiceTest::item)
                      .toList();
              return new MarketResult(
                  MarketSource.ACTIVE_LISTING,
                  OBSERVED,
                  search,
                  new MarketPage(search.pageNo(), 10, 15, items));
            });

    var scan = service.refreshScan(MarketTab.ARK_GRID);

    assertThat(scan.items()).hasSize(15);
    verify(markets, times(2)).refreshSearch(eq(MarketSource.ACTIVE_LISTING), any());
    verify(markets, never()).search(any(), any());
    verify(cache).saveBoardScan(scan);
  }

  /** totalCount개 품목을 10개씩 페이지로 나눠 돌려준다. 품목 i는 전일 100, 현재 100+i. */
  private void stubPages(MarketTab tab, Integer tier, int totalCount) {
    when(markets.search(
            eq(MarketSource.ACTIVE_LISTING),
            argThat(s -> s != null && s.categoryCode() == tab.categoryCode())))
        .thenAnswer(
            invocation -> {
              MarketSearch search = invocation.getArgument(1);
              int from = (search.pageNo() - 1) * 10 + 1;
              int to = Math.min(totalCount, from + 9);
              List<MarketPrice> items =
                  from > totalCount
                      ? List.of()
                      : IntStream.rangeClosed(from, to)
                          .mapToObj(MarketBoardServiceTest::item)
                          .toList();
              return new MarketResult(
                  MarketSource.ACTIVE_LISTING,
                  OBSERVED,
                  search,
                  new MarketPage(search.pageNo(), 10, totalCount, items));
            });
  }

  @Test
  void 등급을_주면_탭_전체_스캔을_등급으로_거른_뒤_정렬_페이지를_적용하고_검색어와_함께_쓸_수_있다() {
    var items =
        List.of(
            graded(1, "품목1", "유물"),
            graded(2, "품목2", "전설"),
            graded(3, "다른3", "유물"),
            graded(4, "품목4", "영웅"));
    when(cache.findBoardScan(MarketTab.ENGRAVING_BOOK, null))
        .thenReturn(
            Optional.of(new MarketBoardScan(MarketTab.ENGRAVING_BOOK, null, OBSERVED, 4, items)));

    var relic =
        service.board(MarketTab.ENGRAVING_BOOK, null, MarketBoardRules.Sort.RISE, 1, null, "유물");
    assertThat(relic.rows()).extracting(row -> row.price().id()).containsExactlyInAnyOrder(1L, 3L);
    assertThat(relic.totalItems()).isEqualTo(2);
    assertThat(relic.scannedItems()).isEqualTo(4);
    assertThat(relic.complete()).isTrue();

    // 검색어와 함께: 이름에 '품목'이 있고 유물
    var both =
        service.board(MarketTab.ENGRAVING_BOOK, null, MarketBoardRules.Sort.RISE, 1, "품목", "유물");
    assertThat(both.rows()).extracting(row -> row.price().id()).containsExactly(1L);
    verifyNoInteractions(markets);
  }

  private static MarketPrice graded(int i, String name, String grade) {
    return new MarketPrice(
        i, name, grade, null, 1, null, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN);
  }

  private static MarketPrice item(int i) {
    return new MarketPrice(
        i,
        "품목" + i,
        "일반",
        null,
        1,
        null,
        BigDecimal.valueOf(100),
        null,
        BigDecimal.valueOf(100 + i));
  }
}
