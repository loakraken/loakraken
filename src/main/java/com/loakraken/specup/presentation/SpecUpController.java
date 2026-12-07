package com.loakraken.specup.presentation;

import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.common.api.ApiResponse;
import com.loakraken.common.api.NullableResponse;
import com.loakraken.common.api.OptionalResponse;
import com.loakraken.common.api.ResponseContracts;
import com.loakraken.common.api.SuccessCode;
import com.loakraken.specup.application.SpecUpGoalService;
import com.loakraken.specup.application.SpecUpService;
import com.loakraken.specup.domain.FreeCurrency;
import com.loakraken.specup.domain.SpecUpCost;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 스펙업 가이드(#315). 플래그(spec-up.enabled, 기본 꺼짐)가 꺼져 있어도 경로는 있고 SPEC_UP_DISABLED(404)를 준다(PM-프론트 16:27
 * ⑦: 캐시 없음과 구분). 공식 호출은 없다.
 */
@RestController
@Validated
@Tag(name = "캐릭터", description = "캐릭터 검색 및 전투정보 조회")
public class SpecUpController {
  private final SpecUpService specUp;
  private final SpecUpGoalService goals;

  public SpecUpController(SpecUpService specUp, SpecUpGoalService goals) {
    this.specUp = specUp;
    this.goals = goals;
  }

  @GetMapping(value = "/api/v1/characters/spec-up", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "스펙업 가이드(공식 호출 없음)",
      description =
          "캐릭터 캐시의 현재 세팅에서 후보 업그레이드마다 전투력 시뮬레이터를 변화 하나로 돌린 Δ전투력, 시세 캐시로 구한 비용, 1만 골드당 전투력을 줍니다. 후보끼리 Δ를 더하지 않습니다. "
              + "계산식이 확정되지 않은 후보도 status=UNSUPPORTED와 reasonCode·reason(같은 코드는 같은 문장)으로 남깁니다. "
              + "limit은 OK 후보에만 적용하고(total = 자르기 전 OK 후보 수), UNSUPPORTED는 모두 뒤에 붙습니다. "
              + "cost.status: OK(금액 있음)·PENDING(시세 칸을 아직 받지 못함)·UNKNOWN(비용 근거 없음). 보석 비용은 목표 레벨 즉시 구매 최저가 − 지금 보석 즉시 구매 최저가(판매 수수료는 빼지 않음, 귀속이면 빼지 않음)입니다. "
              + "sort=KRAKEN이면 후보마다 크라켄 점수 엔진으로 Δ크라켄 점수(적용 뒤 점수 − 지금 점수, 반올림 전 값의 차를 소수 둘째 자리로)를 내고 10만 골드당 점수 내림차순으로 정렬합니다(비용 모름은 Δ 순, 그 밖은 효율 순). "
              + "점수를 낼 수 없으면(서포터·점수 꺼짐·입력 없음) 효율 순으로 정렬하고 krakenSortUnavailableReason에 이유를 줍니다. "
              + "includeCooldownGems를 주지 않으면 KRAKEN은 작열(쿨) 보석 후보를 빼고 다른 정렬은 넣으며, 실제로 적용한 값은 cooldownGemsIncluded입니다. "
              + "kind·status·cost.status·reasonCode·sort·gemType·krakenSortUnavailableReason은 문자열이며 값이 늘 수 있습니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "SPEC_UP_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST: 캐릭터명·sort·limit 형식",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "404",
        description =
            "SPEC_UP_DISABLED: 기능이 꺼져 있음(메뉴 숨김) · CHARACTER_NOT_CACHED: 캐릭터를 먼저 검색해야 함(처리정지 목록 포함)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description =
            "SPEC_UP_LIST_BUSY: 목록을 새로 만들 계산 자리가 없음(이 클라이언트가 이미 계산 중이거나 인스턴스 자리가 잠깐 기다려도 비지 않음, Retry-After 초 뒤 다시). 같은 입력의 목록을 다른 요청이 만드는 중이면 그 결과도 같은 시간까지만 기다림. 만든 목록은 60초 캐시(연마 시세를 채우는 중인 목록은 두지 않음)라 되풀이 요청에는 보통 나오지 않음 · CLIENT_RATE_LIMITED: 요청이 많음",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "503",
        description = "CHARACTER_STORAGE_UNAVAILABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<SpecUpResponse> guide(
      @Parameter(description = "캐릭터명", required = true)
          @RequestParam
          @Size(min = 1, max = 16)
          @Pattern(regexp = "\\s*[\\p{L}\\p{N}]+\\s*")
          String characterName,
      @Parameter(
              description =
                  "EFFICIENCY(기본, 1만 골드당 전투력), DELTA(Δ전투력) 또는 KRAKEN(10만 골드당 Δ크라켄 점수). DELTA 목록에는 어빌리티 스톤 99·109·1010돌 줄이 없다")
          @RequestParam(required = false)
          @Pattern(regexp = "EFFICIENCY|DELTA|KRAKEN")
          String sort,
      @Parameter(description = "순위 후보 최대 개수(기본 20, 최대 200 — 연마·스톤·카르마 줄까지 모두 보려면 크게)")
          @RequestParam(required = false)
          @Min(1)
          @Max(200)
          Integer limit,
      @Parameter(description = "작열(쿨) 보석 후보를 넣을지. 주지 않으면 KRAKEN은 빼고 다른 정렬은 넣음")
          @RequestParam(required = false)
          Boolean includeCooldownGems,
      @Parameter(description = FREE_CURRENCIES_DESCRIPTION)
          @RequestParam(required = false)
          @Pattern(regexp = FREE_CURRENCIES_PATTERN)
          String freeCurrencies) {
    var free = freeCurrencies(freeCurrencies);
    var guide =
        specUp.guide(
            characterName,
            sort == null ? SpecUpService.Sort.EFFICIENCY : SpecUpService.Sort.valueOf(sort),
            limit == null ? 20 : limit,
            includeCooldownGems,
            free);
    return ApiResponse.of(
        SpecUpSuccessCode.SPEC_UP_SUCCESS, SpecUpResponse.from(guide).withFreeCurrencies(free));
  }

  /** 0골드로 셀 재련 재료 묶음(#1157) 이름 하나. */
  static final String FREE_CURRENCY =
      "SHARD|LAVA_BREATH|GLACIER_BREATH|BOOK|FUSION|DESTRUCTION|GUARDIAN|LEAPSTONE";

  /** 쉼표로 나눈 1~8개(빈칸 없음). 모르는 값·형식은 400. 같은 값 두 번은 {@link #freeCurrencies(String)}가 400. */
  static final String FREE_CURRENCIES_PATTERN =
      "(" + FREE_CURRENCY + ")(,(" + FREE_CURRENCY + ")){0,7}";

  static final String FREE_CURRENCIES_DESCRIPTION =
      "0골드로 셀 재련 재료 묶음(가진 재료, 쉼표로 나눔, 최대 8개, 같은 값 두 번·모르는 값은 400): SHARD(운명의 파편)·LAVA_BREATH(용암의 숨결)·GLACIER_BREATH(빙하의 숨결)·BOOK(재련 책 야금술·재봉술)·FUSION(아비도스 융화 재료·상급)·DESTRUCTION(운명의 파괴석·결정)·GUARDIAN(운명의 수호석·결정)·LEAPSTONE(운명의 돌파석·위대한). 일반 재련·상급 재련·팔 보호구 비용에서 그 재료 1개 값만 0으로 세고(시세가 없던 재료도 0), 골드와 보석·연마·각인서 시세는 그대로. 비용·효율·순서가 그 값으로 다시 계산된다. 주지 않으면 지금과 같다. 값은 나중에 늘 수 있다";

  /** 같은 값이 두 번이면 400. 없으면 빈 집합. */
  static Set<FreeCurrency> freeCurrencies(String value) {
    if (value == null) return Set.of();
    var names = value.split(",");
    var free = EnumSet.noneOf(FreeCurrency.class);
    for (var name : names) free.add(FreeCurrency.valueOf(name));
    // 같은 값 두 번: 형식 검사와 같은 400 INVALID_REQUEST(입력을 되돌려 보이지 않음).
    if (free.size() != names.length)
      throw new jakarta.validation.ConstraintViolationException(
          "freeCurrencies에 같은 값이 두 번 있습니다.", Set.of());
    return Set.copyOf(free);
  }

