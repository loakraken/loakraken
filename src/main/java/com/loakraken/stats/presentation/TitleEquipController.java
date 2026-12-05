package com.loakraken.stats.presentation;

import com.loakraken.common.api.ApiResponse;
import com.loakraken.common.api.NullableResponse;
import com.loakraken.common.api.OptionalResponse;
import com.loakraken.common.api.ResponseContracts;
import com.loakraken.stats.application.StatsQueryService;
import com.loakraken.stats.application.TitleSnapshotService;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import com.loakraken.stats.domain.TitleCatalog;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * 칭호 장착 확인 비율(#311, PM 총괄 10-11 15:02 판정). 공식 프로필에는 장착 칭호 하나만 있어 보유 여부는 알 수 없으므로, 관측 원정대 가운데 그 칭호
 * 장착이 확인된 원정대의 수·비율만 준다. 웹 화면이 준비될 때까지 기본 꺼짐(ranking.titles.enabled). 공식 API를 부르지 않는다.
 */
@ConditionalOnProperty(prefix = "ranking.titles", name = "enabled", havingValue = "true")
@RestController
@Validated
@Tag(name = "통계·랭킹")
public class TitleEquipController {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(TitleEquipController.class);

  /** 표에 없다고 남긴 칭호 수 상한(인스턴스당). 칭호 문자열은 공식 표기라 개인 정보가 아니다. */
  static final int MAX_MISS_LOGGED = 1000;

  private final StatsQueryService stats;
  private final TitleSnapshotService snapshots;
  private final Map<String, TitleCatalog.Entry> catalog;
  private final java.util.Set<String> missLogged =
      java.util.concurrent.ConcurrentHashMap.newKeySet();

  public TitleEquipController(
      StatsQueryService stats, TitleSnapshotService snapshots, TitleCatalog catalog) {
    this.stats = stats;
    this.snapshots = snapshots;
    this.catalog = catalog.index();
  }

  /**
   * 칭호 표의 줄. 표에 없으면 null이고, 처음 본 칭호면 한 번 남긴다(표 철자 차이를 찾게 — 표에 없으면 조용히 중립 색이 되므로). 인스턴스당 칭호마다 한 번,
   * 최대 MAX_MISS_LOGGED개.
   */
  private TitleCatalog.Entry catalogEntry(String title) {
    var entry = catalog.get(title);
    if (entry == null
        && title != null
        && missLogged.size() < MAX_MISS_LOGGED
        && missLogged.add(title)) log.info("event=title_catalog_miss title={}", title);
    return entry;
  }

  @GetMapping(value = "/api/v1/titles/equipped", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "칭호 장착 확인 비율",
      description =
          "activeDays 안에 프로필을 관측한 원정대(공개 캐릭터가 있는 원정대) N개(meta.population) 가운데, 그 칭호를 장착한 공개 캐릭터가 같은 기간에 확인된 원정대 수(equippedRosters)와 비율입니다. "
              + "공식 프로필에는 장착 중인 칭호만 있어 가진 칭호 전체는 알 수 없습니다(장착하지 않은 칭호는 세지 않음). "
              + "title을 주면 그 칭호만, 없으면 확인된 칭호 전체(원정대 수 내림차순)입니다. 모집단이 30 미만이면 sampleStatus=COLLECTING이지만 비율은 그대로 줍니다(참고값). "
              + "date(KST 날짜)를 주면 그날 저장한 일별 스냅숏(30일 창, 서버별·전체)이고 snapshotDate에 그 날짜가 옵니다. date와 activeDays(30 밖)는 함께 쓸 수 없습니다. "
              + "400 INVALID_REQUEST·STATS_INVALID_RANGE, 404 TITLE_SNAPSHOT_NOT_FOUND(그날 기록 없음), 503 STATS_UNAVAILABLE")
  @StatsController.StandardErrors
  public ApiResponse<TitleEquipResponse> equipped(
      @Parameter(description = "서버 이름. 없으면 전체")
          @RequestParam(required = false)
          @Size(max = 16)
          @jakarta.validation.constraints.Pattern(regexp = "[\\p{L}\\p{N}]+")
          String server,
      @Parameter(description = "최근 며칠 안에 관측한 원정대(7·30·90, 기본 30)") @RequestParam(required = false)
          Integer activeDays,
      @Parameter(description = "공식 칭호 문자열. 없으면 전체") @RequestParam(required = false) @Size(max = 128)
          String title,
      @Parameter(description = "일별 스냅숏 날짜(KST, YYYY-MM-DD). 없으면 지금")
          @RequestParam(required = false)
          @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date) {
    var wanted = title == null || title.isBlank() ? null : title.strip();
    int days = ActiveDays.of(activeDays);
    if (date != null && days != StatsConditions.defaults().activeDays())
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    var result =
        date != null
            ? snapshots.on(date, server == null || server.isBlank() ? null : server, wanted)
            : stats.titleEquip(
                new StatsConditions(server, null, null, days, null, null, null, null, false),
                wanted);
    return ApiResponse.of(
        StatsSuccessCode.TITLE_EQUIP_SUCCESS,
        new TitleEquipResponse(
            StatsResponses.StatsMetaResponse.from(result.meta(), "ROSTER"),
            result.title(),
            date,
            result.titles().stream()
                .map(
                    row -> {
                      var entry = catalogEntry(row.title());
                      return new EquippedTitleResponse(
                          row.title(),
                          row.equippedRosters(),
                          row.equippedPercent(),
                          row.observedRosters(),
                          row.observedPercent(),
                          row.newRosters30d(),
                          row.observedCharacters(),
                          row.observedCharacters() >= StatsRules.MIN_SAMPLE,
                          entry == null ? null : entry.grade(),
                          entry == null ? null : entry.parentTitle(),
                          entry == null ? null : entry.condition());
                    })
                .toList(),
            TITLE_FILTERS));
  }

  @GetMapping(value = "/api/v1/titles/equipped/dates", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "칭호 통계 스냅숏 날짜",
      description =
          "칭호 장착 확인 일별 스냅숏이 있는 KST 날짜(최신순, 최대 90개). server를 주면 그 서버, 없으면 전체. 400 INVALID_REQUEST, 503 STATS_UNAVAILABLE")
  @StatsController.StandardErrors
  public ApiResponse<TitleSnapshotDatesResponse> snapshotDates(
      @Parameter(description = "서버 이름. 없으면 전체")
          @RequestParam(required = false)
          @Size(max = 16)
          @jakarta.validation.constraints.Pattern(regexp = "[\\p{L}\\p{N}]+")
          String server) {
    return ApiResponse.of(
        StatsSuccessCode.TITLE_SNAPSHOT_DATES_SUCCESS,
        new TitleSnapshotDatesResponse(
            snapshots.dates(server == null || server.isBlank() ? null : server)));
  }

  @GetMapping(value = "/api/v1/emblems/equipped", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      summary = "휘장 장착 분포",
      description =
          "통계 공통 필터(서버·역할·직업·기간·아이템 레벨·전투력·대표만)에 맞는 캐릭터 가운데 휘장 정보를 관측한 공개 캐릭터 N명(meta.population)에서 휘장마다 장착한 캐릭터 수와 비율입니다. 다른 통계와 같은 모집단이라 같은 조건의 헤더 표본을 넘지 않습니다. 캐릭터 단위입니다. appliedFilters는 적용한 필터입니다. "
              + "공식 프로필에는 휘장 이름이 없어 공식 아이콘 주소(iconUrl)가 휘장을 구분합니다(주소만 주고 이미지는 저장하지 않음). 장착 중인 휘장만 알 수 있어 가진 휘장 전체는 알 수 없습니다. "
              + "모집단이 30 미만이면 sampleStatus=COLLECTING이지만 비율은 그대로 줍니다(참고값). "
              + "장착 캐릭터가 5명 미만인 휘장은 emblems에 없고 hidden에 합쳐집니다(한 사람을 드러내지 않게). emblems는 많은 순으로 limit개까지입니다(기본 20, 최대 50). "
              + "400 INVALID_REQUEST·STATS_INVALID_RANGE, 503 STATS_UNAVAILABLE")
  @StatsController.StandardErrors
  public ApiResponse<EmblemEquipResponse> emblems(
      @jakarta.validation.Valid
          @org.springframework.web.bind.annotation.ModelAttribute
          @org.springdoc.core.annotations.ParameterObject
          StatsFilterRequest filter,
      @Parameter(description = "보여 줄 휘장 수(기본 20, 최대 50)")
          @RequestParam(required = false)
          @jakarta.validation.constraints.Min(1)
          @jakarta.validation.constraints.Max(MAX_EMBLEM_LIMIT)
          Integer limit) {
    // 공통 필터 전부를 쓴다(다른 통계·헤더와 같은 모집단, QA P2-1).
    var result = stats.emblemEquip(filter.toConditions());
    int max = limit == null ? DEFAULT_EMBLEM_LIMIT : limit;
    // 캐시한 전체 목록(많은 순)에서 5명 미만 칸을 숨기고(hidden에 합침), 보이는 칸을 limit개까지 자른다(직업 빌드 통계의 칸과 같은 규칙, PM 총괄
    // 12-02).
    long hidden =
        result.emblems().stream()
            .filter(row -> row.characters() < EMBLEM_MIN_CELL)
            .mapToLong(com.loakraken.stats.application.StatsQueryService.EquippedEmblem::characters)
            .sum();
    long population = result.meta().population();
    return ApiResponse.of(
        StatsSuccessCode.TITLE_EQUIP_SUCCESS,
        new EmblemEquipResponse(
            StatsResponses.StatsMetaResponse.from(result.meta()),
            result.withoutEmblem(),
            result.emblems().stream()
                .filter(row -> row.characters() >= EMBLEM_MIN_CELL)
                .limit(max)
                .map(
                    row ->
                        new EquippedEmblemResponse(row.iconUrl(), row.characters(), row.percent()))
                .toList(),
            new EmblemHiddenResponse(
                hidden,
                population == 0
                    ? null
                    : BigDecimal.valueOf(hidden)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(population), 2, java.math.RoundingMode.HALF_UP)),
            max,
            EMBLEM_MIN_CELL,
            EMBLEM_FILTERS));
  }

  /** 휘장 표에 적용하는 필터: 공통 필터 전부(요청 이름 그대로). */
  static final List<String> EMBLEM_FILTERS =
      List.of(
          "server",
          "role",
          "className",
          "activeDays",
          "itemLevelMin",
          "itemLevelMax",
          "combatPowerMin",
          "combatPowerMax",
          "representativeOnly");

  /** 칭호 표에 적용하는 필터: 원정대 단위·일별 스냅숏이라 서버·기간만. */
  static final List<String> TITLE_FILTERS = List.of("server", "activeDays");

  static final String APPLIED_FILTERS =
      "이 표에 적용한 필터(요청 파라미터 이름). 화면은 여기 없는 공통 필터를 이 표에서는 적용되지 않는다고 보이거나 숨긴다";

  public record EmblemEquipResponse(
      StatsResponses.StatsMetaResponse meta,
      @Schema(description = "모집단 가운데 휘장을 장착하지 않은 캐릭터 수") long withoutEmblem,
      @Schema(description = "휘장별(장착 캐릭터 수 내림차순, 같으면 주소의 코드 포인트 순). 5명 미만 휘장은 빼고 limit개까지")
          List<EquippedEmblemResponse> emblems,
      @Schema(description = "5명 미만이라 emblems에서 뺀 휘장들의 합(limit으로 잘린 휘장은 들지 않음)")
          EmblemHiddenResponse hidden,
      @Schema(description = "적용한 limit(기본 20, 최대 50)", example = "20") int limit,
      @Schema(description = "한 칸에 보이려면 필요한 최소 장착 캐릭터 수", example = "5") int minCell,
      @Schema(description = APPLIED_FILTERS) List<String> appliedFilters) {}

  public record EmblemHiddenResponse(
      @Schema(description = "숨긴 휘장들의 장착 캐릭터 수 합. 한 캐릭터가 휘장을 여럿 달면 여러 칸에 들어 사람 수가 아님")
          long characters,
      @Schema(description = "characters / population × 100, 소수 둘째 자리. population이 0이면 null")
          @NullableResponse
          BigDecimal percent) {}

  /** 휘장 칸 최소 인원(직업 빌드 통계 MIN_CELL과 같음). */
  static final int EMBLEM_MIN_CELL = com.loakraken.stats.domain.ClassBuilds.MIN_CELL;

  static final int DEFAULT_EMBLEM_LIMIT = 20;
  static final int MAX_EMBLEM_LIMIT = 50;

  public record EquippedEmblemResponse(
      @Schema(description = "공식 휘장 아이콘 주소(공식 이미지 서버, 쿼리 없이 정규화). 휘장을 구분하는 값") String iconUrl,
      @Schema(description = "그 휘장을 장착한 캐릭터 수") long characters,
      @Schema(description = "characters / population × 100, 소수 둘째 자리. population이 0이면 null")
          @NullableResponse
          BigDecimal percent) {}

  public record TitleEquipResponse(
      StatsResponses.StatsMetaResponse meta,
      @Schema(description = "요청한 칭호(없으면 null = 전체)") @NullableResponse String title,
      @Schema(description = "일별 스냅숏 날짜(KST, date를 줬을 때). 지금 값이면 null", example = "2026-11-09")
          @NullableResponse
          @OptionalResponse
          LocalDate snapshotDate,
      @Schema(description = "장착이 확인된 칭호(원정대 수 내림차순, 같으면 칭호 문자열의 코드 포인트 순)")
          List<EquippedTitleResponse> titles,
      @Schema(description = APPLIED_FILTERS) List<String> appliedFilters) {}

  public record TitleSnapshotDatesResponse(
      @Schema(description = "일별 스냅숏이 있는 KST 날짜(최신순, 최대 90개). 기록을 켠 날부터 쌓인다")
          List<LocalDate> dates) {}

  public record EquippedTitleResponse(
      @Schema(description = "공식 칭호 문자열", example = "빛을 꺼트리는 자") String title,
      @Schema(description = "그 칭호 장착이 확인된 원정대 수(n). 같은 원정대의 여러 캐릭터는 한 번만 셈") long equippedRosters,
      @Schema(description = "equippedRosters / population × 100, 소수 둘째 자리. population이 0이면 null")
          @NullableResponse
          BigDecimal equippedPercent,
      @Schema(
              description =
                  "같은 모집단 원정대 가운데 그 칭호 장착이 기간과 관계없이 한 번이라도 기록된 원정대 수. 가진 원정대 수의 하한('관측'), 보유율이 아님")
          long observedRosters,
      @Schema(description = "observedRosters / population × 100, 소수 둘째 자리. population이 0이면 null")
          @NullableResponse
          BigDecimal observedPercent,
      @Schema(description = "그 원정대에서 이 칭호를 LOAKraken이 처음 기록한 때가 최근 30일 안인 원정대 수(activeDays와 무관)")
          long newRosters30d,
      @Schema(
              description =
                  "observedRosters의 원정대들에서 이 칭호 장착이 기록된 서로 다른 공개 캐릭터 수. 희소도 보기·가장 드문 칭호 목록은 이 값이 30 이상인 칭호만 넣는다(운영 판정)")
          long observedCharacters,
      @Schema(
              description =
                  "표본 기준을 넘었는지: observedCharacters가 30 이상이면 true. false면 보유율·희소도는 참고값(가장 드문 칭호 같은 순위에는 넣지 않음)")
          boolean sampleReady,
      @Schema(
              description =
                  "칭호 등급(칭호 데이터 표). 닫힌 목록이 아닌 문자열이다: 지금 쓰는 값은 일반·고급·희귀·영웅·전설·유물·고대·에스더이고, 모르는 값은 등급 없음처럼 다룬다. 표에 없는 칭호는 null",
              example = "전설")
          @NullableResponse
          @OptionalResponse
          String grade,
      @Schema(description = "같은 칭호의 변형이면 상위 칭호 문자열(공식 표기 그대로), 아니면 null. 상위 칭호 줄이 목록에 없을 수도 있다")
          @NullableResponse
          @OptionalResponse
          String parentTitle,
      @Schema(description = "획득 조건 한 줄(칭호 데이터 표). 표에 없거나 조건이 확인되지 않은 칭호는 null")
          @NullableResponse
          @OptionalResponse
          String condition) {}

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(prefix = "ranking.titles", name = "enabled", havingValue = "true")
  static class TitleEquipOpenApiConfiguration {
    @Bean
    OpenApiCustomizer titleEquipResponseContract() {
      return document -> {
        ResponseContracts.apply(TitleEquipResponse.class, document.getComponents().getSchemas());
        ResponseContracts.apply(
            TitleSnapshotDatesResponse.class, document.getComponents().getSchemas());
        ResponseContracts.apply(EquippedTitleResponse.class, document.getComponents().getSchemas());
        ResponseContracts.apply(EmblemEquipResponse.class, document.getComponents().getSchemas());
        ResponseContracts.apply(
            EquippedEmblemResponse.class, document.getComponents().getSchemas());
      };
    }
  }
}
