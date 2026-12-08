package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.application.CombatPowerSimulationService.Change;
import com.loakraken.character.application.CombatPowerSimulationService.Kind;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CombatPowerGemModel;
import com.loakraken.character.domain.CombatPowerPolishValues;
import com.loakraken.character.domain.CombatPowerReasons;
import com.loakraken.character.domain.CombatPowerRefineModel;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RelicBookPriceService;
import com.loakraken.refining.application.RefiningPlanService;
import com.loakraken.refining.domain.RefiningOptimal;
import com.loakraken.refining.domain.RefiningPlan;
import com.loakraken.refining.domain.RefiningRules;
import com.loakraken.specup.domain.SpecUpCost;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 스펙업 가이드(#315, 계약 v0). 캐릭터 캐시의 현재 세팅에서 후보 업그레이드마다 전투력 시뮬레이터를 <b>변화 하나</b>로 돌려 Δ전투력을 구하고(후보끼리 더하지
 * 않음), 시세 캐시로 비용을 붙여 1만 골드당 전투력으로 정렬한다. 공식 API를 부르지 않는다. 계산할 수 없는 후보도 목록에 이유와 함께 남긴다.
 */
@Service
public class SpecUpService {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(SpecUpService.class);
  public static final String RULE_VERSION = "spec-up-v3";
  static final Pattern GEM = Pattern.compile("(\\d+)레벨 (\\S+)의 보석");
  static final Set<String> WEAPON_ARMOR = Set.of("무기", "투구", "상의", "하의", "장갑", "어깨");
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private final CombatPowerSimulationService simulator;
  private final MarketAuctionService auctions;
  private final RelicBookPriceService books;
  private final RefiningPlanService plans;
  private final RefiningMaterialPriceService materials;
  private final CombatPowerGemModel.Coefficients gemCoefficients;
  private final SpecUpKrakenScore kraken;
  private final CombatPowerPolishValues polishValues;
  private final com.loakraken.refining.domain.OptimalStageCache optimalCache;
  private final com.loakraken.refining.domain.VambraceRules vambrace;
  private final com.loakraken.refining.domain.AdvancedRefineRules advancedRules;
  private final boolean polishPriceFill;
  private final boolean enabled;

  /**
   * 팔 보호구(완갑) 재련 줄을 낼지(spec-up.arm-guard.enabled, 기본 켬). 끄면 목록·줄 상세 모두 완갑 줄이 없다(되돌리기 없이 숨기는 스위치,
   * PM-프론트 10-25). 시작할 때 읽는다(S12): api를 다시 띄우면 이미 채워진 캐시(캐릭터·시세·목표 경로·회차별 최적)가 있어도 첫 요청부터 빠진다.
   */
  private final org.springframework.core.env.Environment environment;

  /** 단계 풀이 다시 채우기 스위치(PM 총괄 12-09 컷 3 [A]). 정확히 on일 때만 켠다. 그 밖의 값(없음 포함)은 지금과 같다. */
  static final String STAGE_REWARM = "spec-up.stage-rewarm.enabled";

  /**
   * 최근 쓴 단계(등급·부위·단계). 스위치가 켜져 있을 때만 있고, 꺼져 있으면 null이라 적지 않는다(지금과 같음). 예열이 재련 재료 시세를 저장하면 {@link
   * StageOptimumRewarm}이 꺼내 새 시세로 미리 푼다.
   */
  private final RecentStages recentStages;

  /** 빈 칸 후보 레벨: 기본 공격력 %가 확인된 6~10레벨만(1~5레벨은 계수표에 근거가 없어 계산하지 않는다). */
  static final int EMPTY_SLOT_MIN_LEVEL = 6;

  public SpecUpService(
      CombatPowerSimulationService simulator,
      MarketAuctionService auctions,
      RelicBookPriceService books,
      RefiningPlanService plans,
      RefiningMaterialPriceService materials,
      CombatPowerGemModel.Coefficients gemCoefficients,
      SpecUpKrakenScore kraken,
      CombatPowerPolishValues polishValues,
      com.loakraken.refining.domain.OptimalStageCache optimalCache,
      com.loakraken.refining.domain.VambraceRules vambrace,
      com.loakraken.refining.domain.AdvancedRefineRules advancedRules,
      @Value("${spec-up.enabled:false}") boolean enabled,
      // 연마 시세 칸을 요청에서 채우는가(PM 총괄 10-25: 기본 꺼짐 — 꺼져 있으면 캐시된 칸만 쓰고 없으면 비용 미확정).
      @Value("${spec-up.polish-price-fill.enabled:false}") boolean polishPriceFill,
      org.springframework.core.env.Environment environment,
      io.micrometer.core.instrument.MeterRegistry meters) {
    this.simulator = simulator;
    this.auctions = auctions;
    this.books = books;
    this.plans = plans;
    this.materials = materials;
    this.gemCoefficients = gemCoefficients;
    this.kraken = kraken;
    this.polishValues = polishValues;
    this.optimalCache = optimalCache;
    this.vambrace = vambrace;
    this.advancedRules = advancedRules;
    this.polishPriceFill = polishPriceFill;
    this.enabled = enabled;
    this.environment = environment;
    this.meters = meters;
    this.recentStages =
        "on".equals(environment.getProperty(STAGE_REWARM)) ? new RecentStages() : null;
    // 모르는 값은 시작 때 경고 한 줄만(시작을 막지 않음, 지금과 같음). 값은 다른 스위치와 함께 시작할 때 한 번 읽는다(S12).
    var atStart = removedKinds(environment);
    if (!atStart.ignored().isEmpty())
      log.warn(
          "event=spec_up_removed_kinds_ignored values={} removable={}",
          atStart.ignored(),
          new java.util.TreeSet<>(SpecUpRemovedKinds.REMOVABLE));
  }

  /** 시작할 때 한 번 읽은 스펙업 스위치(PM 총괄 12-07 S12). 처음 부를 때까지 시작 읽기가 없었으면(시험 객체) 그때 읽는다. */
  private volatile SpecUpSwitches boundSwitches;

  /**
   * 스펙업 스위치(PM 총괄 12-07 S12). 시작할 때 한 번 읽은 값을 준다 — 이 스위치들은 환경 변수·yaml에서만 오고 api를 다시 만들어야 바뀐다(실행 중에
   * 설정 원천을 바꾸는 곳이 없다). 요청 입구와 요청 밖 일(예열)이 일을 시작할 때 부르고 그 값을 아래로 넘긴다.
   */
  SpecUpSwitches switches() {
    var bound = boundSwitches;
    if (bound == null) {
      bound = readSwitches(environment, guard);
      boundSwitches = bound;
    }
    return bound;
  }

  /**
   * 시작할 때 스위치를 읽는다(주입이 끝난 뒤라 막기 스위치도 읽음). 지금 코드가 요청에서 거절할 값(참·거짓으로 읽을 수 없는 값)이면 여기서 실패해 api가 뜨지
   * 않는다.
   */
  @jakarta.annotation.PostConstruct
  void bindSwitches() {
    boundSwitches = readSwitches(environment, guard);
  }

  /**
   * 시험 전용: 설정을 바꾼 시험이 스위치를 다시 읽게 한다(PM 총괄 12-07 S12 A). 운영 코드는 부르지 않는다 — RegressionGuardTest가
   * src/main에서 이 이름을 부르는 곳이 없는지 본다. 운영에서는 스위치가 시작할 때 한 번만 읽힌다.
   */
  public void rebindSwitchesForTest() {
    bindSwitches();
  }

  /**
   * 설정에서 스펙업 스위치를 지금 읽는다(S8의 요청마다 읽기와 같은 이름·기본값·해석). 시작할 때만 부른다. guard가 없으면(시험 객체) 끄기·막기 모두 꺼짐.
   * 참·거짓으로 읽을 수 없는 값이면 Spring 변환 예외를 그대로 던진다.
   */
  static SpecUpSwitches readSwitches(
      org.springframework.core.env.Environment environment,
      com.loakraken.character.application.CombatPowerGuard guard) {
    return new SpecUpSwitches(
        environment.getProperty("spec-up.arm-guard.enabled", Boolean.class, true),
        environment.getProperty("spec-up.advanced-refine-cost.enabled", Boolean.class, false),
        environment.getProperty("spec-up.polish-cp.enabled", Boolean.class, false),
        environment.getProperty("spec-up.stone-cp.enabled", Boolean.class, false),
        environment.getProperty("spec-up.avatar-grade.enabled", Boolean.class, false),
        environment.getProperty("spec-up.karma-cp.enabled", Boolean.class, false),
        environment.getProperty("spec-up.polish-path.enabled", Boolean.class, false),
        environment.getProperty("spec-up.support-order.enabled", Boolean.class, false),
        environment.getProperty("spec-up.core-path.enabled", Boolean.class, false),
        removedKinds(environment),
        guard == null
            ? com.loakraken.character.application.CombatPowerGuard.Read.open(
                com.loakraken.character.application.CombatPowerGuard.Surface.SPEC_UP)
            : guard.read(com.loakraken.character.application.CombatPowerGuard.Surface.SPEC_UP));
  }

  /**
   * 없어지는 시스템의 단계 종류(spec-up.removed-kinds, 기본 빈 값). 시작할 때 스위치와 함께 읽는다. 비면 목록·추천 순서·목표 경로·캐시 키 모두
   * 지금과 같다.
   */
  private static SpecUpRemovedKinds removedKinds(
      org.springframework.core.env.Environment environment) {
    return SpecUpRemovedKinds.parse(environment.getProperty("spec-up.removed-kinds", ""));
  }

  /**
   * 점수 입력 줄 전투력 실패 수(loakraken.spec_up.row_cp_failed{kind, error}). 스위치를 켠 뒤 줄이 조용히 점수만으로 떨어지는지 보는
   * 값이다. kind는 POLISH·ABILITY_STONE(목록 줄)·POLISH_STEP(추천 순서 연마 단계가 빠짐), error는 예외 클래스 이름,
   * line_mismatch(점수 입력 줄과 툴팁 줄이 다름), level_mismatch(카르마 레벨이 다름) 또는 unmappable이라 값이 몇 개뿐이다.
   */
  private final io.micrometer.core.instrument.MeterRegistry meters;

  /** 보석 계수표(목록 후보의 기본 공격력 %와 같은 표, 추천 순서 단계 상세가 쓴다). */
  CombatPowerGemModel.Coefficients gemCoefficients() {
    return gemCoefficients;
  }

  /** 목록 스톤 줄과 같은 배치(점수가 오르는 목표 조합마다 하나). 점수 입력을 읽을 수 없으면 null(추천 순서는 앞 배치만). */
  java.util.List<Map<String, Integer>> stoneOrientations(
      CharacterResult snapshot, SpecUpSwitches sw) {
    // 비교 기준은 점수 표시와 상관없이 늘 점수로 배치를 고른다(PM 총괄 11-15): 표시 스위치가 꺼져도 안에서 점수를 잰다.
    return SpecUpScoreCandidates.stoneOrientations(
        kraken, kraken.internalContext(snapshot, sw.guard()));
  }

  /**
   * 추천 순서·목표 경로 카르마 단계의 시작 레벨(spec-up.karma-cp.enabled): 툴팁(아크 패시브 설명) 레벨, 점수 입력이 있으면 그 레벨과 같을 때만(두
   * 원문 파서가 갈라지면 단계를 내지 않음). 스위치가 꺼졌거나 읽지 못하면 null.
   */
  Integer karmaPathLevel(CharacterResult snapshot, SpecUpSwitches sw) {
    if (!sw.karmaCp()) return null;
    var loadout = snapshot.details().loadout();
    // 깨달음 포인트 줄이 없으면 관측한 레벨이 아니라 단계를 내지 않는다(코드 리뷰 #1004 재실행 P2).
    var level = CombatPowerRefineModel.observedKarmaLevel(loadout);
    if (level == null) return null;
    var context = kraken.internalContext(snapshot, sw.guard());
    if (context != null && context.input() != null) {
      var input = context.input().path("arkPassive").path("enlightenment").path("karmalevel");
      if (input.isNumber() && input.asInt() != level) return null;
    }
    return level;
  }

  /** 크라켄 점수 문맥(목록과 같음). */
  SpecUpKrakenScore.Context krakenContext(CharacterResult snapshot, SpecUpSwitches sw) {
    return kraken.context(snapshot, sw.guard());
  }

  /** 추천 순서 KRAKEN의 점수: 처음 입력에 칸마다 마지막 단계 변경을 적용한 점수(SpecUpKrakenScore.chainedScore). */
  Double chainedKrakenScore(
      SpecUpKrakenScore.Context context,
      CharacterLoadout loadout,
      Map<String, List<Change>> slots,
      Map<String, SpecUpKrakenScore.Edit> edits) {
    return kraken.chainedScore(context, loadout, slots, edits);
  }

  /** chainedKrakenScore와 같고, 빈 보석 칸 채우기에 점수가 가정한 스킬도 준다. */
  SpecUpKrakenScore.Scored chainedKrakenScored(
      SpecUpKrakenScore.Context context,
      CharacterLoadout loadout,
      Map<String, List<Change>> slots,
      Map<String, SpecUpKrakenScore.Edit> edits,
      Map<String, List<SpecUpKrakenScore.Fill>> fillMemo) {
    return kraken.chainedScored(context, loadout, slots, edits, fillMemo);
  }

  /**
   * 추천 순서 KRAKEN에서 빼는 보석 칸: 작열(쿨) 칸(목록 KRAKEN 기본과 같이, PM 총괄 11-15 (d) C). 빈 칸은 점수가 넣을 스킬을 골라 셈하므로
   * 빼지 않는다(계산 검증 범위 기록 12-01, 점수를 낼 수 없으면 그 단계만 빠짐).
   */
  static java.util.Set<String> krakenExcludedGemSlots(CharacterLoadout loadout) {
    return cooldownGemSlots(loadout);
  }

  static java.util.Set<String> cooldownGemSlots(CharacterLoadout loadout) {
    var result = new java.util.HashSet<String>();
    if (loadout.gems() == null) return result;
    var effects = gemEffects(loadout);
    for (var gem : loadout.gems().items()) {
      if (gem == null || gem.slot() == null || gem.name() == null) continue;
      var matcher = GEM.matcher(gem.name());
      String kind = matcher.find() ? matcher.group(2) : null;
      if ("COOLDOWN".equals(gemType(kind, effects.get(gem.slot()))))
        result.add("GEM_LEVEL:" + gem.slot());
    }
    return result;
  }

  /**
   * 추천 순서·목표 경로의 연마 단계 후보 하나. slot은 장신구 칸(POLISH:장비 순번, 같은 칸은 뒤 단계가 앞 매물을 바꿈), changes는 처음 장신구와 다른
   * 줄의 공개 시뮬레이터 변경(줄마다 POLISH, 빠진 줄은 option NONE), full은 같은 줄까지 줄마다 하나(같은 장신구의 앞 단계가 바꾼 줄을 되돌릴 때
   * 씀).
   */
  record PolishStep(
      String slot,
      String id,
      String target,
      String from,
      String to,
      String icon,
      String grade,
      SpecUpCost cost,
      List<Change> changes,
      List<Change> full,
      boolean afterTop,
      SpecUpKrakenScore.Edit kraken) {
    /** kraken = 이 매물의 점수 입력 편집(추천 순서 sort=KRAKEN의 점수, 없으면 null). */
    PolishStep(
        String slot,
        String id,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        SpecUpCost cost,
        List<Change> changes,
        List<Change> full,
        boolean afterTop) {
      this(slot, id, target, from, to, icon, grade, cost, changes, full, afterTop, null);
    }

    PolishStep(
        String slot,
        String id,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        SpecUpCost cost,
        List<Change> changes,
        List<Change> full) {
      this(slot, id, target, from, to, icon, grade, cost, changes, full, false);
    }

    /** 줄 번호 line의 목표 변경(full: 지금과 같은 줄까지 줄마다 하나). 없으면 null. */
    Change lineChange(int line) {
      for (var change : full) if (change.line() != null && change.line() == line) return change;
      return null;
    }
  }

  /** 연마 단계를 보는 점수 문맥: 스위치 켬 + 딜러 + 크라켄 점수 입력. 아니면 null. */
  private SpecUpKrakenScore.Context polishContext(CharacterResult snapshot, SpecUpSwitches sw) {
    if (!sw.polishPath() || CombatPowerSimulationService.roleReason(snapshot) != null) return null;
    var context = kraken.context(snapshot, sw.guard());
    return context.available() && !context.support() ? context : null;
  }

  /**
   * 이 답(추천 순서·목표 경로)이 연마 단계를 후보로 보는지(프론트 11-21, 응답 polishStepsConsidered). polishSteps와 같은 조건이라 고른
   * 연마 단계가 없어도 true일 수 있다.
   */
  boolean polishPathApplies(CharacterResult snapshot, SpecUpSwitches sw) {
    return polishContext(snapshot, sw) != null;
  }

  /**
   * 이 답이 깨달음 카르마 단계를 후보로 보는지(응답 karmaStepsConsidered): 스위치 켬 + (딜러 또는 KRAKEN 순서). 서포터는 점수로 고르는
   * KRAKEN 순서에서만 카르마 단계를 고르고, 전투력으로 고르는 순서·목표 경로에서는 시뮬레이터가 서포터 전투력을 내지 않는다.
   */
  boolean karmaPathApplies(CharacterResult snapshot, boolean krakenOrder, SpecUpSwitches sw) {
    return sw.karmaCp()
        && (krakenOrder || CombatPowerSimulationService.roleReason(snapshot) == null);
  }

  /**
   * 연마 단계 후보(스위치가 꺼졌거나, 딜러가 아니거나, 크라켄 점수 입력이 없으면 빈 목록). 비용은 목록과 같은 식이고 캐시된 연마 시세 칸만 쓴다(경로는 시세 칸을
   * 채우지 않음). 변경을 만들 수 없는 줄(점수 입력·툴팁이 다름, 수치표에 없음)은 뺀다.
   */
  List<PolishStep> polishSteps(CharacterResult snapshot, SpecUpSwitches sw) {
    // 연마 종류를 뺐으면(spec-up.removed-kinds) 경로 연마 단계도 없다.
    if (sw.removed().removes(Kind.POLISH.name())) return List.of();
    var context = polishContext(snapshot, sw);
    if (context == null) return List.of();
    var loadout = snapshot.details().loadout();
    var rows = SpecUpScoreCandidates.polish(context.input(), loadout, polishValues);
    if (rows == null) return List.of();
    // 경로가 장신구를 상·상으로 바꾼 뒤에만 쓰는 셋째 줄 고정값 후보(afterTop).
    var afterTop = SpecUpScoreCandidates.polishAfterTop(context.input(), loadout, polishValues);
    var topIds = new java.util.HashSet<String>();
    if (afterTop != null) {
      rows = new ArrayList<>(rows);
      for (var row : afterTop) {
        topIds.add(row.id());
        rows.add(row);
      }
    }
    var fill = new MarketAuctionService.PolishFill(false);
    prefetchPolish(loadout, context, rows, topIds, fill, null);
    var pricesAt = new Instant[1];
    var steps = new ArrayList<PolishStep>();
    for (var row : rows) {
      if (!(row.kraken() instanceof SpecUpKrakenScore.Polish polish) || polish.index() == null)
        continue;
      List<Change> changes;
      List<Change> full;
      try {
        changes =
            simulator.polishSwapChanges(snapshot, polish.index(), polish.current(), polish.lines());
        full =
            simulator.polishSwapChanges(
                snapshot, polish.index(), polish.current(), polish.lines(), true);
      } catch (RuntimeException exception) {
        var error = exception.getClass().getSimpleName();
        log.warn("event=spec_up_polish_step_skipped id={} error={}", row.id(), error);
        meters
            .counter("loakraken.spec_up.row_cp_failed", "kind", "POLISH_STEP", "error", error)
            .increment();
        continue;
      }
      if (changes == null || full == null) {
        // 점수 입력 줄과 툴팁 줄이 다르거나 목표 줄이 수치표에 없음: 단계에서 빠지는 것을 셈한다(스위치를 켠 뒤 조용히 빠지는지).
        meters
            .counter(
                "loakraken.spec_up.row_cp_failed", "kind", "POLISH_STEP", "error", "unmappable")
            .increment();
        continue;
      }
      if (changes.isEmpty()) continue;
      steps.add(
          new PolishStep(
              "POLISH:" + polish.index(),
              row.id(),
              row.target(),
              row.from(),
              row.to(),
              row.icon(),
              row.grade(),
              polishCost(loadout, context, row, fill, pricesAt, topIds.contains(row.id())),
              changes,
              full,
              topIds.contains(row.id()),
              polish));
    }
    return List.copyOf(steps);
  }

