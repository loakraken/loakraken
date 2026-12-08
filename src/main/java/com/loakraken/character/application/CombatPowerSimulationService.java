package com.loakraken.character.application;

import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterPosition;
import com.loakraken.character.domain.CombatPowerArkGridModel;
import com.loakraken.character.domain.CombatPowerBraceletModel;
import com.loakraken.character.domain.CombatPowerEquipmentModel;
import com.loakraken.character.domain.CombatPowerGemModel;
import com.loakraken.character.domain.CombatPowerPolishModel;
import com.loakraken.character.domain.CombatPowerPolishValues;
import com.loakraken.character.domain.CombatPowerReasons;
import com.loakraken.character.domain.CombatPowerRefineModel;
import com.loakraken.common.api.BusinessException;
import com.loakraken.common.api.ErrorCode;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 전투력 시뮬레이터(계약 v0, A단계). 응답 모양은 OpenAPI가 기준이다.
 *
 * <p><b>공식 API를 부르지 않는다</b>: 캐릭터 캐시만 읽고, 없으면 CHARACTER_NOT_CACHED(404)다. 바꾼 항목(changes)을 검증하고 순서대로
 * 합친다. 처리정지 목록 캐릭터는 캐시가 없을 때와 같은 404다. 전투력 계산식은 계산 검증의 비교 기준 실측 대조(Q1·Q2)로 항목별로 확정되기 전까지 그 항목을
 * UNSUPPORTED로 값 없이 낸다(추정 금지).
 *
 * <p>B단계(#243): 보석(GEM_LEVEL·GEM_LEVEL_ALL)을 계산한다({@link CombatPowerGemModel}). after = before ×
 * 모델(바뀐 세팅) / 모델(현재 세팅)이고, contributions[].delta는 순서대로 적용한 누적 전투력을 소수 둘째 자리로 반올림한 값의 차이라 합이 delta와
 * 같다.
 */
@Service
public class CombatPowerSimulationService {
  public static final String RULE_VERSION =
      com.loakraken.common.api.EfficiencyRuleVersions.COMBAT_POWER_SIM;
  private static final MathContext MATH = MathContext.DECIMAL64;
  private static final String GEM_BASIS =
      "보석 레벨별 배수와 기본 공격력 %(보석·스톤 레벨 보너스·완갑 추가 효과, 공식 툴팁)로 바뀐 비율을 공식 전투력에 곱했어요.";
  private static final String NO_OFFICIAL_BASIS = "공식 전투력이 없어 계산하지 않아요.";
  private static final String WEAPON_QUALITY_BASIS =
      "무기 품질의 추가 피해(10 + 20 × (품질/100)²) 배수 비율을 공식 전투력에 곱했어요.";
  private static final String ARMOR_QUALITY_BASIS = "방어구 품질은 체력에만 붙어 전투력이 바뀌지 않아요.";
  private static final String ENGRAVING_BASIS = "각인 효과(공식 각인 설명값)의 배수 비율을 공식 전투력에 곱했어요.";
  private static final String LEVEL_UNCONFIRMED_BASIS = "이 레벨 조합의 각인 수치를 아직 확인하지 않아 계산하지 않았어요.";
  private static final Set<String> GRADES = Set.of("LOW", "MID", "HIGH");
  private static final List<String> CORE_GRADES = List.of("영웅", "전설", "유물", "고대");
  private static final Set<String> WEAPON_ARMOR = Set.of("무기", "투구", "상의", "하의", "장갑", "어깨");
  private static final List<String> ARM_GUARD_GRADES = List.of("영웅", "전설", "유물", "고대");
  private static final String ARM_GUARD_BASIS =
      "팔 보호구 단계표(무기 공격력·주스탯·기본 공격력)와 등급 추가 효과(기본 공격력 %)로 기본 공격력을 다시 계산한 비율을 공식 전투력에 곱했어요(펫 효과(힘민지 +1%)는 있다고 가정).";
  private static final String REFINE_BASIS =
      "재련 단계의 주스탯·무기 공격력 변화로 기본 공격력을 다시 계산한 비율을 공식 전투력에 곱했어요(펫 효과(힘민지 +1%)는 있다고 가정).";
  private static final String POLISH_BASIS =
      "연마 줄마다 독립 배수(공격력·추가 피해·적에게 주는 피해·치명타)와 무기 공격력(재련과 같은 무기 공격력 항)을 바꾼 비율을 공식 전투력에 곱했어요.";
  private static final String BRACELET_BASIS =
      "팔찌 옵션의 전투력 배수(특수 옵션 계수·전투 특성 0.03%/점·고정 무기 공격력)를 바꾼 비율을 공식 전투력에 곱했어요.";

  /** 서포터 전투력은 케어 + 버프로 식이 다르다(계산 검증 #331). 서포터 모델 구현 전에는 딜러 식을 쓰지 않는다(PM-백엔드 P0 10-11 20:23). */
  public static final String SUPPORTER_BASIS = CombatPowerReasons.SUPPORTER_MODEL_PENDING.text();

  public static final String ROLE_UNKNOWN_BASIS = CombatPowerReasons.ROLE_UNKNOWN.text();

  /**
   * 방어구 재련·상급 재련의 전투력 Δ는 계산하지 않는다(P0 핫픽스 11-09): 같은 시점 공식 전투력과 비교한 실측에서 우리 값이 실제의 약 0.66배였다(주 스탯 배수
   * 경로). 스펙업 목록·추천 순서·시뮬레이터 모두 이 이유로 UNSUPPORTED(기존 코드 MODEL_UNCONFIRMED). 무기 재련·상급 재련은 그대로.
   */
  static final String ARMOR_REFINE_UNCONFIRMED = "방어구 재련·상급 재련의 전투력 계산식을 아직 확인하고 있어 계산하지 않았어요.";

  /** 팔 보호구(완갑)도 같은 주 스탯 경로라 확인 전까지 계산하지 않는다(P0 핫픽스 11-09). */
  static final String ARM_GUARD_UNCONFIRMED = "팔 보호구 재련의 전투력 계산식을 아직 확인하고 있어 계산하지 않았어요.";

  /** 팔찌 힘·민첩·지능 줄도 같은 주 스탯 → 전투력 경로라 확인 전까지 계산하지 않는다(PM 총괄 11-09, 시뮬레이터 공개 전). */
  static final String BRACELET_MAIN_STAT_UNCONFIRMED =
      "팔찌 힘·민첩·지능 줄의 전투력 계산식을 아직 확인하고 있어 계산하지 않았어요.";

  private static final String UNSUPPORTED_BASIS = "이 항목의 전투력 계산식을 아직 확인하고 있어 계산하지 않았어요.";
  private static final String ARK_GRID_BASIS =
      "아크 그리드 코어 배수(1 + 코어 계수/100, 코어 계열·포인트 구간·등급 상한, 고대 17P 이상 +1.0%p)의 비율을 공식 전투력에 곱했어요.";

  private final CharacterCache cache;
  private final CharacterPublicSummaryPort stored;
  private final CombatPowerGemModel.Coefficients gemCoefficients;
  private final CombatPowerEquipmentModel.Coefficients equipmentCoefficients;
  private final CombatPowerPolishValues polishValues;
  private final CombatPowerRefineModel.Coefficients refineCoefficients;
  private final CombatPowerBraceletModel.Coefficients braceletCoefficients;
  private final CombatPowerArkGridModel.Coefficients arkGridCoefficients;
  private final com.loakraken.character.domain.CombatPowerArkPassiveModel.Coefficients
      arkPassiveCoefficients;

  /** 방어구 재련·상급 재련·완갑 전투력 문(spec-up.armor-cp-gate.enabled, 기본 꺼짐). */
  private final ArmorCpGate armorGate;

  /** 문 밖(|r| > 0.10%)일 때의 이유(코드 ARMOR_CP_RESIDUAL_HIGH, 웹 문구와 같은 해요체, PM-프론트 11-21). */
  static final String ARMOR_CP_RESIDUAL_HIGH =
      com.loakraken.character.domain.CombatPowerReasons.ARMOR_CP_RESIDUAL_HIGH.text();

  public CombatPowerSimulationService(
      CharacterCache cache,
      CharacterPublicSummaryPort stored,
      CombatPowerGemModel.Coefficients gemCoefficients,
      CombatPowerEquipmentModel.Coefficients equipmentCoefficients,
      CombatPowerPolishValues polishValues,
      CombatPowerRefineModel.Coefficients refineCoefficients,
      CombatPowerBraceletModel.Coefficients braceletCoefficients,
      CombatPowerArkGridModel.Coefficients arkGridCoefficients,
      com.loakraken.character.domain.CombatPowerArkPassiveModel.Coefficients arkPassiveCoefficients,
      ArmorCpGate armorGate) {
    this.armorGate = armorGate;
    this.cache = cache;
    this.stored = stored;
    this.gemCoefficients = gemCoefficients;
    this.equipmentCoefficients = equipmentCoefficients;
    this.polishValues = polishValues;
    this.refineCoefficients = refineCoefficients;
    this.braceletCoefficients = braceletCoefficients;
    this.arkGridCoefficients = arkGridCoefficients;
    this.arkPassiveCoefficients = arkPassiveCoefficients;
  }

  public enum Kind {
    GEM_LEVEL_ALL,
    GEM_LEVEL,
    EQUIPMENT_REFINE,
    EQUIPMENT_ADVANCED_REFINE,
    EQUIPMENT_QUALITY,
    POLISH,
    BRACELET_EFFECT,
    ENGRAVING_LEVEL,
    STONE_ENGRAVING,
    ARK_PASSIVE_POINT,
    ARK_GRID_CORE,
    ARM_GUARD,
    ARK_GRID_GEM,
    AVATAR_GRADE
  }

  /** 아크 그리드 젬 교체의 새 젬(M49 G1): 젬 종류(안정·견고·불변·침식·왜곡·붕괴), 의지력 효율, 옵션 두 줄. 포인트는 Change.point. */
  public record GemSwap(String gemType, Integer willEfficiency, List<GemOption> effects) {}

  /** 젬 옵션 한 줄(이름·레벨 1~5). */
  public record GemOption(String name, Integer level) {}

  /** 바꾼 항목 하나. kind마다 쓰는 필드가 다르다(계약 문서 2절). */
  public record Change(
      Kind kind,
      Integer slot,
      Integer index,
      Integer line,
      Integer level,
      Integer refine,
      Integer quality,
      String option,
      String grade,
      String name,
      String tree,
      Integer points,
      Integer slotIndex,
      Integer point,
      Integer karmaLevel,
      GemSwap gem,
      Integer karmaRank,
      String part) {
    /** 아바타 부위(part)가 없는 변경(AVATAR_GRADE가 아닌 모든 종류). */
    public Change(
        Kind kind,
        Integer slot,
        Integer index,
        Integer line,
        Integer level,
        Integer refine,
        Integer quality,
        String option,
        String grade,
        String name,
        String tree,
        Integer points,
        Integer slotIndex,
        Integer point,
        Integer karmaLevel,
        GemSwap gem,
        Integer karmaRank) {
      this(
          kind,
          slot,
          index,
          line,
          level,
          refine,
          quality,
          option,
          grade,
          name,
          tree,
          points,
          slotIndex,
          point,
          karmaLevel,
          gem,
          karmaRank,
          null);
    }

    /** 카르마 랭크가 없는 변경(젬 교체 포함). */
    public Change(
        Kind kind,
        Integer slot,
        Integer index,
        Integer line,
        Integer level,
        Integer refine,
        Integer quality,
        String option,
        String grade,
        String name,
        String tree,
        Integer points,
        Integer slotIndex,
        Integer point,
        Integer karmaLevel,
        GemSwap gem) {
      this(
          kind,
          slot,
          index,
          line,
          level,
          refine,
          quality,
          option,
          grade,
          name,
          tree,
          points,
          slotIndex,
          point,
          karmaLevel,
          gem,
          null);
    }

    /** 젬 교체가 아닌 변경(깨달음 카르마 레벨 포함). */
    public Change(
        Kind kind,
        Integer slot,
        Integer index,
        Integer line,
        Integer level,
        Integer refine,
        Integer quality,
        String option,
        String grade,
        String name,
        String tree,
        Integer points,
        Integer slotIndex,
        Integer point,
        Integer karmaLevel) {
      this(
          kind,
          slot,
          index,
          line,
          level,
          refine,
          quality,
          option,
          grade,
          name,
          tree,
          points,
          slotIndex,
          point,
          karmaLevel,
          null,
          null);
    }

    /** karmaLevel 없는 변경(깨달음 카르마 레벨 바꾸기가 아닌 모든 종류). */
    public Change(
        Kind kind,
        Integer slot,
        Integer index,
        Integer line,
        Integer level,
        Integer refine,
        Integer quality,
        String option,
        String grade,
        String name,
        String tree,
        Integer points,
        Integer slotIndex,
        Integer point) {
      this(
          kind, slot, index, line, level, refine, quality, option, grade, name, tree, points,
          slotIndex, point, null);
    }
  }

  public enum Status {
    OK,
    UNSUPPORTED
  }

  public record Contribution(
      String kind,
      String target,
      String from,
      String to,
      BigDecimal delta,
      Status status,
      String basis,
      String reasonCode,
      boolean modelValue) {
    /** 모델값 표시 없는 줄(공식·두 곳 이상 근거). */
    public Contribution(
        String kind,
        String target,
        String from,
        String to,
        BigDecimal delta,
        Status status,
        String basis,
        String reasonCode) {
      this(kind, target, from, to, delta, status, basis, reasonCode, false);
    }
  }

  public record Result(
      String characterName,
      Instant fetchedAt,
      BigDecimal before,
      BigDecimal modelBefore,
      BigDecimal after,
      BigDecimal delta,
      BigDecimal deltaPercent,
      boolean partial,
      List<Contribution> contributions,
      int unsupportedCount,
      List<String> assumptions) {}

  private static final List<String> ASSUMPTIONS =
      List.of(
          "현재 세팅은 마지막으로 불러온 캐릭터 정보를 기준으로 해요.",
          "before는 공식 전투력이에요. 계산식이 확정된 항목만 after에 반영하고, 나머지는 UNSUPPORTED로 값 없이 알려요.",
          "계산한 항목은 순서대로 적용해요. contributions[].delta의 합은 delta와 같아요.");

  private CombatPowerGuard guard;

  /** 2부 대비 막기(계약 2026-11-28). 손으로 만든 시험 객체에는 없다(막지 않음). */
  @org.springframework.beans.factory.annotation.Autowired
  void guard(CombatPowerGuard guard) {
    this.guard = guard;
  }

  /** 공개 시뮬레이터·전투력 기여의 막기: 막으면 고정 문장, 아니면 null. 스펙업·랭킹이 쓰는 내부 시뮬레이션은 각자 화면 스위치로 막는다. */
  private String simulatorBlock(CharacterResult result) {
    return guard != null && guard.blocks(result, CombatPowerGuard.Surface.SIMULATOR)
        ? CombatPowerGuard.sentence()
        : null;
  }

  /**
   * 공개 시뮬레이터(#300). 막으면 모든 행이 GAME_UPDATE_UNSUPPORTED이고 after = before, delta = 0(계산하지 않은 요청과 같은
   * 모양).
   */
  public Result simulate(String characterName, List<Change> changes) {
    var result = snapshot(characterName);
    var blocked = simulatorBlock(result);
    // 막으면 바꿀 대상을 읽거나 모델을 만들기 전에 끝낸다(코덱스 P2: 바뀐 원문에서 대상 칸을 못 찾으면 409가 나던 것).
    if (blocked != null) return blockedResult(result, changes, blocked);
    return simulate(result, models(result), changes, null);
  }

  /**
   * 막은 시뮬레이션: 요청 변경마다(같은 대상은 한 줄) UNSUPPORTED + GAME_UPDATE_UNSUPPORTED. 대상 이름·전후 값은 원문에서 읽지 않으므로
   * target은 요청 kind, from·to는 null. after·delta·deltaPercent null, before는 공식 값.
   */
  private Result blockedResult(CharacterResult result, List<Change> changes, String why) {
    var rows = new LinkedHashMap<String, Contribution>();
    for (var change : changes)
      rows.putIfAbsent(
          key(change),
          new Contribution(
              change.kind().name(),
              change.kind().name(),
              null,
              null,
              null,
              Status.UNSUPPORTED,
              why,
              CombatPowerReasons.classify(why).code(),
              false));
    var official = result.details().profile().combatPower();
    return new Result(
        result.details().profile().characterName(),
        result.fetchedAt(),
        official == null ? null : official.setScale(2, RoundingMode.HALF_UP),
        null,
        null,
        null,
        null,
        true,
        List.copyOf(rows.values()),
        rows.size(),
        ASSUMPTIONS);
  }

  /**
   * 시뮬레이션 표본 A(캐시)를 한 번 읽는다. 스펙업 가이드(#315)가 후보마다 {@link #simulate(CharacterResult, List)}를 부를 때 같은
   * 세팅을 쓰게 한다. 없으면 CHARACTER_NOT_CACHED다.
   */
  public CharacterResult snapshot(String characterName) {
    var name = new SearchCharacterCommand(characterName).characterName();
    CharacterResult result;
    try {
      result = cache.find(name).or(() -> cache.findArmory(name)).orElse(null);
    } catch (CharacterException exception) {
      result = null;
    }
    // 처리정지 목록이어도 캐시(공식 실시간 응답)로 계산한다. 저장하지 않는 메모리 계산이고, 404로 처리정지 여부를 드러내지 않는다(#363).
    if (result == null) throw new CharacterException(CharacterErrorCode.CHARACTER_NOT_CACHED);
    return result;
  }

  /** 장착 항목의 전투력 기여(#327): 그 항목을 뺐을 때 공식 전투력이 몇 % 줄어드는지. 지금은 팔찌만. */
  public record ContributionItem(
      String kind,
      String target,
      Status status,
      BigDecimal contributionPct,
      BigDecimal withoutCombatPower,
      String basis) {
    /** UNSUPPORTED 이유 코드(시뮬레이터·스펙업과 같은 코드). OK면 null. */
    public String reasonCode() {
      return status == Status.OK ? null : CombatPowerReasons.classify(basis).code();
    }
  }

  public record Contributions(
      String characterName,
      Instant fetchedAt,
      BigDecimal combatPower,
      List<ContributionItem> items) {}

  /** 전투력 기여 % = 1 − (빼고 난 전투력 / 지금 전투력)(PM 총괄 10-11 16:36). 공식 호출 없음. */
  public Contributions contributions(String characterName) {
    var result = snapshot(characterName);
    var loadout = result.details().loadout();
    var official = result.details().profile().combatPower();
    var before = official == null ? null : official.setScale(2, RoundingMode.HALF_UP);
    var blocked = simulatorBlock(result);
    // 막으면 모델을 만들기 전에 끝낸다(팔찌가 있으면 그 줄만 UNSUPPORTED + 코드).
    if (blocked != null) {
      boolean bracelet =
          loadout.equipment().stream().anyMatch(item -> item != null && "팔찌".equals(item.type()));
      return new Contributions(
          result.details().profile().characterName(),
          result.fetchedAt(),
          before,
          bracelet
              ? List.of(
                  new ContributionItem("BRACELET", "팔찌", Status.UNSUPPORTED, null, null, blocked))
              : List.of());
    }
    var gemModel = CombatPowerGemModel.of(gemCoefficients, loadout);
    var refineModel =
        CombatPowerRefineModel.of(
            refineCoefficients,
            loadout,
            result.details().profile().stats(),
            gemModel.currentBaseAttackPct());
    var braceletModel =
        CombatPowerBraceletModel.of(
            braceletCoefficients, loadout, result.details().profile().stats());
    var items = new ArrayList<ContributionItem>();
    var roleReason = roleReason(result);
    if (braceletModel != null)
      items.add(
          roleReason != null
              ? new ContributionItem("BRACELET", "팔찌", Status.UNSUPPORTED, null, null, roleReason)
              : braceletContribution(before, braceletModel, refineModel));
    return new Contributions(
        result.details().profile().characterName(), result.fetchedAt(), before, List.copyOf(items));
  }

  private static ContributionItem braceletContribution(
      BigDecimal before,
      CombatPowerBraceletModel.Model bracelet,
      CombatPowerRefineModel.Model refine) {
    if (before == null)
      return new ContributionItem(
          "BRACELET", "팔찌", Status.UNSUPPORTED, null, null, NO_OFFICIAL_BASIS);
    var without = bracelet.without();
    if (without == null) {
      var reason = bracelet.firstUnknown();
      return new ContributionItem(
          "BRACELET",
          "팔찌",
          Status.UNSUPPORTED,
          null,
          null,
          reason == null ? "전투 특성 합이나 도약 포인트를 읽지 못해 계산하지 않았어요." : reason);
    }
    var ratio = without.ratio();
    if (without.weaponFlatDelta().signum() != 0 || without.mainStatDelta().signum() != 0) {
      var weapon = refine.ratio(Map.of(), without.weaponFlatDelta(), without.mainStatDelta());
      if (weapon == null)
        return new ContributionItem(
            "BRACELET", "팔찌", Status.UNSUPPORTED, null, null, refine.unsupportedReason());
      ratio = ratio.multiply(weapon, MATH);
    }
    var after = before.multiply(ratio, MATH).setScale(2, RoundingMode.HALF_UP);
    var pct =
        BigDecimal.ONE
            .subtract(ratio, MATH)
            .multiply(BigDecimal.valueOf(100))
            .setScale(2, RoundingMode.HALF_UP);
    return new ContributionItem(
        "BRACELET", "팔찌", Status.OK, pct, after, "팔찌 효과를 모두 빼고 팔찌 도약 포인트도 뺀 전투력과 지금 전투력의 차이예요.");
  }

  /** 팔찌 효율(#345). percent는 지금 전투력이 팔찌를 뺀 전투력보다 몇 % 높은지, lines는 그 줄만 뺐을 때의 같은 값(팔찌 도약은 따로 한 줄). */
  public record BraceletEfficiency(
      BigDecimal percent,
      Status status,
      String reason,
      List<BraceletLineEfficiency> lines,
      String ruleVersion) {
    public String reasonCode() {
      return status == Status.OK ? null : CombatPowerReasons.classify(reason).code();
    }
  }

  public record BraceletLineEfficiency(
      String text, BigDecimal percent, Status status, String reason) {
    public String reasonCode() {
      return status == Status.OK ? null : CombatPowerReasons.classify(reason).code();
    }
  }

  /**
   * 캐릭터 응답의 팔찌 효율(#345, PM 총괄 10-11 21:21·21:46). 지금 전투력 ÷ 팔찌(효과 줄 전부 + 팔찌 도약)를 뺀 전투력 − 1이다. 전투력 기여
   * API는 1 − 뺀 ÷ 지금이라 값이 다르다(같은 모델, 표현만 다름). 줄별은 그 줄만 뺐을 때(전투 특성 줄은 T에서 그 줄만)이고 팔찌 도약은 따로 한 줄이다. 곱
   * 구조라 줄별 합은 전체 값과 같지 않다(줄별 값은 그 줄만 뺀 값). 시뮬레이터 플래그와 무관하고 공식 호출이 없다. 팔찌가 없으면 null.
   */
  public BraceletEfficiency braceletEfficiency(CharacterResult result) {
    return braceletEfficiency(result, null);
  }

  /** forcedReason이 있으면 모든 줄을 그 이유로 UNSUPPORTED로 낸다(2부 대비 막기, 검색 카드). 저장용 계산은 막지 않은 값을 쓴다. */
  public BraceletEfficiency braceletEfficiency(CharacterResult result, String forcedReason) {
    var loadout = result.details().loadout();
    var stats = result.details().profile().stats();
    var bracelet = CombatPowerBraceletModel.of(braceletCoefficients, loadout, stats);
    if (bracelet == null) return null;
    var leapText = bracelet.braceletLeap() > 0 ? "팔찌 도약 +" + bracelet.braceletLeap() : null;
    String blocked = forcedReason != null ? forcedReason : roleReason(result);
    if (blocked == null && result.details().profile().combatPower() == null)
      blocked = NO_OFFICIAL_BASIS;
    if (blocked != null) {
      var reason = blocked;
      var lines = new ArrayList<BraceletLineEfficiency>();
      for (var line : bracelet.lines())
        lines.add(new BraceletLineEfficiency(line.text(), null, Status.UNSUPPORTED, reason));
      if (leapText != null)
        lines.add(new BraceletLineEfficiency(leapText, null, Status.UNSUPPORTED, reason));
      return new BraceletEfficiency(
          null, Status.UNSUPPORTED, reason, List.copyOf(lines), RULE_VERSION);
    }
    var gemModel = CombatPowerGemModel.of(gemCoefficients, loadout);
    var refine =
        CombatPowerRefineModel.of(
            refineCoefficients, loadout, stats, gemModel.currentBaseAttackPct());
    var removed =
        CombatPowerBraceletModel.option(
            braceletCoefficients, CombatPowerBraceletModel.REMOVE, null);
    var lines = new ArrayList<BraceletLineEfficiency>();
    for (int i = 0; i < bracelet.lines().size(); i++) {
      var line = bracelet.lines().get(i);
      var reason = bracelet.cannotReplace(i, removed);
      var ratio = reason == null ? removalRatio(bracelet.factor(Map.of(i, removed)), refine) : null;
      if (reason == null && ratio == null) reason = refine.unsupportedReason();
      lines.add(
          ratio == null
              ? new BraceletLineEfficiency(line.text(), null, Status.UNSUPPORTED, reason)
              : new BraceletLineEfficiency(line.text(), efficiencyPct(ratio), Status.OK, null));
    }
    if (leapText != null) {
      var leap = bracelet.leapRatio();
      lines.add(
          leap == null
              ? new BraceletLineEfficiency(leapText, null, Status.UNSUPPORTED, LEAP_UNREAD)
              : new BraceletLineEfficiency(leapText, efficiencyPct(leap), Status.OK, null));
    }
    var total = removalRatio(bracelet.without(), refine);
    if (total == null) {
      var reason = bracelet.firstUnknown();
      if (reason == null) reason = refine.unsupportedReason();
      if (reason == null) reason = "전투 특성 합이나 도약 포인트를 읽지 못해 계산하지 않았어요.";
      return new BraceletEfficiency(
          null, Status.UNSUPPORTED, reason, List.copyOf(lines), RULE_VERSION);
    }
    return new BraceletEfficiency(
        efficiencyPct(total),
        Status.OK,
        "팔찌 효과를 모두 빼고 팔찌 도약 포인트도 뺀 전투력보다 지금 전투력이 몇 % 높은지예요.",
        List.copyOf(lines),
        RULE_VERSION);
  }

  private static final String LEAP_UNREAD = "도약 포인트 합을 읽지 못해 계산하지 않았어요.";
  private static final String LEAP = "도약";

  /** 도약 포인트 최대(고대 장비 18 + 전투 레벨 총합 40 + 랭크 총합 12, 공식 가이드 아크 패시브 2026-06-24). */
  static final int LEAP_MAX = 70;

  private static final String LEAP_BASIS =
      "도약 포인트 합의 전투력 배수(1 + 0.002 × 포인트)를 바꾼 비율을 공식 전투력에 곱했어요.";
  private static final String EVOLUTION = "진화";
  private static final String ENLIGHTENMENT = "깨달음";
  private static final String EVOLUTION_BASIS =
      "진화 포인트 합의 전투력 배수(1 + 0.0075 × (포인트 − 40), 40 이하는 1)를 바꾼 비율을 공식 전투력에 곱한 모델값이에요(40~140 사이 포인트당"
          + " 기울기는 한 곳에서만 확인).";
  private static final String ENLIGHTENMENT_BASIS =
      "깨달음 포인트 합의 전투력 배수(1 + 0.007 × 포인트, 100까지)를 바꾼 비율을 공식 전투력에 곱했어요. 101번째 포인트는 전투력이 없어요(캐릭터 사이 공식 전투력 대조).";
  private static final String ENLIGHTENMENT_OVER_REASON = "깨달음 포인트가 최대(101)를 넘는 값이라 계산하지 않았어요.";
  private static final String PASSIVE_UNREAD = "아크 패시브 포인트 합을 읽지 못해 계산하지 않았어요.";

  /**
   * 트리 포인트 합의 전투력 배수. 계산할 수 없으면(깨달음 최대 101 초과·모르는 트리) null. 깨달음 101번째 포인트는 계산하되 전투력이 없다(100까지만 센다).
   */
  private BigDecimal passiveFactor(String tree, int points) {
    if (LEAP.equals(tree))
      return BigDecimal.ONE.add(
          braceletCoefficients.leapPerPoint().multiply(BigDecimal.valueOf(points), MATH), MATH);
    if (EVOLUTION.equals(tree))
      return com.loakraken.character.domain.CombatPowerArkPassiveModel.evolution(
          arkPassiveCoefficients, points);
    if (ENLIGHTENMENT.equals(tree))
      return com.loakraken.character.domain.CombatPowerArkPassiveModel.enlightenment(
          arkPassiveCoefficients, points);
    return null;
  }

  /** 팔찌 변화의 전투력 비(W·S 항은 재련 모델로). 계산할 수 없으면 null. */
  private static BigDecimal removalRatio(
      CombatPowerBraceletModel.Factor factor, CombatPowerRefineModel.Model refine) {
    if (factor == null) return null;
    var ratio = factor.ratio();
    if (factor.weaponFlatDelta().signum() != 0 || factor.mainStatDelta().signum() != 0) {
      var weapon = refine.ratio(Map.of(), factor.weaponFlatDelta(), factor.mainStatDelta());
      if (weapon == null) return null;
      ratio = ratio.multiply(weapon, MATH);
    }
    return ratio;
  }

  /** 뺀 전투력 ÷ 지금 = ratio일 때 지금이 뺀 쪽보다 몇 % 높은지(지금 ÷ 뺀 − 1, PM 총괄 10-11 21:46). */
  private static BigDecimal efficiencyPct(BigDecimal ratio) {
    return BigDecimal.ONE
        .divide(ratio, MATH)
        .subtract(BigDecimal.ONE, MATH)
        .multiply(BigDecimal.valueOf(100))
        .setScale(2, RoundingMode.HALF_UP);
  }

  /** 딜러가 아니면(서포터·판정 불가) 계산하지 않는 이유. 딜러면 null. 판정은 깨달음 노드(CharacterPosition). */
  public static String roleReason(CharacterResult result) {
    var profile = result.details().profile();
    var role =
        CharacterPosition.judge(profile.className(), result.details().loadout().arkPassive())
            .role();
    if (role == CharacterPosition.Role.DEALER) return null;
    return role == CharacterPosition.Role.SUPPORT ? SUPPORTER_BASIS : ROLE_UNKNOWN_BASIS;
  }

  /** 이미 읽은 캐릭터로 시뮬레이션한다(공식 호출 없음). */
  public Result simulate(CharacterResult result, List<Change> changes) {
    return simulate(result, models(result), changes);
  }

  /**
   * 한 캐릭터 캐시의 계산 모델(보석·재련·팔찌). 캐릭터 캐시에서만 만들고 바꾸지 않으므로, 같은 캐시로 후보 여럿을 잴 때(스펙업 목록) 요청마다 한 번 만들어 나눠
   * 쓴다.
   */
  public record Models(
      CombatPowerGemModel.Model gem,
      CombatPowerRefineModel.Model refine,
      CombatPowerBraceletModel.Model bracelet,
      GemRatios gemRatios,
      Ratios ratios) {
    /** 보석 비 기억은 언제나 이 보석 모델의 것이다(다른 모델의 기억이 오면 새로 만든다). 전투력 비 기억도 이 세 모델의 것이다. */
    public Models {
      if (gemRatios == null || gemRatios.model() != gem) gemRatios = new GemRatios(gem);
      if (ratios == null || !ratios.of(gem, refine, bracelet))
        ratios = new Ratios(gem, refine, bracelet);
    }

    public Models(
        CombatPowerGemModel.Model gem,
        CombatPowerRefineModel.Model refine,
        CombatPowerBraceletModel.Model bracelet) {
      this(gem, refine, bracelet, null, null);
    }
  }

  /**
   * 계산 모델 하나의 단계 기억(PM 총괄 12-08 컷 2, 계산 시간). 추천 순서·목표 경로는 후보마다 지금까지 고른 단계를 처음부터 다시 재므로, 같은 앞 단계를
   * 후보마다 다시 계산했다. 한 단계의 결과(다음 상태, 스톤 이유, 전투력 비)는 앞 상태, 변경의 효과(Effect: 값으로 비교하는 기록), 이 계산 모델, 캐릭터
   * 장비(지금 각인·무기 추가 피해)만 읽는다. 그래서 열쇠는 (앞 상태 번호, 효과)다: 앞 상태 번호는 빈 상태(0)에서 같은 단계들을 거쳐 온 상태마다 기억이 매긴
   * 번호라, 같은 번호면 같은 상태다. 상태 전체를 해시하거나 비교하지 않는다(상태로 찾던 첫 방식은 그 비용으로 짧은 경로가 느려졌다). 처음 쓴 장비(loadout)와
   * 다른 장비로 부르거나 장비가 없으면(null) 기억을 쓰지 않고 계산한다.
   *
   * <p>요청 하나 안에서만 쓴다(GemRatios와 같다). 한도(CAP)까지만 넣고, 그 뒤 단계는 번호 없이(-1) 계산한다. 번호 없는 상태에서 이어지는 단계도 기억을
   * 쓰지 않는다(재는 중에 지우지 않음). 여러 스레드에서 써도 된다. 다만 여러 스레드가 동시에 넣으면 한도를 스레드 수만큼 넘을 수 있다(지금은 요청 하나를 한 스레드로
   * 계산한다). 시험은 checked()로 만든 기억으로 꺼낼 때마다 다시 계산해 같은지 본다.
   */
  public static final class Ratios {
    /** 요청 하나에서 기억하는 단계 수의 한도. */
    public static final int CAP = 10_000;

    /** 빈 상태의 번호. */
    static final int ROOT = 0;

    /** 한 단계의 결과. node는 다음 상태의 번호(기억하지 않았으면 -1), reason은 스톤 이유, ratio는 비(이유가 있거나 계산할 수 없으면 null). */
    record Step(int node, Object state, String reason, BigDecimal ratio) {
      Step numbered(int number) {
        return new Step(number, state, reason, ratio);
      }

      boolean sameAs(Step other) {
        return state.equals(other.state)
            && java.util.Objects.equals(reason, other.reason)
            && java.util.Objects.equals(ratio, other.ratio);
      }
    }

    private record StepKey(int parent, Object effect) {}

    private final int cap;
    private final boolean check;
    private final CombatPowerGemModel.Model gem;
    private final CombatPowerRefineModel.Model refine;
    private final CombatPowerBraceletModel.Model bracelet;
    private final java.util.concurrent.ConcurrentHashMap<StepKey, Step> steps =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicReference<Object> owner =
        new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicInteger nodes =
        new java.util.concurrent.atomic.AtomicInteger(ROOT);
    private final java.util.concurrent.atomic.AtomicInteger computed =
        new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger hits =
        new java.util.concurrent.atomic.AtomicInteger();

    private Ratios(
        CombatPowerGemModel.Model gem,
        CombatPowerRefineModel.Model refine,
        CombatPowerBraceletModel.Model bracelet) {
      this(gem, refine, bracelet, CAP, false);
    }

    Ratios(
        CombatPowerGemModel.Model gem,
        CombatPowerRefineModel.Model refine,
        CombatPowerBraceletModel.Model bracelet,
        int cap,
        boolean check) {
      this.cap = cap;
      this.check = check;
      this.gem = gem;
      this.refine = refine;
      this.bracelet = bracelet;
    }

    /** 시험용: 기억에서 꺼낼 때마다 다시 계산해, 기억한 결과와 다르면 IllegalStateException. */
    public static Ratios checked(
        CombatPowerGemModel.Model gem,
        CombatPowerRefineModel.Model refine,
        CombatPowerBraceletModel.Model bracelet) {
      return new Ratios(gem, refine, bracelet, CAP, true);
    }

    private boolean of(
        CombatPowerGemModel.Model gem,
        CombatPowerRefineModel.Model refine,
        CombatPowerBraceletModel.Model bracelet) {
      return this.gem == gem && this.refine == refine && this.bracelet == bracelet;
    }

    /** 앞 상태 parent에서 효과 effect를 적용한 단계(같은 장비·같은 앞 상태 번호·같은 효과면 처음 계산한 결과). */
    Step step(
        Object loadout, int parent, Object effect, java.util.function.Supplier<Step> compute) {
      if (loadout == null
          || parent < 0
          || (!owner.compareAndSet(null, loadout) && owner.get() != loadout)) {
        computed.incrementAndGet();
        return compute.get().numbered(-1);
      }
      var key = new StepKey(parent, effect);
      var held = steps.get(key);
      if (held != null) {
        hits.incrementAndGet();
        if (check && !compute.get().sameAs(held))
          throw new IllegalStateException("단계 기억이 다시 계산한 결과와 다르다: " + effect);
        return held;
      }
      computed.incrementAndGet();
      var made = compute.get();
      if (steps.size() >= cap) return made.numbered(-1);
      var numbered = made.numbered(nodes.incrementAndGet());
      var raced = steps.putIfAbsent(key, numbered);
      return raced != null ? raced : numbered;
    }

    /** 단계를 실제로 계산한 횟수. */
    public int computed() {
      return computed.get();
    }

    /** 기억에서 꺼낸 횟수. */
    public int hits() {
      return hits.get();
    }

    /** 기억한 단계 수. */
    public int size() {
      return steps.size();
    }
  }

  /**
   * 보석 모델 하나의 전투력 비 기억(PM 총괄 12-06 (b), 계산 시간). 비는 보석 모델(바꾸지 않는 기록: 칸·티어 표·보석 밖 기본 공격력·이유)과 칸별 레벨만
   * 읽는다. 레벨은 도는 순서대로 곱하며 반올림하므로, 키는 레벨 맵 내용이 아니라 도는 순서대로의 (칸, 레벨) 목록이다. 같은 모델·같은 키면 값이 같아, 후보 여럿을 잴
   * 때 같은 보석 상태의 비를 다시 계산하지 않는다. 계산 모델(Models)마다 하나이고 여러 스레드에서 써도 된다.
   *
   * <p>요청 하나 안에서만 쓴다: 기억에는 크기 한도가 없으므로, 이 기억이 붙은 Models를 요청 사이에 캐시하면 안 된다(코드 리뷰 #1369 P3).
   */
  public static final class GemRatios {
    private final CombatPowerGemModel.Model model;
    private final java.util.concurrent.ConcurrentHashMap<
            List<Map.Entry<Integer, Integer>>, java.util.Optional<BigDecimal>>
        memo = new java.util.concurrent.ConcurrentHashMap<>();

    public GemRatios(CombatPowerGemModel.Model model) {
      this.model = model;
    }

    public CombatPowerGemModel.Model model() {
      return model;
    }

    /** model().ratio(levels)와 같은 값(계산할 수 없으면 null). */
    public BigDecimal ratio(Map<Integer, Integer> levels) {
      var key = new ArrayList<Map.Entry<Integer, Integer>>(levels.size());
      for (var entry : levels.entrySet())
        key.add(new java.util.AbstractMap.SimpleImmutableEntry<>(entry.getKey(), entry.getValue()));
      return memo.computeIfAbsent(
              key, ignored -> java.util.Optional.ofNullable(model.ratio(levels)))
          .orElse(null);
    }
  }

  public Models models(CharacterResult result) {
    var loadout = result.details().loadout();
    var gemModel = CombatPowerGemModel.of(gemCoefficients, loadout);
    var refineModel =
        CombatPowerRefineModel.of(
            refineCoefficients,
            loadout,
            result.details().profile().stats(),
            gemModel.currentBaseAttackPct());
    var braceletModel =
        CombatPowerBraceletModel.of(
            braceletCoefficients, loadout, result.details().profile().stats());
    return new Models(gemModel, refineModel, braceletModel);
  }

  /** models는 같은 result로 만든 것이어야 한다(models(result)). */
  public Result simulate(CharacterResult result, Models models, List<Change> changes) {
    return simulate(result, models, changes, null);
  }

  /** forcedReason이 있으면 역할과 상관없이 모든 행을 그 이유로 UNSUPPORTED로 낸다(2부 대비 막기). */
  private Result simulate(
      CharacterResult result, Models models, List<Change> changes, String forcedReason) {
    var loadout = result.details().loadout();
    // 같은 대상은 뒤의 변경이 이긴다. 순서는 처음 나온 자리를 지킨다.
    var merged = new LinkedHashMap<String, Planned>();
    // 카르마 랭크는 같은 요청의 앞 변경 뒤 포인트·랭크에 더한다(계약 초안 2026-11-22 a).
    var run = new PassiveRun();
    checkAvatarChanges(changes, loadout);
    for (var change : changes)
      merged.put(
          key(change),
          describe(loadout, models.gem(), models.refine(), models.bracelet(), change, run));
    return compute(
        result,
        models.gemRatios(),
        models.ratios(),
        models.refine(),
        models.bracelet(),
        merged.values(),
        forcedReason);
  }

  /**
   * 스펙업 연마 후보의 장신구 바꾸기(공개 시뮬레이터 요청에는 없는 내부 계산). 장비 순번 index의 연마 줄을 lines(줄 순서, 툴팁 꼴 '이름 +값')로 바꾼다.
   * null 줄은 빠진 줄로 보고 전투력 몫 0(Δ크라켄 점수와 같은 목표 장신구: 지금 고정값 공격력·무기 공격력 줄이 빠진 매물, 규칙은
   * SpecUpScoreCandidates.swapLines). 지금 줄과 같은 줄은 바꾸지 않는다. 줄마다 POLISH 한 줄 교체와 같은 규칙(수치표 1680 고대만,
   * 확인하지 않은 계수는 계산하지 않음, 무기 공격력 줄은 재련 모델 W 항)이다. 줄 수가 지금과 다르거나, 목표를 만든 지금 줄(expected, 점수 입력)이 툴팁 줄과
   * 줄마다 같지 않으면 계산하지 않는다(null). models는 같은 result로 만든 것(models(result)).
   */
  public Result simulatePolishSwap(
      CharacterResult result, Models models, int index, List<String> expected, List<String> lines) {
    var changes = polishSwapChanges(result, index, expected, lines);
    return changes == null ? null : simulate(result, models, changes);
  }

  /** POLISH 변경의 option: 점수 옵션이 없는 줄(전투력 몫 0). */
  public static final String POLISH_NONE = "NONE";

  static final String POLISH_NONE_TEXT = "점수 옵션 없는 줄";

  /**
   * 장신구 바꾸기(simulatePolishSwap과 같은 목표)를 공개 시뮬레이터 변경으로: 바뀌는 줄마다 POLISH(index, line, option, grade)
   * 하나, 빠진 줄은 option NONE. 이 목록을 시뮬레이터에 넣은 값이 simulatePolishSwap과 같다(스펙업 추천 순서 단계를 다시 잴 때 같은 값).
   * 바뀌는 줄이 먼저(이름 있는 옵션 → NONE). 점수 입력 줄이 툴팁 줄과 다르거나, 목표 줄이 연마 수치표에 없으면 null.
   */
  public List<Change> polishSwapChanges(
      CharacterResult result, int index, List<String> expected, List<String> lines) {
    return polishSwapChanges(result, index, expected, lines, false);
  }

  /**
   * allLines면 지금과 같은 줄도 변경으로 낸다(줄마다 하나, 장신구 전체를 다시 정함). 스펙업 추천 순서는 단계 changes를 차례로 이어 다시 재므로(같은 줄은
   * 뒤의 변경이 이김), 같은 장신구의 앞 단계가 바꾼 줄을 이 단계가 원래 값으로 되돌릴 때도 그 줄을 내야 한다(계산 검증 11-15 #951 HOLD).
   */
  public List<Change> polishSwapChanges(
      CharacterResult result,
      int index,
      List<String> expected,
      List<String> lines,
      boolean allLines) {
    if (polishSwapReject(result, index, expected, lines) != null) return null;
    var item = result.details().loadout().equipment().get(index);
    var current = item.detail().polishEffects();
    var named = new ArrayList<Change>();
    var none = new ArrayList<Change>();
    for (int line = 0; line < lines.size(); line++) {
      var now = current.get(line);
      var next = lines.get(line);
      if (!allLines && next != null && sameLine(next, now.name() + " " + now.value())) continue;
      if (next == null) {
        none.add(polishChange(index, line, POLISH_NONE, null));
        continue;
      }
      var target = polishTarget(item.type(), next);
      if (target == null) return null;
      named.add(polishChange(index, line, target[0], target[1]));
    }
    named.addAll(none);
    return List.copyOf(named);
  }

  /** 장신구 바꾸기를 계산하지 않는 까닭(polishSwapChanges가 null인 까닭 가운데 줄 짝 단계). 계산할 수 있으면 null. */
  public static final String POLISH_REJECT_LINE_MISMATCH = "line_mismatch";

  public static final String POLISH_REJECT_UNMAPPABLE = "unmappable";

  /**
   * polishSwapChanges가 줄 짝을 맞추기 전에 거르는 까닭: 장비·줄이 없으면 unmappable, 줄 수가 다르거나 점수 입력 줄이 툴팁 줄과 줄마다 같지
   * 않으면 line_mismatch(두 원문 파서가 갈라짐, 코드 리뷰 #945 P3·#949 P3). 거르지 않으면 null(목표 줄이 수치표에 없어 null일 수는
   * 있다).
   */
  public String polishSwapReject(
      CharacterResult result, int index, List<String> expected, List<String> lines) {
    var loadout = result.details().loadout();
    if (index < 0 || index >= loadout.equipment().size()) return POLISH_REJECT_UNMAPPABLE;
    var item = loadout.equipment().get(index);
    if (item == null || item.detail() == null || lines == null || expected == null)
      return POLISH_REJECT_UNMAPPABLE;
    var current = item.detail().polishEffects();
    if (current.size() != lines.size() || current.size() != expected.size())
      return POLISH_REJECT_LINE_MISMATCH;
    // 줄 짝은 순서로 맞추므로, 목표 줄을 만든 지금 줄(점수 입력)이 툴팁 줄과 줄마다 같아야 한다. 하나라도 다르면(두 원문 파서가 갈라짐) 틀린 Δ 대신 계산하지
    // 않는다(코드 리뷰 #945 P3).
    for (int line = 0; line < current.size(); line++) {
      var now = current.get(line);
      if (now == null || expected.get(line) == null) return POLISH_REJECT_LINE_MISMATCH;
      if (!sameLine(expected.get(line), now.name() + " " + now.value()))
        return POLISH_REJECT_LINE_MISMATCH;
    }
    return null;
  }

  private static Change polishChange(int index, int line, String option, String grade) {
    return new Change(
        Kind.POLISH,
        null,
        index,
        line,
        null,
        null,
        null,
        option,
        grade,
        null,
        null,
        null,
        null,
        null);
  }

  /** 툴팁 꼴 줄('이름 +값')의 POLISH option(% 옵션은 끝에 " %")과 등급(LOW·MID·HIGH). 수치표에 없으면 null. */
  private String[] polishTarget(String part, String text) {
    int split = text.lastIndexOf(" +");
    if (split <= 0) return null;
    var name = text.substring(0, split);
    var value = text.substring(split + 1);
    boolean percent = value.endsWith("%");
    for (var row : polishValues.options())
      if (row.option().equals(name) && row.percent() == percent && row.parts().contains(part)) {
        String grade =
            value.equals(row.low())
                ? "LOW"
                : value.equals(row.mid()) ? "MID" : value.equals(row.high()) ? "HIGH" : null;
        return grade == null ? null : new String[] {percent ? name + " %" : name, grade};
      }
    return null;
  }

  /** 같은 줄인지(빈칸·천 단위 쉼표 차이는 무시: 점수 입력 줄과 툴팁 줄의 표기 차이). */
  private static boolean sameLine(String a, String b) {
    return a.replaceAll("[\\s,]", "").equals(b.replaceAll("[\\s,]", ""));
  }

  private Result compute(
      CharacterResult result,
      GemRatios gemRatios,
      Ratios ratios,
      CombatPowerRefineModel.Model refineModel,
      CombatPowerBraceletModel.Model braceletModel,
      java.util.Collection<Planned> merged,
      String forcedReason) {
    var official = result.details().profile().combatPower();
    // 반올림은 서버에서 끝낸다(PM-프론트 18:31 (g)): 전투력 소수 둘째 자리, deltaPercent 소수 셋째 자리.
    var before = official == null ? null : official.setScale(2, RoundingMode.HALF_UP);
    var roleReason = forcedReason != null ? forcedReason : roleReason(result);
    // 코어의 젬 교체는 함께 계산하거나 함께 빼거나 둘 중 하나다. 미리 본 의지력·함께 계산은 그 코어의 교체 전부를 전제로 하므로, 차례로 계산하다 한 교체가
    // 빠지면(계산할 수 없음) 나머지만 남아 의지력이 모자란 상태가 OK로 나올 수 있다(코드 리뷰 재실행 #1083·#1109 P2). 빠진 교체가 있는 코어를 막고
    // 처음부터 다시 계산한다 — 코어 수만큼만 돈다.
    var gemBlocked = new LinkedHashMap<>(arkGemBlocked(merged));
    while (true) {
      var pass =
          pass(
              result,
              gemRatios,
              ratios,
              refineModel,
              braceletModel,
              merged,
              before,
              roleReason,
              gemBlocked);
      if (pass.failedGemCores().isEmpty()) {
        var running = pass.running();
        var delta = before == null ? null : running.subtract(before);
        // 2부 대비 막기(계산 검증 P3, PM 총괄 02:58): 막으면 after·delta·deltaPercent는 0이 아니라 null(계산하지 않음).
        // before는 공식 값이라 그대로. 역할로 막힌 서포터·판정 불가도 같다(PM 총괄 12-08 04:23): 공식 값을 after로, 0.00을 delta로
        // 내면
        // '예상 전투력'·'변화 없음'으로 읽힌다.
        boolean blocked = roleReason != null;
        return new Result(
            result.details().profile().characterName(),
            result.fetchedAt(),
            before,
            null,
            blocked ? null : running,
            blocked ? null : delta,
            blocked || before == null || before.signum() == 0
                ? null
                : delta.multiply(BigDecimal.valueOf(100)).divide(before, 3, RoundingMode.HALF_UP),
            pass.unsupported() > 0,
            List.copyOf(pass.contributions()),
            pass.unsupported(),
            ASSUMPTIONS);
      }
      for (var core : pass.failedGemCores()) gemBlocked.put(core, ARK_GRID_GEM_CORE_PARTIAL);
    }
  }

  private static final String ARK_GRID_GEM_CORE_PARTIAL =
      "같은 코어의 젬 교체 가운데 계산할 수 없는 것이 있어 그 코어의 교체는 모두 계산하지 않았어요(의지력은 코어의 교체 전부를 함께 봐요).";

  /** 차례로 한 번 계산한 결과. failedGemCores: 막히지 않았는데 계산 중 빠진 젬 교체가 있는 코어(index). */
  private record Pass(
      BigDecimal running,
      List<Contribution> contributions,
      int unsupported,
      java.util.Set<Integer> failedGemCores) {}

  private Pass pass(
      CharacterResult result,
      GemRatios gemRatios,
      Ratios ratios,
      CombatPowerRefineModel.Model refineModel,
      CombatPowerBraceletModel.Model braceletModel,
      java.util.Collection<Planned> merged,
      BigDecimal before,
      String roleReason,
      Map<Integer, String> gemBlocked) {
    var loadout = result.details().loadout();
    var engravings = currentEngravings(loadout);
    var weaponAddDamage = CombatPowerEquipmentModel.currentWeaponAddDamage(weaponDetail(loadout));
    var state =
        new State(
            Map.of(), null, Map.of(), Map.of(), Map.of(), null, Map.of(), Map.of(), Map.of(), null,
            Map.of(), Map.of());
    int node = Ratios.ROOT;
    var running = before;
    var contributions = new ArrayList<Contribution>();
    int unsupported = 0;
    var failedGemCores = new java.util.LinkedHashSet<Integer>();
    for (var planned : merged) {
      String reason = roleReason != null ? roleReason : planned.reason();
      if (reason == null && planned.effect() instanceof ArkGridGemEffect gem)
        reason = gemBlocked.get(gem.core().index());
      if (roleReason == null) {
        var hold = heldReason(loadout, braceletModel, planned);
        // 방어구 재련·상급 재련·완갑: 문이 열린 스냅샷이면 계산하고, r이 크면 그 이유로 닫는다(스위치가 꺼져 있으면 지금처럼).
        if (hold != null && armorClosed(loadout, planned.change()))
          hold =
              switch (armorGate.state(result)) {
                case OPEN -> null;
                case RESIDUAL_HIGH -> ARMOR_CP_RESIDUAL_HIGH;
                case DISABLED, UNAVAILABLE -> hold;
              };
        if (hold != null) reason = hold;
      }
      if (planned.effect() != null && reason == null) {
        if (before == null) reason = NO_OFFICIAL_BASIS;
        else {
          var from = state;
          var step =
              ratios.step(
                  loadout,
                  node,
                  planned.effect(),
                  () -> {
                    var made = from.apply(planned.effect(), engravings);
                    var why = stoneBonusReason(loadout, engravings, made);
                    return new Ratios.Step(
                        -1,
                        made,
                        why,
                        why == null
                            ? ratio(
                                gemRatios,
                                refineModel,
                                braceletModel,
                                engravings,
                                weaponAddDamage,
                                made)
                            : null);
                  });
          var next = (State) step.state();
          reason = step.reason();
          var ratio = step.ratio();
          // 아바타 등급이 S·W 단계와 함께여서 재련 모델로 계산하는데 그 모델이 계산하지 못하면 그 이유를 낸다.
          if (reason == null
              && ratio == null
              && planned.effect() instanceof AvatarGradeEffect
              && refineModel.unsupportedReason() != null) reason = refineModel.unsupportedReason();
          if (reason == null && ratio == null) reason = LEVEL_UNCONFIRMED_BASIS;
          if (reason == null) {
            state = next;
            node = step.node();
            var value = before.multiply(ratio, MATH).setScale(2, RoundingMode.HALF_UP);
            contributions.add(planned.ok(value.subtract(running), planned.basis()));
            running = value;
            continue;
          }
          // 막히지 않은 젬 교체가 계산 중에 빠졌다 — 그 코어를 막고 다시 계산한다(compute).
          if (planned.effect() instanceof ArkGridGemEffect gem)
            failedGemCores.add(gem.core().index());
        }
      }
      unsupported++;
      contributions.add(planned.unsupported(reason == null ? UNSUPPORTED_BASIS : reason));
    }
    return new Pass(running, contributions, unsupported, failedGemCores);
  }

  /** 계산할 수 있는 변경의 효과. 보석(칸 → 레벨), 무기 품질(새 추가 피해 %), 방어구 품질(배수 1), 각인(각인서·스톤 레벨, null은 그대로). */
  private sealed interface Effect {}

  private record GemEffect(Map<Integer, Integer> levels) implements Effect {}

  private record WeaponQualityEffect(BigDecimal addDamage) implements Effect {}

  private record NeutralEffect() implements Effect {}

  private record EngravingEffect(String name, Integer book, Integer stone) implements Effect {}

  /** 재련 단계(#319·#333): 장비 순번 → 새 일반·상급 단계(null이면 그대로). current는 지금 단계. */
  private record RefineEffect(
      int index, Integer level, Integer advanced, CombatPowerRefineModel.Target current)
      implements Effect {}

  /** 팔 보호구 단계·등급(#341). */
  private record ArmGuardEffect(CombatPowerRefineModel.ArmGuard target) implements Effect {}

  /** 아바타 부위 하나의 지금·바꾼 뒤 주스탯 %(비율). */
  private record AvatarPct(BigDecimal current, BigDecimal next) {}

  /** 아바타 등급(AVATAR_GRADE): 부위(공식 아바타 Type) → 지금·새 주스탯 %. mS가 Σ(새 − 지금)만큼 바뀐다. */
  private record AvatarGradeEffect(Map<String, AvatarPct> parts) implements Effect {}

  /** 장신구 연마 줄 교체(#325 모델): 장비 순번:줄 → 지금 줄과 바꾼 줄의 몫. */
  private record PolishEffect(
      String key, CombatPowerPolishModel.Line from, CombatPowerPolishModel.Line to)
      implements Effect {}

  /** 팔찌 효과 줄(#327): 줄 번호 → 새 줄(빼기 포함). */
  private record BraceletEffect(int line, CombatPowerBraceletModel.Line next) implements Effect {}

  /** 아크 패시브 트리(진화·깨달음·도약) 포인트 합: 지금 → 새 합. */
  private record PassiveEffect(String tree, int current, int next) implements Effect {}

  /** 깨달음 카르마 레벨: 지금 → 새 레벨. W 항의 무기 공격력 %가 레벨마다 karmaWeaponPctPerLevel만큼 바뀐다. */
  private record KarmaEffect(int current, int next) implements Effect {}

  /** 카르마 배수 종류(모델값, 계산 검증 M13 §3): 진화 랭크 × (1 + c·랭크), 도약 레벨 × (1 + c·레벨). */
  private enum KarmaFactor {
    EVOLUTION_RANK,
    LEAP_LEVEL
  }

  /** 진화 카르마 랭크·도약 카르마 레벨: 공식 값 → 새 값(독립 배수). */
  private record KarmaFactorEffect(KarmaFactor factor, int current, int next) implements Effect {}

  /** 지금까지 적용한 카르마 변경(없으면 null 칸). */
  private record KarmaState(
      KarmaEffect enlightenment, KarmaFactorEffect evolutionRank, KarmaFactorEffect leapLevel) {
    static final KarmaState NONE = new KarmaState(null, null, null);

    KarmaState with(KarmaEffect next) {
      return new KarmaState(next, evolutionRank, leapLevel);
    }

    KarmaState with(KarmaFactorEffect next) {
      return next.factor() == KarmaFactor.EVOLUTION_RANK
          ? new KarmaState(enlightenment, next, leapLevel)
          : new KarmaState(enlightenment, evolutionRank, next);
    }
  }

  /** 아크 그리드 코어(slotIndex) 등급·포인트: 지금·바꾼 뒤 코어 계수 C(%). */
  private record ArkGridCoreEffect(int slot, BigDecimal nowPct, BigDecimal nextPct)
      implements Effect {}

  /**
   * 아크 그리드 젬 교체(M49 G1): 코어(공식 Slots 한 칸)의 젬 하나를 새 포인트·옵션 두 줄로 바꾼다. 같은 요청의 교체는 계산할 때 함께 다시 더한다(옵션
   * 레벨은 이름별 합, 코어 포인트는 코어별 합).
   */
  private record ArkGridGemEffect(
      CharacterLoadout.GridSlot core,
      CharacterLoadout.GridGem old,
      int point,
      Map<String, Integer> options,
      List<CharacterLoadout.GridEffect> officialEffects,
      int required)
      implements Effect {
    /** 새 옵션은 이름 순서로 고정한다: 계산은 옵션 이름별 레벨을 넣은 순서대로 배수를 곱한다(State와 같은 이유). */
    ArkGridGemEffect {
      options = byKey(options);
    }

    String key() {
      return core.index() + ":" + old.index();
    }
  }

  /** 각인 하나의 각인서·스톤 레벨. */
  private record EngravingLevels(int book, int stone) {}

  /** byKey가 만드는 맵의 클래스(키 순서 TreeMap을 감싼 읽기 전용 맵). */
  private static final Class<?> BY_KEY =
      java.util.Collections.unmodifiableSortedMap(new java.util.TreeMap<String, Object>())
          .getClass();

  /**
   * 키 순서로 도는 읽기 전용 사본(null은 그대로). 이미 byKey로 만든 맵(앞 State에서 바뀌지 않은 맵)은 다시 만들지 않는다: 키 순서·내용이 같다(PM 총괄
   * 12-08 컷 2, 계산 시간).
   */
  @SuppressWarnings("unchecked")
  private static <K extends Comparable<? super K>, V> Map<K, V> byKey(Map<K, V> map) {
    if (map == null) return null;
    if (map.getClass() == BY_KEY && ((java.util.SortedMap<K, V>) map).comparator() == null)
      return map;
    return java.util.Collections.unmodifiableSortedMap(new java.util.TreeMap<>(map));
  }

  /** 지금까지 적용한 변경. 보석 칸 레벨, 무기 추가 피해 %(null이면 그대로), 각인별 레벨, 도약 포인트 합(null이면 그대로). */
  private record State(
      Map<Integer, Integer> gems,
      BigDecimal weaponAddDamage,
      Map<String, EngravingLevels> engravings,
      Map<Integer, CombatPowerRefineModel.Target> refines,
      Map<Integer, CombatPowerBraceletModel.Line> bracelet,
      CombatPowerRefineModel.ArmGuard armGuard,
      Map<String, PolishEffect> polish,
      Map<Integer, ArkGridCoreEffect> cores,
      Map<String, PassiveEffect> passives,
      KarmaState karma,
      Map<String, ArkGridGemEffect> arkGems,
      Map<String, AvatarPct> avatars) {
    /**
     * 맵은 키 순서로 고정한다(PM 총괄 12-06). 계산은 맵을 도는 순서대로 배수를 곱하고 곱할 때마다 반올림하므로, Map.copyOf처럼 도는 순서가 JVM마다
     * 다른 맵이면 같은 요청의 결과가 서버마다 마지막 자리에서 갈릴 수 있다.
     */
    State {
      gems = byKey(gems);
      engravings = byKey(engravings);
      refines = byKey(refines);
      bracelet = byKey(bracelet);
      polish = byKey(polish);
      cores = byKey(cores);
      passives = byKey(passives);
      arkGems = byKey(arkGems);
      avatars = byKey(avatars);
    }

    State apply(Effect effect, Map<String, CharacterLoadout.PassiveEngraving> currents) {
      return switch (effect) {
        case ArkGridGemEffect gem -> {
          var next = new HashMap<>(arkGems);
          next.put(gem.key(), gem);
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              polish,
              cores,
              passives,
              karma,
              Map.copyOf(next),
              avatars);
        }
        case GemEffect gem -> {
          var next = new HashMap<>(gems);
          next.putAll(gem.levels());
          yield new State(
              Map.copyOf(next),
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              polish,
              cores,
              passives,
              karma,
              arkGems,
              avatars);
        }
        case WeaponQualityEffect quality ->
            new State(
                gems,
                quality.addDamage(),
                engravings,
                refines,
                bracelet,
                armGuard,
                polish,
                cores,
                passives,
                karma,
                arkGems,
                avatars);
        case RefineEffect refine -> {
          var next = new HashMap<>(refines);
          var base = refines.getOrDefault(refine.index(), refine.current());
          next.put(
              refine.index(),
              new CombatPowerRefineModel.Target(
                  refine.level() != null ? refine.level() : base.level(),
                  refine.advanced() != null ? refine.advanced() : base.advanced()));
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              Map.copyOf(next),
              bracelet,
              armGuard,
              polish,
              cores,
              passives,
              karma,
              arkGems,
              avatars);
        }
        case BraceletEffect line -> {
          var next = new HashMap<>(bracelet);
          next.put(line.line(), line.next());
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              Map.copyOf(next),
              armGuard,
              polish,
              cores,
              passives,
              karma,
              arkGems,
              avatars);
        }
        case ArmGuardEffect guard ->
            new State(
                gems,
                weaponAddDamage,
                engravings,
                refines,
                bracelet,
                guard.target(),
                polish,
                cores,
                passives,
                karma,
                arkGems,
                avatars);
        case NeutralEffect neutral -> this;
        case AvatarGradeEffect avatar -> {
          var next = new HashMap<>(avatars);
          next.putAll(avatar.parts());
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              polish,
              cores,
              passives,
              karma,
              arkGems,
              Map.copyOf(next));
        }
        case KarmaEffect next ->
            new State(
                gems,
                weaponAddDamage,
                engravings,
                refines,
                bracelet,
                armGuard,
                polish,
                cores,
                passives,
                (karma == null ? KarmaState.NONE : karma).with(next),
                arkGems,
                avatars);
        case KarmaFactorEffect next ->
            new State(
                gems,
                weaponAddDamage,
                engravings,
                refines,
                bracelet,
                armGuard,
                polish,
                cores,
                passives,
                (karma == null ? KarmaState.NONE : karma).with(next),
                arkGems,
                avatars);
        case ArkGridCoreEffect core -> {
          var next = new HashMap<>(cores);
          next.put(core.slot(), core);
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              polish,
              Map.copyOf(next),
              passives,
              karma,
              arkGems,
              avatars);
        }
        case PolishEffect line -> {
          var next = new HashMap<>(polish);
          next.put(line.key(), line);
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              Map.copyOf(next),
              cores,
              passives,
              karma,
              arkGems,
              avatars);
        }
        case PassiveEffect next -> {
          var map = new HashMap<>(passives);
          map.put(next.tree(), next);
          yield new State(
              gems,
              weaponAddDamage,
              engravings,
              refines,
              bracelet,
              armGuard,
              polish,
              cores,
              Map.copyOf(map),
              karma,
              arkGems,
              avatars);
        }
        case EngravingEffect engraving -> {
          var next = new HashMap<>(engravings);
          var base = engravings.get(engraving.name());
          if (base == null) {
            var current = currents.get(engraving.name());
            base =
                new EngravingLevels(
                    current.level(),
                    current.abilityStoneLevel() == null ? 0 : current.abilityStoneLevel());
          }
          next.put(
              engraving.name(),
              new EngravingLevels(
                  engraving.book() != null ? engraving.book() : base.book(),
                  engraving.stone() != null ? engraving.stone() : base.stone()));
          yield new State(
              gems,
              weaponAddDamage,
              Map.copyOf(next),
              refines,
              bracelet,
              armGuard,
              polish,
              cores,
              passives,
              karma,
              arkGems,
              avatars);
        }
      };
    }
  }

  /** 검증을 마친 변경 하나. effect가 있으면 계산할 수 있는 종류이고(basis는 OK일 때의 근거), reason이 있으면 계산하지 않는 이유다. */
  private record Planned(
      Change change,
      String target,
      String from,
      String to,
      Effect effect,
      String basis,
      String reason) {
    Contribution ok(BigDecimal delta, String okBasis) {
      return new Contribution(
          change.kind().name(),
          target,
          from,
          to,
          delta,
          Status.OK,
          okBasis,
          null,
          modelValue(change));
    }

    Contribution unsupported(String why) {
      return new Contribution(
          change.kind().name(),
          target,
          from,
          to,
          null,
          Status.UNSUPPORTED,
          why,
          CombatPowerReasons.classify(why).code(),
          modelValue(change));
    }
  }

  /**
   * 현재 세팅 대비 전투력 비. 모든 항목이 독립 배수라 항목 배수를 곱한다. 계산할 수 없는 조합이면 null. 각인 상태는 처음 레벨을 currents에서 가져온다.
   */
  private BigDecimal ratio(
      GemRatios gemRatios,
      CombatPowerRefineModel.Model refineModel,
      CombatPowerBraceletModel.Model braceletModel,
      Map<String, CharacterLoadout.PassiveEngraving> currents,
      BigDecimal weaponCurrent,
      State state) {
    var ratio = BigDecimal.ONE;
    if (!state.gems().isEmpty()) {
      var base = gemRatios.ratio(Map.of());
      var next = gemRatios.ratio(state.gems());
      if (base == null || next == null) return null;
      ratio = ratio.multiply(next.divide(base, MATH), MATH);
    }
    var weaponFlatDelta = BigDecimal.ZERO;
    var mainStatDelta = BigDecimal.ZERO;
    if (!state.bracelet().isEmpty()) {
      if (braceletModel == null) return null;
      var factor = braceletModel.factor(state.bracelet());
      if (factor == null) return null;
      ratio = ratio.multiply(factor.ratio(), MATH);
      weaponFlatDelta = factor.weaponFlatDelta();
      mainStatDelta = factor.mainStatDelta();
    }
    // 연마 줄 교체(#325): 줄마다 독립 배수를 바꾸고, 무기 공격력 줄은 W 항(고정 N·무공%)으로 넘긴다.
    var weaponPctDelta = BigDecimal.ZERO;
    for (var line : state.polish().values()) {
      ratio = ratio.multiply(line.to().factor().divide(line.from().factor(), MATH), MATH);
      weaponFlatDelta =
          weaponFlatDelta.add(line.to().weaponFlat().subtract(line.from().weaponFlat()), MATH);
      weaponPctDelta =
          weaponPctDelta.add(line.to().weaponPct().subtract(line.from().weaponPct()), MATH);
    }
    // 깨달음 카르마(PM 총괄 11-15 (f), 딜러만): 레벨마다 무기 공격력 % +0.1%(W 항 안, 3곳 일치).
    var enlightenmentKarma = state.karma() == null ? null : state.karma().enlightenment();
    if (enlightenmentKarma != null)
      weaponPctDelta =
          weaponPctDelta.add(
              refineModel
                  .coefficients()
                  .karmaWeaponPctPerLevel()
                  .multiply(
                      BigDecimal.valueOf(enlightenmentKarma.next() - enlightenmentKarma.current())),
              MATH);
    // 진화 카르마 랭크·도약 카르마 레벨(모델값, 계산 검증 M13 §3·5a-3): 다른 배수와 독립, 새/지금 비율을 곱한다(배수는 반올림하지 않음).
    if (state.karma() != null)
      for (var factor :
          new KarmaFactorEffect[] {state.karma().evolutionRank(), state.karma().leapLevel()})
        if (factor != null)
          ratio =
              ratio.multiply(
                  karmaFactor(factor.factor(), factor.next())
                      .divide(karmaFactor(factor.factor(), factor.current()), MATH),
                  MATH);
    // 아바타 등급(AVATAR_GRADE): mS' = mS + Σ(새 % − 지금 %). 아바타만 바꾸면 명세 §2의 R = B/(1 + q) − F로 비를 내고(S·W와
    // 카르마를 쓰지 않음), 같은 요청에 S·W 단계(재련·팔 보호구·팔찌·연마 무기 공격력·카르마)가 있으면 재련 모델이 새 mS로 S 항을 다시 쌓는다(PM 총괄
    // 20:54).
    BigDecimal nextStatMultiplier = null;
    if (!state.avatars().isEmpty()) {
      var avatar = refineModel.avatar();
      if (avatar == null || avatar.reason() != null) return null;
      nextStatMultiplier = avatar.statMultiplier();
      for (var part : state.avatars().values())
        nextStatMultiplier =
            nextStatMultiplier.add(part.next().subtract(part.current(), MATH), MATH);
    }
    boolean statWeaponSteps =
        !state.refines().isEmpty()
            || weaponFlatDelta.signum() != 0
            || weaponPctDelta.signum() != 0
            || mainStatDelta.signum() != 0
            || state.armGuard() != null;
    if (nextStatMultiplier != null && !statWeaponSteps) {
      var avatarRatio = refineModel.avatar().ratio(nextStatMultiplier);
      if (avatarRatio == null) return null;
      ratio = ratio.multiply(avatarRatio, MATH);
    }
    // 재련 단계와 팔찌·연마·카르마의 무기 공격력은 같은 W 항을 쓴다.
    if (statWeaponSteps) {
      var refine =
          refineModel.ratioFull(
              state.refines(),
              weaponFlatDelta,
              weaponPctDelta,
              mainStatDelta,
              state.armGuard(),
              nextStatMultiplier);
      if (refine == null) return null;
      ratio = ratio.multiply(refine, MATH);
    }
    // 팔 보호구 등급과 스톤 [레벨 보너스]의 기본 공격력 %는 보석 변화까지 반영한 q에 더한다: (1 + q + Δ)/(1 + q).
    var delta =
        state.armGuard() == null ? BigDecimal.ZERO : refineModel.armGuardPctDelta(state.armGuard());
    delta = delta.add(stoneBonusDelta(currents, state), MATH);
    if (delta.signum() != 0) {
      var pct = gemRatios.model().baseAttackPct(state.gems());
      if (pct == null) return null;
      var q = BigDecimal.ONE.add(pct.divide(BigDecimal.valueOf(100), MATH), MATH);
      ratio = ratio.multiply(q.add(delta, MATH).divide(q, MATH), MATH);
    }
    if (state.weaponAddDamage() != null) {
      if (weaponCurrent == null) return null;
      ratio =
          ratio.multiply(
              CombatPowerEquipmentModel.weaponQualityRatio(weaponCurrent, state.weaponAddDamage()),
              MATH);
    }
    if (!state.arkGems().isEmpty()) {
      var gemRatio = arkGemRatio(state);
      if (gemRatio == null) return null;
      ratio = ratio.multiply(gemRatio, MATH);
    }
    // 아크 그리드 코어(계산 검증 11-02): 코어 배수는 다른 항목과 독립이라 (1 + C(new)/100) / (1 + C(now)/100)를 곱한다.
    for (var core : state.cores().values())
      ratio =
          ratio.multiply(
              CombatPowerArkGridModel.factor(core.nextPct())
                  .divide(CombatPowerArkGridModel.factor(core.nowPct()), MATH),
              MATH);
    // 아크 패시브 트리 포인트 합 P: 트리마다 독립 배수 f(P), 바꾼 비율 f(새)/f(지금)을 곱한다. 도약 (1 + 0.002·P, 팔찌 도약과 같은
    // 계수), 진화 (1 + 0.0075·max(P − 40, 0), 모델값), 깨달음 (1 + 0.007·P, 100 이하만).
    for (var passive : state.passives().values()) {
      var now = passiveFactor(passive.tree(), passive.current());
      var next = passiveFactor(passive.tree(), passive.next());
      // 계획 단계에서 계산할 수 없는 트리·값(깨달음 100 초과 등)은 이미 걸러 효과가 없으므로 여기 오지 않는다(지키는 줄).
      if (now == null || next == null) return null;
      ratio = ratio.multiply(next.divide(now, MATH), MATH);
    }
    for (var entry : state.engravings().entrySet()) {
      var current = currents.get(entry.getKey());
      int book = current.level();
      int stone = current.abilityStoneLevel() == null ? 0 : current.abilityStoneLevel();
      var before =
          CombatPowerEquipmentModel.engravingFactor(
              equipmentCoefficients, entry.getKey(), book, stone);
      var after =
          CombatPowerEquipmentModel.engravingFactor(
              equipmentCoefficients,
              entry.getKey(),
              entry.getValue().book(),
              entry.getValue().stone());
      if (before == null || after == null) return null;
      ratio = ratio.multiply(after.divide(before, MATH), MATH);
    }
    return ratio;
  }

  /**
   * 아크 그리드 젬 교체 배수(M49 G1, 계산 검증 11-22). 공식 ArkGrid.Effects 레벨에서 바꾼 젬들의 옵션 레벨을 이름별로 빼고(활성 젬만) 새 옵션을
   * 더해 젬 옵션 배수를 다시 구하고, 코어마다 공식 포인트에서 바꾼 젬의 포인트를 빼고(활성 젬만) 새 포인트를 더해 코어 배수를 다시 구한다. 두 배수는 독립이라 곱한다.
   * 같은 요청에서 그 코어의 등급·포인트도 바꾸면(ARK_GRID_CORE) 함께 계산하지 않는다(null). 교체로 의지력이 남아 뒤 슬롯의 꺼진 젬이 켜지면(공식 활성화
   * 규칙이 지금 IsActive를 재현할 때만) 그 젬의 옵션·코어 포인트도 더한다.
   */
  private BigDecimal arkGemRatio(State state) {
    var official = state.arkGems().values().iterator().next().officialEffects();
    var levels = new LinkedHashMap<String, Integer>();
    for (var effect : official) {
      if (effect == null || effect.name() == null || effect.level() == null) return null;
      levels.merge(effect.name().strip(), effect.level(), Integer::sum);
    }
    var points = new LinkedHashMap<Integer, Integer>();
    var slots = new LinkedHashMap<Integer, CharacterLoadout.GridSlot>();
    for (var swap : state.arkGems().values()) {
      int index = swap.core().index();
      if (state.cores().containsKey(index)) return null;
      slots.putIfAbsent(index, swap.core());
      points.putIfAbsent(index, swap.core().point());
      if (Boolean.TRUE.equals(swap.old().active())) {
        // 코어 포인트는 젬의 질서·혼돈 포인트(공식 '혼돈 포인트 : 4')다. 젬 포인트(총합 '젬 포인트 : 15')가 아니다(#1079 계산 검증 P0).
        points.merge(index, -swap.old().detail().corePoint(), Integer::sum);
        for (var option : swap.old().detail().options())
          levels.merge(option.name().strip(), -option.level(), Integer::sum);
      }
      points.merge(index, swap.point(), Integer::sum);
      swap.options().forEach((name, level) -> levels.merge(name, level, Integer::sum));
    }
    // 교체로 의지력이 남아 뒤 슬롯의 꺼진 젬이 켜지면 그 젬의 옵션·코어 포인트를 더한다(공식 활성화 규칙이 지금 IsActive를 재현할 때만, #1079 대체 리뷰
    // P3-2). 켜져 있던 젬이 꺼지는 경우는 arkGemBlocked가 의지력 부족으로 이미 막았다.
    var byCore = new LinkedHashMap<Integer, List<ArkGridGemEffect>>();
    for (var swap : state.arkGems().values())
      byCore.computeIfAbsent(swap.core().index(), key -> new ArrayList<>()).add(swap);
    for (var entry : byCore.entrySet()) {
      var core = slots.get(entry.getKey());
      var after = activeAfter(core, entry.getValue());
      if (after == null) continue;
      var swapped = new java.util.HashSet<Integer>();
      for (var swap : entry.getValue()) swapped.add(swap.old().index());
      for (var gem : core.gems()) {
        if (gem == null || swapped.contains(gem.index()) || Boolean.TRUE.equals(gem.active()))
          continue;
        if (!after.contains(gem.index())) continue;
        // 꺼진 젬은 gemUnreadable이 보지 않으므로 여기서 값을 확인한다(읽지 못하면 계산하지 않음 — 500이 아니라, #1109 대체 리뷰 P2).
        if (gem.detail().corePoint() == null) return null;
        for (var option : gem.detail().options())
          if (option == null || option.name() == null || option.level() == null) return null;
        points.merge(entry.getKey(), gem.detail().corePoint(), Integer::sum);
        for (var option : gem.detail().options())
          levels.merge(option.name().strip(), option.level(), Integer::sum);
      }
    }
    var after = new ArrayList<CharacterLoadout.GridEffect>();
    for (var entry : levels.entrySet()) {
      if (entry.getValue() < 0) return null;
      if (entry.getValue() > 0)
        after.add(new CharacterLoadout.GridEffect(entry.getKey(), entry.getValue(), null, null));
    }
    var now = CombatPowerArkGridModel.gems(arkGridCoefficients, official);
    var next = CombatPowerArkGridModel.gems(arkGridCoefficients, after);
    if (now.ratio() == null || next.ratio() == null) return null;
    var ratio = next.ratio().divide(now.ratio(), MATH);
    for (var entry : slots.entrySet()) {
      var slot = entry.getValue();
      var moved =
          new CharacterLoadout.GridSlot(
              slot.index(),
              slot.icon(),
              slot.name(),
              points.get(entry.getKey()),
              slot.grade(),
              slot.gems(),
              slot.core(),
              slot.lines());
      var before = CombatPowerArkGridModel.core(arkGridCoefficients, slot);
      var target = CombatPowerArkGridModel.core(arkGridCoefficients, moved);
      if (before.reason() != null || target.reason() != null) return null;
      ratio =
          ratio.multiply(
              CombatPowerArkGridModel.factor(target.pct())
                  .divide(CombatPowerArkGridModel.factor(before.pct()), MATH),
              MATH);
    }
    return ratio;
  }

  /** 지금·바꾼 뒤 스톤 세공 레벨 합. */
  private static int[] stoneSums(
      Map<String, CharacterLoadout.PassiveEngraving> currents, State state) {
    int before = 0;
    int after = 0;
    for (var engraving : currents.values()) {
      int stone = engraving.abilityStoneLevel() == null ? 0 : engraving.abilityStoneLevel();
      before += stone;
      var next = state.engravings().get(engraving.name());
      after += next == null ? stone : next.stone();
    }
    return new int[] {before, after};
  }

  /** 스톤 [레벨 보너스]의 기본 공격력 변화(비율, 1.5% = 0.015). 합이 5를 넘나들 때만 0이 아니다. */
  private BigDecimal stoneBonusDelta(
      Map<String, CharacterLoadout.PassiveEngraving> currents, State state) {
    var sums = stoneSums(currents, state);
    return CombatPowerEquipmentModel.stoneBonusPct(equipmentCoefficients, sums[1])
        .subtract(CombatPowerEquipmentModel.stoneBonusPct(equipmentCoefficients, sums[0]))
        .divide(BigDecimal.valueOf(100), MATH);
  }

  /**
   * 스톤 합이 5를 넘나드는데 지금 공식 [레벨 보너스]가 규칙(합 5 이상 1.5%)과 다르면 이유 문장. 공식 가이드 규칙이라 어느 합이든 계산하지만, 지금 값이 규칙과
   * 맞는지 공식 스톤 문구로 확인한다(추정 금지).
   */
  private String stoneBonusReason(
      CharacterLoadout loadout,
      Map<String, CharacterLoadout.PassiveEngraving> currents,
      State state) {
    if (stoneBonusDelta(currents, state).signum() == 0) return null;
    var official = CombatPowerGemModel.stoneBonusPct(loadout);
    var expected =
        CombatPowerEquipmentModel.stoneBonusPct(
            equipmentCoefficients, stoneSums(currents, state)[0]);
    return official.compareTo(expected) == 0
        ? null
        : "지금 어빌리티 스톤 [레벨 보너스]가 공식 규칙(세공 레벨 합 5 이상이면 기본 공격력 1.5%)과 달라 계산하지 않았어요.";
  }

  private static Map<String, CharacterLoadout.PassiveEngraving> currentEngravings(
      CharacterLoadout loadout) {
    var result = new LinkedHashMap<String, CharacterLoadout.PassiveEngraving>();
    if (loadout.engravings() != null)
      for (var engraving : loadout.engravings().arkPassiveEffects())
        if (engraving != null && engraving.name() != null)
          result.putIfAbsent(engraving.name(), engraving);
    return result;
  }

  private static CharacterLoadout.EquipmentDetail weaponDetail(CharacterLoadout loadout) {
    for (var item : loadout.equipment())
      if (item != null && "무기".equals(item.type())) return item.detail();
    return null;
  }

  private static String key(Change change) {
    return switch (change.kind()) {
      case GEM_LEVEL_ALL -> "GEM_ALL";
      case GEM_LEVEL -> "GEM:" + change.slot();
      case EQUIPMENT_REFINE, EQUIPMENT_ADVANCED_REFINE, EQUIPMENT_QUALITY ->
          change.kind() + ":" + change.index();
      case POLISH -> "POLISH:" + change.index() + ":" + change.line();
      case BRACELET_EFFECT -> "BRACELET:" + change.line();
      case ENGRAVING_LEVEL -> "ENGRAVING:" + change.name();
      case STONE_ENGRAVING -> "STONE:" + change.name();
      case ARK_PASSIVE_POINT ->
          change.karmaRank() != null
              ? "KARMA_RANK:" + change.tree()
              : karmaChange(change) ? "KARMA:" + change.tree() : "ARK_PASSIVE:" + change.tree();
      case ARK_GRID_CORE -> "ARK_GRID:" + change.slotIndex();
      case ARM_GUARD -> "ARM_GUARD";
      case ARK_GRID_GEM -> "ARK_GRID_GEM:" + change.slotIndex() + ":" + change.index();
      case AVATAR_GRADE -> "AVATAR:" + change.part();
    };
  }

  private Planned describe(
      CharacterLoadout loadout,
      CombatPowerGemModel.Model gemModel,
      CombatPowerRefineModel.Model refineModel,
      CombatPowerBraceletModel.Model braceletModel,
      Change change,
      PassiveRun run) {
    if (change.kind() == null) throw invalid("kind가 필요해요.");
    if (change.karmaLevel() != null && change.kind() != Kind.ARK_PASSIVE_POINT)
      throw invalid("karmaLevel은 ARK_PASSIVE_POINT(tree 깨달음·도약)에만 쓸 수 있어요.");
    if (change.karmaRank() != null && change.kind() != Kind.ARK_PASSIVE_POINT)
      throw invalid("karmaRank는 ARK_PASSIVE_POINT에만 쓸 수 있어요.");
    if (change.part() != null && change.kind() != Kind.AVATAR_GRADE)
      throw invalid("part는 AVATAR_GRADE에만 쓸 수 있어요.");
    return switch (change.kind()) {
      case GEM_LEVEL_ALL -> {
        range("level", change.level(), 0, 10);
        var targets = new LinkedHashMap<Integer, Integer>();
        String reason = gemModel.unsupportedReason();
        // 전체 바꾸기는 장착한 칸만 대상이다. 보석이 하나도 없으면 바꿀 칸이 없다(빈 칸 끼우기는 GEM_LEVEL로).
        if (reason == null && gemModel.slots().isEmpty()) reason = "장착한 보석이 없어요.";
        for (var slot : gemModel.slots().keySet()) {
          targets.put(slot, change.level());
          if (reason == null) reason = gemModel.cannotSet(slot, change.level());
        }
        yield new Planned(
            change,
            "보석 전체",
            null,
            String.valueOf(change.level()),
            new GemEffect(targets),
            GEM_BASIS,
            reason);
      }
      case GEM_LEVEL -> {
        range("level", change.level(), 0, 10);
        var gem =
            loadout.gems() == null
                ? null
                : loadout.gems().items().stream()
                    .filter(
                        item ->
                            item != null
                                && change.slot() != null
                                && change.slot().equals(item.slot()))
                    .findFirst()
                    .orElse(null);
        if (gem == null) {
          // 빈 칸(0~10 안, 보석 없음)은 0레벨에서 목표 레벨 4티어 보석을 끼우는 변화다(스펙업 빈 칸 후보).
          if (change.slot() == null || !gemModel.empty(change.slot()))
            throw notFound("보석 slot " + change.slot());
          yield new Planned(
              change,
              com.loakraken.character.domain.CombatPowerGemModel.slotLabel(change.slot()) + "(빈 칸)",
              "0",
              str(change.level()),
              new GemEffect(Map.of(change.slot(), change.level())),
              GEM_BASIS,
              gemModel.cannotSet(change.slot(), change.level()));
        }
        yield new Planned(
            change,
            com.loakraken.character.domain.CombatPowerGemModel.slotLabel(gem.slot())
                + "("
                + gem.name()
                + ")",
            str(gem.level()),
            str(change.level()),
            new GemEffect(Map.of(gem.slot(), change.level())),
            GEM_BASIS,
            gemModel.cannotSet(gem.slot(), change.level()));
      }
      case EQUIPMENT_REFINE, EQUIPMENT_ADVANCED_REFINE, EQUIPMENT_QUALITY -> {
        var item = equipment(loadout, change.index());
        var detail = item.detail();
        if (change.kind() == Kind.EQUIPMENT_QUALITY) {
          range("quality", change.quality(), 0, 100);
          if (detail == null || detail.quality() == null)
            throw notFound("품질이 있는 장비 index " + change.index());
          yield quality(item, detail, change);
        }
        if (item.type() == null
            || !WEAPON_ARMOR.contains(item.type())
            || detail == null
            || detail.refineLevel() == null) throw notFound("재련 장비 index " + change.index());
        if (change.kind() == Kind.EQUIPMENT_REFINE) {
          range("refine", change.refine(), 10, 25);
          yield new Planned(
              change,
              item.name(),
              str(detail.refineLevel()),
              str(change.refine()),
              new RefineEffect(
                  change.index(),
                  change.refine(),
                  null,
                  currentTarget(refineModel, change.index())),
              REFINE_BASIS,
              refineModel.cannotSet(change.index(), change.refine()));
        }
        range("level", change.level(), 0, 40);
        yield new Planned(
            change,
            item.name(),
            str(detail.advancedRefineLevel()),
            str(change.level()),
            new RefineEffect(
                change.index(), null, change.level(), currentTarget(refineModel, change.index())),
            REFINE_BASIS,
            refineModel.cannotSetAdvanced(change.index(), change.level()));
      }
      case POLISH -> {
        var item = equipment(loadout, change.index());
        if (item.detail() == null
            || change.line() == null
            || change.line() < 0
            || change.line() >= item.detail().polishEffects().size())
          throw notFound("연마 효과 index " + change.index() + " line " + change.line());
        // NONE: 점수 옵션이 없는 줄(전투력 몫 0). 스펙업 연마 단계가 사는 장신구의 빠진 줄(지금 고정값 줄)을 나타낸다(PM 총괄 11-15 (c) A안).
        boolean none = POLISH_NONE.equals(change.option());
        if (!none) {
          text("option", change.option());
          grade(change.grade());
        }
        var current = item.detail().polishEffects().get(change.line());
        // 수치표는 한 아이템 레벨·등급(지금 1680 고대) 값이다. 다른 장신구(예: 1540)는 같은 등급도 값이 달라 계산하지 않는다(코드 리뷰 10-25).
        boolean tableFits = polishTableFits(polishValues, item);
        var value =
            tableFits && !none
                ? polishValue(polishValues, item.type(), change.option(), change.grade(), current)
                : null;
        var option = none ? null : optionName(change.option());
        var from = CombatPowerPolishModel.line(current.name(), current.value());
        var to =
            none
                ? CombatPowerPolishModel.Line.NEUTRAL
                : value == null ? null : CombatPowerPolishModel.line(option, value);
        String reason =
            !tableFits
                ? POLISH_TABLE_MISMATCH
                : !none && value == null
                    ? "이 부위·연마 옵션·등급의 수치를 확인하지 않아 계산하지 않았어요."
                    : from == null
                        ? "지금 연마 줄("
                            + current.name()
                            + " "
                            + current.value()
                            + ")의 전투력 계수를 확인하지 않아 계산하지 않았어요."
                        : to == null ? "이 연마 옵션의 전투력 계수를 확인하지 않아 계산하지 않았어요." : null;
        yield new Planned(
            change,
            item.name() + " 연마 " + (change.line() + 1),
            current.name() + " " + current.value(),
            none
                ? POLISH_NONE_TEXT
                : value == null ? change.option() + " " + change.grade() : option + " " + value,
            reason == null ? new PolishEffect(key(change), from, to) : null,
            POLISH_BASIS,
            // 무기 공격력 줄은 재련 모델의 W 항을 쓰므로 그 모델을 만들 수 있어야 한다. 무공 줄 비율은 비교 기준 B 시뮬레이터 교체 값과
            // ±0.00002 안이다(계산 검증 10-13 04:49 권고).
            reason != null
                ? reason
                : touchesWeapon(from) || touchesWeapon(to)
                    ? refineModel.unsupportedReason()
                    : null);
      }
      case BRACELET_EFFECT -> {
        var bracelet =
            loadout.equipment().stream()
                .filter(item -> item != null && "팔찌".equals(item.type()) && item.detail() != null)
                .findFirst()
                .orElse(null);
        if (bracelet == null
            || change.line() == null
            || change.line() < 0
            || change.line() >= bracelet.detail().braceletEffects().size())
          throw notFound("팔찌 효과 line " + change.line());
        text("name", change.name());
        // "없음"은 그 줄을 빼는 변경이다(전투력 기여 계산과 같은 규칙).
        if (!CombatPowerBraceletModel.REMOVE.equals(change.name())) grade(change.grade());
        var next =
            CombatPowerBraceletModel.option(braceletCoefficients, change.name(), change.grade());
        yield new Planned(
            change,
            "팔찌 효과 " + (change.line() + 1),
            bracelet.detail().braceletEffects().get(change.line()).text(),
            CombatPowerBraceletModel.REMOVE.equals(change.name())
                ? CombatPowerBraceletModel.REMOVE
                : change.name() + " " + change.grade(),
            new BraceletEffect(change.line(), next),
            BRACELET_BASIS,
            braceletModel.cannotReplace(change.line(), next));
      }
      case ENGRAVING_LEVEL -> {
        range("level", change.level(), 0, 4);
        var engraving =
            loadout.engravings() == null
                ? null
                : loadout.engravings().arkPassiveEffects().stream()
                    .filter(
                        item ->
                            item != null
                                && change.name() != null
                                && change.name().equals(item.name()))
                    .findFirst()
                    .orElse(null);
        if (engraving == null) throw notFound("각인 " + change.name());
        yield engraving(
            change,
            engraving.name(),
            str(engraving.level()),
            new EngravingEffect(engraving.name(), change.level(), null),
            engraving);
      }
      case STONE_ENGRAVING -> {
        range("level", change.level(), 0, 4);
        var stone =
            loadout.equipment().stream()
                .filter(item -> item != null && item.detail() != null)
                .flatMap(item -> item.detail().stoneEngravings().stream())
                .filter(
                    item ->
                        item != null && change.name() != null && change.name().equals(item.name()))
                .findFirst()
                .orElse(null);
        if (stone == null) throw notFound("스톤 각인 " + change.name());
        var engraving =
            loadout.engravings() == null
                ? null
                : loadout.engravings().arkPassiveEffects().stream()
                    .filter(item -> item != null && stone.name().equals(item.name()))
                    .findFirst()
                    .orElse(null);
        yield engraving(
            change,
            "스톤 " + stone.name(),
            str(stone.level()),
            new EngravingEffect(stone.name(), null, change.level()),
            engraving);
      }
      case ARK_PASSIVE_POINT -> {
        // points·karmaRank·karmaLevel 가운데 하나만(계약 초안 2026-11-22 §1).
        if (change.karmaRank() != null
            && (change.points() != null || change.karmaLevel() != null || change.level() != null))
          throw invalid("karmaRank는 points·karmaLevel·level과 함께 쓸 수 없어요.");
        if (change.karmaRank() != null) yield karmaRank(loadout, change, run);
        if (change.karmaLevel() != null) {
          // 카르마 레벨은 자기 필드로만(포인트·level과 섞지 않음, PM 총괄 11-19). 깨달음은 W 항, 도약은 모델값 배수, 진화는 근거 없음(400).
          if (!ENLIGHTENMENT.equals(change.tree()) && !LEAP.equals(change.tree()))
            throw invalid("karmaLevel은 tree 깨달음·도약에만 쓸 수 있어요.");
          if (change.points() != null || change.level() != null)
            throw invalid("karmaLevel은 points·level과 함께 쓸 수 없어요.");
          if (LEAP.equals(change.tree())) yield leapKarmaLevel(loadout, change);
          yield karma(loadout, refineModel, change, change.karmaLevel(), karmaCpEnabled);
        }
        range("points", change.points(), 0, 999);
        var point =
            loadout.arkPassive() == null
                ? null
                : loadout.arkPassive().points().stream()
                    .filter(
                        item ->
                            item != null
                                && change.tree() != null
                                && change.tree().equals(item.name()))
                    .findFirst()
                    .orElse(null);
        if (point == null) throw notFound("아크 패시브 " + change.tree());
        // 도약은 고대 장비 +18·전투 레벨 총합 +40·랭크 총합 +12 = 최대 70(공식 가이드 아크 패시브, 최근수정일 2026-06-24). 웹을 거치지 않은
        // 요청도
        // 막는다(코드 리뷰 web #1706 P2).
        if (LEAP.equals(point.name())) range("points", change.points(), 0, LEAP_MAX);
        // 진화 포인트 최대 140(공식 공지 13307, 계수 리소스 evolutionMaxPoints): 넘으면 웹을 거치지 않은 요청도 400(코드 리뷰 #965
        // P2).
        if (EVOLUTION.equals(point.name()))
          range("points", change.points(), 0, arkPassiveCoefficients.evolutionMaxPoints());
        // 깨달음 포인트 최대 101(계수 리소스 enlightenmentLimitPoints): 넘으면 400, 100 초과는 계산하지 않음(아래).
        if (ENLIGHTENMENT.equals(point.name()))
          range("points", change.points(), 0, arkPassiveCoefficients.enlightenmentLimitPoints());
        run.setPoints(point.name(), change.points());
        var target = "아크 패시브 " + point.name();
        var from = str(point.value());
        var to = str(change.points());
        // 트리마다 독립 배수(PM 총괄 11-15 19:12): 도약은 비교 기준 둘이 같고, 진화는 모델값, 깨달음은 100 이하만(지금 값이나 바꿀 값이 100을
        // 넘으면 계산하지 않음). 그 밖 트리는 계산하지 않는다.
        var basis =
            LEAP.equals(point.name())
                ? LEAP_BASIS
                : EVOLUTION.equals(point.name())
                    ? EVOLUTION_BASIS
                    : ENLIGHTENMENT.equals(point.name()) ? ENLIGHTENMENT_BASIS : null;
        if (basis == null)
          yield new Planned(
              change, target, from, to, null, null, CombatPowerReasons.MODEL_UNCONFIRMED.text());
        if (point.value() == null)
          yield new Planned(
              change,
              target,
              from,
              to,
              null,
              null,
              LEAP.equals(point.name()) ? LEAP_UNREAD : PASSIVE_UNREAD);
        if (passiveFactor(point.name(), point.value()) == null
            || passiveFactor(point.name(), change.points()) == null)
          yield new Planned(change, target, from, to, null, null, ENLIGHTENMENT_OVER_REASON);
        yield new Planned(
            change,
            target,
            from,
            to,
            new PassiveEffect(point.name(), point.value(), change.points()),
            basis,
            null);
      }
      case ARM_GUARD -> armGuard(loadout, refineModel, change);
      case ARK_GRID_CORE -> {
        range("point", change.point(), 0, 20);
        if (change.grade() == null || !CORE_GRADES.contains(change.grade()))
          throw invalid("grade는 " + CORE_GRADES + " 중 하나여야 해요.");
        var slot =
            loadout.arkGrid() == null
                ? null
                : loadout.arkGrid().slots().stream()
                    .filter(
                        item ->
                            item != null
                                && change.slotIndex() != null
                                && change.slotIndex().equals(item.index()))
                    .findFirst()
                    .orElse(null);
        if (slot == null) throw notFound("아크 그리드 slotIndex " + change.slotIndex());
        var target =
            new CharacterLoadout.GridSlot(
                slot.index(),
                slot.icon(),
                slot.name(),
                change.point(),
                change.grade(),
                slot.gems(),
                slot.core(),
                slot.lines());
        // 같은 코어 표(아크 그리드 실 효율 #368)로 지금·바꾼 뒤 C를 구한다. 혼돈의 별 : 무기·확인하지 않은 코어는 그 이유로 계산하지 않는다.
        var now = CombatPowerArkGridModel.core(arkGridCoefficients, slot);
        var next = CombatPowerArkGridModel.core(arkGridCoefficients, target);
        var reason = now.reason() != null ? now.reason() : next.reason();
        yield new Planned(
            change,
            slot.name(),
            slot.grade() + " " + slot.point() + "P",
            change.grade() + " " + change.point() + "P",
            reason == null ? new ArkGridCoreEffect(slot.index(), now.pct(), next.pct()) : null,
            ARK_GRID_BASIS,
            reason);
      }
      case ARK_GRID_GEM -> arkGridGem(loadout, change);
      case AVATAR_GRADE -> avatarGrade(loadout, refineModel, change);
    };
  }

  /**
   * 젬 종류 → 그 종류가 가질 수 있는 옵션 4종(공식 확률 정보 '젬 가공, 젬 융합' 2025-08-20, 공지 13204). 질서 코어는 안정·견고·불변, 혼돈 코어는
   * 침식·왜곡·붕괴.
   */
  static final Map<String, List<String>> GEM_TYPE_OPTIONS =
      Map.of(
          "안정", List.of("공격력", "추가 피해", "아군 피해 강화", "낙인력"),
          "침식", List.of("공격력", "추가 피해", "아군 피해 강화", "낙인력"),
          "견고", List.of("공격력", "보스 피해", "아군 피해 강화", "아군 공격 강화"),
          "왜곡", List.of("공격력", "보스 피해", "아군 피해 강화", "아군 공격 강화"),
          "불변", List.of("추가 피해", "보스 피해", "낙인력", "아군 공격 강화"),
          "붕괴", List.of("추가 피해", "보스 피해", "낙인력", "아군 공격 강화"));

  /** 젬 종류 → 기본 필요 의지력(공지 13204: 안정·침식 8, 견고·왜곡 9, 불변·붕괴 10). 필요 의지력 = 기본 − 의지력 효율. */
  static final Map<String, Integer> GEM_TYPE_BASE_WILL =
      Map.of("안정", 8, "침식", 8, "견고", 9, "왜곡", 9, "불변", 10, "붕괴", 10);

  private static final List<String> ORDER_GEM_TYPES = List.of("안정", "견고", "불변");
  private static final List<String> CHAOS_GEM_TYPES = List.of("침식", "왜곡", "붕괴");

  /**
   * 아크 그리드 젬 교체(M49 G1, 계산 검증 11-22 명세). 코어(slotIndex = 공식 Slots Index)의 젬(index = 공식 Gems Index)을
   * 새 젬으로 바꾼다. 바꾼 뒤 그 코어의 활성 젬 필요 의지력 합이 공급 의지력을 넘으면 어느 젬이 꺼질지 공식 문구가 없어 계산하지
   * 않는다(ARK_GRID_WILL_SHORT).
   */
  private Planned arkGridGem(CharacterLoadout loadout, Change change) {
    var swap = change.gem();
    if (swap == null) throw invalid("ARK_GRID_GEM에는 gemType·willEfficiency·effects가 있어야 해요.");
    // 빠지거나 음수인 칸 번호는 요청 오류(400)다. 없는 칸은 409(#1079 코드 리뷰 P3).
    range("slotIndex", change.slotIndex(), 0, 99);
    range("index", change.index(), 0, 99);
    range("point", change.point(), 1, 5);
    range("willEfficiency", swap.willEfficiency(), 1, 5);
    var pool = swap.gemType() == null ? null : GEM_TYPE_OPTIONS.get(swap.gemType());
    if (pool == null)
      throw invalid(
          "gemType은 "
              + java.util.stream.Stream.concat(ORDER_GEM_TYPES.stream(), CHAOS_GEM_TYPES.stream())
                  .toList()
              + " 중 하나여야 해요.");
    if (swap.effects() == null || swap.effects().size() != 2)
      throw invalid("effects는 옵션 두 줄이어야 해요.");
    var options = new LinkedHashMap<String, Integer>();
    for (var effect : swap.effects()) {
      if (effect == null || effect.name() == null || !pool.contains(effect.name().strip()))
        throw invalid(swap.gemType() + " 젬의 옵션은 " + pool + " 중 하나여야 해요.");
      range("effects.level", effect.level(), 1, 5);
      if (options.put(effect.name().strip(), effect.level()) != null)
        throw invalid("effects의 두 옵션은 서로 달라야 해요.");
    }
    var grid = loadout.arkGrid();
    var slot =
        grid == null
            ? null
            : grid.slots().stream()
                .filter(item -> item != null && Objects.equals(change.slotIndex(), item.index()))
                .findFirst()
                .orElse(null);
    if (slot == null) throw notFound("아크 그리드 slotIndex " + change.slotIndex());
    var series = slot.name() == null ? "" : slot.name().strip();
    var allowed =
        series.startsWith("질서")
            ? ORDER_GEM_TYPES
            : series.startsWith("혼돈") ? CHAOS_GEM_TYPES : List.<String>of();
    if (!allowed.contains(swap.gemType()))
      throw invalid("이 코어(" + slot.name() + ")에는 " + allowed + " 젬만 넣을 수 있어요.");
    var old =
        slot.gems() == null
            ? null
            : slot.gems().stream()
                .filter(item -> item != null && Objects.equals(change.index(), item.index()))
                .findFirst()
                .orElse(null);
    if (old == null)
      throw notFound("아크 그리드 slotIndex " + change.slotIndex() + " 젬 index " + change.index());
    // 화면 표시는 1부터(웹 편집기·순위와 같게, 프론트2 11-22). 요청의 index는 공식 Gems Index(0부터) 그대로.
    var target = slot.name() + " 젬 " + (change.index() + 1);
    var from = gemText(old);
    var to =
        swap.gemType()
            + " "
            + change.point()
            + "P "
            + String.join(
                " · ",
                options.entrySet().stream().map(e -> e.getKey() + " " + e.getValue()).toList());
    var unreadable = gemUnreadable(slot, old, grid);
    if (unreadable != null)
      return new Planned(change, target, from, to, null, ARK_GRID_BASIS, unreadable);
    // 의지력은 같은 요청의 그 코어 교체를 모두 반영한 뒤에 본다(compute의 arkGemBlocked, #1079 코드 리뷰).
    return new Planned(
        change,
        target,
        from,
        to,
        new ArkGridGemEffect(
            slot,
            old,
            change.point(),
            Map.copyOf(options),
            grid.effects(),
            GEM_TYPE_BASE_WILL.get(swap.gemType()) - swap.willEfficiency()),
        ARK_GRID_BASIS,
        null);
  }

  private static final String ARK_GRID_GEM_CORE_CONFLICT =
      "같은 코어의 등급·포인트 변경과 젬 교체를 함께 계산하지 않았어요. 하나씩 확인해 주세요.";

  /**
   * 젬 교체를 계산하지 않을 이유(코어 index → 이유). 같은 요청의 그 코어 교체를 모두 반영한 필요 의지력 합(바꾸지 않은 활성 젬 + 새 젬)이 공급 의지력을
   * 넘으면 ARK_GRID_WILL_SHORT(어느 젬이 꺼질지 공식 문구가 없다), 같은 코어의 ARK_GRID_CORE와 함께 오면 그 조합은 계산하지 않는다. 그 코어의
   * 교체를 모두 함께 계산할 수 없으면(코어 계수 미확인·혼돈의 별 : 무기 등) 그 코어의 교체는 모두 같은 이유로 계산하지 않는다 — 하나만 빠지고 나머지가 계산되면
   * 의지력 판정의 전제(코어의 교체 전부)가 깨진다(#1079 대체 리뷰 P3). 코어마다 되어도 여러 코어의 교체를 함께 계산할 수 없으면(옵션 합은 그리드 전체) 남은 젬
   * 교체를 모두 같은 이유로 계산하지 않는다(#1083 대체 리뷰 P3).
   */
  private Map<Integer, String> arkGemBlocked(java.util.Collection<Planned> merged) {
    var swaps = new LinkedHashMap<Integer, List<ArkGridGemEffect>>();
    var cores = new java.util.HashSet<Integer>();
    for (var planned : merged) {
      if (planned.effect() instanceof ArkGridGemEffect gem)
        swaps.computeIfAbsent(gem.core().index(), key -> new ArrayList<>()).add(gem);
      if (planned.effect() instanceof ArkGridCoreEffect core) cores.add(core.slot());
    }
    var blocked = new LinkedHashMap<Integer, String>();
    for (var entry : swaps.entrySet()) {
      if (cores.contains(entry.getKey())) {
        blocked.put(entry.getKey(), ARK_GRID_GEM_CORE_CONFLICT);
        continue;
      }
      var core = entry.getValue().getFirst().core();
      var after = activeAfter(core, entry.getValue());
      if (after != null) {
        // 공식 활성화 규칙(한 번 차례로 훑기)이 지금 IsActive를 재현하면: 켜져 있던 젬이나 새 젬이 하나라도 꺼지면 의지력 부족(어느 젬이 꺼지는지의
        // 계산은 슬롯 순서 확인 전까지 하지 않는다 — PM 총괄 11-22, 범위 (a)). 뒤 슬롯 젬이 새로 켜지는 것은 arkGemRatio가 더한다.
        boolean starved = false;
        var swapped = new java.util.HashSet<Integer>();
        for (var swap : entry.getValue()) swapped.add(swap.old().index());
        for (var gem : core.gems()) {
          if (gem == null || gem.index() == null) continue;
          boolean wasOn = swapped.contains(gem.index()) || Boolean.TRUE.equals(gem.active());
          if (wasOn && !after.contains(gem.index())) starved = true;
        }
        if (starved) {
          blocked.put(entry.getKey(), CombatPowerReasons.ARK_GRID_WILL_SHORT.text());
          continue;
        }
      } else {
        // 규칙이 지금 상태를 재현하지 못하면(또는 값을 읽지 못하면) 전처럼 합으로만 본다.
        var replaced = new java.util.HashSet<Integer>();
        int required = 0;
        for (var swap : entry.getValue()) {
          replaced.add(swap.old().index());
          required += swap.required();
        }
        for (var gem : core.gems())
          if (gem != null && !replaced.contains(gem.index()) && Boolean.TRUE.equals(gem.active()))
            required += gem.detail().requiredWillpower();
        if (required > core.core().supplyWillpower()) {
          blocked.put(entry.getKey(), CombatPowerReasons.ARK_GRID_WILL_SHORT.text());
          continue;
        }
      }
      // 그 코어의 교체만 담은 상태로 미리 계산해 본다. 안 되면 코어 계수의 이유(있으면) 또는 일반 이유로 코어 전체를 막는다.
      var only = new LinkedHashMap<String, ArkGridGemEffect>();
      for (var swap : entry.getValue()) only.put(swap.key(), swap);
      var trial =
          new State(
              Map.of(),
              null,
              Map.of(),
              Map.of(),
              Map.of(),
              null,
              Map.of(),
              Map.of(),
              Map.of(),
              null,
              Map.copyOf(only),
              Map.of());
      if (arkGemRatio(trial) == null) {
        var reason = CombatPowerArkGridModel.core(arkGridCoefficients, core).reason();
        blocked.put(entry.getKey(), reason != null ? reason : ARK_GRID_GEM_UNCOMPUTABLE);
      }
    }
    // 옵션 합은 그리드 전체에서 더하므로, 코어마다 되어도 함께는 안 될 수 있다. 막히지 않은 교체를 모두 담아 한 번 더 계산해 보고, 안 되면 모두
    // 막는다(앞 코어만 계산되고 뒤 코어만 빠지지 않게, #1083 대체 리뷰 P3).
    var remaining = new LinkedHashMap<String, ArkGridGemEffect>();
    for (var entry : swaps.entrySet())
      if (!blocked.containsKey(entry.getKey()))
        for (var swap : entry.getValue()) remaining.put(swap.key(), swap);
    long remainingCores =
        swaps.keySet().stream().filter(index -> !blocked.containsKey(index)).count();
    if (remainingCores > 1) {
      var together =
          new State(
              Map.of(),
              null,
              Map.of(),
              Map.of(),
              Map.of(),
              null,
              Map.of(),
              Map.of(),
              Map.of(),
              null,
              Map.copyOf(remaining),
              Map.of());
      if (arkGemRatio(together) == null)
        for (var index : swaps.keySet())
          if (!blocked.containsKey(index)) blocked.put(index, ARK_GRID_GEM_CROSS_CORE_UNCOMPUTABLE);
    }
    return blocked;
  }

  /**
   * 그 코어의 교체를 반영한 뒤 켜지는 젬 Index(공식 활성화 규칙, {@link
   * com.loakraken.character.domain.ArkGridActivation}). 규칙이 지금 공식 IsActive를 그대로 재현하지 못하거나(슬롯 순서가 다를
   * 수 있다) 공급·필요 의지력·활성 여부를 읽지 못하면 null — 그때는 젬을 새로 켜지 않는다(#1079 대체 리뷰 P3-2, PM 총괄 11-22).
   */
  private static java.util.Set<Integer> activeAfter(
      CharacterLoadout.GridSlot core, List<ArkGridGemEffect> swaps) {
    var required = new java.util.HashMap<Integer, Integer>();
    for (var swap : swaps) required.put(swap.old().index(), swap.required());
    return activeAfter(core, required);
  }

  /** 젬 Index → 바꾼 뒤 필요 의지력(바꾸는 젬만)으로 본 활성 젬. 젬 순위 값 표도 시뮬레이터와 같은 규칙을 쓴다. */
  private static java.util.Set<Integer> activeAfter(
      CharacterLoadout.GridSlot core, Map<Integer, Integer> requiredByIndex) {
    if (core.core() == null || core.core().supplyWillpower() == null) return null;
    var now = new java.util.HashMap<Integer, Integer>();
    var next = new java.util.HashMap<Integer, Integer>();
    var official = new java.util.TreeSet<Integer>();
    for (var gem : core.gems()) {
      if (gem == null
          || gem.index() == null
          || gem.active() == null
          || gem.detail() == null
          || gem.detail().requiredWillpower() == null) return null;
      now.put(gem.index(), gem.detail().requiredWillpower());
      if (gem.active()) official.add(gem.index());
      next.put(
          gem.index(), requiredByIndex.getOrDefault(gem.index(), gem.detail().requiredWillpower()));
    }
    int supply = core.core().supplyWillpower();
    if (!com.loakraken.character.domain.ArkGridActivation.active(supply, now).equals(official))
      return null;
    return com.loakraken.character.domain.ArkGridActivation.active(supply, next);
  }

  private static final String ARK_GRID_GEM_CROSS_CORE_UNCOMPUTABLE =
      "여러 코어의 젬 교체를 함께 계산하지 못해(옵션 합을 다시 더할 수 없음) 계산하지 않았어요.";

  /**
   * M49 2단계: 한 코어 칸(slotIndex)의 젬 하나(gemIndex)를 type 젬으로 바꿀 때의 G1 값 표. 공식 호출 없음. 바꾼 뒤 전투력 비율 =
   * gemsRatio(이름 쌍·레벨) × coreRatio(포인트) — G1(ARK_GRID_GEM)과 같은 계산(공식 옵션 합에서 옛 젬 몫을 빼고 새 옵션을 더한 젬 옵션
   * 배수, 코어 포인트를 바꾼 코어 배수). 새 젬이 켜지는지는 의지력 효율만으로 정해진다(willFits). reason이 있으면 이 칸은 계산할 수 없다.
   */
  public record GemSwapEvaluator(
      int slotIndex,
      int gemIndex,
      String type,
      List<String> options,
      int minWillEfficiency,
      int[] stateOfWill,
      List<double[]> coreRatios,
      List<Map<String, double[][]>> gemsRatios,
      int[] basePoints,
      String reason,
      /**
       * 상태마다 새 젬 옵션을 더하기 전 젬 옵션 이름별 레벨 합(공식 합 − 옛 젬(활성) + 켜지는 젬). 그 상태를 읽지 못했으면 원소가 null이고, 표가 없으면
       * 목록이 null이다(스펙업 코어 줄 Δ크라켄 점수, PM 총괄 12-01 계획 (a) 2단계).
       */
      List<Map<String, Integer>> baseLevels) {
    /**
     * 상태별 표는 이름 쌍 순서로 고정한다(PM 총괄 12-05). meanGainPct는 표를 도는 순서대로 더하므로, Map.copyOf처럼 도는 순서가 JVM마다 다른
     * 맵이면 마지막 비트가 흔들려 같은 두 교체의 순서가 다시 띄울 때마다 바뀔 수 있다. 표는 상태마다 최대 6개라 만드는 비용은 작다.
     */
    public GemSwapEvaluator {
      if (gemsRatios != null)
        gemsRatios = gemsRatios.stream().map(GemSwapEvaluator::byName).toList();
    }

    private static Map<String, double[][]> byName(Map<String, double[][]> tables) {
      return tables == null
          ? null
          : java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(tables));
    }

    /** 상태별 옵션 레벨 없이(Δ크라켄 점수 분포 없음). */
    public GemSwapEvaluator(
        int slotIndex,
        int gemIndex,
        String type,
        List<String> options,
        int minWillEfficiency,
        int[] stateOfWill,
        List<double[]> coreRatios,
        List<Map<String, double[][]>> gemsRatios,
        int[] basePoints,
        String reason) {
      this(
          slotIndex,
          gemIndex,
          type,
          options,
          minWillEfficiency,
          stateOfWill,
          coreRatios,
          gemsRatios,
          basePoints,
          reason,
          null);
    }

    /** 의지력 효율 w에서 새 두 옵션(이름·레벨)을 넣은 뒤 젬 옵션 이름별 레벨 합. 그 상태를 읽지 못했거나 표가 없으면 null. */
    public Map<String, Integer> levelsAfter(
        int willEfficiency, String first, int firstLevel, String second, int secondLevel) {
      if (reason != null || baseLevels == null) return null;
      var base = baseLevels.get(stateOfWill[willEfficiency]);
      if (base == null) return null;
      var out = new java.util.HashMap<>(base);
      out.merge(first, firstLevel, Integer::sum);
      out.merge(second, secondLevel, Integer::sum);
      return out;
    }

    /**
     * 바꾼 뒤 코어 포인트(의지력 효율 w에서 켜지는 뒤 젬 포인트 포함 + 새 젬 포인트). 코어 배수 표(coreRatios)와 같은 값이다(스펙업 코어 줄 비용, PM
     * 총괄 12-01). 그 상태를 읽지 못했으면 null.
     */
    public Integer corePointAfter(int willEfficiency, int point) {
      if (reason != null || basePoints == null) return null;
      int base = basePoints[stateOfWill[willEfficiency]];
      return base == Integer.MIN_VALUE ? null : base + point;
    }

    /** 의지력 효율 w(1~5)에서 그 코어의 필요 의지력 합이 공급 안에 드는지. */
    public boolean willFits(int willEfficiency) {
      return willEfficiency >= minWillEfficiency;
    }

    /**
     * 바꾼 뒤 전투력 비율(의지력 효율 1~5, point 1~5, 두 옵션 이름·레벨 1~5). 효율에 따라 뒤 슬롯의 꺼진 젬이 켜지면 그 젬의 옵션·코어 포인트도
     * 들어간다(시뮬레이터와 같은 활성화 규칙, 코드 리뷰 재실행 #1109 P2). 계산할 수 없으면 NaN.
     */
    public double ratio(
        int willEfficiency,
        int point,
        String first,
        int firstLevel,
        String second,
        int secondLevel) {
      if (reason != null) return Double.NaN;
      int state = stateOfWill[willEfficiency];
      var table = gemsRatios.get(state).get(pairKey(first, second));
      if (table == null) return Double.NaN;
      boolean ordered = first.compareTo(second) <= 0;
      double gems = ordered ? table[firstLevel][secondLevel] : table[secondLevel][firstLevel];
      return gems * coreRatios.get(state)[point];
    }

    /**
     * 의지력 효율 w·포인트 p·두 효과 레벨(e1, e2)에서, 두 효과 옵션 이름을 그 종류의 네 옵션 가운데 순서 있는 쌍 12가지로 고르게 둔 바꾼 뒤 전투력
     * 변화율(%)의 평균. {@link #ratio}를 12번 부른 평균과 같다(이름 쌍 글을 만들지 않고 표를 바로 읽음, 스펙업 코어 줄 기대 변화율). 하나라도 셀 수
     * 없으면 NaN.
     */
    public double meanGainPct(int willEfficiency, int point, int e1, int e2) {
      if (reason != null) return Double.NaN;
      int state = stateOfWill[willEfficiency];
      var tables = gemsRatios.get(state);
      int pairs = options.size() * (options.size() - 1) / 2;
      if (tables.size() != pairs) return Double.NaN;
      double core = coreRatios.get(state)[point];
      double sum = 0;
      // 이름 순으로 앞 옵션이 a인 표 t: 순서 (a, b)는 t[e1][e2], 순서 (b, a)는 t[e2][e1].
      for (var table : tables.values())
        sum += (table[e1][e2] * core - 1) * 100 + (table[e2][e1] * core - 1) * 100;
      return sum / (2 * pairs);
    }

    static GemSwapEvaluator blocked(
        int slotIndex, int gemIndex, String type, List<String> options, String reason) {
      return new GemSwapEvaluator(
          slotIndex, gemIndex, type, options, 6, new int[6], List.of(), List.of(), null, reason);
    }

    public static String pairKey(String a, String b) {
      return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }
  }

  /** 젬 교체 순위(M49 2단계)용 G1 값 표. 칸·젬이 없으면 null, 계산할 수 없으면 reason이 있는 표. */
  public GemSwapEvaluator gemSwapEvaluator(
      CharacterResult result, int slotIndex, int gemIndex, String type) {
    var loadout = result.details().loadout();
    var grid = loadout.arkGrid();
    if (grid == null || grid.slots() == null) return null;
    var slot =
        grid.slots().stream()
            .filter(item -> item != null && item.index() != null && item.index() == slotIndex)
            .findFirst()
            .orElse(null);
    if (slot == null || slot.gems() == null) return null;
    var old =
        slot.gems().stream()
            .filter(item -> item != null && item.index() != null && item.index() == gemIndex)
            .findFirst()
            .orElse(null);
    if (old == null) return null;
    var options = GEM_TYPE_OPTIONS.get(type);
    if (options == null) return null;
    var unreadable = gemUnreadable(slot, old, grid);
    if (unreadable != null)
      return GemSwapEvaluator.blocked(slotIndex, gemIndex, type, options, unreadable);
    boolean active = Boolean.TRUE.equals(old.active());
    // 의지력: 바꾸지 않은 활성 젬 + 새 젬(종류 기본값 − 효율) ≤ 공급.
    int others = 0;
    for (var gem : slot.gems())
      if (gem != null
          && !Objects.equals(gem.index(), gemIndex)
          && Boolean.TRUE.equals(gem.active())) others += gem.detail().requiredWillpower();
    int room = slot.core().supplyWillpower() - others;
    int minWill = Math.max(1, GEM_TYPE_BASE_WILL.get(type) - room);
    // 코어 배수: 공식 코어 포인트 − 옛 젬(활성) + 새 포인트.
    var before = CombatPowerArkGridModel.core(arkGridCoefficients, slot);
    if (before.reason() != null)
      return GemSwapEvaluator.blocked(slotIndex, gemIndex, type, options, before.reason());
    var official = grid.effects();
    var now = CombatPowerArkGridModel.gems(arkGridCoefficients, official);
    if (now.ratio() == null)
      return GemSwapEvaluator.blocked(
          slotIndex, gemIndex, type, options, ARK_GRID_GEM_UNCOMPUTABLE);
    // 의지력 효율마다 새로 켜지는 뒤 슬롯의 꺼진 젬(시뮬레이터 arkGemRatio와 같은 규칙 — 지금 IsActive를 재현할 때만). 켜지는 젬이 같은 효율끼리
    // 표를 함께 쓴다(대개 한두 가지).
    var states = new ArrayList<java.util.Set<Integer>>();
    var stateOfWill = new int[6];
    for (int will = 1; will <= 5; will++) {
      var after = activeAfter(slot, Map.of(gemIndex, GEM_TYPE_BASE_WILL.get(type) - will));
      var woken = new java.util.TreeSet<Integer>();
      if (after != null)
        for (var gem : slot.gems())
          if (gem != null
              && gem.index() != null
              && gem.index() != gemIndex
              && !Boolean.TRUE.equals(gem.active())
              && after.contains(gem.index())) woken.add(gem.index());
      int state = states.indexOf(woken);
      if (state < 0) {
        state = states.size();
        states.add(woken);
      }
      stateOfWill[will] = state;
    }
    var coreRatios = new ArrayList<double[]>();
    var gemsRatios = new ArrayList<Map<String, double[][]>>();
    var baseLevels = new ArrayList<Map<String, Integer>>();
    var basePoints = new int[states.size()];
    int stateNumber = 0;
    for (var woken : states) {
      // 켜지는 젬의 코어 포인트·옵션. 읽지 못하면 그 상태는 계산하지 않는다(NaN — 시뮬레이터는 UNSUPPORTED).
      int extraPoints = 0;
      var extraLevels = new LinkedHashMap<String, Integer>();
      boolean wokenUnreadable = false;
      for (var gem : slot.gems()) {
        if (gem == null || gem.index() == null || !woken.contains(gem.index())) continue;
        var detail = gem.detail();
        if (detail == null || detail.corePoint() == null || detail.options() == null) {
          wokenUnreadable = true;
          break;
        }
        extraPoints += detail.corePoint();
        for (var option : detail.options()) {
          if (option == null || option.name() == null || option.level() == null) {
            wokenUnreadable = true;
            break;
          }
          extraLevels.merge(option.name().strip(), option.level(), Integer::sum);
        }
      }
      var coreRatio = new double[6];
      java.util.Arrays.fill(coreRatio, Double.NaN);
      var gemsRatio = new LinkedHashMap<String, double[][]>();
      basePoints[stateNumber] = Integer.MIN_VALUE;
      Map<String, Integer> stateLevels = null;
      if (!wokenUnreadable) {
        // 코어 배수: 공식 코어 포인트 − 옛 젬(활성) + 새 포인트 + 켜지는 젬 포인트.
        int base = slot.point() - (active ? old.detail().corePoint() : 0) + extraPoints;
        basePoints[stateNumber] = base;
        for (int point = 1; point <= 5; point++) {
          var moved =
              new CharacterLoadout.GridSlot(
                  slot.index(),
                  slot.icon(),
                  slot.name(),
                  base + point,
                  slot.grade(),
                  slot.gems(),
                  slot.core(),
                  slot.lines());
          var target = CombatPowerArkGridModel.core(arkGridCoefficients, moved);
          if (target.reason() != null) {
            // 켜지는 젬이 없는 상태에서 못 구하면 전처럼 그 칸 전체를 그 이유로 막는다.
            if (woken.isEmpty())
              return GemSwapEvaluator.blocked(slotIndex, gemIndex, type, options, target.reason());
            continue;
          }
          coreRatio[point] =
              CombatPowerArkGridModel.factor(target.pct())
                  .divide(CombatPowerArkGridModel.factor(before.pct()), MATH)
                  .doubleValue();
        }
        // 젬 옵션 배수: 공식 옵션 합 − 옛 젬 옵션(활성) + 켜지는 젬 옵션 + 새 두 옵션.
        var levels = new LinkedHashMap<String, Integer>();
        for (var effect : official)
          levels.merge(effect.name().strip(), effect.level(), Integer::sum);
        if (active)
          for (var option : old.detail().options())
            levels.merge(option.name().strip(), -option.level(), Integer::sum);
        extraLevels.forEach((name, level) -> levels.merge(name, level, Integer::sum));
        stateLevels = Map.copyOf(levels);
        for (int i = 0; i < options.size(); i++)
          for (int j = i + 1; j < options.size(); j++) {
            var a = options.get(i).compareTo(options.get(j)) <= 0 ? options.get(i) : options.get(j);
            var b = a.equals(options.get(i)) ? options.get(j) : options.get(i);
            var table = new double[6][6];
            for (int la = 1; la <= 5; la++)
              for (int lb = 1; lb <= 5; lb++) {
                var after = new LinkedHashMap<>(levels);
                after.merge(a, la, Integer::sum);
                after.merge(b, lb, Integer::sum);
                var effects = new ArrayList<CharacterLoadout.GridEffect>();
                boolean negative = false;
                for (var entry : after.entrySet()) {
                  if (entry.getValue() < 0) negative = true;
                  if (entry.getValue() > 0)
                    effects.add(
                        new CharacterLoadout.GridEffect(
                            entry.getKey(), entry.getValue(), null, null));
                }
                var next =
                    negative ? null : CombatPowerArkGridModel.gems(arkGridCoefficients, effects);
                table[la][lb] =
                    next == null || next.ratio() == null
                        ? Double.NaN
                        : next.ratio().divide(now.ratio(), MATH).doubleValue();
              }
            gemsRatio.put(GemSwapEvaluator.pairKey(a, b), table);
          }
      }
      coreRatios.add(coreRatio);
      gemsRatios.add(Map.copyOf(gemsRatio));
      baseLevels.add(stateLevels);
      stateNumber++;
    }
    return new GemSwapEvaluator(
        slotIndex,
        gemIndex,
        type,
        options,
        minWill,
        stateOfWill,
        List.copyOf(coreRatios),
        List.copyOf(gemsRatios),
        basePoints,
        null,
        java.util.Collections.unmodifiableList(baseLevels));
  }

  private static final String ARK_GRID_GEM_UNCOMPUTABLE =
      "이 코어의 젬 교체를 함께 계산하지 못해(옵션 합·코어 포인트를 다시 더할 수 없음) 계산하지 않았어요.";

  /** 젬 교체에 필요한 공식 값(활성 여부, 포인트, 필요 의지력, 옵션, 코어 공급 의지력, 옵션 합)을 읽지 못했으면 이유. */
  private static String gemUnreadable(
      CharacterLoadout.GridSlot slot, CharacterLoadout.GridGem old, CharacterLoadout.ArkGrid grid) {
    if (slot.point() == null || slot.core() == null || slot.core().supplyWillpower() == null)
      return GEM_UNREADABLE;
    if (grid.effects() == null || grid.effects().isEmpty()) return GEM_UNREADABLE;
    // 옵션 합의 이름·레벨도 읽혀야 다시 더할 수 있다 — 레벨이 빈 효과 하나로 순위 전체가 500이었다(코드 리뷰 재실행 #1095 P2).
    for (var effect : grid.effects())
      if (effect == null || effect.name() == null || effect.level() == null) return GEM_UNREADABLE;
    for (var gem : slot.gems()) {
      if (gem == null || gem.active() == null) return GEM_UNREADABLE;
      if (!Boolean.TRUE.equals(gem.active())) continue;
      var detail = gem.detail();
      if (detail == null
          || detail.corePoint() == null
          || detail.requiredWillpower() == null
          || detail.options() == null) return GEM_UNREADABLE;
      for (var option : detail.options())
        if (option == null || option.name() == null || option.level() == null)
          return GEM_UNREADABLE;
    }
    return null;
  }

  private static String gemText(CharacterLoadout.GridGem gem) {
    var detail = gem.detail();
    if (detail == null) return "젬 " + gem.index();
    var options =
        detail.options() == null
            ? ""
            : String.join(
                " · ",
                detail.options().stream()
                    .filter(Objects::nonNull)
                    .map(option -> option.name() + " " + option.level())
                    .toList());
    return (detail.name() == null ? "" : detail.name().replaceFirst("^.*: ", "") + " ")
        + (detail.corePoint() == null ? "" : detail.corePoint() + "P ")
        + options;
  }

  private static final String GEM_UNREADABLE = "젬 포인트·필요 의지력·옵션을 읽지 못해 계산하지 않았어요.";

  /**
   * 방어구 재련·상급 재련·팔 보호구처럼 전투력을 아직 계산하지 않는(UNSUPPORTED, 주 스탯 경로 확인 전) 변경인지. heldReason과 같은 규칙(팔찌 줄은
   * 빼고). 스펙업 KRAKEN 추천 순서는 이 단계를 점수로 고르고 전투력은 비운다(PM 총괄 11-21 (e)).
   */
  public static boolean armorClosed(CharacterLoadout loadout, Change change) {
    if (change == null) return false;
    if (change.kind() == Kind.ARM_GUARD) return true;
    if (change.kind() != Kind.EQUIPMENT_REFINE && change.kind() != Kind.EQUIPMENT_ADVANCED_REFINE)
      return false;
    var index = change.index();
    if (loadout == null || index == null || index < 0 || index >= loadout.equipment().size())
      return false;
    var item = loadout.equipment().get(index);
    return item != null && !"무기".equals(item.type());
  }

  /**
   * 이 스냅샷에서 이 변경의 전투력을 아직 내지 않는지(방어구 재련·상급 재련·완갑이고 문이 열리지 않음). 스펙업 추천 순서 KRAKEN이 전투력을 비울 단계를 고를 때
   * 쓴다(문이 열리면 전투력을 그대로 잰다).
   */
  public boolean armorClosed(CharacterResult snapshot, Change change) {
    if (!armorClosed(snapshot.details().loadout(), change)) return false;
    return armorGate.state(snapshot) != ArmorCpGate.State.OPEN;
  }

  /**
   * 스펙업 코어 줄의 목표 포인트(지금 포인트보다 큰 코어 표 구간 시작, 등급 상한까지). ARK_GRID_CORE 변경으로 이 값을 주면 같은 코어 표로 계산된다.
   * 계산하지 않는 코어는 빈 목록.
   */
  public List<Integer> arkGridCoreTargets(CharacterLoadout.GridSlot slot) {
    if (slot == null || slot.point() == null) return List.of();
    var targets = new ArrayList<Integer>();
    for (var point : CombatPowerArkGridModel.tiers(arkGridCoefficients, slot))
      if (point > slot.point()) targets.add(point);
    return List.copyOf(targets);
  }

  /** 이 코어를 코어 표로 계산할 수 있는지(혼돈의 별 : 무기·확인하지 않은 코어·읽지 못함·상한 모름이면 false). */
  public boolean arkGridCoreCalculable(CharacterLoadout.GridSlot slot) {
    return CombatPowerArkGridModel.core(arkGridCoefficients, slot).reason() == null;
  }

  /** 방어구 전투력 문 스위치가 켜졌는지(캐시 키·규칙 버전에 쓴다). */
  public boolean armorGateEnabled() {
    return armorGate.enabled();
  }

  /**
   * 응답에 쓰는 규칙 버전: 방어구 전투력 문 스위치가 켜지면 '-acg'를 붙인다(같은 버전에 다른 값이 나오지 않게, 코드 리뷰 #1036 P2-5). 꺼져 있으면 지금과
   * 같다. 웹은 이 값을 비교하지 않는다(PM-프론트 11-21).
   */
  public String ruleVersion() {
    return armorGate.enabled() ? RULE_VERSION + "-acg" : RULE_VERSION;
  }

  /** 스펙업 추천 순서가 방어구 단계에서 전투력을 비울 때의 이유 코드: 문 밖이면 ARMOR_CP_RESIDUAL_HIGH, 그 밖은 계산식 확인 전. */
  public String armorStopReason(CharacterResult snapshot) {
    return armorGate.state(snapshot) == ArmorCpGate.State.RESIDUAL_HIGH
        ? com.loakraken.character.domain.CombatPowerReasons.ARMOR_CP_RESIDUAL_HIGH.code()
        : "ARMOR_REFINE_CP_UNCONFIRMED";
  }

  /** 확인 전이라 계산하지 않는 변경의 이유(방어구 재련·상급 재련, 팔 보호구, 팔찌 힘·민첩·지능 줄). 그 밖이면 null. */
  private static String heldReason(
      CharacterLoadout loadout, CombatPowerBraceletModel.Model braceletModel, Planned planned) {
    var change = planned.change();
    if (change.kind() == Kind.ARM_GUARD) return ARM_GUARD_UNCONFIRMED;
    // 새 팔찌 옵션은 특수 옵션뿐이라, 주 스탯 경로는 지금 줄이 힘·민첩·지능일 때(바꾸거나 뺄 때)만 탄다.
    if (planned.effect() instanceof BraceletEffect line
        && braceletModel != null
        && line.line() < braceletModel.lines().size()
        && braceletModel.lines().get(line.line()).kind() == CombatPowerBraceletModel.Kind.MAIN_STAT)
      return BRACELET_MAIN_STAT_UNCONFIRMED;
    if (change.kind() != Kind.EQUIPMENT_REFINE && change.kind() != Kind.EQUIPMENT_ADVANCED_REFINE)
      return null;
    return "무기".equals(equipment(loadout, change.index()).type()) ? null : ARMOR_REFINE_UNCONFIRMED;
  }

  /** 재련 모델이 아는 부위의 지금 단계. 모르는 부위면 (0, 0)(그 변경은 cannotSet 이유로 계산하지 않는다). */
  private static CombatPowerRefineModel.Target currentTarget(
      CombatPowerRefineModel.Model refineModel, Integer index) {
    var part = index == null ? null : refineModel.part(index);
    return part == null
        ? new CombatPowerRefineModel.Target(0, 0)
        : new CombatPowerRefineModel.Target(part.level(), part.advanced());
  }

  private Planned armGuard(
      CharacterLoadout loadout, CombatPowerRefineModel.Model refineModel, Change change) {
    range("level", change.level(), 0, 25);
    if (change.grade() == null || !ARM_GUARD_GRADES.contains(change.grade()))
      throw invalid("grade는 " + ARM_GUARD_GRADES + " 중 하나여야 해요.");
    var item =
        loadout.equipment().stream()
            .filter(equipment -> equipment != null && "완갑".equals(equipment.type()))
            .findFirst()
            .orElse(null);
    if (item == null) throw notFound("팔 보호구");
    var current =
        (item.detail() == null || item.detail().refineLevel() == null
                ? ""
                : "+" + item.detail().refineLevel() + " ")
            + item.grade();
    return new Planned(
        change,
        item.name(),
        current,
        "+" + change.level() + " " + change.grade(),
        new ArmGuardEffect(new CombatPowerRefineModel.ArmGuard(change.level(), change.grade())),
        ARM_GUARD_BASIS,
        refineModel.cannotSetArmGuard(change.level(), change.grade()));
  }

  /** 아바타 부위 요청 값 → 공식 아바타 Type(ALL은 네 부위 모두). */
  static final Map<String, String> AVATAR_PART_TYPES =
      Map.of(
          "WEAPON", "무기 아바타",
          "HEAD", "머리 아바타",
          "TOP", "상의 아바타",
          "BOTTOM", "하의 아바타");

  static final String AVATAR_ALL = "ALL";

  /** 옵션 avatarParts 순서. */
  static final List<String> AVATAR_PARTS = List.of("WEAPON", "HEAD", "TOP", "BOTTOM", AVATAR_ALL);

  /**
   * 바꿀 수 있는 아바타 등급(계산 검증 명세 §4a: 비교 기준이 주는 없음·영웅·전설). 희귀(RARE)는 아직 받지 않는다(그 밖의 값과 같은 400, 나중에 더하면
   * 추가 변경).
   */
  static final List<String> AVATAR_TARGET_GRADES = List.of("LEGENDARY", "HERO", "NONE");

  private static final Map<String, String> AVATAR_GRADE_NAMES =
      Map.of("LEGENDARY", "전설", "HERO", "영웅", "NONE", "없음");

  private static final String AVATAR_BASIS =
      "아바타 주스탯 %(공식 툴팁, 덧입기 아바타는 0)를 바꾼 주스탯 배수(1 + 펫 1% 가정 + 아바타 % 합)로 기본 공격력을 다시 계산한 비율을 공식 전투력에 곱했어요(전설 2%·영웅 1%, 부위마다).";
  static final String AVATAR_GRADE_OFF = "아바타 등급 전투력 계산은 아직 켜지 않아 계산하지 않았어요.";
  static final String AVATAR_UNREADABLE = "이 부위 아바타의 힘·민첩·지능 %를 읽지 못해 계산하지 않았어요.";
  static final String AVATAR_LEGENDARY_ONE_PIECE = "전설 한벌 아바타의 효과는 아직 확인하지 않아 계산하지 않았어요.";
  static final String AVATAR_BOTH_BOTTOMS = "한벌 아바타와 하의 아바타를 함께 입어 하의 몫을 알 수 없어 계산하지 않았어요.";

  /** 아바타 등급 편집(combat-power-sim.avatar-grade.enabled, 기본 꺼짐). 손으로 만든 시험 객체는 꺼져 있다. */
  private boolean avatarGradeEnabled;

  @org.springframework.beans.factory.annotation.Autowired
  void avatarGradeEnabled(
      @org.springframework.beans.factory.annotation.Value(
              "${combat-power-sim.avatar-grade.enabled:false}")
          boolean enabled) {
    this.avatarGradeEnabled = enabled;
  }

  /**
   * 같은 요청의 AVATAR_GRADE 검사(계약 초안 2026-11-29 §1): 같은 part 두 번, ALL과 한 부위를 함께 쓰면 400. 한벌 아바타를 입었으면
   * TOP·BOTTOM이 같은 두 칸을 바꾸므로 함께 쓰면 400(순서에 따라 값이 달라지지 않게, 코드 리뷰 #1169 P2). 값 검사는 스위치와 상관없다.
   */
  private void checkAvatarChanges(List<Change> changes, CharacterLoadout loadout) {
    var seen = new java.util.HashSet<String>();
    for (var change : changes) {
      if (change == null || change.kind() != Kind.AVATAR_GRADE) continue;
      if (change.part() == null) continue; // 필수 값 없음은 avatarGrade에서 400.
      // 400 메시지는 보낸 값을 되돌리지 않는다(#1162 규칙, 보안 #1169).
      if (!seen.add(change.part())) throw invalid("AVATAR_GRADE의 같은 part가 두 번 있어요.");
    }
    if (seen.contains(AVATAR_ALL) && seen.size() > 1)
      throw invalid("AVATAR_GRADE의 part ALL은 다른 부위와 함께 쓸 수 없어요.");
    if (seen.contains("TOP")
        && seen.contains("BOTTOM")
        && CombatPowerRefineModel.avatarParts(refineCoefficients, loadout.avatars()).onePiece())
      throw invalid("한벌 아바타는 TOP·BOTTOM 가운데 하나로만 바꿀 수 있어요(상의·하의를 함께 바꿔요).");
  }

  private Planned avatarGrade(
      CharacterLoadout loadout, CombatPowerRefineModel.Model refineModel, Change change) {
    if (change.part() == null
        || !(AVATAR_PART_TYPES.containsKey(change.part()) || AVATAR_ALL.equals(change.part())))
      throw invalid("part는 " + String.join("·", AVATAR_PARTS) + " 중 하나여야 해요.");
    if (change.grade() == null || !AVATAR_TARGET_GRADES.contains(change.grade()))
      throw invalid(
          "AVATAR_GRADE의 grade는 " + String.join("·", AVATAR_TARGET_GRADES) + " 중 하나여야 해요.");
    var parts = CombatPowerRefineModel.avatarParts(refineCoefficients, loadout.avatars());
    boolean all = AVATAR_ALL.equals(change.part());
    var type = all ? null : AVATAR_PART_TYPES.get(change.part());
    var targetPct = avatarTargetPct(change.grade());
    var gradeName = AVATAR_GRADE_NAMES.get(change.grade());
    boolean pair =
        parts.onePiece()
            && (all
                || CombatPowerRefineModel.AVATAR_PARTS.get(2).equals(type)
                || CombatPowerRefineModel.AVATAR_PARTS.get(3).equals(type));
    var types =
        all || pair
            ? (all
                ? CombatPowerRefineModel.AVATAR_PARTS
                : List.of(
                    CombatPowerRefineModel.AVATAR_PARTS.get(2),
                    CombatPowerRefineModel.AVATAR_PARTS.get(3)))
            : List.of(type);
    var effect = new LinkedHashMap<String, AvatarPct>();
    var current = BigDecimal.ZERO;
    boolean unreadable = false;
    for (var partType : types) {
      var part = parts.part(partType);
      if (part.pct() == null) {
        unreadable = true;
        continue;
      }
      current = current.add(part.pct());
      effect.put(partType, new AvatarPct(part.pct(), targetPct));
    }
    var target = all ? "아바타 전체" : pair ? "한벌 아바타(상의·하의)" : type;
    var from = unreadable ? null : (all || pair ? "합계 " : "") + pctText(current);
    var to =
        gradeName
            + (change.grade().equals("NONE")
                ? ""
                : " " + pctText(targetPct.multiply(BigDecimal.valueOf(types.size()))));
    String reason = null;
    if (!avatarGradeEnabled) reason = AVATAR_GRADE_OFF;
    else if (refineModel.avatar() == null) reason = UNSUPPORTED_BASIS;
    else if (refineModel.avatar().reason() != null) reason = refineModel.avatar().reason();
    else if (unreadable) reason = AVATAR_UNREADABLE;
    else if (parts.bothBottoms() && (all || pair)) reason = AVATAR_BOTH_BOTTOMS;
    else if (pair && "LEGENDARY".equals(change.grade())) reason = AVATAR_LEGENDARY_ONE_PIECE;
    return new Planned(
        change, target, from, to, new AvatarGradeEffect(Map.copyOf(effect)), AVATAR_BASIS, reason);
  }

  /** 등급의 부위당 주스탯 %(비율): 전설·영웅은 재련 계수의 아바타 표(전설 2%·영웅 1%), 없음은 0. */
  private BigDecimal avatarTargetPct(String grade) {
    return switch (grade) {
      case "LEGENDARY" -> refineCoefficients.avatarStatPctByGrade().get("전설");
      case "HERO" -> refineCoefficients.avatarStatPctByGrade().get("영웅");
      default -> BigDecimal.ZERO;
    };
  }

  /** 비율(0.02) → "2%"(소수 끝 0 없음). */
  private static String pctText(BigDecimal ratio) {
    return ratio.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString() + "%";
  }

  /** 지금 아바타 부위 한 칸(검색 응답 avatarGrades): part, 등급(%에서 읽음), 덧입기만 있는 칸, 한벌. */
  public record AvatarGrade(String part, String grade, boolean overlay, boolean onePiece) {}

  /**
   * 지금 아바타 네 부위(계약 초안 §4, PM 총괄 07:1x): 등급은 적용 중인 아바타 툴팁의 주스탯 %에서 읽는다(2% LEGENDARY, 1% HERO, 0.5%
   * RARE, 아바타 없음·덧입기만 NONE, 읽지 못함·그 밖의 값 UNKNOWN). 이름·등급 글자는 보지 않는다. 한벌은 상의·하의 모두 그 등급(툴팁 % 반)에
   * onePiece=true. 스위치가 꺼져 있으면 빈 목록.
   */
  public List<AvatarGrade> avatarGrades(CharacterResult result) {
    if (!avatarGradeEnabled) return List.of();
    var parts =
        CombatPowerRefineModel.avatarParts(
            refineCoefficients, result.details().loadout().avatars());
    var rows = new ArrayList<AvatarGrade>();
    for (var code : List.of("WEAPON", "HEAD", "TOP", "BOTTOM")) {
      var part = parts.part(AVATAR_PART_TYPES.get(code));
      rows.add(new AvatarGrade(code, gradeOf(part.pct()), part.overlay(), part.onePiece()));
    }
    return List.copyOf(rows);
  }

  private static String gradeOf(BigDecimal pct) {
    if (pct == null) return "UNKNOWN";
    if (pct.signum() == 0) return "NONE";
    if (pct.compareTo(new BigDecimal("0.02")) == 0) return "LEGENDARY";
    if (pct.compareTo(new BigDecimal("0.01")) == 0) return "HERO";
    if (pct.compareTo(new BigDecimal("0.005")) == 0) return "RARE";
    return "UNKNOWN";
  }

  private static CharacterLoadout.Equipment equipment(CharacterLoadout loadout, Integer index) {
    if (index == null
        || index < 0
        || index >= loadout.equipment().size()
        || loadout.equipment().get(index) == null) throw notFound("장비 index " + index);
    return loadout.equipment().get(index);
  }

  /**
   * 연마 수치 표(polish-values)에서 부위·옵션·등급의 공식 수치. 같은 부위에 같은 이름의 %·고정값 옵션이 둘 다 있으면(귀걸이 공격력·무기 공격력) % 쪽은
   * 옵션 끝에 " %"를 붙여 고른다(예: "공격력 %"). 없으면 null.
   */
  static final String POLISH_TABLE_MISMATCH = "이 장신구의 아이템 레벨·등급에 맞는 연마 수치표를 아직 확인하지 않아 계산하지 않았어요.";

  private static final java.util.regex.Pattern TRADE_ITEM_LEVEL =
      java.util.regex.Pattern.compile("거래 제한 아이템 레벨\\s*([0-9][0-9,]*)");

  /**
   * 장신구가 연마 수치표(등급·아이템 레벨)와 같은 장신구인지. 공식 장신구 툴팁에는 '아이템 레벨 N' 줄이 없고 거래 가능한 장신구에만 '거래 제한 아이템 레벨 N' 줄이
   * 있다(계산 검증 원문 확인 10-25). 그래서 등급이 같고, (1) 거래 제한 아이템 레벨 줄이 있으면 그 레벨이 같을 때, (2) 없으면(거래 불가) 지금 연마 줄
   * 값이 모두 이 수치표의 그 부위 값일 때만 같은 장신구로 본다. 그 밖(모르면)은 아님.
   */
  public static boolean polishTableFits(
      CombatPowerPolishValues polishValues, CharacterLoadout.Equipment item) {
    if (polishValues.accessoryGrade() == null
        || !polishValues.accessoryGrade().equals(item.grade())
        || polishValues.itemLevel() == null
        || item.detail() == null) return false;
    var detail = item.detail();
    if (detail.itemLevel() != null) return polishValues.itemLevel().equals(detail.itemLevel());
    for (var line : detail.tradeLines() == null ? List.<String>of() : detail.tradeLines()) {
      var matcher = TRADE_ITEM_LEVEL.matcher(line == null ? "" : line);
      if (!matcher.find()) continue;
      // int를 넘는 숫자는 같은 장신구로 보지 않는다(500이 아님, #1172).
      try {
        return polishValues.itemLevel().equals(Integer.valueOf(matcher.group(1).replace(",", "")));
      } catch (NumberFormatException exception) {
        return false;
      }
    }
    if (detail.polishEffects().isEmpty()) return false;
    for (var polish : detail.polishEffects())
      if (polish == null || !tableHasValue(polishValues, item.type(), polish)) return false;
    return true;
  }

  /** 지금 연마 줄(이름·값)이 수치표의 그 부위 하·중·상 값 가운데 하나인지. */
  private static boolean tableHasValue(
      CombatPowerPolishValues polishValues, String part, CharacterLoadout.PolishEffect polish) {
    if (polish.name() == null || polish.value() == null) return false;
    var value = polish.value().strip();
    return polishValues.options().stream()
        .filter(row -> row.option().equals(polish.name()) && row.parts().contains(part))
        .anyMatch(
            row -> value.equals(row.low()) || value.equals(row.mid()) || value.equals(row.high()));
  }

  static String polishValue(
      CombatPowerPolishValues polishValues,
      String part,
      String option,
      String grade,
      CharacterLoadout.PolishEffect current) {
    var name = optionName(option);
    // 같은 줄의 등급만 바꾸면(웹 시뮬레이터) 옵션 이름이 지금 줄과 같다. 그때는 지금 줄 값이 %인지로 고르고, 옵션을 바꿀 때만 끝의 " %" 표시를 본다.
    boolean percent =
        current != null && name.equals(current.name()) && !option.strip().endsWith("%")
            ? current.value() != null && current.value().strip().endsWith("%")
            : option.strip().endsWith("%");
    var matches =
        polishValues.options().stream()
            .filter(value -> value.option().equals(name) && value.parts().contains(part))
            .toList();
    var value =
        matches.size() == 1
            ? matches.getFirst()
            : matches.stream().filter(item -> item.percent() == percent).findFirst().orElse(null);
    if (value == null) return null;
    return switch (grade) {
      case "LOW" -> value.low();
      case "MID" -> value.mid();
      case "HIGH" -> value.high();
      default -> null;
    };
  }

  private static boolean touchesWeapon(CombatPowerPolishModel.Line line) {
    return line.weaponFlat().signum() != 0 || line.weaponPct().signum() != 0;
  }

  /** 옵션 이름에서 % 구분 표시(" %")를 뗀다. */
  private static String optionName(String option) {
    var name = option.strip();
    return name.endsWith("%") ? name.substring(0, name.length() - 1).strip() : name;
  }

  /**
   * 카르마 레벨 최대(요청 상한). 공식 가이드 아크 패시브(2026-06-24)에는 숫자가 없다('랭크 단계별로 성장 가능한 레벨 구간이 다르게 적용') — 저장한 공식
   * 원문 82개에서 세 트리 모두 레벨 1~30, 30을 넘는 값 없음(계산 검증 2026-11-22). 랭크 × 레벨 교차 검사는 하지 않는다(공개되지 않음).
   */
  static final int KARMA_MAX_LEVEL = 30;

  private static final String ENLIGHTENMENT_RANK_BASIS =
      "깨달음 카르마 랭크마다 깨달음 포인트 +1(공식 가이드)로 바꾼 포인트 합의 전투력 배수(1 + 0.007 × 포인트, 100까지)의 비율을 공식 전투력에 곱했어요.";
  private static final String LEAP_RANK_BASIS =
      "도약 카르마 랭크마다 도약 포인트 +2(공식 가이드)로 바꾼 포인트 합의 전투력 배수(1 + 0.002 × 포인트)의 비율을 공식 전투력에 곱했어요.";
  private static final String EVOLUTION_RANK_BASIS =
      "진화 카르마 랭크의 전투력 배수(1 + 0.006 × 랭크)를 바꾼 비율을 공식 전투력에 곱한 모델값이에요(비교 기준 한 곳의 식, 다른 배수와 독립).";
  private static final String LEAP_LEVEL_BASIS =
      "도약 카르마 레벨의 전투력 배수(1 + 0.0002 × 레벨)를 바꾼 비율을 공식 전투력에 곱한 모델값이에요(비교 기준 한 곳의 식, 다른 배수와 독립).";
  private static final String KARMA_RANK_UNREAD = "카르마 랭크를 읽지 못해 계산하지 않았어요.";
  private static final String LEAP_LEVEL_UNREAD = "도약 카르마 레벨을 읽지 못해 계산하지 않았어요.";
  private static final String KARMA_INPUT_OFF = "카르마 랭크·레벨 전투력 계산은 아직 켜지 않아 계산하지 않았어요.";

  /** 같은 요청 안에서 트리마다 앞 변경까지 반영한 포인트·카르마 랭크(없으면 공식 값). */
  private static final class PassiveRun {
    private final Map<String, Integer> points = new HashMap<>();
    private final Map<String, Integer> ranks = new HashMap<>();

    int pointsOr(String tree, int official) {
      return points.getOrDefault(tree, official);
    }

    void setPoints(String tree, Integer value) {
      if (value != null) points.put(tree, value);
    }

    int rankOr(String tree, int official) {
      return ranks.getOrDefault(tree, official);
    }

    void setRank(String tree, int value) {
      ranks.put(tree, value);
    }
  }

  /** 모델값 줄(계약 초안 2026-11-22 §2): 진화 포인트(기울기)·진화 카르마 랭크·도약 카르마 레벨. */
  static boolean modelValue(Change change) {
    if (change.kind() != Kind.ARK_PASSIVE_POINT) return false;
    if (EVOLUTION.equals(change.tree())) return change.karmaLevel() == null;
    return LEAP.equals(change.tree()) && change.karmaLevel() != null;
  }

  /**
   * 스펙업 목록에 아크 패시브 포인트 줄을 둘지(PM 총괄 12-08 (b)): 세 트리 가운데 하나라도 최대보다 낮거나 읽지 못하면 true. 깨달음은 전투력에 세는
   * 상한(enlightenmentMaxPoints, 그 위 포인트는 전투력이 없다), 진화는 evolutionMaxPoints, 도약은 LEAP_MAX. 모두 최대면 더 얻어
   * 전투력이 오를 포인트가 없어 줄을 뺀다. 계산 숫자는 바꾸지 않는다.
   */
  public boolean arkPassivePointRoom(CharacterLoadout loadout) {
    return belowMax(loadout, ENLIGHTENMENT, arkPassiveCoefficients.enlightenmentMaxPoints())
        || belowMax(loadout, EVOLUTION, arkPassiveCoefficients.evolutionMaxPoints())
        || belowMax(loadout, LEAP, LEAP_MAX);
  }

  private boolean belowMax(CharacterLoadout loadout, String tree, int max) {
    var point = passivePoint(loadout, tree);
    return point == null || point.value() == null || point.value() < max;
  }

  private CharacterLoadout.PassivePoint passivePoint(CharacterLoadout loadout, String tree) {
    if (loadout.arkPassive() == null || tree == null) return null;
    return loadout.arkPassive().points().stream()
        .filter(item -> item != null && tree.equals(item.name()))
        .findFirst()
        .orElse(null);
  }

  /**
   * 카르마 랭크 바꾸기(0~6). 깨달음 +1·도약 +2 포인트를 같은 요청의 앞 변경 뒤 포인트에 더하고(범위 밖이면 400, 자르지 않음), 진화는 모델값 배수. 검사는
   * 스위치와 상관없고, 지금 랭크를 읽지 못하면 계산하지 않는다(0으로 보지 않음).
   */
  private Planned karmaRank(CharacterLoadout loadout, Change change, PassiveRun run) {
    range("karmaRank", change.karmaRank(), 0, CombatPowerRefineModel.KARMA_MAX_RANK);
    var tree = change.tree();
    if (!ENLIGHTENMENT.equals(tree) && !LEAP.equals(tree) && !EVOLUTION.equals(tree))
      throw invalid("karmaRank는 tree 진화·깨달음·도약에만 쓸 수 있어요.");
    var target = tree + " 카르마 랭크";
    int next = change.karmaRank();
    var to = String.valueOf(next);
    var point = passivePoint(loadout, tree);
    var official = point == null ? null : CombatPowerRefineModel.karmaRank(point.description());
    if (official == null || point.value() == null)
      return new Planned(change, target, null, to, null, null, KARMA_RANK_UNREAD);
    var from = String.valueOf(official);
    int previous = run.rankOr(tree, official);
    run.setRank(tree, next);
    if (EVOLUTION.equals(tree)) {
      if (!karmaCpEnabled)
        return new Planned(change, target, from, to, null, null, KARMA_INPUT_OFF);
      return new Planned(
          change,
          target,
          from,
          to,
          new KarmaFactorEffect(KarmaFactor.EVOLUTION_RANK, official, next),
          EVOLUTION_RANK_BASIS,
          null);
    }
    int perRank = ENLIGHTENMENT.equals(tree) ? 1 : 2;
    int max =
        ENLIGHTENMENT.equals(tree) ? arkPassiveCoefficients.enlightenmentLimitPoints() : LEAP_MAX;
    int points = run.pointsOr(tree, point.value()) + (next - previous) * perRank;
    if (points < 0 || points > max)
      // 400 KARMA_POINTS_OUT_OF_RANGE(웹이 코드로 문구를 고른다). 메시지는 전과 같다(트리·범위).
      throw new BusinessException(
          new Detailed(
              CharacterErrorCode.KARMA_POINTS_OUT_OF_RANGE.code(),
              CharacterErrorCode.KARMA_POINTS_OUT_OF_RANGE.httpStatus(),
              "카르마 랭크를 바꾼 " + tree + " 포인트 합이 0~" + max + " 밖이에요."));
    run.setPoints(tree, points);
    if (!karmaCpEnabled) return new Planned(change, target, from, to, null, null, KARMA_INPUT_OFF);
    return new Planned(
        change,
        target,
        from,
        to,
        new PassiveEffect(tree, point.value(), points),
        ENLIGHTENMENT.equals(tree) ? ENLIGHTENMENT_RANK_BASIS : LEAP_RANK_BASIS,
        null);
  }

  /** 도약 카르마 레벨 바꾸기(0~30, 모델값 배수). 스위치가 꺼져 있거나 지금 레벨을 읽지 못하면 계산하지 않는다. */
  private Planned leapKarmaLevel(CharacterLoadout loadout, Change change) {
    range("karmaLevel", change.karmaLevel(), 0, KARMA_MAX_LEVEL);
    var target = LEAP + " 카르마 레벨";
    var to = String.valueOf(change.karmaLevel());
    if (!karmaCpEnabled) return new Planned(change, target, null, to, null, null, KARMA_INPUT_OFF);
    var point = passivePoint(loadout, LEAP);
    var official = point == null ? null : CombatPowerRefineModel.karmaLevel(point.description());
    if (official == null)
      return new Planned(change, target, null, to, null, null, LEAP_LEVEL_UNREAD);
    return new Planned(
        change,
        target,
        String.valueOf(official),
        to,
        new KarmaFactorEffect(KarmaFactor.LEAP_LEVEL, official, change.karmaLevel()),
        LEAP_LEVEL_BASIS,
        null);
  }

  /** 카르마 배수(모델값): 진화 랭크 1 + 0.006·랭크, 도약 레벨 1 + 0.0002·레벨. */
  private BigDecimal karmaFactor(KarmaFactor factor, int value) {
    return factor == KarmaFactor.EVOLUTION_RANK
        ? com.loakraken.character.domain.CombatPowerArkPassiveModel.evolutionKarmaRank(
            arkPassiveCoefficients, value)
        : com.loakraken.character.domain.CombatPowerArkPassiveModel.leapKarmaLevel(
            arkPassiveCoefficients, value);
  }

  private static final String KARMA_BASIS =
      "깨달음 카르마 레벨마다 무기 공격력 +0.1%(전투력 W 항 안, 세 곳 일치)를 바꾼 비율을 공식 전투력에 곱했어요.";
  private static final String KARMA_UNREAD = "깨달음 카르마 레벨을 읽지 못해 계산하지 않았어요.";

  private static final String KARMA_OFF = "깨달음 카르마 레벨 전투력 계산은 아직 켜지 않아 계산하지 않았어요.";

  /** 깨달음 카르마 레벨 계산 스위치(spec-up.karma-cp.enabled, 기본 꺼짐). 스펙업 줄·단계와 /simulate가 같은 스위치를 본다. */
  private volatile boolean karmaCpEnabled;

  @org.springframework.beans.factory.annotation.Value("${spec-up.karma-cp.enabled:false}")
  void setKarmaCpEnabled(boolean enabled) {
    this.karmaCpEnabled = enabled;
  }

  /**
   * 깨달음 카르마 레벨 바꾸기: ARK_PASSIVE_POINT(tree 깨달음)에 karmaLevel을 넣는다(points·level 없음). 새 kind를 만들지 않아
   * 응답의 kind 값이 늘지 않고, 깨달음 포인트(points)와 헷갈리지 않게 자기 필드를 쓴다(PM 총괄 11-19).
   */
  public static Change karmaLevelChange(int level) {
    return new Change(
        Kind.ARK_PASSIVE_POINT,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        ENLIGHTENMENT,
        null,
        null,
        null,
        level);
  }

  /** 깨달음 카르마 레벨 변경인가(ARK_PASSIVE_POINT + karmaLevel). */
  public static boolean karmaChange(Change change) {
    return change.kind() == Kind.ARK_PASSIVE_POINT && change.karmaLevel() != null;
  }

  /**
   * 깨달음 카르마 레벨을 level로(0~30). 딜러가 아니면 compute가 역할 이유로 거른다(서포터 식은 비교 기준과 달라 계산하지 않음, PM 총괄 11-15).
   */
  private static Planned karma(
      CharacterLoadout loadout,
      CombatPowerRefineModel.Model refineModel,
      Change change,
      Integer level,
      boolean enabled) {
    range("karmaLevel", level, 0, KARMA_MAX_LEVEL);
    var target = "깨달음 카르마";
    var to = String.valueOf(level);
    // 스위치(spec-up.karma-cp.enabled)가 꺼져 있으면 시뮬레이터에 바로 넣어도 계산하지 않는다(검증 전 값이 나가지 않게, 코드 리뷰 #1004 P2).
    if (!enabled) return new Planned(change, target, null, to, null, null, KARMA_OFF);
    // 아크 패시브나 깨달음 포인트 줄이 없으면 카르마 레벨을 읽은 것이 아니다(0으로 보고 +3%를 내지 않게, 코드 리뷰 #1004 P3·재실행 P2).
    var current = CombatPowerRefineModel.observedKarmaLevel(loadout);
    if (current == null) return new Planned(change, target, null, to, null, null, KARMA_UNREAD);
    var from = String.valueOf(current);
    if (refineModel.unsupportedReason() != null)
      return new Planned(change, target, from, to, null, null, refineModel.unsupportedReason());
    return new Planned(
        change, target, from, to, new KarmaEffect(current, level), KARMA_BASIS, null);
  }

  private static Planned unsupported(Change change, String target, String from, String to) {
    return new Planned(change, target, from, to, null, null, UNSUPPORTED_BASIS);
  }

  /** 품질(#275): 무기는 추가 피해 배수, 방어구는 배수 1, 그 밖(장신구 등)은 아직 계산하지 않는다. */
  private Planned quality(
      CharacterLoadout.Equipment item, CharacterLoadout.EquipmentDetail detail, Change change) {
    var from = str(detail.quality());
    var to = str(change.quality());
    if (item.type() != null && CombatPowerEquipmentModel.ARMOR.contains(item.type()))
      return new Planned(
          change, item.name(), from, to, new NeutralEffect(), ARMOR_QUALITY_BASIS, null);
    if (!"무기".equals(item.type())) return unsupported(change, item.name(), from, to);
    // 추가 피해 = 10 + 20 × (품질/100)²(0~100 전부). 품질이 있는 무기만 여기까지 온다.
    var next = CombatPowerEquipmentModel.weaponAddDamage(change.quality());
    String reason =
        CombatPowerEquipmentModel.currentWeaponAddDamage(detail) == null || next == null
            ? "무기 품질을 읽지 못해 계산하지 않았어요."
            : null;
    return new Planned(
        change, item.name(), from, to, new WeaponQualityEffect(next), WEAPON_QUALITY_BASIS, reason);
  }

  /** 각인·스톤(#275): 계수표가 있는 유물 각인만, 현재 공식 설명값이 계수표와 같을 때만 계산한다. */
  private Planned engraving(
      Change change,
      String target,
      String from,
      EngravingEffect effect,
      CharacterLoadout.PassiveEngraving current) {
    var to = str(change.level());
    String reason = null;
    if (!CombatPowerEquipmentModel.supportsEngraving(equipmentCoefficients, effect.name()))
      reason = UNSUPPORTED_BASIS;
    else if (current == null) reason = "각인 정보가 없어 계산하지 않았어요.";
    else if (current.level() != null
        && CombatPowerEquipmentModel.engravingFactor(
                equipmentCoefficients,
                effect.name(),
                current.level(),
                current.abilityStoneLevel() == null ? 0 : current.abilityStoneLevel())
            == null) reason = LEVEL_UNCONFIRMED_BASIS;
    else if (!CombatPowerEquipmentModel.matchesOfficial(equipmentCoefficients, current))
      reason = "공식 각인 설명값이 계수표와 달라 계산하지 않았어요.";
    return new Planned(change, target, from, to, effect, ENGRAVING_BASIS, reason);
  }

  private static String str(Object value) {
    return value == null ? null : String.valueOf(value);
  }

  private static void range(String field, Integer value, int min, int max) {
    if (value == null || value < min || value > max)
      throw invalid(field + "는 " + min + "~" + max + " 범위여야 해요.");
  }

  private static void grade(String grade) {
    if (grade == null || !GRADES.contains(grade)) throw invalid("grade는 LOW·MID·HIGH 중 하나여야 해요.");
  }

  private static void text(String field, String value) {
    if (value == null || value.isBlank()) throw invalid(field + "가 필요해요.");
  }

  /** 범위 밖·필수 값 없음: 400 INVALID_REQUEST(메시지에 필드와 허용 범위). */
  static BusinessException invalid(String message) {
    return new BusinessException(new Detailed("INVALID_REQUEST", HttpStatus.BAD_REQUEST, message));
  }

  /** 캐시가 바뀌어 바꿀 대상이 캐릭터에 없음: 409 CHANGE_TARGET_NOT_FOUND(웹은 다시 불러오기를 띄움). */
  static BusinessException notFound(String target) {
    return new BusinessException(
        new Detailed(
            CharacterErrorCode.CHANGE_TARGET_NOT_FOUND.code(),
            CharacterErrorCode.CHANGE_TARGET_NOT_FOUND.httpStatus(),
            CharacterErrorCode.CHANGE_TARGET_NOT_FOUND.message() + " (" + target + ")"));
  }

  record Detailed(String code, HttpStatus httpStatus, String message) implements ErrorCode {}

  /** 입력 범위(계약 1절). 숫자 범위는 공식 근거 확인 전 예시라 verified=false다(B단계에서 공식 표로 채움). */
  public record Options(
      String ruleVersion,
      boolean verified,
      List<Integer> gemLevels,
      int refineMin,
      int refineMax,
      int advancedRefineMax,
      int qualityMax,
      List<Integer> engravingLevels,
      List<Integer> stoneLevels,
      List<String> arkPassiveTrees,
      List<String> coreGrades,
      int corePointMax,
      List<String> polishGrades,
      CombatPowerPolishValues polishValues,
      List<BraceletOption> braceletOptions,
      List<String> notes,
      List<String> avatarParts,
      List<String> avatarTargetGrades) {}

  /** 팔찌 옵션 하나(#327): BRACELET_EFFECT의 name으로 쓰는 계열 이름과 등급별 공식 문구. 빼기는 name "없음". */
  public record BraceletOption(String name, Map<String, String> grades) {}

  public Options options() {
    return new Options(
        ruleVersion(),
        false,
        List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
        10,
        25,
        40,
        100,
        List.of(0, 1, 2, 3, 4),
        List.of(0, 1, 2, 3, 4),
        List.of("진화", "깨달음", "도약"),
        CORE_GRADES,
        20,
        List.of("LOW", "MID", "HIGH"),
        polishValues,
        braceletCoefficients.families().stream()
            .map(
                family ->
                    new BraceletOption(
                        family.name(),
                        Map.of(
                            "LOW", family.text("LOW"),
                            "MID", family.text("MID"),
                            "HIGH", family.text("HIGH"))))
            .toList(),
        List.of(
            "숫자 범위는 B단계에서 공식 근거로 확정해요(verified=false).",
            "연마 수치는 공식 장비 툴팁 표본으로 확인한 고대 장신구 값이에요. 확인하지 못한 칸은 비워 둬요.",
            "팔찌 효과(BRACELET_EFFECT)의 name은 braceletOptions의 계열 이름이고, 그 줄을 빼려면 \"없음\"이에요. 전투 특성(치명·특화·신속) 줄 교체는 아직 계산하지 않아요."),
        avatarGradeEnabled ? AVATAR_PARTS : List.of(),
        avatarGradeEnabled ? AVATAR_TARGET_GRADES : List.of());
  }
}
