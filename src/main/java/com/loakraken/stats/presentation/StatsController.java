package com.loakraken.stats.presentation;

import com.loakraken.common.api.ApiResponse;
import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.application.StatsPort;
import com.loakraken.stats.application.StatsQueryService;
import com.loakraken.stats.domain.ClassEngravingCatalog;
import com.loakraken.stats.domain.StatsRules.Metric;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Validated
@Tag(
    name = "통계·랭킹",
    description =
        "LOAKraken이 관측·수집한 캐릭터로 만든 통계와 랭킹입니다(stats-v1). 게임 전체 인구가 아닙니다. 공식 API를 부르지 않고 조건별로 10분 캐시합니다.")
public class StatsController {
  private static final String ERRORS =
      "400 INVALID_REQUEST·STATS_INVALID_RANGE·STATS_TOO_MANY_BINS, 503 STATS_UNAVAILABLE";
  private final StatsQueryService stats;
  private final ClassEngravingCatalog classEngravings;

  private final GameEra gameEra;

  /** 데이터 시기 설명(2부 대비 12-04). */
  static final String ERA_NOTE =
      "데이터 시기(era)가 다른 날짜는 섞지 않습니다: 기본은 지금 시기의 날짜만이고, era로 지난 시기를 따로 읽습니다. 응답 era는 요청한 시기입니다. ";

  static final String ERA_PARAM = "읽을 데이터 시기(1 개편 전, 2 2부부터). 없으면 지금 시기. 숫자만, 1..지금 시기가 아니면 400.";

  public StatsController(
      StatsQueryService stats, ClassEngravingCatalog classEngravings, GameEra gameEra) {
    this.stats = stats;
    this.classEngravings = classEngravings;
    this.gameEra = gameEra;
  }

  @GetMapping(value = "/api/v1/stats/summary", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "통계 요약",
      description = "표본 수, 평균·중앙값 아이템 레벨, 전투력 중앙값·상위 10% 기준선, 딜러:서포터, 4티어 보석 평균 레벨. " + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsSummaryResponse> summary(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_SUMMARY_SUCCESS,
        StatsResponses.StatsSummaryResponse.from(stats.summary(filter.toConditions())));
  }

  @GetMapping(value = "/api/v1/stats/classes", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "직업별 통계",
      description = "직업별 인원·비율, 서포터 비율(겸용 직업), 평균 레벨, 보석, 전투력 분위수(p10~p90). 인원 많은 순. " + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsClassesResponse> classes(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_CLASSES_SUCCESS,
        StatsResponses.StatsClassesResponse.from(stats.classes(filter.toConditions())));
  }

