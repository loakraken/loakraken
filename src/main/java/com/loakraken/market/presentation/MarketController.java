package com.loakraken.market.presentation;

import com.loakraken.common.api.ApiResponse;
import com.loakraken.market.application.MarketBoardService;
import com.loakraken.market.application.MarketQueryService;
import com.loakraken.market.application.MarketSource;
import com.loakraken.market.application.MaterialQuoteService;
import com.loakraken.market.application.MaterialUnitPriceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/markets", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "거래소", description = "공식 거래소 상품 가격 요약. 개별 매물·거래 체결 이력·추천 점수를 제공하지 않습니다.")
@ApiResponses({
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "200",
      description = "거래소 조회 성공"),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "400",
      description = "INVALID_REQUEST: 검색 조건 오류",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "406",
      description = "NOT_ACCEPTABLE",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "429",
      description = "LOST_ARK_RATE_LIMITED: 캐릭터와 공유하는 호출 한도 초과",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "500",
      description = "INTERNAL_SERVER_ERROR",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "502",
      description = "LOST_ARK_API_ERROR: 외부 검색 조건 거절 또는 응답 오류",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "503",
      description = "LOST_ARK_NOT_CONFIGURED 또는 MARKET_CACHE_UNAVAILABLE",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "504",
      description = "LOST_ARK_API_TIMEOUT",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
})
public class MarketController {
  private final MarketQueryService service;
  private final MaterialQuoteService quotes;
  private final MaterialUnitPriceService unitPrices;
  private final MarketBoardService board;
  private final com.loakraken.market.application.MarketHistoryRangeService ranges;

  public MarketController(
      MarketQueryService service,
      MaterialQuoteService quotes,
      MaterialUnitPriceService unitPrices,
      MarketBoardService board,
      com.loakraken.market.application.MarketHistoryRangeService ranges) {
    this.service = service;
    this.quotes = quotes;
    this.unitPrices = unitPrices;
    this.board = board;
    this.ranges = ranges;
  }

  @GetMapping("/items")
  @Operation(
      summary = "현재 판매 상품 가격 조회",
      description =
          "공식 현재 판매 상품을 조회합니다. 기본 캐시는 30초이며 observedAt은 원래 수집 시각입니다. 적용한 검색 조건을 함께 반환합니다.")
  public ApiResponse<MarketPriceResponse> items(
      @Valid @ModelAttribute @ParameterObject MarketSearchRequest request) {
    return search(MarketSource.ACTIVE_LISTING, request);
  }

  @GetMapping("/trades")
  @Operation(
      summary = "최근 거래 상품 가격 조회",
      description = "공식 최근 거래 상품을 조회합니다. 기본 캐시는 30초이며 개별 거래 시각과 집계 기간은 제공되지 않습니다.")
  public ApiResponse<MarketPriceResponse> trades(
      @Valid @ModelAttribute @ParameterObject MarketSearchRequest request) {
    return search(MarketSource.RECENT_TRADE, request);
  }

  private ApiResponse<MarketPriceResponse> search(
      MarketSource source, MarketSearchRequest request) {
    return ApiResponse.of(
        MarketSuccessCode.MARKET_SEARCH_SUCCESS,
        MarketPriceResponse.from(service.search(source, request.toSearch())));
  }

  @GetMapping("/tabs")
  @Operation(summary = "시세 보드 탭", description = "보드 탭과 공식 카테고리 코드, 기본 티어, 정렬 값입니다. 외부 호출이 없습니다.")
  public ApiResponse<MarketTabsResponse> tabs() {
    return ApiResponse.of(MarketSuccessCode.MARKET_TABS_SUCCESS, MarketTabsResponse.create());
  }