  @GetMapping(
      value = "/api/v1/characters/spec-up/goal",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "스펙업 목표 경로(공식 호출 없음)",
      description =
          "목표 전투력에 닿을 때까지 지금 상태에서 항목마다 다음 한 단계를 만들고, 효율 순(1만 골드당 전투력, 비용을 모르는 단계는 그 뒤에 Δ전투력 순)으로 가장 앞의 단계를 적용하기를 되풀이한 경로를 줍니다. "
              + "같은 항목을 여러 단계 올릴 수 있습니다. 모든 전투력은 전투력 시뮬레이터 결과입니다(steps[].change를 차례로 시뮬레이터에 넣은 값과 같음). "
              + "금액(cost.amount·cumulativeCost·totalCost)은 모두 골드입니다. 합계에 들어가는 값 가운데 모르는 것이 있으면 cumulativeCost와 totalCost는 null입니다(0으로 더하지 않음 — 같은 보석 칸의 다음 단계 비용을 알면 그 칸 값은 다음 단계 것으로 바뀌어 다시 값이 생길 수 있음). "
              + "보석 단계의 cost는 지금에서 그 레벨까지의 누적 비용(스펙업 목록의 같은 목표 후보 비용과 같은 식, 음수 없음)이고, 같은 칸을 이어서 올리면 cumulativeCost·totalCost에는 그 칸의 마지막 단계 누적만 들어갑니다(단계 비용을 더하지 않음). 단계마다 따로 구해 그 레벨 시세가 없으면 그 단계만 비용을 모릅니다. "
              + "딜러가 아니거나 공식 전투력이 없으면 200, 빈 steps, stopReasonCode에 스펙업 가이드와 같은 이유 코드를 줍니다. "
              + "최대 30단계, 계산 시간 상한이 있습니다. 같은 캐릭터 수집 시각·시세 시각·목표는 10분 동안 캐시합니다(시간 상한으로 멈춘 결과는 캐시하지 않음). "
              + "요청이 많으면 429 CLIENT_RATE_LIMITED와 Retry-After(초)를, 계산이 몰리면 기다리지 않고 429 SPEC_UP_BUSY와 Retry-After(초)를 줍니다. 503은 저장소 장애이고 Retry-After가 없으니 잠시 뒤 다시 요청합니다. "
              + "stopReasonCode·kind·cost.code는 문자열이며 값이 늘 수 있습니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "SPEC_UP_GOAL_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description =
            "INVALID_REQUEST: 캐릭터명·목표 형식(0 초과, 소수 둘째 자리까지) · SPEC_UP_GOAL_OUT_OF_RANGE: 목표가 지금 전투력의 2배 초과",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "404",
        description = "SPEC_UP_DISABLED: 기능이 꺼져 있음 · CHARACTER_NOT_CACHED: 캐릭터를 먼저 검색해야 함",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description =
            "SPEC_UP_BUSY: 목표 경로 계산 자리가 모두 차 있거나 이 클라이언트가 이미 계산 중(클라이언트당 1개, 기다리지 않음, Retry-After 초 뒤 다시)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "503",
        description = "CHARACTER_STORAGE_UNAVAILABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<SpecUpGoalResponse> goal(
      @Parameter(description = "캐릭터명", required = true)
          @RequestParam
          @Size(min = 1, max = 16)
          @Pattern(regexp = "\\s*[\\p{L}\\p{N}]+\\s*")
          String characterName,
      @Parameter(description = "목표 전투력(0 초과, 소수 둘째 자리까지, 지금 전투력의 2배 이하)", required = true)
          @RequestParam
          @DecimalMin(value = "0", inclusive = false)
          @Digits(integer = 9, fraction = 2)
          BigDecimal targetCombatPower,
      @Parameter(description = FREE_CURRENCIES_DESCRIPTION)
          @RequestParam(required = false)
          @Pattern(regexp = FREE_CURRENCIES_PATTERN)
          String freeCurrencies) {
    return ApiResponse.of(
        SpecUpSuccessCode.SPEC_UP_GOAL_SUCCESS,
        SpecUpGoalResponse.from(
            goals.goal(characterName, targetCombatPower, freeCurrencies(freeCurrencies))));
  }

