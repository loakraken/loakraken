package com.loakraken.refining.presentation;

import com.loakraken.common.api.ApiResponse;
import com.loakraken.refining.application.RefiningPlanService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/refining", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "재련", description = "티어 4 장비 재련 기대 비용")
class RefiningController {
  /** 시세 예열 주기보다 짧게(다시 요청하면 그사이 채워졌을 수 있다). */
  static final java.time.Duration RETRY_AFTER = java.time.Duration.ofSeconds(60);

  /** 네 작업의 422 설명(계약 2026-12-08, 웹 계약 파일과 같은 글자). */
  static final String GAME_UPDATE_422 =
      "GAME_UPDATE_UNSUPPORTED: 게임 업데이트로 재련 규칙이 바뀌어 계산하지 않음(2부 대비 스위치가 켜졌을 때만, 기본 꺼짐). 숫자를 내지 않는다";

  private final RefiningPlanService service;
  private final com.loakraken.market.application.RefiningMaterialPriceService materials;
  private final com.loakraken.market.application.MaterialUnitPriceService unitPrices;
  private final org.springframework.core.env.Environment environment;
  private final com.loakraken.refining.domain.AdvancedRefineRules advancedRules;
  private final com.loakraken.refining.application.AdvancedPlanCache advancedCache;
  private final com.loakraken.refining.application.SpecialStoneValueService specialStones;

  RefiningController(
      RefiningPlanService service,
      com.loakraken.market.application.RefiningMaterialPriceService materials,
      com.loakraken.market.application.MaterialUnitPriceService unitPrices,
      org.springframework.core.env.Environment environment,
      com.loakraken.refining.domain.AdvancedRefineRules advancedRules,
      com.loakraken.refining.application.AdvancedPlanCache advancedCache,
      com.loakraken.refining.application.SpecialStoneValueService specialStones) {
    this.service = service;
    this.materials = materials;
    this.unitPrices = unitPrices;
    this.environment = environment;
    this.advancedRules = advancedRules;
    this.advancedCache = advancedCache;
    this.specialStones = specialStones;
  }

  private com.loakraken.common.gamedata.GameEra gameEra =
      com.loakraken.common.gamedata.GameEra.FIRST;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void gameEra(com.loakraken.common.gamedata.GameEra gameEra) {
    this.gameEra = gameEra;
  }

  /**
   * 2부 대비 막기(PM 총괄 12-08): 데이터 시기 2 이상이면 재련 방식이 바뀌어(공지 13608) 지금 규칙으로 계산하지 않는다. 요청 본문 검사(400) 다음,
   * 다른 모든 검사·시세 읽기보다 먼저 422. 시기 1이면 아무것도 하지 않는다(오늘과 같음).
   */
  private void requireFirstEra() {
    if (gameEra.current() >= 2)
      throw new com.loakraken.common.api.BusinessException(
          com.loakraken.refining.application.RefiningErrorCode.GAME_UPDATE_UNSUPPORTED);
  }

  /** 특수 재련 돌파석 가치 스위치(refining.special-stone.enabled, 기본 꺼짐 — 꺼져 있으면 404). 요청마다 읽는다. */
  boolean specialStoneEnabled() {
    return environment.getProperty("refining.special-stone.enabled", Boolean.class, false);
  }