  @GetMapping("/board")
  @Operation(
      summary = "시세 보드",
      description =
          "탭별 현재 판매 품목과 전일 대비 등락률입니다. default·high·low는 공식 정렬 한 페이지(검색 캐시 30초)를 씁니다. "
              + "rise·fall은 공식 정렬에 없어 탭 전체(최대 10페이지)를 순차 스캔하고 3분 캐시합니다. 동시 요청은 합칩니다. "
              + "changeWeek·spark7은 상품 이력 캐시가 있을 때만 채웁니다(추가 외부 호출 없음). "
              + "q(이름 검색)를 주면 rise·fall과 같은 탭 전체 스캔(같은 캐시·합치기)에서 이름 또는 초성 포함으로 거른 뒤 정렬·페이지를 적용합니다. "
              + "이때 totalItems는 찾은 품목 수이고, 10페이지를 넘는 탭이면 complete=false(일부 품목에서만 찾음)입니다. q가 규칙 밖이면 400 INVALID_REQUEST. "
              + "grade(공식 아이템 등급)를 주면 같은 탭 전체 스캔에서 그 등급만 남긴 뒤 정렬·페이지를 적용하고(q와 함께 쓸 수 있음), 응답 grade로 돌려줍니다. 등급 이름 밖이면 400 INVALID_REQUEST.")
  public ApiResponse<MarketBoardResponse> board(
      @Valid @ModelAttribute @ParameterObject MarketBoardRequest request) {
    return ApiResponse.of(
        MarketSuccessCode.MARKET_BOARD_SUCCESS,
        MarketBoardResponse.from(
            board.board(
                request.tab(),
                request.tier(),
                request.toSort(),
                request.pageOrDefault(),
                request.query(),
                request.grade()),
            request.grade()));
  }

