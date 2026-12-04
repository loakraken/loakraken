package com.loakraken.stats.presentation;

import com.loakraken.common.api.NullableResponse;
import com.loakraken.stats.application.StatsPort;
import com.loakraken.stats.application.StatsQueryService;
import com.loakraken.stats.application.StatsQueryService.Meta;
import com.loakraken.stats.domain.StatsConditions;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 통계·랭킹 응답. 표본이 30명 미만(sampleStatus=COLLECTING)이면 분위수·백분위·티어는 null이고, 평균·중앙값·서포터 비율·보석 평균은 표본 1명
 * 이상이면 참고값으로 줍니다(#273).
 */
public final class StatsResponses {
  private StatsResponses() {}

  @Schema(
      description =
          "공통 메타. 모집단은 LOAKraken이 관측한 캐릭터 중 최근 activeDays일 안에 프로필(전투력)을 확인한 캐릭터이며 게임 전체 인구가 아닙니다.")
  public record StatsMetaResponse(
      @Schema(description = "조건에 맞는 캐릭터 수") long population,
      StatsConditionsResponse conditions,
      Instant aggregatedAt,
      @Schema(description = "현재는 latest만 제공합니다", example = "latest") String snapshot,
      @Schema(example = "stats-v1") String ruleVersion,
      @Schema(example = "30") int minSample,
      @Schema(
              description = "COLLECTING(표본 30명 미만) 또는 READY",
              allowableValues = {"COLLECTING", "READY"})
          String sampleStatus,
      StatsCoverageResponse coverage,
      @Schema(
              description =
                  "population을 세는 단위: CHARACTER(캐릭터), ROSTER(원정대), GUILD(길드). 문자열이며 값이 늘 수 있음",
              example = "CHARACTER")
          String populationUnit,
      @Schema(
              description =
                  "랭킹만: 어제(KST) 일별 스냅숏과 비교했을 때 그 날짜. 비교하는 보기(필터 없음·server만·className 하나만)이고 어제 스냅숏이 있을 때만 있고, 그 밖에는 빠진다. 이때 rows[].previousRank가 어제 같은 보기의 순위다",
              example = "2026-12-05")
          @NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          java.time.LocalDate previousSnapshotDate) {
    static StatsMetaResponse from(Meta meta) {
      return from(meta, "CHARACTER");
    }

    StatsMetaResponse withPreviousSnapshotDate(java.time.LocalDate date) {
      return new StatsMetaResponse(
          population,
          conditions,
          aggregatedAt,
          snapshot,
          ruleVersion,
          minSample,
          sampleStatus,
          coverage,
          populationUnit,
          date);
    }

    static StatsMetaResponse from(Meta meta, String populationUnit) {
      return new StatsMetaResponse(
          meta.population(),
          StatsConditionsResponse.from(meta.conditions()),
          meta.aggregatedAt(),
          meta.snapshot(),
          meta.ruleVersion(),
          meta.minSample(),
          meta.sampleStatus().name(),
          StatsCoverageResponse.from(meta.coverage()),
          populationUnit,
          null);
    }
  }

  @Schema(description = "정규화한 조건(기본값 포함)")
  public record StatsConditionsResponse(
      @NullableResponse String server,
      @NullableResponse @Schema(allowableValues = {"DEALER", "SUPPORT"}) String role,
      @NullableResponse String className,
      @Schema(description = "최근 확인 기간(일): 7, 30, 90") int activeDays,
      BigDecimal itemLevelMin,
      @NullableResponse BigDecimal itemLevelMax,
      @NullableResponse BigDecimal combatPowerMin,
      @NullableResponse BigDecimal combatPowerMax,
      @Schema(description = "원정대(같은 서버) 대표 캐릭터(아이템 레벨 최고)만") boolean representativeOnly,
      @Schema(
              description =
                  "랭킹에 직업을 둘 이상 준 때만: 정렬·중복 없는 직업 이름(이때 className은 null). 직업이 하나거나 없으면 빠진다(응답이 예전과 같음)")
          @com.loakraken.common.api.NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          List<String> classNames,
      @Schema(description = "랭킹에 길드(guild)를 준 때만: 요청한 길드 이름(앞뒤 공백 없음). 없으면 빠진다(응답이 예전과 같음)")
          @com.loakraken.common.api.NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String guild) {
    static StatsConditionsResponse from(StatsConditions conditions) {
      return new StatsConditionsResponse(
          conditions.server(),
          conditions.role() == null ? null : conditions.role().name(),
          conditions.className(),
          conditions.activeDays(),
          conditions.itemLevelMin(),
          conditions.itemLevelMax(),
          conditions.combatPowerMin(),
          conditions.combatPowerMax(),
          conditions.representativeOnly(),
          conditions.classNames(),
          conditions.guild());
    }
  }

  @Schema(description = "수집 범위. 표본이 어디까지 모였는지 보여 줍니다.")
  public record StatsCoverageResponse(
      @Schema(description = "프로필(전투력)을 확인한 캐릭터 수") long observedCharacters,
      @Schema(description = "원정대로 발견한 캐릭터 포함 전체") long knownCharacters,
      @Schema(description = "원정대를 훑은 계정 수") long discoveredAccounts) {
    static StatsCoverageResponse from(StatsPort.Coverage coverage) {
      return new StatsCoverageResponse(
          coverage.observedCharacters(), coverage.knownCharacters(), coverage.discoveredAccounts());
    }
  }

  public record StatsSummaryResponse(
      StatsMetaResponse meta,
      @NullableResponse BigDecimal itemLevelMean,
      @NullableResponse BigDecimal itemLevelMedian,
      @NullableResponse BigDecimal combatPowerMedian,
      @NullableResponse @Schema(description = "전투력 상위 10% 기준선(90번째 백분위수)")
          BigDecimal combatPowerP90,
      long dealers,
      long supports,
      @Schema(description = "역할을 판정하지 못한 캐릭터 수") long unknownRole,
      @NullableResponse @Schema(description = "역할 판정 캐릭터 중 서포터 비율(%)") BigDecimal supportShare,
      @NullableResponse
          @Schema(description = "4티어 보석(겁화·작열·광휘) 캐릭터별 평균 레벨의 평균. 보석 기록이 없으면 null(30명 미만이면 참고값)")
          BigDecimal gemMeanLevel,
      @Schema(description = "보석 평균을 계산한 캐릭터 수") long gemSample) {
    static StatsSummaryResponse from(StatsQueryService.SummaryResult result) {
      return new StatsSummaryResponse(
          StatsMetaResponse.from(result.meta()),
          result.itemLevelMean(),
          result.itemLevelMedian(),
          result.combatPowerMedian(),
          result.combatPowerP90(),
          result.dealers(),
          result.supports(),
          result.unknownRole(),
          result.supportShare(),
          result.gemMeanLevel(),
          result.gemSample());
    }
  }

  public record StatsPercentilesResponse(
      BigDecimal p10, BigDecimal p25, BigDecimal p50, BigDecimal p75, BigDecimal p90) {}

  public record StatsClassRowResponse(
      String className,
      long count,
      @NullableResponse @Schema(description = "모집단 대비 비율(%)") BigDecimal share,
      long dealers,
      long supports,
      long unknownRole,
      @NullableResponse
          @Schema(description = "딜러·서포터 겸용 직업(바드·홀리나이트·도화가·발키리)만. 역할 판정 캐릭터 중 서포터 비율(%)")
          BigDecimal supportShare,
      @NullableResponse BigDecimal itemLevelMean,
      @NullableResponse BigDecimal gemMeanLevel,
      @NullableResponse @Schema(description = "전투력 분위수") StatsPercentilesResponse combatPower,
      @Schema(allowableValues = {"COLLECTING", "READY"}) String sampleStatus) {}

  @Schema(
      description =
          "최고 전투력은 그 캐릭터의 관측 이력 전체에서 가장 높았던 전투력입니다(랭킹 bestCombatPower와 같음). 표본 30 미만이면 mean·max·percentiles는 null입니다")
  public record StatsBestCombatPowerRowResponse(
      long count,
      @NullableResponse @Schema(description = "평균, 소수 둘째 자리") BigDecimal mean,
      @NullableResponse @Schema(description = "최고값") BigDecimal max,
      @NullableResponse @Schema(description = "분위수(p50 = 중앙값)")
          StatsPercentilesResponse percentiles,
      @Schema(allowableValues = {"COLLECTING", "READY"}) String sampleStatus) {
    static StatsBestCombatPowerRowResponse from(StatsQueryService.BestCombatPowerStat row) {
      return new StatsBestCombatPowerRowResponse(
          row.count(),
          row.mean(),
          row.max(),
          row.percentiles() == null
              ? null
              : new StatsPercentilesResponse(
                  row.percentiles().p10(),
                  row.percentiles().p25(),
                  row.percentiles().p50(),
                  row.percentiles().p75(),
                  row.percentiles().p90()),
          row.sampleStatus().name());
    }
  }

  public record StatsBestCombatPowerClassResponse(
      String className, StatsBestCombatPowerRowResponse value) {}

  @Schema(
      description =
          "meta.population은 최고 전투력이 있는 캐릭터 수입니다. 필터의 combatPowerMin·Max는 최고 전투력이 아니라 지금 전투력에 걸립니다")
  public record StatsBestCombatPowerResponse(
      StatsMetaResponse meta,
      StatsBestCombatPowerRowResponse overall,
      @Schema(description = "직업별, 인원 많은 순(같으면 직업 이름순)")
          List<StatsBestCombatPowerClassResponse> classes) {
    static StatsBestCombatPowerResponse from(StatsQueryService.BestCombatPowerResult result) {
      return new StatsBestCombatPowerResponse(
          StatsMetaResponse.from(result.meta()),
          StatsBestCombatPowerRowResponse.from(result.overall()),
          result.classes().stream()
              .map(
                  row ->
                      new StatsBestCombatPowerClassResponse(
                          row.className(), StatsBestCombatPowerRowResponse.from(row)))
              .toList());
    }
  }

  /** 구성 블록(B4). 직업군 비율은 직업 행의 인원을 화면의 직업군 표로 묶는다. */
  public record StatsCompositionResponse(
      @Schema(description = "딜러: 서포터 겸용 직업(바드·홀리나이트·도화가·발키리)이 아닌 직업의 모든 캐릭터(직업만으로 딜러)") long dealer,
      @Schema(description = "서포터 직업 딜러: 겸용 직업 중 딜러로 판정한 캐릭터") long supportClassDealer,
      @Schema(description = "서포터: 겸용 직업 중 서포터로 판정한 캐릭터") long support,
      @Schema(description = "역할 미확인: 겸용 직업 중 역할을 아직 판정하지 못한 캐릭터") long unknownRole) {}

  public record StatsClassesResponse(
      StatsMetaResponse meta,
      List<StatsClassRowResponse> rows,
      @Schema(description = "구성 블록: 표본을 역할로 나눈 수(네 값의 합 = 표본)")
          StatsCompositionResponse composition) {
    static StatsClassesResponse from(StatsQueryService.ClassesResult result) {
      var composition = result.composition();
      return new StatsClassesResponse(
          StatsMetaResponse.from(result.meta()),
          result.rows().stream().map(StatsClassesResponse::row).toList(),
          new StatsCompositionResponse(
              composition.dealer(),
              composition.supportClassDealer(),
              composition.support(),
              composition.unknownRole()));
    }

    static StatsClassRowResponse row(StatsQueryService.ClassStat row) {
      return new StatsClassRowResponse(
          row.className(),
          row.count(),
          row.share(),
          row.dealers(),
          row.supports(),
          row.unknownRole(),
          row.supportShare(),
          row.itemLevelMean(),
          row.gemMeanLevel(),
          row.combatPower() == null
              ? null
              : new StatsPercentilesResponse(
                  row.combatPower().p10(),
                  row.combatPower().p25(),
                  row.combatPower().p50(),
                  row.combatPower().p75(),
                  row.combatPower().p90()),
          row.sampleStatus().name());
    }
  }

  public record StatsClassEngravingRowResponse(
      @Schema(description = "직업 각인(공식 아크 패시브 칭호 원문, 랭킹 직업 각인 필터와 같은 표기)") String classEngraving,
      @Schema(description = "직업별 통계와 같은 값(share는 같은 모집단 대비)") StatsClassRowResponse stats) {}

  public record StatsClassCountResponse(String className, long count) {}

  public record StatsClassEngravingTableResponse(
      StatsMetaResponse meta,
      @Schema(description = "직업 각인별, 인원 많은 순(같으면 직업·직업 각인 이름순)")
          List<StatsClassEngravingRowResponse> rows,
      @Schema(description = "직업별 직업 각인 미확인 수(장비를 관측하지 않았거나 직업 각인이 없는 캐릭터). 행에는 들어가지 않습니다")
          List<StatsClassCountResponse> unknownByClass) {
    static StatsClassEngravingTableResponse from(
        StatsQueryService.ClassEngravingTableResult result) {
      return new StatsClassEngravingTableResponse(
          StatsMetaResponse.from(result.meta()),
          result.rows().stream()
              .map(
                  row ->
                      new StatsClassEngravingRowResponse(
                          row.classEngraving(), StatsClassesResponse.row(row.stats())))
              .toList(),
          result.unknownByClass().stream()
              .map(count -> new StatsClassCountResponse(count.className(), count.count()))
              .toList());
    }
  }

  public record StatsServerRowResponse(
      String serverName,
      long count,
      @NullableResponse BigDecimal share,
      @NullableResponse BigDecimal itemLevelMedian,
      @NullableResponse BigDecimal combatPowerMedian,
      @Schema(description = "필터와 무관하게 이 서버에서 알고 있는 전체 캐릭터 수(원정대로 발견한 캐릭터 포함)") long knownCharacters,
      @Schema(description = "이 서버에서 수집한 원정대 수(roster_key 기준)") long rosters,
      @Schema(allowableValues = {"COLLECTING", "READY"}) String sampleStatus,
      @Schema(description = "딜러 수(직업 행과 같은 판정)") long dealers,
      @Schema(description = "서포터 수") long supports,
      @Schema(description = "역할을 판정하지 못한 수") long unknownRole,
      @NullableResponse @Schema(description = "평균 아이템 레벨, 소수 둘째 자리") BigDecimal itemLevelMean,
      @NullableResponse @Schema(description = "전투력 분위수(직업 행과 같음). 표본 30 미만이면 null")
          StatsPercentilesResponse combatPower) {}

  public record StatsServersResponse(StatsMetaResponse meta, List<StatsServerRowResponse> rows) {
    static StatsServersResponse from(StatsQueryService.ServersResult result) {
      return new StatsServersResponse(
          StatsMetaResponse.from(result.meta()),
          result.rows().stream()
              .map(
                  row ->
                      new StatsServerRowResponse(
                          row.serverName(),
                          row.count(),
                          row.share(),
                          row.itemLevelMedian(),
                          row.combatPowerMedian(),
                          row.knownCharacters(),
                          row.rosters(),
                          row.sampleStatus().name(),
                          row.dealers(),
                          row.supports(),
                          row.unknownRole(),
                          row.itemLevelMean(),
                          row.combatPower() == null
                              ? null
                              : new StatsPercentilesResponse(
                                  row.combatPower().p10(),
                                  row.combatPower().p25(),
                                  row.combatPower().p50(),
                                  row.combatPower().p75(),
                                  row.combatPower().p90())))
              .toList());
    }
  }

  @Schema(description = "구간 [from, to)")
  public record StatsBinResponse(BigDecimal from, BigDecimal to, long count) {}

  public record StatsGemLevelsResponse(
      StatsMetaResponse meta,
      @Schema(description = "보석을 관측한 표본 = 구간 수의 합(모집단 meta.population보다 작을 수 있음)") long gemSample,
      @Schema(
              description =
                  "'5 미만'(from null, to 5.0), 5.0~9.5(0.5 단위, to 미포함), 10.0(to null) 순. 빈 구간은 0")
          List<StatsGemLevelBinResponse> bins) {
    static StatsGemLevelsResponse from(StatsQueryService.GemLevelsResult result) {
      return new StatsGemLevelsResponse(
          StatsMetaResponse.from(result.meta()),
          result.gemSample(),
          result.bins().stream()
              .map(bin -> new StatsGemLevelBinResponse(bin.from(), bin.to(), bin.count()))
              .toList());
    }
  }

  public record StatsLevelCombatPowerResponse(
      @Schema(description = "meta.population = 전투력이 있는 캐릭터 수(구간 count의 합)") StatsMetaResponse meta,
      @Schema(
              description =
                  "아이템 레벨 5 단위 구간(오름차순, 사람이 있는 구간만). median은 count가 meta.minSample(30) 이상일 때만")
          List<StatsLevelCombatPowerBucketResponse> buckets) {
    static StatsLevelCombatPowerResponse from(StatsQueryService.LevelCombatPowerResult result) {
      return new StatsLevelCombatPowerResponse(
          StatsMetaResponse.from(result.meta()),
          result.buckets().stream()
              .map(
                  bucket ->
                      new StatsLevelCombatPowerBucketResponse(
                          bucket.from(), bucket.to(), bucket.count(), bucket.median()))
              .toList());
    }
  }

  public record StatsLevelCombatPowerBucketResponse(
      @Schema(description = "아이템 레벨 하한(포함)") BigDecimal from,
      @Schema(description = "아이템 레벨 상한(미포함, 하한 + 5)") BigDecimal to,
      @Schema(description = "전투력이 있는 캐릭터 수") long count,
      @Schema(description = "전투력 중앙값(요약 중앙값과 같은 계산). count가 30 미만이면 null") @NullableResponse
          BigDecimal median) {}

  public record StatsGemLevelBinResponse(
      @Schema(description = "구간 하한(포함). '5 미만' 구간은 null") @NullableResponse BigDecimal from,
      @Schema(description = "구간 상한(미포함). 10.0 구간은 null") @NullableResponse BigDecimal to,
      long count) {}

  public record StatsPercentileOfResponse(
      BigDecimal value,
      @Schema(description = "이 값보다 큰 캐릭터 수 + 1") long rank,
      long total,
      @NullableResponse @Schema(description = "상위 몇 %인지(소수 둘째 자리 올림)") BigDecimal topPercent,
      @NullableResponse
          @Schema(allowableValues = {"TOP1", "TOP5", "TOP10", "TOP25", "TOP50", "REST"})
          String tier) {}

  public record StatsDistributionResponse(
      StatsMetaResponse meta,
      @Schema(allowableValues = {"COMBAT_POWER", "ITEM_LEVEL"}) String metric,
      BigDecimal width,
      @Schema(description = "관측값이 있는 구간만(오름차순). 빈 구간은 생략합니다") List<StatsBinResponse> bins,
      @NullableResponse @Schema(description = "percentileOf를 줬을 때만")
          StatsPercentileOfResponse percentileOf,
      @NullableResponse
          @Schema(
              description =
                  "'상위 N%' 기준값(N = 1·5·10·25·50·75 오름차순). rank = ⌊N × 모집단 / 100⌋, value = 그 순위(내림차순)의 값 — 이 값 이상이면 percentileOf.topPercent ≤ N. COMBAT_POWER만, 표본이 READY가 아니면 null, rank가 0인 항목은 빠짐")
          List<StatsTopPercentCutoffResponse> topPercentCutoffs) {
    static StatsDistributionResponse from(StatsQueryService.DistributionResult result) {
      var of = result.percentileOf();
      var cutoffs = result.topPercentCutoffs();
      return new StatsDistributionResponse(
          StatsMetaResponse.from(result.meta()),
          result.metric().name(),
          result.width(),
          result.bins().stream()
              .map(bin -> new StatsBinResponse(bin.from(), bin.to(), bin.count()))
              .toList(),
          of == null
              ? null
              : new StatsPercentileOfResponse(
                  of.value(),
                  of.rank(),
                  of.total(),
                  of.topPercent(),
                  of.tier() == null ? null : of.tier().name()),
          cutoffs == null
              ? null
              : cutoffs.stream()
                  .map(
                      cutoff ->
                          new StatsTopPercentCutoffResponse(
                              cutoff.topPercent(), cutoff.rank(), cutoff.value()))
                  .toList());
    }
  }

  public record StatsTopPercentCutoffResponse(
      @Schema(description = "상위 몇 %인지(1·5·10·25·50·75)") int topPercent,
      @Schema(description = "기준 순위(내림차순)") long rank,
      @Schema(description = "그 순위의 값") BigDecimal value) {}

  public record StatsSnapshotResponse(
      @Schema(
              description =
                  "latest(마지막 집계) 또는 일별 스냅숏 날짜(KST, yyyy-MM-dd). 일별은 최신순으로 latest 뒤에 온다(만든 날만)",
              example = "latest")
          String snapshot,
      @Schema(description = "latest는 집계 시각, 일별은 만든 시각") Instant aggregatedAt,
      @Schema(description = "latest는 기본 조건 모집단, 일별은 그날 직업 비율의 분모(1~4명 칸을 뺀 합)") long population) {}

  @Schema(description = "직업 비율 추이(전체 서버만). dates는 날짜순이고, 만든 날만 있다(빠진 날은 그리지 않음)")
  public record StatsClassShareTrendResponse(
      @Schema(description = "요청한 기간(일, 오늘 포함)", example = "30") int days,
      @Schema(description = "이 응답의 데이터 시기(요청한 시기, 1 개편 전, 2 2부부터)", example = "1") int era,
      List<StatsClassShareDayResponse> dates) {
    static StatsClassShareTrendResponse from(StatsQueryService.ClassShareTrendResult result) {
      return new StatsClassShareTrendResponse(
          result.days(),
          result.era(),
          result.dates().stream()
              .map(
                  day ->
                      new StatsClassShareDayResponse(
                          day.date(),
                          day.population(),
                          day.classes().stream()
                              .map(
                                  row ->
                                      new StatsClassShareResponse(
                                          row.className(),
                                          row.characters(),
                                          row.dealers(),
                                          row.supports(),
                                          row.share()))
                              .toList()))
              .toList());
    }
  }

  @Schema(
      description =
          "캐릭터 순위 기록. points는 날짜순이고 만든 날만 있다(빠진 날은 그리지 않음). 모르는 캐릭터·처리정지 캐릭터·기록 없는 캐릭터는 모두 points가 빈 같은 답이다(이름·서버를 되돌려 주지 않음)")
  public record StatsRankHistoryResponse(
      @Schema(description = "순위 지표: COMBAT_POWER 또는 ITEM_LEVEL", example = "COMBAT_POWER")
          String metric,
      @Schema(description = "기간(일, 오늘 포함) = 순위 보관 기간", example = "35") int days,
      @Schema(description = "이 응답의 데이터 시기(요청한 시기, 1 개편 전, 2 2부부터)", example = "1") int era,
      List<StatsRankHistoryPointResponse> points) {
    static StatsRankHistoryResponse from(StatsQueryService.RankHistoryResult result) {
      return new StatsRankHistoryResponse(
          result.metric().name(),
          result.days(),
          result.era(),
          result.points().stream()
              .map(
                  point ->
                      new StatsRankHistoryPointResponse(
                          point.date(), point.rankAll(), point.rankServer(), point.rankClass()))
              .toList());
    }
  }

  public record StatsRankHistoryPointResponse(
      @Schema(description = "스냅숏 날짜(KST)") java.time.LocalDate date,
      @Schema(description = "전체 순위(/rankings 필터 없음과 같은 RANK, 동률 같은 순위)") long rankAll,
      @Schema(description = "같은 서버 안 순위(/rankings server만)") long rankServer,
      @Schema(description = "같은 직업 안 순위(전체 서버, /rankings className 하나만)") long rankClass) {}

  public record StatsClassShareDayResponse(
      @Schema(description = "스냅숏 날짜(KST)") java.time.LocalDate date,
      @Schema(description = "그날 분모: 보이는 직업 칸(characters가 있는 칸)의 합") long population,
      List<StatsClassShareResponse> classes) {}

  @Schema(
      description =
          "직업 한 칸. 1~4명 칸은 비운다(null): characters가 1~4면 characters·share, 딜러·서포터·역할 모름 가운데 하나라도 1~4면 dealers·supports")
  public record StatsClassShareResponse(
      String className,
      @NullableResponse Long characters,
      @NullableResponse Long dealers,
      @NullableResponse Long supports,
      @NullableResponse @Schema(description = "characters / population %, 소수 둘째 자리")
          BigDecimal share) {}

  public record StatsSnapshotsResponse(List<StatsSnapshotResponse> snapshots) {
    static StatsSnapshotsResponse from(StatsQueryService.SnapshotsResult result) {
      return new StatsSnapshotsResponse(
          result.snapshots().stream()
              .map(
                  snapshot ->
                      new StatsSnapshotResponse(
                          snapshot.snapshot(), snapshot.aggregatedAt(), snapshot.population()))
              .toList());
    }
  }

  public record StatsRankedCharacterResponse(
      @Schema(description = "동률은 같은 순위(1, 1, 3)") long rank,
      String characterName,
      String serverName,
      String className,
      @NullableResponse @Schema(allowableValues = {"DEALER", "SUPPORT"}) String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      @NullableResponse BigDecimal topPercent,
      @NullableResponse
          @Schema(allowableValues = {"TOP1", "TOP5", "TOP10", "TOP25", "TOP50", "REST"})
          String tier,
      @NullableResponse @Schema(description = "관측한 최고 전투력(LOAKraken이 기록한 값 중 최고)")
          BigDecimal bestCombatPower,
      @NullableResponse
          @Schema(description = "아크 패시브 진화·깨달음·도약 포인트(마지막으로 관측한 장비 기준). 관측하지 않았으면 null")
          StatsArkPassivePointsResponse arkPassivePoints,
      @NullableResponse @Schema(description = "직업 각인(깨달음 직업 노드, 공식 아크 패시브 칭호). 관측하지 않았으면 null")
          String classEngraving,
      @NullableResponse
          @Schema(description = "에스더 무기 강화·엘라 부여 단계(마지막으로 관측한 장비 기준). 에스더 무기가 아니거나 관측하지 않았으면 null")
          StatsEstherWeaponResponse estherWeapon,
      @NullableResponse @Schema(description = IMAGE_URL) String imageUrl,
      @Schema(
              description =
                  "길드 필터(guild)를 줬을 때만: 그 캐릭터의 길드 이름(캐릭터를 마지막으로 조회·수집한 때의 공식 프로필 값). 필터가 없으면 빠진다(응답이 예전과 같음)")
          @NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String guildName,
      @Schema(
              description =
                  "meta.previousSnapshotDate가 있을 때만: 그날 같은 보기(필터 없음이면 전체, server만이면 그 서버, className 하나만이면 그 직업)에서의 순위. 그날 순위에 없던 캐릭터(새로 들어옴)면 빠진다. 변화 = previousRank − rank(양수면 오름)",
              example = "12")
          @NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          Long previousRank) {}

  static final String IMAGE_URL =
      "캐릭터 이미지 주소(공식 프로필 CharacterImage, 공식 이미지 서버 주소 그대로). 이미지는 저장하지 않고 주소만 줍니다. 받은 적이 없으면 null";

  public record StatsEstherWeaponResponse(
      @NullableResponse @Schema(description = "강화 단계(이름 앞 +N)") Integer refineLevel,
      @NullableResponse @Schema(description = "엘라 부여 단계") Integer ellaStage) {}

  public record StatsArkPassivePointsResponse(
      @NullableResponse Integer evolution,
      @NullableResponse Integer enlightenment,
      @NullableResponse Integer leap) {}

  /** 팔찌·젬 효율 랭킹(L38·L39). 두 경로가 같은 모양이다. */
  public record StatsEfficiencyRankingResponse(
      StatsMetaResponse meta,
      @Schema(
              description = "BRACELET(팔찌 효율) 또는 ARK_GRID_GEM(젬 효율)",
              allowableValues = {"BRACELET", "ARK_GRID_GEM"})
          String kind,
      @Schema(
              description = "순위에 쓴 계산 규칙 버전. 이 버전으로 계산된 값만 셉니다. 값의 정의도 이 버전으로 구분합니다(경로 설명)",
              example = "bracelet-real-v1")
          String ruleVersion,
      @Schema(
              description =
                  "순위 대상: 캐릭터 검색으로 장비를 관측해 효율을 계산한 캐릭터(딜러, 계산이 된 값만)입니다. 수집기만 거친 캐릭터는 들어가지 않습니다. 계산 모델이 바뀌면 다음 관측 때 갱신된 캐릭터부터 다시 셉니다.")
          String populationNote,
      int page,
      int size,
      @Schema(description = "효율 높은 순. 전체 순위 대상 수는 meta.population")
          List<StatsEfficiencyRankedCharacterResponse> rows,
      @Schema(
              description =
                  "2부 대비 끄기 스위치로 이 랭킹을 계산하지 않을 때만: GAME_UPDATE_UNSUPPORTED(전투력 화면의 reasonCode와 같은 코드). 이때 rows는 비고 meta.population은 0입니다. 보통의 빈 랭킹(표본 모으는 중)과 가르는 데 씁니다. 스위치가 꺼져 있으면 빠집니다(응답이 예전과 같음)",
              example = "GAME_UPDATE_UNSUPPORTED")
          @NullableResponse
          @com.loakraken.common.api.OptionalResponse
          @com.fasterxml.jackson.annotation.JsonInclude(
              com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
          String unavailableReasonCode) {
    static final String POPULATION = "캐릭터 검색으로 장비를 관측해 효율을 계산한 캐릭터만 순위에 들어갑니다.";

    static StatsEfficiencyRankingResponse from(StatsQueryService.EfficiencyRankingResult result) {
      return new StatsEfficiencyRankingResponse(
          StatsMetaResponse.from(result.meta()),
          result.kind().name(),
          result.ruleVersion(),
          POPULATION,
          result.page(),
          result.size(),
          result.rows().stream()
              .map(
                  row ->
                      new StatsEfficiencyRankedCharacterResponse(
                          row.rank(),
                          row.characterName(),
                          row.serverName(),
                          row.className(),
                          row.position(),
                          row.itemLevel(),
                          row.combatPower(),
                          row.value(),
                          row.observedAt(),
                          row.topPercent(),
                          row.tier() == null ? null : row.tier().name(),
                          row.imageUrl()))
              .toList(),
          result.unavailableReasonCode());
    }
  }

  public record StatsEfficiencyRankedCharacterResponse(
      @Schema(description = "동률은 같은 순위(1, 1, 3)") long rank,
      String characterName,
      String serverName,
      String className,
      @NullableResponse @Schema(allowableValues = {"DEALER", "SUPPORT"}) String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      @Schema(description = "효율 %(소수 둘째 자리). 정의는 ruleVersion에 따릅니다(경로 설명)") BigDecimal valuePercent,
      @Schema(description = "효율을 계산한 관측 시각") java.time.Instant observedAt,
      @NullableResponse BigDecimal topPercent,
      @NullableResponse
          @Schema(allowableValues = {"TOP1", "TOP5", "TOP10", "TOP25", "TOP50", "REST"})
          String tier,
      @NullableResponse @Schema(description = IMAGE_URL) String imageUrl) {}

  public record StatsRankingResponse(
      StatsMetaResponse meta,
      @Schema(allowableValues = {"COMBAT_POWER", "ITEM_LEVEL"}) String metric,
      int page,
      int size,
      @Schema(description = "전체 순위 대상 수는 meta.population") List<StatsRankedCharacterResponse> rows,
      @NullableResponse @Schema(description = "요청한 직업 각인(직업 각인 목록의 표기). 필터를 쓰지 않으면 null")
          String classEngraving,
      @NullableResponse
          @Schema(
              description =
                  "직업 각인 필터를 켰을 때, 같은 조건에서 직업 각인을 모르는(장비를 관측하지 않았거나 직업 각인이 없는(깨달음 노드 없음)) 캐릭터 수. 이 캐릭터들은 순위에 들어가지 않습니다. 필터를 쓰지 않거나 세지 못하면 null")
          Long classEngravingUnknown) {
    static StatsRankingResponse from(StatsQueryService.RankingResult result) {
      return new StatsRankingResponse(
          StatsMetaResponse.from(result.meta())
              .withPreviousSnapshotDate(result.previousSnapshotDate()),
          result.metric().name(),
          result.page(),
          result.size(),
          result.rows().stream()
              .map(
                  row ->
                      new StatsRankedCharacterResponse(
                          row.rank(),
                          row.characterName(),
                          row.serverName(),
                          row.className(),
                          row.position(),
                          row.itemLevel(),
                          row.combatPower(),
                          row.topPercent(),
                          row.tier() == null ? null : row.tier().name(),
                          row.bestCombatPower(),
                          row.arkPassive() == null
                                  || (row.arkPassive().evolution() == null
                                      && row.arkPassive().enlightenment() == null
                                      && row.arkPassive().leap() == null)
                              ? null
                              : new StatsArkPassivePointsResponse(
                                  row.arkPassive().evolution(),
                                  row.arkPassive().enlightenment(),
                                  row.arkPassive().leap()),
                          row.arkPassive() == null ? null : row.arkPassive().classEngraving(),
                          row.estherWeapon() == null
                              ? null
                              : new StatsEstherWeaponResponse(
                                  row.estherWeapon().refineLevel(), row.estherWeapon().ellaStage()),
                          row.imageUrl(),
                          row.guildName(),
                          row.previousRank()))
              .toList(),
          result.classEngraving(),
          result.classEngravingUnknown());
    }
  }

  /** 랭킹 직업 각인 선택지(#618). */
  public record StatsClassEngravingsResponse(
      String className,
      @Schema(description = "직업 각인 목록 순서. 랭킹 classEngraving에 그대로 넣을 수 있는 값")
          List<StatsClassEngravingResponse> classEngravings,
      @NullableResponse
          @Schema(
              description =
                  "같은 조건에서 직업 각인을 모르는(장비를 관측하지 않았거나 직업 각인이 없는(깨달음 노드 없음)) 캐릭터 수. 세지 못하면 null")
          Long unknown,
      @NullableResponse @Schema(description = "수를 센 시각(10분 캐시). 세지 못하면 null")
          Instant aggregatedAt) {
    static StatsClassEngravingsResponse from(StatsQueryService.ClassEngravingsResult result) {
      return new StatsClassEngravingsResponse(
          result.className(),
          result.classEngravings().stream()
              .map(row -> new StatsClassEngravingResponse(row.name(), row.count()))
              .toList(),
          result.unknown(),
          result.aggregatedAt());
    }
  }

  public record StatsClassEngravingResponse(
      @Schema(description = "직업 각인(공식 아크 패시브 칭호 표기)") String name,
      @NullableResponse
          @Schema(description = "같은 조건 모집단에서 마지막으로 관측한 장비의 직업 각인이 이 값인 캐릭터 수. 세지 못하면 null")
          Long count) {}

  public record StatsRankEntryResponse(
      @Schema(allowableValues = {"COMBAT_POWER", "ITEM_LEVEL"}) String metric,
      @Schema(allowableValues = {"ALL", "SERVER", "CLASS", "SERVER_CLASS"}) String scope,
      @NullableResponse
          @Schema(description = "SERVER면 서버명, CLASS면 직업명, SERVER_CLASS면 \"서버/직업\". ALL이면 null")
          String scopeValue,
      long rank,
      long total,
      @NullableResponse BigDecimal topPercent,
      @NullableResponse
          @Schema(allowableValues = {"TOP1", "TOP5", "TOP10", "TOP25", "TOP50", "REST"})
          String tier,
      @Schema(allowableValues = {"COLLECTING", "READY"}) String sampleStatus,
      @NullableResponse
          @Schema(
              description =
                  "한 단계 높은 티어. 지금 TOP1이거나, 표본 30 미만(tier null)이거나, 인원이 적어 그 티어에 닿을 수 있는 순위가 없으면(⌊상한% × total / 100⌋ = 0) null",
              allowableValues = {"TOP1", "TOP5", "TOP10", "TOP25", "TOP50"})
          String nextTier,
      @NullableResponse
          @Schema(
              description =
                  "다음 티어 경계값: 나를 뺀 모집단에서 K번째(K = ⌊다음 티어 상한% × total / 100⌋)로 높은 값. 이 값과 같아지면 다음 티어가 됩니다. nextTier가 null이면 null")
          BigDecimal nextTierValue,
      @NullableResponse @Schema(description = "경계값 − 지금 값(0보다 큼). nextTier가 null이면 null")
          BigDecimal nextTierGap) {}

  public record StatsCharacterRankResponse(
      String characterName,
      String serverName,
      String className,
      @NullableResponse @Schema(allowableValues = {"DEALER", "SUPPORT"}) String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      @NullableResponse Instant refreshedAt,
      @Schema(
              description =
                  "순위 공개 여부. 지금은 늘 VISIBLE이다(HIDDEN은 더 이상 쓰지 않음). included와 entries의 sampleStatus로 판단한다",
              allowableValues = {"VISIBLE", "HIDDEN"})
          String rankVisibility,
      @Schema(
              description =
                  "조건(최근 확인 기간·레벨 범위 등)의 모집단에 들어가는가. false면 entries는 빈 배열. HIDDEN이면 항상 false")
          boolean included,
      StatsConditionsResponse conditions,
      Instant aggregatedAt,
      String ruleVersion,
      int minSample,
      List<StatsRankEntryResponse> entries) {
    static StatsCharacterRankResponse from(StatsQueryService.CharacterRankResult result) {
      return new StatsCharacterRankResponse(
          result.characterName(),
          result.serverName(),
          result.className(),
          result.position(),
          result.itemLevel(),
          result.combatPower(),
          result.refreshedAt(),
          result.rankVisibility().name(),
          result.included(),
          StatsConditionsResponse.from(result.conditions()),
          result.aggregatedAt(),
          result.ruleVersion(),
          result.minSample(),
          result.entries().stream()
              .map(
                  entry ->
                      new StatsRankEntryResponse(
                          entry.metric().name(),
                          entry.scope().name(),
                          entry.scopeValue(),
                          entry.rank(),
                          entry.total(),
                          entry.topPercent(),
                          entry.tier() == null ? null : entry.tier().name(),
                          entry.sampleStatus().name(),
                          entry.nextTier() == null ? null : entry.nextTier().name(),
                          entry.nextTierValue(),
                          entry.nextTierGap()))
              .toList());
    }
  }
}