  @PostMapping(value = "/special-stone-values", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "특수 재련 돌파석 1개 가치",
      description =
          "대상(등급·장비·현재 단계)마다 그 단계 일반 재련 기대 비용(회차별 최적, 보장 시도에는 숨결 없음) ÷ 특수 재련 평균 필요량(1회 소모량 ÷ 공식 기본 확률)으로 돌파석 1개 가치를 줍니다. "
              + "재료 값은 서버 시세 캐시(priceBasis)와 사용자 가격(prices, 그 이름만 덮음)을 씁니다(공식 호출 없음). 운명의 업화·팔 보호구·10단계는 1회 소모량 출처가 없어 그 줄이 UNSUPPORTED(SPECIAL_REFINE_UNSOURCED)이고, 시세도 사용자 가격도 없는 재료가 있으면 그 줄은 PRICE_MISSING입니다. "
              + "status는 닫힌 값(OK·UNSUPPORTED·PRICE_MISSING)입니다. 스위치 refining.special-stone.enabled가 꺼져 있으면 404입니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "REFINING_SPECIAL_STONE_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description =
            "INVALID_REQUEST: 대상 0개·29개 이상·같은 대상 두 번, 단계 범위(10~24), 사용자 가격 형식(0~10억, 소수 둘째 자리)·같은 이름 두 번·요청한 단계가 쓰지 않는 이름",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "404",
        description = "스위치가 꺼져 있음",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "422",
        description = GAME_UPDATE_422,
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "409",
        description = "REFINING_PRICE_PENDING: 재련 재료 시세 캐시가 아직 없음(Retry-After 초)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description = "REFINING_SOLVE_BUSY: 최적 풀이 자리가 모두 차 있음(기다리지 않음, Retry-After 초 뒤 다시)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<SpecialStoneValuesResponse> specialStoneValues(
      @Valid @RequestBody SpecialStoneValuesRequest request) {
    requireFirstEra();
    if (!specialStoneEnabled())
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.NOT_FOUND);
    // 시세 캐시가 아예 없으면 409(OPTIMAL과 같음). 사용자 가격만으로 대신 계산하지 않는다.
    if (materials.cached().isEmpty())
      throw new com.loakraken.common.api.BusinessException(
          com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING, RETRY_AFTER);
    var targets =
        request.targets().stream()
            .map(
                t ->
                    new com.loakraken.refining.application.SpecialStoneValueService.Target(
                        t.grade(), t.equipmentType(), t.fromStage()))
            .toList();
    var names = specialStones.names(targets);
    var overrides = new java.util.LinkedHashMap<String, java.math.BigDecimal>();
    if (request.prices() != null)
      for (var price : request.prices()) {
        // 요청한 단계가 쓰지 않는 이름은 400(조용히 버리지 않는다).
        if (!names.contains(price.name()))
          throw new org.springframework.web.server.ResponseStatusException(
              org.springframework.http.HttpStatus.BAD_REQUEST);
        overrides.put(price.name(), price.unitPriceGold());
      }
    var basis = request.effectivePriceBasis();
    var unit = new java.util.LinkedHashMap<String, java.math.BigDecimal>();
    java.time.Instant observedAt = null;
    for (var price : unitPrices.cachedPrices(basis, java.util.List.copyOf(names))) {
      if (overrides.containsKey(price.name()) || price.unitPriceGold() == null) continue;
      unit.put(price.name(), price.unitPriceGold());
      if (price.observedAt() != null
          && (observedAt == null || price.observedAt().isBefore(observedAt)))
        observedAt = price.observedAt();
    }
    unit.putAll(overrides);
    // 사용자 가격이 있으면 따로 둔 풀이 자리·캐시(공유 OPTIMAL 자리·캐시를 붙잡거나 밀어내지 않게, #1099 리뷰 P2).
    var rows = specialStones.values(targets, unit, !overrides.isEmpty());
    return ApiResponse.of(
        RefiningSuccessCode.REFINING_SPECIAL_STONE_SUCCESS,
        SpecialStoneValuesResponse.from(
            basis.name(), observedAt, service.rules().ruleVersion(), specialStones.rules(), rows));
  }

  /** 상급 재련 API 스위치(refining.advanced.enabled, 기본 꺼짐 — 웹 화면이 붙을 때 켠다). 요청마다 읽는다. */
  boolean advancedEnabled() {
    return environment.getProperty("refining.advanced.enabled", Boolean.class, false);
  }