  /**
   * 추천 순서·목표 경로의 코어 교체 단계 후보 하나(spec-up.core-path.enabled): 목록과 같은 코어 줄(Δ전투력·Δ크라켄 점수는 교체의 기대값,
   * change는 없음), 반올림 전 Δ크라켄 점수(KRAKEN 고르기, 없으면 null), 반올림 전 기대 전투력 상승률 %(경로가 고를 때의 전투력에 곱한다, 서포터·계산
   * 못 함이면 null).
   */
  record CoreSwapStep(Candidate row, Double krakenRaw, Double gainPct) {}

  /** 코어 교체 단계의 시세 지문(목록 캐시 지문과 같은 식). 코어 비용이 없는 시험 객체면 빈 문자열. */
  String coreSwapSignature(SpecUpMarketReads reads) {
    return corePointPricing == null ? "" : corePointPricing.signature(reads.gemPrices());
  }

  /**
   * 추천 순서·목표 경로에 넣을 코어 교체 단계 후보(PM 총괄 12-08 (1)): 목록과 같은 만들기(코어 줄, 교체 가정, 기대 Δ전투력, 기대 Δ크라켄 점수)로 교체
   * 가정이 있는 코어 줄만 돌려준다. 스위치가 꺼졌거나, 코어 종류를 뺐거나, 아크 그리드가 없으면 빈 목록. 경로는 시세 칸을 채우지 않는다(캐시된 젬 시세만).
   */
  List<CoreSwapStep> coreSwapSteps(
      CharacterResult snapshot, SpecUpSwitches sw, SpecUpMarketReads reads) {
    if (!sw.corePath() || sw.removed().removes(Kind.ARK_GRID_CORE.name())) return List.of();
    var loadout = snapshot.details().loadout();
    if (loadout.arkGrid() == null || loadout.arkGrid().slots().isEmpty()) return List.of();
    var context = kraken.context(snapshot, sw.guard());
    var planned = new ArrayList<Planned>();
    var swaps = new HashMap<String, CorePointPricing.Swap>();
    var scores = new HashMap<String, Double>();
    arkGridCores(snapshot, planned, swaps, context, scores, reads);
    var roleReason = CombatPowerSimulationService.roleReason(snapshot);
    var models = new Models(snapshot);
    var result = new ArrayList<CoreSwapStep>();
    for (var plan : planned) {
      var swap = swaps.get(plan.id());
      if (swap == null) continue;
      // 목록 만들기(guide)의 코어 교체 줄과 같은 순서·같은 식.
      var candidate =
          roleReason != null
              ? plan.candidate(
                  "UNSUPPORTED",
                  null,
                  null,
                  null,
                  null,
                  CombatPowerReasons.classify(roleReason),
                  null)
              : coreSwapCandidate(snapshot, models, plan, swap);
      var raw =
          kraken.coreSwapDelta(
              context,
              loadout,
              plan.change().slotIndex(),
              plan.change().grade(),
              swap.outcomes(),
              scores);
      candidate =
          candidate
              .withKraken(raw == null ? null : SpecUpKrakenScore.round2(raw), raw, plan.cost())
              .withCoreGemSwap(CoreGemSwap.of(swap.gemIndex(), swap.type(), swap.grade()));
      result.add(
          new CoreSwapStep(
              candidate,
              raw,
              candidate.deltaCombatPower() == null ? null : swap.expectedGainPct()));
    }
    return List.copyOf(result);
  }

  /**
   * 스톤 줄의 시뮬레이터 변경(각인마다 STONE_ENGRAVING, 목표 레벨). 장착한 스톤의 각인 줄에 없는 이름이 있으면 null(시뮬레이터는 없는 각인을 오류로
   * 돌려주므로 그 줄은 점수만 남긴다).
   */
  static List<Change> stoneChanges(CharacterLoadout loadout, Map<String, Integer> levels) {
    var names = new java.util.HashSet<String>();
    for (var item : loadout.equipment())
      if (item != null && item.detail() != null)
        for (var line : item.detail().stoneEngravings())
          if (line != null && line.name() != null) names.add(line.name());
    var changes = new ArrayList<Change>();
    for (var entry : levels.entrySet()) {
      if (!names.contains(entry.getKey())) return null;
      // 추천 순서의 스톤 단계와 같은 변경(코드 리뷰 #947 P3).
      changes.add(SpecUpGoalService.stoneChange(entry.getKey(), entry.getValue()));
    }
    return changes.isEmpty() ? null : changes;
  }

  /** 완갑 target 단계의 등급(목록 줄과 같은 규칙). 정할 수 없으면 null. */
  String armGuardGrade(String current, int target) {
    return kraken.armGuardGrade(current, target);
  }

  /**
   * 완갑 refine → refine + 1 한 단계 비용(추천 순서·목표 경로). 목록 줄과 같은 풀이(회차별 최적 숨결)이고, 단계마다 장인의 기운이 0에서 시작하므로
   * 단계 비용을 더하면 목록의 누적 풀이와 같은 계획이다. 시세를 쓰면 pricesAt을 가장 오래된 관측 시각으로 맞춘다.
   */
  SpecUpCost armGuardStepCost(
      int refine,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt) {
    var breakdown = armGuardBreakdown(refine, refine + 1, prices);
    if ("OK".equals(breakdown.cost().status())
        && (pricesAt[0] == null || breakdown.prices().observedAt().isBefore(pricesAt[0])))
      pricesAt[0] = breakdown.prices().observedAt();
    return breakdown.cost();
  }

  /** KRAKEN: Δ크라켄 점수 ÷ 비용(비교 기준 B 스펙업 추천과 같은 순서). 점수를 낼 수 없으면 EFFICIENCY로 되돌린다. */
  public enum Sort {
    EFFICIENCY,
    DELTA,
    KRAKEN
  }

  /** change가 null이면 시뮬레이터 입력으로 만들 수 없는 종류(한 줄로 알림)다. */
  public record Candidate(
      String id,
      String kind,
      String target,
      String from,
      String to,
      String icon,
      String grade,
      String skillName,
      String suggestedTo,
      Change change,
      String status,
      BigDecimal deltaCombatPower,
      BigDecimal deltaPercent,
      SpecUpCost cost,
      BigDecimal combatPowerPer10kGold,
      String reasonCode,
      String reason,
      String reasonDetail,
      Boolean emptySlot,
      BigDecimal baseAttackPctFrom,
      BigDecimal baseAttackPctTo,
      BigDecimal deltaKrakenScore,
      BigDecimal krakenScorePer100kGold,
      String gemType,
      /**
       * KRAKEN 정렬 키: 반올림 전 10만 골드당(raw ÷ 비용 × 10만). 비교 기준 B 원본도 반올림 전 값으로 정렬하고 표시만 둘째 자리다(계산 검증
       * 11-01). 응답에는 내지 않는다(화면 값은 krakenScorePer100kGold).
       */
      Double krakenRank,
      /** 점수를 낼 수 있는 캐릭터인데 이 줄의 Δ크라켄 점수를 매기지 않은 이유(코드·문장, PM 총괄 11-21). 그 밖에는 null. */
      String krakenScoreReasonCode,
      String krakenScoreReason,
      /** 코어 젬 교체 줄만: 이 줄의 비용·Δ가 가정한 교체(PM 총괄 12-01 계획 (a)). 그 밖에는 null. */
      CoreGemSwap coreGemSwap) {
    /** 빈 보석 칸 줄: 새 보석을 넣을 스킬이 정해지지 않아 점수 모델이 Δ를 내지 않는다(전투력은 칸과 상관없는 기본 공격력이라 낸다). */
    static final String EMPTY_GEM_SLOT = "KRAKEN_SCORE_EMPTY_GEM_SLOT";

    static final String EMPTY_GEM_SLOT_TEXT = "빈 보석 칸은 넣을 스킬이 정해지지 않아 크라켄 점수를 매기지 않아요.";

    /**
     * 코어 젬 교체 줄: 교체 끝의 크라켄 점수를 잴 수 없음(상태의 옵션 레벨을 읽지 못함·점수 입력에 그 코어가 없음 등). 계획 (a) 2단계부터 Δ는 보통 있고, 이
     * 이유는 잴 수 없을 때만이다.
     */
    static final String CORE_GEM_SWAP_KRAKEN = "KRAKEN_SCORE_CORE_GEM_SWAP_PENDING";

    static final String CORE_GEM_SWAP_KRAKEN_TEXT = "젬 교체의 크라켄 점수 변화는 셀 수 없어 매기지 않았어요.";

    /**
     * 아바타 등급 줄(PM 총괄·계산 검증 12-04): 점수 입력의 아바타 % 합이 시뮬레이터가 읽은 네 부위 합과 달라(덧입기만 있는 부위 등) 지금 값에서 Δ를 잴 수
     * 없음.
     */
    static final String AVATAR_KRAKEN = "KRAKEN_SCORE_AVATAR_MISMATCH";

    static final String AVATAR_KRAKEN_TEXT =
        "이 캐릭터의 아바타 주스탯 %를 읽지 못했거나 점수와 전투력이 다르게 읽어 크라켄 점수를 매기지 않았어요.";

    Candidate withKrakenReason(String code, String text) {
      return new Candidate(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          suggestedTo,
          change,
          status,
          deltaCombatPower,
          deltaPercent,
          cost,
          combatPowerPer10kGold,
          reasonCode,
          reason,
          reasonDetail,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          deltaKrakenScore,
          krakenScorePer100kGold,
          gemType,
          krakenRank,
          code,
          text,
          coreGemSwap);
    }

    /**
     * 코어 젬 교체 줄의 가정한 교체를 붙이고 변경(change)을 비운다. Δ는 새 젬의 모든 끝에 대한 기대값이라 시뮬레이터의 한 변경으로 같은 값을 낼 수 없다 —
     * 값이 다른 '적용해 보기'를 주지 않는다(PM 총괄 12-01 (b)).
     */
    Candidate withCoreGemSwap(CoreGemSwap swap) {
      return new Candidate(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          suggestedTo,
          null,
          status,
          deltaCombatPower,
          deltaPercent,
          cost,
          combatPowerPer10kGold,
          reasonCode,
          reason,
          reasonDetail,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          deltaKrakenScore,
          krakenScorePer100kGold,
          gemType,
          krakenRank,
          krakenScoreReasonCode,
          krakenScoreReason,
          swap);
    }

    /**
     * Δ크라켄 점수와 10만 골드당 점수를 붙인다. 10만 골드당은 같은 Δ에서 만든다(정렬 키 = 보이는 값). 전투력 계산이 UNSUPPORTED라 비용이 비었어도
     * Δ크라켄 점수가 있으면 계획한 비용(planned)을 준다 — 그래야 KRAKEN 정렬에서 비용으로 나눌 수 있다.
     */
    Candidate withKraken(BigDecimal delta, SpecUpCost planned) {
      return withKraken(delta, delta == null ? null : delta.doubleValue(), planned);
    }

    /**
     * raw는 반올림 전 Δ크라켄 점수. 10만 골드당 = raw ÷ 반올림 전 비용 × 10만을 소수 둘째 자리로(비교 기준 B 원본과 같은 계산 순서 — 카르마·스톤처럼
     * 비용이 정수가 아니거나 Δ가 작으면 반올림한 값끼리 나누면 둘째 자리가 달라진다).
     */
    Candidate withKraken(BigDecimal delta, Double raw, SpecUpCost planned) {
      var cost = this.cost == null && delta != null ? planned : this.cost;
      BigDecimal per100k = null;
      Double rank = null;
      if (delta != null
          && delta.signum() > 0
          && raw != null
          && cost != null
          && "OK".equals(cost.status())
          && cost.exact() != null
          && cost.exact() > 0) {
        double value = raw / cost.exact() * 100_000;
        if (Double.isFinite(value) && value > 0) {
          per100k = SpecUpKrakenScore.roundEfficiency(value);
          rank = value;
        }
      }
      return new Candidate(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          suggestedTo,
          change,
          status,
          deltaCombatPower,
          deltaPercent,
          cost,
          combatPowerPer10kGold,
          reasonCode,
          reason,
          reasonDetail,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          delta,
          per100k,
          gemType,
          rank,
          krakenScoreReasonCode,
          krakenScoreReason,
          coreGemSwap);
    }
  }

  /**
   * 코어 젬 교체 줄이 가정한 교체: 바꾸는 젬의 공식 번호(Index), 새 젬 종류, 등급(HERO·RARE), 화면 문장(1부터 세는 번호와 게임의 등급·종류 이름,
   * PM 총괄 12-01, 예 '2번 젬을 영웅 안정 젬으로 바꿀 때').
   */
  public record CoreGemSwap(int gemIndex, String type, String grade, String label) {
    static CoreGemSwap of(int gemIndex, String type, String grade) {
      var gradeName = GemRankingService.Grade.valueOf(grade).label;
      return new CoreGemSwap(
          gemIndex, type, grade, (gemIndex + 1) + "번 젬을 " + gradeName + " " + type + " 젬으로 바꿀 때");
    }
  }

  public record Guide(
      String characterName,
      String serverName,
      String className,
      BigDecimal combatPower,
      String ruleVersion,
      String simulatorRuleVersion,
      Instant fetchedAt,
      Instant pricesAt,
      String sort,
      int limit,
      int total,
      List<Candidate> candidates,
      BigDecimal krakenScore,
      String krakenRuleVersion,
      boolean cooldownGemsIncluded,
      String krakenSortUnavailableReason,
      boolean supportOrderAvailable,
      String krakenScoreRole) {
    /**
     * limit으로 자른 목록(캐시한 전체 목록에서). candidates는 순위에 든 후보(total개, 정렬 순) 뒤에 순위 밖 후보가 붙어 있으므로 앞 total개만
     * limit으로 자르고 뒤는 그대로 둔다 — limit을 바꿔 만든 목록과 같다.
     */
    Guide withLimit(int limit) {
      int ranked = Math.min(limit, total);
      var sliced = new ArrayList<Candidate>(candidates.subList(0, ranked));
      sliced.addAll(candidates.subList(total, candidates.size()));
      return new Guide(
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
          List.copyOf(sliced),
          krakenScore,
          krakenRuleVersion,
          cooldownGemsIncluded,
          krakenSortUnavailableReason,
          supportOrderAvailable,
          krakenScoreRole);
    }

    /** supportOrderAvailable 없이(시험 등). */
    public Guide(
        String characterName,
        String serverName,
        String className,
        BigDecimal combatPower,
        String ruleVersion,
        String simulatorRuleVersion,
        Instant fetchedAt,
        Instant pricesAt,
        String sort,
        int limit,
        int total,
        List<Candidate> candidates,
        BigDecimal krakenScore,
        String krakenRuleVersion,
        boolean cooldownGemsIncluded,
        String krakenSortUnavailableReason) {
      this(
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
          false,
          null);
    }
  }

  /** 크라켄 점수에 쓴 점수식(DEALER·SUPPORT). 점수를 낼 수 없으면 null. */
  static String krakenScoreRole(SpecUpKrakenScore.Context context) {
    if (context == null || !context.available()) return null;
    return context.support() ? "SUPPORT" : "DEALER";
  }

  boolean enabled() {
    return enabled;
  }

  /**
   * 단계 비용에 쓰는 규칙 버전(스펙업·재련·성장 비용·완갑·상급 재련). 목표 경로·추천 순서 캐시 키에 넣어 규칙이 바뀌면 이전 규칙으로 만든 값을 다시 주지 않는다(코드
   * 리뷰 11-01 P3). 상급 재련은 켜져 있으면 그 규칙 버전, 꺼져 있으면 adv-off(#1081 코덱스 P3 — 빠져 있어 규칙이 바뀐 배포 뒤 10분 동안 옛
   * 경로를 줄 수 있었고, 스위치를 바꿔도 캐시가 옛 비용을 주지 않게).
   */
  String costRuleVersions(SpecUpSwitches sw) {
    return String.join(
        "+",
        RULE_VERSION,
        plans.rules().ruleVersion(),
        plans.growthCosts().ruleVersion(),
        vambrace == null ? "-" : vambrace.ruleVersion(),
        sw.advancedRefineCost() && advancedRules != null ? advancedRules.ruleVersion() : "adv-off");
  }

  private com.loakraken.character.application.CombatPowerGuard guard;

  /** 2부 대비 막기(계약 2026-11-28). 손으로 만든 시험 객체에는 없다(막지 않음). */
  @org.springframework.beans.factory.annotation.Autowired
  void guard(com.loakraken.character.application.CombatPowerGuard guard) {
    this.guard = guard;
  }

  /** 아바타 등급 줄 비용(PM 총괄 12-04). 없으면(시험 객체) 아바타 줄은 비용 미확정 그대로. 저장소만 읽는다(공식 호출 0). */
  private com.loakraken.market.application.AvatarPriceService avatarPrices;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void avatarPrices(com.loakraken.market.application.AvatarPriceService prices) {
    this.avatarPrices = prices;
  }

  /** 코어 줄 비용(PM 총괄 12-01). 없으면(시험 객체) 코어 줄은 비용 미확정 그대로. */
  private CorePointPricing corePointPricing;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void corePointPricing(CorePointPricing pricing) {
    this.corePointPricing = pricing;
  }

  public Guide guide(String characterName, Sort sort, int limit) {
    return guide(characterName, sort, limit, null);
  }

  /** includeCooldownGems가 null이면 KRAKEN은 작열(쿨) 보석 후보를 빼고, 그 밖 정렬은 넣는다(비교 기준 B 기본 조건, 기존 동작 유지). */
  public Guide guide(String characterName, Sort sort, int limit, Boolean includeCooldownGems) {
    return guide(characterName, sort, limit, includeCooldownGems, Set.of());
  }

  /** free: 0골드로 셀 재련 재료 묶음(#1157). 비면 지금과 같다. */
  public Guide guide(
      String characterName,
      Sort sort,
      int limit,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    if (!enabled) throw new BusinessException(SpecUpErrorCode.SPEC_UP_DISABLED);
    countFree(meters, "list", free);
    return guide(simulator.snapshot(characterName), sort, limit, includeCooldownGems, false, free);
  }

  /**
   * freeCurrencies를 쓴 요청 수(#1157). 태그는 endpoint 하나(list·detail·path·goal, 고정 4개) — 묶음 조합은 태그로 두지
   * 않는다(최대 256가지). 목록 캐시가 조합으로 나뉘는지는 loakraken.spec_up.guide{outcome}의 cache_hit 비율로 본다.
   */
  static void countFree(
      io.micrometer.core.instrument.MeterRegistry meters,
      String endpoint,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    if (meters == null || free == null || free.isEmpty()) return;
    meters.counter("loakraken.spec_up.free_currencies", "endpoint", endpoint).increment();
  }

