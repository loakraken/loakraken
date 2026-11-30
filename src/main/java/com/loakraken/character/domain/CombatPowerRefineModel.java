package com.loakraken.character.domain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 전투력 시뮬레이터 재련 단계(#319). 계산 검증 2026-10-11 18:05 모델 확정, 표본 verification/combat-power/의 재련 모델
 * 표본(2026-10-11). 근거·단계표는 리소스 combat-power/refine-coefficients.json.
 *
 * <p>R = √(S·W/6), F = 팔 보호구 "기본 공격력 +N", W = (무기 + 팔 보호구 무기 공격력 + 장신구 "무기 공격력 +N") × (1 + 장신구 "무기
 * 공격력 x%" + 깨달음 카르마 레벨 × 0.1%). S는 장비 주스탯으로 만든다(계산 검증 11-09 방어구 전투력 근본 원인): S = (Σ + 보정값) × mS, Σ =
 * 방어구 5·팔 보호구·장신구 5의 기본 효과 힘·민첩·지능 + 팔찌 힘·민첩·지능 줄, mS = 1 + 펫 1% 가정 + 아바타. 표시 기본 공격력에서 거꾸로 구하지
 * 않는다(표시값에는 전투력이 따라가지 않는 몫이 섞여 방어구 단계가 낮게 나왔다). 방어구 단계는 S' = S + Δ주스탯 × mS, 무기 단계는 W' = W + Δ무기 공격력
 * × (1 + 무기 공격력 %). 전투력 비 = (R·√(S'/S · W'/W) + F)/(R + F). 입력을 하나라도 공식 응답에서 읽지 못하면 계산하지 않는다(추정
 * 금지).
 */
public final class CombatPowerRefineModel {
  private static final MathContext MATH = MathContext.DECIMAL64;
  private static final BigDecimal SIX = BigDecimal.valueOf(6);
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  private static final Set<String> PARTS = Set.of("무기", "투구", "상의", "하의", "장갑", "어깨");
  private static final String ARM_GUARD = "완갑";
  private static final String JEONYUL = "전율";
  private static final String UPGRADE = "업화";
  private static final Pattern BASE_ATTACK_STAT = Pattern.compile("기본 공격력은\\s*(\\d[\\d,]*)");
  private static final Pattern FLAT_BASE_ATTACK = Pattern.compile("^기본 공격력 \\+(\\d[\\d,]*)$");
  private static final Pattern FLAT_WEAPON_ATTACK = Pattern.compile("^무기 공격력 \\+(\\d[\\d,]*)$");
  private static final Pattern POLISH_FLAT = Pattern.compile("^\\+(\\d[\\d,]*)$");
  private static final Pattern POLISH_PCT = Pattern.compile("^\\+(\\d+(?:\\.\\d+)?)%$");
  private static final Pattern KARMA_LEVEL = Pattern.compile("(\\d+)레벨");
  private static final Pattern MAIN_STAT = Pattern.compile("^(힘|민첩|지능) \\+(\\d[\\d,]*)$");
  private static final String BASE_EFFECT = "기본 효과";

  /** 직업 주스탯 이름을 읽는 부위: 방어구 5·팔 보호구(그 직업 줄 하나만 나온다). */
  private static final Set<String> ARMOR_STAT_PARTS =
      Set.of("투구", "상의", "하의", "장갑", "어깨", ARM_GUARD);

  /** S의 Σ에 넣는 부위: 방어구 5·팔 보호구·장신구 5(무기는 빼고, 팔찌는 따로). */
  private static final Set<String> MAIN_STAT_PARTS =
      Set.of("투구", "상의", "하의", "장갑", "어깨", ARM_GUARD, "목걸이", "귀걸이", "반지");

  private static final String WEAPON_ATTACK = "무기 공격력";

  private CombatPowerRefineModel() {}

  /** 리소스 combat-power/refine-coefficients.json. 비율은 소수(0.01 = 1%)다. */
  public record Coefficients(
      String ruleVersion,
      String source,
      BigDecimal petStatPct,
      String petAssumption,
      Map<String, BigDecimal> avatarStatPctByGrade,
      List<String> avatarStatTypes,
      BigDecimal karmaWeaponPctPerLevel,
      Map<String, Map<Integer, Long>> jeonyulStatTable,
      String upgradeSource,
      String upgradeOfficialTSource,
      Map<String, Map<Integer, Long>> upgradeOfficialT,
      Map<Integer, BigDecimal> advancedBonus,
      String armGuardSource,
      Map<Integer, ArmGuardLevel> armGuardTable,
      Map<String, BigDecimal> armGuardGradePct,
      Map<String, List<Integer>> armGuardGradeRange,
      BigDecimal mainStatOffset,
      String mainStatOffsetSource) {
    public Coefficients {
      java.util.Objects.requireNonNull(mainStatOffset, "mainStatOffset");
      armGuardTable = armGuardTable == null ? Map.of() : Map.copyOf(armGuardTable);
      armGuardGradePct = armGuardGradePct == null ? Map.of() : Map.copyOf(armGuardGradePct);
      armGuardGradeRange = armGuardGradeRange == null ? Map.of() : Map.copyOf(armGuardGradeRange);
      avatarStatPctByGrade = Map.copyOf(avatarStatPctByGrade);
      avatarStatTypes = List.copyOf(avatarStatTypes);
      var table = new HashMap<String, Map<Integer, Long>>();
      jeonyulStatTable.forEach((part, levels) -> table.put(part, Map.copyOf(levels)));
      jeonyulStatTable = Map.copyOf(table);
      var official = new HashMap<String, Map<Integer, Long>>();
      if (upgradeOfficialT != null)
        upgradeOfficialT.forEach((part, cells) -> official.put(part, Map.copyOf(cells)));
      upgradeOfficialT = Map.copyOf(official);
      advancedBonus = advancedBonus == null ? Map.of() : Map.copyOf(advancedBonus);
    }
  }

  public enum Family {
    JEONYUL,
    UPGRADE
  }

  /** 계산할 수 있는 부위 하나: 장비 순번, 부위 이름, 장비 계열(전율·업화), 지금 일반 재련 단계·상급 재련 단계. */
  public record Part(int index, String type, Family family, int level, int advanced) {}

  /** 바꾼 뒤 일반 재련 단계·상급 재련 단계. */
  public record Target(int level, int advanced) {}

  /** 팔 보호구 단계 하나(#341): 무기 공격력·주스탯·기본 공격력 +N. confirmed=false는 5단계 주기로 채운 칸(계산하지 않음). */
  public record ArmGuardLevel(
      long weaponAttack, long mainStat, long baseAttack, boolean confirmed) {}

  /** 팔 보호구 단계·등급(영웅·전설·유물·고대). */
  public record ArmGuard(int level, String grade) {}

  /** unsupportedReason이 있으면 재련 변화는 모두 계산하지 않는다. */
  public record Model(
      BigDecimal r,
      BigDecimal f,
      BigDecimal s,
      BigDecimal w,
      BigDecimal weaponPct,
      BigDecimal statMultiplier,
      Map<Integer, Part> parts,
      Map<Integer, String> partReasons,
      Coefficients coefficients,
      String unsupportedReason,
      ArmGuard armGuard,
      String armGuardReason,
      AvatarModel avatar) {
    public Model {
      parts = parts == null ? Map.of() : Map.copyOf(parts);
      partReasons = partReasons == null ? Map.of() : Map.copyOf(partReasons);
    }

    /** 아바타 모델 없이(재련 단계만 보는 시험). */
    public Model(
        BigDecimal r,
        BigDecimal f,
        BigDecimal s,
        BigDecimal w,
        BigDecimal weaponPct,
        BigDecimal statMultiplier,
        Map<Integer, Part> parts,
        Map<Integer, String> partReasons,
        Coefficients coefficients,
        String unsupportedReason,
        ArmGuard armGuard,
        String armGuardReason) {
      this(
          r,
          f,
          s,
          w,
          weaponPct,
          statMultiplier,
          parts,
          partReasons,
          coefficients,
          unsupportedReason,
          armGuard,
          armGuardReason,
          null);
    }

    /** 장비 index의 일반 재련을 level로 바꿀 수 있는지(상급 단계는 그대로). 안 되면 이유 문장. */
    public String cannotSet(int index, int level) {
      var part = parts.get(index);
      return cannotSetTarget(index, level, part == null ? 0 : part.advanced());
    }

    /** 장비 index의 상급 재련을 advanced로 바꿀 수 있는지(일반 단계는 그대로). */
    public String cannotSetAdvanced(int index, int advanced) {
      var part = parts.get(index);
      if (part != null && part.family() == Family.JEONYUL) return "전율 장비에는 상급 재련이 없습니다.";
      return cannotSetTarget(index, part == null ? 0 : part.level(), advanced);
    }

    private String cannotSetTarget(int index, int level, int advanced) {
      var reason = partReasons.get(index);
      if (reason != null) return reason;
      if (unsupportedReason != null) return unsupportedReason;
      var part = parts.get(index);
      if (part == null) return "이 장비의 재련 단계 계산식을 아직 확인하지 않아 계산하지 않았습니다.";
      if (stat(part, level, advanced) == null)
        return part.family() == Family.UPGRADE && "무기".equals(part.type())
            ? "이 단계 조합의 무기 수치를 아직 확인하지 않아 계산하지 않았습니다."
            : "이 장비 " + level + "단계의 수치를 아직 확인하지 않아 계산하지 않았습니다.";
      return null;
    }

    public Part part(int index) {
      return parts.get(index);
    }

    /** 팔 보호구를 level·grade로 바꿀 수 있는지. 안 되면 이유 문장. */
    public String cannotSetArmGuard(int level, String grade) {
      if (unsupportedReason != null) return unsupportedReason;
      if (armGuardReason != null) return armGuardReason;
      var row = coefficients.armGuardTable().get(level);
      if (row == null || !row.confirmed()) return "이 팔 보호구 단계의 수치는 아직 확인하지 않아 계산하지 않았습니다.";
      // 등급별 관측 범위(armGuardGradeRange)는 참고용이다. 비교 기준도 범위 밖 조합을 같은 식으로 계산한다(표본 +25 전설).
      if (coefficients.armGuardGradePct().get(grade) == null)
        return "이 팔 보호구 등급(" + grade + ")의 효과는 아직 확인하지 않아 계산하지 않았습니다.";
      return null;
    }

    /** 팔 보호구 등급을 바꿀 때 기본 공격력 % 변화(소수, 0.01 = 1%p). */
    public BigDecimal armGuardPctDelta(ArmGuard target) {
      if (armGuard == null || target == null) return BigDecimal.ZERO;
      return coefficients
          .armGuardGradePct()
          .get(target.grade())
          .subtract(coefficients.armGuardGradePct().get(armGuard.grade()));
    }

    /** 장비 index → 새 일반 재련 단계(상급은 그대로)로 바꾼 상태의 전투력 비. 계산할 수 없으면 null. */
    public BigDecimal ratio(Map<Integer, Integer> levels) {
      return ratio(levels, BigDecimal.ZERO);
    }

    /** 재련 단계 변화와 함께 고정 무기 공격력이 weaponFlatDelta만큼 바뀐 상태(팔찌 #327)의 전투력 비. */
    public BigDecimal ratio(Map<Integer, Integer> levels, BigDecimal weaponFlatDelta) {
      return ratio(levels, weaponFlatDelta, BigDecimal.ZERO);
    }

    /** 위에 더해 주스탯(힘·민첩·지능)이 mainStatDelta만큼 바뀐 상태(팔찌 #332): S' = S + Δ × mS. */
    public BigDecimal ratio(
        Map<Integer, Integer> levels, BigDecimal weaponFlatDelta, BigDecimal mainStatDelta) {
      var targets = new HashMap<Integer, Target>();
      for (var entry : levels.entrySet()) {
        var part = parts.get(entry.getKey());
        if (part == null) return null;
        targets.put(entry.getKey(), new Target(entry.getValue(), part.advanced()));
      }
      return ratioTargets(targets, weaponFlatDelta, mainStatDelta);
    }

    /** 장비 index → (일반, 상급) 단계로 바꾼 상태의 전투력 비(#333). 계산할 수 없으면 null. */
    public BigDecimal ratioTargets(
        Map<Integer, Target> targets, BigDecimal weaponFlatDelta, BigDecimal mainStatDelta) {
      return ratioFull(targets, weaponFlatDelta, BigDecimal.ZERO, mainStatDelta, null);
    }

    /**
     * 위에 더해 팔 보호구 단계가 바뀐 상태(#341): S·W에 단계표 차이를 더하고 F를 새 단계 값으로 바꾼 (R' + F')/(R + F). 등급의 기본 공격력 %
     * 변화(q)는 보석 모델 q와 함께 시뮬레이터가 곱한다.
     */
    public BigDecimal ratioFull(
        Map<Integer, Target> targets,
        BigDecimal weaponFlatDelta,
        BigDecimal weaponPctDelta,
        BigDecimal mainStatDelta,
        ArmGuard armGuardTarget) {
      return ratioFull(
          targets, weaponFlatDelta, weaponPctDelta, mainStatDelta, armGuardTarget, null);
    }

    /**
     * 위에 더해 아바타 주스탯 %가 바뀐 상태(AVATAR_GRADE, 계산 검증 아바타 등급 명세 2026-11-29 §2): mS가 nextStatMultiplier로
     * 바뀌면 S' = (S/mS + Σ Δ주스탯) × mS'. 같은 요청의 방어구·팔 보호구·팔찌 주스탯 단계도 새 mS를 곱한다(순서와 상관없음). null이거나 지금
     * mS와 같으면 지금 규칙(S' = S + Δ × mS) 그대로다.
     */
    public BigDecimal ratioFull(
        Map<Integer, Target> targets,
        BigDecimal weaponFlatDelta,
        BigDecimal weaponPctDelta,
        BigDecimal mainStatDelta,
        ArmGuard armGuardTarget,
        BigDecimal nextStatMultiplier) {
      if (unsupportedReason != null) return null;
      boolean avatarMoved =
          nextStatMultiplier != null && nextStatMultiplier.compareTo(statMultiplier) != 0;
      if (avatarMoved && nextStatMultiplier.signum() <= 0) return null;
      var nextF = f;
      if (armGuardTarget != null) {
        if (armGuard == null) return null;
        var from = coefficients.armGuardTable().get(armGuard.level());
        var to = coefficients.armGuardTable().get(armGuardTarget.level());
        if (from == null || to == null || !to.confirmed()) return null;
        weaponFlatDelta =
            weaponFlatDelta.add(BigDecimal.valueOf(to.weaponAttack() - from.weaponAttack()));
        mainStatDelta = mainStatDelta.add(BigDecimal.valueOf(to.mainStat() - from.mainStat()));
        nextF = BigDecimal.valueOf(to.baseAttack());
      }
      // 아바타가 바뀌면 S를 mS로 나눈 장비 주스탯 몫(Σ + 보정값)에서 다시 쌓는다. 안 바뀌면 지금과 같은 식(값이 바이트 단위로 같다).
      var multiplier = avatarMoved ? nextStatMultiplier : statMultiplier;
      var statBase = avatarMoved ? s.divide(statMultiplier, MATH) : null;
      var statSteps = mainStatDelta;
      var nextS = avatarMoved ? null : s.add(mainStatDelta.multiply(statMultiplier, MATH), MATH);
      var nextW = w.add(weaponFlatDelta.multiply(BigDecimal.ONE.add(weaponPct), MATH), MATH);
      // 연마 무공% 교체(#325): W = (고정 무기 공격력 합) × (1 + 무공%)라 무공%가 바뀌면 고정 합에 새 (1 + 무공%)를 곱한다.
      var nextWeaponPct = weaponPct.add(weaponPctDelta, MATH);
      if (weaponPctDelta.signum() != 0) {
        if (BigDecimal.ONE.add(nextWeaponPct).signum() <= 0) return null;
        nextW =
            nextW
                .divide(BigDecimal.ONE.add(weaponPct), MATH)
                .multiply(BigDecimal.ONE.add(nextWeaponPct), MATH);
      }
      for (var entry : targets.entrySet()) {
        var part = parts.get(entry.getKey());
        if (part == null) return null;
        var from = stat(part, part.level(), part.advanced());
        var to = stat(part, entry.getValue().level(), entry.getValue().advanced());
        if (from == null || to == null) return null;
        var delta = to.subtract(from);
        if ("무기".equals(part.type()))
          nextW = nextW.add(delta.multiply(BigDecimal.ONE.add(nextWeaponPct), MATH), MATH);
        else if (avatarMoved) statSteps = statSteps.add(delta, MATH);
        else nextS = nextS.add(delta.multiply(statMultiplier, MATH), MATH);
      }
      if (avatarMoved) nextS = statBase.add(statSteps, MATH).multiply(multiplier, MATH);
      if (nextS.signum() <= 0 || nextW.signum() <= 0) return null;
      var scale = nextS.divide(s, MATH).multiply(nextW.divide(w, MATH), MATH).sqrt(MATH);
      return r.multiply(scale, MATH).add(nextF, MATH).divide(r.add(f, MATH), MATH);
    }

    private BigDecimal stat(Part part, int level, int advanced) {
      return CombatPowerRefineModel.stat(coefficients, part.type(), part.family(), level, advanced);
    }
  }

  /** 아바타 주스탯 % 합(비율)과 계산하지 못한 이유. */
  public record AvatarStat(BigDecimal sum, String reason) {}

  private static final Pattern AVATAR_STAT = Pattern.compile("^(힘|민첩|지능) \\+(\\d+(?:\\.\\d+)?)%$");
  private static final String TOP = "상의 아바타";
  private static final String BOTTOM = "하의 아바타";

  /**
   * 아바타 주스탯 %(E29, 검증 표본 official-avatar-stat-2026-10-12.json). 공식 툴팁의 "힘·민첩·지능 +n%"를 그대로 읽고, 줄이 없을
   * 때만 등급 표를 쓴다. 부위(무기·머리·상의·하의)마다 안쪽·겉 중 큰 값을 더한다. 한벌 아바타는 상의 칸 하나에 상의·하의 두 부위 값(예: 영웅 2% = 1% +
   * 1%)이 붙어 있어, 상의 칸의 공식 %가 그 등급 부위 값보다 크면 반씩 상의·하의 부위로 나눈다(한벌만 입어도 하의 1%를 놓치지 않고, 안쪽 아바타와 겹치면 부위마다
   * 큰 값). 덧입기 칸에 입어 공식 툴팁에 '적용되지 않는 상태' 줄이 붙은 아바타(effectsDisabled=true)는 그 칸의 능력이 적용되지 않으므로 뺀다. 줄이
   * 없거나 모르면(null) 센다.
   */
  public static AvatarStat avatarStat(Coefficients c, List<CharacterLoadout.Avatar> avatars) {
    var best = new java.util.HashMap<String, BigDecimal>();
    String reason = null;
    for (var avatar : avatars) {
      if (avatar == null) continue;
      // Type을 읽지 못한 아바타에 힘·민첩·지능 %가 있으면 어느 부위인지 몰라 mS를 정할 수 없다(건너뛰면 mS가 낮게 계산됨, #1179).
      if (avatar.type() == null) {
        // 덧입기(효과 없음) 아바타는 어차피 0이라 막지 않는다.
        if (officialAvatarPct(avatar) != null
            && !Boolean.TRUE.equals(avatar.effectsDisabled())
            && reason == null) reason = AVATAR_TYPE_UNREADABLE;
        continue;
      }
      if (!c.avatarStatTypes().contains(avatar.type())) continue;
      if (Boolean.TRUE.equals(avatar.effectsDisabled())) continue;
      var table = avatar.grade() == null ? null : c.avatarStatPctByGrade().get(avatar.grade());
      var pct = officialAvatarPct(avatar);
      if (pct == null) pct = table;
      if (pct == null) {
        // 등급 글자도 없고 툴팁 %도 읽지 못하면 캐릭터 정보를 읽지 못한 것(CHARACTER_DATA_UNREADABLE).
        // 등급은 있는데 표에 없으면(희귀 등) 계산식 확인 전(MODEL_UNCONFIRMED).
        if (reason == null)
          reason =
              avatar.grade() == null
                  ? "아바타의 힘·민첩·지능 %를 읽지 못해 계산하지 않았습니다."
                  : "아바타 등급(" + avatar.grade() + ")의 능력치 효과를 아직 확인하지 않아 계산하지 않았습니다.";
        continue;
      }
      if (TOP.equals(avatar.type()) && table != null && pct.compareTo(table) > 0) {
        var half = pct.divide(BigDecimal.TWO, MATH);
        best.merge(TOP, half, BigDecimal::max);
        best.merge(BOTTOM, half, BigDecimal::max);
      } else best.merge(avatar.type(), pct, BigDecimal::max);
    }
    return new AvatarStat(best.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add), reason);
  }

  /** 아바타 부위(주스탯 %가 붙는 네 부위, 공식 아바타 Type). */
  public static final List<String> AVATAR_PARTS = List.of("무기 아바타", "머리 아바타", TOP, BOTTOM);

  /**
   * 부위 하나의 지금 주스탯 %(비율, {@link #avatarStat}과 같은 규칙). pct가 null이면 그 부위 아바타의 %를 읽지 못했다. overlay는 그
   * 부위에 덧입기(효과 없음) 아바타만 있어 0%인 경우, onePiece는 한벌 아바타가 상의·하의를 함께 채운 경우(두 부위 모두 true).
   */
  public record AvatarPart(String type, BigDecimal pct, boolean overlay, boolean onePiece) {}

  /**
   * 아바타 부위 네 칸의 지금 주스탯 %(AVATAR_GRADE, 계산 검증 아바타 등급 명세 2026-11-29 §1). 합은 {@link #avatarStat}의 sum과
   * 같다(읽지 못한 칸이 없을 때). 한벌 아바타와 따로 입은 하의(효과 있음)가 함께 있으면 bothBottoms=true다(하의 몫이 어느 쪽인지 모름).
   */
  public record AvatarParts(List<AvatarPart> parts, boolean bothBottoms) {
    public AvatarParts {
      parts = List.copyOf(parts);
    }

    public AvatarPart part(String type) {
      for (var part : parts) if (part.type().equals(type)) return part;
      return null;
    }

    public boolean onePiece() {
      var top = part(TOP);
      return top != null && top.onePiece();
    }
  }

  public static AvatarParts avatarParts(Coefficients c, List<CharacterLoadout.Avatar> avatars) {
    var best = new HashMap<String, BigDecimal>();
    var applied = new java.util.HashSet<String>();
    var overlaid = new java.util.HashSet<String>();
    var unreadable = new java.util.HashSet<String>();
    boolean onePiece = false;
    boolean ownBottom = false;
    // 힘·민첩·지능 %가 있는(덧입기 아닌) 아바타의 Type이 없으면 어느 부위인지 몰라 네 부위 모두 읽지 못함(UNKNOWN, 코드 리뷰 #1181 P2).
    boolean typeUnknownStat = false;
    for (var avatar : avatars) {
      if (avatar == null) continue;
      if (avatar.type() == null) {
        if (officialAvatarPct(avatar) != null && !Boolean.TRUE.equals(avatar.effectsDisabled()))
          typeUnknownStat = true;
        continue;
      }
      if (!c.avatarStatTypes().contains(avatar.type())) continue;
      if (Boolean.TRUE.equals(avatar.effectsDisabled())) {
        overlaid.add(avatar.type());
        continue;
      }
      applied.add(avatar.type());
      // 효과가 적용되는 하의는 %와 상관없이 센다(0%·읽지 못함도, 코드 리뷰 #1169 P3).
      if (BOTTOM.equals(avatar.type())) ownBottom = true;
      var table = avatar.grade() == null ? null : c.avatarStatPctByGrade().get(avatar.grade());
      // 툴팁 %만 읽는다(등급 이름으로 채우지 않음, PM 총괄 20:56). 등급 표는 한벌을 가려낼 때만 쓴다.
      var pct = officialAvatarPct(avatar);
      if (pct == null) {
        unreadable.add(avatar.type());
        continue;
      }
      if (TOP.equals(avatar.type()) && table != null && pct.compareTo(table) > 0) {
        // 한벌은 정확히 등급 %의 두 배일 때만(명세 §1). 그 밖의 값은 상의·하의 몫을 알 수 없어 두 칸 모두 읽지 못함으로 둔다(코드 리뷰 #1169 P3).
        if (pct.compareTo(table.multiply(BigDecimal.TWO)) != 0) {
          unreadable.add(TOP);
          unreadable.add(BOTTOM);
          continue;
        }
        onePiece = true;
        var half = pct.divide(BigDecimal.TWO, MATH);
        best.merge(TOP, half, BigDecimal::max);
        best.merge(BOTTOM, half, BigDecimal::max);
      } else best.merge(avatar.type(), pct, BigDecimal::max);
    }
    var parts = new java.util.ArrayList<AvatarPart>();
    for (var type : AVATAR_PARTS) {
      boolean pair = onePiece && (TOP.equals(type) || BOTTOM.equals(type));
      boolean covered = applied.contains(type) || (pair && BOTTOM.equals(type));
      parts.add(
          new AvatarPart(
              type,
              typeUnknownStat || unreadable.contains(type)
                  ? null
                  : best.getOrDefault(type, BigDecimal.ZERO),
              !covered && overlaid.contains(type),
              pair));
    }
    return new AvatarParts(parts, onePiece && ownBottom);
  }

  /** 공식 아바타 툴팁의 "힘·민첩·지능 +n%"(비율). 줄이 없으면 null. */
  private static BigDecimal officialAvatarPct(CharacterLoadout.Avatar avatar) {
    for (var line : avatar.effects()) {
      var matcher = AVATAR_STAT.matcher(line.strip());
      if (matcher.matches()) return new BigDecimal(matcher.group(2)).divide(HUNDRED, MATH);
    }
    return null;
  }

  /**
   * 부위 수치. 전율은 단계표(상급 0만). 업화는 floor(T(5·일반 + 상급) × (1 + 30단계 2% + 40단계 3%))이고 T는 부위마다 공식 아이템 사전 표
   * (upgradeOfficialT, 2026-11-02, 지수 55~165). 표에 없는 칸은 계산하지 않는다(null). 반올림이 아니라 버림이다(공식 표 상급
   * 30·40단계 칸 모두 버림과 같음).
   */
  public static BigDecimal stat(
      Coefficients c, String type, Family family, int level, int advanced) {
    if (family == Family.JEONYUL) {
      if (advanced != 0) return null;
      var table = c.jeonyulStatTable().get(type);
      var value = table == null ? null : table.get(level);
      return value == null ? null : BigDecimal.valueOf(value);
    }
    if (level < 0 || advanced < 0 || advanced > 40) return null;
    int index = 5 * level + advanced;
    var table = c.upgradeOfficialT().get(type);
    var cell = table == null ? null : table.get(index);
    if (cell == null) return null;
    var bonus = BigDecimal.ONE;
    for (var entry : c.advancedBonus().entrySet())
      if (advanced >= entry.getKey()) bonus = bonus.add(entry.getValue());
    return BigDecimal.valueOf(cell).multiply(bonus, MATH).setScale(0, RoundingMode.FLOOR);
  }

  static final String WEAPON_CORE = "혼돈의 별 코어 : 무기";

  /**
   * 혼돈의 별 코어 : 무기의 무기 공격력(고정 +N, +%). 포인트 구간 10·14·17·18·19·20, 등급 유물·고대(비교 기준 원본 모듈 21818·50080의
   * 표와 같은 값). 포인트는 그 구간 이상이면 그 구간 효과(10~13 → 10, 14~16 → 14) — 게임 코어 옵션 발동 기준. 원본은 정확히 같은 포인트만 찾아
   * 15·16 포인트에서 0이 된다(증명된 차이).
   */
  private static final Map<Integer, BigDecimal[]> WEAPON_CORE_RELIC =
      Map.of(
          10, new BigDecimal[] {new BigDecimal("1300"), BigDecimal.ZERO},
          14, new BigDecimal[] {new BigDecimal("1300"), new BigDecimal("0.75")},
          17, new BigDecimal[] {new BigDecimal("3900"), new BigDecimal("2.25")},
          18, new BigDecimal[] {new BigDecimal("3900"), new BigDecimal("2.48")},
          19, new BigDecimal[] {new BigDecimal("3900"), new BigDecimal("2.71")},
          20, new BigDecimal[] {new BigDecimal("3900"), new BigDecimal("2.94")});

  private static final Map<Integer, BigDecimal[]> WEAPON_CORE_ANCIENT =
      Map.of(
          10, new BigDecimal[] {new BigDecimal("1300"), BigDecimal.ZERO},
          14, new BigDecimal[] {new BigDecimal("1300"), new BigDecimal("0.75")},
          17, new BigDecimal[] {new BigDecimal("5200"), new BigDecimal("3")},
          18, new BigDecimal[] {new BigDecimal("5200"), new BigDecimal("3.23")},
          19, new BigDecimal[] {new BigDecimal("5200"), new BigDecimal("3.46")},
          20, new BigDecimal[] {new BigDecimal("5200"), new BigDecimal("3.69")});

  /** 무기 코어 무기 공격력. pct는 백분율(3이면 3%). 코어가 없으면 0. 읽지 못하거나 표에 없는 등급이면 reason. */
  record WeaponCore(BigDecimal flat, BigDecimal pct, String reason) {}

  static WeaponCore weaponCore(CharacterLoadout loadout) {
    var none = new WeaponCore(BigDecimal.ZERO, BigDecimal.ZERO, null);
    if (loadout.arkGrid() == null) return none;
    for (var slot : loadout.arkGrid().slots()) {
      if (slot == null) continue;
      // 이름을 읽지 못한 코어는 무기 코어인지 알 수 없어 0으로 두지 않는다(코드 리뷰 10-25).
      if (slot.name() == null)
        return new WeaponCore(BigDecimal.ZERO, BigDecimal.ZERO, "아크 그리드 코어 이름을 읽지 못해 계산하지 않았습니다.");
      if (!slot.name().strip().startsWith(WEAPON_CORE)) continue;
      if (slot.point() == null || slot.grade() == null)
        return new WeaponCore(BigDecimal.ZERO, BigDecimal.ZERO, "무기 코어의 등급·포인트를 읽지 못해 계산하지 않았습니다.");
      var table =
          "고대".equals(slot.grade())
              ? WEAPON_CORE_ANCIENT
              : "유물".equals(slot.grade()) ? WEAPON_CORE_RELIC : null;
      if (table == null)
        return new WeaponCore(
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            "무기 코어 등급(" + slot.grade() + ")의 무기 공격력을 아직 확인하지 않아 계산하지 않았습니다.");
      int point = slot.point();
      int bucket = point >= 17 ? Math.min(point, 20) : point >= 14 ? 14 : point >= 10 ? 10 : 0;
      var row = table.get(bucket);
      return row == null ? none : new WeaponCore(row[0], row[1], null);
    }
    return none;
  }

  /** S의 Σ(주스탯 합)와 읽지 못한 이유. */
  public record MainStatSum(BigDecimal sum, String reason) {}

  /**
   * Σ = 방어구 5·팔 보호구·장신구 5의 기본 효과 힘·민첩·지능 +N + 팔찌의 직업 주스탯 줄. 직업 주스탯은 방어구·팔 보호구 기본 효과에 나오는 줄
   * 이름이다(방어구에는 그 직업 줄 하나만 나온다). 장신구는 세 줄이 같은 값이라 그 이름 줄(이름을 모르면 첫 줄), 팔찌는 그 이름 줄만 더한다(다른 직업 몫은 효과
   * 없음, 계산 검증·코드 리뷰 11-09). 비어 있는 부위는 0이고, 있는 장비의 값을 읽지 못하면 계산하지 않는다(추정 금지).
   */
  public static MainStatSum mainStatSum(CharacterLoadout loadout) {
    String statName = null;
    for (var item : loadout.equipment()) {
      if (item == null
          || item.type() == null
          || !ARMOR_STAT_PARTS.contains(item.type())
          || item.detail() == null) continue;
      var line = mainStatLine(item.detail(), null);
      if (line != null) {
        statName = line.group(1);
        break;
      }
    }
    var sum = BigDecimal.ZERO;
    for (var item : loadout.equipment()) {
      if (item == null || item.type() == null || !MAIN_STAT_PARTS.contains(item.type())) continue;
      var line = item.detail() == null ? null : mainStatLine(item.detail(), statName);
      if (line == null)
        return new MainStatSum(null, "장비(" + item.type() + ")의 힘·민첩·지능을 읽지 못해 계산하지 않았습니다.");
      sum = sum.add(new BigDecimal(line.group(2).replace(",", "")));
    }
    var bracelet = CombatPowerBraceletModel.mainStat(loadout, statName);
    if (bracelet == null) return new MainStatSum(null, "직업 주스탯을 알 수 없어 팔찌 힘·민첩·지능 줄을 계산하지 않았습니다.");
    return new MainStatSum(sum.add(bracelet), null);
  }

  /** 기본 효과의 힘·민첩·지능 +N 줄. name이 있으면 그 이름 줄만, 없으면 첫 줄. 없으면 null. */
  private static Matcher mainStatLine(CharacterLoadout.EquipmentDetail detail, String name) {
    for (var group : detail.effects()) {
      if (group == null || !BASE_EFFECT.equals(group.title())) continue;
      for (var line : group.lines()) {
        var matcher = line == null ? null : MAIN_STAT.matcher(line.strip());
        if (matcher != null && matcher.matches() && (name == null || name.equals(matcher.group(1))))
          return matcher;
      }
    }
    return null;
  }

  /** 캐릭터 하나의 재련 모델. baseAttackPct는 보석 모델이 구한 지금 기본 공격력 %(백분율, null이면 계산하지 않음). */
  public static Model of(
      Coefficients c,
      CharacterLoadout loadout,
      List<CharacterProfile.Stat> stats,
      BigDecimal baseAttackPct) {
    var parts = new HashMap<Integer, Part>();
    var partReasons = new HashMap<Integer, String>();
    for (int index = 0; index < loadout.equipment().size(); index++) {
      var item = loadout.equipment().get(index);
      if (item == null
          || item.type() == null
          || !PARTS.contains(item.type())
          || item.detail() == null) continue;
      var level = item.detail().refineLevel();
      int advanced =
          item.detail().advancedRefineLevel() == null ? 0 : item.detail().advancedRefineLevel();
      if (item.name() != null && item.name().contains(UPGRADE) && level != null) {
        if (stat(c, item.type(), Family.UPGRADE, level, advanced) == null)
          partReasons.put(
              index,
              "무기".equals(item.type())
                  ? "이 단계 조합의 무기 수치를 아직 확인하지 않아 계산하지 않았습니다."
                  : "지금 재련 단계의 수치를 아직 확인하지 않아 계산하지 않았습니다.");
        else parts.put(index, new Part(index, item.type(), Family.UPGRADE, level, advanced));
        continue;
      }
      if (item.name() == null || !item.name().contains(JEONYUL))
        partReasons.put(index, "전율·업화 장비만 계산합니다(에스더 등 그 밖의 장비 단계표는 아직 확인하지 않음).");
      else if (advanced != 0) partReasons.put(index, "전율 장비에는 상급 재련이 없습니다.");
      else if (level == null
          || !c.jeonyulStatTable().getOrDefault(item.type(), Map.of()).containsKey(level))
        partReasons.put(index, "지금 재련 단계의 수치를 아직 확인하지 않아 계산하지 않았습니다.");
      else parts.put(index, new Part(index, item.type(), Family.JEONYUL, level, 0));
    }
    String reason = null;
    var b = baseAttack(stats);
    if (b == null) reason = "공식 기본 공격력(공격력 Tooltip)을 읽지 못해 계산하지 않았습니다.";
    else if (baseAttackPct == null) reason = "기본 공격력 % 합(보석·스톤·팔 보호구)을 확정하지 못해 재련 변화는 계산하지 않았습니다.";
    var equipmentType = equipmentTypeReason(loadout);
    if (equipmentType != null && reason == null) reason = equipmentType;
    var armGuardFlat = armGuardFlat(loadout);
    if (armGuardFlat.reason() != null && reason == null) reason = armGuardFlat.reason();
    var f = armGuardFlat.reason() == null ? armGuardFlat.value() : BigDecimal.ZERO;
    BigDecimal flatWeapon = null;
    BigDecimal weaponPct = BigDecimal.ZERO;
    BigDecimal accessoryFlat = BigDecimal.ZERO;
    for (var item : loadout.equipment()) {
      if (item == null || item.detail() == null) continue;
      if ("무기".equals(item.type())) flatWeapon = flat(item.detail(), FLAT_WEAPON_ATTACK);
      if (ARM_GUARD.equals(item.type())) {
        var armGuardWeapon = flat(item.detail(), FLAT_WEAPON_ATTACK);
        if (armGuardWeapon != null) accessoryFlat = accessoryFlat.add(armGuardWeapon);
      }
      for (var polish : item.detail().polishEffects()) {
        if (polish == null || !WEAPON_ATTACK.equals(polish.name()) || polish.value() == null)
          continue;
        var value = polish.value().strip();
        var pct = POLISH_PCT.matcher(value);
        var plain = POLISH_FLAT.matcher(value);
        if (pct.matches()) weaponPct = weaponPct.add(new BigDecimal(pct.group(1)).divide(HUNDRED));
        else if (plain.matches())
          accessoryFlat = accessoryFlat.add(new BigDecimal(plain.group(1).replace(",", "")));
        else if (reason == null) reason = "장신구 무기 공격력 연마 값(" + value + ")을 읽지 못해 계산하지 않았습니다.";
      }
    }
    // 팔찌 "무기 공격력 +N"·"무기 공격력이 N 증가한다"의 고정 N도 W에 넣는다(버프 부분은 빼고, 계산 검증 10-11 23:45).
    accessoryFlat = accessoryFlat.add(CombatPowerBraceletModel.weaponFlat(loadout));
    // 아크 그리드 혼돈의 별 코어 : 무기 — 무기 공격력 +N은 W의 고정값, +%는 무기 공격력 %에 넣는다(코드 리뷰 10-25 P0-3).
    var core = weaponCore(loadout);
    if (core.reason() != null && reason == null) reason = core.reason();
    accessoryFlat = accessoryFlat.add(core.flat());
    weaponPct = weaponPct.add(core.pct().divide(HUNDRED));
    if (flatWeapon == null && reason == null)
      reason = "무기 공격력(무기 Tooltip 기본 효과)을 읽지 못해 계산하지 않았습니다.";
    var karma = karmaLevel(loadout);
    if (karma == null && reason == null) reason = "깨달음 아크 패시브 레벨을 읽지 못해 계산하지 않았습니다.";
    var avatarStat = avatarStat(c, loadout.avatars());
    if (avatarStat.reason() != null && reason == null) reason = avatarStat.reason();
    var statMultiplier = BigDecimal.ONE.add(c.petStatPct()).add(avatarStat.sum());
    var mainStats = mainStatSum(loadout);
    if (mainStats.reason() != null && reason == null) reason = mainStats.reason();
    ArmGuard armGuard = null;
    String armGuardReason = "팔 보호구가 없어 계산하지 않았습니다.";
    for (var item : loadout.equipment()) {
      if (item == null || !ARM_GUARD.equals(item.type()) || item.detail() == null) continue;
      var level = item.detail().refineLevel();
      var row = level == null ? null : c.armGuardTable().get(level);
      if (item.name() == null || !item.name().contains(JEONYUL))
        armGuardReason = "전율 팔 보호구만 계산합니다.";
      else if (row == null || !row.confirmed())
        armGuardReason = "지금 팔 보호구 단계의 수치를 아직 확인하지 않아 계산하지 않았습니다.";
      else if (item.grade() == null || c.armGuardGradePct().get(item.grade()) == null)
        armGuardReason = "지금 팔 보호구 등급(" + item.grade() + ")의 효과는 아직 확인하지 않아 계산하지 않았습니다.";
      else if (BigDecimal.valueOf(row.baseAttack()).compareTo(f) != 0)
        armGuardReason = "지금 팔 보호구 수치가 단계표와 달라 계산하지 않았습니다.";
      else {
        armGuard = new ArmGuard(level, item.grade());
        armGuardReason = null;
      }
      break;
    }
    var avatar = avatarModel(c, loadout, stats, baseAttackPct);
    if (reason != null)
      return new Model(
          null,
          null,
          null,
          null,
          null,
          null,
          parts,
          partReasons,
          c,
          reason,
          armGuard,
          armGuardReason,
          avatar);
    weaponPct = weaponPct.add(c.karmaWeaponPctPerLevel().multiply(BigDecimal.valueOf(karma)));
    // 표시 기본 공격력(b)·기본 공격력 %(baseAttackPct)는 이제 비에 쓰지 않는다. 읽지 못하는 캐릭터에서 계산을 새로 열지 않도록 위의 확인은
    // 그대로 둔다.
    var w = flatWeapon.add(accessoryFlat).multiply(BigDecimal.ONE.add(weaponPct), MATH);
    var s = mainStats.sum().add(c.mainStatOffset()).multiply(statMultiplier, MATH);
    if (s.signum() <= 0 || w.signum() <= 0)
      return new Model(
          null,
          null,
          null,
          null,
          null,
          null,
          parts,
          partReasons,
          c,
          "기본 공격력 분해 값이 맞지 않아 계산하지 않았습니다.",
          armGuard,
          armGuardReason,
          avatar);
    var r = s.multiply(w, MATH).divide(SIX, MATH).sqrt(MATH);
    return new Model(
        r,
        f,
        s,
        w,
        weaponPct,
        statMultiplier,
        parts,
        partReasons,
        c,
        null,
        armGuard,
        armGuardReason,
        avatar);
  }

  /**
   * 아바타 등급 편집만 하는 요청의 모델(AVATAR_GRADE, 계산 검증 명세 2026-11-29 §2, PM 총괄 20:54): R = B/(1 + q) − F, mS
   * = 1 + 펫 1% + 아바타 %. 장비 주스탯·무기 공격력(S·W)을 쓰지 않는다. 비 = (R·√(mS'/mS) + F)/(R + F). 같은 요청에 S·W 단계가
   * 있으면 재련 모델(새 mS)을 쓴다. 깨달음 카르마 레벨은 F ≠ 0일 때만 요구한다(F = 0이면 비 = √(mS'/mS), PM 총괄 20:48).
   */
  public record AvatarModel(BigDecimal r, BigDecimal f, BigDecimal statMultiplier, String reason) {
    /** mS가 nextStatMultiplier로 바뀐 상태의 전투력 비. 계산할 수 없으면 null. */
    public BigDecimal ratio(BigDecimal nextStatMultiplier) {
      if (reason != null || nextStatMultiplier == null || nextStatMultiplier.signum() <= 0)
        return null;
      var scale = nextStatMultiplier.divide(statMultiplier, MATH).sqrt(MATH);
      return r.multiply(scale, MATH).add(f, MATH).divide(r.add(f, MATH), MATH);
    }
  }

  static final String AVATAR_TOOLTIP_UNREADABLE = "적용 중인 아바타의 힘·민첩·지능 %를 툴팁에서 읽지 못해 계산하지 않았습니다.";

  private static AvatarModel avatarUnsupported(String reason) {
    return new AvatarModel(null, null, null, reason);
  }

  /** baseAttackPct는 보석 모델이 구한 지금 기본 공격력 %(백분율, null이면 계산하지 않음). */
  public static AvatarModel avatarModel(
      Coefficients c,
      CharacterLoadout loadout,
      List<CharacterProfile.Stat> stats,
      BigDecimal baseAttackPct) {
    var b = baseAttack(stats);
    if (b == null) return avatarUnsupported("공식 기본 공격력(공격력 Tooltip)을 읽지 못해 계산하지 않았습니다.");
    if (baseAttackPct == null)
      return avatarUnsupported("기본 공격력 % 합(보석·스톤·팔 보호구)을 확정하지 못해 재련 변화는 계산하지 않았습니다.");
    var equipmentType = equipmentTypeReason(loadout);
    if (equipmentType != null) return avatarUnsupported(equipmentType);
    var armGuardFlat = armGuardFlat(loadout);
    if (armGuardFlat.reason() != null) return avatarUnsupported(armGuardFlat.reason());
    var f = armGuardFlat.value();
    var avatarStat = avatarStat(c, loadout.avatars());
    if (avatarStat.reason() != null) return avatarUnsupported(avatarStat.reason());
    // 아바타 등급 편집 안에서는 적용 중인 아바타 %를 툴팁에서만 읽는다. 등급 이름으로 채우지 않는다(영웅 한벌 2.00%처럼 이름이 틀릴 수 있음, 계산
    // 검증 §4f, PM 총괄 20:56). 다른 종류가 쓰는 mS(avatarStat)는 지금 규칙 그대로.
    // 등급 %보다 크지만 두 배가 아닌 상의처럼 부위 몫을 알 수 없는 칸도 같다: 한 칸이라도 읽지 못하면 어느 부위를 바꾸든 계산하지 않는다(mS를 추정하지
    // 않음, 코드 리뷰 #1169 P2).
    for (var part : avatarParts(c, loadout.avatars()).parts())
      if (part.pct() == null) return avatarUnsupported(AVATAR_TOOLTIP_UNREADABLE);
    if (f.signum() != 0 && karmaLevel(loadout) == null)
      return avatarUnsupported("깨달음 아크 패시브 레벨을 읽지 못해 계산하지 않았습니다.");
    var r =
        b.divide(BigDecimal.ONE.add(baseAttackPct.divide(HUNDRED, MATH), MATH), MATH)
            .subtract(f, MATH);
    if (r.signum() <= 0) return avatarUnsupported("기본 공격력 분해 값이 맞지 않아 계산하지 않았습니다.");
    return new AvatarModel(r, f, BigDecimal.ONE.add(c.petStatPct()).add(avatarStat.sum()), null);
  }

  static final String AVATAR_TYPE_UNREADABLE = "아바타 종류(Type)를 읽지 못해 계산하지 않았습니다.";

  static final String EQUIPMENT_TYPE_UNREADABLE = "장비 종류(Type)를 읽지 못해 계산하지 않았습니다.";

  /**
   * Type을 읽지 못한 장비가 있으면 그 장비가 주스탯·무기 공격력·팔 보호구 F 가운데 무엇인지 몰라 전투력 모델을 계산하지 않는다(건너뛰면 S·W·F가 낮게 계산됨,
   * #1179). 없으면 null.
   */
  static String equipmentTypeReason(CharacterLoadout loadout) {
    for (var item : loadout.equipment())
      if (item != null && item.type() == null) return EQUIPMENT_TYPE_UNREADABLE;
    return null;
  }

  /** 팔 보호구 기본 공격력 +N(F)과 읽지 못한 이유(있으면 value는 null). */
  public record ArmGuardFlat(BigDecimal value, String reason) {}

  static final String ARM_GUARD_FLAT_UNREADABLE = "팔 보호구의 기본 공격력(+N)을 읽지 못해 계산하지 않았습니다.";

  private static final String BASE_ATTACK_PREFIX = "기본 공격력 +";

  /**
   * 팔 보호구 기본 공격력 +N(F)을 읽는 한 곳(#1170, PM 총괄 21:58): 재련 모델과 아바타 등급 편집이 같이 쓴다. 팔 보호구가 없을 때만 F = 0이다.
   * 팔 보호구 상세(툴팁)가 없거나, '기본 공격력 +'로 시작하는 고정값 줄(끝이 %가 아님)을 숫자로 읽지 못하거나, 그 줄이 없거나, 팔 보호구가 둘이면 읽지 못한
   * 것으로 본다(0으로 보지 않음).
   */
  public static ArmGuardFlat armGuardFlat(CharacterLoadout loadout) {
    BigDecimal value = null;
    boolean seen = false;
    for (var item : loadout.equipment()) {
      if (item == null || !ARM_GUARD.equals(item.type())) continue;
      if (seen || item.detail() == null) return new ArmGuardFlat(null, ARM_GUARD_FLAT_UNREADABLE);
      seen = true;
      for (var group : item.detail().effects()) {
        if (group == null) continue;
        for (var line : group.lines()) {
          if (line == null) continue;
          var text = line.strip();
          if (!text.startsWith(BASE_ATTACK_PREFIX) || text.endsWith("%")) continue;
          var matcher = FLAT_BASE_ATTACK.matcher(text);
          if (!matcher.matches()) return new ArmGuardFlat(null, ARM_GUARD_FLAT_UNREADABLE);
          if (value == null) value = new BigDecimal(matcher.group(1).replace(",", ""));
        }
      }
      if (value == null) return new ArmGuardFlat(null, ARM_GUARD_FLAT_UNREADABLE);
    }
    return new ArmGuardFlat(seen ? value : BigDecimal.ZERO, null);
  }

  private static BigDecimal baseAttack(List<CharacterProfile.Stat> stats) {
    if (stats == null) return null;
    for (var stat : stats) {
      if (stat == null || !"공격력".equals(stat.type())) continue;
      for (var line : stat.tooltip()) {
        var matcher = line == null ? null : BASE_ATTACK_STAT.matcher(line);
        if (matcher != null && matcher.find())
          return new BigDecimal(matcher.group(1).replace(",", ""));
      }
    }
    return null;
  }

  private static BigDecimal flat(CharacterLoadout.EquipmentDetail detail, Pattern pattern) {
    for (var group : detail.effects()) {
      if (group == null) continue;
      for (var line : group.lines()) {
        if (line == null) continue;
        var matcher = pattern.matcher(line.strip());
        if (matcher.matches()) return new BigDecimal(matcher.group(1).replace(",", ""));
      }
    }
    return null;
  }

  /** 깨달음 아크 패시브 포인트 설명("6랭크 29레벨")의 레벨. 아크 패시브가 없으면 0. */
  public static Integer karmaLevel(CharacterLoadout loadout) {
    if (loadout.arkPassive() == null) return 0;
    for (var point : loadout.arkPassive().points()) {
      if (point == null || !"깨달음".equals(point.name())) continue;
      return karmaLevel(point.description());
    }
    return 0;
  }

  /**
   * 카르마 변경·단계용으로 관측한 깨달음 카르마 레벨. 아크 패시브가 없거나 깨달음 포인트 줄이 없으면 관측하지 않은 것이라 null(0으로 보지 않는다, 코드 리뷰
   * #1004 재실행 P2). 재련 모델의 W 항은 지금처럼 {@link #karmaLevel(CharacterLoadout)}(없으면 0)을 쓴다.
   */
  public static Integer observedKarmaLevel(CharacterLoadout loadout) {
    if (loadout == null || loadout.arkPassive() == null) return null;
    for (var point : loadout.arkPassive().points()) {
      if (point == null || !"깨달음".equals(point.name())) continue;
      return karmaLevel(point.description());
    }
    return null;
  }

  /** 아크 패시브 포인트 설명("6랭크 29레벨")의 카르마 레벨. 설명이 없거나 레벨이 없으면 null. */
  public static Integer karmaLevel(String description) {
    if (description == null) return null;
    var matcher = KARMA_LEVEL.matcher(description);
    if (!matcher.find()) return null;
    // 숫자가 int 범위를 넘으면 읽지 못한 것(500이 아님, #1172).
    try {
      return Integer.parseInt(matcher.group(1));
    } catch (NumberFormatException exception) {
      return null;
    }
  }

  /** 카르마 랭크 최대(공식 가이드 아크 패시브 2026-06-24: 랭크 성장 깨달음 총 +6, 도약 총 +12). */
  public static final int KARMA_MAX_RANK = 6;

  private static final java.util.regex.Pattern KARMA_RANK =
      java.util.regex.Pattern.compile("(\\d+)랭크");

  /**
   * 아크 패시브 포인트 설명("6랭크 29레벨")의 첫 'N랭크'. 설명이 없거나 랭크가 없거나 0~6 밖이면 null(읽지 못한 것으로 본다, 0으로 보지 않음 — 계약
   * 초안 2026-11-22 5b).
   */
  public static Integer karmaRank(String description) {
    if (description == null) return null;
    var matcher = KARMA_RANK.matcher(description);
    if (!matcher.find()) return null;
    int rank;
    try {
      rank = Integer.parseInt(matcher.group(1));
    } catch (NumberFormatException exception) {
      return null;
    }
    return rank >= 0 && rank <= KARMA_MAX_RANK ? rank : null;
  }
}