  @PostMapping(value = "/items/prices", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "즐겨찾기 묶음 시세",
      description =
          "품목(최대 50개, 공식 상품 ID + 보드 탭·티어)마다 현재 최저가·전일 대비를 줍니다. (탭, 티어)마다 보드 상승·하락 정렬과 같은 탭 전체 스캔(같은 3분 캐시·합치기)에서 찾습니다. "
              + "캐시에 없는 (탭, 티어)는 요청당 "
              + MarketBoardService.MAX_COLD_GROUPS
              + "개까지만 새로 스캔하고(묶음마다 공식 검색 최대 "
              + MarketBoardService.MAX_SCAN_PAGES
              + "번, 요청 클라이언트의 공식 호출 한도에 매김), 넘거나 한도에 걸리면 그 품목은 PENDING입니다(다음 갱신 때 다시). "
              + "스캔에 없는 품목은 NOT_FOUND입니다. 요청 순서대로, 같은 itemId는 처음 것만 줍니다. 새로 저장하는 값은 없습니다.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "415",
      description = "UNSUPPORTED_MEDIA_TYPE",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  public ApiResponse<MarketItemPricesResponse> itemPrices(
      @Valid @RequestBody MarketItemPricesRequest request) {
    return ApiResponse.of(
        MarketSuccessCode.MARKET_ITEM_PRICES_SUCCESS,
        MarketItemPricesResponse.from(board.prices(request.toRequests())));
  }

  @GetMapping("/items/{itemId}/history")
  @Operation(
      summary = "상품 시세 이력(기간)",
      description =
          "공식 거래소 상품 상세의 일별 평균가·거래량입니다. range(7d·14d·30d·90d·365d, 생략 시 14d = 공식 최근 14일)로 기간을 고르고, 응답 range로 적용한 기간을 돌려줍니다. "
              + "30d 이상은 LOAKraken이 저장한 완료일을 더하며(같은 날짜는 공식 값, 새 공식 호출 없음) 변형마다 recordedSince(처음 저장한 날)·storedDays(기간 안 저장 일수)를 줍니다. 저장이 없는 날은 행이 없습니다. "
              + "오늘(한국 날짜) 값은 진행 중인 부분 집계라 partial=true이며 요약에서 제외합니다. "
              + "기본 캐시 10분, 같은 상품 동시 요청 병합, 캐릭터·거래소 공유 호출 예산을 사용합니다. 공식 API가 모르는 상품은 404 MARKET_ITEM_NOT_FOUND입니다.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "404",
      description = "MARKET_ITEM_NOT_FOUND",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  public ApiResponse<MarketItemHistoryResponse> itemHistory(
      @PathVariable @Positive @Max(999_999_999) long itemId,
      @io.swagger.v3.oas.annotations.Parameter(
              description = "기간: 7d, 14d(기본), 30d, 90d, 365d",
              example = "30d")
          @RequestParam(required = false)
          @jakarta.validation.constraints.Pattern(
              regexp = com.loakraken.market.domain.MarketHistoryRange.PATTERN)
          String range) {
    return ApiResponse.of(
        MarketSuccessCode.MARKET_ITEM_HISTORY_SUCCESS,
        MarketItemHistoryResponse.from(
            ranges.itemHistory(
                itemId, com.loakraken.market.domain.MarketHistoryRange.parse(range))));
  }

  @GetMapping("/options")
  @Operation(
      summary = "거래소 검색 옵션 조회",
      description =
          "공식 카테고리·하위 카테고리·등급·티어·직업 목록입니다. 기본 캐시는 10분이며 observedAt은 원래 수집 시각입니다. 가격 검색 시 자동으로 선행 호출하지 않습니다.")
  public ApiResponse<MarketOptionsResponse> options() {
    return ApiResponse.of(
        MarketSuccessCode.MARKET_OPTIONS_SUCCESS, MarketOptionsResponse.from(service.options()));
  }

  @PostMapping(value = "/material-quotes", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "재료 구매 견적 계산",
      description =
          "필요·보유 수량과 선택한 공식 묶음 가격으로 계산합니다. 최대 10개 항목의 검색 페이지를 캐시·공유 호출 예산 안에서 순차 조회합니다. "
              + "미계산 항목이 있으면 complete=false와 totalCostGold=null입니다. 재련 기대 비용·매물 수량 보장·자동 구매는 제공하지 않습니다.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "415",
      description = "UNSUPPORTED_MEDIA_TYPE",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  public ApiResponse<MaterialQuoteResponse> materialQuote(
      @Valid @RequestBody MaterialQuoteRequest request) {
    return ApiResponse.of(
        MarketSuccessCode.MATERIAL_QUOTE_SUCCESS,
        MaterialQuoteResponse.from(quotes.quote(request.toCommand())));
  }

  @PostMapping(value = "/material-prices", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "재료 이름별 1개당 시세",
      description =
          "재료 이름(최대 20개)마다 이름이 정확히 같은 거래소 상품을 찾아 선택한 기준 가격 ÷ 묶음 수로 1개당 골드를 계산합니다. "
              + "공식 거래소에서 사고팔 수 없는 품목은 검색하지 않고 UNTRADEABLE입니다. "
              + "그 밖에는 먼저 서버 예열 시세(T4 재련 재료·추가 재료, 생활·전투 용품 분류 전체)에서 찾고, 없으면 강화 재료 → 생활 → 전투 용품 분류 현재 판매 목록(분류마다 최대 3페이지)을 검색합니다. 예열로 다 받은 분류는 다시 검색하지 않고, 끝까지 찾아 없던 이름은 1시간 동안 다시 찾지 않습니다(NOT_FOUND). "
              + "운명의 파편은 운명의 파편 주머니(소 1,000·중 2,000·대 3,000개, 공식 Tooltip)를 파편 1개당 가격으로 바꿔 가장 싼 주머니를 고릅니다. "
              + "예열 시세에 없는 이름이 있는 요청은 클라이언트당 분당 재료 시세 한도에 한 번 세고(넘으면 429 CLIENT_RATE_LIMITED), 검색은 요청당 상한까지만 하며 넘거나 공유 호출 예산이 모자라면 그 이름은 PRICE_UNAVAILABLE입니다. "
              + "재련 계획의 재료 이름을 그대로 넣을 수 있습니다.")
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "415",
      description = "UNSUPPORTED_MEDIA_TYPE",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  public ApiResponse<MaterialPriceResponse> materialPrices(
      @Valid @RequestBody MaterialPriceRequest request) {
    return ApiResponse.of(
        MarketSuccessCode.MATERIAL_PRICE_SUCCESS,
        MaterialPriceResponse.from(
            request.priceBasis(),
            unitPrices.requestPrices(request.priceBasis(), request.normalizedNames())));
  }
}