  @PostMapping(value = "/advanced-plans", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "티어 4 상급 재련 기대 비용",
      description =
          "운명의 업화 무기·방어구의 현재 상급 재련 단계부터 목표 단계(1~40)까지 10단계 구간마다 기대 턴(유료·무료·선조·강화 선조), 턴 종류별 숨결·책 선택(기대 비용이 가장 작은 조합), 기대 재료·재련 골드·실링·기대 비용을 계산합니다. "
              + "재료 값은 서버 시세 캐시(1개 즉시 구매 최저가)만 읽습니다(공식 호출 없음). 스펙업 상급 재련 단계 비용과 같은 모델·같은 값입니다. 스위치 refining.advanced.enabled가 꺼져 있으면 400입니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "REFINING_ADVANCED_PLAN_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description =
            "INVALID_REQUEST: 단계 범위(현재 0~39, 목표 1~40, 목표 > 현재), ARM_GUARD, 빠진 값, 스위치가 꺼져 있음. REFINING_ADVANCED_UNCONFIRMED: grade=JEONYUL(운명의 전율 상급 재련 표를 확인하기 전)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "409",
        description = "REFINING_PRICE_PENDING: 기본 재료 시세가 아직 없음(Retry-After 초). 일부만 계산하지 않는다",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "422",
        description = GAME_UPDATE_422,
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "406",
        description = "NOT_ACCEPTABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "415",
        description = "UNSUPPORTED_MEDIA_TYPE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "500",
        description = "INTERNAL_SERVER_ERROR",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<AdvancedRefiningPlanResponse> advancedPlan(
      @Valid @RequestBody AdvancedRefiningPlanRequest request) {
    requireFirstEra();
    if (!advancedEnabled())
      // 400 INVALID_REQUEST(OPTIMAL 스위치와 같은 처리)
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST);
    if (request.grade() != com.loakraken.refining.domain.RefiningRules.Grade.UPHWA)
      throw new com.loakraken.common.api.BusinessException(
          com.loakraken.refining.application.RefiningErrorCode.REFINING_ADVANCED_UNCONFIRMED);
    // 시세 캐시만 읽는다(공식 호출 없음). 기본 재료 시세가 없으면 일부만 계산하지 않는다.
    var prices =
        materials
            .cached()
            .orElseThrow(
                () ->
                    new com.loakraken.common.api.BusinessException(
                        com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING,
                        RETRY_AFTER));
    // 같은 종류·단계·시세 관측 시각이면 다시 풀지 않는다(#1091 코드 리뷰 P2, 켜기 전 조건).
    var result =
        advancedCache.get(
            new com.loakraken.refining.application.AdvancedPlanCache.Key(
                request.ruleType(), request.fromStage(), request.toStage(), prices.observedAt()),
            () ->
                com.loakraken.refining.domain.AdvancedRefineCost.expected(
                    advancedRules,
                    request.ruleType(),
                    request.fromStage(),
                    request.toStage(),
                    name -> prices.unit(name).orElse(null)));
    if (result == null)
      throw new com.loakraken.common.api.BusinessException(
          com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING, RETRY_AFTER);
    return ApiResponse.of(
        RefiningSuccessCode.REFINING_ADVANCED_PLAN_SUCCESS,
        AdvancedRefiningPlanResponse.from(advancedRules, request, result, prices.observedAt()));
  }

  /**
   * OPTIMAL 스위치(refining.optimal.enabled, 기본 꺼짐 — 화면이 v0.3.4에 붙을 때 켠다, 코드 리뷰 10-25). 요청마다 읽는다. 꺼져
   * 있으면 breath=OPTIMAL은 400이다(다른 방식으로 바꿔 계산하면 요청한 것과 다른 방법의 값을 주게 된다).
   */
  boolean optimalEnabled() {
    return environment.getProperty("refining.optimal.enabled", Boolean.class, false);
  }

