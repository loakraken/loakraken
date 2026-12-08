package com.loakraken.stats.application;

import com.loakraken.common.api.BusinessException;
import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.domain.ClassBuilds;
import com.loakraken.stats.domain.ClassEngravingCatalog;
import com.loakraken.stats.domain.GuildDetail;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import com.loakraken.stats.domain.StatsRules.Metric;
import com.loakraken.stats.domain.StatsRules.SampleStatus;
import com.loakraken.stats.domain.StatsRules.Tier;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 통계·랭킹 조회(stats-v1). 요청마다 SQL로 집계하고 조건별로 10분 캐시한다. 공식 API를 부르지 않는다.
 *
 * <p>표본이 MIN_SAMPLE(30) 미만이면 sampleStatus=COLLECTING이고 분위수(p90·백분위 5개)·백분위·티어는 null이다. 평균 아이템
 * 레벨·중앙값·서포터 비율·보석 평균은 표본 1명 이상이면 참고값으로 준다(#273, 사용자 지적 PM 총괄 10-10 23:50). 인원 수와 순위는 그대로 준다.
 */
@Service
public class StatsQueryService {
  private static final Logger log = LoggerFactory.getLogger(StatsQueryService.class);
  public static final int MAX_BINS = 300;
  public static final int MAX_RANKING_OFFSET = 10_000;
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  private final StatsPort stats;
  private final StatsCache cache;
  private final Clock clock;

  /**
   * 빌드 통계 코어·스킬 항목(details)의 v2 표본 하한. 운영은 기본값 30(MIN_SAMPLE)이고, 로컬 대조에서만 application-local의 환경 변수로
   * 낮춘다.
   */
  private final int detailMinSample;

  /**
   * 팔찌·젬 효율 랭킹을 실 효율(캐릭터 응답 braceletEfficiency.real·arkGridEfficiency.real과 같은 정의)로 셀지. 기본은 꺼짐(전투력
   * 기여 모델 열) — 실 효율 열은 배포 뒤 관측부터 채워지므로, 표본이 쌓이면 운영 설정으로 켠다.
   */
  private final boolean realEfficiencyRanking;

  public StatsQueryService(StatsPort stats, StatsCache cache, Clock clock, int detailMinSample) {
    this(stats, cache, clock, detailMinSample, false);
  }

  @org.springframework.beans.factory.annotation.Autowired
  public StatsQueryService(
      StatsPort stats,
      StatsCache cache,
      Clock clock,
      @org.springframework.beans.factory.annotation.Value(
              "${stats.class-builds.detail-min-sample:" + StatsRules.MIN_SAMPLE + "}")
          int detailMinSample,
      @org.springframework.beans.factory.annotation.Value("${stats.efficiency-ranking.real:false}")
          boolean realEfficiencyRanking) {
    if (detailMinSample < 1) throw new IllegalArgumentException("detail-min-sample는 1 이상");
    this.stats = stats;
    this.cache = cache;
    this.clock = clock;
    this.detailMinSample = detailMinSample;
    this.realEfficiencyRanking = realEfficiencyRanking;
  }

  private com.loakraken.character.application.CombatPowerGuard guard;

  private DailySnapshotPort dailySnapshots;

  /** 일별 스냅숏 읽기(v0.3.20). 없으면(단위 시험) 어제 순위를 주지 않는다. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void dailySnapshots(DailySnapshotPort dailySnapshots) {
    this.dailySnapshots = dailySnapshots;
  }

  private io.micrometer.core.instrument.MeterRegistry meters;

  /** 지표(캐릭터 순위 기록 결과 수). 없으면(단위 시험) 세지 않는다. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void meters(io.micrometer.core.instrument.MeterRegistry meters) {
    this.meters = meters;
  }

  /** 2부 대비 막기(계약 2026-11-28). 없으면(단위 시험) 거르지 않는다. */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void guard(com.loakraken.character.application.CombatPowerGuard guard) {
    this.guard = guard;
  }

  /** 스위치는 요청마다 읽는다. 카드 끄기가 켜져 있으면 모두, 막기가 켜져 있으면 판정이 있는 행을 뺀다. */
  private StatsPort.ShapeFilter shapeFilter() {
    if (guard == null) return StatsPort.ShapeFilter.NONE;
    if (guard.killed(com.loakraken.character.application.CombatPowerGuard.Surface.CARD))
      return StatsPort.ShapeFilter.ALL;
    return guard.enforced() ? StatsPort.ShapeFilter.FAILED : StatsPort.ShapeFilter.NONE;
  }

  public SummaryResult summary(StatsConditions conditions) {
    return cached(
        "summary:" + key(conditions),
        SummaryResult.class,
        () -> {
          var now = clock.instant();
          var summary = stats.summary(conditions, conditions.since(now));
          var meta = meta(conditions, summary.population(), now);
          boolean ready = meta.sampleStatus() == SampleStatus.READY;
          long known = summary.dealers() + summary.supports();
          // 평균·중앙값·비율은 표본 1명 이상이면 참고값(#273). 분위수(p90)만 30명 기준.
          return new SummaryResult(
              meta,
              summary.itemLevelMean(),
              summary.itemLevelMedian(),
              summary.combatPowerMedian(),
              ready ? summary.combatPowerP90() : null,
              summary.dealers(),
              summary.supports(),
              summary.population() - known,
              known > 0 ? share(summary.supports(), known) : null,
              summary.gemSample() > 0 ? summary.gemMeanLevel() : null,
              summary.gemSample());
        });
  }

  /**
   * 직업 상세 빌드 통계(M12 1단계). 표본은 그 직업 모집단에서 장비 요약이 있는 캐릭터이고, classEngraving이 있으면 그 직업 각인 캐릭터만이다. 표본이
   * 30 미만이면 COLLECTING이고 항목이 모두 빈 목록이다. 직업 각인 비율만은 직업 전체 표본 기준이라 상태를 따로 준다.
   */
  public ClassBuildsResult classBuilds(
      StatsConditions conditions, String classEngraving, int limit, BigDecimal braceletMin) {
    return classBuilds(conditions, classEngraving, limit, braceletMin, ClassBuilds.Fix.NONE);
  }

  /** 지금 데이터 시기의 전투 특성(표시 순서). 빌드 통계 응답의 combatStats(캐시한 결과와 따로 읽는다). */
  public List<String> combatStats() {
    return ClassBuilds.combatStats(gameEra.current());
  }

  /** 팔찌 기준: 요청 값(없으면 1680)과 itemLevelMin 중 큰 값. */
  private static BigDecimal braceletMin(StatsConditions conditions, BigDecimal braceletMin) {
    var bracelet =
        StatsConditions.strip(
            braceletMin == null ? ClassBuilds.DEFAULT_BRACELET_ITEM_LEVEL_MIN : braceletMin);
    return bracelet.compareTo(conditions.itemLevelMin()) < 0 ? conditions.itemLevelMin() : bracelet;
  }

  /**
   * 고정 조건(M26 2단계)을 걸면 직업 각인 비율을 포함한 모든 항목을 고정 조건에 맞는 표본으로 다시 센다. 고정 뒤 표본이 30 미만이면 COLLECTING(칸
   * 없음)이다.
   */
  public ClassBuildsResult classBuilds(
      StatsConditions conditions,
      String classEngraving,
      int limit,
      BigDecimal braceletMin,
      ClassBuilds.Fix fix) {
    requireKnownFix(conditions, braceletMin, fix);
    var effectiveBracelet = braceletMin(conditions, braceletMin);
    return cached(
        // v3: details에 코어 조합(arkGridCoreCombos)이 더해졌다. 예전 캐시 값에는 없어 새 키로 센다(ruleVersion은 그대로).
        "class-builds-v3:"
            + (detailMinSample == StatsRules.MIN_SAMPLE ? "" : "dmin=" + detailMinSample + ":")
            + key(conditions)
            + ":"
            + (classEngraving == null ? "-" : classEngraving)
            + ":"
            + limit
            + ":"
            + effectiveBracelet.toPlainString()
            + (fix.isEmpty() ? "" : ":fix=" + fix.cacheKey()),
        ClassBuildsResult.class,
        () -> {
          var now = clock.instant();
          var page = stats.classBuildSamples(conditions, conditions.since(now));
          var all =
              fix.isEmpty()
                  ? page.samples()
                  : page.samples().stream()
                      .filter(sample -> fix.matches(sample, effectiveBracelet, gameEra.current()))
                      .toList();
          var samples =
              classEngraving == null
                  ? all
                  : all.stream()
                      .filter(sample -> classEngraving.equals(sample.classEngraving()))
                      .toList();
          var status = SampleStatus.of(samples.size());
          var allStatus = SampleStatus.of(all.size());
          var builds =
              status == SampleStatus.READY
                  ? ClassBuilds.aggregate(all, samples, limit, effectiveBracelet, gameEra.current())
                  : ClassBuilds.Result.empty();
          if (allStatus == SampleStatus.READY && status != SampleStatus.READY)
            // 고른 직업 각인 표본이 작아도 직업 각인 비율은 직업 전체 표본으로 준다.
            builds =
                withClassEngravings(
                    builds,
                    ClassBuilds.aggregate(all, all, limit, effectiveBracelet, gameEra.current()));
          return new ClassBuildsResult(
              new Meta(
                  samples.size(),
                  conditions,
                  now,
                  StatsRules.SNAPSHOT_LATEST,
                  ClassBuilds.RULE_VERSION,
                  StatsRules.MIN_SAMPLE,
                  status,
                  cached("coverage", StatsPort.Coverage.class, stats::coverage)),
              conditions.className(),
              classEngraving,
              page.population(),
              effectiveBracelet,
              allStatus,
              ClassBuilds.definitions(gameEra.current()),
              builds,
              ClassBuilds.details(samples, limit, detailMinSample));
        });
  }

  /**
   * 자유 입력인 각인·카드 세트 고정은 고정 없는 기본 빌드 통계(같은 조건, 칸 최대 20개, 캐시)의 칸 이름에 있을 때만 받는다. 없는 이름마다 새 캐시 키·새 집계가
   * 생기지 않게 캐시 전에 400으로 멈춘다(풀스택 PM #503 P2). 칸은 최소 5명이라 드문 각인으로 몇 명을 짚어 보는 것도 막는다.
   */
  private void requireKnownFix(
      StatsConditions conditions, BigDecimal braceletMin, ClassBuilds.Fix fix) {
    if (fix.engravings().isEmpty() && fix.cardSet() == null) return;
    var base =
        classBuilds(conditions, null, ClassBuilds.MAX_LIMIT, braceletMin, ClassBuilds.Fix.NONE)
            .builds();
    var engravings =
        base.engravings().cells().stream()
            .map(ClassBuilds.Cell::key)
            .collect(java.util.stream.Collectors.toSet());
    var cardSets =
        base.cardSets().cells().stream()
            .map(cell -> cell.key().set())
            .collect(java.util.stream.Collectors.toSet());
    if (!engravings.containsAll(fix.engravings())
        || (fix.cardSet() != null && !cardSets.contains(fix.cardSet())))
      throw new BusinessException(StatsErrorCode.STATS_UNKNOWN_FIX);
  }

  /** 상위 목록 상한(PM 판정 D4: 고정 표본 30명 이상일 때만, 최대 30명). */
  public static final int TOP_LIMIT = 30;

  /**
   * @param status 고정(·직업 각인) 뒤 표본 상태. READY가 아니면 rows가 비어 있다(작은 표본에서 누가 쓰는지 드러나지 않게)
   * @param sampleSize 고정 뒤 표본 수
   */
  public record ClassBuildTopResult(
      Meta meta,
      String className,
      String classEngraving,
      SampleStatus status,
      long sampleSize,
      BigDecimal braceletItemLevelMin,
      List<ClassBuildTopRow> rows)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return rows == null
          ? List.of()
          : rows.stream().map(r -> new StatsPort.Named(r.characterName(), r.serverName())).toList();
    }
  }

  /** rank는 이 응답 안에서 1부터(관측 전투력 내림차순, 같으면 아이템 레벨·이름순). */
  public record ClassBuildTopRow(
      int rank,
      String characterName,
      String serverName,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      java.time.Instant observedAt) {}

  /**
   * 이 세팅(직업 각인·고정 조건)을 쓰는 캐릭터 가운데 관측 전투력 상위 30명(M26 2단계). 표본은 빌드 통계와 같다(처리정지 없음). 고정 뒤 표본이 30 미만이면
   * 목록을 주지 않는다.
   */
  public ClassBuildTopResult classBuildTop(
      StatsConditions conditions,
      String classEngraving,
      BigDecimal braceletMin,
      ClassBuilds.Fix fix) {
    requireKnownFix(conditions, braceletMin, fix);
    var effectiveBracelet = braceletMin(conditions, braceletMin);
    return cached(
        "class-builds-top:"
            + key(conditions)
            + ":"
            + (classEngraving == null ? "-" : classEngraving)
            + ":"
            + effectiveBracelet.toPlainString()
            + ":fix="
            + fix.cacheKey(),
        ClassBuildTopResult.class,
        () -> {
          var now = clock.instant();
          var page = stats.classBuildSamples(conditions, conditions.since(now));
          var matched = new ArrayList<StatsPort.ClassBuildCharacter>();
          for (int i = 0; i < page.samples().size(); i++) {
            var sample = page.samples().get(i);
            if (classEngraving != null && !classEngraving.equals(sample.classEngraving())) continue;
            if (!fix.matches(sample, effectiveBracelet, gameEra.current())) continue;
            matched.add(page.characters().get(i));
          }
          var status = SampleStatus.of(matched.size());
          var rows = new ArrayList<ClassBuildTopRow>();
          if (status == SampleStatus.READY) {
            var sorted =
                matched.stream()
                    .sorted(
                        java.util.Comparator.comparing(
                                StatsPort.ClassBuildCharacter::combatPower,
                                java.util.Comparator.nullsLast(
                                    java.util.Comparator.<BigDecimal>reverseOrder()))
                            .thenComparing(
                                StatsPort.ClassBuildCharacter::itemLevel,
                                java.util.Comparator.nullsLast(
                                    java.util.Comparator.<BigDecimal>reverseOrder()))
                            .thenComparing(StatsPort.ClassBuildCharacter::characterName))
                    .limit(TOP_LIMIT)
                    .toList();
            for (var character : sorted)
              rows.add(
                  new ClassBuildTopRow(
                      rows.size() + 1,
                      character.characterName(),
                      character.serverName(),
                      character.itemLevel(),
                      character.combatPower(),
                      character.observedAt()));
          }
          return new ClassBuildTopResult(
              new Meta(
                  matched.size(),
                  conditions,
                  now,
                  StatsRules.SNAPSHOT_LATEST,
                  ClassBuilds.RULE_VERSION,
                  StatsRules.MIN_SAMPLE,
                  status,
                  cached("coverage", StatsPort.Coverage.class, stats::coverage)),
              conditions.className(),
              classEngraving,
              status,
              matched.size(),
              effectiveBracelet,
              List.copyOf(rows));
        });
  }

  private static ClassBuilds.Result withClassEngravings(
      ClassBuilds.Result builds, ClassBuilds.Result source) {
    return new ClassBuilds.Result(
        source.classEngravings(),
        builds.engravingCombos(),
        builds.engravings(),
        builds.evolutionPoints(),
        builds.enlightenmentPoints(),
        builds.leapPoints(),
        builds.damageGems(),
        builds.cooldownGems(),
        builds.cardSets(),
        builds.topStats(),
        builds.braceletStats());
  }

  /** 길드 탭 집계(L36·K28·M10). 관측 길드원이 없으면(처리정지만 있는 길드 포함) 모르는 길드와 같은 404다. 처리정지 여부가 드러나지 않는다. */
  public GuildDetailResult guildDetail(String server, String guild, int activeDays) {
    var conditions =
        new StatsConditions(server, null, null, activeDays, null, null, null, null, false);
    // 요청과 정확히 같은 철자를 먼저 고르므로 캐시 키도 요청 철자 그대로다(대소문자만 다른 요청이 다른 길드일 수 있음).
    // v2: 길드원 묶음 번호(rosterGroup)가 들어간 결과. 옛 결과(번호 없음)를 읽지 않게 키를 바꾼다.
    return cached(
        "guild-detail:v2:" + server + ":" + guild + ":" + activeDays,
        GuildDetailResult.class,
        () -> {
          var now = clock.instant();
          var found = stats.guildMembers(server, guild, conditions.since(now));
          if (found.members().isEmpty())
            throw new BusinessException(StatsErrorCode.STATS_GUILD_NOT_OBSERVED);
          return new GuildDetailResult(
              server,
              found.guildName(),
              activeDays,
              now,
              GuildDetail.aggregate(found.members(), found.rosterKeys()));
        });
  }

  /**
   * 최고 전투력 통계(L5). 표본 30 미만인 칸(전체 포함)은 평균·최고·분위수를 모두 null로 두고 인원과 COLLECTING만 준다(작은 칸의 값은 사실상 한두
   * 사람의 값이라, PM 판정 2026-10-13).
   */
  public BestCombatPowerResult bestCombatPower(StatsConditions conditions) {
    return cached(
        "best-combat-power:" + key(conditions),
        BestCombatPowerResult.class,
        () -> {
          var now = clock.instant();
          var result = stats.bestCombatPower(conditions, conditions.since(now));
          return new BestCombatPowerResult(
              meta(conditions, result.overall().count(), now),
              bestRow(result.overall()),
              result.classes().stream().map(StatsQueryService::bestRow).toList());
        });
  }

  private static BestCombatPowerStat bestRow(StatsPort.BestCombatPowerRow row) {
    var status = SampleStatus.of(row.count());
    if (status != SampleStatus.READY)
      return new BestCombatPowerStat(row.className(), row.count(), null, null, null, status);
    var p = row.percentiles();
    return new BestCombatPowerStat(
        row.className(),
        row.count(),
        row.mean(),
        row.max(),
        p.size() == 5 ? new Percentiles(p.get(0), p.get(1), p.get(2), p.get(3), p.get(4)) : null,
        status);
  }

  public ClassesResult classes(StatsConditions conditions) {
    // v2: 구성(composition)을 더했다(캐시에 남은 이전 모양을 읽지 않게).
    return cached(
        "classes:v2:" + key(conditions),
        ClassesResult.class,
        () -> {
          var now = clock.instant();
          var rows = stats.classes(conditions, conditions.since(now));
          long population = rows.stream().mapToLong(StatsPort.ClassRow::count).sum();
          var result = new ArrayList<ClassStat>();
          for (var row : rows) result.add(classStat(row, population));
          return new ClassesResult(meta(conditions, population, now), result, composition(rows));
        });
  }

  /**
   * 구성 블록(B4): 직업 행을 역할로 나눈다. 서포터 겸용 직업(StatsRules.SUPPORT_CLASSES)이 아닌 직업은 직업만으로 딜러라 모두 dealer, 겸용
   * 직업은 판정한 역할대로 supportClassDealer·support, 역할을 모르면 unknownRole. 네 값의 합은 표본(모집단)과 같다.
   */
  static Composition composition(List<StatsPort.ClassRow> rows) {
    long dealer = 0;
    long supportClassDealer = 0;
    long support = 0;
    long unknownRole = 0;
    for (var row : rows) {
      if (!StatsRules.SUPPORT_CLASSES.contains(row.className())) {
        dealer += row.count();
        continue;
      }
      supportClassDealer += row.dealers();
      support += row.supports();
      unknownRole += row.count() - row.dealers() - row.supports();
    }
    return new Composition(dealer, supportClassDealer, support, unknownRole);
  }

  /**
   * 직업 각인별 통계(직업 표의 직업 각인 보기). 행 모양은 직업별 통계와 같고(비율은 같은 모집단 대비), 직업 각인을 모르는 캐릭터는 행 대신 직업별 미확인 수로 준다.
   */
  public ClassEngravingTableResult classEngravingTable(StatsConditions conditions) {
    return cached(
        "class-engraving-table:" + key(conditions),
        ClassEngravingTableResult.class,
        () -> {
          var now = clock.instant();
          var rows = stats.classEngravingTable(conditions, conditions.since(now));
          long population = rows.stream().mapToLong(row -> row.stats().count()).sum();
          var result = new ArrayList<ClassEngravingStat>();
          var unknown = new java.util.LinkedHashMap<String, Long>();
          for (var row : rows) {
            if (row.classEngraving() == null)
              unknown.merge(row.stats().className(), row.stats().count(), Long::sum);
            else
              result.add(
                  new ClassEngravingStat(row.classEngraving(), classStat(row.stats(), population)));
          }
          return new ClassEngravingTableResult(
              meta(conditions, population, now),
              result,
              unknown.entrySet().stream()
                  .map(entry -> new ClassCount(entry.getKey(), entry.getValue()))
                  .toList());
        });
  }

  private ClassStat classStat(StatsPort.ClassRow row, long population) {
    var status = SampleStatus.of(row.count());
    boolean ready = status == SampleStatus.READY;
    var p = row.combatPowerPercentiles();
    long known = row.dealers() + row.supports();
    return new ClassStat(
        row.className(),
        row.count(),
        population == 0 ? null : share(row.count(), population),
        row.dealers(),
        row.supports(),
        row.count() - known,
        known > 0 && StatsRules.SUPPORT_CLASSES.contains(row.className())
            ? share(row.supports(), known)
            : null,
        row.itemLevelMean(),
        row.gemMeanLevel(),
        ready && p.size() == 5
            ? new Percentiles(p.get(0), p.get(1), p.get(2), p.get(3), p.get(4))
            : null,
        status);
  }

  /**
   * 보석 레벨 분포(B2): 4티어 보석 평균 레벨을 '5 미만', 5.0~9.5(0.5 단위), 10.0 구간으로 센다. 구간 수의 합은 보석을 관측한
   * 표본(gemSample)이고 모집단 전체가 아니다(보석을 못 본 캐릭터는 빠짐). 빈 구간도 0으로 준다.
   */
  public GemLevelsResult gemLevels(StatsConditions conditions) {
    return cached(
        "gem-levels:v1:" + key(conditions),
        GemLevelsResult.class,
        () -> {
          var now = clock.instant();
          var counts = new java.util.HashMap<Integer, Long>();
          long population = 0;
          for (var row : stats.gemLevels(conditions, conditions.since(now))) {
            population += row.count();
            counts.merge(row.bucket(), row.count(), Long::sum);
          }
          var bins = new ArrayList<GemLevelBin>();
          long gemSample = 0;
          bins.add(new GemLevelBin(null, GEM_LEVEL_FLOOR, counts.getOrDefault(0, 0L)));
          for (int bucket = 10; bucket <= 20; bucket++) {
            // bucket = 하한 × 2 → 하한 = bucket × 0.5(소수 한 자리).
            var from = BigDecimal.valueOf(bucket * 5L, 1);
            var to = bucket == 20 ? null : from.add(GEM_LEVEL_STEP);
            bins.add(new GemLevelBin(from, to, counts.getOrDefault(bucket, 0L)));
          }
          for (var bin : bins) gemSample += bin.count();
          return new GemLevelsResult(meta(conditions, population, now), gemSample, bins);
        });
  }

  /**
   * 레벨별 전투력(B3): 아이템 레벨 5 단위 구간마다 전투력이 있는 캐릭터 수와 중앙값. 중앙값은 그 구간이 30명 이상일 때만(아니면 null, 화면은 그리지 않음).
   * 같은 표본이면 요약의 전투력 중앙값과 같은 값이다.
   */
  public LevelCombatPowerResult levelCombatPower(StatsConditions conditions) {
    return cached(
        "level-combat-power:v1:" + key(conditions),
        LevelCombatPowerResult.class,
        () -> {
          var now = clock.instant();
          var rows = stats.levelCombatPower(conditions, conditions.since(now));
          long population = 0;
          var buckets = new ArrayList<LevelCombatPowerBucket>();
          for (var row : rows) {
            population += row.count();
            if (row.count() == 0) continue;
            buckets.add(
                new LevelCombatPowerBucket(
                    row.from(),
                    row.from().add(LEVEL_BUCKET),
                    row.count(),
                    row.count() >= StatsRules.MIN_SAMPLE ? row.median() : null));
          }
          return new LevelCombatPowerResult(meta(conditions, population, now), buckets);
        });
  }

  static final BigDecimal LEVEL_BUCKET = BigDecimal.valueOf(5);

  static final BigDecimal GEM_LEVEL_FLOOR = new BigDecimal("5.0");
  static final BigDecimal GEM_LEVEL_STEP = new BigDecimal("0.5");

  public ServersResult servers(StatsConditions conditions) {
    return cached(
        "servers:v2:" + key(conditions),
        ServersResult.class,
        () -> {
          var now = clock.instant();
          var rows = stats.servers(conditions, conditions.since(now));
          long population = rows.stream().mapToLong(StatsPort.ServerRow::count).sum();
          return new ServersResult(
              meta(conditions, population, now),
              rows.stream()
                  .map(
                      row -> {
                        var status = SampleStatus.of(row.count());
                        boolean ready = status == SampleStatus.READY;
                        var p = row.combatPowerPercentiles();
                        return new ServerStat(
                            row.serverName(),
                            row.count(),
                            population == 0 ? null : share(row.count(), population),
                            row.itemLevelMedian(),
                            row.combatPowerMedian(),
                            row.knownCharacters(),
                            row.rosters(),
                            status,
                            row.dealers(),
                            row.supports(),
                            row.count() - row.dealers() - row.supports(),
                            row.itemLevelMean(),
                            ready && p.size() == 5
                                ? new Percentiles(p.get(0), p.get(1), p.get(2), p.get(3), p.get(4))
                                : null);
                      })
                  .toList());
        });
  }

  public DistributionResult distribution(
      StatsConditions conditions, Metric metric, BigDecimal width, BigDecimal percentileOf) {
    var binWidth = width == null ? defaultWidth(metric) : StatsConditions.strip(width);
    var distribution =
        cached(
            "distribution:v2:" + metric + ":" + binWidth.toPlainString() + ":" + key(conditions),
            DistributionResult.class,
            () -> {
              var now = clock.instant();
              var since = conditions.since(now);
              var range = stats.range(conditions, since, metric);
              if (range.count() > 0) {
                var bins =
                    floor(range.max(), binWidth)
                        .subtract(floor(range.min(), binWidth))
                        .divide(binWidth, 0, RoundingMode.DOWN)
                        .longValue();
                if (bins + 1 > MAX_BINS)
                  throw new BusinessException(StatsErrorCode.STATS_TOO_MANY_BINS);
              }
              var bins =
                  range.count() == 0
                      ? List.<Bin>of()
                      : stats.histogram(conditions, since, metric, binWidth).stream()
                          .map(bin -> new Bin(bin.from(), bin.from().add(binWidth), bin.count()))
                          .toList();
              return new DistributionResult(
                  meta(conditions, range.count(), now),
                  metric,
                  binWidth,
                  bins,
                  null,
                  topPercentCutoffs(conditions, since, metric, range.count()));
            });
    if (percentileOf == null) return distribution;
    return new DistributionResult(
        distribution.meta(),
        metric,
        binWidth,
        distribution.bins(),
        standing(
            conditions,
            metric,
            StatsConditions.strip(percentileOf),
            distribution.meta().aggregatedAt()),
        distribution.topPercentCutoffs());
  }

  /**
   * '상위 N%' 기준값(전투력만, 표본 READY일 때만). 기준 순위 K = ⌊N × total / 100⌋, 값 = 내림차순 K번째 — 다음 티어 경계와 같은 규칙이라
   * 이 값 이상인 캐릭터의 percentileOf.topPercent는 N 이하다. K = 0이면 그 항목은 빠진다.
   */
  private List<TopPercentCutoff> topPercentCutoffs(
      StatsConditions conditions, Instant since, Metric metric, long total) {
    if (metric != Metric.COMBAT_POWER || SampleStatus.of(total) != SampleStatus.READY) return null;
    var ranks = new java.util.LinkedHashMap<Integer, Long>();
    for (int percent : StatsRules.TOP_PERCENT_CUTOFFS) {
      long k = StatsRules.cutoffRank(percent, total);
      if (k > 0) ranks.put(percent, k);
    }
    var values = new java.util.HashMap<Long, BigDecimal>();
    for (var row :
        stats.valuesAtRanks(conditions, since, metric, new java.util.TreeSet<>(ranks.values())))
      values.put(row.rank(), row.value());
    var result = new ArrayList<TopPercentCutoff>();
    ranks.forEach(
        (percent, k) -> {
          var value = values.get(k);
          if (value != null) result.add(new TopPercentCutoff(percent, k, value));
        });
    return List.copyOf(result);
  }

  /** 일별 스냅숏 날짜 목록에 넣는 최대 수(순위 보관 35일과 같음). */
  static final int MAX_SNAPSHOT_DATES = DailySnapshotService.KEEP_RANK_DAYS;

  /**
   * latest(마지막 집계) 뒤에 만들어진 일별 스냅숏 날짜(최신순, 두 종류가 지금 처리정지 목록 값으로 있는 날만). 일별 population은 그날 직업 비율
   * 분모(저장한 칸 합)다. 읽지 못하면 latest만 준다.
   */
  public SnapshotsResult snapshots() {
    var summary = summary(StatsConditions.defaults());
    var result = new java.util.ArrayList<SnapshotInfo>();
    result.add(
        new SnapshotInfo(
            StatsRules.SNAPSHOT_LATEST,
            summary.meta().aggregatedAt(),
            summary.meta().population()));
    if (dailySnapshots != null)
      try {
        for (var day : dailySnapshots.builtDays(MAX_SNAPSHOT_DATES))
          result.add(new SnapshotInfo(day.date().toString(), day.builtAt(), day.population()));
      } catch (DataAccessException exception) {
        log.warn(
            "event=daily_snapshot_dates_unavailable exceptionType={}",
            exception.getClass().getSimpleName());
      }
    return new SnapshotsResult(List.copyOf(result));
  }

  public static final int MIN_TREND_DAYS = 7;
  public static final int MAX_TREND_DAYS = DailySnapshotService.KEEP_SHARE_DAYS;

  /**
   * 직업 비율 추이(전체 서버만). 오늘(KST)을 넣어 days일 안의, 지금 처리정지 목록 값으로 만든 날짜만 준다(빠진 날은 없음). 1~4명 칸은 null 그대로이고
   * share도 null이다. share = characters / 그날 population(저장한 칸 합) %. era 시기에 만든 날짜만 준다(시기를 넘는 추이 없음,
   * 12-04).
   */
  public ClassShareTrendResult classShareTrend(int days, int era) {
    if (days < MIN_TREND_DAYS || days > MAX_TREND_DAYS)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    var today = java.time.LocalDate.now(clock.withZone(DailySnapshotService.KST));
    return cached(
        "class-share-trend:" + days + ":" + today + ":era" + era,
        ClassShareTrendResult.class,
        () -> {
          if (dailySnapshots == null) return new ClassShareTrendResult(days, era, List.of());
          var dates =
              dailySnapshots.shares(today.minusDays(days - 1), era).stream()
                  .map(
                      day ->
                          new ClassShareDay(
                              day.date(),
                              day.population(),
                              day.rows().stream()
                                  .map(
                                      row ->
                                          new ClassShare(
                                              row.className(),
                                              row.characters(),
                                              row.dealers(),
                                              row.supports(),
                                              row.characters() == null || day.population() == 0
                                                  ? null
                                                  : share(row.characters(), day.population())))
                                  .toList()))
                  .toList();
          return new ClassShareTrendResult(days, era, dates);
        });
  }

  public record ClassShare(
      String className, Long characters, Long dealers, Long supports, BigDecimal share) {}

  public record ClassShareDay(
      java.time.LocalDate date, long population, List<ClassShare> classes) {}

  /**
   * @param era 요청한 데이터 시기(행에서 읽지 않음)
   */
  public record ClassShareTrendResult(int days, int era, List<ClassShareDay> dates) {}

  /** 캐릭터 순위 기록의 기간(일, 오늘 포함) = 순위 보관 기간. */
  public static final int RANK_HISTORY_DAYS = DailySnapshotService.KEEP_RANK_DAYS;

  /**
   * 캐릭터 순위 기록(v0.3.20, 보안 12-03): 이름·서버가 같은 캐릭터의 일별 스냅숏 순위(오늘 포함 RANK_HISTORY_DAYS일 안, 날짜순). 처리정지
   * 목록은 요청마다 질의에서 바로 보고, 날짜는 지금 목록 값으로 만든 날만이다. 모르는 캐릭터·처리정지 캐릭터·기록 없는 캐릭터는 모두 같은 빈 목록이다(있는지 없는지를
   * 드러내지 않음). 캐시하지 않는다(색인 한 번 읽기). 로그에 이름을 남기지 않고 결과(points·empty)만 센다. era 시기에 만든 날짜만 준다(12-04).
   */
  public RankHistoryResult characterRankHistory(
      String characterName, String serverName, Metric metric, int era) {
    var today = java.time.LocalDate.now(clock.withZone(DailySnapshotService.KST));
    var points =
        dailySnapshots == null
            ? List.<DailySnapshotPort.RankPoint>of()
            : guard(
                () ->
                    dailySnapshots.rankHistory(
                        characterName,
                        serverName,
                        metric.name(),
                        today.minusDays(RANK_HISTORY_DAYS - 1),
                        era));
    if (meters != null)
      meters
          .counter("loakraken.stats.rank_history", "outcome", points.isEmpty() ? "empty" : "points")
          .increment();
    return new RankHistoryResult(metric, RANK_HISTORY_DAYS, era, List.copyOf(points));
  }

  /**
   * @param era 요청한 데이터 시기(행에서 읽지 않음: 처리정지·모르는 캐릭터도 같은 응답)
   */
  public record RankHistoryResult(
      Metric metric, int days, int era, List<DailySnapshotPort.RankPoint> points) {}

  /**
   * 수집품(내실) 랭킹(#295). 조건 중 server·activeDays만 쓴다. 모집단은 원정대(또는 캐릭터 행) 수이고, 30 미만이면
   * sampleStatus=COLLECTING이지만 값·순위는 그대로 준다(참고값 원칙).
   */
  public CollectibleRankingResult collectibleRanking(
      StatsConditions conditions, boolean characterUnit, int page, int size) {
    int offset = (page - 1) * size;
    if (offset > MAX_RANKING_OFFSET)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    String unit = characterUnit ? "CHARACTER" : "ROSTER";
    return cached(
        "collectibles:" + unit + ":" + page + ":" + size + ":" + key(conditions),
        CollectibleRankingResult.class,
        () -> {
          var now = clock.instant();
          var result =
              stats.collectibleRanking(
                  conditions.server(), conditions.since(now), characterUnit, offset, size);
          var types =
              stats.collectibleTypes(
                  result.rows().stream()
                      .map(StatsPort.CollectibleRow::rosterKey)
                      .distinct()
                      .toList());
          return new CollectibleRankingResult(
              meta(conditions, result.total(), now),
              unit,
              page,
              size,
              result.rows().stream()
                  .map(
                      row ->
                          new RankedCollectible(
                              row.rank(),
                              row.characterName(),
                              row.serverName(),
                              row.className(),
                              row.itemLevel(),
                              row.characterCount(),
                              BigDecimal.valueOf(row.point())
                                  .multiply(HUNDRED)
                                  .divide(
                                      BigDecimal.valueOf(row.maxPoint()), 2, RoundingMode.HALF_UP),
                              row.point(),
                              row.maxPoint(),
                              row.observedAt(),
                              types.getOrDefault(row.rosterKey(), List.of()),
                              row.imageUrl()))
                  .toList());
        });
  }

  /**
   * 원정대 랭킹(#297). 조건 중 server·activeDays만 쓴다. 모집단은 순위에 든 원정대 수이고, 30 미만이면
   * sampleStatus=COLLECTING이지만 값·순위는 그대로 준다(참고값 원칙). 값은 소수 둘째 자리(HALF_UP)다.
   */
  public RosterRankingResult rosterRanking(
      StatsConditions conditions,
      StatsPort.RosterBasis basis,
      StatsPort.RosterAggregate aggregate,
      int page,
      int size) {
    int offset = (page - 1) * size;
    if (offset > MAX_RANKING_OFFSET)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    return cached(
        // v2: 식스맨 규칙(대표 서버·÷6, #519)이 바뀌어 옛 규칙 값이 캐시에 남지 않게 키를 바꾼다.
        "rosters:v2:" + basis + ":" + aggregate + ":" + page + ":" + size + ":" + key(conditions),
        RosterRankingResult.class,
        () -> {
          var now = clock.instant();
          var since = conditions.since(now);
          var result =
              stats.rosterRanking(conditions.server(), since, basis, aggregate, offset, size);
          var composition =
              stats.rosterComposition(
                  result.rows().stream().map(StatsPort.RosterRow::rosterKey).distinct().toList(),
                  conditions.server(),
                  since,
                  basis);
          return new RosterRankingResult(
              meta(conditions, result.total(), now),
              basis.name(),
              aggregate.name(),
              page,
              size,
              result.excluded(),
              result.rows().stream()
                  .map(
                      row ->
                          new RankedRoster(
                              row.rank(),
                              row.characterName(),
                              row.serverName(),
                              row.className(),
                              row.itemLevel(),
                              row.combatPower(),
                              row.characterCount(),
                              row.usedCharacters(),
                              row.score().setScale(2, RoundingMode.HALF_UP),
                              composition.getOrDefault(row.rosterKey(), List.of()),
                              row.imageUrl()))
                  .toList());
        });
  }

  /**
   * 캐릭터 기준 수집품 순위(#303). 순위 모집단은 수집품 랭킹과 같다. 30 미만이면 topPercent는 null(기존 순위 조회와 같음)이고 rank는 그대로 준다.
   */
  public CollectibleStandingResult collectibleStanding(
      StatsConditions conditions, String characterName, boolean characterUnit) {
    String unit = characterUnit ? "CHARACTER" : "ROSTER";
    return cached(
        "collectibles-standing:" + unit + ":" + characterName + ":" + key(conditions),
        CollectibleStandingResult.class,
        () -> {
          var now = clock.instant();
          var standing =
              stats.collectibleStanding(
                  characterName, conditions.server(), conditions.since(now), characterUnit);
          var status = SampleStatus.of(standing.total());
          var top =
              standing.rank() != null && status == SampleStatus.READY
                  ? StatsRules.topPercent(
                      Math.min(standing.rank(), standing.total()), standing.total())
                  : null;
          return new CollectibleStandingResult(
              meta(conditions, standing.total(), now),
              unit,
              standing.characterName(),
              standing.serverName(),
              standing.rank(),
              standing.total(),
              top,
              standing.point() == null
                  ? null
                  : BigDecimal.valueOf(standing.point())
                      .multiply(HUNDRED)
                      .divide(BigDecimal.valueOf(standing.maxPoint()), 2, RoundingMode.HALF_UP),
              standing.point(),
              standing.maxPoint(),
              standing.reason());
        });
  }

  /** 길드 랭킹 최소 관측 길드원 수(PM-백엔드 10-11 10:46 질문 1 답). */
  public static final int GUILD_MIN_MEMBERS = 5;

  /**
   * 길드 랭킹(#301). 조건 중 server·activeDays만 쓴다. 모집단은 순위에 든 길드 수이고, 30 미만이면 sampleStatus=COLLECTING이지만
   * 값·순위는 그대로 준다(참고값 원칙). 값은 소수 둘째 자리(HALF_UP)다.
   */
  public GuildRankingResult guildRanking(
      StatsConditions conditions, StatsPort.GuildSort sort, int page, int size, String guild) {
    int offset = (page - 1) * size;
    if (offset > MAX_RANKING_OFFSET)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    return cached(
        "guilds:v2:"
            + sort
            + ":"
            + page
            + ":"
            + size
            + ":"
            + (guild == null ? "-" : guild)
            + ":"
            + key(conditions),
        GuildRankingResult.class,
        () -> {
          var now = clock.instant();
          var result =
              stats.guildRanking(
                  conditions.server(),
                  conditions.since(now),
                  sort,
                  GUILD_MIN_MEMBERS,
                  offset,
                  size,
                  guild);
          return new GuildRankingResult(
              meta(conditions, result.total(), now),
              sort.name(),
              page,
              size,
              GUILD_MIN_MEMBERS,
              result.excluded(),
              result.excludedMatches(),
              result.matchCount(),
              result.rows().stream()
                  .map(
                      row ->
                          new RankedGuild(
                              row.rank(),
                              row.serverName(),
                              row.guildName(),
                              row.memberCount(),
                              row.itemLevelAvg().setScale(2, RoundingMode.HALF_UP),
                              row.itemLevelSum().setScale(2, RoundingMode.HALF_UP),
                              row.combatPowerAvg() == null
                                  ? null
                                  : row.combatPowerAvg().setScale(2, RoundingMode.HALF_UP),
                              row.combatPowerCount(),
                              row.combatPowerAvgTop() == null
                                  ? null
                                  : row.combatPowerAvgTop().setScale(2, RoundingMode.HALF_UP),
                              row.combatPowerTopCount(),
                              row.combatPowerTotal() == null
                                  ? null
                                  : row.combatPowerTotal().setScale(2, RoundingMode.HALF_UP)))
                  .toList());
        });
  }

  /**
   * 수집품 항목별 보유율(#305). 조건 중 server·activeDays만 쓴다. 분모 N은 관측 원정대 수이고, 30 미만이면
   * sampleStatus=COLLECTING이지만 비율은 그대로 준다(참고값). N이 0이면 비율은 null.
   *
   * <p>전체 종류 결과 하나를 조건별로 캐시하고, type은 그 결과에서 고른다(type마다 다시 집계하지 않음). 기본 조건은 예열 작업이 캐시가 끝나기 전에 다시
   * 채운다(원정대 1만 개에서 전체 집계 약 0.4초, PM-백엔드 300ms 조건).
   */
  public CollectibleOwnershipResult collectibleOwnership(StatsConditions conditions, String type) {
    var full =
        cached(
            ownershipKey(conditions),
            CollectibleOwnershipResult.class,
            () -> computeOwnership(conditions));
    if (type == null) return full;
    return new CollectibleOwnershipResult(
        full.meta(), type, full.items().stream().filter(item -> type.equals(item.type())).toList());
  }

  /** 보유율 예열(#305): 조건의 전체 종류 결과를 다시 집계해 캐시를 덮어쓴다. */
  public void refreshCollectibleOwnership(StatsConditions conditions) {
    var key = ownershipKey(conditions);
    cache.save(key, guard(() -> computeOwnership(conditions)));
  }

  /** 보유율을 예열할 서버 목록(수집품 항목을 관측한 원정대의 서버). */
  public List<String> collectibleOwnershipServers() {
    return guard(stats::collectibleServers);
  }

  private static String ownershipKey(StatsConditions conditions) {
    return "ownership:" + key(conditions);
  }

  private CollectibleOwnershipResult computeOwnership(StatsConditions conditions) {
    var now = clock.instant();
    var result = stats.collectibleOwnership(conditions.server(), conditions.since(now), null);
    long population = result.population();
    return new CollectibleOwnershipResult(
        meta(conditions, population, now),
        null,
        result.items().stream()
            .map(
                item ->
                    new OwnedItem(
                        item.type(),
                        item.name(),
                        item.sortOrder(),
                        item.maxPoint(),
                        item.owned(),
                        item.completed(),
                        percent(item.owned(), population),
                        percent(item.completed(), population)))
            .toList());
  }

  private static BigDecimal percent(long part, long whole) {
    return whole <= 0
        ? null
        : BigDecimal.valueOf(part)
            .multiply(HUNDRED)
            .divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP);
  }

  /**
   * 칭호 장착 확인 비율(#311, PM 총괄 15:02 판정). 조건 중 server·activeDays만 쓴다. "보유율"이 아니다: 공식 프로필에는 장착 칭호만 있어,
   * 관측 원정대 N개 중 그 칭호 장착이 확인된 원정대 n개를 준다. 30 미만이면 COLLECTING이지만 비율은 그대로(참고값), N이 0이면 비율은 null.
   */
  public TitleEquipResult titleEquip(StatsConditions conditions, String title) {
    var full =
        cached(
            // v2: 관측(기간 무관)·최근 30일 첫 기록 수가 들어간 결과. 옛 결과를 읽지 않게 키를 바꾼다.
            "titles:v2:" + key(conditions),
            TitleEquipResult.class,
            () -> {
              var now = clock.instant();
              return titleResult(
                  conditions,
                  now,
                  titleEquipNow(conditions.server(), conditions.since(now), now),
                  null);
            });
    if (title == null) return full;
    return new TitleEquipResult(
        full.meta(),
        title,
        full.titles().stream().filter(row -> title.equals(row.title())).toList());
  }

  /** 지금 server(null = 전체)의 칭호 장착 확인. since = 관측 기간 시작(일별 스냅숏은 30일 창). */
  StatsPort.TitleEquip titleEquipNow(String server, Instant since, Instant now) {
    return stats.titleEquip(
        server, since, now.minus(java.time.Duration.ofDays(TITLE_RECENT_DAYS)), null);
  }

  /** 칭호 장착 확인 결과(지금이든 스냅숏이든 같은 모양). title이 있으면 그 칭호만. */
  TitleEquipResult titleResult(
      StatsConditions conditions, Instant aggregatedAt, StatsPort.TitleEquip result, String title) {
    long population = result.population();
    return new TitleEquipResult(
        meta(conditions, population, aggregatedAt),
        title,
        result.titles().stream()
            .filter(row -> title == null || title.equals(row.title()))
            .map(
                row ->
                    new EquippedTitle(
                        row.title(),
                        row.rosters(),
                        percent(row.rosters(), population),
                        row.observedRosters(),
                        percent(row.observedRosters(), population),
                        row.newRosters(),
                        row.observedCharacters()))
            .toList());
  }

  /** '최근 많이 기록된 칭호'의 기간(일). activeDays와 무관하다. */
  static final int TITLE_RECENT_DAYS = 30;

  /**
   * 휘장 장착 분포. 조건을 모두 쓴다(다른 통계와 같은 공통 모집단, QA P2-1). 캐릭터 단위이고 그 가운데 휘장 정보를 관측한 캐릭터만 모집단이다. 공식 프로필에는
   * 휘장 이름이 없어 아이콘 주소가 묶음 기준이다. 30 미만이면 COLLECTING이지만 비율은 그대로(참고값).
   */
  public EmblemEquipResult emblemEquip(StatsConditions conditions) {
    return cached(
        // emblems2: 공통 모집단으로 바꾼 뒤(QA P2-1) 배포 전 캐시(더 큰 옛 모집단)를 다시 쓰지 않게 열쇠 이름을 바꿨다.
        "emblems2:" + key(conditions),
        EmblemEquipResult.class,
        () -> {
          var now = clock.instant();
          var result = stats.emblemEquip(conditions, conditions.since(now));
          long population = result.population();
          return new EmblemEquipResult(
              meta(conditions, population, now),
              result.withoutEmblem(),
              result.emblems().stream()
                  .map(
                      row ->
                          new EquippedEmblem(
                              row.iconUrl(),
                              row.characters(),
                              percent(row.characters(), population)))
                  .toList());
        });
  }

  public record EmblemEquipResult(Meta meta, long withoutEmblem, List<EquippedEmblem> emblems) {}

  public record EquippedEmblem(String iconUrl, long characters, BigDecimal percent) {}

  /**
   * classEngraving은 직업 각인 목록의 표기(컨트롤러가 검증)다. 주면 마지막 장비 요약의 직업 각인이 그 값인 캐릭터만 순위·모집단에 넣고(#618), 같은
   * 조건에서 직업 각인을 모르는 캐릭터 수를 함께 준다.
   */
  public RankingResult ranking(
      StatsConditions conditions, Metric metric, int page, int size, String classEngraving) {
    int offset = (page - 1) * size;
    if (offset > MAX_RANKING_OFFSET)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    // 일별 스냅숏과 비교하는 보기(필터 없음·서버만·직업 하나만)면 어제(KST) 날짜. 캐시 키에 넣어 날이 바뀌면 다시 센다.
    var column = snapshotColumn(conditions, classEngraving);
    var previous =
        column == null || dailySnapshots == null
            ? null
            : java.time.LocalDate.now(clock.withZone(DailySnapshotService.KST)).minusDays(1);
    return cached(
        "ranking:"
            + metric
            + ":"
            + page
            + ":"
            + size
            + ":"
            + key(conditions)
            + (classEngraving == null ? "" : ":ce=" + ClassEngravingCatalog.compact(classEngraving))
            + ":prev="
            + (previous == null ? "-" : previous),
        RankingResult.class,
        () -> {
          var now = clock.instant();
          var result =
              stats.ranking(
                  conditions, conditions.since(now), metric, offset, size, classEngraving);
          var meta = meta(conditions, result.total(), now);
          Long unknown = classEngraving == null ? null : unknownOrNull(conditions);
          // 어제 순위는 이 응답에 든 행(지금 모집단, 처리정지 제외)에만 붙인다(보안 12-02). 같은 읽기 묶음의 마지막 질의로 둔다.
          var compared = previousRanks(previous, metric, column, result.rows());
          boolean ready = meta.sampleStatus() == SampleStatus.READY;
          return new RankingResult(
              meta,
              metric,
              page,
              size,
              result.rows().stream()
                  .map(
                      row -> {
                        var top = ready ? StatsRules.topPercent(row.rank(), result.total()) : null;
                        return new RankedCharacter(
                            row.rank(),
                            row.characterName(),
                            row.serverName(),
                            row.className(),
                            row.position(),
                            row.itemLevel(),
                            row.combatPower(),
                            top,
                            top == null ? null : Tier.of(top),
                            row.bestCombatPower(),
                            row.arkPassive(),
                            row.estherWeapon(),
                            row.imageUrl(),
                            conditions.guild() == null ? null : row.guildName(),
                            compared == null ? null : compared.ranks().get(row.characterId()));
                      })
                  .toList(),
              classEngraving,
              unknown,
              compared == null ? null : compared.date());
        });
  }

  /**
   * 일별 스냅숏과 비교하는 보기면 그 보기의 순위 열. 조건이 기본값이고 서버 하나만·직업 하나만 다르면 rank_server·rank_class, 모두 기본값이면
   * rank_all. 그 밖(역할·직업 여러 개·길드·직업 각인·레벨·전투력 범위·대표만·기간)은 null(비교하지 않음).
   */
  static String snapshotColumn(StatsConditions conditions, String classEngraving) {
    if (classEngraving != null) return null;
    var defaults = StatsConditions.defaults();
    if (conditions.equals(defaults)) return "rank_all";
    if (conditions.server() != null && conditions.equals(defaults.withServer(conditions.server())))
      return "rank_server";
    if (conditions.className() != null
        && conditions.equals(defaults.withClassName(conditions.className()))) return "rank_class";
    return null;
  }

  private record Compared(java.time.LocalDate date, java.util.Map<java.util.UUID, Long> ranks) {}

  /** 어제 RANK가 지금 처리정지 목록 값으로 있으면 그 행들의 어제 순위. 없거나 읽지 못하면 null(비교하지 않음, fail-closed). */
  private Compared previousRanks(
      java.time.LocalDate previous, Metric metric, String column, List<StatsPort.RankingRow> rows) {
    if (previous == null || dailySnapshots == null) return null;
    try {
      if (!dailySnapshots.rankBuilt(previous)) return null;
      var ids =
          rows.stream().map(StatsPort.RankingRow::characterId).filter(id -> id != null).toList();
      return new Compared(previous, dailySnapshots.ranks(previous, metric.name(), column, ids));
    } catch (org.springframework.dao.DataAccessException exception) {
      log.warn(
          "event=ranking_previous_unavailable exceptionType={}",
          exception.getClass().getSimpleName());
      return null;
    }
  }

  /**
   * 직업 각인 선택지(#618). 이름은 직업 각인 목록 파일 순서이고, count는 같은 조건 모집단에서 마지막 장비 요약의 직업 각인이 그 값(공백 무시)인 캐릭터 수다.
   * 집계를 못 하면 이름만 주고 count는 null이다(선택지는 그대로 쓸 수 있게).
   */
  public ClassEngravingsResult classEngravings(StatsConditions conditions, List<String> names) {
    key(conditions);
    ClassEngravingCounts counts;
    try {
      counts = classEngravingCounts(conditions);
    } catch (BusinessException exception) {
      if (exception.errorCode() != StatsErrorCode.STATS_UNAVAILABLE) throw exception;
      counts = null;
    }
    var rows = new ArrayList<ClassEngravingCount>();
    for (var name : names) {
      Long count = null;
      if (counts != null) {
        var target = ClassEngravingCatalog.compact(name);
        count =
            counts.titles().stream()
                .filter(title -> ClassEngravingCatalog.compact(title.title()).equals(target))
                .mapToLong(TitleCount::count)
                .sum();
      }
      rows.add(new ClassEngravingCount(name, count));
    }
    return new ClassEngravingsResult(
        conditions.className(),
        rows,
        counts == null ? null : counts.unknown(),
        counts == null ? null : counts.aggregatedAt());
  }

  /** 랭킹의 '직업 각인을 모르는 수'. 세지 못하면(집계 시간 초과 등) 랭킹 전체를 503으로 만들지 않고 null(#618 코덱스 P2). */
  private Long unknownOrNull(StatsConditions conditions) {
    try {
      // 랭킹 스냅숏 안에서 불리므로 바깥 트랜잭션에서 빼 따로 읽는다 — 실패가 바깥을 rollback-only로 만들어 랭킹이 503이 되지 않게(코드 리뷰
      // #1199 P2).
      return snapshot.isolated(() -> classEngravingCounts(conditions).unknown());
    } catch (BusinessException exception) {
      if (exception.errorCode() != StatsErrorCode.STATS_UNAVAILABLE) throw exception;
      return null;
    }
  }

  /** 모집단의 직업 각인(원문)별 수와 모르는 수. 조건마다 10분 캐시한다. */
  private ClassEngravingCounts classEngravingCounts(StatsConditions conditions) {
    return cached(
        "class-engraving-counts:" + key(conditions),
        ClassEngravingCounts.class,
        () -> {
          var now = clock.instant();
          var counts = stats.classEngravingCounts(conditions, conditions.since(now));
          var titles = new ArrayList<TitleCount>();
          long unknown = 0;
          for (var entry : counts.entrySet()) {
            if (entry.getKey() == null) unknown += entry.getValue();
            else titles.add(new TitleCount(entry.getKey(), entry.getValue()));
          }
          return new ClassEngravingCounts(titles, unknown, now);
        });
  }

  /**
   * 팔찌·젬 효율 랭킹(L38·L39). 모집단은 전투력 랭킹과 같은 조건(필터·기간·처리정지 제외)에, armory를 관측해 효율을 저장한(검색된) 캐릭터 중 지금 규칙
   * 버전 값이 있는 캐릭터다. 공식 호출 없음.
   */
  public EfficiencyRankingResult efficiencyRanking(
      StatsConditions conditions, StatsPort.EfficiencyKind kind, int page, int size) {
    int offset = (page - 1) * size;
    if (offset > MAX_RANKING_OFFSET)
      throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    var columns = kind.columns(realEfficiencyRanking).with(shapeFilter());
    // 열(정의)이 키에 들어가야 설정을 바꾼 뒤 옛 정의의 캐시 값을 내지 않는다. 2부 대비 거르기도 키에 넣어 스위치를 켜면 다음 요청부터 적용된다.
    return cached(
        "efficiency-ranking:"
            + kind
            + ":"
            + columns.ruleVersion()
            + ":"
            + columns.shapeFilter()
            + ":"
            + page
            + ":"
            + size
            + ":"
            + key(conditions),
        EfficiencyRankingResult.class,
        () -> {
          var now = clock.instant();
          var result =
              stats.efficiencyRanking(conditions, conditions.since(now), columns, offset, size);
          var meta = meta(conditions, result.total(), now);
          boolean ready = meta.sampleStatus() == SampleStatus.READY;
          // 카드 끄기로 통째로 비운 랭킹은 보통의 빈 랭킹(표본 모으는 중)과 가를 수 있게 이유를 준다(PM 총괄 12-04). 꺼져 있거나 막기만 켜진 때는 없다.
          String unavailable =
              columns.shapeFilter() == StatsPort.ShapeFilter.ALL
                  ? com.loakraken.character.application.CombatPowerGuard.code()
                  : null;
          return new EfficiencyRankingResult(
              meta,
              kind,
              result.ruleVersion(),
              page,
              size,
              result.rows().stream()
                  .map(
                      row -> {
                        var top = ready ? StatsRules.topPercent(row.rank(), result.total()) : null;
                        return new EfficiencyRankedCharacter(
                            row.rank(),
                            row.characterName(),
                            row.serverName(),
                            row.className(),
                            row.position(),
                            row.itemLevel(),
                            row.combatPower(),
                            row.value(),
                            row.observedAt(),
                            top,
                            top == null ? null : Tier.of(top),
                            row.imageUrl());
                      })
                  .toList(),
              unavailable);
        });
  }

  /**
   * 캐릭터의 전체·서버·직업·서버 내 직업 순위. 캐릭터는 이 모집단 조건(필터)에 들어 있어야 순위가 나온다. 순위 모집단은 처리정지 목록을 뺀 것이라 랭킹 목록의 순위와
   * 같다. 처리정지 목록에 있는 본인은 관측이 없는 캐릭터와 같은 404다(#363). rankVisibility는 늘 VISIBLE이다.
   */
  public CharacterRankResult characterRank(String characterName, StatsConditions conditions) {
    var target =
        guard(() -> stats.target(characterName))
            .orElseThrow(() -> new BusinessException(StatsErrorCode.STATS_CHARACTER_NOT_OBSERVED));
    // 처리정지 목록 캐릭터는 관측이 없는 캐릭터와 같은 404다(#363, 처리정지 여부를 드러내지 않음).
    if (guard(() -> stats.excluded(target)))
      throw new BusinessException(StatsErrorCode.STATS_CHARACTER_NOT_OBSERVED);
    return cached(
        // v2: 서버 내 직업(SERVER_CLASS) 칸 추가(#170), v3: 다음 티어 경계(L2). 이전 캐시가 새 값 없이 남지 않게 키를 바꾼다.
        "rank:v3:" + target.serverName() + ":" + target.characterName() + ":" + key(conditions),
        CharacterRankResult.class,
        () -> {
          var now = clock.instant();
          var since = conditions.since(now);
          boolean included = stats.contains(conditions, since, target);
          var entries = new ArrayList<RankEntry>();
          if (included) entries.addAll(rankEntries(conditions, since, target));
          return new CharacterRankResult(
              target.characterName(),
              target.serverName(),
              target.className(),
              target.position(),
              target.itemLevel(),
              target.combatPower(),
              target.refreshedAt(),
              RankVisibility.VISIBLE,
              included,
              conditions,
              now,
              StatsRules.RULE_VERSION,
              StatsRules.MIN_SAMPLE,
              entries);
        });
  }

  /** 순위 한 칸: 지표·범위와 그 칸의 모집단 조건. */
  private record RankSlot(
      Metric metric,
      Scope scope,
      String scopeValue,
      StatsConditions conditions,
      BigDecimal value) {}

  /**
   * 캐릭터 순위의 칸들(지표마다 전체·서버·직업·서버 내 직업, 이 순서). 칸마다 따로 읽으면 첫 요청이 문장 약 38개였다(랭킹 첫 요청, PM 총괄 12-07). 칸의
   * standing은 한 문장, 캐시에 없는 다음 티어 경계도 한 문장으로 읽는다. 칸의 모집단은 서버·직업·직업 여러 개 조건을 뺀 conditions 모집단을 칸 조건의
   * 서버·직업·직업 여러 개로 좁힌 것이라(모집단 조건은 서로 따로 거는 AND) 칸마다 읽을 때와 값이 같다. 전체·서버 칸은 직업 여러 개를 지키고, 직업 칸은
   * withClassName처럼 그 직업 하나로 센다(코드 리뷰 #1371 P3).
   */
  private List<RankEntry> rankEntries(
      StatsConditions conditions, Instant since, StatsPort.Target target) {
    var server = target.serverName();
    var className = target.className();
    var slots = new ArrayList<RankSlot>();
    for (var metric : Metric.values()) {
      var value = metric == Metric.COMBAT_POWER ? target.combatPower() : target.itemLevel();
      if (value == null) continue;
      slots.add(new RankSlot(metric, Scope.ALL, null, conditions, value));
      slots.add(new RankSlot(metric, Scope.SERVER, server, conditions.withServer(server), value));
      slots.add(
          new RankSlot(metric, Scope.CLASS, className, conditions.withClassName(className), value));
      slots.add(
          new RankSlot(
              metric,
              Scope.SERVER_CLASS,
              server + "/" + className,
              conditions.withServer(server).withClassName(className),
              value));
    }
    var base = conditions.withServer(null).withClassName(null);
    var standings =
        stats.standings(
            base,
            since,
            slots.stream()
                .map(
                    slot ->
                        new StatsPort.Slice(
                            slot.metric(),
                            slot.conditions().server(),
                            slot.conditions().className(),
                            slot.conditions().classNames(),
                            slot.value()))
                .toList());
    var placed = new ArrayList<Placed>();
    // 같은 (지표·조건·k)는 한 번만 읽는다(conditions에 서버를 준 요청은 전체와 서버 칸의 조건이 같다).
    var wanted = new java.util.LinkedHashMap<String, StatsPort.Pick>();
    for (int i = 0; i < slots.size(); i++) {
      var slot = slots.get(i);
      var place = Placed.of(standings.get(i));
      placed.add(place);
      if (place.boundaryRank() > 0)
        wanted.putIfAbsent(
            boundaryKey(slot.conditions(), slot.metric(), place.boundaryRank()),
            new StatsPort.Pick(
                slot.metric(),
                slot.conditions().server(),
                slot.conditions().className(),
                slot.conditions().classNames(),
                place.boundaryRank()));
    }
    var boundaries = tierBoundaries(base, since, wanted);
    var entries = new ArrayList<RankEntry>();
    for (int i = 0; i < slots.size(); i++) {
      var slot = slots.get(i);
      var place = placed.get(i);
      entries.add(
          place.entry(
              slot,
              place.boundaryRank() > 0
                  ? boundaries.get(
                      boundaryKey(slot.conditions(), slot.metric(), place.boundaryRank()))
                  : null));
    }
    return entries;
  }

  /** standing으로 정한 칸의 순위·상위 %·티어와 다음 티어, 그 경계 순위(없으면 0). */
  private record Placed(
      StatsPort.Standing standing,
      long rank,
      SampleStatus status,
      BigDecimal top,
      Tier tier,
      Tier next,
      long boundaryRank) {
    static Placed of(StatsPort.Standing standing) {
      long rank = standing.greater() + 1;
      var status = SampleStatus.of(standing.total());
      var top =
          status == SampleStatus.READY && standing.total() > 0
              ? StatsRules.topPercent(Math.min(rank, standing.total()), standing.total())
              : null;
      var tier = top == null ? null : Tier.of(top);
      var next = tier == null ? null : tier.next();
      // 다음 티어에 아직 못 닿은 캐릭터는 rank > k라 위의 k명이 모두 다른 캐릭터다. 그래서 '나를 뺀 k번째'가 '전체 k번째'와 같고,
      // 캐릭터마다 구하지 않고 (지표·조건·k)마다 한 번 구해 캐시한다.
      long k = next == null ? 0 : StatsRules.tierRank(next, standing.total());
      return new Placed(standing, rank, status, top, tier, next, k);
    }

    RankEntry entry(RankSlot slot, BigDecimal boundary) {
      // 캐시 시점이 달라 경계가 지금 값 이하로 보이면 내지 않는다(추정 금지).
      var nextValue = boundary != null && boundary.compareTo(slot.value()) > 0 ? boundary : null;
      return new RankEntry(
          slot.metric(),
          slot.scope(),
          slot.scopeValue(),
          rank,
          standing.total(),
          top,
          tier,
          status,
          nextValue == null ? null : next,
          nextValue,
          nextValue == null ? null : nextValue.subtract(slot.value()));
    }
  }

  private static String boundaryKey(StatsConditions conditions, Metric metric, long k) {
    return "tier-boundary:" + metric + ":" + k + ":" + key(conditions);
  }

  /**
   * 다음 티어 경계 여러 개(열쇠 → 고를 값). {@link #cached}와 같은 열쇠(시기·처리정지 목록 값)로 캐시를 보고, 없는 것만 한 문장으로 읽어 각자의 열쇠에
   * 둔다. 목록 값과 경계는 한 스냅숏에서 읽는다.
   */
  private java.util.Map<String, BigDecimal> tierBoundaries(
      StatsConditions conditions,
      Instant since,
      java.util.SequencedMap<String, StatsPort.Pick> wanted) {
    var values = new java.util.HashMap<String, BigDecimal>();
    if (wanted.isEmpty()) return values;
    var revision = guard(stats::exclusionRevision);
    var missing = new java.util.LinkedHashMap<String, StatsPort.Pick>();
    for (var want : wanted.entrySet()) {
      var hit = cache.find(baseKey(want.getKey()) + ":x" + revision, TierBoundary.class);
      if (hit.isPresent()) values.put(want.getKey(), hit.get().value());
      else missing.put(want.getKey(), want.getValue());
    }
    if (missing.isEmpty()) return values;
    var picks = List.copyOf(missing.values());
    var fresh =
        guard(
            () ->
                snapshot.read(
                    () ->
                        new Revised<>(
                            stats.exclusionRevision(),
                            stats.nthHighest(conditions, since, picks))));
    int i = 0;
    for (var key0 : missing.keySet()) {
      var value = fresh.value().get(i++);
      cache.save(baseKey(key0) + ":x" + fresh.revision(), new TierBoundary(value));
      values.put(key0, value);
    }
    return values;
  }

  /** 다음 티어 경계값 캐시(값이 없을 때도 캐시하려고 감싼다). */
  public record TierBoundary(BigDecimal value) {}

  private PercentileOf standing(
      StatsConditions conditions, Metric metric, BigDecimal value, Instant aggregatedAt) {
    var standing =
        cached(
            "standing:"
                + metric
                + ":"
                + value.stripTrailingZeros().toPlainString()
                + ":"
                + key(conditions),
            StatsPort.Standing.class,
            () -> stats.standing(conditions, conditions.since(aggregatedAt), metric, value));
    long rank = standing.greater() + 1;
    var status = SampleStatus.of(standing.total());
    var top =
        status == SampleStatus.READY
            ? StatsRules.topPercent(Math.min(rank, standing.total()), standing.total())
            : null;
    return new PercentileOf(value, rank, standing.total(), top, top == null ? null : Tier.of(top));
  }

  private Meta meta(StatsConditions conditions, long population, Instant now) {
    return new Meta(
        population,
        conditions,
        now,
        StatsRules.SNAPSHOT_LATEST,
        StatsRules.RULE_VERSION,
        StatsRules.MIN_SAMPLE,
        SampleStatus.of(population),
        // coverage는 characters 전체를 세므로 조건과 무관하게 따로 10분 캐시한다(PM #100 P2-1).
        cached("coverage", StatsPort.Coverage.class, stats::coverage));
  }

  private <T> T cached(String key0, Class<T> type, Supplier<T> loader) {
    // 데이터 시기가 바뀌면(2부) 개편 전에 센 값을 지금 값으로 내주지 않는다: 지금 시기를 모든 키에 넣는다(12-04).
    var baseKey = baseKey(key0);
    // 처리정지 목록이 바뀌면 집계(수·순서)도 바로 새로 센다: 목록 내용 값을 키에 넣는다(#757).
    var key = baseKey + ":x" + guard(stats::exclusionRevision);
    var hit = cache.find(key, type);
    // 캐릭터를 나열하는 결과는 캐시 뒤 처리정지 목록에 든 캐릭터가 있으면 다시 센다(집계 SQL이 목록을 뺀다). 목록 추가는 운영자가 DB에 직접
    // 하므로 지울 시점을 알 수 없어, 캐시를 쓸 때마다 한 번 확인한다.
    if (hit.isPresent() && !(hit.get() instanceof ListsCharacters rows && stopListed(rows)))
      return hit.get();
    // 저장할 열쇠의 목록 값과 집계를 한 스냅숏에서 읽는다(코드 리뷰 보안 #864 P3 후속): 위에서 읽은 값과 집계 사이에 목록이 바뀌면(빼고 다시
    // 넣기 포함) 새 목록으로 센 값이 옛 목록 열쇠에 10분 남던 창을 닫는다.
    var fresh =
        guard(() -> snapshot.read(() -> new Revised<>(stats.exclusionRevision(), loader.get())));
    cache.save(baseKey + ":x" + fresh.revision(), fresh.value());
    return fresh.value();
  }

  /** 캐시 열쇠의 시기 부분까지. 처리정지 목록 값(":x…")은 부르는 쪽이 붙인다. */
  private String baseKey(String key0) {
    return key0 + ":e" + gameEra.current();
  }

  private record Revised<T>(String revision, T value) {}

  private StatsSnapshot snapshot = StatsSnapshot.DIRECT;
  private GameEra gameEra = GameEra.FIRST;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void gameEra(GameEra gameEra) {
    this.gameEra = gameEra;
  }

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void snapshot(StatsSnapshot snapshot) {
    this.snapshot = snapshot;
  }

  private boolean stopListed(ListsCharacters rows) {
    var names = rows.listedCharacters();
    return !names.isEmpty() && !guard(() -> stats.stopListed(names)).isEmpty();
  }

  /** 캐릭터를 나열하는 결과. 캐시를 쓸 때 처리정지 목록을 다시 확인하는 대상이다. */
  interface ListsCharacters {
    List<StatsPort.Named> listedCharacters();
  }

  private static <T> T guard(Supplier<T> loader) {
    try {
      return loader.get();
    } catch (DataAccessException | TransactionException exception) {
      log.warn("통계 집계에 실패했습니다. 예외 유형={}", exception.getClass().getSimpleName());
      throw new BusinessException(StatsErrorCode.STATS_UNAVAILABLE);
    }
  }

  private static String key(StatsConditions conditions) {
    if (!conditions.validRange()) throw new BusinessException(StatsErrorCode.STATS_INVALID_RANGE);
    return conditions.cacheKey();
  }

  private static BigDecimal share(long part, long whole) {
    return BigDecimal.valueOf(part)
        .multiply(HUNDRED)
        .divide(BigDecimal.valueOf(whole), 2, RoundingMode.HALF_UP);
  }

  private static BigDecimal floor(BigDecimal value, BigDecimal width) {
    return value.divide(width, 0, RoundingMode.FLOOR).multiply(width);
  }

  public static BigDecimal defaultWidth(Metric metric) {
    return metric == Metric.ITEM_LEVEL ? BigDecimal.TEN : BigDecimal.valueOf(100);
  }

  public enum RankVisibility {
    VISIBLE,
    HIDDEN
  }

  public enum Scope {
    ALL,
    SERVER,
    CLASS,
    /** 같은 서버·같은 직업(#170). scopeValue는 "서버/직업". */
    SERVER_CLASS
  }

  public record Meta(
      long population,
      StatsConditions conditions,
      Instant aggregatedAt,
      String snapshot,
      String ruleVersion,
      int minSample,
      SampleStatus sampleStatus,
      StatsPort.Coverage coverage) {}

  /** supportShare는 역할을 판정한 캐릭터 중 서포터 비율(%)이다. */
  public record SummaryResult(
      Meta meta,
      BigDecimal itemLevelMean,
      BigDecimal itemLevelMedian,
      BigDecimal combatPowerMedian,
      BigDecimal combatPowerP90,
      long dealers,
      long supports,
      long unknownRole,
      BigDecimal supportShare,
      BigDecimal gemMeanLevel,
      long gemSample) {}

  public record Percentiles(
      BigDecimal p10, BigDecimal p25, BigDecimal p50, BigDecimal p75, BigDecimal p90) {}

  public record ClassStat(
      String className,
      long count,
      BigDecimal share,
      long dealers,
      long supports,
      long unknownRole,
      BigDecimal supportShare,
      BigDecimal itemLevelMean,
      BigDecimal gemMeanLevel,
      Percentiles combatPower,
      SampleStatus sampleStatus) {}

  public record ClassesResult(Meta meta, List<ClassStat> rows, Composition composition) {}

  /** from이 null이면 '5 미만', to가 null이면 10.0(마지막). to는 그 값을 넣지 않는다. */
  public record GemLevelBin(BigDecimal from, BigDecimal to, long count) {}

  /** gemSample = 구간 수의 합(보석을 관측한 캐릭터). meta.population은 모집단 전체. */
  public record GemLevelsResult(Meta meta, long gemSample, List<GemLevelBin> bins) {}

  /** to는 넣지 않는다. median은 count가 30 이상일 때만. */
  public record LevelCombatPowerBucket(
      BigDecimal from, BigDecimal to, long count, BigDecimal median) {}

  /** meta.population은 전투력이 있는 캐릭터 수(구간 수의 합). */
  public record LevelCombatPowerResult(Meta meta, List<LevelCombatPowerBucket> buckets) {}

  /** 구성 블록(B4). dealer + supportClassDealer + support + unknownRole = 표본. */
  public record Composition(long dealer, long supportClassDealer, long support, long unknownRole) {}

  /** 직업 각인 한 행: 직업 각인(공식 칭호 원문)과 직업별 통계와 같은 값. */
  public record ClassEngravingStat(String classEngraving, ClassStat stats) {}

  /** 직업별 직업 각인 미확인 수(장비 요약이 없거나 칭호가 빈 캐릭터). */
  public record ClassCount(String className, long count) {}

  public record ClassEngravingTableResult(
      Meta meta, List<ClassEngravingStat> rows, List<ClassCount> unknownByClass) {}

  /** 길드 탭 결과. guildName은 저장된 철자. */
  public record GuildDetailResult(
      String serverName,
      String guildName,
      int activeDays,
      Instant aggregatedAt,
      GuildDetail.Result detail)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return detail == null || detail.members() == null
          ? List.of()
          : detail.members().stream()
              .map(m -> new StatsPort.Named(m.characterName(), serverName))
              .toList();
    }
  }

  /** className은 전체 줄이면 null. 30 미만이면 mean·max·percentiles는 null. */
  public record BestCombatPowerStat(
      String className,
      long count,
      BigDecimal mean,
      BigDecimal max,
      Percentiles percentiles,
      SampleStatus sampleStatus) {}

  public record BestCombatPowerResult(
      Meta meta, BestCombatPowerStat overall, List<BestCombatPowerStat> classes) {}

  /**
   * @param classPopulation 장비 요약이 없는 캐릭터도 센 그 직업 모집단 수(/stats/classes의 인원과 같은 모집단)
   * @param braceletItemLevelMin 팔찌 전투 특성에 실제로 쓴 아이템 레벨 기준(itemLevelMin과 요청 값 중 큰 값)
   * @param classEngravingStatus 직업 각인 비율의 표본 상태(직업 각인 필터와 무관한 직업 전체 표본 기준)
   * @param details 장비 요약 v2 표본으로만 센 코어·스킬 항목(v2 표본 30 미만이면 빈 칸)
   */
  public record ClassBuildsResult(
      Meta meta,
      String className,
      String classEngraving,
      long classPopulation,
      BigDecimal braceletItemLevelMin,
      SampleStatus classEngravingStatus,
      java.util.Map<String, String> definitions,
      ClassBuilds.Result builds,
      ClassBuilds.Details details) {}

  /**
   * dealers·supports·unknownRole·itemLevelMean·combatPower는 직업 행(ClassStat)과 같은 계산이다(표본 30 미만이면
   * combatPower null).
   */
  public record ServerStat(
      String serverName,
      long count,
      BigDecimal share,
      BigDecimal itemLevelMedian,
      BigDecimal combatPowerMedian,
      long knownCharacters,
      long rosters,
      SampleStatus sampleStatus,
      long dealers,
      long supports,
      long unknownRole,
      BigDecimal itemLevelMean,
      Percentiles combatPower) {}

  /** 분포 위 '상위 topPercent%' 기준값: 내림차순 rank번째 값. 이 값 이상이면 percentileOf.topPercent ≤ topPercent다. */
  public record TopPercentCutoff(int topPercent, long rank, BigDecimal value) {}

  public record ServersResult(Meta meta, List<ServerStat> rows) {}

  public record Bin(BigDecimal from, BigDecimal to, long count) {}

  public record PercentileOf(
      BigDecimal value, long rank, long total, BigDecimal topPercent, Tier tier) {}

  /** topPercentCutoffs: 전투력 분포만, 표본이 READY일 때만(아니면 null). 기준 순위가 0인 항목은 빠진다. */
  public record DistributionResult(
      Meta meta,
      Metric metric,
      BigDecimal width,
      List<Bin> bins,
      PercentileOf percentileOf,
      List<TopPercentCutoff> topPercentCutoffs) {}

  public record SnapshotInfo(String snapshot, Instant aggregatedAt, long population) {}

  public record SnapshotsResult(List<SnapshotInfo> snapshots) {}

  public record RankedCharacter(
      long rank,
      String characterName,
      String serverName,
      String className,
      String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      BigDecimal topPercent,
      Tier tier,
      BigDecimal bestCombatPower,
      StatsPort.ArkPassiveSummary arkPassive,
      StatsPort.EstherWeapon estherWeapon,
      String imageUrl,
      /** 길드 필터를 줬을 때만 그 캐릭터의 길드 이름. 그 밖에는 null(응답에서 빠짐). */
      String guildName,
      /** 어제 같은 보기의 순위. 비교하지 않거나 어제 없던 캐릭터면 null(응답에서 빠짐). */
      Long previousRank) {}

  /** 수집품 랭킹 결과(#295). unit은 ROSTER·CHARACTER(응답에서는 문자열). */
  public record CollectibleRankingResult(
      Meta meta, String unit, int page, int size, List<RankedCollectible> rows)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return rows == null
          ? List.of()
          : rows.stream().map(r -> new StatsPort.Named(r.characterName(), r.serverName())).toList();
    }
  }

  public record RankedCollectible(
      long rank,
      String characterName,
      String serverName,
      String className,
      BigDecimal itemLevel,
      long characterCount,
      BigDecimal progressPercent,
      long point,
      long maxPoint,
      Instant observedAt,
      List<StatsPort.CollectibleType> types,
      String imageUrl) {}

  /** 원정대 랭킹 결과(#297). basis·aggregate는 응답에서 문자열. */
  public record RosterRankingResult(
      Meta meta,
      String basis,
      String aggregate,
      int page,
      int size,
      long excludedRosters,
      List<RankedRoster> rows)
      implements ListsCharacters {
    /** 대표와 구성(composition) 캐릭터 모두. 구성은 대표 서버의 캐릭터만이라 서버는 행의 서버다. */
    @Override
    public List<StatsPort.Named> listedCharacters() {
      if (rows == null) return List.of();
      var names = new ArrayList<StatsPort.Named>();
      for (var row : rows) {
        names.add(new StatsPort.Named(row.characterName(), row.serverName()));
        if (row.composition() != null)
          for (var member : row.composition())
            names.add(new StatsPort.Named(member.characterName(), row.serverName()));
      }
      return List.copyOf(names);
    }
  }

  public record RankedRoster(
      long rank,
      String characterName,
      String serverName,
      String className,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      long characterCount,
      long usedCharacters,
      BigDecimal value,
      List<StatsPort.RosterMember> composition,
      String imageUrl) {}

  /**
   * 캐릭터 기준 수집품 순위 결과(#303). reason이 있으면 rank·값은 null. 캐시를 쓸 때 그 캐릭터가 처리정지 목록에 들었으면 다시 센다(목록 캐릭터는
   * 순위가 없다).
   */
  public record CollectibleStandingResult(
      Meta meta,
      String unit,
      String characterName,
      String serverName,
      Long rank,
      long total,
      BigDecimal topPercent,
      BigDecimal progressPercent,
      Long point,
      Long maxPoint,
      String reason)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return characterName == null
          ? List.of()
          : List.of(new StatsPort.Named(characterName, serverName));
    }
  }

  /** 길드 랭킹 결과(#301). sort는 응답에서 문자열. */
  public record GuildRankingResult(
      Meta meta,
      String sort,
      int page,
      int size,
      int minMembers,
      long excludedGuilds,
      Long excludedMatches,
      Long matchCount,
      List<RankedGuild> rows) {}

  public record RankedGuild(
      long rank,
      String serverName,
      String guildName,
      long memberCount,
      BigDecimal itemLevelAvg,
      BigDecimal itemLevelSum,
      BigDecimal combatPowerAvg,
      long combatPowerCount,
      BigDecimal combatPowerAvgTop,
      long combatPowerTopCount,
      BigDecimal combatPowerTotal) {}

  /** 수집품 항목별 보유율 결과(#305). type이 null이면 전체 종류. */
  public record CollectibleOwnershipResult(Meta meta, String type, List<OwnedItem> items) {}

  public record OwnedItem(
      String type,
      String name,
      int sortOrder,
      int maxPoint,
      long ownedRosters,
      long completedRosters,
      BigDecimal ownedPercent,
      BigDecimal completedPercent) {}

  /** 칭호 장착 확인 비율 결과(#311). title이 null이면 전체 칭호. */
  public record TitleEquipResult(Meta meta, String title, List<EquippedTitle> titles) {}

  public record EquippedTitle(
      String title,
      long equippedRosters,
      BigDecimal equippedPercent,
      long observedRosters,
      BigDecimal observedPercent,
      long newRosters30d,
      long observedCharacters) {}

  /**
   * classEngraving은 요청한 직업 각인(없으면 null), classEngravingUnknown은 필터를 켰을 때 같은 조건에서 직업 각인을 모르는(마지막 장비
   * 요약이 없는) 캐릭터 수(필터를 끄면 null)다(#618).
   */
  public record RankingResult(
      Meta meta,
      Metric metric,
      int page,
      int size,
      List<RankedCharacter> rows,
      String classEngraving,
      Long classEngravingUnknown,
      /** 어제(KST) 일별 스냅숏과 비교했으면 그 날짜. 비교하지 않는 보기·스냅숏이 없으면 null. */
      java.time.LocalDate previousSnapshotDate)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return rows == null
          ? List.of()
          : rows.stream().map(r -> new StatsPort.Named(r.characterName(), r.serverName())).toList();
    }
  }

  public record TitleCount(String title, long count) {}

  public record ClassEngravingCounts(List<TitleCount> titles, long unknown, Instant aggregatedAt) {
    public ClassEngravingCounts {
      titles = titles == null ? List.of() : List.copyOf(titles);
    }
  }

  public record ClassEngravingCount(String name, Long count) {}

  public record ClassEngravingsResult(
      String className,
      List<ClassEngravingCount> classEngravings,
      Long unknown,
      Instant aggregatedAt) {}

  public record EfficiencyRankedCharacter(
      long rank,
      String characterName,
      String serverName,
      String className,
      String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      BigDecimal value,
      java.time.Instant observedAt,
      BigDecimal topPercent,
      Tier tier,
      String imageUrl) {}

  /**
   * @param unavailableReasonCode 2부 대비 끄기로 비운 랭킹이면 GAME_UPDATE_UNSUPPORTED, 아니면 null
   */
  public record EfficiencyRankingResult(
      Meta meta,
      StatsPort.EfficiencyKind kind,
      String ruleVersion,
      int page,
      int size,
      List<EfficiencyRankedCharacter> rows,
      String unavailableReasonCode)
      implements ListsCharacters {
    @Override
    public List<StatsPort.Named> listedCharacters() {
      return rows == null
          ? List.of()
          : rows.stream().map(r -> new StatsPort.Named(r.characterName(), r.serverName())).toList();
    }
  }

  public record RankEntry(
      Metric metric,
      Scope scope,
      String scopeValue,
      long rank,
      long total,
      BigDecimal topPercent,
      Tier tier,
      SampleStatus sampleStatus,
      Tier nextTier,
      BigDecimal nextTierValue,
      BigDecimal nextTierGap) {}

  public record CharacterRankResult(
      String characterName,
      String serverName,
      String className,
      String position,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      Instant refreshedAt,
      RankVisibility rankVisibility,
      boolean included,
      StatsConditions conditions,
      Instant aggregatedAt,
      String ruleVersion,
      int minSample,
      List<RankEntry> entries) {}
}