  /**
   * 재료 1개 값 표에서 free 묶음을 0으로 덮는다(#1157). 비었거나 시세 캐시가 없으면 그대로(파라미터가 없으면 지금과 같은 값). 재련·상급 재련·팔 보호구
   * 비용이 모두 이 표를 쓴다.
   */
  public static java.util.Optional<RefiningMaterialPriceService.Prices> withFree(
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    if (free == null || free.isEmpty() || prices.isEmpty()) return prices;
    var p = prices.get();
    return java.util.Optional.of(
        new RefiningMaterialPriceService.Prices(
            p.observedAt(), com.loakraken.specup.domain.FreeCurrency.apply(p.unitPrices(), free)));
  }

  /** 이미 읽은 캐릭터 캐시로 목록을 만든다(줄 상세 #544가 같은 세팅으로 후보를 다시 찾을 때). */
  Guide guide(CharacterResult snapshot, Sort sort, int limit) {
    return guide(snapshot, sort, limit, null);
  }

  Guide guide(CharacterResult snapshot, Sort requested, int limit, Boolean includeCooldownGems) {
    return guide(snapshot, requested, limit, includeCooldownGems, false);
  }

  /**
   * allRefineStages=false(목록)면 재련 +2 단계 이상 줄은 순위에 들 때만 낸다. 순위 밖 줄(전투력 계산식 확인 중 등)은 limit 밖에 모두 붙어
   * 단계 수만큼 목록·응답이 늘고, Δ가 없어 +1 줄 하나와 알려 주는 것이 같다(#585). 줄 상세는 어느 정렬 목록의 id든 찾도록 모든 단계를 본다.
   */
  Guide guide(
      CharacterResult snapshot,
      Sort requested,
      int limit,
      Boolean includeCooldownGems,
      boolean allRefineStages) {
    return guide(snapshot, requested, limit, includeCooldownGems, allRefineStages, Set.of());
  }

  Guide guide(
      CharacterResult snapshot,
      Sort requested,
      int limit,
      Boolean includeCooldownGems,
      boolean allRefineStages,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    return guide(
        snapshot, requested, limit, includeCooldownGems, allRefineStages, free, marketReads());
  }

  /** 요청 하나의 시세 읽기(PM 총괄 12-07 S9a). 만들 때는 읽지 않는다. 요청(또는 줄 상세의 다시 만들기)마다 새로 만든다. */
  SpecUpMarketReads marketReads() {
    return new SpecUpMarketReads(auctions, materials, books, corePointPricing);
  }

  /**
   * {@link #marketReads()}와 같고, 시세 스냅숏은 요청이 이미 받은 묶음 batch에서 읽는다(경로·목표가 재료·각인서와 같은 묶음을 씀, [B2]).
   */
  SpecUpMarketReads marketReads(com.loakraken.market.application.MarketSnapshotSource batch) {
    return new SpecUpMarketReads(auctions, materials, books, corePointPricing, batch);
  }

  /** reads: 이 요청의 시세 읽기(줄 상세는 내역을 만들 때도 같은 것을 쓴다). */
  Guide guide(
      CharacterResult snapshot,
      Sort requested,
      int limit,
      Boolean includeCooldownGems,
      boolean allRefineStages,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      SpecUpMarketReads reads) {
    return guide(
        snapshot, requested, limit, includeCooldownGems, allRefineStages, free, reads, null);
  }

  /**
   * only: 줄 상세가 찾는 줄 id(PM 총괄 12-07 S11). 있으면 줄 상세 길(allRefineStages)에서 그 id 줄만 계산해 담는다. 목록 길은 늘
   * null이다.
   */
  Guide guide(
      CharacterResult snapshot,
      Sort requested,
      int limit,
      Boolean includeCooldownGems,
      boolean allRefineStages,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      SpecUpMarketReads reads,
      String only) {
    if (only != null && !allRefineStages)
      throw new IllegalArgumentException("only is for the row detail path");
    var profile = snapshot.details().profile();
    var loadout = snapshot.details().loadout();
    // 스펙업 스위치는 시작할 때 읽은 한 벌이다(PM 총괄 12-07 S12). 이 요청의 막기·만들기·캐시 키가 같은 값을 쓴다.
    var sw = switches();
    // 2부 대비 막기(계약 2026-11-28, 계산 검증 P2·PM 총괄 02:58): 후보를 만들기 전에 본다. 막으면 후보 0개(오늘 표에서 나온 보석·재련 목표·%도
    // 내지 않음)와 맨 위 이유(krakenSortUnavailableReason)만. 줄 상세는 후보가 없어 SPEC_UP_CANDIDATE_NOT_FOUND다. 요청마다
    // 한 번 센다.
    if (guard != null && guard.blocks(snapshot, sw.guard()))
      return blockedGuide(snapshot, requested, limit, includeCooldownGems);
    // 보안 v0.3.16 리드(목록 만들기가 요청 스레드에서 자리·캐시 없이 돔): 목록은 같은 입력이면 60초 캐시(limit과 무관하게 전체를 두고 자름),
    // 새로 만들 때는 계산 자리(인스턴스 처리기 수의 절반, 주소당 하나). 줄 상세는 가격 일치 확인 때문에 캐시하지 않고 자리만 쓴다.
    long deadline = System.nanoTime() + GUIDE_SEAT_WAIT.toNanos();
    var role = guideRole(snapshot);
    if (allRefineStages)
      return seated(
          deadline,
          GUIDE_VIEW_ROW,
          role,
          () ->
              build(
                  snapshot,
                  requested,
                  limit,
                  includeCooldownGems,
                  true,
                  new MarketAuctionService.PolishFill(false),
                  free,
                  reads.gems(),
                  reads.books(),
                  reads,
                  sw,
                  only));
    // 캐시 키 = 만들기 전 입력 지문(SHA-256). 연마 칸은 만들 때 무엇을 읽을지 미리 모르므로, 캐시에 읽은 칸을 같이 두고 꺼낼 때 그 칸이
    // 그대로인지 다시 본다(코드 리뷰 #1146 P1-1).
    // 보석 칸은 한 번 읽어 키와 만들기가 같이 쓴다 — 캐시한 목록이 그 키의 시세로 만든 것이 된다(만들기가 따로 읽으면 시세가 A → B → A로
    // 바뀔 때 B로 만든 목록이 A 키에 남았다, PM 총괄 12-07). 만든 뒤 지문은 아래에서 새로 읽는다.
    // 각인서 시세도 같다: 스냅숏 하나를 키와 만들기가 같이 쓴다. 키의 관측 시각과 만들기의 값이 같은 스캔에서 온다(코드 리뷰 #1379 P3-1, PM 총괄
    // 12-07).
    // 재련 재료·아크 그리드 젬 시세는 이 요청의 시세 읽기로 키와 만들기가 같이 쓴다(PM 총괄 12-07 S9a). 읽다 실패하면 지금처럼 따로 읽는다.
    var gems = reads.gems();
    var bookPrices = reads.books();
    var before =
        guideSignature(snapshot, requested, includeCooldownGems, free, gems, bookPrices, reads, sw);
    var key = sha256(before);
    java.util.function.Predicate<List<MarketAuctionService.PolishRead>> unchanged =
        polishReads -> polishUnchanged(polishReads, reads);
    var cached = guideCache.find(key, unchanged);
    if (cached != null) {
      guideOutcome("cache_hit");
      return cached.withLimit(limit);
    }
    var full =
        guideFlight(
            key,
            deadline,
            () -> {
              var hit = guideCache.find(key, unchanged);
              if (hit != null) return hit;
              var fill = new MarketAuctionService.PolishFill(polishPriceFill);
              var built =
                  seated(
                      deadline,
                      GUIDE_VIEW_LIST,
                      role,
                      () ->
                          build(
                              snapshot,
                              requested,
                              Integer.MAX_VALUE,
                              includeCooldownGems,
                              false,
                              fill,
                              free,
                              gems,
                              bookPrices,
                              reads,
                              sw,
                              null));
              guideOutcome("computed");
              // 만드는 동안 입력(시세 칸·스위치)이 바뀌었으면 캐시하지 않는다 — 옛 입력으로 만든 숫자를 새 입력의 키로 두지 않게(P1-2). 만드는 동안
              // 채운 연마 칸은 읽은 기록에 있어 다음 요청이 그대로 쓴다.
              // 시세를 아직 받지 못한 줄(비용 PENDING — 보석·재련 재료·각인서·연마, 어디서 왔든)이 있는 목록도 두지 않는다. 캐시에서 꺼내면
              // 채우기가 다시 돌지 않고, 만드는 동안 한 번 비었던 재료 칸이 멀쩡한 키에 60초 남을 수 있어서다(계산 검증·코드 리뷰 #1146, PM 총괄
              // 22:40). 다음 요청이 새로 만든다.
              // 만든 뒤 지문은 보석 칸과 각인서 시세까지 새로 읽는다(위 gems·bookPrices를 다시 쓰지 않음). 만드는 동안 바뀐 입력을 보는 유일한
              // 확인이다(PM 총괄 12-07).
              // 이 요청의 코어 시세 읽기가 실패했으면(코어 비용이 미확정으로 나왔을 수 있음) 두지 않는다. 만든 뒤 지문도 읽지 않는다(코드 리뷰 #1403
              // P3-1·P2).
              // 단, 각인서 시세 스캔을 읽었고(관측 시각 있음, 실패 아님) 그 스캔에 매물이 없어 PENDING인 각인서 줄은 시세를 기다리는 줄이 아니라
              // 이 스캔의 답이다. 다시 만들어도 다음 스캔 전까지 같은 줄이 나오고(각인서는 요청 중 채우기가 없음), 다음 스캔은 관측 시각이 키에
              // 있어 새 키가 된다. 그래서 이 줄만 있는 목록은 둔다(#1385).
              // 각인서 스냅숏이 스캔이나 아이콘을 읽다 실패했으면 어느 목록이든 두지 않는다(아이콘 없이 만든 목록이 남지 않게, 코드 리뷰 #1449 P3).
              if (!pricePending(built, booksScanned(bookPrices))
                  && !bookPrices.failed()
                  && !reads.failed()
                  && before.equals(
                      guideSignatureAfter(
                          snapshot, requested, includeCooldownGems, free, reads.fresh())))
                guideCache.save(key, built, fill.reads());
              else guideOutcome("not_cached");
              return built;
            });
    return full.withLimit(limit);
  }

  /**
   * 비용이 PENDING(시세를 아직 받지 못함)인 줄이 하나라도 있는가. booksScanned면 각인서 시세 스캔에 매물이 없어 생긴 각인서 PENDING 줄({@link
   * SpecUpCost#BOOK_PRICE_PENDING})은 세지 않는다(#1385). 다른 PENDING(보석·재련 재료·연마·코어)은 그대로 센다.
   */
  static boolean pricePending(Guide guide, boolean booksScanned) {
    for (var candidate : guide.candidates()) {
      var cost = candidate.cost();
      if (cost == null || !"PENDING".equals(cost.status())) continue;
      if (booksScanned && SpecUpCost.BOOK_PRICE_PENDING.equals(cost)) continue;
      return true;
    }
    return false;
  }

  /** 이 요청의 각인서 시세 스냅숏이 실제 스캔을 읽었는가(관측 시각 있음, 스캔·아이콘 읽기 실패 없음, 공식 호출 없음). */
  static boolean booksScanned(RelicBookPriceService.Snapshot books) {
    return books != null && !books.failed() && books.observedAt().isPresent();
  }

  /** 캐시한 목록이 읽었던 연마 칸이 지금도 같은가(캐시만 봄, 채우지 않음, 공식 호출 없음). */
  private boolean polishUnchanged(
      List<MarketAuctionService.PolishRead> reads, SpecUpMarketReads market) {
    if (reads.isEmpty()) return true;
    // 칸들을 MGET 한 번으로 본다(PM 총괄 12-07 S9b). 저장소 오류면 칸마다 지금처럼 본다. 이 요청에서 경매장 칸 저장소가 이미 실패했으면 MGET을
    // 하지 않고, MGET이 실패하면 표시한다(요청 하나의 실패 명령이 develop보다 하나까지 더, 코드 리뷰·PM 총괄 #1405 P3).
    List<MarketAuctionService.PolishPrice> now = null;
    if (!market.auctionFailed()) {
      var batch = auctions.cachedPolishPricesUnlessError(reads);
      if (batch != null && batch.isPresent()) now = batch.get();
      else if (batch != null) market.auctionFailedNow();
    }
    for (int i = 0; i < reads.size(); i++) {
      var read = reads.get(i);
      var price =
          now != null && i < now.size()
              ? now.get(i)
              : auctions.cachedPolishPrice(read.part(), read.lines());
      if (!samePolish(price, read.price())) return false;
    }
    return true;
  }

  /** 상태·최저가·관측 시각(ms)이 같은가. 저장소를 거친 시각은 ms 아래가 달라질 수 있어 ms로 맞춘다. */
  static boolean samePolish(
      MarketAuctionService.PolishPrice now, MarketAuctionService.PolishPrice then) {
    if (now == null || then == null) return now == then;
    return now.status() == then.status()
        && java.util.Objects.equals(now.minBuyPrice(), then.minBuyPrice())
        && java.util.Objects.equals(
            now.observedAt() == null ? null : now.observedAt().toEpochMilli(),
            then.observedAt() == null ? null : then.observedAt().toEpochMilli());
  }