  @PostMapping(value = "/plans", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "티어 4 재련 기대 비용",
      description =
          "운명의 업화·운명의 전율 무기/방어구의 현재 단계부터 목표 단계(11~25)까지 기대·중앙값·90%·최대 시도 수와 재료·골드를 계산합니다. "
              + "외부 API·DB를 사용하지 않습니다. 단계별 수치는 MIT 라이선스 공개 데이터(고지는 저장소 NOTICE)를 전수 교차 검증한 값이며 공식 표가 아닙니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "REFINING_PLAN_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description =
            "INVALID_REQUEST: 단계 범위·장인의 기운·실패 횟수 오류, useBreath와 breath가 어긋남, OPTIMAL 스위치가 꺼져 있는데 breath=OPTIMAL. REFINING_SUCCESS_RATE_MISMATCH: currentSuccessRate가 첫 단계 기본 확률 × (1 + 0.1 × 실패 0~10) 어느 값과도 같지 않음(숨결·책을 더한 값 등). REFINING_ARTISAN_ENERGY_MISMATCH: 성공 확률로 정한 실패 횟수와 currentArtisanEnergy가 맞지 않음(그 횟수만큼 실패해 쌓일 수 있는 기운 밖)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "409",
        description =
            "REFINING_PRICE_PENDING: breath=OPTIMAL인데 필요한 재료 시세가 아직 없음(Retry-After 초). 다른 방식으로 대신 계산하지 않는다",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "422",
        description = GAME_UPDATE_422,
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description =
            "REFINING_SOLVE_BUSY: breath=OPTIMAL인데 서버의 최적 풀이 자리가 모두 차 있음(기다리지 않음, Retry-After 초 뒤 다시)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "406",
        description = "NOT_ACCEPTABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "415",
        description = "UNSUPPORTED_MEDIA_TYPE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "500",
        description = "INTERNAL_SERVER_ERROR",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<RefiningPlanResponse> plan(@Valid @RequestBody RefiningPlanRequest request) {
    requireFirstEra();
    var prices =
        request.effectiveBreath() == RefiningPlanRequest.Breath.OPTIMAL ? requirePrices() : null;
    return ApiResponse.of(
        RefiningSuccessCode.REFINING_PLAN_SUCCESS, solve(request, prices).response());
  }

  @PostMapping(value = "/plans/total", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "티어 4 재련 여러 부위 합계(가진 재료 빼기)",
      description =
          "부위(1~6개)마다 /plans와 같은 계획을 만들고 화면 합계 한 줄을 준다. 재료마다 모든 부위·단계 기대 수량을 더해 한 번 올린 뒤 가진 수량을 빼고, 남은 수량은 재료 시세 API와 같은 매물·값(priceBasis 기준)으로 통째로 산다고 보고 골드로 바꾼다. "
              + "재련 골드는 모든 단계 골드를 더해 한 번 올린다. 가진 재료는 계획(숨결·책 선택)을 바꾸지 않는다(가진 숨결·책 반영 스위치가 켜져 있으면 OPTIMAL의 무기·방어구 계획은 가진 숨결·책을 반영해 다시 고른다, 응답 ownedPlan). "
              + "재료 값은 서버 캐시만 읽는다(공식 호출 없음, 캐시에 없는 재료는 unpricedMaterials). NONE·MAX는 시세가 없어도 200(골드 칸 null), OPTIMAL 계획 풀이는 /plans와 같이 즉시 구매 최저가로 하고 409·429·400.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "REFINING_PLAN_TOTAL_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description =
            "INVALID_REQUEST: 부위 0개·7개 이상, 단계 범위, 가진 수량 형식, OPTIMAL 스위치가 꺼져 있는데 breath=OPTIMAL. REFINING_SUCCESS_RATE_MISMATCH: 부위 currentSuccessRate가 그 부위 첫 단계 값과 맞지 않음. REFINING_ARTISAN_ENERGY_MISMATCH: 부위 성공 확률과 장인의 기운이 맞지 않음",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "409",
        description = "REFINING_PRICE_PENDING: breath=OPTIMAL인데 재료 시세가 아직 없음(Retry-After 초)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "422",
        description = GAME_UPDATE_422,
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description =
            "REFINING_SOLVE_BUSY: breath=OPTIMAL인데 최적 풀이 자리가 모두 차 있음(기다리지 않음, Retry-After 초 뒤 다시)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<RefiningPlanTotalResponse> total(
      @Valid @RequestBody RefiningPlanTotalRequest request) {
    requireFirstEra();
    var optimal = request.effectiveBreath() == RefiningPlanRequest.Breath.OPTIMAL;
    var prices = optimal ? requirePrices() : null;
    var owned =
        optimal && ownedPlanEnabled()
            ? ownedBreathsAndBooks(request)
            : java.util.Map.<String, Long>of();
    var parts = new java.util.ArrayList<RefiningPlanTotalResponse.Solved>();
    RefiningPlanTotalResponse.OwnedPlan ownedPlan = null;
    if (!owned.isEmpty() && searchable(request, owned))
      ownedPlan = solveOwned(request, prices, owned, parts);
    else {
      for (var part : request.parts()) parts.add(solve(request.toPlanRequest(part), prices));
      if (!owned.isEmpty())
        // 가진 숨결·책을 쓰는 부위가 팔 보호구뿐: 지금 계획 그대로, 반영하지 않았다고 알린다.
        ownedPlan =
            new RefiningPlanTotalResponse.OwnedPlan(
                false,
                request.parts().stream().map(part -> false).toList(),
                null,
                null,
                null,
                false,
                false);
    }
    var basis = request.effectivePriceBasis();
    // 사야 할 골드는 화면과 같은 재료 시세 경로로(캐시만, 검색·공식 호출 없음).
    return ApiResponse.of(
        RefiningSuccessCode.REFINING_PLAN_TOTAL_SUCCESS,
        RefiningPlanTotalResponse.of(
            request.effectiveBreath(),
            basis,
            parts,
            request.owned(),
            names -> unitPrices.cachedPrices(basis, names),
            ownedPlan));
  }

  /**
   * 가진 숨결·책 반영 스위치(refining.optimal.owned.enabled, #799). 정확히 "on"일 때만 켠다(값이 없거나 다른 값이면 꺼짐, 새 계산
   * 화면은 닫힌 채로 시작). 요청마다 읽는다.
   */
  private boolean ownedPlanEnabled() {
    return "on".equals(environment.getProperty("refining.optimal.owned.enabled"));
  }

  /** 가진 재료 가운데 이 요청의 부위·단계가 쓸 수 있는 숨결·책(0보다 많은 것만, 이름 앞뒤 공백 무시, 같은 이름은 더함). */
  private java.util.Map<String, Long> ownedBreathsAndBooks(RefiningPlanTotalRequest request) {
    if (request.owned() == null || request.owned().isEmpty()) return java.util.Map.of();
    var names = new java.util.HashSet<String>();
    for (var part : request.parts()) names.addAll(breathAndBookNames(request, part));
    var owned = new java.util.LinkedHashMap<String, Long>();
    for (var item : request.owned()) {
      var name = item.name().strip();
      if (item.amount() > 0 && names.contains(name)) owned.merge(name, item.amount(), Long::sum);
    }
    return owned;
  }

  /** 부위 하나가 쓸 수 있는 숨결·책 이름(책은 useBook일 때만). */
  private java.util.Set<String> breathAndBookNames(
      RefiningPlanTotalRequest request, RefiningPlanTotalRequest.Part part) {
    var names = new java.util.HashSet<String>();
    if (part.equipmentType()
        == com.loakraken.refining.domain.RefiningRules.EquipmentType.ARM_GUARD) {
      if (service.vambrace() == null) return names;
      for (int target = part.fromStage() + 1; target <= part.toStage(); target++)
        for (var breath : service.vambrace().stage(target).breaths()) names.add(breath.name());
      return names;
    }
    var track = service.rules().track(part.grade(), part.equipmentType());
    boolean useBook = request.useBook() == null || request.useBook();
    for (int target = part.fromStage() + 1; target <= part.toStage(); target++) {
      var rule = track.stage(target);
      if (rule.breath() != null) names.add(rule.breath().name());
      if (useBook && rule.book() != null) names.add(rule.book().name());
    }
    return names;
  }

  /** 다시 고를 무기·방어구 부위가 가진 숨결·책을 하나라도 쓰는지. */
  private boolean searchable(RefiningPlanTotalRequest request, java.util.Map<String, Long> owned) {
    for (var part : request.parts())
      if (part.equipmentType()
              != com.loakraken.refining.domain.RefiningRules.EquipmentType.ARM_GUARD
          && breathAndBookNames(request, part).stream().anyMatch(owned::containsKey)) return true;
    return false;
  }

  /** 가진 숨결·책을 반영해 모든 부위를 함께 푼다(#799). 값이 모자라면 409. parts에 부위별 풀이를 채우고 응답의 ownedPlan을 준다. */
  private RefiningPlanTotalResponse.OwnedPlan solveOwned(
      RefiningPlanTotalRequest request,
      com.loakraken.market.application.RefiningMaterialPriceService.Prices prices,
      java.util.Map<String, Long> owned,
      java.util.List<RefiningPlanTotalResponse.Solved> parts) {
    var requests = new java.util.ArrayList<RefiningPlanRequest>();
    var starts = new java.util.ArrayList<RefiningPlanResponse.StartFailures>();
    var search = new java.util.ArrayList<RefiningPlanService.OwnedPart>();
    for (var part : request.parts()) {
      var planRequest = request.toPlanRequest(part);
      var start = startFailures(planRequest);
      requests.add(planRequest);
      starts.add(start);
      search.add(
          new RefiningPlanService.OwnedPart(
              planRequest.grade(),
              planRequest.equipmentType(),
              planRequest.toOptions(start.count())));
    }
    var outcome = service.ownedOptimal(search, prices.unitPrices(), owned);
    if (outcome == null)
      throw new com.loakraken.common.api.BusinessException(
          com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING, RETRY_AFTER);
    var appliedTo = new java.util.ArrayList<Boolean>();
    for (int i = 0; i < requests.size(); i++) {
      var planRequest = requests.get(i);
      var optimal = outcome.plans().get(i);
      appliedTo.add(
          planRequest.equipmentType()
              != com.loakraken.refining.domain.RefiningRules.EquipmentType.ARM_GUARD);
      parts.add(
          new RefiningPlanTotalResponse.Solved(
              RefiningPlanResponse.from(
                  service.rules(),
                  service.growthCosts(),
                  service.vambrace(),
                  planRequest.grade(),
                  planRequest.equipmentType(),
                  planRequest,
                  optimal.plan(),
                  optimal.stages(),
                  prices.observedAt(),
                  starts.get(i)),
              optimal.plan(),
              optimal.stages()));
    }
    long cost = (long) Math.ceil(outcome.costGold() - 1e-9);
    long today = (long) Math.ceil(outcome.todayCostGold() - 1e-9);
    return new RefiningPlanTotalResponse.OwnedPlan(
        true,
        appliedTo,
        cost,
        today,
        Math.max(0, today - cost),
        outcome.changed(),
        outcome.cutShort());
  }

  /** OPTIMAL에 쓸 시세. 스위치가 꺼져 있으면 400, 시세가 없으면 409(다른 방식으로 바꿔 계산하지 않는다). */
  private com.loakraken.market.application.RefiningMaterialPriceService.Prices requirePrices() {
    if (!optimalEnabled())
      // 400 INVALID_REQUEST(새 오류 코드 없음, 다른 400과 같은 처리)
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.BAD_REQUEST);
    // 시세 캐시만 읽는다(공식 호출 없음). 시세가 없으면 숨결 없음·최대로 바꿔 계산하지 않는다.
    return materials
        .cached()
        .orElseThrow(
            () ->
                new com.loakraken.common.api.BusinessException(
                    com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING,
                    RETRY_AFTER));
  }