  @GetMapping(
      value = "/api/v1/characters/spec-up/path",
      produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "스펙업 추천 순서(이어 고르기, 공식 호출 없음)",
      description =
          "목표 없이, 지금 상태에서 항목마다 다음 한 단계를 만들고 sort 기준으로 가장 앞의 단계를 적용한 뒤 다시 재기를 limit 단계까지 되풀이한 순서입니다. "
              + "sort=EFFICIENCY(기본): 단계 비용 1만 골드당 전투력이 큰 순. 단계 비용이 0 이하이거나 모르는 단계는 비율이 없어 그 뒤(Δ 큰 순), 같으면 Δ·단계 비용 낮은 순·후보 순서. sort=DELTA: 전투력 증가가 큰 순(같으면 효율·id). "
              + "sort=KRAKEN(spec-up.support-order.enabled, 기본 끔): 크라켄 점수(서포터는 서포터 점수식)가 오르는 단계만, 10만 골드당 Δ점수 큰 순, 비율 없는 단계(비용 0 이하·모름)는 그 뒤, 같으면 Δ점수·단계 비용 낮은 순·후보 순서. 작열(쿨) 보석은 빼고, 단계에 deltaKrakenScore·krakenScoreAfter·krakenScorePer100kGold를 준다. 쓸 수 없으면 EFFICIENCY로 되돌리고 krakenSortUnavailableReason을 준다. "
              + "단계 비용(extraCost, EFFICIENCY·KRAKEN): 어빌리티 스톤·귀속 보석·거래할 수 없는 장신구는 단계마다 새 가격 전부, 거래 가능한 보석·장신구는 앞 단계와의 차이(0 미만은 0). 합계(cumulativeCost·totalCost)는 단계 비용의 합이고, 비용을 모르는 단계가 있으면 null이며 knownCostTotal·unknownCostSteps로 아는 합과 모르는 단계 수를 준다. "
              + "어빌리티 스톤 99·109·1010돌(두 각인 Lv.3 이상)은 어느 sort에서도 단계로 고르지 않습니다(목록 EFFICIENCY·KRAKEN 정렬에만 있음). "
              + "DELTA는 시세(더 드는 비용)를 모르는 단계를 순서에 넣지 않고 unpriced에 지금 상태 기준으로 따로 줍니다(EFFICIENCY·KRAKEN은 비용 모름 단계도 이으므로 unpriced가 비어 있음). "
              + "단계·비용·전투력은 목표 경로(/spec-up/goal)와 같은 규칙입니다(steps[].change를 차례로 시뮬레이터에 넣은 값과 같음, 보석 칸은 누적 비용, cumulativeCost는 그 단계까지 합계). "
              + "딜러가 아니거나 공식 전투력이 없으면 200, 빈 steps, stopReasonCode에 스펙업 가이드와 같은 이유 코드를 줍니다. "
              + "계산 시간 상한이 있고, 같은 캐릭터 수집 시각·시세·sort·limit은 10분 캐시합니다. 계산이 몰리면 기다리지 않고 429 SPEC_UP_BUSY와 Retry-After(초)를 줍니다. "
              + "stopReasonCode·kind·cost.code는 문자열이며 값이 늘 수 있습니다.")
  @ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "200",
        description = "SPEC_UP_PATH_SUCCESS"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST: 캐릭터명·sort·limit 형식",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "404",
        description = "SPEC_UP_DISABLED: 기능이 꺼져 있음 · CHARACTER_NOT_CACHED: 캐릭터를 먼저 검색해야 함",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "429",
        description =
            "SPEC_UP_BUSY: 추천 순서 계산 자리가 모두 차 있거나 이 클라이언트가 이미 계산 중(클라이언트당 1개, 기다리지 않음, Retry-After 초 뒤 다시)",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse"))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
        responseCode = "503",
        description = "CHARACTER_STORAGE_UNAVAILABLE",
        content = @Content(schema = @Schema(ref = "#/components/schemas/ErrorResponse")))
  })
  public ApiResponse<SpecUpPathResponse> path(
      @Parameter(description = "캐릭터명", required = true)
          @RequestParam
          @Size(min = 1, max = 16)
          @Pattern(regexp = "\\s*[\\p{L}\\p{N}]+\\s*")
          String characterName,
      @Parameter(description = "고르는 기준: EFFICIENCY(기본) 또는 DELTA")
          @RequestParam(required = false)
          @Pattern(regexp = "EFFICIENCY|DELTA|KRAKEN")
          String sort,
      @Parameter(description = "단계 수(1~30, 기본 30)")
          @RequestParam(required = false)
          @jakarta.validation.constraints.Min(1)
          @jakarta.validation.constraints.Max(30)
          Integer limit,
      @Parameter(description = FREE_CURRENCIES_DESCRIPTION)
          @RequestParam(required = false)
          @Pattern(regexp = FREE_CURRENCIES_PATTERN)
          String freeCurrencies) {
    var pick =
        sort == null ? SpecUpGoalService.Pick.EFFICIENCY : SpecUpGoalService.Pick.valueOf(sort);
    return ApiResponse.of(
        SpecUpSuccessCode.SPEC_UP_PATH_SUCCESS,
        SpecUpPathResponse.from(
            goals.path(
                characterName, pick, limit == null ? 30 : limit, freeCurrencies(freeCurrencies))));
  }

  enum SpecUpSuccessCode implements SuccessCode {
    SPEC_UP_SUCCESS("스펙업 가이드 조회에 성공했습니다."),
    SPEC_UP_GOAL_SUCCESS("스펙업 목표 경로 조회에 성공했습니다."),
    SPEC_UP_PATH_SUCCESS("스펙업 추천 순서 조회에 성공했습니다.");

    private final String message;

    SpecUpSuccessCode(String message) {
      this.message = message;
    }

    public HttpStatus httpStatus() {
      return HttpStatus.OK;
    }

    public String code() {
      return name();
    }

    public String message() {
      return message;
    }
  }

  public record SpecUpGoalResponse(
      String characterName,
      @NullableResponse String serverName,
      @NullableResponse String className,
      @Schema(description = "지금 공식 전투력(소수 둘째 자리). 없으면 null") @NullableResponse
          BigDecimal combatPower,
      @Schema(description = "요청한 목표 전투력(소수 둘째 자리)") BigDecimal targetCombatPower,
      @Schema(description = "경로 끝 전투력(시뮬레이터). 계산하지 못하면 null") @NullableResponse
          BigDecimal finalCombatPower,
      @Schema(description = "경로 끝 전투력이 목표 이상인가") boolean reached,
      @Schema(
              description =
                  "멈춘 이유 코드(문자열, 값이 늘 수 있음): REACHED·ALREADY_REACHED·NO_CANDIDATE·STEP_LIMIT·TIME_LIMIT, 또는 스펙업 가이드의 이유 코드(ROLE_UNKNOWN 등). GAME_UPDATE_UNSUPPORTED(2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만)면 steps 빈 목록, finalCombatPower·totalCost null",
              example = "REACHED")
          String stopReasonCode,
      @Schema(description = "화면용 멈춘 이유 문장(같은 코드는 같은 문장)") String stopReason,
      @Schema(description = "경로 전체 비용(골드). 시세가 없는 단계가 있거나 계산하지 않았으면 null") @NullableResponse
          Long totalCost,
      @Schema(description = "비용(시세)을 모르는 단계 수") int unpricedSteps,
      @Schema(example = "spec-up-goal-v1") String ruleVersion,
      @Schema(description = "전투력을 낸 시뮬레이터 규칙", example = "combat-power-sim-v8")
          String simulatorRuleVersion,
      @Schema(description = "캐릭터 캐시 수집 시각") Instant fetchedAt,
      @Schema(description = "비용에 쓴 시세 칸 가운데 가장 오래된 관측 시각(쓴 칸이 없으면 null)") @NullableResponse
          Instant pricesAt,
      @Schema(description = "효율 순으로 목표에 닿을 때까지 고른 단계(순서대로)") List<SpecUpGoalStepResponse> steps,
      @Schema(description = POLISH_CONSIDERED) @OptionalResponse Boolean polishStepsConsidered,
      @Schema(description = KARMA_CONSIDERED_GOAL) @OptionalResponse Boolean karmaStepsConsidered) {
    static SpecUpGoalResponse from(SpecUpGoalService.Goal goal) {
      return new SpecUpGoalResponse(
          goal.characterName(),
          goal.serverName(),
          goal.className(),
          goal.combatPower(),
          goal.targetCombatPower(),
          goal.finalCombatPower(),
          goal.reached(),
          goal.stopReasonCode(),
          goal.stopReason(),
          goal.totalCost(),
          goal.unpricedSteps(),
          goal.ruleVersion(),
          goal.simulatorRuleVersion(),
          goal.fetchedAt(),
          goal.pricesAt(),
          goal.steps().stream().map(SpecUpGoalStepResponse::from).toList(),
          Boolean.TRUE.equals(goal.polishStepsConsidered()),
          Boolean.TRUE.equals(goal.karmaStepsConsidered()));
    }
  }

  public record SpecUpGoalStepResponse(
      @Schema(description = "1부터 시작하는 순서") int order,
      @Schema(description = "스펙업 가이드 후보 id와 같은 형식", example = "GEM_LEVEL:3:8") String candidateId,
      @Schema(
              description =
                  "단계 종류(문자열, 값이 늘 수 있음). 지금 값: GEM_LEVEL·EQUIPMENT_REFINE·EQUIPMENT_ADVANCED_REFINE·EQUIPMENT_QUALITY·ENGRAVING_LEVEL. KARMA_LEVEL(깨달음 카르마, spec-up.karma-cp.enabled, change는 ARK_PASSIVE_POINT 깨달음 karmaLevel). ARK_GRID_CORE(코어 젬 교체, spec-up.core-path.enabled, change null·changes 빈 목록·deltaKind EXPECTED). 예정: POLISH(장신구 연마 교체), EQUIPMENT_SUCCESSION(장비 계승, 나중에 추가), 같은 칸 연속 재련은 EQUIPMENT_REFINE 그대로. 모르는 값은 target·from·to로 일반 줄로 다룬다.",
              example = "GEM_LEVEL")
          String kind,
      @Schema(description = "화면에 그대로 쓰는 대상 이름") String target,
      @Schema(description = "이 단계 전(화면 문자열)", example = "7레벨") String from,
      @Schema(description = "이 단계 뒤(화면 문자열)", example = "8레벨") String to,
      @Schema(description = "공식 아이템 이미지 URL") @NullableResponse String icon,
      @Schema(description = "공식 등급 문자열") @NullableResponse String grade,
      @Schema(description = "보석이 붙은 스킬 이름(보석 단계만)") @NullableResponse String skillName,
      @Schema(
              description =
                  "전투력 시뮬레이터 요청의 changes[] 하나와 같은 모양. 코어 젬 교체 단계(kind ARK_GRID_CORE)는 시뮬레이터 변경이 없어 null")
          @NullableResponse
          ChangeResponse change,
      @Schema(
              description =
                  "이 단계로 늘어난 전투력(소수 둘째 자리). 서포터 추천 순서 sort=KRAKEN(서포터 전투력 모델이 없어 점수로만 고름)과, 딜러 sort=KRAKEN의 combatPowerStopOrder 단계부터(방어구 재련·상급 재련·완갑 전투력 확인 전)는 null")
          @NullableResponse
          BigDecimal deltaCombatPower,
      @Schema(
              description =
                  "이 단계까지 적용한 전투력(시뮬레이터). 서포터 추천 순서 sort=KRAKEN과 딜러 sort=KRAKEN의 combatPowerStopOrder 단계부터는 null")
          @NullableResponse
          BigDecimal combatPowerAfter,
      @Schema(description = "이 단계 비용(골드). 보석 단계는 지금에서 그 레벨까지의 누적 비용(음수 없음)") CostResponse cost,
      @Schema(
              description =
                  "이 단계까지 경로 합계(골드, 보석 칸은 그 칸의 마지막 단계 누적만). 합계에 들어가는 값 가운데 모르는 것이 있으면 null")
          @NullableResponse
          Long cumulativeCost,
      @Schema(
              description =
                  "1만 골드당 전투력(소수 둘째 자리) = 이 단계 Δ ÷ 이 단계에 더 드는 비용(보석은 누적 차이). 더 드는 비용이 0 이하이거나 모르면 null")
          @NullableResponse
          BigDecimal combatPowerPer10kGold,
      @Schema(
              description =
                  "이 단계에 더 드는 비용(골드) = 이 단계를 넣어 늘어난 경로 합계. 보석은 같은 칸에서 이미 낸 누적을 뺀 값(거꾸로 시세면 0 이하일 수 있음), 그 밖은 cost.amount와 같음. 1만 골드당 전투력의 분모이고, 단계마다 더하면 cumulativeCost와 같다. 모르면 null")
          @NullableResponse
          Long extraCost,
      @Schema(
              description =
                  "이 단계의 시뮬레이터 변경 전부(전투력 시뮬레이터 요청의 changes[]와 같은 모양). 대부분 하나(= change)이고, 어빌리티 스톤은 각인 둘. 다시 잴 때는 단계마다 이 목록을 넣고 같은 칸(candidateId의 마지막 ':' 앞)은 마지막 단계의 목록만 남긴다. 장신구 연마(POLISH) 단계는 그 장신구의 처음 상태와 다른 줄마다 POLISH 하나(빠지는 줄은 option NONE, 이름 있는 옵션이 먼저)에, 같은 장신구의 앞 단계가 바꾼 줄 가운데 이 단계가 바꾸지 않는 줄을 처음 값으로 되돌리는 POLISH를 더한 목록이다. 그래서 칸마다 마지막 목록만 남기든, 모든 단계를 차례로 이어 줄마다 뒤의 변경이 이기게 하든 단계 전투력과 같다")
          List<ChangeResponse> changes,
      @Schema(
              description =
                  "추천 순서 sort=KRAKEN만: 이 단계 Δ크라켄 점수(서포터는 서포터 점수식, 반올림 전 차를 소수 둘째 자리로). 그 밖에는 null. 배포 순서 때문에 계약에서는 선택 필드")
          @NullableResponse
          @OptionalResponse
          BigDecimal deltaKrakenScore,
      @Schema(description = "추천 순서 sort=KRAKEN만: 이 단계까지 적용한 크라켄 점수(소수 둘째 자리). 그 밖에는 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal krakenScoreAfter,
      @Schema(
              description =
                  "추천 순서 sort=KRAKEN만: 10만 골드당 Δ크라켄 점수(소수 둘째 자리) = Δ점수 × 100,000 ÷ 이 단계에 더 드는 비용. 더 드는 비용이 0 이하이거나 KRAKEN이 아니면 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal krakenScorePer100kGold,
      @Schema(
              description =
                  "추천 순서 sort=KRAKEN만: 빈 보석 칸을 채우거나 채운 칸을 올리는 단계면 점수가 그 보석을 어느 스킬에 넣는다고 보고 셈했는지(화면 문장). 그 밖에는 null",
              example = "크라켄 점수는 이 보석을 포격 스킬에 넣는다고 보고 셈해요.")
          @NullableResponse
          @OptionalResponse
          String krakenScoreNote,
      @Schema(
              description =
                  "코어 젬 교체 단계만 \"EXPECTED\"(문자열, 값이 늘 수 있음): deltaCombatPower(sort=KRAKEN이면 deltaKrakenScore도)가 시뮬레이터로 잰 값이 아닌 기대값이다. 코어 배수는 모든 피해에 곱해지므로 deltaCombatPower는 그 단계를 고를 때의 전투력 × 기대 상승률이고, 그 뒤 단계의 전투력은 교체 없이 잰 값 × 고른 코어의 기대 배수다. krakenScoreAfter와 경로 끝 점수는 기대 Δ점수를 더한 값이다. 그 밖의 단계에는 빠진다(빠지면 잰 값)",
              example = "EXPECTED")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String deltaKind,
      @Schema(description = "코어 젬 교체 단계만: 비용·기대 Δ가 가정한 교체(목록 줄의 coreGemSwap과 같음). 그 밖의 단계에는 빠진다")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          CoreGemSwapResponse coreGemSwap) {
    static SpecUpGoalStepResponse from(SpecUpGoalService.Step step) {
      return new SpecUpGoalStepResponse(
          step.order(),
          step.candidateId(),
          step.kind(),
          step.target(),
          step.from(),
          step.to(),
          step.icon(),
          step.grade(),
          step.skillName(),
          ChangeResponse.from(step.change()),
          step.deltaCombatPower(),
          step.combatPowerAfter(),
          CostResponse.from(step.cost()),
          step.cumulativeCost(),
          step.combatPowerPer10kGold(),
          step.extraCost(),
          (step.changes() == null ? List.of(step.change()) : step.changes())
              .stream().map(ChangeResponse::from).toList(),
          step.deltaKrakenScore(),
          step.krakenScoreAfter(),
          step.krakenScorePer100kGold(),
          step.krakenScoreNote(),
          step.deltaKind(),
          CoreGemSwapResponse.from(step.coreGemSwap()));
    }
  }

  public record SpecUpPathResponse(
      String characterName,
      @NullableResponse String serverName,
      @NullableResponse String className,
      @Schema(description = "지금 공식 전투력(소수 둘째 자리). 없으면 null") @NullableResponse
          BigDecimal combatPower,
      @Schema(
              description =
                  "마지막 단계까지 적용한 전투력(단계가 없으면 지금 전투력). 지금 전투력이 없거나, 서포터 추천 순서 sort=KRAKEN이거나, 딜러 sort=KRAKEN에서 combatPowerStopOrder가 있으면 null")
          @NullableResponse
          BigDecimal finalCombatPower,
      @Schema(
              description =
                  "쓴 기준(EFFICIENCY·DELTA·KRAKEN). KRAKEN은 sort=KRAKEN을 요청했고 쓸 수 있을 때만 나온다(쓸 수 없으면 EFFICIENCY와 krakenSortUnavailableReason)",
              example = "EFFICIENCY")
          String sort,
      @Schema(description = "요청한 단계 수") int limit,
      @Schema(
              description =
                  "멈춘 이유 코드(문자열, 값이 늘 수 있음): STEP_LIMIT(limit까지)·NO_CANDIDATE(시세가 있고 전투력이 오르는 단계를 모두 고름)·TIME_LIMIT, 또는 스펙업 가이드의 이유 코드(ROLE_UNKNOWN 등). GAME_UPDATE_UNSUPPORTED(2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만)면 steps·unpriced 빈 목록, finalCombatPower·점수 null",
              example = "STEP_LIMIT")
          String stopReasonCode,
      @Schema(description = "멈춘 이유(화면 문구)") @NullableResponse String stopReason,
      @Schema(description = "전체 합계(골드) = 마지막 단계의 cumulativeCost. 모르면 null") @NullableResponse
          Long totalCost,
      @Schema(example = "spec-up-path-v8") String ruleVersion,
      @Schema(description = "전투력을 낸 시뮬레이터 규칙") String simulatorRuleVersion,
      @Schema(description = "캐릭터 캐시 수집 시각") @NullableResponse Instant fetchedAt,
      @Schema(description = "비용에 쓴 시세 칸 가운데 가장 오래된 관측 시각") @NullableResponse Instant pricesAt,
      @Schema(description = "고른 순서(DELTA는 시세가 있는 단계만, EFFICIENCY·KRAKEN은 비용 모름 단계도 뒤에)")
          List<SpecUpGoalStepResponse> steps,
      @Schema(
              description =
                  "DELTA만: 시세를 몰라 순서에서 뺀 항목(지금 상태 기준, 전투력이 오르는 것만, Δ 큰 순). 비용을 추측하지 않음. EFFICIENCY·KRAKEN은 빈 목록")
          List<SpecUpPathExcludedResponse> unpriced,
      @Schema(description = "sort=KRAKEN만: 지금 크라켄 점수(소수 둘째 자리). 그 밖에는 null. 배포 순서 때문에 계약에서는 선택 필드")
          @NullableResponse
          @OptionalResponse
          BigDecimal krakenScore,
      @Schema(description = "sort=KRAKEN만: 마지막 단계까지 적용한 크라켄 점수(단계가 없으면 지금 점수). 그 밖에는 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal finalKrakenScore,
      @Schema(
              description =
                  "sort=KRAKEN을 요청했지만 쓸 수 없어 EFFICIENCY로 되돌린 이유(스펙업 가이드 krakenSortUnavailableReason과 같은 값, DISABLED·GAME_UPDATE_UNSUPPORTED 등). 그 밖에는 null")
          @NullableResponse
          @OptionalResponse
          String krakenSortUnavailableReason,
      @Schema(
              description =
                  "추천 순서(/spec-up/path) sort=KRAKEN을 이 캐릭터에 쓸 수 있는지: 스위치 spec-up.support-order.enabled가 켜졌고 크라켄 점수를 낼 수 있으면 true. 웹은 이 값으로 KRAKEN 순서 버튼을 보인다(시험 요청으로 알아보지 않음). 배포 순서 때문에 계약에서는 선택 필드")
          @OptionalResponse
          Boolean supportOrderAvailable,
      @Schema(
              description =
                  "크라켄 점수에 쓴 점수식(문자열, 값이 늘 수 있음): DEALER(딜러 점수)·SUPPORT(서포터 점수식, 웹 표기 '서포터 점수'). supportOrderAvailable이 true일 때만 있고 그 밖에는 null. 배포 순서 때문에 계약에서는 선택 필드")
          @NullableResponse
          @OptionalResponse
          String krakenScoreRole,
      @Schema(
              description =
                  "비용을 아는 단계의 단계 비용(extraCost) 합(골드). 비용을 모르는 단계가 있어 totalCost가 null일 때 'X G + 비용 모름 N단계'로 보인다(unknownCostSteps와 함께). 단계가 없으면 0(stopReasonCode가 GAME_UPDATE_UNSUPPORTED면 계산하지 않은 것이라 금액으로 보이지 않는다). 배포 순서 때문에 계약에서는 선택 필드")
          @OptionalResponse
          Long knownCostTotal,
      @Schema(
              description =
                  "단계 비용(extraCost)을 모르는 단계 수. 0이면 totalCost = knownCostTotal. 배포 순서 때문에 계약에서는 선택 필드")
          @OptionalResponse
          Integer unknownCostSteps,
      @Schema(
              description =
                  "딜러 sort=KRAKEN만: 전투력을 비우기 시작한 단계 순서(order). 방어구 재련·상급 재련·완갑 단계는 점수로 고르지만 전투력을 아직 계산하지 않으므로, 그 단계부터 그 뒤 단계의 deltaCombatPower·combatPowerAfter와 finalCombatPower가 null이다(점수·비용은 그대로). 그런 단계가 없으면 null. 배포 순서 때문에 계약에서는 선택 필드",
              example = "3")
          @NullableResponse
          @OptionalResponse
          Integer combatPowerStopOrder,
      @Schema(
              description =
                  "combatPowerStopOrder의 이유 코드(문자열, 값이 늘 수 있음): ARMOR_REFINE_CP_UNCONFIRMED(방어구 재련·상급 재련·완갑 전투력 계산식 확인 전). combatPowerStopOrder가 null이면 null. 배포 순서 때문에 계약에서는 선택 필드",
              example = "ARMOR_REFINE_CP_UNCONFIRMED")
          @NullableResponse
          @OptionalResponse
          String combatPowerStopReasonCode,
      @Schema(description = POLISH_CONSIDERED) @OptionalResponse Boolean polishStepsConsidered,
      @Schema(description = KARMA_CONSIDERED_PATH) @OptionalResponse Boolean karmaStepsConsidered) {
    static SpecUpPathResponse from(SpecUpGoalService.Path path) {
      return new SpecUpPathResponse(
          path.characterName(),
          path.serverName(),
          path.className(),
          path.combatPower(),
          path.finalCombatPower(),
          path.pick(),
          path.limit(),
          path.stopReasonCode(),
          path.stopReason(),
          path.totalCost(),
          path.ruleVersion(),
          path.simulatorRuleVersion(),
          path.fetchedAt(),
          path.pricesAt(),
          path.steps().stream().map(SpecUpGoalStepResponse::from).toList(),
          path.unpriced().stream()
              .map(
                  excluded ->
                      new SpecUpPathExcludedResponse(
                          excluded.candidateId(),
                          excluded.kind(),
                          excluded.target(),
                          excluded.from(),
                          excluded.to(),
                          excluded.icon(),
                          excluded.grade(),
                          excluded.skillName(),
                          excluded.deltaCombatPower(),
                          CostResponse.from(excluded.cost())))
              .toList(),
          path.krakenScore(),
          path.finalKrakenScore(),
          path.krakenSortUnavailableReason(),
          path.supportOrderAvailable(),
          path.krakenScoreRole(),
          path.knownCostTotal(),
          path.unknownCostSteps(),
          path.combatPowerStopOrder(),
          path.combatPowerStopReasonCode(),
          Boolean.TRUE.equals(path.polishStepsConsidered()),
          Boolean.TRUE.equals(path.karmaStepsConsidered()));
    }
  }

  static final String POLISH_CONSIDERED =
      "이 답이 장신구 연마 단계를 후보로 봤는지: 스위치 spec-up.polish-path.enabled가 켜졌고 딜러이며 크라켄 점수 입력이 있으면 true(고른 연마 단계가 없어도). 아니면 false. 배포 순서 때문에 계약에서는 선택 필드(없으면 false로 읽는다)";
  static final String KARMA_CONSIDERED_PATH =
      "이 답이 깨달음 카르마 단계를 후보로 봤는지: 스위치 spec-up.karma-cp.enabled가 켜졌고 딜러이거나 실제 기준(sort)이 KRAKEN이면 true(서포터는 KRAKEN 순서에서만 카르마 단계를 고름, 고른 카르마 단계가 없어도 true). 아니면 false. 배포 순서 때문에 계약에서는 선택 필드(없으면 false로 읽는다)";
  static final String KARMA_CONSIDERED_GOAL =
      "이 답이 깨달음 카르마 단계를 후보로 봤는지: 스위치 spec-up.karma-cp.enabled가 켜졌고 딜러면 true(목표 경로는 전투력으로 고르므로 서포터는 false, 고른 카르마 단계가 없어도 true). 아니면 false. 배포 순서 때문에 계약에서는 선택 필드(없으면 false로 읽는다)";

  public record SpecUpPathExcludedResponse(
      @Schema(description = "스펙업 가이드 후보 id와 같은 형식") String candidateId,
      @Schema(description = "단계 종류(문자열, 값이 늘 수 있음)") String kind,
      String target,
      String from,
      String to,
      @NullableResponse String icon,
      @NullableResponse String grade,
      @NullableResponse String skillName,
      @Schema(description = "지금 상태에서 이 단계만 적용했을 때 늘어나는 전투력") BigDecimal deltaCombatPower,
      @Schema(description = "비용(시세를 모름 — cost.code에 이유)") CostResponse cost) {}

  public record SpecUpResponse(
      String characterName,
      @NullableResponse String serverName,
      @NullableResponse String className,
      @Schema(description = "공식 전투력(소수 둘째 자리). 없으면 null이고 모든 후보가 UNSUPPORTED") @NullableResponse
          BigDecimal combatPower,
      @Schema(example = "spec-up-v1") String ruleVersion,
      @Schema(description = "Δ전투력을 낸 시뮬레이터 규칙", example = "combat-power-sim-v8")
          String simulatorRuleVersion,
      @Schema(description = "캐릭터 캐시 수집 시각") Instant fetchedAt,
      @Schema(description = "비용에 쓴 시세 칸 가운데 가장 오래된 관측 시각(쓴 칸이 없으면 null)") @NullableResponse
          Instant pricesAt,
      @Schema(
              description =
                  "실제로 쓴 정렬(문자열, 값이 늘 수 있음): EFFICIENCY·DELTA·KRAKEN. KRAKEN을 요청해도 점수를 낼 수 없으면 EFFICIENCY",
              example = "EFFICIENCY")
          String sort,
      int limit,
      @Schema(
              description =
                  "limit으로 자르기 전 순위 후보 수(정렬 키가 있는 후보만: EFFICIENCY는 1만 골드당 전투력, KRAKEN은 10만 골드당, DELTA는 계산된 모든 후보). 정렬 키가 없는 순위 후보(비용 모름 등, KRAKEN은 Δ크라켄 점수만 있는 후보 포함)는 세지 않고 candidates의 순위 후보 뒤에 늘 붙는다")
          int total,
      @Schema(
              description =
                  "순위 후보(정렬·limit, total개까지) → 정렬 키가 없는 순위 후보(limit과 상관없이 모두, 같은 정렬 순서) → 나머지 후보(UNSUPPORTED 등) 전체. 페이지는 없다(limit만)")
          List<CandidateResponse> candidates,
      @Schema(description = "지금 크라켄 점수(소수 둘째 자리). 낼 수 없으면 null") @NullableResponse
          BigDecimal krakenScore,
      @Schema(description = "Δ크라켄 점수 규칙(낼 수 없으면 null)", example = "spec-up-kraken-v1")
          @NullableResponse
          String krakenRuleVersion,
      @Schema(description = "작열(쿨) 보석 후보를 넣었는지(요청 includeCooldownGems 또는 정렬 기본값)")
          boolean cooldownGemsIncluded,
      @Schema(
              description =
                  "Δ크라켄 점수를 낼 수 없는 이유(문자열, 값이 늘 수 있음): DISABLED·INPUT_PENDING·ROLE_UNKNOWN·CHARACTER_DATA_UNREADABLE(캐릭터 공식 정보를 읽지 못함)·SCORE_UNAVAILABLE(점수가 음수·수 아님)·GAME_UPDATE_UNSUPPORTED(2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만, 정렬과 상관없이 맨 위 이유이고 이때 candidates는 빈 목록·total 0, 줄 상세는 404 SPEC_UP_CANDIDATE_NOT_FOUND)(예전 SUPPORTER_PENDING은 더 내지 않음 — 서포터는 서포터 점수식으로 Δ를 낸다). 이때 KRAKEN도 효율 순. 낼 수 있으면 null",
              example = "INPUT_PENDING")
          @NullableResponse
          String krakenSortUnavailableReason,
      @Schema(
              description =
                  "추천 순서(/spec-up/path) sort=KRAKEN을 이 캐릭터에 쓸 수 있는지: 스위치 spec-up.support-order.enabled가 켜졌고 크라켄 점수를 낼 수 있으면 true. 웹은 이 값으로 KRAKEN 순서 버튼을 보인다(시험 요청으로 알아보지 않음). 배포 순서 때문에 계약에서는 선택 필드")
          @OptionalResponse
          Boolean supportOrderAvailable,
      @Schema(
              description =
                  "크라켄 점수에 쓴 점수식(문자열, 값이 늘 수 있음): DEALER(딜러 점수)·SUPPORT(서포터 점수식, 웹 표기 '서포터 점수'). 점수를 낼 수 없으면 null. 배포 순서 때문에 계약에서는 선택 필드")
          @NullableResponse
          @OptionalResponse
          String krakenScoreRole,
      @Schema(
              description =
                  "요청 freeCurrencies에 있던 값만 정렬해 되돌려 줌(0골드로 센 재련 재료 묶음, 문자열, 값이 늘 수 있음). 요청에 없으면 이 필드가 없다")
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          List<String> freeCurrencies) {
    /** free가 비면 그대로(필드 없음 — 파라미터가 없으면 지금과 같은 응답). */
    SpecUpResponse withFreeCurrencies(Set<FreeCurrency> free) {
      if (free.isEmpty()) return this;
      return new SpecUpResponse(
          characterName,
          serverName,
          className,
          combatPower,
          ruleVersion,
          simulatorRuleVersion,
          fetchedAt,
          pricesAt,
          sort,
          limit,
          total,
          candidates,
          krakenScore,
          krakenRuleVersion,
          cooldownGemsIncluded,
          krakenSortUnavailableReason,
          supportOrderAvailable,
          krakenScoreRole,
          FreeCurrency.sorted(free).stream().map(Enum::name).toList());
    }

    static SpecUpResponse from(SpecUpService.Guide guide) {
      return new SpecUpResponse(
          guide.characterName(),
          guide.serverName(),
          guide.className(),
          guide.combatPower(),
          guide.ruleVersion(),
          guide.simulatorRuleVersion(),
          guide.fetchedAt(),
          guide.pricesAt(),
          guide.sort(),
          guide.limit(),
          guide.total(),
          guide.candidates().stream().map(CandidateResponse::from).toList(),
          guide.krakenScore(),
          guide.krakenRuleVersion(),
          guide.cooldownGemsIncluded(),
          guide.krakenSortUnavailableReason(),
          guide.supportOrderAvailable(),
          guide.krakenScoreRole(),
          null);
    }
  }

  public record CandidateResponse(
      @Schema(description = "같은 캐릭터·같은 후보면 늘 같은 값(목록 키)", example = "GEM_LEVEL:3:8") String id,
      @Schema(
              description =
                  "후보 종류(문자열, 값이 늘 수 있음). 시뮬레이터 kind와 같다. POLISH(장신구 연마 교체)·ABILITY_STONE(어빌리티 스톤)·KARMA_LEVEL(깨달음 카르마)은 크라켄 점수를 낼 수 있으면 후보마다 한 줄(change null·전투력 UNSUPPORTED·deltaKrakenScore 있음)이고, 그럴 수 없으면 종류마다 한 줄 UNSUPPORTED 알림. 다만 연마 교체 줄 전투력 스위치가 켜지면 딜러 POLISH 줄은 Δ크라켄 점수와 같은 목표 장신구로, 스톤 줄 전투력 스위치가 켜지면 ABILITY_STONE 줄은 추천 순서와 같은 변경(STONE_ENGRAVING 둘)으로, 카르마 스위치가 켜지면 딜러 KARMA_LEVEL 줄은 무기 공격력 % W 항으로 전투력도 낸다(status OK, change는 그대로 null). ARK_GRID_CORE(아크 그리드 코어)는 코어마다 지금 포인트보다 큰 코어 표 구간 시작(10·14·17~20, 등급 상한까지)을 목표로 한 줄씩(id ARK_GRID_CORE:칸:포인트, change ARK_GRID_CORE)이고 cost.code는 젬 교체 기대 비용 CORE_GEM_SWAP_EXPECTED(딜러·젬 시세가 있을 때, 금액·pheonCount), CORE_GEM_SWAP_EXPECTED_SUPPORT(서포터·서포터 점수를 낼 수 있고 젬 시세가 있을 때, 같은 비용 식, 교체는 골드당 기대 Δ서포터 점수로 고름 — 전투력은 역할 이유로 UNSUPPORTED라 KRAKEN 정렬에서만 순위에 든다) 또는 CORE_COST_UNCONFIRMED(금액 없음)이다. CORE_GEM_SWAP_EXPECTED 줄은 coreGemSwap에 가정한 교체(label 문장 포함)가 있고 change는 null이며(Δ가 새 젬의 모든 끝에 대한 기대값이라 시뮬레이터의 한 변경으로 같은 값을 낼 수 없음), deltaCombatPower는 그 교체의 기대 변화(바꾸는 젬의 옵션이 빠지는 것까지 — 0 이하일 수 있음)이며 Δ > 0이면 효율 순위에 든다. deltaKrakenScore도 그 교체의 기대 변화이고(잴 수 없을 때만 null, krakenScoreReasonCode KRAKEN_SCORE_CORE_GEM_SWAP_PENDING) Δ > 0이면 KRAKEN 정렬 순위에 든다. CORE_COST_UNCONFIRMED 줄은 코어 포인트만 바꾼 Δ이고 효율 순위에 들지 않는다. 계산하지 않는 코어만 있고 줄이 없으면 종류 한 줄 UNSUPPORTED 알림. 목록에만 있고 추천 순서·목표 경로에는 없다. AVATAR_GRADE(아바타 등급, spec-up.avatar-grade.enabled와 시뮬레이터 아바타 등급 스위치가 함께 켜졌을 때)는 부위(무기·머리·상의·하의)마다 지금 등급보다 높은 영웅·전설을 목표로 한 줄씩(id AVATAR_GRADE:부위:등급, change AVATAR_GRADE의 part·grade)이고, 한벌 아바타 부위는 줄이 없다. cost.code는 거래소 아바타 시세(백그라운드로 채운 칸, 6시간 안)가 있으면 AVATAR_BUY(금액 = 그 직업·부위·등급 즉시 구매 최저가, 지금 아바타 판매가는 빼지 않음 — 효율 순위에 든다), 매물이 없으면 AVATAR_NO_LISTING, 아직 받지 못했거나 오래됐으면 PRICE_PENDING, 시세를 쓰지 않는 서버·모르는 직업은 AVATAR_COST_UNCONFIRMED(금액 없음)다. 목록에만 있고 추천 순서·목표 경로에는 없다",
              example = "GEM_LEVEL")
          String kind,
      @Schema(description = "화면에 그대로 쓰는 대상 이름", example = "블레이드 버스트 · 7레벨 겁화") String target,
      @Schema(description = "바꾸기 전(화면 문자열)", example = "7레벨") @NullableResponse String from,
      @Schema(description = "바꾼 뒤(화면 문자열)", example = "8레벨") @NullableResponse String to,
      @Schema(
              description =
                  "공식 아이템 이미지 URL(캐릭터 캐시). 각인 후보는 같은 이름 유물 각인서의 공식 아이콘(각인서 시세 캐시)이고, 캐시에 없으면 null")
          @NullableResponse
          String icon,
      @Schema(description = "공식 등급 문자열") @NullableResponse String grade,
      @Schema(description = "보석이 붙은 스킬 이름(보석 후보만)") @NullableResponse String skillName,
      @Schema(description = "권장 목표 단계(강화 후보용, to와 별개). 지금은 늘 null") @NullableResponse
          String suggestedTo,
      @Schema(
              description =
                  "전투력 시뮬레이터 요청의 changes[] 하나와 같은 모양. 한 줄 알림 종류와 점수 입력에서 만든 후보(POLISH·ABILITY_STONE·KARMA_LEVEL)는 null")
          @NullableResponse
          ChangeResponse change,
      @Schema(description = "OK 또는 UNSUPPORTED(문자열, 값이 늘 수 있음)", example = "OK") String status,
      @Schema(description = "Δ전투력(소수 둘째 자리). UNSUPPORTED면 null") @NullableResponse
          BigDecimal deltaCombatPower,
      @Schema(description = "Δ전투력 / 현재 전투력 × 100(소수 셋째 자리)") @NullableResponse
          BigDecimal deltaPercent,
      @Schema(
              description =
                  "비용. status가 UNSUPPORTED(전투력을 계산하지 못함)면 null이다. 다만 deltaKrakenScore가 있으면(크라켄 점수 기능이 켜졌을 때) 정렬과 상관없이 비용을 준다 — 줄 상세 candidate와 같은 값을 유지하기 위해")
          @NullableResponse
          CostResponse cost,
      @Schema(description = "1만 골드당 전투력(소수 둘째 자리). 비용이 OK일 때만") @NullableResponse
          BigDecimal combatPowerPer10kGold,
      @Schema(description = "UNSUPPORTED 이유 코드(문자열, 값이 늘 수 있음)", example = "MODEL_UNCONFIRMED")
          @NullableResponse
          String reasonCode,
      @Schema(description = "화면용 이유 문장(같은 코드는 같은 문장)") @NullableResponse String reason,
      @Schema(description = "시뮬레이터의 원래 문장(슬롯 번호·툴팁 원문이 들어가므로 같은 코드라도 문장이 후보마다 다름). 고정 문장과 같으면 null")
          @NullableResponse
          String reasonDetail,
      @Schema(
              description =
                  "보석 후보만: 빈 보석 칸에 새로 끼우는 후보면 true, 장착한 보석을 올리는 후보면 false. 그 밖의 후보는 null. 빈 칸은 어느 칸이든 값이 같아 가장 앞 빈 칸 하나로 6~10레벨을 낸다(from = 빈 칸, 겁화 기준 — 4티어 겁화·작열은 전투력 값이 같고 비용은 겁화 시세)")
          @NullableResponse
          Boolean emptySlot,
      @Schema(description = "보석 후보만: 바꾸기 전 그 칸 보석의 기본 공격력 %(빈 칸은 0). 모르면 null", example = "0.60")
          @NullableResponse
          BigDecimal baseAttackPctFrom,
      @Schema(
              description =
                  "보석 후보만: 바꾼 뒤 그 칸 보석의 기본 공격력 %(보석 계수표 6~10레벨 0.45·0.60·0.80·1.00·1.20 — 6·10레벨은 공식 보석 효과 확인값). 모르면 null",
              example = "0.80")
          @NullableResponse
          BigDecimal baseAttackPctTo,
      @Schema(
              description =
                  "Δ크라켄 점수 = 이 후보를 적용한 점수 − 지금 점수(반올림 전 값의 차를 소수 둘째 자리로 — 지금 점수 + Δ와 화면 최종 점수의 차이는 0.01 이하). 계산하지 못하면 null(빈 칸 보석·상급 재련·서포터 등). 장신구 연마 교체는 목표 장신구를 점수 옵션 두 줄(두 옵션이 모두 상이면 고정값 공격력·무기 공격력 셋째 줄 포함)만 있는 매물로 보고 계산한다",
              example = "98.81")
          @NullableResponse
          BigDecimal deltaKrakenScore,
      @Schema(
              description =
                  "10만 골드당 Δ크라켄 점수 = deltaKrakenScore ÷ cost.amount × 100,000(소수 둘째 자리, KRAKEN 정렬 키). Δ > 0이고 비용이 OK일 때만. 1만 골드당은 ÷ 10",
              example = "89.02")
          @NullableResponse
          BigDecimal krakenScorePer100kGold,
      @Schema(description = "보석 후보만: DAMAGE(딜) 또는 COOLDOWN(쿨, 작열), 문자열·값이 늘 수 있음. 그 밖 null")
          @NullableResponse
          String gemType,
      @Schema(
              description =
                  "크라켄 점수를 낼 수 있는 캐릭터인데 이 줄의 deltaKrakenScore를 매기지 않은 이유 코드(문자열, 값이 늘 수 있음). 지금 값: KRAKEN_SCORE_EMPTY_GEM_SLOT(빈 보석 칸: 넣을 스킬이 정해지지 않음), KRAKEN_SCORE_CORE_GEM_SWAP_PENDING(코어 젬 교체 줄: 교체의 점수 변화를 잴 수 없음), KRAKEN_SCORE_AVATAR_MISMATCH(아바타 등급 줄: 아바타 주스탯 %를 읽지 못한 부위가 있거나 점수 입력과 전투력이 다르게 읽어 잴 수 없음). 줄의 status와 상관없이 준다(전투력이 OK인 딜러 줄에도, 전투력 UNSUPPORTED인 서포터 줄에도 — 전투력 이유는 reasonCode, 점수 이유는 이 필드라 접힌 줄에 어느 이유를 보일지는 웹이 고른다). 그 밖에는 null. 배포 순서 때문에 계약에서는 선택 필드",
              example = "KRAKEN_SCORE_EMPTY_GEM_SLOT")
          @NullableResponse
          @OptionalResponse
          String krakenScoreReasonCode,
      @Schema(
              description =
                  "krakenScoreReasonCode의 화면용 문장(같은 코드는 같은 문장). 코드가 null이면 null. 배포 순서 때문에 계약에서는 선택 필드",
              example = "빈 보석 칸은 넣을 스킬이 정해지지 않아 크라켄 점수를 매기지 않아요.")
          @NullableResponse
          @OptionalResponse
          String krakenScoreReason,
      @Schema(
              description =
                  "코어 젬 교체 줄(cost.code CORE_GEM_SWAP_EXPECTED)만: 비용·deltaCombatPower가 가정한 교체. 골드당 기대 전투력 이득이 가장 큰 교체(이득이 있는 교체가 없으면 덜 잃는 교체). 그 밖에는 빠진다(다른 줄 응답은 예전과 같음)")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          CoreGemSwapResponse coreGemSwap) {
    static CandidateResponse from(SpecUpService.Candidate candidate) {
      return new CandidateResponse(
          candidate.id(),
          candidate.kind(),
          candidate.target(),
          candidate.from(),
          candidate.to(),
          candidate.icon(),
          candidate.grade(),
          candidate.skillName(),
          candidate.suggestedTo(),
          ChangeResponse.from(candidate.change()),
          candidate.status(),
          candidate.deltaCombatPower(),
          candidate.deltaPercent(),
          CostResponse.from(candidate.cost()),
          candidate.combatPowerPer10kGold(),
          candidate.reasonCode(),
          candidate.reason(),
          candidate.reasonDetail(),
          candidate.emptySlot(),
          candidate.baseAttackPctFrom(),
          candidate.baseAttackPctTo(),
          candidate.deltaKrakenScore(),
          candidate.krakenScorePer100kGold(),
          candidate.gemType(),
          candidate.krakenScoreReasonCode(),
          candidate.krakenScoreReason(),
          CoreGemSwapResponse.from(candidate.coreGemSwap()));
    }
  }

  public record CoreGemSwapResponse(
      @Schema(description = "바꾸는 젬의 공식 번호(코어 안 Index, 0부터)", example = "2") int gemIndex,
      @Schema(
              description = "새 젬 종류(문자열, 값이 늘 수 있음). 질서 코어: 안정·견고·불변, 혼돈 코어: 침식·왜곡·붕괴",
              example = "안정")
          String type,
      @Schema(description = "새 젬 등급(문자열, 값이 늘 수 있음): HERO(영웅) 또는 RARE(희귀)", example = "HERO")
          String grade,
      @Schema(
              description = "가정한 교체의 화면 문장(서버가 만듦, 번호는 1부터, 게임의 등급·종류 이름). 줄의 목표 아래에 보인다",
              example = "2번 젬을 영웅 안정 젬으로 바꿀 때")
          String label) {
    static CoreGemSwapResponse from(SpecUpService.CoreGemSwap swap) {
      return swap == null
          ? null
          : new CoreGemSwapResponse(swap.gemIndex(), swap.type(), swap.grade(), swap.label());
    }
  }

  public record CostResponse(
      @Schema(description = "금액 단위(문자열, 지금은 GOLD, 개수 단위가 들어올 수 있음)", example = "GOLD") String unit,
      @Schema(description = "금액(정수, unit 단위). OK일 때만") @NullableResponse Long amount,
      @Schema(description = "OK·PENDING·UNKNOWN(문자열, 모르는 값은 UNKNOWN으로)", example = "OK")
          String status,
      @Schema(description = "비용 근거 코드(문자열, 값이 늘 수 있음)", example = "GEM_UPGRADE") String code,
      @Schema(description = "화면용 비용 근거 문장(같은 코드는 같은 문장)") String basis,
      @Schema(description = "비용에 쓴 시세 관측 시각(보석 비용만, 목표·지금 가운데 이른 쪽). 그 밖은 null") @NullableResponse
          java.time.Instant priceObservedAt,
      @Schema(
              description =
                  "보석 비용만: true면 지금(3분 안) 시세가 없어 마지막으로 관측한 이전 시세를 썼다 — 지금 시세처럼 보이지 말고 priceObservedAt과 함께 보인다. 그 밖은 null")
          @NullableResponse
          Boolean stale,
      @Schema(
              description =
                  "코어 젬 교체 비용(CORE_GEM_SWAP_EXPECTED)만: 기대 페온 수(소수 둘째 자리, 반올림). 페온은 amount 골드에 넣지 않았다. 그 밖에는 빠진다(다른 비용 응답은 예전과 같음)",
              example = "24.50")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          java.math.BigDecimal pheonCount) {
    static CostResponse from(SpecUpCost cost) {
      return cost == null
          ? null
          : new CostResponse(
              cost.unit(),
              cost.amount(),
              cost.status(),
              cost.code(),
              cost.basis(),
              cost.priceObservedAt(),
              cost.stale(),
              cost.pheonCount());
    }
  }

  public record ChangeResponse(
      String kind,
      @NullableResponse Integer slot,
      @NullableResponse Integer index,
      @NullableResponse Integer level,
      @NullableResponse Integer refine,
      @NullableResponse Integer quality,
      @NullableResponse String name,
      @Schema(
              description =
                  "팔 보호구 등급(ARM_GUARD, 영웅·전설·유물·고대), 연마 등급(POLISH, LOW·MID·HIGH, option NONE이면 null) 또는 아바타 목표 등급(AVATAR_GRADE, HERO·LEGENDARY). 그 밖에는 null")
          @NullableResponse
          String grade,
      @Schema(description = "연마 효과 줄 번호(POLISH만, 0부터). 그 밖에는 null. 배포 순서 때문에 계약에서는 아직 선택 필드")
          @NullableResponse
          @OptionalResponse
          Integer line,
      @Schema(
              description =
                  "연마 옵션(POLISH만, 시뮬레이터 요청 option과 같은 값: % 옵션은 끝에 \" %\", 점수 옵션이 없는 줄은 \"NONE\"). 그 밖에는 null. 배포 순서 때문에 계약에서는 아직 선택 필드")
          @NullableResponse
          @OptionalResponse
          String option,
      @Schema(
              description =
                  "아크 패시브 트리(ARK_PASSIVE_POINT만). 깨달음 카르마 단계(spec-up.karma-cp.enabled)는 tree 깨달음 + karmaLevel(points·level 없음). 그 밖에는 null. 배포 순서 때문에 계약에서는 아직 선택 필드")
          @NullableResponse
          @OptionalResponse
          String tree,
      @Schema(
              description =
                  "깨달음 카르마 레벨(ARK_PASSIVE_POINT tree 깨달음, 카르마 단계만). 그 밖에는 null. 배포 순서 때문에 계약에서는 아직 선택 필드")
          @NullableResponse
          @OptionalResponse
          Integer karmaLevel,
      @Schema(
              description =
                  "아크 그리드 코어 칸(ARK_GRID_CORE만, 시뮬레이터 요청 slotIndex와 같음, 0부터). 그 밖에는 빠진다(다른 종류 응답은 예전과 같음)")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          Integer slotIndex,
      @Schema(
              description =
                  "아크 그리드 코어 목표 포인트(ARK_GRID_CORE만, 시뮬레이터 요청 point와 같음; 등급은 grade). 그 밖에는 빠진다(다른 종류 응답은 예전과 같음)")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          Integer point,
      @Schema(
              description =
                  "아바타 부위(AVATAR_GRADE만, 시뮬레이터 요청 part와 같음: WEAPON·HEAD·TOP·BOTTOM; 목표 등급은 grade). 그 밖에는 빠진다(다른 종류 응답은 예전과 같음)")
          @NullableResponse
          @OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String part) {
    static ChangeResponse from(CombatPowerSimulationService.Change change) {
      return change == null
          ? null
          : new ChangeResponse(
              change.kind().name(),
              change.slot(),
              change.index(),
              change.level(),
              change.refine(),
              change.quality(),
              change.name(),
              change.grade(),
              change.line(),
              change.option(),
              change.tree(),
              change.karmaLevel(),
              change.slotIndex(),
              change.point(),
              change.part());
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class SpecUpOpenApiConfiguration {
    @Bean
    OpenApiCustomizer specUpResponseContract() {
      return document -> {
        var schemas = document.getComponents().getSchemas();
        ResponseContracts.apply(SpecUpResponse.class, schemas);
        ResponseContracts.apply(CandidateResponse.class, schemas);
        ResponseContracts.apply(CostResponse.class, schemas);
        ResponseContracts.apply(ChangeResponse.class, schemas);
        ResponseContracts.apply(SpecUpGoalResponse.class, schemas);
        ResponseContracts.apply(SpecUpGoalStepResponse.class, schemas);
        ResponseContracts.apply(SpecUpPathResponse.class, schemas);
        ResponseContracts.apply(SpecUpPathExcludedResponse.class, schemas);
      };
    }
  }
}