  static String sha256(String text) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException exception) {
      throw new IllegalStateException(exception);
    }
  }

  /**
   * 목록 만들기(캐시·자리 밖). limit은 순위에 든 후보를 자르는 수(캐시용은 전체). fill은 연마 시세 몫이자 읽은 칸 기록.
   *
   * <p>only(줄 상세의 줄 id, 목록은 null, PM 총괄 12-07 S11): 줄 계획은 지금처럼 모두 만든다 — 상세 응답의 pricesAt(목록 전체에서 가장
   * 이른 시세 관측)과 아바타 시세 원함 기록이 그대로이게. 점수로 줄을 만드는 종류(스톤·아크 그리드 코어·카르마)는 pricesAt을 고치지 않아 그 종류를 물을 때만
   * 만든다. 줄마다 계산(전투력·Δ크라켄 점수·코어 교체)은 그 id 줄만 한다. 줄 값은 다른 줄과 상관없다: 정렬·자르기는 줄 값을 바꾸지 않고, 줄 사이에 나눠 쓰는
   * 것(계산 모델·코어 교체 점수 기억)은 입력만으로 값이 정해지는 기억이다.
   */
  private Guide build(
      CharacterResult snapshot,
      Sort requested,
      int limit,
      Boolean includeCooldownGems,
      boolean allRefineStages,
      MarketAuctionService.PolishFill fill,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      List<MarketAuctionService.GemCell> gemCells,
      RelicBookPriceService.Snapshot bookPrices,
      SpecUpMarketReads reads,
      SpecUpSwitches sw,
      String only) {
    var profile = snapshot.details().profile();
    var loadout = snapshot.details().loadout();
    var prices = new HashMap<String, MarketAuctionService.GemCell>();
    for (var cell : gemCells) prices.put(cell.kind() + ":" + cell.level(), cell);
    var pricesAt = new Instant[1];
    var planned = new ArrayList<Planned>();
    gems(loadout, gemCoefficients, prices, pricesAt, planned);
    quality(loadout, planned);
    // 각인서 시세는 만들기 하나에 한 번 읽는다(#1369의 요청 스냅숏, 목표 경로와 같음). 서비스의 price·icon을 줄마다 부르면 부를 때마다 스캔을
    // 저장소에서 다시 읽고 다시 풀었다(PM 총괄 12-07). 목록은 캐시 키를 만든 스냅숏을 넘긴다(#1379 P3-1). 만든 뒤 지문은 각인서 관측 시각을
    // 새로 읽는 그대로다.
    engravings(loadout, bookPrices::price, bookPrices::icon, pricesAt, planned);
    var refinePrices = withFree(reads.materials(), free);
    refines(loadout, refinePrices, pricesAt, planned, sw);
    if (sw.armGuard()) armGuard(loadout, refinePrices, pricesAt, planned);
    if (sw.avatarGrade()) avatarGrades(snapshot, planned);
    var krakenContext = kraken.context(snapshot, sw.guard());
    // 줄 상세(allRefineStages)는 목록이 이미 채운 연마 시세 칸만 쓴다 — 다시 만들기(최대 두 번)마다 채우기 몫을 새로 쓰지 않게(코드 리뷰 10-25).
    var coreSwaps = new HashMap<String, CorePointPricing.Swap>();
    var coreSwapScores = new HashMap<String, Double>();
    // 스톤 줄의 Δ크라켄 점수(반올림 전)는 배치를 고를 때 이미 쟀다. 줄 id → 그 값을 두고 아래에서 다시 재지 않는다(같은 문맥·같은 레벨의 순수 계산이라
    // 값은 같다, 정리 PR 12-07).
    var stoneScores = new HashMap<String, Double>();
    others(
        snapshot,
        planned,
        krakenContext,
        pricesAt,
        fill,
        coreSwaps,
        coreSwapScores,
        stoneScores,
        reads,
        sw,
        only == null ? null : only.split(":", 2)[0]);
    // 없어지는 시스템의 단계 종류(spec-up.removed-kinds)는 목록에서 뺀다. 비면 그대로.
    var removed = sw.removed();
    if (!removed.isEmpty())
      planned.removeIf(
          plan ->
              removed.removes(
                  SpecUpRemovedKinds.kindOf(
                      plan.kind(), plan.change() == null ? null : plan.change().kind().name())));

    // 점수를 낼 수 없으면 KRAKEN도 효율 순으로 되돌리고 그 이유를 응답에 둔다.
    var sort = requested == Sort.KRAKEN && !krakenContext.available() ? Sort.EFFICIENCY : requested;
    boolean cooldownGemsIncluded =
        includeCooldownGems != null ? includeCooldownGems : requested != Sort.KRAKEN;
    var ok = new ArrayList<Candidate>();
    var unrankedOk = new ArrayList<Candidate>();
    var unsupported = new ArrayList<Candidate>();
    // 딜러가 아니면 모든 후보를 역할 이유로 UNSUPPORTED(PM-백엔드 P0 10-11 20:23).
    var roleReason = CombatPowerSimulationService.roleReason(snapshot);
    // 점수 입력 줄(연마 교체·스톤)의 계산 모델(보석·재련·팔찌)은 같은 캐시라 요청마다 한 번만 만든다(코드 리뷰 #945 P3: 줄마다 다시 만들었다).
    var models = new Models(snapshot);
    for (var plan : planned) {
      // 줄 상세(S11): 찾는 id가 아닌 줄은 계산하지 않고 담지 않는다. 같은 id 줄이 여럿이면 모두 남아 지금과 같은 정렬로 첫 줄을 고른다.
      if (only != null && !only.equals(plan.id())) continue;
      if (!cooldownGemsIncluded && "COOLDOWN".equals(plan.gemType())) continue;
      // 99·109·1010돌은 EFFICIENCY·KRAKEN 정렬 목록에만(PM 총괄 11-19).
      // DELTA는 비용을 보지 않아 맨 위에 오고, 추천 순서 DELTA와도 맞춘다.
      // 줄 상세는 어느 정렬 목록의 id든 찾는다.
      if (sort == Sort.DELTA && !allRefineStages && SpecUpScoreCandidates.extremeStone(plan.id()))
        continue;
      // 코어 젬 교체 줄(PM 총괄 12-01 계획 (a) 1단계): 전투력은 그 교체의 기대 변화(바꾸는 젬의 옵션이 빠지는 것까지)라 효율 순위에 든다.
      // Δ크라켄 점수는 단계 2라 비우고 이유를 준다.
      // 서포터 코어 줄도 교체 가정이 있으면 그 기대 Δ점수·비용을 쓴다(전투력은 역할 이유로 UNSUPPORTED 그대로, PM 총괄·계산 검증 12-04).
      var swap = coreSwaps.get(plan.id());
      var candidate =
          roleReason != null
              ? plan.candidate(
                  "UNSUPPORTED",
                  null,
                  null,
                  null,
                  null,
                  CombatPowerReasons.classify(roleReason),
                  null)
              : swap != null
                  ? coreSwapCandidate(snapshot, models, plan, swap)
                  : evaluate(snapshot, models, plan, sw);
      // 코어 젬 교체 줄의 Δ크라켄 점수는 교체 끝 분포의 기대값(같은 목록 만들기 안에서 같은 끝은 한 번만 잼, 계획 (a) 2단계).
      var raw =
          swap == null
              ? krakenDelta(krakenContext, loadout, plan, stoneScores)
              : kraken.coreSwapDelta(
                  krakenContext,
                  loadout,
                  plan.change().slotIndex(),
                  plan.change().grade(),
                  swap.outcomes(),
                  coreSwapScores);
      candidate =
          candidate.withKraken(
              raw == null ? null : SpecUpKrakenScore.round2(raw), raw, plan.cost());
      if (swap != null) {
        candidate =
            candidate.withCoreGemSwap(CoreGemSwap.of(swap.gemIndex(), swap.type(), swap.grade()));
        if (raw == null && krakenContext.available())
          candidate =
              candidate.withKrakenReason(
                  Candidate.CORE_GEM_SWAP_KRAKEN, Candidate.CORE_GEM_SWAP_KRAKEN_TEXT);
      }
      // 아바타 줄의 Δ크라켄 점수를 잴 수 없으면(두 읽기가 다름) 이유를 준다(PM 총괄·계산 검증 12-04).
      if (raw == null && krakenContext.available() && Kind.AVATAR_GRADE.name().equals(plan.kind()))
        candidate =
            candidate.withKrakenReason(Candidate.AVATAR_KRAKEN, Candidate.AVATAR_KRAKEN_TEXT);
      // 점수를 낼 수 있는 캐릭터의 빈 보석 칸 줄은 점수를 매기지 않은 이유를 준다(PM 총괄 11-21 (a)).
      if (raw == null && krakenContext.available() && Boolean.TRUE.equals(plan.emptySlot()))
        candidate =
            candidate.withKrakenReason(Candidate.EMPTY_GEM_SLOT, Candidate.EMPTY_GEM_SLOT_TEXT);
      // KRAKEN은 Δ크라켄 점수가 있으면 전투력 계산과 상관없이 순위에 넣는다.
      boolean ranked =
          "OK".equals(candidate.status())
              || (sort == Sort.KRAKEN && candidate.deltaKrakenScore() != null);
      if (!ranked && !allRefineStages && sort != Sort.KRAKEN && laterRefineStage(plan)) continue;
      // F1(PM 총괄 12-02): 정렬 키가 없는 줄(비용 모름 등)은 순위 끝에서 limit에 잘렸다. limit 밖 꼬리에 늘 붙인다.
      if (ranked && !hasRankKey(sort, candidate)) {
        unrankedOk.add(candidate);
        continue;
      }
      (ranked ? ok : unsupported).add(candidate);
    }
    ok.sort(order(sort));
    int total = ok.size();
    var result = new ArrayList<Candidate>(ok.subList(0, Math.min(limit, ok.size())));
    // 꼬리는 같은 정렬 순서다. 키가 있는 줄은 정렬에서 늘 앞이라, limit이 줄 수 이상이면 목록은 꼬리 전과 줄마다 같다(PM 총괄 12-02).
    unrankedOk.sort(order(sort));
    result.addAll(unrankedOk);
    result.addAll(unsupported);
    return new Guide(
        profile.characterName(),
        profile.serverName(),
        profile.className(),
        profile.combatPower() == null
            ? null
            : profile.combatPower().setScale(2, RoundingMode.HALF_UP),
        RULE_VERSION,
        simulator.ruleVersion(),
        snapshot.fetchedAt(),
        pricesAt[0],
        sort.name(),
        limit,
        total,
        List.copyOf(result),
        krakenContext.shown(),
        krakenContext.available() ? SpecUpKrakenScore.RULE_VERSION : null,
        cooldownGemsIncluded,
        krakenContext.unavailable(),
        // 추천 순서 sort=KRAKEN을 이 캐릭터에 쓸 수 있는지(스위치 + 점수 문맥, 프론트·PM 11-15: 웹은 이 값으로 버튼을 보인다).
        sw.supportOrder() && krakenContext.available(),
        krakenScoreRole(krakenContext));
  }

  /**
   * 막은 목록: 후보 0개, total 0, 점수 null, krakenSortUnavailableReason = GAME_UPDATE_UNSUPPORTED(정렬과 상관없이
   * 맨 위 이유). sort는 KRAKEN을 요청해도 EFFICIENCY(쓸 수 있을 때만 KRAKEN을 돌려주는 규칙). 공식 전투력은 공식 값이라 그대로 둔다.
   */
  /** 목록 캐시 수명. 시세 칸이 요청 중에 채워질 수 있어(연마 시세 채우기) 짧게 둔다 — 같은 요청을 되풀이해도 계산은 60초에 한 번. */
  static final java.time.Duration GUIDE_CACHE_TTL = java.time.Duration.ofSeconds(60);

  static final int GUIDE_CACHE_MAX = 256;

  /** loakraken.spec_up.guide_build의 view 태그(고정 값 둘): 목록 만들기와 줄 상세(allRefineStages) 만들기. */
  static final String GUIDE_VIEW_LIST = "list";

  static final String GUIDE_VIEW_ROW = "row";

  /**
   * loakraken.spec_up.guide_build의 role 태그(고정 값 둘): 서포터 판정이면 support, 아니면(딜러·판정 못 함) dealer. 서포터 줄의
   * 만든 시간 p95를 따로 보려고 둔다(PM 총괄 12-05). 직업·캐릭터는 태그에 넣지 않는다.
   */
  static final String GUIDE_ROLE_DEALER = "dealer";

  static final String GUIDE_ROLE_SUPPORT = "support";

  static String guideRole(CharacterResult snapshot) {
    var details = snapshot.details();
    var position =
        com.loakraken.character.domain.CharacterPosition.judge(
            details.profile().className(), details.loadout().arkPassive());
    return position.role() == com.loakraken.character.domain.CharacterPosition.Role.SUPPORT
        ? GUIDE_ROLE_SUPPORT
        : GUIDE_ROLE_DEALER;
  }

  /** 새로 만드는 목록·줄 상세 동시 수(인스턴스) 기본: 처리기 수의 절반, 최소 1(운영 2개 → 1, 나머지 하나는 다른 요청 몫). */
  static int defaultGuideConcurrency() {
    return Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
  }

  /** 자리를 기다리는 최대 시간(주소 자리와 인스턴스 자리 합). 공유 주소(PC방·통신사)는 같은 주소의 다른 사람이 흔해 바로 거절하지 않는다. */
  static final java.time.Duration GUIDE_SEAT_WAIT = java.time.Duration.ofMillis(800);

  static final java.time.Duration GUIDE_RETRY_AFTER = java.time.Duration.ofSeconds(1);

  private java.util.concurrent.Semaphore guideSeats =
      new java.util.concurrent.Semaphore(defaultGuideConcurrency());

  /** spec-up.list.max-concurrent(SPEC_UP_LIST_MAX_CONCURRENT): 0이면 처리기 수의 절반(최소 1). */
  @org.springframework.beans.factory.annotation.Autowired
  void guideConcurrency(
      @org.springframework.beans.factory.annotation.Value("${spec-up.list.max-concurrent:0}")
          int configured) {
    if (configured < 0) throw new IllegalArgumentException("spec-up.list.max-concurrent는 0 이상");
    guideSeats =
        new java.util.concurrent.Semaphore(
            configured == 0 ? defaultGuideConcurrency() : configured);
  }

  int guideConcurrency() {
    return guideSeats.availablePermits();
  }

  private final java.util.Set<String> guideSeatHolders =
      java.util.concurrent.ConcurrentHashMap.newKeySet();
  private final java.util.concurrent.ConcurrentHashMap<
          String, java.util.concurrent.CompletableFuture<Guide>>
      guideFlights = new java.util.concurrent.ConcurrentHashMap<>();
  private final GuideCache guideCache = new GuideCache(GUIDE_CACHE_MAX, GUIDE_CACHE_TTL);

  /** 최근 목록(전체, limit 전). 크기·수명 상한이 있는 접근 순서 LRU. */
  static final class GuideCache {
    private record Entry(
        Guide guide, List<MarketAuctionService.PolishRead> reads, long expiresAtNanos) {}

    private final int max;
    private final long ttlNanos;
    private final java.util.LinkedHashMap<String, Entry> entries;

    GuideCache(int max, java.time.Duration ttl) {
      this.max = max;
      this.ttlNanos = ttl.toNanos();
      this.entries = new java.util.LinkedHashMap<>(16, 0.75f, true);
    }

    /** 수명이 남았고 읽었던 연마 칸이 그대로면 목록, 아니면 지우고 null. 연마 칸 확인은 잠금 밖에서(캐시 읽기라도 Valkey일 수 있다). */
    Guide find(
        String key, java.util.function.Predicate<List<MarketAuctionService.PolishRead>> fresh) {
      Entry entry;
      synchronized (this) {
        entry = entries.get(key);
        if (entry == null) return null;
        if (System.nanoTime() - entry.expiresAtNanos() > 0) {
          entries.remove(key, entry);
          return null;
        }
      }
      if (fresh.test(entry.reads())) return entry.guide();
      synchronized (this) {
        entries.remove(key, entry);
      }
      return null;
    }

    synchronized void save(String key, Guide guide, List<MarketAuctionService.PolishRead> reads) {
      entries.put(key, new Entry(guide, List.copyOf(reads), System.nanoTime() + ttlNanos));
      while (entries.size() > max) entries.remove(entries.keySet().iterator().next());
    }

    synchronized int size() {
      return entries.size();
    }
  }

  /**
   * 목록 입력 지문(캐시 키는 이 글의 SHA-256): 캐릭터 캐시(수집 시각) · 정렬 · 쿨 보석 포함 · 시세 칸(보석 칸 전체 — 관측 시각·최저가, 재련
   * 재료·각인서 관측 시각) · 스위치 · 규칙 버전. limit은 넣지 않는다(전체를 두고 자름). 연마 칸은 여기 없고 캐시 항목의 읽은 기록으로 따로 확인한다.
   */
  String guideSignature(CharacterResult snapshot, Sort requested, Boolean includeCooldownGems) {
    return guideSignature(snapshot, requested, includeCooldownGems, Set.of());
  }

  /** free(0골드 재료 묶음, #1157)는 있을 때만 끝에 붙는다 — 없으면 지금과 같은 지문. 묶음 8개라 캐릭터당 최대 256가지(목록 캐시 LRU가 묶음). */
  String guideSignature(
      CharacterResult snapshot,
      Sort requested,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    return guideSignatureAfter(snapshot, requested, includeCooldownGems, free, marketReads());
  }

  /**
   * 만든 뒤 지문. 시세를 새로 읽는다: 만드는 동안 바뀐 입력을 보는 확인이다. 스위치는 시작할 때 읽은 한 벌이라 만드는 동안 바뀌지 않는다(S12). 요청의 시세 읽기를
   * 다시 쓰지 않고 같은 요청의 새 한 벌로 읽는다(PM 총괄 12-07 S9a, 이미 실패한 저장소는 확인 읽기 없이 지금 길로, #1403 P2).
   */
  private String guideSignatureAfter(
      CharacterResult snapshot,
      Sort requested,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      SpecUpMarketReads fresh) {
    return guideSignature(
        snapshot,
        requested,
        includeCooldownGems,
        free,
        fresh.gems(),
        fresh.books(),
        fresh,
        switches());
  }

  /**
   * gemCells·bookPrices·reads·sw: 이 지문에 넣을 보석 칸, 각인서 시세, 그 밖 시세(재련 재료·아크 그리드 젬), 스위치(만들기 전 키는 만들기와
   * 같은 읽기를 넘긴다).
   */
  private String guideSignature(
      CharacterResult snapshot,
      Sort requested,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      List<MarketAuctionService.GemCell> gemCells,
      RelicBookPriceService.Snapshot bookPrices,
      SpecUpMarketReads reads,
      SpecUpSwitches sw) {
    var profile = snapshot.details().profile();
    var gems = new StringBuilder();
    for (var cell : gemCells)
      gems.append(cell.kind())
          .append(cell.level())
          .append('@')
          .append(cell.cell() == null ? "-" : String.valueOf(cell.cell().observedAt()))
          // 최저가도 넣는다 — 같은 관측 시각에 값만 바뀌는 경우(PM 총괄 22:40, 싸다).
          .append('=')
          .append(cell.cell() == null ? "-" : String.valueOf(cell.cell().minBuyPrice()))
          .append(cell.stale() ? 's' : '-')
          .append(';');
    return String.join(
            ":",
            profile.serverName(),
            profile.characterName(),
            String.valueOf(snapshot.fetchedAt() == null ? 0 : snapshot.fetchedAt().toEpochMilli()),
            requested.name(),
            String.valueOf(includeCooldownGems),
            gems.toString(),
            String.valueOf(reads.materials().map(p -> p.observedAt().toEpochMilli()).orElse(0L)),
            String.valueOf(bookPrices.observedAt().map(Instant::toEpochMilli).orElse(0L)),
            RULE_VERSION,
            simulator.ruleVersion(),
            costRuleVersions(sw),
            SpecUpKrakenScore.RULE_VERSION,
            (sw.armGuard() ? "ag" : "-")
                + (sw.polishCp() ? "pc" : "-")
                + (sw.stoneCp() ? "sc" : "-")
                + (sw.karmaCp() ? "kc" : "-")
                + (sw.polishPath() ? "pp" : "-")
                + (sw.supportOrder() ? "so" : "-")
                + (simulator.armorGateEnabled() ? "acg" : "-")
                + (polishPriceFill ? "pf" : "-")
                + (sw.avatarGrade()
                    ? "av"
                        + (avatarPrices == null
                            ? ""
                            : "[" + avatarPrices.signature(profile.className()) + "]")
                    : "-"))
        + sw.removed().signature()
        + (corePointPricing == null ? "" : corePointPricing.signature(reads.gemPrices()))
        + (free == null || free.isEmpty()
            ? ""
            : ":fc" + com.loakraken.specup.domain.FreeCurrency.canonical(free));
  }

  /**
   * 같은 키를 이미 만드는 중이면 그 결과를 같은 기한(deadline)까지만 기다린다. 넘기거나 끊기면 busy로 429 — 따라온 요청이 만든 요청보다 오래 붙잡히지
   * 않게(코드 리뷰 #1146 P2).
   */
  private Guide guideFlight(String key, long deadline, java.util.function.Supplier<Guide> loader) {
    var future = new java.util.concurrent.CompletableFuture<Guide>();
    var existing = guideFlights.putIfAbsent(key, future);
    if (existing != null) {
      try {
        return existing.get(
            Math.max(0, deadline - System.nanoTime()), java.util.concurrent.TimeUnit.NANOSECONDS);
      } catch (java.util.concurrent.ExecutionException exception) {
        if (exception.getCause() instanceof RuntimeException cause) throw cause;
        if (exception.getCause() instanceof Error cause) throw cause;
        throw new IllegalStateException(exception.getCause());
      } catch (java.util.concurrent.TimeoutException | InterruptedException exception) {
        if (exception instanceof InterruptedException) Thread.currentThread().interrupt();
        guideOutcome("busy");
        throw new com.loakraken.common.api.BusinessException(
            SpecUpErrorCode.SPEC_UP_LIST_BUSY, GUIDE_RETRY_AFTER);
      }
    }
    try {
      var result = loader.get();
      future.complete(result);
      return result;
    } catch (RuntimeException | Error exception) {
      future.completeExceptionally(exception);
      throw exception;
    } finally {
      guideFlights.remove(key, future);
    }
  }

  /**
   * 계산 자리 안에서 만든다. 주소마다 하나, 인스턴스는 spec-up.list.max-concurrent개. 둘을 합쳐 최대 0.8초 기다리고(공유 주소), 그래도 없으면
   * 429 SPEC_UP_LIST_BUSY(Retry-After 1초) — 같은 주소면 client_busy, 인스턴스가 차면 busy. 주소 키가 없으면(내부 호출·같은
   * 호스트 점검) 인스턴스 자리만 센다. 지표 loakraken.spec_up.guide{outcome}와 만든 시간
   * loakraken.spec_up.guide_build{view,role}. view는 고정 값 둘(list·row), role도 고정 값 둘(dealer·support)뿐
   * — 캐릭터·경로는 태그에 넣지 않는다.
   */
  private Guide seated(
      long deadline, String view, String role, java.util.function.Supplier<Guide> build) {
    var holder = com.loakraken.common.lostark.ClientLimiter.currentClient();
    var seat = com.loakraken.common.lostark.ClientLimiter.addressKey(holder);
    if (seat != null)
      while (!guideSeatHolders.add(seat)) {
        if (System.nanoTime() - deadline >= 0 || !pause()) {
          guideOutcome("client_busy");
          throw new com.loakraken.common.api.BusinessException(
              SpecUpErrorCode.SPEC_UP_LIST_BUSY, GUIDE_RETRY_AFTER);
        }
      }
    boolean acquired = false;
    try {
      long remaining = Math.max(0, deadline - System.nanoTime());
      acquired = guideSeats.tryAcquire(remaining, java.util.concurrent.TimeUnit.NANOSECONDS);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
    }
    if (!acquired) {
      if (seat != null) guideSeatHolders.remove(seat);
      guideOutcome("busy");
      throw new com.loakraken.common.api.BusinessException(
          SpecUpErrorCode.SPEC_UP_LIST_BUSY, GUIDE_RETRY_AFTER);
    }
    long started = System.nanoTime();
    try {
      return build.get();
    } finally {
      // p95·p99를 보고 SPEC_UP_LIST_MAX_CONCURRENT를 조절한다(평균이 아니라 분포). 목록(list)과 줄 상세(row)를 따로 본다(보안
      // v0.3.17 리드: 줄 상세는 캐시가 없고 두 번 만들 수 있음, PM 총괄 11-30).
      io.micrometer.core.instrument.Timer.builder("loakraken.spec_up.guide_build")
          .description("스펙업 목록·줄 상세를 새로 만든 시간(캐시 밖, 자리 안)")
          .tag("view", view)
          .tag("role", role)
          .publishPercentileHistogram()
          .register(meters)
          .record(java.time.Duration.ofNanos(System.nanoTime() - started));
      guideSeats.release();
      if (seat != null) guideSeatHolders.remove(seat);
    }
  }

  /** 같은 주소 자리를 다시 볼 때까지 잠깐 쉰다(20 ms). 끊기면 false. */
  private static boolean pause() {
    try {
      Thread.sleep(20);
      return true;
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private void guideOutcome(String outcome) {
    meters.counter("loakraken.spec_up.guide", "outcome", outcome).increment();
  }

  private Guide blockedGuide(
      CharacterResult snapshot, Sort requested, int limit, Boolean includeCooldownGems) {
    var profile = snapshot.details().profile();
    var sort = requested == Sort.KRAKEN ? Sort.EFFICIENCY : requested;
    return new Guide(
        profile.characterName(),
        profile.serverName(),
        profile.className(),
        profile.combatPower() == null
            ? null
            : profile.combatPower().setScale(2, RoundingMode.HALF_UP),
        RULE_VERSION,
        simulator.ruleVersion(),
        snapshot.fetchedAt(),
        null,
        sort.name(),
        limit,
        0,
        List.of(),
        null,
        null,
        includeCooldownGems != null ? includeCooldownGems : requested != Sort.KRAKEN,
        com.loakraken.character.domain.CombatPowerReasons.GAME_UPDATE_UNSUPPORTED.code(),
        false,
        null);
  }

  /**
   * 후보 하나의 Δ크라켄 점수 = (적용 뒤 점수 − 지금 점수)를 소수 둘째 자리로 반올림(비교 기준 B 스펙업 ▲와 같은 정의 — 화면 점수끼리의 차가 아니라 반올림 전
   * 값의 차, 레퍼런스 26줄 대조). 계산 못 하면 null.
   */
  /** 반올림 전 Δ크라켄 점수(응답 값은 round2). */
  private Double krakenDelta(
      SpecUpKrakenScore.Context context,
      CharacterLoadout loadout,
      Planned plan,
      Map<String, Double> stoneScores) {
    if (plan.kraken() instanceof SpecUpKrakenScore.Stone) {
      var known = stoneScores.get(plan.id());
      if (known != null) return known;
    }
    // 완갑은 Δ크라켄 점수도 비운다(핫픽스 v0.3.9.2, PM 총괄 11-09: 비교 기준 대조 전). 방어구 재련은 비교 기준과 같아 그대로 둔다.
    if (plan.change() != null && plan.change().kind() == Kind.ARM_GUARD) return null;
    return plan.kraken() != null
        ? kraken.delta(context, plan.kraken())
        : kraken.delta(context, loadout, plan.change());
  }

  /**
   * 이 정렬에서 순위를 매길 키가 있는가(F1, PM 총괄 12-02). 순위 = 골드당 값이 있는 줄(두 정렬 모두). 키가 있는 줄은 {@link #order}에서 키가
   * 없는 줄보다 늘 앞이다. EFFICIENCY: 1만 골드당 전투력. KRAKEN: 묶음 ①(10만 골드당)만. 묶음 ②(Δ > 0, 골드당 없음)·③은 꼬리에 같은 순서로
   * 붙는다. DELTA: 늘 있음(OK 줄은 Δ가 있다).
   */
  static boolean hasRankKey(Sort sort, Candidate candidate) {
    return switch (sort) {
      case DELTA -> true;
      case EFFICIENCY -> candidate.combatPowerPer10kGold() != null;
      case KRAKEN -> krakenGroup(candidate) == 0;
    };
  }

  /**
   * KRAKEN 정렬 묶음. ① Δ > 0·비용 있음: 10만 골드당 내림차순 ② Δ > 0·10만 골드당 없음(비용 0골드와 비용 모름을 나누지 않음): Δ 내림차순 ③
   * 나머지.
   */
  static int krakenGroup(Candidate candidate) {
    if (candidate.krakenScorePer100kGold() != null) return 0;
    if (candidate.deltaKrakenScore() != null && candidate.deltaKrakenScore().signum() > 0) return 1;
    return 2;
  }

  /** 효율 순: 효율 있음(내림차순) → 비용 모름(Δ 내림차순). Δ 순: Δ 내림차순. 같으면 id 순. */
  static Comparator<Candidate> order(Sort sort) {
    Comparator<Candidate> byDelta =
        Comparator.comparing(
            Candidate::deltaCombatPower, Comparator.nullsLast(Comparator.reverseOrder()));
    Comparator<Candidate> tail = Comparator.comparing(Candidate::id);
    if (sort == Sort.DELTA) return byDelta.thenComparing(tail);
    if (sort == Sort.KRAKEN) {
      // 묶음(krakenGroup) 안에서 ③ 나머지는 Δ 큰 순, 그다음 효율 순. 같으면 id 순(PM 확정 10-18 — 효율 없는 줄은 효율 있는 줄 뒤).
      Comparator<Candidate> group = Comparator.comparingInt(SpecUpService::krakenGroup);
      return group
          .thenComparing(SpecUpService::krakenRank, Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(
              Candidate::deltaKrakenScore, Comparator.nullsLast(Comparator.reverseOrder()))
          .thenComparing(order(Sort.EFFICIENCY));
    }
    // 효율 순은 화면 값(둘째 자리)이 아니라 반올림 전 비율로 가른다(계산 검증 11-01: 둘째 자리에서 같아지면 Δ·id로 갈렸다). 효율이 있는 줄만 같은
    // Δ·비용으로 다시 잰다.
    return Comparator.comparing(
            (Candidate candidate) -> candidate.combatPowerPer10kGold() == null ? 1 : 0)
        .thenComparing(
            SpecUpService::rankEfficiency, Comparator.nullsLast(Comparator.reverseOrder()))
        .thenComparing(byDelta)
        .thenComparing(tail);
  }

  /** KRAKEN ① 묶음 정렬 키: 반올림 전 값(없으면, 예: 이전 캐시 값이면 화면 값). 화면 값이 없으면 null. */
  static Double krakenRank(Candidate candidate) {
    if (candidate.krakenScorePer100kGold() == null) return null;
    return candidate.krakenRank() != null
        ? candidate.krakenRank()
        : candidate.krakenScorePer100kGold().doubleValue();
  }

  static BigDecimal rankEfficiency(Candidate candidate) {
    if (candidate.combatPowerPer10kGold() == null) return null;
    return SpecUpCost.rankEfficiency(
        candidate.deltaCombatPower(), candidate.cost() == null ? null : candidate.cost().amount());
  }

  /** 요청 하나에서 나눠 쓰는 시뮬레이터 계산 모델(처음 쓸 때 만든다). */
  private final class Models {
    private final CharacterResult snapshot;
    private CombatPowerSimulationService.Models value;

    Models(CharacterResult snapshot) {
      this.snapshot = snapshot;
    }

    CombatPowerSimulationService.Models get() {
      if (value == null) value = simulator.models(snapshot);
      return value;
    }
  }

  private Candidate evaluate(
      CharacterResult snapshot, Models models, Planned plan, SpecUpSwitches sw) {
    // 점수 입력에서 만든 줄(연마 교체·스톤)의 전투력: 한 줄이 실패해도 목록 전체가 실패하지 않게 그 줄만 점수만 남긴다(PM 총괄 11-15 14:14, 스위치를
    // 켜기 전 필수).
    if (plan.change() == null && plan.kraken() != null)
      try {
        var scored = scoreRowCombatPower(snapshot, models, plan, sw);
        if (scored != null) return scored;
      } catch (RuntimeException exception) {
        var error = exception.getClass().getSimpleName();
        log.warn(
            "event=spec_up_row_cp_failed id={} kind={} error={}", plan.id(), plan.kind(), error);
        meters
            .counter("loakraken.spec_up.row_cp_failed", "kind", plan.kind(), "error", error)
            .increment();
      }
    if (plan.change() == null)
      return plan.candidate(
          "UNSUPPORTED",
          null,
          null,
          null,
          null,
          plan.kraken() != null
              ? CombatPowerReasons.SCORE_ONLY
              : Kind.ARK_PASSIVE_POINT.name().equals(plan.kind())
                  ? CombatPowerReasons.NO_COST_SOURCE
                  : CombatPowerReasons.MODEL_UNCONFIRMED,
          null);
    // 후보마다 계산 모델을 다시 만들지 않고 요청 하나의 모델을 나눠 쓴다(simulate(snapshot, changes)는 models(snapshot)로 같은 계산).
    return evaluated(plan, simulator.simulate(snapshot, models.get(), List.of(plan.change())));
  }

  /**
   * 코어 젬 교체 줄의 전투력(PM 총괄 12-01 계획 (a) 1단계): 그 코어 줄을 시뮬레이터로 계산할 수 있으면(같은 이유 처리, 지금 전투력) Δ = 지금 모델
   * 전투력 × 교체의 기대 변화율. 변화율은 성공한 끝에 대한 조건부 기대값이라 바꾸는 젬의 옵션이 빠지는 것까지 든다. Δ ≤ 0이면 값은 그대로 보이고 효율은 비워 이득이
   * 있는 줄 위에 오지 않는다.
   */
  private Candidate coreSwapCandidate(
      CharacterResult snapshot, Models models, Planned plan, CorePointPricing.Swap swap) {
    var result = simulator.simulate(snapshot, models.get(), List.of(plan.change()));
    var evaluated = evaluated(plan, result);
    if (!"OK".equals(evaluated.status())
        || result.before() == null
        || result.before().signum() == 0) return evaluated;
    var gain = BigDecimal.valueOf(swap.expectedGainPct());
    var delta =
        result
            .before()
            .multiply(gain)
            .divide(HUNDRED, result.delta().scale(), RoundingMode.HALF_UP);
    var cost = plan.cost();
    var efficiency =
        delta.signum() > 0
            ? SpecUpCost.efficiency(delta, cost == null ? null : cost.amount())
            : null;
    return plan.candidate(
        "OK", delta, gain.setScale(3, RoundingMode.HALF_UP), cost, efficiency, null, null);
  }

  /** 연마 교체·스톤 줄의 전투력(스위치가 켜졌고 계산할 수 있을 때). 그렇지 않으면 null(점수만). */
  private Candidate scoreRowCombatPower(
      CharacterResult snapshot, Models models, Planned plan, SpecUpSwitches sw) {
    if (plan.kraken() instanceof SpecUpKrakenScore.Polish polish
        && polish.index() != null
        && polish.lines() != null
        && sw.polishCp()) {
      var swap =
          simulator.simulatePolishSwap(
              snapshot, models.get(), polish.index(), polish.current(), polish.lines());
      if (swap != null) return evaluated(plan, swap);
      var reject =
          simulator.polishSwapReject(snapshot, polish.index(), polish.current(), polish.lines());
      rowRejected(
          plan, reject == null ? CombatPowerSimulationService.POLISH_REJECT_UNMAPPABLE : reject);
      return null;
    }
    if (plan.kraken() instanceof SpecUpKrakenScore.Stone stone && sw.stoneCp()) {
      var changes = stoneChanges(snapshot.details().loadout(), stone.levels());
      if (changes != null)
        return evaluated(plan, simulator.simulate(snapshot, models.get(), changes));
      rowRejected(plan, CombatPowerSimulationService.POLISH_REJECT_UNMAPPABLE);
      return null;
    }
    // 카르마: 딜러만(서포터 전투력은 비교 기준과 식이 달라 점수만, PM 총괄 11-15).
    if (plan.kraken() instanceof SpecUpKrakenScore.Karma karma
        && sw.karmaCp()
        && CombatPowerSimulationService.roleReason(snapshot) == null) {
      // 점수 입력의 지금 레벨과 툴팁(아크 패시브 설명)의 레벨이 다르면 두 원문 파서가 갈라진 것: 틀린 Δ 대신 점수만.
      var tooltip = CombatPowerRefineModel.observedKarmaLevel(snapshot.details().loadout());
      if (tooltip == null || !(tooltip + "레벨").equals(plan.from())) {
        rowRejected(plan, KARMA_REJECT_LEVEL_MISMATCH);
        return null;
      }
      return evaluated(
          plan,
          simulator.simulate(
              snapshot,
              models.get(),
              List.of(CombatPowerSimulationService.karmaLevelChange(karma.level()))));
    }
    return null;
  }

  /** 카르마 줄: 점수 입력의 지금 레벨과 툴팁 레벨이 다름(지표 error 값, 코드 리뷰 #1004 P3: 연마의 line_mismatch와 나눔). */
  static final String KARMA_REJECT_LEVEL_MISMATCH = "level_mismatch";

  /**
   * 스위치가 켜졌는데 계산하지 못해 점수만 남는 줄(예외 아님): 연마 교체는 점수 입력 줄이 툴팁 줄과 다르면 line_mismatch, 그 밖은 unmappable. 같은
   * row_cp_failed 수에 센다(코드 리뷰 #949 P3, PM 총괄 11-15 14:44 스위치를 켜기 전 필수).
   */
  private void rowRejected(Planned plan, String error) {
    log.warn("event=spec_up_row_cp_failed id={} kind={} error={}", plan.id(), plan.kind(), error);
    meters
        .counter("loakraken.spec_up.row_cp_failed", "kind", plan.kind(), "error", error)
        .increment();
  }

  /** 시뮬레이터 결과 → 후보. 바꾼 줄 가운데 하나라도 계산할 수 없으면 그 이유로 UNSUPPORTED(연마 교체는 줄 여럿, 그 밖은 변경 하나). */
  private Candidate evaluated(Planned plan, CombatPowerSimulationService.Result result) {
    var contribution =
        result.contributions().stream()
            .filter(item -> item.status() != CombatPowerSimulationService.Status.OK)
            .findFirst()
            .orElse(result.contributions().isEmpty() ? null : result.contributions().getFirst());
    if (contribution == null)
      return plan.candidate(
          "UNSUPPORTED", null, null, null, null, CombatPowerReasons.SCORE_ONLY, null);
    if (contribution.status() != CombatPowerSimulationService.Status.OK) {
      var reason = CombatPowerReasons.classify(contribution.basis());
      return plan.candidate(
          "UNSUPPORTED",
          null,
          null,
          null,
          null,
          reason,
          reason.text().equals(contribution.basis()) ? null : contribution.basis());
    }
    var delta = result.delta();
    var percent =
        result.before() == null || result.before().signum() == 0
            ? null
            : delta.multiply(HUNDRED).divide(result.before(), 3, RoundingMode.HALF_UP);
    // 비용 근거가 없는 후보도 500이 아니라 비용·효율 없이 낸다(P0 10-12: 재련이 OK가 된 뒤 비용 null로 NPE).
    var cost = plan.cost();
    return plan.candidate(
        "OK",
        delta,
        percent,
        cost,
        SpecUpCost.efficiency(delta, cost == null ? null : cost.amount()),
        null,
        null);
  }

  /** 보석 +1: 슬롯마다 현재 레벨 + 1(10 미만). 대상 이름은 보석이 붙은 스킬(PM-프론트 16:27 ③). */
  private static void gems(
      CharacterLoadout loadout,
      CombatPowerGemModel.Coefficients coefficients,
      Map<String, MarketAuctionService.GemCell> prices,
      Instant[] pricesAt,
      List<Planned> planned) {
    if (loadout.gems() == null) return;
    var skills = new HashMap<Integer, String>();
    var effects = gemEffects(loadout);
    if (loadout.gems().effects() != null)
      for (var skill : loadout.gems().effects().skills())
        if (skill != null && skill.gemSlot() != null && skill.name() != null)
          skills.putIfAbsent(skill.gemSlot(), skill.name());
    for (var gem : loadout.gems().items()) {
      if (gem == null || gem.slot() == null || gem.level() == null || gem.level() >= 10) continue;
      var matcher = gem.name() == null ? null : GEM.matcher(gem.name());
      String kind = matcher != null && matcher.find() ? matcher.group(2) : null;
      String priceKind = priceKind(kind, effects.get(gem.slot()));
      String skill = skills.get(gem.slot());
      String label = gem.level() + "레벨 " + (kind == null ? "보석" : kind);
      var tier = kind == null ? null : coefficients.tierOf(kind);
      String target =
          skill == null ? gemSlotLabel(gem.slot()) + " · " + label : skill + " · " + label;
      // 슬롯마다 다음 레벨부터 10까지 단계별 후보를 각각 낸다(PM-프론트·PM-백엔드 16:37 ①).
      for (int next = gem.level() + 1; next <= 10; next++)
        planned.add(
            new Planned(
                "GEM_LEVEL:" + gem.slot() + ":" + next,
                Kind.GEM_LEVEL.name(),
                target,
                gem.level() + "레벨",
                next + "레벨",
                gem.icon(),
                gem.grade(),
                skill,
                change(Kind.GEM_LEVEL, gem.slot(), null, next, null, null),
                gemCost(prices, pricesAt, priceKind, gem.level(), next, bound(gem)),
                false,
                baseAttackPct(tier, gem.level()),
                baseAttackPct(tier, next),
                gemType(kind, effects.get(gem.slot()))));
    }
    emptySlot(loadout.gems(), coefficients, prices, pricesAt, planned);
  }

  /** 화면에 보이는 보석 칸 이름(사람은 1부터 센다, 프론트2 12-01): 칸 0 → '보석 1번'. id·change.slot은 0부터 그대로. */
  static String gemSlotLabel(int slot) {
    return CombatPowerGemModel.slotLabel(slot);
  }

  /**
   * 빈 보석 칸 = '보석 장착' 후보(사용자 지적 10-17: 보석이 없는 캐릭터는 스펙업 결과가 비어 있었음). 4티어 보석은 어느 칸이든 전투력 계수가 같아 칸마다 같은
   * 값이므로 가장 앞 빈 칸 하나로 6~10레벨을 낸다(같은 줄을 빈 칸 수만큼 반복하지 않음). 비용은 겁화(작열 제외 기본) 목표 레벨 즉시 구매 최저가, 팔 보석이
   * 없으니 판매가를 빼지 않는다(GEM_BUY).
   */
  static void emptySlot(
      CharacterLoadout.Gems gems,
      CombatPowerGemModel.Coefficients coefficients,
      Map<String, MarketAuctionService.GemCell> prices,
      Instant[] pricesAt,
      List<Planned> planned) {
    // 보석 정보를 받지 못했으면 빈 칸인지 모른다(CombatPowerGemModel.observed).
    if (!CombatPowerGemModel.observed(gems)) return;
    var occupied = new TreeSet<Integer>();
    for (var gem : gems.items()) if (gem != null && gem.slot() != null) occupied.add(gem.slot());
    var empty = new ArrayList<Integer>();
    for (int slot = 0; slot < CombatPowerGemModel.SLOT_COUNT; slot++)
      if (!occupied.contains(slot)) empty.add(slot);
    if (empty.isEmpty()) return;
    var tier = coefficients.tierOf(CombatPowerGemModel.EMPTY_SLOT_KIND);
    int slot = empty.getFirst();
    String target = "빈 보석 칸 " + empty.size() + "개";
    for (int next = EMPTY_SLOT_MIN_LEVEL; next <= 10; next++)
      planned.add(
          new Planned(
              "GEM_LEVEL:" + slot + ":" + next,
              Kind.GEM_LEVEL.name(),
              target,
              "빈 칸",
              next + "레벨 " + CombatPowerGemModel.EMPTY_SLOT_KIND,
              null,
              null,
              null,
              change(Kind.GEM_LEVEL, slot, null, next, null, null),
              gemCost(prices, pricesAt, CombatPowerGemModel.EMPTY_SLOT_KIND, 0, next, false),
              true,
              BigDecimal.ZERO,
              baseAttackPct(tier, next),
              "DAMAGE"));
  }

  /**
   * 보석 하나의 기본 공격력 %(보석 계수표 combat-power/gem-coefficients.json: 6·10레벨은 공식 보석 효과 확인값, 7~9레벨은 공개 분석 값
   * — 비교 기준 5명 대조 일치). 6~10레벨 0.45·0.60·0.80·1.00·1.20, 1~5레벨은 근거가 없어 null.
   */
  static BigDecimal baseAttackPct(CombatPowerGemModel.Tier tier, int level) {
    if (tier == null || !tier.supported()) return null;
    return tier.levels().stream()
        .filter(value -> value.level() == level)
        .findFirst()
        // 1~5레벨은 계수표 값이 null이다. map을 findFirst 앞에 두면 null 원소에서 NPE(스펙업 전체 500)가 난다.
        .map(CombatPowerGemModel.Level::baseAttackPct)
        .orElse(null);
  }

  /** 보석 칸 → 공식 보석 효과 문구(armory Effects.Skills의 Description). */
  static Map<Integer, List<String>> gemEffects(CharacterLoadout loadout) {
    var effects = new HashMap<Integer, List<String>>();
    if (loadout.gems() != null && loadout.gems().effects() != null)
      for (var skill : loadout.gems().effects().skills())
        if (skill != null && skill.gemSlot() != null)
          effects.putIfAbsent(skill.gemSlot(), skill.description());
    return effects;
  }

  /**
   * 비용에 쓸 시세 종류. 광휘 보석은 공식 경매장 보석 검색에 종류가 없어("광휘" 검색 0건, 계산 검증 2026-10-13 확인) 그 칸 효과와 같은 종류의 시세를
   * 쓴다: "피해 N% 증가" → 겁화, "재사용 대기시간 N% 감소" → 작열. 효과를 읽지 못하면 null(비용 없음, NO_PRICE_SOURCE).
   */
  static String priceKind(String kind, List<String> effects) {
    if (!"광휘".equals(kind)) return kind;
    if (effects == null) return null;
    for (var line : effects) {
      if (line == null) continue;
      if (line.contains("재사용 대기시간") && line.contains("감소")) return "작열";
      if (line.contains("피해") && line.contains("증가")) return "겁화";
    }
    return null;
  }

  static SpecUpCost gemCost(
      Map<String, MarketAuctionService.GemCell> prices,
      Instant[] pricesAt,
      String kind,
      int level,
      int next,
      boolean bound) {
    if (kind == null) return SpecUpCost.NO_PRICE_SOURCE;
    // 시세 표가 비었으면 아직 받지 못한 것이다(PENDING). 표는 있는데 그 칸만 없으면 시세 출처가 없는 종류다.
    if (prices.isEmpty()) return SpecUpCost.PRICE_PENDING;
    if (!prices.containsKey(kind + ":" + next)) return SpecUpCost.NO_PRICE_SOURCE;
    var nextCell = prices.get(kind + ":" + next);
    if (nextCell.cell() == null || nextCell.cell().minBuyPrice() == null)
      return SpecUpCost.PRICE_PENDING;
    observed(pricesAt, nextCell);
    Long current = null;
    var priceAt = nextCell.cell().observedAt();
    boolean stale = nextCell.stale();
    if (!bound && level >= 1) {
      var currentCell = prices.get(kind + ":" + level);
      // 지금 레벨 매물 최저가가 없으면 뺄 값을 몰라 PRICE_PENDING이다(PM-백엔드 10-12 05:01 P2).
      if (currentCell == null
          || currentCell.cell() == null
          || currentCell.cell().minBuyPrice() == null) return SpecUpCost.PRICE_PENDING;
      observed(pricesAt, currentCell);
      current = currentCell.cell().minBuyPrice();
      var at = currentCell.cell().observedAt();
      if (at != null && (priceAt == null || at.isBefore(priceAt))) priceAt = at;
      stale |= currentCell.stale();
    }
    return SpecUpCost.gem(nextCell.cell().minBuyPrice(), current, bound).withPrice(priceAt, stale);
  }

  static void observed(Instant[] pricesAt, MarketAuctionService.GemCell cell) {
    var at = cell.cell().observedAt();
    if (at != null && (pricesAt[0] == null || at.isBefore(pricesAt[0]))) pricesAt[0] = at;
  }

  /** 귀속 보석은 팔 수 없다(영수증과 같은 판정: 이름의 "(귀속)" 또는 공식 툴팁 거래 줄, #560). */
  static boolean bound(CharacterLoadout.Gem gem) {
    return com.loakraken.character.domain.GemTrade.bound(gem);
  }

  /**
   * 무기 품질: 지금보다 높은 다음 10 단위 값과 100(추가 피해 식이 0~100 전부를 다룸). 방어구·장신구 품질 줄은 내지 않는다. 2부에서 품질 0으로 와도(W4)
   * 0 → 100 같은 가짜 큰 이득 줄이 생기지 않는다.
   */
  static void quality(CharacterLoadout loadout, List<Planned> planned) {
    for (int index = 0; index < loadout.equipment().size(); index++) {
      var item = loadout.equipment().get(index);
      if (item == null || !"무기".equals(item.type()) || item.detail() == null) continue;
      var current = item.detail().quality();
      if (current == null || current >= 100) continue;
      var targets = new TreeSet<Integer>();
      targets.add(Math.min(100, (current / 10 + 1) * 10));
      targets.add(100);
      for (var target : targets)
        planned.add(
            new Planned(
                "EQUIPMENT_QUALITY:" + index + ":" + target,
                Kind.EQUIPMENT_QUALITY.name(),
                item.name(),
                "품질 " + current,
                "품질 " + target,
                item.icon(),
                item.grade(),
                null,
                change(Kind.EQUIPMENT_QUALITY, null, index, null, null, target),
                SpecUpCost.QUALITY_COST_UNCONFIRMED));
      return;
    }
  }

  /**
   * 유물 각인서 +1: 장착 각인마다 레벨 + 1(4 미만). 비용(L30) = 5권 × 유물 각인서 즉시 구매 최저가(예열 캐시만, 없으면 PRICE_PENDING).
   * 유물이 아닌 각인은 권수·시세 근거가 없어 UNKNOWN이다. 공식 각인 응답에는 아이콘이 없어 같은 이름 유물 각인서의 공식 아이콘(시세 캐시)을 쓰고, 캐시에 없으면
   * null이다(아이콘을 위한 공식 호출 없음, PM 판정 10-15).
   */
  private static void engravings(
      CharacterLoadout loadout,
      java.util.function.Function<String, java.util.Optional<RelicBookPriceService.Price>>
          bookPrice,
      java.util.function.Function<String, java.util.Optional<String>> bookIcon,
      Instant[] pricesAt,
      List<Planned> planned) {
    if (loadout.engravings() == null) return;
    for (var engraving : loadout.engravings().arkPassiveEffects()) {
      if (engraving == null || engraving.name() == null || engraving.level() == null) continue;
      int max = engravingMaxLevel(engraving.grade());
      // 다음 레벨부터 등급 최대 레벨까지 줄을 따로(비교 기준 B처럼 누적 줄). 기존 +1 줄 id·값은 그대로.
      for (int next = engraving.level() + 1; next <= max; next++)
        planned.add(
            new Planned(
                "ENGRAVING_LEVEL:" + engraving.name() + ":" + next,
                Kind.ENGRAVING_LEVEL.name(),
                engraving.name() + " 각인",
                engraving.level() + "레벨",
                next + "레벨",
                bookIcon.apply(engraving.name()).orElse(null),
                engraving.grade(),
                null,
                new Change(
                    Kind.ENGRAVING_LEVEL,
                    null,
                    null,
                    null,
                    next,
                    null,
                    null,
                    null,
                    null,
                    engraving.name(),
                    null,
                    null,
                    null,
                    null),
                bookCost(
                    engraving.name(),
                    engraving.grade(),
                    bookPrice,
                    pricesAt,
                    next - engraving.level())));
    }
  }

  static SpecUpCost bookCost(
      String name,
      String grade,
      java.util.function.Function<String, java.util.Optional<RelicBookPriceService.Price>>
          bookPrice,
      Instant[] pricesAt) {
    return bookCost(name, grade, bookPrice, pricesAt, 1);
  }

  /** levels: 올리는 레벨 수(각인서 5권 × levels). */
  static SpecUpCost bookCost(
      String name,
      String grade,
      java.util.function.Function<String, java.util.Optional<RelicBookPriceService.Price>>
          bookPrice,
      Instant[] pricesAt,
      int levels) {
    if (!RelicBookPriceService.GRADE.equals(grade)) return SpecUpCost.BOOK_COUNT_UNCONFIRMED;
    var price = bookPrice.apply(name).orElse(null);
    if (price == null) return SpecUpCost.BOOK_PRICE_PENDING;
    if (pricesAt[0] == null || price.observedAt().isBefore(pricesAt[0]))
      pricesAt[0] = price.observedAt();
    return SpecUpCost.engravingBooks(price.unitPrice(), levels);
  }

  /**
   * 보석 후보의 종류: 그 칸 효과 문구에 '재사용 대기시간'이 있으면 COOLDOWN, 그 밖 DAMAGE(점수 입력 매퍼와 같은 규칙). 효과를 모르면 이름의 종류(작열
   * → COOLDOWN, 겁화 → DAMAGE), 그것도 모르면 null.
   */
  static String gemType(String kind, List<String> effects) {
    if (effects != null && !effects.isEmpty())
      return String.join(" ", effects).contains("재사용 대기시간") ? "COOLDOWN" : "DAMAGE";
    if ("작열".equals(kind)) return "COOLDOWN";
    if ("겁화".equals(kind)) return "DAMAGE";
    return null;
  }

  /**
   * 재련 +1·상급 재련 +1: 무기·방어구마다. Δ전투력은 시뮬레이터(재련 모델)가 정한다. 일반 재련 비용은 재련 계획의 기대 소모 × 재료 시세 캐시(L30 후속),
   * 상급 재련은 상급 재련 기대 비용 모델(계산 검증 명세 2026-11-22) × 같은 시세 캐시다.
   */
  private void refines(
      CharacterLoadout loadout,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt,
      List<Planned> planned,
      SpecUpSwitches sw) {
    for (int index = 0; index < loadout.equipment().size(); index++) {
      var item = loadout.equipment().get(index);
      if (item == null
          || item.type() == null
          || !WEAPON_ARMOR.contains(item.type())
          || item.detail() == null) continue;
      var refine = item.detail().refineLevel();
      if (refine != null && refine >= 10 && refine < 25)
        // 다음 단계부터 재련 계획 최대 단계까지 줄마다 따로(누적 Δ·누적 비용, #585). 계획이 다루지 않는 장비는 +1 줄 하나.
        for (int target = refine + 1; target <= refineMaxTarget(item, refine); target++)
          planned.add(
              new Planned(
                  "EQUIPMENT_REFINE:" + index + ":" + target,
                  Kind.EQUIPMENT_REFINE.name(),
                  item.name(),
                  "+" + refine,
                  "+" + target,
                  item.icon(),
                  item.grade(),
                  null,
                  new Change(
                      Kind.EQUIPMENT_REFINE,
                      null,
                      index,
                      null,
                      null,
                      target,
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      null),
                  refineCost(item, refine, target, prices, pricesAt)));
      var advanced = item.detail().advancedRefineLevel();
      // 전율 장비에는 상급 재련이 없다(E21). 후보를 만들지 않는다.
      if (advanced != null
          && advanced < 40
          && refineGrade(item.name()) != RefiningRules.Grade.JEONYUL)
        planned.add(
            new Planned(
                "EQUIPMENT_ADVANCED_REFINE:" + index + ":" + (advanced + 1),
                Kind.EQUIPMENT_ADVANCED_REFINE.name(),
                item.name(),
                "상급 재련 " + advanced + "단계",
                "상급 재련 " + (advanced + 1) + "단계",
                item.icon(),
                item.grade(),
                null,
                change(Kind.EQUIPMENT_ADVANCED_REFINE, null, index, advanced + 1, null, null),
                advancedRefineCost(item, advanced, advanced + 1, prices, pricesAt, sw)));
    }
  }

  /**
   * 팔 보호구(완갑) 재련 +1(#575): kind는 EQUIPMENT_REFINE(index = 완갑 장비), 시뮬레이터 입력은 ARM_GUARD(목표 단계, 목표 단계의
   * 등급 — 지금 등급의 최대 단계를 넘으면 승급). 비용은 완갑 재련 규칙(확률·재료)을 아직 넣지 않아 UNKNOWN이다.
   */
  /**
   * 팔 보호구 재련: 지금 단계 + 1 … 25 목표마다 한 줄(일반 재련 다단계 줄과 같은 규칙, 비교 기준 B도 지금 단계에서 목표까지 줄을 낸다). 목표가 등급의 끝을
   * 넘으면 승급한 등급으로 계산한다.
   */
  private void armGuard(
      CharacterLoadout loadout,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt,
      List<Planned> planned) {
    var item = SpecUpKrakenScore.armGuardItem(loadout);
    if (item == null || item.detail() == null || item.detail().refineLevel() == null) return;
    int refine = item.detail().refineLevel();
    if (refine < 0 || refine >= 25) return;
    for (int target = refine + 1; target <= 25; target++) {
      var grade = kraken.armGuardGrade(item.grade(), target);
      if (grade == null) break;
      var breakdown = armGuardBreakdown(refine, target, prices);
      if ("OK".equals(breakdown.cost().status())
          && (pricesAt[0] == null || breakdown.prices().observedAt().isBefore(pricesAt[0])))
        pricesAt[0] = breakdown.prices().observedAt();
      planned.add(armGuardRow(loadout, item, refine, target, grade, breakdown.cost()));
    }
  }

  private Planned armGuardRow(
      CharacterLoadout loadout,
      CharacterLoadout.Equipment item,
      int refine,
      int target,
      String grade,
      SpecUpCost cost) {
    return new Planned(
        "EQUIPMENT_REFINE:" + loadout.equipment().indexOf(item) + ":" + target,
        Kind.EQUIPMENT_REFINE.name(),
        item.name(),
        "+" + refine,
        "+" + target + (grade.equals(item.grade()) ? "" : " " + grade),
        item.icon(),
        item.grade(),
        null,
        new Change(
            Kind.ARM_GUARD,
            null,
            null,
            null,
            target,
            null,
            null,
            null,
            grade,
            null,
            null,
            null,
            null,
            null),
        cost);
  }

  /**
   * 팔 보호구(완갑) 지금 단계 refine에서 target까지 누적 비용 내역. 단계마다 회차별 최적 전략(시도마다 쓸 숨결 수를 골라 기대 비용 최소, 용암·빙하는 싼
   * 숨결부터, 장인의 기운·실패 횟수는 단계 시작에서 0)으로 풀고 단계 비용을 더한다(일반 재련과 같은 방식). PM 총괄 10-25: 숨결을 사는 편이 싸면 사는 비용을
   * 낸다 — 비교 기준 B는 기본 설정에서 숨결을 사지 않아 조금 비싸게 나온다(증명된 차이). 성장 지원·책은 없다. 재료·파편·숨결 시세가 하나라도 없으면 PENDING.
   */
  RefineBreakdown armGuardBreakdown(
      int refine, int target, java.util.Optional<RefiningMaterialPriceService.Prices> prices) {
    if (refine < 0 || target <= refine || target > 25)
      return new RefineBreakdown(null, false, null, SpecUpCost.ARM_GUARD_COST_UNCONFIRMED);
    if (prices.isEmpty())
      return new RefineBreakdown(null, false, null, SpecUpCost.REFINE_PRICE_PENDING);
    var unitPrices = prices.get();
    var stages = new ArrayList<RefiningPlan.StagePlan>();
    var totals = new java.util.LinkedHashMap<String, BigDecimal>();
    var gold = BigDecimal.ZERO;
    boolean breath = false;
    for (int stage = refine + 1; stage <= target; stage++) {
      var rule = vambrace.stage(stage);
      var stagePrices = vambracePrices(rule, unitPrices);
      if (stagePrices == null)
        return new RefineBreakdown(null, false, unitPrices, SpecUpCost.REFINE_PRICE_PENDING);
      recordStage(StageRecipe.vambrace(stage), stagePrices);
      var optimal = vambraceOptimal(rule, stagePrices, false, () -> {}).orElse(null);
      if (optimal == null)
        return new RefineBreakdown(null, false, unitPrices, SpecUpCost.REFINE_PRICE_PENDING);
      breath |= optimal.usesBreath();
      double attempts = optimal.expectedAttempts();
      var quantities = new ArrayList<RefiningPlan.Quantity>();
      for (var material : rule.materials())
        quantities.add(quantity(material.name(), material.count() * attempts, totals));
      quantities.add(quantity(RefiningPlan.SHARD, rule.shard() * attempts, totals));
      // 시도마다 싼 숨결부터 채우므로 싼 숨결 = 전체 - 비싼 숨결(풀이와 같은 순서: 값 오름차순).
      var byPrice =
          rule.breaths().stream()
              .sorted(java.util.Comparator.comparing(b -> stagePrices.get(b.name())))
              .toList();
      double second = optimal.expectedSecondBreaths();
      double first = optimal.expectedBreaths() - second;
      if (first > 0) quantities.add(quantity(byPrice.get(0).name(), first, totals));
      if (second > 0 && byPrice.size() > 1)
        quantities.add(quantity(byPrice.get(1).name(), second, totals));
      var stageGold = exact(rule.gold() * attempts);
      gold = gold.add(stageGold);
      stages.add(
          new RefiningPlan.StagePlan(
              stage,
              optimal.firstRateBp(),
              exact(attempts),
              0,
              0,
              0,
              quantities,
              List.of(),
              stageGold,
              0,
              null));
    }
    var expected = new ArrayList<RefiningPlan.Quantity>();
    totals.forEach((name, amount) -> expected.add(new RefiningPlan.Quantity(name, amount)));
    var plan = new RefiningPlan(stages, expected, List.of(), gold, 0);
    var total = plan.expectedGold();
    for (var quantity : plan.expectedMaterials()) {
      if (quantity.amount().signum() == 0) continue;
      var unit = unitPrices.unit(quantity.name()).orElse(null);
      if (unit == null)
        return new RefineBreakdown(null, false, unitPrices, SpecUpCost.REFINE_PRICE_PENDING);
      total = total.add(quantity.amount().multiply(unit));
    }
    return new RefineBreakdown(
        plan,
        breath,
        unitPrices,
        SpecUpCost.armGuardExpected(total.setScale(0, RoundingMode.CEILING).longValue()));
  }

  /** 0골드 재료 묶음(#1157)으로 만든 단계 풀이를 따로 두는 수. 공유 단계 캐시(영수증과 함께 쓰는 512개)를 밀어내지 않게. */
  static final int FREE_STAGE_CACHE_MAX = 128;

  private final java.util.Map<
          String, java.util.Optional<com.loakraken.refining.domain.RefiningOptimal.Result>>
      freeStageEntries =
          new java.util.LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(
                java.util.Map.Entry<
                        String,
                        java.util.Optional<com.loakraken.refining.domain.RefiningOptimal.Result>>
                    eldest) {
              return size() > FREE_STAGE_CACHE_MAX;
            }
          };

  private final com.loakraken.refining.domain.OptimalStageCache freeStageCache =
      (key, compute) -> {
        synchronized (freeStageEntries) {
          var cached = freeStageEntries.get(key);
          if (cached != null) return cached;
        }
        var result = java.util.Optional.ofNullable(compute.get());
        synchronized (freeStageEntries) {
          freeStageEntries.put(key, result);
        }
        return result;
      };

  /**
   * 단계 풀이 캐시 고르기. 시장 시세는 0이 아니므로 1개 값이 0인 재료가 있으면 freeCurrencies로 덮은 값이다 — 그런 풀이는 따로 둔 작은 캐시를 쓴다(공유
   * 캐시를 묶음 조합으로 밀어내지 않게, #1099 사용자 가격 풀이와 같은 생각). 파라미터가 없으면 지금처럼 공유 캐시.
   */
  private com.loakraken.refining.domain.OptimalStageCache stageCache(
      java.util.Map<String, BigDecimal> stagePrices) {
    for (var price : stagePrices.values())
      if (price != null && price.signum() == 0) return freeStageCache;
    return optimalCache;
  }

  /** 팔 보호구 단계 재료·파편·숨결 두 가지 1개 값. 하나라도 없으면 null(PENDING). */
  private static java.util.Map<String, BigDecimal> vambracePrices(
      com.loakraken.refining.domain.VambraceRules.Stage rule,
      RefiningMaterialPriceService.Prices prices) {
    var map = new java.util.HashMap<String, BigDecimal>();
    for (var material : rule.materials()) {
      if (material.count() == 0) continue;
      var unit = prices.unit(material.name()).orElse(null);
      if (unit == null) return null;
      map.put(material.name(), unit);
    }
    if (rule.shard() > 0) {
      var unit = prices.unit(RefiningPlan.SHARD).orElse(null);
      if (unit == null) return null;
      map.put(RefiningPlan.SHARD, unit);
    }
    for (var breath : rule.breaths()) {
      var unit = prices.unit(breath.name()).orElse(null);
      if (unit == null) return null;
      map.put(breath.name(), unit);
    }
    return map;
  }

  /** 팔 보호구 단계표는 하나뿐이고(등급별 표 없음) 성장 지원이 없어 골드 비율이 늘 1이라, 키는 단계와 그 단계 시세면 된다. */
  private static String vambraceKey(
      com.loakraken.refining.domain.VambraceRules.Stage rule,
      java.util.Map<String, BigDecimal> prices) {
    var key = new StringBuilder("spec-up:VAMBRACE:").append(rule.targetStage());
    new java.util.TreeMap<>(prices)
        .forEach((name, unit) -> key.append('|').append(name).append('=').append(unit));
    return key.toString();
  }

  /**
   * 일반 재련 +1 기대 비용. 계열(업화·전율)은 장비 이름으로 정한다. 숨결 없음과 최대 사용을 모두 계산해 작은 쪽을 고른다. 필요한 재료 시세가 하나라도 없으면
   * PENDING이다.
   */
  SpecUpCost refineCost(
      CharacterLoadout.Equipment item,
      int refine,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt) {
    return refineCost(item, refine, refine + 1, prices, pricesAt);
  }

  /** 지금 단계 refine에서 target까지 누적 기대 비용(한 번의 재련 계획). */
  SpecUpCost refineCost(
      CharacterLoadout.Equipment item,
      int refine,
      int target,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt) {
    var breakdown = refineBreakdown(item, refine, target, prices);
    if ("OK".equals(breakdown.cost().status())
        && (pricesAt[0] == null || breakdown.prices().observedAt().isBefore(pricesAt[0])))
      pricesAt[0] = breakdown.prices().observedAt();
    return breakdown.cost();
  }

  /**
   * 상급 재련 from → to 기대 비용(계산 검증 명세 2026-11-22). 업화 무기·방어구만(전율은 후보 없음, 계열을 모르면 미확정). 재료 시세 캐시가 없거나
   * 기본 재료 시세가 없으면 PRICE_PENDING. 숨결·책 시세가 없으면 그 재료를 쓰는 조합을 빼고 고른다.
   */
  SpecUpCost advancedRefineCost(
      CharacterLoadout.Equipment item,
      int from,
      int to,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices,
      Instant[] pricesAt,
      SpecUpSwitches sw) {
    // 스위치가 꺼져 있으면 #1081 전과 같은 값(풀이 없음).
    if (!sw.advancedRefineCost()) return SpecUpCost.REFINE_COST_UNCONFIRMED;
    if (refineGrade(item.name()) != RefiningRules.Grade.UPHWA)
      return SpecUpCost.REFINE_COST_UNCONFIRMED;
    if (prices.isEmpty()) return SpecUpCost.REFINE_PRICE_PENDING;
    var unit = prices.get();
    var result =
        com.loakraken.refining.domain.AdvancedRefineCost.expected(
            advancedRules,
            "무기".equals(item.type()) ? "WEAPON" : "ARMOR",
            from,
            to,
            name -> unit.unit(name).orElse(null));
    if (result == null) return SpecUpCost.REFINE_PRICE_PENDING;
    if (pricesAt[0] == null || unit.observedAt().isBefore(pricesAt[0]))
      pricesAt[0] = unit.observedAt();
    return SpecUpCost.advancedRefineExpected(
        result.expectedGold().setScale(0, java.math.RoundingMode.CEILING).longValueExact());
  }

  /**
   * 일반 재련 +1 비용 내역(줄 상세 #544). plan은 비용에 쓴 계획(숨결 없음과 최대 사용 중 기대 비용이 작은 쪽, 시세가 없으면 숨결 없음)이고 계획이 없는
   * 항목이면 null이다. prices는 쓴 재료 시세(없으면 null).
   */
  public record RefineBreakdown(
      RefiningPlan plan,
      boolean breath,
      RefiningMaterialPriceService.Prices prices,
      SpecUpCost cost) {}

  /**
   * 일반 재련 +1 기대 비용. 계열(업화·전율)은 장비 이름으로 정한다. 숨결 없음과 최대 사용을 모두 계산해 작은 쪽을 고른다. 필요한 재료 시세가 하나라도 없으면
   * PENDING이다.
   */
  RefineBreakdown refineBreakdown(
      CharacterLoadout.Equipment item,
      int refine,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices) {
    return refineBreakdown(item, refine, refine + 1, prices);
  }

  /**
   * 재련 후보로 낼 마지막 단계: 재련 계획(계열·부위 단계표)의 최대 목표 단계, 25 이하. 계획이 다루지 않는 장비(계열을 모름 등)는 다음 단계 하나(+1 줄만, 비용
   * UNCONFIRMED).
   */
  /** 재련 +2 단계 이상 줄(목표 단계가 지금 단계 + 1보다 큼). */
  private static boolean laterRefineStage(Planned plan) {
    if (!Kind.EQUIPMENT_REFINE.name().equals(plan.kind()) || plan.change() == null) return false;
    // 팔 보호구 줄은 목표 단계가 level에 있다.
    var target =
        plan.change().kind() == Kind.ARM_GUARD ? plan.change().level() : plan.change().refine();
    return target != null && !plan.from().equals("+" + (target - 1));
  }

  int refineMaxTarget(CharacterLoadout.Equipment item, int refine) {
    var grade = refineGrade(item.name());
    if (grade == null) return refine + 1;
    var type =
        "무기".equals(item.type())
            ? RefiningRules.EquipmentType.WEAPON
            : RefiningRules.EquipmentType.ARMOR;
    try {
      var track = plans.rules().track(grade, type);
      return Math.max(refine + 1, Math.min(25, track.maxTargetStage()));
    } catch (IllegalArgumentException exception) {
      return refine + 1;
    }
  }

  /**
   * 지금 단계 refine에서 target까지 누적 비용 내역. 단계마다 회차별 최적 전략(#284 — 시도마다 숨결 개수를 골라 기대 비용 최소, 장인의 기운·실패 횟수는
   * 그 단계 시작에서 0)으로 풀고 단계 비용을 더한다(비교 기준 B와 같은 방식: 시도 상태마다 선택, 여러 단계는 단계 풀이의 합). 업화 18단계까지는 성장 지원 골드
   * 20% 할인. 책은 시세가 있으면 숨결처럼 시도마다 고른다(비교 기준 B 기본과 같음). plan은 최적 정책의 기대 시도·재료로 만든 내역이다(내역 합 = 목록 비용).
   */
  RefineBreakdown refineBreakdown(
      CharacterLoadout.Equipment item,
      int refine,
      int target,
      java.util.Optional<RefiningMaterialPriceService.Prices> prices) {
    var grade = refineGrade(item.name());
    if (grade == null)
      return new RefineBreakdown(null, false, null, SpecUpCost.REFINE_COST_UNCONFIRMED);
    var type =
        "무기".equals(item.type())
            ? RefiningRules.EquipmentType.WEAPON
            : RefiningRules.EquipmentType.ARMOR;
    RefiningRules.Track track;
    try {
      track = plans.rules().track(grade, type);
    } catch (IllegalArgumentException exception) {
      return new RefineBreakdown(null, false, null, SpecUpCost.REFINE_COST_UNCONFIRMED);
    }
    if (target <= refine || target < track.minTargetStage() || target > track.maxTargetStage())
      return new RefineBreakdown(null, false, null, SpecUpCost.REFINE_COST_UNCONFIRMED);
    if (prices.isEmpty())
      return new RefineBreakdown(
          plans.plan(
              grade, type, new RefiningPlan.Options(refine, target, false, false, true, 0, 0)),
          false,
          null,
          SpecUpCost.REFINE_PRICE_PENDING);
    var unitPrices = prices.get();
    var stages = new ArrayList<RefiningPlan.StagePlan>();
    var totals = new java.util.LinkedHashMap<String, BigDecimal>();
    var gold = BigDecimal.ZERO;
    boolean breath = false;
    for (int stage = refine + 1; stage <= target; stage++) {
      var rule = track.stage(stage);
      double goldRate = goldRate(grade, stage);
      var stagePrices = stagePrices(rule, unitPrices);
      if (stagePrices == null) return pending(grade, type, refine, target, unitPrices);
      recordStage(new StageRecipe(grade, type, stage), stagePrices);
      var optimal =
          refineOptimal(grade, type, rule, goldRate, stagePrices, false, () -> {}).orElse(null);
      if (optimal == null) return pending(grade, type, refine, target, unitPrices);
      breath |= optimal.usesBreath();
      double attempts = optimal.expectedAttempts();
      var quantities = new ArrayList<RefiningPlan.Quantity>();
      for (var material : rule.materials())
        quantities.add(quantity(material.name(), material.count() * attempts, totals));
      quantities.add(quantity(RefiningPlan.SHARD, rule.shard() * attempts, totals));
      if (rule.breath() != null && optimal.expectedBreaths() > 0)
        quantities.add(quantity(rule.breath().name(), optimal.expectedBreaths(), totals));
      if (rule.book() != null && optimal.expectedBooks() > 0)
        quantities.add(quantity(rule.book().name(), optimal.expectedBooks(), totals));
      var stageGold = exact(rule.gold() * goldRate * attempts);
      gold = gold.add(stageGold);
      stages.add(
          new RefiningPlan.StagePlan(
              stage,
              optimal.firstRateBp(),
              exact(attempts),
              0,
              0,
              0,
              quantities,
              List.of(),
              stageGold,
              0,
              null));
    }
    var expected = new ArrayList<RefiningPlan.Quantity>();
    totals.forEach((name, amount) -> expected.add(new RefiningPlan.Quantity(name, amount)));
    var plan = new RefiningPlan(stages, expected, List.of(), gold, 0);
    var total = plan.expectedGold();
    for (var quantity : plan.expectedMaterials()) {
      if (quantity.amount().signum() == 0) continue;
      var unit = unitPrices.unit(quantity.name()).orElse(null);
      if (unit == null) return pending(grade, type, refine, target, unitPrices);
      total = total.add(quantity.amount().multiply(unit));
    }
    return new RefineBreakdown(
        plan,
        breath,
        unitPrices,
        SpecUpCost.refineExpected(total.setScale(0, RoundingMode.CEILING).longValue()));
  }

  /** 업화 성장 지원(골드 20% 할인)이 붙는 마지막 단계(재련 계획과 같음). */
  static final int GROWTH_SUPPORT_MAX_STAGE = 18;

  /** 단계 골드 비율: 업화 18단계까지는 성장 지원 20% 할인. */
  static double goldRate(RefiningRules.Grade grade, int stage) {
    return grade == RefiningRules.Grade.UPHWA && stage <= GROWTH_SUPPORT_MAX_STAGE ? 0.8 : 1;
  }

  /**
   * 일반 재련 단계 풀이. 목록·줄 상세와 다시 채우기가 같은 키·같은 계산을 쓴다. solving은 이 호출이 직접 풀 때만 부른다. warm이면 다시 채우기의 조회라 요청
   * 캐시 지표에 세지 않는다.
   */
  private java.util.Optional<RefiningOptimal.Result> refineOptimal(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType type,
      RefiningRules.Stage rule,
      double goldRate,
      java.util.Map<String, BigDecimal> stagePrices,
      boolean warm,
      Runnable solving) {
    return lookup(
        stageCache(stagePrices),
        warm,
        optimalKey(grade, type, rule, goldRate, stagePrices),
        () -> {
          solving.run();
          return RefiningOptimal.calculate(
              rule, goldRate, stagePrices, rule.breath() != null, rule.book() != null);
        });
  }

  /**
   * 팔 보호구 단계 풀이(목록·줄 상세와 다시 채우기가 같이 쓴다). solving은 이 호출이 직접 풀 때만 부른다. warm이면 다시 채우기의 조회라 요청 캐시 지표에
   * 세지 않는다.
   */
  private java.util.Optional<RefiningOptimal.Result> vambraceOptimal(
      com.loakraken.refining.domain.VambraceRules.Stage rule,
      java.util.Map<String, BigDecimal> stagePrices,
      boolean warm,
      Runnable solving) {
    return lookup(
        stageCache(stagePrices),
        warm,
        vambraceKey(rule, stagePrices),
        () -> {
          solving.run();
          return RefiningOptimal.calculate(rule, stagePrices);
        });
  }

  private static java.util.Optional<RefiningOptimal.Result> lookup(
      com.loakraken.refining.domain.OptimalStageCache cache,
      boolean warm,
      String key,
      java.util.function.Supplier<RefiningOptimal.Result> compute) {
    return warm ? cache.warm(key, compute) : cache.get(key, compute);
  }

  /**
   * 공유 캐시로 푸는 단계만 적는다(0골드 묶음 풀이는 요청마다 값이 달라 미리 풀지 않는다). 스위치가 꺼져 있으면 아무것도 하지 않는다. 다시 채우기는 이것을 부르지
   * 않는다(스스로 쓴 단계를 다시 적지 않게).
   */
  private void recordStage(StageRecipe recipe, java.util.Map<String, BigDecimal> stagePrices) {
    if (recentStages != null && stageCache(stagePrices) == optimalCache)
      recentStages.record(recipe);
  }

  /** 단계 풀이 다시 채우기가 켜져 있는가(시작할 때 정해진다). */
  boolean stageRewarmEnabled() {
    return recentStages != null;
  }

  /**
   * 단계표 전체: 등급 트랙(업화·전율의 무기·방어구)의 모든 목표 단계, 그다음 팔 보호구 단계. 기동 뒤 첫 다시 채우기가 아직 적힌 단계가 없을 때도 미리 풀도록 쓴다.
   * 목록·줄 상세가 쓰는 단계는 모두 이 안에 있다.
   */
  List<StageRecipe> allStages() {
    var all = new ArrayList<StageRecipe>();
    for (var track : plans.rules().tracks()) {
      if (track.equipmentType() == RefiningRules.EquipmentType.ARM_GUARD) continue;
      for (var stage : track.stages())
        all.add(new StageRecipe(track.grade(), track.equipmentType(), stage.targetStage()));
    }
    if (vambrace != null)
      for (var stage : vambrace.stages()) all.add(StageRecipe.vambrace(stage.targetStage()));
    return all;
  }

  /** 지난번 뒤에 쓴 단계를 많이 쓴 순서로 꺼내고 비운다. 꺼져 있으면 빈 목록. */
  List<StageRecipe> drainRecentStages() {
    return recentStages == null ? List.of() : recentStages.drain();
  }

  /**
   * 다시 채울 단계: 등급·부위·목표 단계. 시세는 넣지 않는다(다시 채울 때 예열이 저장한 새 시세로 키를 만든다). grade가 null이면 팔 보호구(단계표가 하나라
   * 부위도 없다).
   */
  record StageRecipe(RefiningRules.Grade grade, RefiningRules.EquipmentType type, int stage) {
    static StageRecipe vambrace(int stage) {
      return new StageRecipe(null, null, stage);
    }
  }

  /** 단계 하나를 미리 푼 결과: 직접 풂, 이미 캐시에 있음, 필요한 시세가 없어 풀지 않음. */
  enum Rewarm {
    SOLVED,
    CACHED,
    PENDING
  }

  /**
   * 단계 하나를 주어진 시세(예열이 저장한 값)로 공유 캐시에 미리 푼다. 목록·줄 상세와 같은 시세 고르기·같은 키·같은 계산이라, 같은 시세면 요청이 같은 값을 캐시에서
   * 꺼낸다. 공식 API를 부르지 않는다.
   */
  Rewarm rewarmStage(StageRecipe recipe, RefiningMaterialPriceService.Prices prices) {
    var solved = new java.util.concurrent.atomic.AtomicBoolean();
    if (recipe.grade() == null) {
      if (vambrace == null) return Rewarm.PENDING;
      var rule = vambrace.stage(recipe.stage());
      var stagePrices = vambracePrices(rule, prices);
      if (stagePrices == null || stageCache(stagePrices) != optimalCache) return Rewarm.PENDING;
      vambraceOptimal(rule, stagePrices, true, () -> solved.set(true));
    } else {
      var rule = plans.rules().track(recipe.grade(), recipe.type()).stage(recipe.stage());
      var stagePrices = stagePrices(rule, prices);
      if (stagePrices == null || stageCache(stagePrices) != optimalCache) return Rewarm.PENDING;
      refineOptimal(
          recipe.grade(),
          recipe.type(),
          rule,
          goldRate(recipe.grade(), recipe.stage()),
          stagePrices,
          true,
          () -> solved.set(true));
    }
    return solved.get() ? Rewarm.SOLVED : Rewarm.CACHED;
  }

  private RefineBreakdown pending(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType type,
      int refine,
      int target,
      RefiningMaterialPriceService.Prices unitPrices) {
    return new RefineBreakdown(
        plans.plan(grade, type, new RefiningPlan.Options(refine, target, false, false, true, 0, 0)),
        false,
        unitPrices,
        SpecUpCost.REFINE_PRICE_PENDING);
  }

  /** 단계 계산에 쓰는 재료 1개 값. 기본 재료·파편·숨결·책(그 단계에 있으면) 값이 하나라도 없으면 null(PENDING). */
  private static java.util.Map<String, BigDecimal> stagePrices(
      RefiningRules.Stage rule, RefiningMaterialPriceService.Prices prices) {
    var map = new java.util.HashMap<String, BigDecimal>();
    for (var material : rule.materials()) {
      if (material.count() == 0) continue;
      var unit = prices.unit(material.name()).orElse(null);
      if (unit == null) return null;
      map.put(material.name(), unit);
    }
    if (rule.shard() > 0) {
      var unit = prices.unit(RefiningPlan.SHARD).orElse(null);
      if (unit == null) return null;
      map.put(RefiningPlan.SHARD, unit);
    }
    // 숨결·책 시세가 없으면 그 선택지 없이 풀지 않고 PENDING이다: 예열 중 숨결 없는 비용이 최적으로 순위에 들면 비교 기준과 달라진다(PM 판정 10-25).
    for (var auxiliary :
        new String[] {
          rule.breath() == null ? null : rule.breath().name(),
          rule.book() == null ? null : rule.book().name()
        }) {
      if (auxiliary == null) continue;
      var unit = prices.unit(auxiliary).orElse(null);
      if (unit == null) return null;
      map.put(auxiliary, unit);
    }
    return map;
  }

  private static String optimalKey(
      RefiningRules.Grade grade,
      RefiningRules.EquipmentType type,
      RefiningRules.Stage rule,
      double goldRate,
      java.util.Map<String, BigDecimal> prices) {
    var key = new StringBuilder("spec-up:");
    key.append(grade).append(':').append(type).append(':').append(rule.targetStage());
    key.append(':').append(goldRate);
    new java.util.TreeMap<>(prices)
        .forEach((name, unit) -> key.append('|').append(name).append('=').append(unit));
    return key.toString();
  }

  private static RefiningPlan.Quantity quantity(
      String name, double amount, java.util.Map<String, BigDecimal> totals) {
    var value = exact(amount);
    totals.merge(name, value, BigDecimal::add);
    return new RefiningPlan.Quantity(name, value);
  }

  private static BigDecimal exact(double value) {
    return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
  }

  /**
   * 등급별 각인 최대 레벨: 유물 4, 영웅·전설 3(크라켄 점수 계수표와 비교 기준 B 표에 전설 4가 없음 — 계수 0으로 Δ가 음수가 되던 줄을 만들지 않는다). 그 밖
   * 등급(고대 등)은 올리는 줄을 만들지 않는다.
   */
  static int engravingMaxLevel(String grade) {
    if ("유물".equals(grade)) return 4;
    if ("영웅".equals(grade) || "전설".equals(grade)) return 3;
    return 0;
  }

  static RefiningRules.Grade refineGrade(String name) {
    if (name == null) return null;
    if (name.contains("전율")) return RefiningRules.Grade.JEONYUL;
    if (name.contains("업화")) return RefiningRules.Grade.UPHWA;
    return null;
  }

  /**
   * 시뮬레이터 입력을 하나로 정할 수 없는 종류. 장신구 연마 교체·깨달음 카르마·어빌리티 스톤은 크라켄 점수를 낼 수 있으면 점수 입력에서 후보를 만들고(Δ크라켄 점수만,
   * #575), 그럴 수 없으면 종류마다 한 줄로 알린다(지원 현황표: 계산식 미확정). 팔찌·아크 그리드·아크 패시브는 한 줄 그대로.
   *
   * <p>asked: 줄 상세가 찾는 줄의 종류(id의 ':' 앞, 목록은 null, S11). 있으면 아크 그리드 코어·카르마·스톤 줄은 그 종류일 때만 만든다(셋 다
   * pricesAt을 고치지 않는다). 연마 줄은 pricesAt을 고쳐 늘 만든다.
   */
  private void others(
      CharacterResult snapshot,
      List<Planned> planned,
      SpecUpKrakenScore.Context context,
      Instant[] pricesAt,
      MarketAuctionService.PolishFill fill,
      Map<String, CorePointPricing.Swap> coreSwaps,
      Map<String, Double> coreSwapScores,
      Map<String, Double> stoneScores,
      SpecUpMarketReads reads,
      SpecUpSwitches sw,
      String asked) {
    var loadout = snapshot.details().loadout();
    boolean bracelet =
        loadout.equipment().stream()
            .anyMatch(
                item ->
                    item != null
                        && "팔찌".equals(item.type())
                        && item.detail() != null
                        && !item.detail().braceletEffects().isEmpty());
    boolean polish =
        loadout.equipment().stream()
            .anyMatch(
                item ->
                    item != null
                        && item.detail() != null
                        && !item.detail().polishEffects().isEmpty());
    if (bracelet) planned.add(Planned.line(Kind.BRACELET_EFFECT, "팔찌 효과"));
    var scored = context.available();
    // 서포터 연마 후보는 비교 기준 B의 서포터 옵션 표·등급 사다리로 만든다(딜러와 규칙이 다름).
    // 연마 종류를 뺐으면 연마 후보를 만들지 않는다(시세 칸 채우기도 쓰지 않음). 줄은 build에서 빠진다.
    var polishRows =
        !scored || sw.removed().removes(Kind.POLISH.name())
            ? null
            : context.support()
                ? SpecUpSupportPolish.rows(kraken, context, loadout, polishValues)
                : SpecUpScoreCandidates.polish(context.input(), loadout, polishValues);
    if (polishRows != null) {
      prefetchPolish(loadout, context, polishRows, java.util.Set.of(), fill, reads);
      for (var row : polishRows)
        planned.add(row.withCost(polishCost(loadout, context, row, fill, pricesAt)));
    } else if (polish) planned.add(Planned.line(Kind.POLISH, "장신구 연마 효과"));
    if (loadout.arkGrid() != null
        && !loadout.arkGrid().slots().isEmpty()
        && asks(asked, Kind.ARK_GRID_CORE.name()))
      arkGridCores(snapshot, planned, coreSwaps, context, coreSwapScores, reads);
    // 모든 트리가 최대면 더 얻을 포인트가 없어 줄을 뺀다(PM 총괄 12-08 (b), 최대는 시뮬레이터 계수 값).
    if (loadout.arkPassive() != null
        && !loadout.arkPassive().points().isEmpty()
        && simulator.arkPassivePointRoom(loadout))
      planned.add(Planned.line(Kind.ARK_PASSIVE_POINT, "아크 패시브 포인트"));
    // 앞으로 계산할 종류는 지금 한 줄로만 알린다(PM-백엔드 16:37 ②, kind는 문자열이라 값이 늘어도 깨지지 않음).
    if (asks(asked, "KARMA_LEVEL")) {
      var karmaRows = scored ? SpecUpScoreCandidates.karma(context.input()) : null;
      if (karmaRows != null) planned.addAll(karmaRows);
      else planned.add(Planned.line("KARMA_LEVEL", "카르마 레벨"));
    }
    if (asks(asked, "ABILITY_STONE")) {
      var stoneRows =
          scored ? SpecUpScoreCandidates.stone(kraken, context, loadout, stoneScores) : null;
      if (stoneRows != null) planned.addAll(stoneRows);
      else planned.add(Planned.line("ABILITY_STONE", "어빌리티 스톤 교체"));
    }
  }

  /** 목록(asked == null)이거나 줄 상세가 그 종류를 찾는가(S11). */
  private static boolean asks(String asked, String kind) {
    return asked == null || asked.equals(kind);
  }

  /**
   * 아크 그리드 코어 줄(PM 총괄 12-01): 코어마다 지금 포인트보다 큰 코어 표 구간 시작(10·14·17~20, 등급 상한까지)을 목표로 한 줄씩. 전투력은
   * 시뮬레이터 ARK_GRID_CORE(같은 코어 표, 사이 포인트는 아래 구간), 크라켄 점수는 점수 입력의 그 코어 포인트를 바꿔 잰다. 젬 교체를 가정할 수
   * 있으면(CorePointPricing, CORE_GEM_SWAP_EXPECTED — 딜러·시세가 있을 때) 비용은 그 교체의 기대 비용, 전투력은 그 교체의 기대
   * 변화(바꾸는 젬의 옵션이 빠지는 것까지)이고 효율 순위에 든다. Δ크라켄 점수는 비우고 이유를 준다(PM 총괄 12-01 계획 (a) 1단계, coreSwaps에 줄
   * id별 교체). 매길 수 없으면 미확정(CORE_COST_UNCONFIRMED, 전투력·점수는 코어 포인트만 바꾼 값, 효율 순위 밖). 목록에만 있고 추천 순서·목표
   * 경로에는 넣지 않는다. 계산하지 않는 코어(혼돈의 별 : 무기·확인하지 않은 코어·읽지 못함)만 있고 줄이 하나도 없으면 예전처럼 종류 한 줄로 알린다.
   */
  private void arkGridCores(
      CharacterResult snapshot,
      List<Planned> planned,
      Map<String, CorePointPricing.Swap> coreSwaps,
      SpecUpKrakenScore.Context context,
      Map<String, Double> coreSwapScores,
      SpecUpMarketReads reads) {
    var loadout = snapshot.details().loadout();
    // 서포터 코어 젬 교체(PM 총괄·계산 검증 12-04): 서포터 점수를 낼 수 있으면 교체 값을 성공한 끝의 기대 Δ서포터 점수로 잰다(끝마다 한 번만, 목록과 같은
    // 기억). 딜러·점수를 낼 수 없는 캐릭터는 쓰지 않는다(예전과 같음).
    boolean supportScored = context != null && context.available() && context.support();
    boolean unsupported = false;
    int before = planned.size();
    for (var slot : loadout.arkGrid().slots()) {
      if (slot == null || slot.index() == null || slot.grade() == null || slot.point() == null) {
        unsupported = true;
        continue;
      }
      var targets = simulator.arkGridCoreTargets(slot);
      // 계산하지 않는 코어는 표 구간이 없다(빈 목록). 이미 상한이면 줄이 없다.
      if (targets.isEmpty() && !simulator.arkGridCoreCalculable(slot)) {
        unsupported = true;
        continue;
      }
      var swaps =
          corePointPricing == null || targets.isEmpty()
              ? java.util.Map.<Integer, CorePointPricing.Swap>of()
              : corePointPricing.swaps(
                  snapshot,
                  slot,
                  targets,
                  supportScored
                      ? outcomes ->
                          kraken.coreSwapDelta(
                              context,
                              loadout,
                              slot.index(),
                              slot.grade(),
                              outcomes,
                              coreSwapScores)
                      : null,
                  reads::gemPrices);
      for (var point : targets) {
        var id = "ARK_GRID_CORE:" + slot.index() + ":" + point;
        var swap = swaps.get(point);
        if (swap != null) coreSwaps.put(id, swap);
        planned.add(
            new Planned(
                id,
                Kind.ARK_GRID_CORE.name(),
                slot.name(),
                slot.grade() + " " + slot.point() + "P",
                slot.grade() + " " + point + "P",
                slot.icon(),
                slot.grade(),
                null,
                new Change(
                    Kind.ARK_GRID_CORE,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    slot.grade(),
                    null,
                    null,
                    null,
                    slot.index(),
                    point,
                    null,
                    null,
                    null),
                swap == null ? SpecUpCost.CORE_COST_UNCONFIRMED : swap.cost(),
                null,
                null,
                null,
                null));
      }
    }
    if (planned.size() == before && unsupported)
      planned.add(Planned.line(Kind.ARK_GRID_CORE, "아크 그리드 코어"));
  }

  /** 아바타 부위 요청 값 → 줄 이름(공식 아바타 Type). */
  private static final Map<String, String> AVATAR_TARGETS =
      Map.of(
          "WEAPON", "무기 아바타",
          "HEAD", "머리 아바타",
          "TOP", "상의 아바타",
          "BOTTOM", "하의 아바타");

  private static final Map<String, String> AVATAR_GRADE_LABELS =
      Map.of("NONE", "없음", "RARE", "희귀", "HERO", "영웅", "LEGENDARY", "전설");

  /** 지금 등급보다 높은 목표 등급(낮은 것부터). 전설·읽지 못함은 없다. */
  static List<String> avatarTargetGrades(String current) {
    return switch (current) {
      case "NONE", "RARE" -> List.of("HERO", "LEGENDARY");
      case "HERO" -> List.of("LEGENDARY");
      default -> List.of();
    };
  }

  /**
   * 아바타 등급 줄(PM 총괄 12-04): 부위(무기·머리·상의·하의)마다 지금 등급(툴팁 주스탯 %, 시뮬레이터 avatarGrades와 같음)보다 높은 영웅·전설을
   * 목표로 한 줄씩. 전투력은 시뮬레이터 AVATAR_GRADE(같은 부위·등급)로 잰다. 한벌 아바타 부위는 상의·하의를 함께 바꿔 한 부위 줄로 나타낼 수 없어 내지
   * 않는다. 비용은 미확정(AVATAR_COST_UNCONFIRMED)이라 효율 순위 밖이고, 목록에만 있고 추천 순서·목표 경로에는 넣지 않는다. 시뮬레이터 아바타 스위치가
   * 꺼져 있으면 줄이 없다.
   */
  private void avatarGrades(CharacterResult snapshot, List<Planned> planned) {
    var className = snapshot.details().profile().className();
    var parts = simulator.avatarGrades(snapshot);
    // Δ크라켄 점수(PM 총괄·계산 검증 12-04): 시뮬레이터가 읽은 네 부위 % 합. 읽지 못한 부위가 있으면 null(점수를 재지 않음).
    Double simulatorSum = 0.0;
    for (var part : parts) {
      var pct = AVATAR_GRADE_PCT.get(part.grade());
      if (pct == null) {
        simulatorSum = null;
        break;
      }
      simulatorSum += pct;
    }
    for (var part : parts) {
      if (part.onePiece()) continue;
      var target = AVATAR_TARGETS.get(part.part());
      if (target == null) continue;
      for (var grade : avatarTargetGrades(part.grade()))
        planned.add(
            new Planned(
                "AVATAR_GRADE:" + part.part() + ":" + grade,
                Kind.AVATAR_GRADE.name(),
                target,
                AVATAR_GRADE_LABELS.get(part.grade()),
                AVATAR_GRADE_LABELS.get(grade),
                null,
                null,
                null,
                new Change(
                    Kind.AVATAR_GRADE,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    grade,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    part.part()),
                avatarCost(className, part.part(), grade),
                null,
                null,
                null,
                null,
                simulatorSum == null
                    ? null
                    : new SpecUpKrakenScore.Avatar(
                        AVATAR_GRADE_PCT.get(grade) - AVATAR_GRADE_PCT.get(part.grade()),
                        simulatorSum)));
    }
  }

  /** 아바타 등급 → 부위 주스탯 %(시뮬레이터 등급 읽기와 같은 표: 전설 2·영웅 1·희귀 0.5·없음 0). 읽지 못함(UNKNOWN)은 없다. */
  private static final Map<String, Double> AVATAR_GRADE_PCT =
      Map.of("LEGENDARY", 2.0, "HERO", 1.0, "RARE", 0.5, "NONE", 0.0);

  /**
   * 아바타 줄 비용(PM 총괄·보안·계산 검증 12-04): 예열이 채운 거래소 아바타 칸 시세만 읽는다(공식 호출 0). 6시간 안의 값이면 즉시 구매
   * 최저가(AVATAR_BUY), 매물 없음이면 AVATAR_NO_LISTING, 없거나 오래됐으면 PRICE_PENDING(그 칸을 원함으로 남김), 정해진 직업 목록
   * 밖이면 미확정.
   */
  private SpecUpCost avatarCost(String className, String part, String grade) {
    if (avatarPrices == null) return SpecUpCost.AVATAR_COST_UNCONFIRMED;
    var lookup = avatarPrices.lookup(className, part, grade);
    return switch (lookup.status()) {
      case OK -> SpecUpCost.avatarBuy(lookup.price(), lookup.observedAt());
      case NO_LISTING -> SpecUpCost.AVATAR_NO_LISTING;
      case PENDING -> SpecUpCost.AVATAR_PRICE_PENDING;
      case UNCONFIRMED -> SpecUpCost.AVATAR_COST_UNCONFIRMED;
    };
  }

  /** 연마 교체 줄의 비용(비교 기준 B: 목표 조합 시세 − 지금 조합 시세(거래 가능할 때)). 계산할 수 없으면 미확정, 채우는 중이면 PENDING. */
  private SpecUpCost polishCost(
      CharacterLoadout loadout,
      SpecUpKrakenScore.Context context,
      Planned row,
      MarketAuctionService.PolishFill fill,
      Instant[] pricesAt) {
    return polishCost(loadout, context, row, fill, pricesAt, false);
  }

  /** afterTop: '상·상 뒤' 셋째 줄 후보(목표 시세 키에 고정값을 남김, SpecUpPolishCost.cost의 targetKeepFlat). */
  private SpecUpCost polishCost(
      CharacterLoadout loadout,
      SpecUpKrakenScore.Context context,
      Planned row,
      MarketAuctionService.PolishFill fill,
      Instant[] pricesAt,
      boolean afterTop) {
    if (!(row.kraken() instanceof SpecUpKrakenScore.Polish polish)) return row.cost();
    return SpecUpPolishCost.cost(
        auctions,
        fill,
        polishPriceFill,
        context.support(),
        polishItem(loadout, row),
        polishCurrent(context, polish),
        polish.option(),
        polishValues,
        pricesAt,
        afterTop);
  }

  private static CharacterLoadout.Equipment polishItem(CharacterLoadout loadout, Planned row) {
    return loadout.equipment().get(Integer.parseInt(row.id().split(":")[1]));
  }

  private static List<String> polishCurrent(
      SpecUpKrakenScore.Context context, SpecUpKrakenScore.Polish polish) {
    var current = new ArrayList<String>();
    context
        .input()
        .path("armory")
        .path("accessory")
        .path(polish.slot())
        .path("option")
        .forEach(line -> current.add(line.asString("")));
    return current;
  }

  /**
   * 연마 줄들이 읽을 시세 칸을 줄을 돌기 전에 MGET 한 번으로 읽어 fill에 둔다(PM 총괄 12-07 S9b). 저장소 오류면 아무것도 두지 않아 줄마다 지금처럼
   * 읽는다. afterTop은 '상·상 뒤' 셋째 줄 후보 id. reads가 있으면 그 요청에서 경매장 칸 저장소가 이미 실패했을 때 읽지 않고, 읽다 실패하면 표시한다
   * (요청 하나의 실패 명령이 develop보다 하나까지 더, 코드 리뷰·PM 총괄 #1405 P3). 경로·목표의 연마 단계는 요청에 한 번이라 reads 없이 부른다.
   */
  private void prefetchPolish(
      CharacterLoadout loadout,
      SpecUpKrakenScore.Context context,
      List<Planned> rows,
      java.util.Set<String> afterTop,
      MarketAuctionService.PolishFill fill,
      SpecUpMarketReads reads) {
    if (reads != null && reads.auctionFailed()) return;
    var wants = new ArrayList<MarketAuctionService.PolishWant>();
    for (var row : rows) {
      if (!(row.kraken() instanceof SpecUpKrakenScore.Polish polish)) continue;
      try {
        wants.addAll(
            SpecUpPolishCost.wants(
                context.support(),
                polishItem(loadout, row),
                polishCurrent(context, polish),
                polish.option(),
                polishValues,
                afterTop.contains(row.id())));
      } catch (RuntimeException exception) {
        // 미리 읽기만 건너뛴다: 그 줄은 비용을 낼 때 지금 길로 읽고, 거기서 생기는 일도 지금과 같다.
      }
    }
    if (!wants.isEmpty() && !auctions.prefetchPolish(fill, wants) && reads != null)
      reads.auctionFailedNow();
  }

  private static Change change(
      Kind kind, Integer slot, Integer index, Integer level, Integer refine, Integer quality) {
    return new Change(
        kind, slot, index, null, level, refine, quality, null, null, null, null, null, null, null);
  }

  record Planned(
      String id,
      String kind,
      String target,
      String from,
      String to,
      String icon,
      String grade,
      String skillName,
      Change change,
      SpecUpCost cost,
      Boolean emptySlot,
      BigDecimal baseAttackPctFrom,
      BigDecimal baseAttackPctTo,
      String gemType,
      SpecUpKrakenScore.Edit kraken) {
    Planned(
        String id,
        String kind,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        String skillName,
        Change change,
        SpecUpCost cost,
        Boolean emptySlot,
        BigDecimal baseAttackPctFrom,
        BigDecimal baseAttackPctTo,
        String gemType) {
      this(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          change,
          cost,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          gemType,
          null);
    }

    Planned(
        String id,
        String kind,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        String skillName,
        Change change,
        SpecUpCost cost,
        Boolean emptySlot,
        BigDecimal baseAttackPctFrom,
        BigDecimal baseAttackPctTo) {
      this(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          change,
          cost,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          null);
    }

    Planned(
        String id,
        String kind,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        String skillName,
        Change change,
        SpecUpCost cost) {
      this(
          id, kind, target, from, to, icon, grade, skillName, change, cost, null, null, null, null);
    }

    /** 점수 입력에서 만든 후보(시뮬레이터 입력 없음, Δ크라켄 점수만). */
    static Planned scored(
        String id,
        String kind,
        String target,
        String from,
        String to,
        String icon,
        String grade,
        SpecUpCost cost,
        SpecUpKrakenScore.Edit kraken) {
      return new Planned(
          id, kind, target, from, to, icon, grade, null, null, cost, null, null, null, null,
          kraken);
    }

    Planned withCost(SpecUpCost next) {
      return new Planned(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          change,
          next,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          gemType,
          kraken);
    }

    static Planned line(Kind kind, String target) {
      return line(kind.name(), target);
    }

    static Planned line(String kind, String target) {
      return new Planned(kind, kind, target, null, null, null, null, null, null, null);
    }

    Candidate candidate(
        String status,
        BigDecimal delta,
        BigDecimal percent,
        SpecUpCost cost,
        BigDecimal efficiency,
        CombatPowerReasons.Reason reason,
        String detail) {
      return new Candidate(
          id,
          kind,
          target,
          from,
          to,
          icon,
          grade,
          skillName,
          null,
          change,
          status,
          delta,
          percent,
          cost,
          efficiency,
          reason == null ? null : reason.code(),
          reason == null ? null : reason.text(),
          detail,
          emptySlot,
          baseAttackPctFrom,
          baseAttackPctTo,
          null,
          null,
          gemType,
          null,
          null,
          null,
          null);
    }
  }
}