  /** 첫 단계 실패 횟수: 요청 값, 없으면 현재 성공 확률로 정한 값(맞는 값이 없으면 400), 둘 다 없으면 0. */
  private RefiningPlanResponse.StartFailures startFailures(RefiningPlanRequest request) {
    if (!request.failuresFromSuccessRate())
      return new RefiningPlanResponse.StartFailures(
          request.currentFailedAttempts() == null ? 0 : request.currentFailedAttempts(), "REQUEST");
    return new RefiningPlanResponse.StartFailures(
        service.failuresFromSuccessRate(
            request.grade(),
            request.equipmentType(),
            request.fromStage() + 1,
            RefiningPlanRequest.onHundredths(request.currentSuccessRate())
                ? request.currentSuccessRate().movePointRight(2).intValueExact()
                // 0.01% 단위가 아닌 값(3.305)은 어느 단계 값과도 같지 않다(성공 확률 불일치).
                : -1,
            request.currentArtisanEnergy() == null
                ? 0
                : request.currentArtisanEnergy().movePointRight(2).intValueExact()),
        "SUCCESS_RATE");
  }

  /** 한 부위 계획. OPTIMAL이면 prices로 풀고(값이 모자라면 409), 아니면 시세 없이 계산한다. */
  private RefiningPlanTotalResponse.Solved solve(
      RefiningPlanRequest request,
      com.loakraken.market.application.RefiningMaterialPriceService.Prices prices) {
    var start = startFailures(request);
    var options = request.toOptions(start.count());
    if (request.effectiveBreath() == RefiningPlanRequest.Breath.OPTIMAL) {
      var optimal =
          service.optimal(request.grade(), request.equipmentType(), options, prices.unitPrices());
      if (optimal == null)
        throw new com.loakraken.common.api.BusinessException(
            com.loakraken.refining.application.RefiningErrorCode.REFINING_PRICE_PENDING,
            RETRY_AFTER);
      return new RefiningPlanTotalResponse.Solved(
          RefiningPlanResponse.from(
              service.rules(),
              service.growthCosts(),
              service.vambrace(),
              request.grade(),
              request.equipmentType(),
              request,
              optimal.plan(),
              optimal.stages(),
              prices.observedAt(),
              start),
          optimal.plan(),
          optimal.stages());
    }
    var plan = service.plan(request.grade(), request.equipmentType(), options);
    return new RefiningPlanTotalResponse.Solved(
        RefiningPlanResponse.from(
            service.rules(),
            service.growthCosts(),
            service.vambrace(),
            request.grade(),
            request.equipmentType(),
            request,
            plan,
            start),
        plan,
        null);
  }
}