  @GetMapping(value = "/api/v1/stats/class-engravings", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "직업 각인별 통계",
      description =
          "직업별 통계를 직업 각인(마지막으로 관측한 장비의 아크 패시브 칭호)까지 나눈 표. 행 값은 직업별 통계와 같고, 직업 각인을 모르는 캐릭터는 직업별 미확인 수로 줍니다. 필터는 직업별 통계와 같습니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsClassEngravingTableResponse> classEngravingTable(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_CLASSES_SUCCESS,
        StatsResponses.StatsClassEngravingTableResponse.from(
            stats.classEngravingTable(filter.toConditions())));
  }

  @GetMapping(
      value = "/api/v1/stats/best-combat-power",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "최고 전투력 통계",
      description =
          "캐릭터마다 관측 이력 전체에서 가장 높았던 전투력(랭킹 bestCombatPower와 같음)의 전체·직업별 인원·평균·최고·분위수(p10~p90, p50 = 중앙값)입니다. "
              + "모집단은 다른 통계와 같고(처리정지 캐릭터 없음) 그 가운데 최고 전투력이 있는 캐릭터만 셉니다. combatPowerMin·Max 필터는 지금 전투력에 걸립니다. "
              + "표본 30 미만인 칸(전체 포함)은 mean·max·percentiles가 null이고 count·sampleStatus만 있습니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsBestCombatPowerResponse> bestCombatPower(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_BEST_COMBAT_POWER_SUCCESS,
        StatsResponses.StatsBestCombatPowerResponse.from(
            stats.bestCombatPower(filter.toConditions())));
  }

  @GetMapping(value = "/api/v1/stats/servers", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(summary = "서버별 통계", description = "서버별 인원·비율, 아이템 레벨·전투력 중앙값. " + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsServersResponse> servers(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_SERVERS_SUCCESS,
        StatsResponses.StatsServersResponse.from(stats.servers(filter.toConditions())));
  }

  @GetMapping(value = "/api/v1/stats/distribution", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "분포와 백분위",
      description =
          "아이템 레벨 또는 전투력 히스토그램. 기본 구간 폭은 아이템 레벨 10, 전투력 100이며 구간은 최대 300개입니다. percentileOf를 주면 그 값이 상위 몇 %인지 함께 줍니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsDistributionResponse> distribution(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter,
      @Parameter(description = "COMBAT_POWER 또는 ITEM_LEVEL") @RequestParam Metric metric,
      @Parameter(description = "구간 폭")
          @RequestParam(required = false)
          @DecimalMin("0.01")
          @DecimalMax("100000")
          BigDecimal width,
      @Parameter(description = "백분위를 알고 싶은 값(예: 내 전투력)")
          @RequestParam(required = false)
          @DecimalMin("0")
          @DecimalMax("100000")
          BigDecimal percentileOf) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_DISTRIBUTION_SUCCESS,
        StatsResponses.StatsDistributionResponse.from(
            stats.distribution(filter.toConditions(), metric, width, percentileOf)));
  }

  @GetMapping(value = "/api/v1/stats/gem-levels", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "보석 레벨 분포",
      description =
          "4티어 보석 평균 레벨 분포: '5 미만', 5.0~9.5(0.5 단위), 10.0. 구간 수의 합은 보석을 관측한 표본(gemSample)이며 모집단보다 작을 수 있습니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsGemLevelsResponse> gemLevels(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_GEM_LEVELS_SUCCESS,
        StatsResponses.StatsGemLevelsResponse.from(stats.gemLevels(filter.toConditions())));
  }

  @GetMapping(
      value = "/api/v1/stats/level-combat-power",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "레벨별 전투력",
      description = "아이템 레벨 5 단위 구간마다 전투력이 있는 캐릭터 수와 전투력 중앙값. 중앙값은 그 구간이 30명 이상일 때만 줍니다. " + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsLevelCombatPowerResponse> levelCombatPower(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.STATS_LEVEL_COMBAT_POWER_SUCCESS,
        StatsResponses.StatsLevelCombatPowerResponse.from(
            stats.levelCombatPower(filter.toConditions())));
  }

  @GetMapping(
      value = "/api/v1/stats/class-share-trend",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "직업 비율 추이",
      description =
          "일별 스냅숏(매일 03:10 KST, 랭킹·통계 기본 조건)으로 센 직업별 인원과 비율의 추이입니다. 전체 서버만 줍니다(서버별 칸 없음). 1~4명 칸은 비우고(null), 비율의 분모는 보이는 칸의 합입니다. 만든 날만 있습니다. 처리정지 목록이 바뀌면 그 전에 만든 날은 빠집니다. "
              + ERA_NOTE
              + "400 INVALID_REQUEST(days가 7~365 밖, era 값), 503 STATS_UNAVAILABLE")
  @StandardErrors
  public ApiResponse<StatsResponses.StatsClassShareTrendResponse> classShareTrend(
      @Parameter(description = "기간(일, 오늘 포함, 7~365)")
          @RequestParam(required = false)
          @Min(7)
          @Max(365)
          Integer days,
      @Parameter(description = ERA_PARAM) @RequestParam(required = false) String era) {
    int gameEra = this.gameEra.requested(era);
    return ApiResponse.of(
        StatsSuccessCode.STATS_CLASS_SHARE_TREND_SUCCESS,
        StatsResponses.StatsClassShareTrendResponse.from(
            stats.classShareTrend(days == null ? 30 : days, gameEra)));
  }

  @GetMapping(value = "/api/v1/stats/snapshots", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "기준일 목록",
      description =
          "latest(마지막 집계)와 그 뒤 일별 스냅숏 날짜(KST, 최신순, 최대 35개, 만든 날만)입니다. 일별 날짜의 population은 그날 직업 비율 분모입니다. 503 STATS_UNAVAILABLE")
  @StandardErrors
  public ApiResponse<StatsResponses.StatsSnapshotsResponse> snapshots() {
    return ApiResponse.of(
        StatsSuccessCode.STATS_SNAPSHOTS_SUCCESS,
        StatsResponses.StatsSnapshotsResponse.from(stats.snapshots()));
  }

  @GetMapping(value = "/api/v1/rankings", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "랭킹",
      description =
          "전투력 또는 아이템 레벨 순위. 서버·직업·역할 등 필터로 범위를 정합니다. 동률은 같은 순위입니다. 50개 단위 페이지, 최대 10,000위까지. "
              + "classEngraving(직업 각인)을 주면 마지막으로 관측한 장비의 직업 각인이 그 값인 캐릭터만 순위·모집단(meta.population)에 넣습니다. "
              + "className과 함께만 받고, 그 직업의 직업 각인(GET /api/v1/rankings/class-engravings)이 아니면 400 INVALID_REQUEST입니다. "
              + "className을 여러 번 주면(className=A&className=B) 그 직업들 안에서 순위를 매깁니다(직업군). 이때 모두 알려진 직업이어야 하고(아니면 400 INVALID_REQUEST) classEngraving은 받지 않습니다(400). meta.conditions.classNames에 정렬한 목록이 있고 className은 null입니다. "
              + "guild(길드 이름, 대소문자 구분 없음)는 server와 함께만 받고(아니면 400 INVALID_REQUEST) 그 길드 캐릭터만 순위에 넣으며, 이때 행마다 guildName이 붙습니다. 캐릭터의 길드는 마지막으로 조회·수집한 때의 공식 프로필 값입니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsRankingResponse> rankings(
      @Valid @ModelAttribute @ParameterObject RankingFilterRequest filter,
      @Parameter(description = "COMBAT_POWER(기본) 또는 ITEM_LEVEL") @RequestParam(required = false)
          Metric metric,
      @Parameter(description = "1부터") @RequestParam(required = false) @Min(1) @Max(201)
          Integer page,
      @Parameter(description = "페이지 크기(기본 50, 최대 100)")
          @RequestParam(required = false)
          @Min(1)
          @Max(100)
          Integer size,
      @Parameter(description = "직업 각인(공식 아크 패시브 칭호). className 필요. 공백은 비교하지 않습니다")
          @RequestParam(required = false)
          @Size(max = 32)
          String classEngraving) {
    // 직업은 여러 개를 받을 수 있다(직업군 필터). 둘 이상이면 알려진 직업(직업 각인 목록의 직업)만, 하나면 지금과 같다.
    var conditions = filter.toConditions(classEngravings.classes().keySet());
    String engraving = null;
    if (classEngraving != null)
      // 빈 값·공백뿐, 직업 없음(직업 여러 개도 여기), 그 직업의 직업 각인 목록 밖이면 400 INVALID_REQUEST(새 오류 코드 없음, #618).
      engraving =
          classEngravings
              .canonical(conditions.className(), classEngraving)
              .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST));
    return ApiResponse.of(
        StatsSuccessCode.RANKING_SUCCESS,
        StatsResponses.StatsRankingResponse.from(
            stats.ranking(
                conditions,
                metric == null ? Metric.COMBAT_POWER : metric,
                page == null ? 1 : page,
                size == null ? 50 : size,
                engraving)));
  }

  @GetMapping(
      value = "/api/v1/rankings/class-engravings",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "랭킹 직업 각인 선택지",
      description =
          "직업의 직업 각인(랭킹 classEngraving에 넣을 수 있는 값) 목록과, 랭킹과 같은 조건 모집단에서 마지막으로 관측한 장비의 직업 각인이 그 값인 캐릭터 수입니다. "
              + "className이 필요하고 모르는 직업이면 400 INVALID_REQUEST입니다. 집계를 못 하면 count·unknown은 null입니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsClassEngravingsResponse> classEngravings(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    var conditions = filter.toConditions();
    var names = classEngravings.of(conditions.className());
    if (names.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return ApiResponse.of(
        StatsSuccessCode.RANKING_SUCCESS,
        StatsResponses.StatsClassEngravingsResponse.from(stats.classEngravings(conditions, names)));
  }

  @GetMapping(value = "/api/v1/rankings/bracelets", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "팔찌 효율 랭킹",
      description =
          "팔찌 효율 % 순위. 값의 정의는 ruleVersion으로 구분합니다: combat-power-sim-*는 지금 전투력이 팔찌를 뺀 전투력보다 몇 % 높은지, "
              + "bracelet-real-*는 캐릭터 응답 braceletEfficiency.real.percent와 같은 값(팔찌 실 효율)입니다. "
              + "캐릭터 검색으로 장비를 관측한 딜러의 계산된 값만, 지금 계산 규칙 버전 값만 셉니다. 필터·페이지는 전투력 랭킹과 같습니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsEfficiencyRankingResponse> braceletRanking(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter,
      @Parameter(description = "1부터") @RequestParam(required = false) @Min(1) @Max(201)
          Integer page,
      @Parameter(description = "페이지 크기(기본 50, 최대 100)")
          @RequestParam(required = false)
          @Min(1)
          @Max(100)
          Integer size) {
    return efficiency(filter, StatsPort.EfficiencyKind.BRACELET, page, size);
  }

  @GetMapping(value = "/api/v1/rankings/ark-grid-gems", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "젬 효율 랭킹",
      description =
          "아크 그리드 젬 효율 % 순위. 값의 정의는 ruleVersion으로 구분합니다: ark-grid-efficiency-*는 젬 옵션 합계 효율(지금 전투력이 젬 옵션을 모두 뺀 "
              + "전투력보다 몇 % 높은지, 코어 제외), ark-grid-real-*는 캐릭터 응답 arkGridEfficiency.real.percent와 같은 값(젬 실 효율)입니다. "
              + "캐릭터 검색으로 장비를 관측한 딜러의 계산된 값만, 지금 계산 규칙 버전 값만 셉니다. 필터·페이지는 전투력 랭킹과 같습니다. "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsEfficiencyRankingResponse> arkGridGemRanking(
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter,
      @Parameter(description = "1부터") @RequestParam(required = false) @Min(1) @Max(201)
          Integer page,
      @Parameter(description = "페이지 크기(기본 50, 최대 100)")
          @RequestParam(required = false)
          @Min(1)
          @Max(100)
          Integer size) {
    return efficiency(filter, StatsPort.EfficiencyKind.ARK_GRID_GEM, page, size);
  }

  private ApiResponse<StatsResponses.StatsEfficiencyRankingResponse> efficiency(
      StatsFilterRequest filter, StatsPort.EfficiencyKind kind, Integer page, Integer size) {
    return ApiResponse.of(
        StatsSuccessCode.RANKING_SUCCESS,
        StatsResponses.StatsEfficiencyRankingResponse.from(
            stats.efficiencyRanking(
                filter.toConditions(), kind, page == null ? 1 : page, size == null ? 50 : size)));
  }

  @GetMapping(value = "/api/v1/characters/rank", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "캐릭터 순위",
      description =
          "전투력·아이템 레벨 각각의 전체·서버·직업 순위와 상위 %, 티어(TOP1|TOP5|TOP10|TOP25|TOP50|REST). LOAKraken에 기록된 값 기준이라 캐릭터를 먼저 검색하면 최신 값으로 계산됩니다. "
              + "404 STATS_CHARACTER_NOT_OBSERVED, "
              + ERRORS)
  @StandardErrors
  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "404",
      description = "STATS_CHARACTER_NOT_OBSERVED",
      content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  public ApiResponse<StatsResponses.StatsCharacterRankResponse> characterRank(
      @Parameter(description = "캐릭터명")
          @RequestParam
          @NotBlank
          @Size(max = 64)
          @Pattern(regexp = "[\\p{L}\\p{N}]+")
          String characterName,
      @Valid @ModelAttribute @ParameterObject StatsFilterRequest filter) {
    return ApiResponse.of(
        StatsSuccessCode.CHARACTER_RANK_SUCCESS,
        StatsResponses.StatsCharacterRankResponse.from(
            stats.characterRank(characterName.strip(), filter.toConditions())));
  }

  @GetMapping(
      value = "/api/v1/characters/rank-history",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "캐릭터 순위 기록",
      description =
          "일별 스냅숏(매일 03:10 KST, 랭킹 기본 조건)에 남은 이 캐릭터의 날짜별 전체·서버·직업 순위입니다(오늘 포함 "
              + StatsQueryService.RANK_HISTORY_DAYS
              + "일, 날짜순, 만든 날만). 처리정지 목록이 바뀌면 그 전에 만든 날은 반영될 때까지 빠집니다. 모르는 캐릭터·처리정지 캐릭터·기록이 없는 캐릭터는 모두 같은 빈 목록(200)입니다. "
              + ERA_NOTE
              + "400 INVALID_REQUEST(이름·서버 빠짐·형식, metric 값, era 값), "
              + ERRORS)
  @StandardErrors
  public ApiResponse<StatsResponses.StatsRankHistoryResponse> characterRankHistory(
      @Parameter(description = "캐릭터명", required = true)
          @RequestParam
          @NotBlank
          @Size(max = 64)
          @Pattern(regexp = "[\\p{L}\\p{N}]+")
          String characterName,
      @Parameter(description = "서버명", required = true)
          @RequestParam
          @NotBlank
          @Size(max = 64)
          @Pattern(regexp = "[\\p{L}\\p{N}]+")
          String serverName,
      @Parameter(description = "COMBAT_POWER(기본) 또는 ITEM_LEVEL") @RequestParam(required = false)
          Metric metric,
      @Parameter(description = ERA_PARAM) @RequestParam(required = false) String era) {
    int gameEra = this.gameEra.requested(era);
    return ApiResponse.of(
        StatsSuccessCode.CHARACTER_RANK_HISTORY_SUCCESS,
        StatsResponses.StatsRankHistoryResponse.from(
            stats.characterRankHistory(
                characterName.strip(),
                serverName.strip(),
                metric == null ? Metric.COMBAT_POWER : metric,
                gameEra)));
  }

  @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
  @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "조회 성공"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST, STATS_INVALID_RANGE 또는 STATS_TOO_MANY_BINS",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "503",
        description = "STATS_UNAVAILABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  @interface StandardErrors {}
}
