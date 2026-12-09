package com.loakraken.character.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 치명타 적중률·공격/이동 속도 계산(crit-speed-v1).
 *
 * <p>캐릭터에서 관측한 공식 수치(OBSERVED)와 요청 가정(ASSUMED)을 분리해 합산한다. 현재 수치는 공식 Tooltip의 %를 그대로 쓰고, 스탯 계수는 필요
 * 스탯 계산에만 쓴다. 뭉툭한 가시·음속 돌파는 장착 노드의 공식 문구에서 수치를 읽고, 미장착이면 2026-10-05 공식 Lv.2 문구를 기준값으로 쓴다.
 */
public final class CritSpeedCalculation {
  // v15: 디스트로이어 해방 스킬 노드는 해방 스킬에만, 다크니스 엣지는 문구의 최대 중첩 값(코드 리뷰 #979 P2 재실행).
  // v16: 직업 코어 4종 치명 효과, '일반 스킬의 치명타 피해' 노드 합계, 소울이터 '운명: 데스 스텝' 이동 속도(M40 켜기 기준).
  // v17: 스킬별 치명타 피해(트라이포드·스킬 이름 노드·코어·방향성 공격 스킬, 소속 출처 없는 분류는 skillUnconfirmed, PM 총괄 12-01).
  public static final String RULE_VERSION = "crit-speed-v17";

  /**
   * 치명타 피해 앞(같은 문장)에 오면 조건부로 보고 합산하지 않는 말. 비교 기준 2곳은 "폭주 중"·"마력 해방 중"(각성 상태)은 넣고 "사신화 상태에서"· "페르소나
   * 상태일 때"는 뺀다(계산 검증 표본 5명, 10-09).
   */
  private static final List<String> CONDITIONAL_STATE = List.of("상태에서", "상태일 때");

  /**
   * 치명 27.94 = 치명타 적중률 1%. 환산은 floor(스탯 ÷ 0.2794) ÷ 100(소수 둘째 자리 버림) — 비교 기준 원본과 같고 공식 Tooltip과 저장
   * 원문 29/29 일치(계산 검증 10-25: 682→24.40%, 1800→64.42%, 576→20.61%).
   */
  static final BigDecimal CRIT_STAT_PER_PERCENT = new BigDecimal("27.94");

  /**
   * 신속 58.21 = 공격·이동 속도 1%. 환산은 floor(스탯 ÷ 0.5821) ÷ 100(1606→27.58%, 1000→17.17%, 1794→30.81%).
   */
  static final BigDecimal SPEED_STAT_PER_PERCENT = new BigDecimal("58.21");

  private static final double CRIT_DIVISOR = 0.2794;
  private static final double SPEED_DIVISOR = 0.5821;

  static final BigDecimal BACK_ATTACK_CRIT = BigDecimal.TEN;
  static final BigDecimal SYNERGY_CRIT = BigDecimal.TEN;
  static final int CRIT_PET_STAT = 160;
  static final BigDecimal CRIT_CAP = new BigDecimal("100");
  static final BigDecimal SPEED_CAP = new BigDecimal("40");

  /** 기본 치명타 피해 200%. 비교 기준값(표본 A 208.40% = 200 + 팔찌 8.40)과 같은 규칙이다(2026-10-09 계산 검증). */
  static final BigDecimal BASE_CRIT_DAMAGE = new BigDecimal("200");

  static final BluntThornRule BLUNT_THORN_REFERENCE =
      new BluntThornRule(2, dec("15"), dec("80"), dec("150"), dec("75"));
  static final SupersonicRule SUPERSONIC_REFERENCE =
      new SupersonicRule(2, dec("10"), dec("8"), dec("30"), dec("24"));

  private static final String NUMBER = "([0-9]+(?:\\.[0-9]+)?)";
  private static final Pattern STAT_CRIT = Pattern.compile("치명타 적중률이 " + NUMBER + "% 증가");
  private static final Pattern STAT_ATTACK_SPEED = Pattern.compile("공격 속도가 " + NUMBER + "% 증가");
  private static final Pattern STAT_MOVE_SPEED = Pattern.compile("이동 속도가 " + NUMBER + "% 증가");
  private static final Pattern STACKED_CRIT =
      Pattern.compile("치명타 적중률 \\+" + NUMBER + "%(?:(?!\\.\\s).)*?최대 (\\d+)중첩");

  /** 뒤따르는 증가/감소. 감소면 음수로 더한다. */
  private static final String DIRECTION = "(?:\\s*(증가|감소))?";

  private static final Pattern CRIT =
      Pattern.compile(
          "(의 )?치명타 적중률(?:이)?\\s*(?:추가로\\s*)?\\+?\\s*"
              + NUMBER
              + "%(?!\\s*(?:이상|이하|로|만큼))"
              + DIRECTION);

  /** 치명타 피해. "…의 치명타 피해"(스킬 한정)와 "받는 치명타 피해"(방어)는 group(1)로 걸러 제외한다. */
  private static final Pattern CRIT_DAMAGE =
      Pattern.compile(
          "(의 |받는 )?치명타 피해(?:가|량이|량)?\\s*(?:추가로\\s*)?\\+?\\s*"
              + NUMBER
              + "%(?!\\s*(?:이상|이하|로|만큼))"
              + DIRECTION);

  private static final Pattern BOTH_SPEED =
      Pattern.compile(
          "공격(?: ?속도)?(?: 및 |와 )이동 ?속도(?:가)?\\s*\\+?\\s*" + NUMBER + "%(?!\\s*만큼)" + DIRECTION);

  /** "공격 속도가 4.0초 간 30.0% 증가"처럼 값 앞에 지속 시간이 오는 문구(속공 준비)도 읽는다. */
  private static final String DURATION = "(?:[0-9.]+초\\s*(?:간|동안)\\s*)?";

  private static final Pattern ATTACK_SPEED =
      Pattern.compile(
          "(의 )?공격 ?속도(?:가)?\\s*" + DURATION + "\\+?\\s*" + NUMBER + "%(?!\\s*만큼)" + DIRECTION);
  private static final Pattern MOVE_SPEED =
      Pattern.compile(
          "(의 )?이동 ?속도(?:가)?\\s*" + DURATION + "\\+?\\s*" + NUMBER + "%(?!\\s*만큼)" + DIRECTION);
  private static final Pattern LEVEL = Pattern.compile("Lv\\.(\\d+)");
  private static final Pattern BRACELET_STACKS = Pattern.compile("\\(최대 (\\d+)중첩\\)");
  private static final String BLUNT_THORN = "뭉툭한 가시";
  private static final String SUPERSONIC = "음속 돌파";

  private CritSpeedCalculation() {}

  public enum Kind {
    OBSERVED,
    ASSUMED
  }

  public enum Category {
    STAT,
    ENGRAVING,
    ARK_PASSIVE,
    ACCESSORY,
    BRACELET,
    CARD,
    /** 공용 아크 그리드 코어(부수는 일격·재빠른 공격, #189). */
    ARK_GRID,
    ASSUMPTION
  }

  public enum Axis {
    CRIT,
    CRIT_DAMAGE,
    ATTACK_SPEED,
    MOVE_SPEED
  }

  public enum NodeSource {
    EQUIPPED_NODE,
    REFERENCE_LEVEL_2
  }

  /** text는 근거 문구(공식 원문 또는 가정 설명)다. */
  public record Source(
      Kind kind, Category category, Axis axis, String name, BigDecimal value, String text) {
    /**
     * 사용자 자신의 상태 가정(직업 상태·직업 버프·자기 상황 토글)인가. 스킬별 기본에 넣는다. 표 CritEffectTable.OWN_STATE_LABELS로
     * 정한다(이름 문구로 정하지 않음). 분류 한정 노드 토글(디스트로이어 해방 스킬 노드 등)은 아니다(코드 리뷰 #979 P2 재실행). 요청 classState로 끄고
     * 켠다.
     */
    boolean classState() {
      return kind == Kind.ASSUMED && CritEffectTable.ownStateSource(name);
    }
  }

  /** 모든 값은 % 단위 가정이다. null은 0으로 본다. */
  public record Assumptions(
      boolean backAttack,
      boolean critPet,
      int critSynergyCount,
      BigDecimal supportCritRate,
      BigDecimal tripodCritRate,
      BigDecimal extraCritRate,
      BigDecimal extraAttackSpeed,
      BigDecimal extraMoveSpeed,
      boolean classState,
      Map<String, Boolean> toggles) {
    /** 가정 입력이 없을 때. 직업 상태 가정은 비교 기준값과 같이 켠다(#189). */
    public static final Assumptions NONE =
        new Assumptions(false, false, 0, null, null, null, null, null, true);

    public Assumptions {
      toggles = toggles == null ? Map.of() : Map.copyOf(toggles);
    }

    public Assumptions(
        boolean backAttack,
        boolean critPet,
        int critSynergyCount,
        BigDecimal supportCritRate,
        BigDecimal tripodCritRate,
        BigDecimal extraCritRate,
        BigDecimal extraAttackSpeed,
        BigDecimal extraMoveSpeed,
        boolean classState) {
      this(
          backAttack,
          critPet,
          critSynergyCount,
          supportCritRate,
          tripodCritRate,
          extraCritRate,
          extraAttackSpeed,
          extraMoveSpeed,
          classState,
          Map.of());
    }

    /** 토글 key의 켬 여부. 요청에 없으면 핵심 상태는 classState, 상황 조건은 끔. */
    boolean on(String key, boolean coreState) {
      var value = toggles.get(key);
      return value != null ? value : coreState && classState;
    }

    public Assumptions(
        boolean backAttack,
        boolean critPet,
        int critSynergyCount,
        BigDecimal supportCritRate,
        BigDecimal tripodCritRate,
        BigDecimal extraCritRate,
        BigDecimal extraAttackSpeed,
        BigDecimal extraMoveSpeed) {
      this(
          backAttack,
          critPet,
          critSynergyCount,
          supportCritRate,
          tripodCritRate,
          extraCritRate,
          extraAttackSpeed,
          extraMoveSpeed,
          true);
    }
  }

  /**
   * 직업 상태 가정 표(#189). 공식 노드 문구가 "어떤 상태에서 치명타 적중률이 X%로 바뀐다"인 경우, 비교 기준 2곳은 그 상태를 가정해 X를 더한다. 표에 있는
   * 노드만 가정으로 더하고(출처 kind=ASSUMED, 이름에 상태와 노드), 요청 classState=false면 뺀다. 같은 구조의 다른 직업은 계산 검증 전수 표로 이
   * 목록에 더한다.
   */
  record StateAssumption(String node, String state, Pattern pattern) {}

  static final List<StateAssumption> CLASS_STATE_ASSUMPTIONS =
      List.of(
          // 리퍼 갈증: "혼돈 게이지가 가득차면 혼돈 효과가 강화되어 치명타 적중률이 23.0% 로 변경된다."(공식, 10-09 확인)
          new StateAssumption(
              "피냄새", "혼돈 상태", Pattern.compile("치명타 적중률이\\s*" + NUMBER + "%\\s*로 변경")));

  public record BluntThornRule(
      Integer level,
      BigDecimal baseEvolutionDamage,
      BigDecimal critCap,
      BigDecimal conversionPercent,
      BigDecimal maxEvolutionDamage) {
    BigDecimal optimalCritRate() {
      return critCap.add(
          maxEvolutionDamage
              .subtract(baseEvolutionDamage)
              .multiply(HUNDRED)
              .divide(conversionPercent, 6, RoundingMode.HALF_UP));
    }

    BigDecimal evolutionDamage(BigDecimal critRate) {
      var over = critRate.subtract(critCap).max(BigDecimal.ZERO);
      return baseEvolutionDamage
          .add(over.multiply(conversionPercent).divide(HUNDRED, 6, RoundingMode.HALF_UP))
          .min(maxEvolutionDamage);
    }
  }

  public record SupersonicRule(
      Integer level,
      BigDecimal conversionPercent,
      BigDecimal overCapBonus,
      BigDecimal overCapConversionPercent,
      BigDecimal maxEvolutionDamage) {
    /** 공격·이동 속도를 같은 값으로 올릴 때 최대 진화형 피해에 처음 닿는 속도 증가량. */
    BigDecimal optimalSpeed() {
      var r1 = conversionPercent.divide(HUNDRED, 6, RoundingMode.HALF_UP);
      var underCap = r1.multiply(SPEED_CAP).multiply(TWO);
      if (underCap.compareTo(maxEvolutionDamage) >= 0)
        return maxEvolutionDamage.divide(r1.multiply(TWO), 6, RoundingMode.HALF_UP);
      var rest = maxEvolutionDamage.subtract(underCap).subtract(overCapBonus);
      if (rest.signum() <= 0) return SPEED_CAP;
      var r2 = overCapConversionPercent.divide(HUNDRED, 6, RoundingMode.HALF_UP);
      return SPEED_CAP.add(rest.divide(r2.multiply(TWO), 6, RoundingMode.HALF_UP));
    }

    BigDecimal evolutionDamage(BigDecimal attack, BigDecimal move) {
      var r1 = conversionPercent.divide(HUNDRED, 6, RoundingMode.HALF_UP);
      var value =
          r1.multiply(
              attack
                  .min(SPEED_CAP)
                  .max(BigDecimal.ZERO)
                  .add(move.min(SPEED_CAP).max(BigDecimal.ZERO)));
      if (attack.compareTo(SPEED_CAP) > 0 && move.compareTo(SPEED_CAP) > 0) {
        var r2 = overCapConversionPercent.divide(HUNDRED, 6, RoundingMode.HALF_UP);
        value =
            value
                .add(overCapBonus)
                .add(r2.multiply(attack.subtract(SPEED_CAP).add(move.subtract(SPEED_CAP))));
      }
      return value.min(maxEvolutionDamage);
    }
  }

  public record CritTarget(
      String key,
      BigDecimal targetRate,
      Integer requiredCritStat,
      int requiredAdditionalCritStat,
      boolean reached) {}

  public record BluntThorn(
      NodeSource source,
      BluntThornRule rule,
      BigDecimal optimalCritRate,
      BigDecimal evolutionDamage,
      BigDecimal effectiveCritRate) {}

  public record Crit(
      Integer critStat,
      BigDecimal observedRate,
      BigDecimal assumedRate,
      BigDecimal totalRate,
      BigDecimal effectiveRate,
      BluntThorn bluntThorn,
      List<CritTarget> targets,
      BigDecimal critStatPerPercent,
      CritDamage damage,
      // 치명 스탯(수치·Tooltip)을 읽지 못하면 이유. 그때 적중률은 스탯을 뺀 값이라 표시하지 않는다(코드 리뷰 10-25).
      String unavailableReason,
      // 주력 스킬 치명타 적중률: 가장 많은 스킬이 같은 스킬별 치명타 적중률 + 스킬별 값에 없는 켠 가정(시너지·펫·자기 시너지 등). 스킬을 모르면 null.
      BigDecimal mainSkillRate,
      // mainSkillRate를 같이 쓰는 스킬 수. 스킬을 모르면 null.
      Integer mainSkillCount,
      // 켠 스킬 한정 치명타 적중률 토글 합. 없으면 null.
      BigDecimal skillLimitedRate) {}

  /**
   * 치명타 피해(%). total = base 200 + 관측 출처 합(observed) + 가정 출처 합(assumed, 켠 토글 등). 스킬·조건 한정 문구는 더하지
   * 않는다. 다만 직업 자기 시너지의 스킬 한정 토글(켬)은 assumed에 넣고 skillLimited로 따로 알린다(#5).
   */
  public record CritDamage(
      BigDecimal base,
      BigDecimal observed,
      BigDecimal total,
      BigDecimal assumed,
      // 켠 스킬 한정 치명타 피해 토글 합(total에 포함). 없으면 null.
      BigDecimal skillLimited,
      // 소속 스킬을 공식 자료로 가릴 수 없어 어느 스킬에도 넣지 않은 분류 치명타 피해(조건 칸에 이유).
      List<SkillTripod> skillUnconfirmed,
      // 켠 가정 가운데 스킬별 치명타 피해에 넣지 않은 바깥 가정(자기 상태·분류 한정 토글이 아닌 가정)을 알리는 문장. 없으면 null(계산 검증 12-01).
      String skillExcludedNote) {}

  public record SpeedAxis(
      BigDecimal observed,
      BigDecimal assumed,
      BigDecimal total,
      BigDecimal effective,
      // 켠 스킬 한정 토글 합(total에 포함). 없으면 null.
      BigDecimal skillLimited) {}

  public record Supersonic(
      NodeSource source,
      SupersonicRule rule,
      BigDecimal optimalSpeed,
      Integer requiredSwiftness,
      int requiredAdditionalSwiftness,
      BigDecimal evolutionDamage) {}

  public record Speed(
      Integer swiftnessStat,
      BigDecimal cap,
      SpeedAxis attack,
      SpeedAxis move,
      Supersonic supersonic,
      BigDecimal swiftnessPerPercent,
      List<SwiftnessRow> swiftnessTable,
      // 신속 스탯(수치·Tooltip)을 읽지 못하면 이유. 그때 공격·이동 속도는 스탯을 뺀 값이라 표시하지 않는다.
      String unavailableReason) {}

  /** 신속 스탯이 swiftness일 때 공격·이동 속도와 음속 돌파 진화형 피해. 신속 외 출처(관측+가정)는 그대로 둔다. */
  public record SwiftnessRow(
      int swiftness,
      BigDecimal attack,
      BigDecimal move,
      BigDecimal attackEffective,
      BigDecimal moveEffective,
      BigDecimal supersonicEvolutionDamage,
      boolean current,
      boolean optimal) {}

  /**
   * 스킬별 치명타 적중률(#168, 계산 검증 규칙 10-09: 대조 표본 17/17). total = base(crit.observedRate) + backAttack(백
   * 어택 +10) + tripod(선택 트라이포드 "치명타 적중률이 X% 증가" 합), effective는 상한(100, 뭉툭한 가시 장착 시 그 상한) 적용. 공격 타입을
   * 모르거나 갱신 전 캐시라 트라이포드 문구가 없으면 해당 값과 total·effective가 null이다(추정 금지). conditional은 조건부 문구라 더하지 않은
   * 트라이포드다.
   */
  public record SkillCrit(
      String name,
      CharacterLoadout.AttackType attackType,
      BigDecimal base,
      BigDecimal backAttack,
      BigDecimal tripod,
      BigDecimal total,
      BigDecimal effective,
      List<SkillTripod> tripods,
      List<SkillTripod> conditional,
      BigDecimal node,
      List<SkillTripod> nodes,
      BigDecimal damage,
      List<SkillTripod> damageNodes,
      BigDecimal damageTripod,
      List<SkillTripod> damageTripods,
      List<SkillTripod> damageConditional,
      // 스킬별 기본 치명타 피해: 200 + 관측 + 켠 자기 상태 가정(OWN_STATE_LABELS). damage = damageBase +
      // damageTripod(null이면 0) +
      // damageNodes 합.
      BigDecimal damageBase,
      // 보석 반영 쿨타임(초): 캐릭터 응답 skills[].cooldown.cooldownWithGemsSec와 같은 계산(SkillCooldown). 제목 줄에 재사용
      // 대기시간이 없으면 null.
      BigDecimal cooldownWithGemsSec) {}

  /** 캐릭터 응답과 같은 보석 반영 쿨타임(SkillCooldown 하나만 쓴다, 다른 식 없음). */
  static BigDecimal cooldownWithGems(CharacterLoadout.Skill skill) {
    var cooldown = SkillCooldown.of(skill);
    return cooldown == null ? null : cooldown.cooldownWithGemsSec();
  }

  /** 스킬 한정 노드 하나(정답표 6-1). target·skill은 CritEffectTable.SkillBonus와 같다. value는 배수까지 곱한 값. */
  record NodeBonus(
      String name,
      Axis axis,
      CritEffectTable.Target target,
      String skill,
      BigDecimal value,
      String text,
      String condition) {
    NodeBonus(
        String name,
        Axis axis,
        CritEffectTable.Target target,
        String skill,
        BigDecimal value,
        String text) {
      this(name, axis, target, skill, value, text, null);
    }

    boolean appliesTo(CharacterLoadout.Skill skill) {
      return switch (target) {
        case BACK_ATTACK -> skill.attackType() == CharacterLoadout.AttackType.BACK_ATTACK;
        case DIRECTIONAL ->
            skill.attackType() == CharacterLoadout.AttackType.BACK_ATTACK
                || skill.attackType() == CharacterLoadout.AttackType.HEAD_ATTACK;
        case SKILL -> this.skill.equals(skill.name());
        case CATEGORY -> this.skill.equals(skill.category());
      };
    }
  }

  /**
   * condition: 스킬을 쓰는 방법으로 플레이어가 맞추는 조건이 있으면 그 조건(예: "퍼펙트 존 성공 시", "차지 완료 가정") — 더하되 화면이 조건을 말할 수
   * 있게 붙인다(PM 총괄 11-30 G3). 조건이 없으면 null.
   */
  public record SkillTripod(String name, BigDecimal value, String text, String condition) {
    public SkillTripod(String name, BigDecimal value, String text) {
      this(name, value, text, null);
    }
  }

  /**
   * 켜고 끄는 효과 하나(PM 총괄 23:24). key는 요청 assumptions.toggles의 키다. coreState(직업 핵심 상태·자기 버프)는 기본 켬, 그
   * 밖(스킬 직후 N초 등)은 기본 끔. text는 공식 원문 또는 근거.
   */
  public record ToggleState(
      String key,
      String label,
      Axis axis,
      boolean coreState,
      boolean on,
      BigDecimal value,
      String text,
      // 일부 스킬에만 붙는 효과(예: 진격 태세 중 랜스 스킬). 켜면 합계에 넣고 화면에 '스킬 한정 효과 포함'으로 알린다(PM 총괄 #5).
      boolean skillLimited) {
    ToggleState(
        String key,
        String label,
        Axis axis,
        boolean coreState,
        boolean on,
        BigDecimal value,
        String text) {
      this(key, label, axis, coreState, on, value, text, false);
    }
  }

  public record Result(
      String ruleVersion,
      List<Source> sources,
      Crit crit,
      Speed speed,
      List<String> limitations,
      List<SkillCrit> skills,
      List<ToggleState> toggles) {}

  public static Result calculate(
      CharacterProfile profile, CharacterLoadout loadout, Assumptions assumptions) {
    var input = assumptions == null ? Assumptions.NONE : assumptions;
    var sources = new ArrayList<Source>();
    var limitations = new ArrayList<String>();
    Integer critStat = statValue(profile, "치명");
    Integer swiftness = statValue(profile, "신속");
    BigDecimal critFromStat = statSources(profile, critStat, swiftness, sources, limitations);
    // 스탯 출처가 없으면 0%로 두지 않고 이유를 낸다(스탯이 없거나 숫자가 아니고 Tooltip도 없음).
    boolean critRead = hasStatSource(sources, Axis.CRIT);
    boolean speedRead =
        hasStatSource(sources, Axis.ATTACK_SPEED) && hasStatSource(sources, Axis.MOVE_SPEED);
    var conditional = new ArrayList<String>();
    var conditionalRate = new ArrayList<String>();
    var unclassified = new ArrayList<String>();
    var agility = new BigDecimal[2];
    var skillBonuses = new ArrayList<NodeBonus>();
    var toggles = new ArrayList<ToggleState>();
    var speedNotes = new ArrayList<String>();
    engravingSources(loadout, sources, conditional);
    BluntThornRule equippedThorn = null;
    SupersonicRule equippedSupersonic = null;
    // 분류 소속 공식 출처가 없는 스킬 분류의 치명타 피해(PM 총괄 12-01 판정 (5)): 어느 스킬에도 넣지 않고 그 문구만 알린다.
    var skillUnconfirmed = new ArrayList<SkillTripod>();
    if (loadout.arkPassive() != null) {
      for (var effect : loadout.arkPassive().effects()) {
        if (effect == null || effect.effect() == null) continue;
        String name = nodeName(effect.description());
        var group = CritEffectTable.unsourcedGroup(name);
        if (group != null) {
          var value = damageValue(group.node(), effect.effect());
          if (value != null)
            skillUnconfirmed.add(
                new SkillTripod(
                    name,
                    scale(value),
                    effect.effect(),
                    unconfirmedGroupSentence(name, group.group(), value)));
        }
        if (effect.description() != null && effect.description().contains(BLUNT_THORN)) {
          equippedThorn = bluntThorn(effect, limitations);
          continue;
        }
        if (effect.description() != null && effect.description().contains(SUPERSONIC)) {
          equippedSupersonic = supersonic(effect, limitations);
          continue;
        }
        arkPassiveNode(
            name,
            effect.effect(),
            input,
            sources,
            conditional,
            conditionalRate,
            unclassified,
            agility,
            skillBonuses,
            toggles,
            speedNotes);
      }
    }
    equipmentSources(loadout, sources);
    cardSources(loadout, sources);
    gridCoreSources(loadout, input, sources, toggles, unclassified, conditionalRate, skillBonuses);
    braceletToggles(loadout, input, sources, toggles, conditionalRate, conditional);
    classBuffSources(profile, loadout, input, sources, toggles);
    berserkerFrenzy(profile, loadout, input, sources, toggles, limitations);
    classSpeedSources(profile, loadout, input, sources, toggles);
    assumedSpeedSynergies(loadout, input, sources, toggles);
    tripodSpeedSources(loadout, input, sources, toggles, speedNotes);
    assumptionSources(input, critStat, sources);
    agilitySources(agility, sources);
    // 직업 상태 가정(정답표 표의 피냄새·직업 버프)은 스킬별 치적 기본에도 넣는다.
    // 분류 한정 직업 버프(창술사 연가공법 → 난무 스킬)는 모든 스킬 기본이 아니라 그 분류 스킬에만 더한다(계산 검증 11-16).
    for (var source : sources)
      if (source.kind() == Kind.ASSUMED
          && source.axis() == Axis.CRIT
          && CritEffectTable.categoryLimit(source.name()) != null)
        skillBonuses.add(
            new NodeBonus(
                source.name(),
                Axis.CRIT,
                CritEffectTable.Target.CATEGORY,
                CritEffectTable.categoryLimit(source.name()),
                source.value(),
                source.text()));
    // 분류 한정 노드 토글(서머너 고대의 힘 → 일반·고대의 정령 스킬, 환수사 깨어난 잠재력 → 둔갑 스킬)도 스킬별로는 그 분류에만(계산 검증 #979).
    // 스킬마다 분류는 하나라 분류별로 하나씩 넣어도 한 스킬에 두 번 붙지 않는다.
    // 치명타 피해 토글(디스트로이어 분노의 망치 → 해방 스킬)도 같다(코드 리뷰 #979 P2 재실행).
    for (var toggle : toggles)
      if (toggle.on()
          && (toggle.axis() == Axis.CRIT || toggle.axis() == Axis.CRIT_DAMAGE)
          && CritEffectTable.CATEGORY_LIMITED_TOGGLES.containsKey(toggle.key()))
        for (var category : CritEffectTable.CATEGORY_LIMITED_TOGGLES.get(toggle.key()))
          skillBonuses.add(
              new NodeBonus(
                  toggle.label(),
                  toggle.axis(),
                  CritEffectTable.Target.CATEGORY,
                  category,
                  toggle.value(),
                  toggle.text(),
                  CritEffectTable.CATEGORY_TOGGLE_CONDITIONS.get(toggle.key())));
    var classStateCrit =
        sources.stream()
            .filter(
                source ->
                    source.kind() == Kind.ASSUMED
                        && source.axis() == Axis.CRIT
                        && source.classState()
                        && CritEffectTable.categoryLimit(source.name()) == null)
            .map(Source::value)
            .reduce(BigDecimal.ZERO, BigDecimal::add);

    var observedCrit = sum(sources, Kind.OBSERVED, Axis.CRIT);
    var assumedCrit = sum(sources, Kind.ASSUMED, Axis.CRIT);
    var totalCrit = observedCrit.add(assumedCrit);

    var thornRule = equippedThorn == null ? BLUNT_THORN_REFERENCE : equippedThorn;
    // 스킬별 치명타 적중률은 주력 스킬 치명타 적중률(목표 기준)에 쓰므로 먼저 구한다. 한계 문구·토글 순서는 예전 자리에 붙인다.
    var skillLimitations = new ArrayList<String>();
    var skillToggles = new ArrayList<ToggleState>();
    var skills =
        // 스킬별 기본은 관측 + 직업 상태 가정(비교 기준값과 같은 기준, #189).
        skillCrits(
            loadout,
            observedCrit.add(classStateCrit),
            equippedThorn == null ? CRIT_CAP : thornRule.critCap(),
            // 스킬별 기본 치명타 피해도 치명타 적중률처럼 관측 + 직업 상태 가정.
            BASE_CRIT_DAMAGE
                .add(sum(sources, Kind.OBSERVED, Axis.CRIT_DAMAGE))
                .add(classState(sources, Axis.CRIT_DAMAGE)),
            skillLimitations,
            skillBonuses,
            input,
            skillToggles);
    // 주력 스킬(가장 흔한 스킬별 값)은 예전처럼 레벨을 올린 스킬로만 고른다 — 늘 Lv.1인 각성기·초각성기 줄(G1)이 늘어 기준이 바뀌지 않게.
    var levelOne = new java.util.HashSet<String>();
    if (loadout.skills() != null)
      for (var skill : loadout.skills())
        if (skill != null
            && skill.name() != null
            && skill.level() != null
            && skill.level() < 2
            && alwaysLevelOne(skill)) levelOne.add(skill.name());
    var mainSkill =
        mainSkill(
            skills.stream().filter(skill -> !levelOne.contains(skill.name())).toList(),
            sources,
            toggles);
    // 목표는 주력 스킬 치명타 적중률(2자리)로 잰다. 스킬을 모르면 totalRate(#5, 계산 검증 11-09).
    var targetBase = mainSkill == null ? totalCrit : mainSkill.rate();
    var targetNonStat = targetBase.subtract(critFromStat);
    var thornSource =
        equippedThorn == null ? NodeSource.REFERENCE_LEVEL_2 : NodeSource.EQUIPPED_NODE;
    var thornOptimal = thornRule.optimalCritRate();
    var thorn =
        new BluntThorn(
            thornSource,
            thornRule,
            scale(thornOptimal),
            scale(thornRule.evolutionDamage(totalCrit)),
            scale(totalCrit.min(thornRule.critCap())));
    var targets =
        List.of(
            target("CRIT_100", CRIT_CAP, targetBase, targetNonStat, critStat, input.critPet()),
            target(
                "BLUNT_THORN_OPTIMAL",
                thornOptimal,
                targetBase,
                targetNonStat,
                critStat,
                input.critPet()));
    // 스킬 이름이 붙은 치명타 피해인데 그 스킬이 이 캐릭터 스킬 목록에 없으면(불영세 → 무상신권) 어디에도 붙지 않으니 그 사실만 알린다(PM 총괄
    // 12-01, 계산 검증 #1216 P3).
    missingSkillDamage(loadout, skillBonuses, skillUnconfirmed);
    var crit =
        new Crit(
            critStat,
            scale(observedCrit),
            scale(assumedCrit),
            scale(totalCrit),
            scale(totalCrit.min(equippedThorn == null ? CRIT_CAP : thornRule.critCap())),
            thorn,
            targets,
            CRIT_STAT_PER_PERCENT,
            // 켠 치명타 피해 토글(단련 등 가정 출처)도 합계에 넣는다(코드 리뷰 10-25: 토글이 합계에 반영되지 않았다).
            new CritDamage(
                scale(BASE_CRIT_DAMAGE),
                scale(sum(sources, Kind.OBSERVED, Axis.CRIT_DAMAGE)),
                scale(
                    BASE_CRIT_DAMAGE
                        .add(sum(sources, Kind.OBSERVED, Axis.CRIT_DAMAGE))
                        .add(sum(sources, Kind.ASSUMED, Axis.CRIT_DAMAGE))),
                scale(sum(sources, Kind.ASSUMED, Axis.CRIT_DAMAGE)),
                skillLimited(toggles, Axis.CRIT_DAMAGE),
                List.copyOf(skillUnconfirmed),
                skillExcludedDamageNote(sources)),
            critRead ? null : "치명 스탯을 읽지 못해 치명타 적중률을 계산하지 않았어요.",
            mainSkill == null ? null : mainSkill.rate(),
            mainSkill == null ? null : mainSkill.count(),
            skillLimited(toggles, Axis.CRIT));

    var attack = axis(sources, Axis.ATTACK_SPEED);
    var move = axis(sources, Axis.MOVE_SPEED);
    var supersonicRule = equippedSupersonic == null ? SUPERSONIC_REFERENCE : equippedSupersonic;
    var optimalSpeed = supersonicRule.optimalSpeed();
    var swiftnessSpeed = statSpeed(sources);
    var needAttack = optimalSpeed.subtract(attack.total().subtract(swiftnessSpeed.attack()));
    var needMove = optimalSpeed.subtract(move.total().subtract(swiftnessSpeed.move()));
    int requiredSwiftness = statFor(needAttack.max(needMove), SPEED_DIVISOR);
    int additionalSwiftness =
        swiftness == null
            ? statFor(optimalSpeed.subtract(attack.total().min(move.total())), SPEED_DIVISOR)
            : Math.max(0, requiredSwiftness - swiftness);
    var speed =
        new Speed(
            swiftness,
            SPEED_CAP,
            scaled(attack, skillLimited(toggles, Axis.ATTACK_SPEED)),
            scaled(move, skillLimited(toggles, Axis.MOVE_SPEED)),
            new Supersonic(
                equippedSupersonic == null
                    ? NodeSource.REFERENCE_LEVEL_2
                    : NodeSource.EQUIPPED_NODE,
                supersonicRule,
                scale(optimalSpeed),
                swiftness == null ? null : requiredSwiftness,
                additionalSwiftness,
                scale(supersonicRule.evolutionDamage(attack.total(), move.total()))),
            SPEED_STAT_PER_PERCENT,
            swiftnessTable(
                attack.total().subtract(swiftnessSpeed.attack()),
                move.total().subtract(swiftnessSpeed.move()),
                swiftness,
                requiredSwiftness,
                supersonicRule),
            speedRead ? null : "신속 스탯을 읽지 못해 공격·이동 속도를 계산하지 않았어요.");
    limitations.add("아크 그리드 코어·젬, 스킬 룬·트라이포드의 치명타·속도 효과는 공식 원문 문구가 없어 가정 입력으로만 반영해요.");
    limitations.add("특정 스킬·조건 한정 효과(예: '…의 치명타 적중률', 백어택 한정)는 자동 합산하지 않아요.");
    limitations.add(
        "치명타 피해는 기본 200%에 장비·팔찌·각인·아크 패시브·카드의 일반 문구만 더해요. 스킬 한정('방향성 공격 스킬의 치명타 피해' 등), 받는 치명타 피해, 특정 상태 한정('…상태에서')은 제외하고, 각성 중 상시 효과('폭주 중', '마력 해방 중')는 더해요.");
    limitations.addAll(skillLimitations);
    toggles.addAll(skillToggles);
    var included =
        toggles.stream()
            .filter(ToggleState::skillLimited)
            .filter(ToggleState::on)
            .map(t -> t.label() + " " + plain(t.value()) + "%")
            .toList();
    if (!included.isEmpty())
      limitations.add("스킬 한정 효과 포함(직업 자기 시너지, 끄기 가능): " + String.join(", ", included));
    if (!conditionalRate.isEmpty())
      limitations.add(
          "기본 치명타 적중률에 넣지 않은 효과(공식 문구의 조건·대상 스킬, 스킬 한정은 스킬별 치명타 적중률에 반영): "
              + String.join(", ", conditionalRate));
    if (!speedNotes.isEmpty())
      limitations.add("기본 공격·이동 속도에 넣지 않은 효과: " + String.join(", ", speedNotes));
    if (!unclassified.isEmpty())
      limitations.add("직업별 치명 효과 표에 아직 없어 합산하지 않은 효과(분류 중): " + String.join(", ", unclassified));
    if (!conditional.isEmpty())
      limitations.add(
          "기본 치명타 피해에 넣지 않은 효과(공식 문구의 조건·대상 스킬, 스킬 한정은 스킬별 치명타 피해에 반영): "
              + String.join(", ", conditional));
    return new Result(
        RULE_VERSION,
        List.copyOf(sources),
        crit,
        speed,
        List.copyOf(limitations),
        skills,
        List.copyOf(toggles));
  }

  static final int TABLE_STEP = 200;
  static final int TABLE_MAX = 4000;

  private static List<SwiftnessRow> swiftnessTable(
      BigDecimal nonStatAttack,
      BigDecimal nonStatMove,
      Integer current,
      int optimal,
      SupersonicRule rule) {
    var points = new java.util.TreeSet<Integer>();
    int upper =
        Math.min(
            TABLE_MAX,
            ((Math.max(optimal, current == null ? 0 : current) / TABLE_STEP) + 2) * TABLE_STEP);
    for (int value = 0; value <= upper; value += TABLE_STEP) points.add(value);
    if (current != null && current <= TABLE_MAX) points.add(current);
    if (optimal <= TABLE_MAX) points.add(optimal);
    var rows = new ArrayList<SwiftnessRow>();
    for (int value : points) {
      var percent = speedPercent(value);
      var attack = nonStatAttack.add(percent);
      var move = nonStatMove.add(percent);
      rows.add(
          new SwiftnessRow(
              value,
              scale(attack),
              scale(move),
              scale(attack.min(SPEED_CAP)),
              scale(move.min(SPEED_CAP)),
              scale(rule.evolutionDamage(attack, move)),
              current != null && value == current,
              value == optimal));
    }
    return List.copyOf(rows);
  }

  private static BigDecimal statSources(
      CharacterProfile profile,
      Integer critStat,
      Integer swiftness,
      List<Source> sources,
      List<String> limitations) {
    BigDecimal critFromStat = BigDecimal.ZERO;
    for (var stat : profile.stats()) {
      if (stat == null || stat.type() == null) continue;
      String text = String.join(" ", stat.tooltip());
      if (stat.type().equals("치명")) {
        var value = first(STAT_CRIT, text);
        if (value == null && critStat != null) {
          value = critPercent(critStat);
          limitations.add("치명 Tooltip이 없어 치명 스탯을 계수로 환산했어요.");
        }
        if (value != null) {
          critFromStat = value;
          sources.add(
              new Source(
                  Kind.OBSERVED, Category.STAT, Axis.CRIT, "치명 " + stat.value(), value, text));
        }
      } else if (stat.type().equals("신속")) {
        var attack = first(STAT_ATTACK_SPEED, text);
        var move = first(STAT_MOVE_SPEED, text);
        if ((attack == null || move == null) && swiftness != null) {
          var converted = speedPercent(swiftness);
          if (attack == null) attack = converted;
          if (move == null) move = converted;
          limitations.add("신속 Tooltip이 없어 신속 스탯을 계수로 환산했어요.");
        }
        if (attack != null)
          sources.add(
              new Source(
                  Kind.OBSERVED,
                  Category.STAT,
                  Axis.ATTACK_SPEED,
                  "신속 " + stat.value(),
                  attack,
                  text));
        if (move != null)
          sources.add(
              new Source(
                  Kind.OBSERVED, Category.STAT, Axis.MOVE_SPEED, "신속 " + stat.value(), move, text));
      }
    }
    return critFromStat;
  }

  static final String STONE_ATTACK_SPEED_DOWN = "공격속도 감소";
  static final String STONE_MOVE_SPEED_DOWN = "이동속도 감소";
  static final BigDecimal STONE_SPEED_DOWN_PER_LEVEL = BigDecimal.valueOf(2);

  private static void engravingSources(
      CharacterLoadout loadout, List<Source> sources, List<String> conditional) {
    if (loadout.engravings() == null) return;
    for (var engraving : loadout.engravings().arkPassiveEffects()) {
      if (engraving == null || engraving.description() == null) continue;
      scan(
          Category.ENGRAVING,
          engraving.name(),
          engraving.description(),
          sources,
          true,
          conditional);
    }
  }

  private static void equipmentSources(CharacterLoadout loadout, List<Source> sources) {
    for (var equipment : loadout.equipment()) {
      if (equipment == null || equipment.detail() == null) continue;
      var detail = equipment.detail();
      // 어빌리티 스톤 감소 각인 "공격속도 감소 Lv.N"·"이동속도 감소 Lv.N": 레벨당 2% 감소(비교 기준 원본 모듈 78512, 계산 검증 실제 경로
      // 10-25).
      for (var stone : detail.stoneEngravings()) {
        if (stone == null || stone.name() == null || stone.level() == null || stone.level() <= 0)
          continue;
        var name = stone.name().strip();
        var axis =
            STONE_ATTACK_SPEED_DOWN.equals(name)
                ? Axis.ATTACK_SPEED
                : STONE_MOVE_SPEED_DOWN.equals(name) ? Axis.MOVE_SPEED : null;
        if (axis == null) continue;
        var label = name + " Lv." + stone.level();
        sources.add(
            new Source(
                Kind.OBSERVED,
                Category.ENGRAVING,
                axis,
                "스톤 " + label,
                STONE_SPEED_DOWN_PER_LEVEL.multiply(BigDecimal.valueOf(stone.level())).negate(),
                label));
      }
      for (var polish : detail.polishEffects()) {
        if (polish == null || polish.name() == null) continue;
        String text = polish.name() + " " + (polish.value() == null ? "" : polish.value());
        scan(Category.ACCESSORY, equipment.type(), text, sources, false);
      }
      for (var bracelet : detail.braceletEffects()) {
        if (bracelet == null || bracelet.text() == null) continue;
        var scanned = new ArrayList<Source>();
        scan(Category.BRACELET, equipment.type(), bracelet.text(), scanned, false);
        var stacks = BRACELET_STACKS.matcher(bracelet.text());
        for (var source : scanned) {
          boolean speed = source.axis() == Axis.ATTACK_SPEED || source.axis() == Axis.MOVE_SPEED;
          // "공격 적중 시 매 초마다 … 공격 및 이동 속도가 1% 증가한다. (최대 6중첩)" → 비교 기준 2곳은 최대 중첩(×6)으로 본다(#198).
          if (speed && stacks.reset().find())
            sources.add(
                new Source(
                    source.kind(),
                    source.category(),
                    source.axis(),
                    source.name() + "(최대 " + stacks.group(1) + "중첩 가정)",
                    source.value().multiply(new BigDecimal(stacks.group(1))),
                    source.text()));
          else sources.add(source);
        }
      }
    }
  }

  private static void cardSources(CharacterLoadout loadout, List<Source> sources) {
    if (loadout.cards() == null) return;
    for (var set : loadout.cards().effects()) {
      if (set == null) continue;
      for (var effect : set.items()) {
        if (effect == null || effect.description() == null) continue;
        scan(Category.CARD, effect.name(), effect.description(), sources, false);
      }
    }
  }

  /**
   * 켠 치명타 피해 가정 가운데 스킬별 값(skills[].damage)에 넣지 않은 것을 한 번 알린다(계산 검증 12-01, 스킬별 치명타 적중률과 같은 규칙). 직업
   * 상태 가정은 스킬별 기본에, 분류 한정 토글(해방 스킬 등)은 그 스킬 노드 몫에 들어 있어 빼고 센다. 없으면 null.
   */
  static String skillExcludedDamageNote(List<Source> sources) {
    var names = new java.util.LinkedHashSet<String>();
    var total = BigDecimal.ZERO;
    for (var source : sources)
      if (source.kind() == Kind.ASSUMED
          && source.axis() == Axis.CRIT_DAMAGE
          && !source.classState()
          && !CritEffectTable.categoryLimitedToggleSource(source.name())
          && source.value() != null
          && source.value().signum() != 0) {
        var name = source.name() == null ? "" : source.name();
        int open = name.indexOf('(');
        names.add(open > 0 ? name.substring(0, open).strip() : name);
        total = total.add(source.value());
      }
    if (names.isEmpty()) return null;
    return "켠 가정("
        + String.join("·", names)
        + ") 치명타 피해 +"
        + plain(scale(total))
        + "%는 스킬별 값에 넣지 않았어요.";
  }

  private static BigDecimal classState(List<Source> sources, Axis axis) {
    return sources.stream()
        .filter(source -> source.axis() == axis && source.classState())
        .map(Source::value)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static void assumptionSources(Assumptions input, Integer critStat, List<Source> sources) {
    if (input.backAttack())
      assumed(sources, Axis.CRIT, "백어택", BACK_ATTACK_CRIT, "백어택 적중 시 치명타 적중률 +10%");
    if (input.critPet()) assumed(sources, Axis.CRIT, "치명 펫", petCrit(critStat), "펫 효과 치명 +160");
    if (input.critSynergyCount() > 0)
      assumed(
          sources,
          Axis.CRIT,
          "치명타 시너지 " + input.critSynergyCount() + "개",
          SYNERGY_CRIT.multiply(BigDecimal.valueOf(input.critSynergyCount())),
          "파티 치명타 적중률 시너지 1개당 +10%(동일 직업 중복 제외)");
    assumed(sources, Axis.CRIT, "서포터 치명타 버프", input.supportCritRate(), "요청 가정");
    assumed(sources, Axis.CRIT, "트라이포드 치명타", input.tripodCritRate(), "요청 가정");
    assumed(sources, Axis.CRIT, "기타 치명타", input.extraCritRate(), "요청 가정");
    assumed(
        sources,
        Axis.ATTACK_SPEED,
        "공격 속도 가정",
        input.extraAttackSpeed(),
        "직업 각인·트라이포드·버프·음식 등 요청 가정");
    assumed(
        sources, Axis.MOVE_SPEED, "이동 속도 가정", input.extraMoveSpeed(), "직업 각인·트라이포드·버프·음식 등 요청 가정");
  }

  /** 트라이포드의 치명타 적중률. "…의 치명타 적중률"은 스킬 일부(예: 폭발의) 한정이라 조건부로 둔다. */
  private static final Pattern TRIPOD_CRIT =
      Pattern.compile("(의 )?치명타 적중률(?:이)?\\s*\\+?\\s*" + NUMBER + "%" + DIRECTION);

  /**
   * 트라이포드 치명타 피해(PM 총괄 12-01 판정 (1)): "치명타 피해가 60.0% 증가", "적에게 주는 치명타 피해가 180.0%". "치명타로 적중 시 주는
   * 피해"는 치명타 피해가 아니라 맞지 않는다(판정 (6)).
   */
  private static final Pattern TRIPOD_CRIT_DAMAGE =
      Pattern.compile("(의 )?치명타 피해(?:량)?(?:이|가)?\\s*\\+?\\s*" + NUMBER + "%" + DIRECTION);

  /** 확률로 걸리는 효과("20.0% 확률로 … 치명타 피해가 504.0% 증가")는 기댓값 출처가 없어 조건부로 둔다(판정 (4)). */
  private static final Pattern CHANCE_CONDITION = Pattern.compile("확률로");

  /** 같은 문장에서 앞에 오면 조건부로 보는 말: "…시"(오버차지 시, 퍼펙트 존 성공 시), "…상태에서", "…일 때". */
  private static final Pattern TRIPOD_CONDITION = Pattern.compile("(?:(?:^|\\s)시|상태에서|일 때)[ ,]");

  /**
   * 기본 켬 조건(crit-speed-v7, PM-백엔드 10-11 21:57): 트라이포드 문장의 조건이 이것이면 조건부로 빼지 않고 핵심 상태처럼 더한다. 보스 대상이면
   * '피격이상 면역인 적'은 늘 참이고, '차지 완료'는 그 트라이포드를 쓰는 정상 운용이다. 토글(key = 조건 이름)로 끌 수 있다.
   */
  record CoreCondition(String key, String label, Pattern pattern) {}

  static final List<CoreCondition> CORE_CONDITIONS =
      List.of(
          new CoreCondition(
              "피격이상 면역인 적", "피격이상 면역인 적(보스) 적중 가정", Pattern.compile("피격\\s*이상\\s*면역")),
          new CoreCondition("차지 완료", "차지 완료 가정", Pattern.compile("차지\\s*완료")));

  /** 레벨을 올린(2 이상) 스킬만 이름순으로 계산한다. */
  static List<SkillCrit> skillCrits(
      CharacterLoadout loadout, BigDecimal observedCrit, BigDecimal cap, List<String> limitations) {
    return skillCrits(
        loadout,
        observedCrit,
        cap,
        BASE_CRIT_DAMAGE,
        limitations,
        List.of(),
        Assumptions.NONE,
        new ArrayList<>());
  }

  static List<SkillCrit> skillCrits(
      CharacterLoadout loadout,
      BigDecimal observedCrit,
      BigDecimal cap,
      BigDecimal critDamage,
      List<String> limitations,
      List<NodeBonus> bonuses,
      Assumptions input,
      List<ToggleState> toggles) {
    if (loadout.skills() == null) return List.of();
    var result = new ArrayList<SkillCrit>();
    boolean missingTooltip = false;
    // 기본 켬 조건별로 걸린 트라이포드(토글 하나로 묶는다).
    var coreHits = new java.util.LinkedHashMap<CoreCondition, List<SkillTripod>>();
    for (var skill : loadout.skills()) {
      if (skill == null || skill.name() == null || skill.level() == null) continue;
      // 각성기(SkillType 100)·초각성기(101)와 이름을 모르는 1은 늘 Lv.1이라 레벨로 거르지 않는다(G1).
      if (skill.level() < 2 && !alwaysLevelOne(skill)) continue;
      var counted = new ArrayList<SkillTripod>();
      var conditional = new ArrayList<SkillTripod>();
      boolean known = true;
      for (var tripod : skill.tripods()) {
        if (tripod == null) continue;
        if (tripod.effect() == null) {
          known = false;
          continue;
        }
        var matcher = TRIPOD_CRIT.matcher(tripod.effect());
        while (matcher.find()) {
          var value = signed(matcher.group(2), matcher.group(3));
          var entry = new SkillTripod(tripod.name(), scale(value), tripod.effect());
          // '…의 치명타 적중률'은 다른 대상(다른 효과·버프)이라 조건부다. 다만 '스킬 및 스택트 효과의'는 이 스킬 자신이라 더한다(계산 검증 11-30 G2).
          if (matcher.group(1) != null && !ownSkillSubject(tripod.effect(), matcher.start()))
            conditional.add(entry);
          else if (conditionalClause(tripod.effect(), matcher.start())) {
            var core = coreCondition(tripod.effect(), matcher.start());
            if (core != null)
              coreHits
                  .computeIfAbsent(core, key -> new ArrayList<>())
                  .add(
                      new SkillTripod(
                          skill.name() + " · " + tripod.name(), entry.value(), entry.text()));
            if (core != null && input.on(core.key(), true))
              counted.add(new SkillTripod(entry.name(), entry.value(), entry.text(), core.label()));
            else if (core == null) {
              // 스킬을 쓰는 방법으로 맞추는 조건('퍼펙트 존 성공 시'·'…적중 시')은 모두 같은 규칙으로 더하고 조건을 붙인다. 스킬 밖 조건(생명력·파티)은
              // 조건부로 둔다(PM 총괄 11-30 G3).
              var played = playedCondition(tripod.effect(), matcher.start());
              if (played != null)
                counted.add(new SkillTripod(entry.name(), entry.value(), entry.text(), played));
              else conditional.add(entry);
            } else conditional.add(entry);
          } else counted.add(entry);
        }
      }
      if (!known) missingTooltip = true;
      // 트라이포드 치명타 피해(PM 총괄 12-01): 치명타 적중률과 같은 조건 규칙. 확률로 걸리는 것·다른 대상('…의 치명타 피해')·상태 조건은 조건부.
      var damageCounted = new ArrayList<SkillTripod>();
      var damageConditional = new ArrayList<SkillTripod>();
      for (var tripod : skill.tripods()) {
        if (tripod == null || tripod.effect() == null) continue;
        var matcher = TRIPOD_CRIT_DAMAGE.matcher(tripod.effect());
        while (matcher.find()) {
          var prefix = sentencePrefix(tripod.effect(), matcher.start());
          // '받는 치명타 피해'는 내가 받는 피해다.
          if (prefix.stripTrailing().endsWith("받는")) continue;
          var entry =
              new SkillTripod(
                  tripod.name(),
                  scale(signed(matcher.group(2), matcher.group(3))),
                  tripod.effect());
          if (CHANCE_CONDITION.matcher(prefix).find()) {
            damageConditional.add(
                new SkillTripod(entry.name(), entry.value(), entry.text(), "확률로 걸리는 효과"));
            continue;
          }
          if (matcher.group(1) != null && !ownSkillSubject(tripod.effect(), matcher.start())) {
            damageConditional.add(
                new SkillTripod(entry.name(), entry.value(), entry.text(), "다른 대상의 치명타 피해"));
            continue;
          }
          var core = coreCondition(tripod.effect(), matcher.start());
          if (core != null) {
            var labeled = new SkillTripod(entry.name(), entry.value(), entry.text(), core.label());
            (input.on(core.key(), true) ? damageCounted : damageConditional).add(labeled);
          } else if (conditionalClause(tripod.effect(), matcher.start())) {
            var played = playedCondition(tripod.effect(), matcher.start());
            if (played != null)
              damageCounted.add(new SkillTripod(entry.name(), entry.value(), entry.text(), played));
            else
              damageConditional.add(
                  new SkillTripod(
                      entry.name(), entry.value(), entry.text(), conditionClause(prefix)));
          } else damageCounted.add(entry);
        }
      }
      var damageTripodSum =
          known
              ? damageCounted.stream()
                  .map(SkillTripod::value)
                  .reduce(BigDecimal.ZERO, BigDecimal::add)
              : null;
      var tripodSum =
          known
              ? counted.stream().map(SkillTripod::value).reduce(BigDecimal.ZERO, BigDecimal::add)
              : null;
      var back =
          skill.attackType() == null
              ? null
              : skill.attackType() == CharacterLoadout.AttackType.BACK_ATTACK
                  ? BACK_ATTACK_CRIT
                  : BigDecimal.ZERO;
      var nodes = new ArrayList<SkillTripod>();
      var damageNodes = new ArrayList<SkillTripod>();
      for (var bonus : bonuses) {
        if (!bonus.appliesTo(skill)) continue;
        var entry =
            new SkillTripod(bonus.name(), scale(bonus.value()), bonus.text(), bonus.condition());
        if (bonus.axis() == Axis.CRIT) nodes.add(entry);
        else damageNodes.add(entry);
      }
      var damageSum =
          damageNodes.stream().map(SkillTripod::value).reduce(BigDecimal.ZERO, BigDecimal::add);
      var nodeSum = nodes.stream().map(SkillTripod::value).reduce(BigDecimal.ZERO, BigDecimal::add);
      var total =
          tripodSum == null || back == null
              ? null
              : observedCrit.add(back).add(tripodSum).add(nodeSum);
      result.add(
          new SkillCrit(
              skill.name(),
              skill.attackType(),
              scale(observedCrit),
              back == null ? null : scale(back),
              tripodSum == null ? null : scale(tripodSum),
              total == null ? null : scale(total),
              // 스킬 한정 감소(예: 암살자의 그림자 -10, #206)로 합이 0보다 작아져도 적용 값은 0에서 멈춘다.
              total == null ? null : scale(total.min(cap).max(BigDecimal.ZERO)),
              List.copyOf(counted),
              List.copyOf(conditional),
              scale(nodeSum),
              List.copyOf(nodes),
              // 트라이포드 문구를 못 읽은 스킬은 트라이포드 몫을 더하지 않는다(damageTripod null). 부분은 모두 소수 둘째 자리라 합이 그대로
              // 맞는다.
              scale(critDamage)
                  .add(damageSum)
                  .add(damageTripodSum == null ? BigDecimal.ZERO : damageTripodSum),
              List.copyOf(damageNodes),
              damageTripodSum == null ? null : scale(damageTripodSum),
              known ? List.copyOf(damageCounted) : List.of(),
              List.copyOf(damageConditional),
              scale(critDamage),
              cooldownWithGems(skill)));
    }
    result.sort(java.util.Comparator.comparing(SkillCrit::name));
    for (var hit : coreHits.entrySet()) {
      var core = hit.getKey();
      var max =
          hit.getValue().stream().map(SkillTripod::value).reduce(BigDecimal.ZERO, BigDecimal::max);
      var text =
          "기본 포함(스킬별 치명타 적중률만): "
              + String.join(
                  "; ", hit.getValue().stream().map(t -> t.name() + " — " + t.text()).toList());
      toggles.add(
          new ToggleState(
              core.key(), core.label(), Axis.CRIT, true, input.on(core.key(), true), max, text));
    }
    if (missingTooltip) limitations.add("갱신 전 캐시(최대 5분)라 트라이포드 효과를 읽지 못한 스킬은 스킬별 치명타 적중률을 비워 둬요.");
    return List.copyOf(result);
  }

  /** 공식 SkillType 중 늘 Lv.1인 값: 각성기(100)·초각성기(101)와 이름을 확인하지 못한 1. */
  static boolean alwaysLevelOne(CharacterLoadout.Skill skill) {
    var type = skill.skillType();
    return type != null && (type == 1 || type == 100 || type == 101);
  }

  /** '…의 치명타 적중률'의 대상이 이 스킬 자신인지("스킬 및 스택트 효과의"). */
  static boolean ownSkillSubject(String text, int matchStart) {
    return sentencePrefix(text, matchStart).strip().endsWith("스킬 및 스택트 효과");
  }

  /** 스킬 밖 조건(생명력·체력 문턱, 파티·아군 버프)은 플레이로 맞추는 조건이 아니다. */
  private static final Pattern OUTSIDE_CONDITION = Pattern.compile("생명력|체력|파티|아군");

  private static final Pattern PLAYED_CONDITION = Pattern.compile("(?:^|\\s)시[ ,]");

  /** 플레이로 맞추는 조건과 함께 있으면 조건부로 두는 상태·때 조건. */
  private static final Pattern STATE_CONDITION = Pattern.compile("상태에서|일 때");

  /**
   * 일치 위치가 속한 문장 앞쪽 조건이 스킬을 쓰는 방법으로 맞추는 '…시' 조건이면 그 조건 구(마지막 쉼표 뒤, 예: "퍼펙트 존 성공 시"), 아니면
   * null('…상태에서'·'…일 때'·스킬 밖 조건).
   */
  static String playedCondition(String text, int matchStart) {
    var prefix = sentencePrefix(text, matchStart);
    // 같은 문장에 상태·때 조건('…상태에서'·'…일 때')이 함께 있으면 플레이만으로 맞추는 조건이 아니라 조건부로 둔다(코드 리뷰 #1189 P3).
    if (OUTSIDE_CONDITION.matcher(prefix).find() || STATE_CONDITION.matcher(prefix).find())
      return null;
    // 수치에 가장 가까운(마지막) '…시'가 그 수치의 조건이다(코드 리뷰 #1189 P3: 앞 절을 고르던 것).
    var trigger = PLAYED_CONDITION.matcher(prefix);
    int end = -1;
    while (trigger.find()) end = trigger.start() + trigger.group().indexOf('시') + 1;
    if (end < 0) return null;
    // '시,'처럼 쉼표가 바로 붙어도 조건 구는 '시'에서 끝난다(빈 문자열이 되던 것).
    var clause = prefix.substring(0, end);
    // 앞 절과는 쉼표나 '…하며'·'…하고'로 이어진다 — 그 뒤만 조건이다.
    int start = clause.lastIndexOf(',') + 1;
    for (var joint : List.of("며 ", "고 ")) {
      int at = clause.lastIndexOf(joint);
      if (at >= 0) start = Math.max(start, at + joint.length());
    }
    return clause.substring(start).strip();
  }

  /** 조건부로 둔 문구의 조건 구: 문장 앞부분의 마지막 절(쉼표 뒤). 비면 "조건부 효과". */
  static String conditionClause(String prefix) {
    var clause = prefix.substring(prefix.lastIndexOf(',') + 1).strip();
    return clause.isEmpty() ? "조건부 효과" : clause;
  }

  /** 일치 위치가 속한 문장 앞쪽에 "…시"·"…상태에서"·"…일 때" 조건이 있는지. */
  static boolean conditionalClause(String text, int matchStart) {
    return TRIPOD_CONDITION.matcher(sentencePrefix(text, matchStart)).find();
  }

  /** 일치 위치가 속한 문장 앞쪽 조건이 기본 켬 조건이면 그 조건, 아니면 null. */
  static CoreCondition coreCondition(String text, int matchStart) {
    var prefix = sentencePrefix(text, matchStart);
    for (var core : CORE_CONDITIONS) if (core.pattern().matcher(prefix).find()) return core;
    return null;
  }

  /** 일치 위치가 속한 문장의 앞부분("40.0%" 같은 소수점은 문장 끝으로 보지 않는다). */
  private static String sentencePrefix(String text, int matchStart) {
    int sentence = text.lastIndexOf('.', matchStart - 1);
    while (sentence > 0
        && sentence + 1 < text.length()
        && Character.isDigit(text.charAt(sentence - 1))
        && Character.isDigit(text.charAt(sentence + 1)))
      sentence = text.lastIndexOf('.', sentence - 1);
    return text.substring(sentence + 1, matchStart);
  }

  /** 아크 패시브 노드 하나를 직업별 치명 효과 정답표로 판정한다(#189). 속도 효과는 기존 문구 해석을 그대로 쓰고, 치적·치피는 표의 판정으로만 더한다. */
  private static void arkPassiveNode(
      String name,
      String text,
      Assumptions input,
      List<Source> sources,
      List<String> conditionalDamage,
      List<String> conditionalRate,
      List<String> unclassified,
      BigDecimal[] agility,
      List<NodeBonus> skillBonuses,
      List<ToggleState> toggles,
      List<String> speedNotes) {
    var scanned = new ArrayList<Source>();
    scan(Category.ARK_PASSIVE, name, text, scanned, true, new ArrayList<>());
    nodeSpeed(
        name,
        text,
        scanned.stream()
            .filter(s -> s.axis() == Axis.ATTACK_SPEED || s.axis() == Axis.MOVE_SPEED)
            .toList(),
        input,
        sources,
        speedNotes,
        toggles);
    var rule = CritEffectTable.node(name);
    if (rule == null) {
      if (CritEffectTable.ANY_CRIT.matcher(text).find()) unclassified.add(name);
      return;
    }
    String base = rule.node();
    if (rule.rate() == CritEffectTable.Decision.SKILL)
      skillBonus(name, base, text, Axis.CRIT, input, skillBonuses, conditionalRate, toggles);
    if (rule.damage() == CritEffectTable.Decision.SKILL)
      skillBonus(
          name, base, text, Axis.CRIT_DAMAGE, input, skillBonuses, conditionalDamage, toggles);
    for (var toggle : CritEffectTable.toggles(base)) {
      var value = toggleValue(toggle, base, text);
      if (value == null) continue;
      boolean on = input.on(toggle.key(), toggle.coreState());
      if (on
          && toggle.exclusiveWith() != null
          && toggles.stream().anyMatch(t -> t.on() && t.key().equals(toggle.exclusiveWith()))) {
        on = false;
        (toggle.axis() == Axis.CRIT ? conditionalRate : conditionalDamage)
            .add(name + " " + plain(value) + "%(" + toggle.exclusiveWith() + "와 동시에 적용되지 않아 끔)");
      }
      toggles.add(
          new ToggleState(
              toggle.key(),
              toggle.label(),
              toggle.axis(),
              toggle.coreState(),
              on,
              scale(value),
              text,
              toggle.skillLimited()));
      if (on)
        sources.add(
            new Source(
                Kind.ASSUMED,
                Category.ASSUMPTION,
                toggle.axis(),
                toggle.label() + "(" + name + ")",
                value,
                text));
      else
        (toggle.axis() == Axis.CRIT ? conditionalRate : conditionalDamage)
            .add(name + " " + plain(value) + "%(" + toggle.label() + ", 켜기 가능)");
    }
    if (rule.rate() == CritEffectTable.Decision.INCLUDE
        || rule.rate() == CritEffectTable.Decision.EXCLUDE) {
      var value = rateValue(base, text);
      if (rule.rate() == CritEffectTable.Decision.INCLUDE) {
        if (base.equals("기민함")) agility[0] = value;
        else if (base.equals("피냄새")) {
          var state = classState(name, text);
          if (state != null) {
            boolean on = input.on(base, true);
            toggles.add(
                new ToggleState(base, "혼돈 상태 가정", Axis.CRIT, true, on, scale(state.value()), text));
            if (on) sources.add(state);
          }
        } else if (value != null)
          sources.add(
              new Source(Kind.OBSERVED, Category.ARK_PASSIVE, Axis.CRIT, name, value, text));
      } else if (value != null) conditionalRate.add(name + " " + plain(value) + "%");
    }
    if (rule.damage() == CritEffectTable.Decision.INCLUDE
        || rule.damage() == CritEffectTable.Decision.EXCLUDE) {
      var value = damageValue(base, text);
      if (rule.damage() == CritEffectTable.Decision.INCLUDE) {
        if (base.equals("기민함")) agility[1] = value;
        else if (value != null)
          sources.add(
              new Source(Kind.OBSERVED, Category.ARK_PASSIVE, Axis.CRIT_DAMAGE, name, value, text));
      } else if (value != null) conditionalDamage.add(name + " " + plain(value) + "%");
    }
  }

  /** 노드의 공격·이동 속도를 공이속 표(#198)로 판정한다. 표에 없으면 "분류 중"으로 남긴다. */
  private static void nodeSpeed(
      String name,
      String text,
      List<Source> speeds,
      Assumptions input,
      List<Source> sources,
      List<String> notes,
      List<ToggleState> toggles) {
    if (speeds.isEmpty()) speeds = partyNodeSpeeds(name, text);
    if (speeds.isEmpty()) return;
    var rule = CritEffectTable.speed(name);
    if (rule == null) {
      notes.add(name + "(분류 중)");
      return;
    }
    switch (rule.decision()) {
      case INCLUDE -> sources.addAll(speeds);
      case EXCLUDE -> notes.add(name + "(" + rule.basis() + ")");
      case CORE_STATE, SITUATIONAL -> {
        boolean core = rule.decision() == CritEffectTable.SpeedDecision.CORE_STATE;
        boolean on = input.on(rule.node(), core);
        for (var speed : speeds) {
          toggles.add(
              new ToggleState(
                  rule.node(), rule.label(), speed.axis(), core, on, scale(speed.value()), text));
          if (on)
            sources.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    speed.axis(),
                    rule.label() + "(" + name + ")",
                    speed.value(),
                    text));
        }
        if (!on) notes.add(name + "(" + rule.label() + ", 켜기 가능)");
      }
    }
  }

  /**
   * 공이속 표에 있는 노드의 '자신 및 … 파티원의' 절 공이속(표 고치기 D: 호크아이 두 번째 동료 '실버호크 소환 중 자신 및 24m 범위 내에 있는 파티원의 이동속도가
   * 8.0% 증가'). 일반 해석은 '…의 이동속도'를 다른 대상으로 보아 읽지 않는다. 표에 없는 노드는 지금처럼 읽지 않는다.
   */
  private static List<Source> partyNodeSpeeds(String name, String text) {
    if (CritEffectTable.speed(name) == null) return List.of();
    var party = partyTripodSpeeds(text);
    var speeds = new ArrayList<Source>();
    if (party.attack() != null)
      speeds.add(
          new Source(
              Kind.OBSERVED, Category.ARK_PASSIVE, Axis.ATTACK_SPEED, name, party.attack(), text));
    if (party.move() != null)
      speeds.add(
          new Source(
              Kind.OBSERVED, Category.ARK_PASSIVE, Axis.MOVE_SPEED, name, party.move(), text));
    return speeds;
  }

  /**
   * 스킬 한정 노드: 값(공식 문구 첫 값 × 배수)을 대상 스킬에만 넘기고, 기본에서 뺀 항목으로 남긴다. 상황 조건 노드(SKILL_BONUS_TOGGLES, #206)는
   * 토글(기본 끔)을 남기고 켰을 때만 그 스킬에 더한다. 합계에는 켜도 넣지 않는다.
   */
  private static void skillBonus(
      String name,
      String base,
      String text,
      Axis axis,
      Assumptions input,
      List<NodeBonus> skillBonuses,
      List<String> excluded,
      List<ToggleState> toggles) {
    var bonus = CritEffectTable.skillBonus(base, axis);
    if (bonus == null) return;
    var value = axis == Axis.CRIT ? rateValue(base, text) : damageValue(base, text);
    if (value == null) return;
    value = value.multiply(BigDecimal.valueOf(bonus.multiplier()));
    var toggleLabel = CritEffectTable.SKILL_BONUS_TOGGLES.get(base);
    if (toggleLabel != null) {
      boolean on = input.on(base, false);
      toggles.add(new ToggleState(base, toggleLabel, axis, false, on, scale(value), text));
      if (on)
        skillBonuses.add(
            new NodeBonus(name, axis, bonus.target(), bonus.skill(), value, text, toggleLabel));
    } else if (!bonus.classState() || input.classState())
      skillBonuses.add(new NodeBonus(name, axis, bonus.target(), bonus.skill(), value, text));
    excluded.add(
        name
            + " "
            + plain(value)
            + "%("
            + (bonus.target() == CritEffectTable.Target.BACK_ATTACK
                ? "백 어택 스킬"
                : bonus.target() == CritEffectTable.Target.DIRECTIONAL
                    ? "방향성 공격 스킬"
                    : bonus.skill())
            + "에만"
            + (bonus.basis() == null ? "" : ", " + bonus.basis())
            + (toggleLabel == null ? "" : ", " + toggleLabel)
            + (toggleLabel == null && bonus.classState() && !input.classState()
                ? ", " + CLASS_STATE_OFF
                : "")
            + ")");
  }

  /**
   * 직업 상태(혼돈·페르소나·환수 각성 등) 조건 효과를 가정을 꺼서 스킬별 값에도 넣지 않았을 때 넣지 않은 효과 줄 끝에 붙이는 말(줄 머리말의 "스킬별 치명타 적중률에
   * 반영"이 이 줄에는 맞지 않음을 알린다, 계산 검증 #1485).
   */
  static final String CLASS_STATE_OFF = "직업 상태 가정을 꺼서 넣지 않음";

  /** PM 총괄 12-01 문장 모양: '<줄 이름>의 <분류> 치명타 피해 +N%는 …'(화면에 그대로 보인다). */
  static String unconfirmedGroupSentence(String name, String group, BigDecimal value) {
    return lineName(name)
        + "의 "
        + group
        + " 치명타 피해 +"
        + plain(scale(value))
        + "%는 어떤 스킬이 해당하는지 공식 자료로 확인하지 못해 넣지 않았어요.";
  }

  /** 스킬 이름 치명타 피해 가운데 그 스킬이 스킬 목록에 없는 것을 알림 줄로 남긴다. */
  static void missingSkillDamage(
      CharacterLoadout loadout, List<NodeBonus> bonuses, List<SkillTripod> notes) {
    var names = new java.util.HashSet<String>();
    if (loadout.skills() != null)
      for (var skill : loadout.skills())
        if (skill != null && skill.name() != null) names.add(skill.name());
    for (var bonus : bonuses) {
      if (bonus.axis() != Axis.CRIT_DAMAGE
          || bonus.target() != CritEffectTable.Target.SKILL
          || names.contains(bonus.skill())) continue;
      notes.add(
          new SkillTripod(
              bonus.name(),
              scale(bonus.value()),
              bonus.text(),
              lineName(bonus.name())
                  + "의 "
                  + bonus.skill()
                  + " 치명타 피해 +"
                  + plain(scale(bonus.value()))
                  + "%는 이 캐릭터의 스킬 목록에 "
                  + bonus.skill()
                  + subjectParticle(bonus.skill())
                  + " 없어 넣지 않았어요."));
    }
  }

  /** 화면 문장용 줄 이름: 노드 레벨("숙련된 힘 Lv.3" → "숙련된 힘")과 코어 앞머리("질서의 별 코어 : 불영세 17P" → "불영세 17P")를 뗀다. */
  static String lineName(String name) {
    var line = name.replaceFirst("\\s+Lv\\.\\d+$", "").strip();
    int colon = line.lastIndexOf(" : ");
    return colon >= 0 ? line.substring(colon + 3).strip() : line;
  }

  /** 받침이 있으면 '이', 없으면 '가'(한글이 아니면 '이(가)'). */
  static String subjectParticle(String word) {
    if (word == null || word.isEmpty()) return "이(가)";
    char last = word.charAt(word.length() - 1);
    if (last < '가' || last > '힣') return "이(가)";
    return (last - '가') % 28 == 0 ? "가" : "이";
  }

  private static String plain(BigDecimal value) {
    return value.stripTrailingZeros().toPlainString();
  }

  private static final Pattern RATE_VALUE =
      Pattern.compile("치명타 적중률(?:이)?\\s*(?:추가로\\s*)?\\+?\\s*" + NUMBER + "%" + DIRECTION);

  /** 중첩되는 치명타 적중률의 최대 값('치명타 적중률이 3.0초간 5.5% 씩 최대 27.6% 까지'). */
  private static final Pattern STACK_MAX_RATE =
      Pattern.compile("치명타 적중률이.{0,40}?최대\\s*([0-9]+(?:\\.[0-9]+)?)%");

  private static final Pattern DAMAGE_VALUE =
      Pattern.compile("치명타 피해(?:량)?(?:이|가)?\\s*(?:추가로\\s*)?\\+?\\s*" + NUMBER + "%" + DIRECTION);
  private static final Pattern AGILITY_DAMAGE =
      Pattern.compile("공격 속도 증가량 %의\\s*" + NUMBER + "%\\s*만큼 치명타 피해");
  private static final Pattern AGILITY_RATE =
      Pattern.compile("이동 속도 증가량 %의\\s*" + NUMBER + "%\\s*만큼 치명타 적중률");

  /** 표의 노드에서 치명타 적중률 값. 달인은 중첩 곱, 피냄새는 "로 변경" 값, 기민함은 이동 속도 1%당 비율. 그 밖에는 첫 일치 값. */
  static BigDecimal rateValue(String base, String text) {
    Matcher matcher;
    switch (base) {
      case "달인" -> {
        matcher = STACKED_CRIT.matcher(text);
        if (matcher.find())
          return new BigDecimal(matcher.group(1)).multiply(new BigDecimal(matcher.group(2)));
        return null;
      }
      case "피냄새" -> {
        var state = CLASS_STATE_ASSUMPTIONS.getFirst().pattern().matcher(text);
        return state.find() ? new BigDecimal(state.group(1)) : null;
      }
      case "기민함" -> {
        matcher = AGILITY_RATE.matcher(text);
        return matcher.find()
            ? new BigDecimal(matcher.group(1)).divide(BigDecimal.valueOf(100))
            : null;
      }
      default -> {
        matcher = RATE_VALUE.matcher(text);
        return matcher.find() ? signed(matcher.group(1), matcher.group(2)) : null;
      }
    }
  }

  static BigDecimal damageValue(String base, String text) {
    if (base.equals("기민함")) {
      var matcher = AGILITY_DAMAGE.matcher(text);
      return matcher.find()
          ? new BigDecimal(matcher.group(1)).divide(BigDecimal.valueOf(100))
          : null;
    }
    var matcher = DAMAGE_VALUE.matcher(text);
    return matcher.find() ? signed(matcher.group(1), matcher.group(2)) : null;
  }

  private static BigDecimal toggleValue(CritEffectTable.Toggle toggle, String base, String text) {
    BigDecimal value;
    if (toggle.pattern() == null) value = rateValue(base, text);
    else {
      var matcher = toggle.pattern().matcher(text);
      value = matcher.find() ? new BigDecimal(matcher.group(1)) : null;
    }
    if (value != null && toggle.multiplier() != 1)
      value = value.multiply(BigDecimal.valueOf(toggle.multiplier()));
    if (value == null || !toggle.incremental()) return value;
    var baseValue = rateValue(base, text);
    return baseValue == null ? null : value.subtract(baseValue);
  }

  /** 기민함: 기본 공격·이동 속도 증가량(상한 40 적용)에 비율을 곱한다. 비교 기준의 "질풍노도 기민함"과 같은 기준(정답표 c09 12/48). */
  private static void agilitySources(BigDecimal[] agility, List<Source> sources) {
    if (agility[0] == null && agility[1] == null) return;
    // "기본 … 속도 증가량"은 증가분만 합한다. 질량 증가(공격 속도 -10%) 같은 감소는 빼지 않는다(비교 기준 2곳 일치, 정답표 6-2).
    var move = increase(sources, Axis.MOVE_SPEED).min(SPEED_CAP);
    var attack = increase(sources, Axis.ATTACK_SPEED).min(SPEED_CAP);
    if (agility[0] != null)
      sources.add(
          new Source(
              Kind.OBSERVED,
              Category.ARK_PASSIVE,
              Axis.CRIT,
              "기민함(이동 속도 " + move.stripTrailingZeros().toPlainString() + "%)",
              move.multiply(agility[0]),
              "기본 이동 속도 증가량 %의 "
                  + agility[0].movePointRight(2).stripTrailingZeros().toPlainString()
                  + "% 만큼 치명타 적중률"));
    if (agility[1] != null)
      sources.add(
          new Source(
              Kind.OBSERVED,
              Category.ARK_PASSIVE,
              Axis.CRIT_DAMAGE,
              "기민함(공격 속도 " + attack.stripTrailingZeros().toPlainString() + "%)",
              attack.multiply(agility[1]),
              "기본 공격 속도 증가량 %의 "
                  + agility[1].movePointRight(2).stripTrailingZeros().toPlainString()
                  + "% 만큼 치명타 피해"));
  }

  private static BigDecimal increase(List<Source> sources, Axis axis) {
    return sources.stream()
        .filter(source -> source.axis() == axis && source.value().signum() > 0)
        .map(Source::value)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  /** 공용 아크 그리드 코어: 현재 포인트로 달성한 구간 문구의 치명타 적중률·피해를 더한다. */
  private static void gridCoreSources(
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles,
      List<String> unclassified,
      List<String> conditionalRate,
      List<NodeBonus> skillBonuses) {
    if (loadout.arkGrid() == null) return;
    for (var slot : loadout.arkGrid().slots()) {
      if (slot == null || slot.name() == null || slot.core() == null || slot.point() == null)
        continue;
      for (var core : CritEffectTable.COMMON_CORES.entrySet()) {
        if (!slot.name().endsWith(core.getKey())) continue;
        var pattern = core.getValue() == Axis.CRIT ? RATE_VALUE : DAMAGE_VALUE;
        var total = BigDecimal.ZERO;
        var texts = new ArrayList<String>();
        for (var option : slot.core().options()) {
          if (option == null || option.text() == null || option.threshold() > slot.point())
            continue;
          var matcher = pattern.matcher(option.text());
          while (matcher.find()) {
            total = total.add(signed(matcher.group(1), matcher.group(2)));
            texts.add(option.text());
          }
        }
        if (total.signum() != 0)
          sources.add(
              new Source(
                  Kind.OBSERVED,
                  Category.ARK_GRID,
                  core.getValue(),
                  slot.name() + " " + slot.point() + "P",
                  total,
                  String.join(" ", texts)));
      }
      if (slot.name().endsWith("재빠른 공격")) commonCoreSpeed(slot, sources);
      classCoreSpeed(slot, input, sources, toggles);
      if (CritEffectTable.COMMON_CORES.keySet().stream().noneMatch(slot.name()::endsWith))
        classCoreSources(
            slot, input, sources, toggles, unclassified, conditionalRate, skillBonuses);
    }
  }

  /**
   * 대상 스킬을 표에서 정한 SKILL_ONLY 코어(CORE_SKILL_TARGETS, #206): 달성 구간 문구에서 그 스킬 이름부터 그 문장 끝까지에 있는 대상 축의
   * 값 ("치명타 피해(량)이 X% 증가" 또는 "치명타 적중률이 X% 감소" 등, 감소면 음수)만 그 스킬에 더한다(같은 문구의 다른 스킬 문장 값은 넣지 않음). 높은
   * 구간에서 다시 나와도 한 번만(절댓값이 가장 큰 값). classState 대상은 직업 상태 가정이 꺼져 있으면 더하지 않는다. 치명타 적중률 대상은 스킬 한정 노드와
   * 같은 말로 기본에 넣지 않은 효과 줄(conditionalRate)에 늘 남긴다(가정이 꺼져 있어도 보이게, 코드 리뷰 #1485).
   */
  static void targetCoreBonus(
      CharacterLoadout.GridSlot slot,
      CritEffectTable.CoreTarget target,
      Assumptions input,
      List<NodeBonus> skillBonuses,
      List<String> conditionalRate) {
    var pattern = target.axis() == Axis.CRIT ? RATE_VALUE : DAMAGE_VALUE;
    NodeBonus best = null;
    for (var option : slot.core().options()) {
      if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
      var value = targetSentenceValue(option.text(), target.skill(), pattern);
      if (value == null || (best != null && best.value().abs().compareTo(value.abs()) >= 0))
        continue;
      best =
          new NodeBonus(
              slot.name() + " " + option.threshold() + "P",
              target.axis(),
              CritEffectTable.Target.SKILL,
              target.skill(),
              value,
              option.text(),
              null);
    }
    if (best == null) return;
    if (!target.classState() || input.classState()) skillBonuses.add(best);
    if (target.axis() == Axis.CRIT)
      conditionalRate.add(
          best.name()
              + " "
              + plain(best.value())
              + "%("
              + target.skill()
              + "에만"
              + (target.classState() && !input.classState() ? ", " + CLASS_STATE_OFF : "")
              + ")");
  }

  /** 문구에서 대상 스킬 이름부터 그 문장 끝('다.')까지의 치명타 피해 값. 없으면 null. */
  static BigDecimal targetSentenceDamage(String text, String target) {
    return targetSentenceValue(text, target, DAMAGE_VALUE);
  }

  /** 문구에서 대상 스킬 이름부터 그 문장 끝('다.')까지에 있는 pattern 값(감소면 음수). 없으면 null. */
  static BigDecimal targetSentenceValue(String text, String target, Pattern pattern) {
    for (int from = text.indexOf(target); from >= 0; from = text.indexOf(target, from + 1)) {
      int end = text.indexOf("다.", from);
      var sentence = text.substring(from, end < 0 ? text.length() : end + 2);
      var matcher = pattern.matcher(sentence);
      if (matcher.find()) return signed(matcher.group(1), matcher.group(2));
    }
    return null;
  }

  /**
   * 직업 코어의 스킬 이름이 붙은 치명타 피해는 그 스킬에만 더한다. 같은 '운명' 문구가 높은 구간에서 '효과가 강화되어'로 다시 나와도 한 번만(가장 큰 값, 계산 검증
   * 12-01: 회오리 +60). 중첩마다 붙는 문구는 상태 값이 없어 넣지 않는다.
   */
  static void namedCoreDamage(CharacterLoadout.GridSlot slot, List<NodeBonus> skillBonuses) {
    var named = new java.util.LinkedHashMap<String, NodeBonus>();
    for (var option : slot.core().options()) {
      if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
      if (option.text().contains("중첩")) continue;
      var matcher = CORE_SKILL_DAMAGE.matcher(option.text());
      while (matcher.find()) {
        var skill = matcher.group(2).strip();
        // 분류 전체('…스킬'), 조건 구('… 시 '), 대상 구('적에게 주는')는 스킬 이름이 아니다(코드 리뷰 #1216 P3).
        if (skill.isEmpty()
            || skill.endsWith("스킬")
            || skill.contains(" 시 ")
            || skill.contains("적에게")
            || skill.endsWith("주는")) continue;
        var fate = matcher.group(1);
        var value = new BigDecimal(matcher.group(3));
        var key = (fate == null ? option.threshold() + "P" : fate) + "|" + skill;
        var previous = named.get(key);
        if (previous != null && previous.value().compareTo(value) >= 0) continue;
        named.put(
            key,
            new NodeBonus(
                slot.name() + " " + option.threshold() + "P",
                Axis.CRIT_DAMAGE,
                CritEffectTable.Target.SKILL,
                skill,
                value,
                option.text(),
                fate == null ? null : "'" + fate + "' 효과 중"));
      }
    }
    skillBonuses.addAll(named.values());
  }

  /** 직업 코어를 이름 표(CritEffectTable.CLASS_CORES)로 판정한다. 급소 노출(WEAK_POINT)은 직업 버프 표에서 처리한다. */
  private static void classCoreSources(
      CharacterLoadout.GridSlot slot,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles,
      List<String> unclassified,
      List<String> conditionalRate,
      List<NodeBonus> skillBonuses) {
    var rule = CritEffectTable.classCore(slot.name());
    // 치명 효과가 없는 코어(NO_CRIT, #206)도 달성 구간에 치명 문구가 다시 생기면 표에 없는 코어처럼 분류 중으로 남긴다.
    if (rule == null || rule.decision() == CritEffectTable.CoreDecision.NO_CRIT) {
      boolean crit =
          slot.core().options().stream()
              .anyMatch(
                  option ->
                      option != null
                          && option.text() != null
                          && option.threshold() <= slot.point()
                          && CritEffectTable.ANY_CRIT.matcher(option.text()).find());
      if (crit) unclassified.add(slot.name());
      return;
    }
    if (rule.decision() == CritEffectTable.CoreDecision.SITUATIONAL) {
      for (var option : slot.core().options()) {
        if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
        var matcher = RATE_VALUE.matcher(option.text());
        if (!matcher.find()) continue;
        var value = signed(matcher.group(1), matcher.group(2));
        boolean on = input.on(rule.core(), false);
        toggles.add(
            new ToggleState(
                rule.core(), rule.label(), Axis.CRIT, false, on, scale(value), option.text()));
        if (on)
          sources.add(
              new Source(
                  Kind.ASSUMED,
                  Category.ASSUMPTION,
                  Axis.CRIT,
                  rule.label() + "(" + slot.name() + ")",
                  value,
                  option.text()));
        else
          conditionalRate.add(slot.name() + " " + plain(value) + "%(" + rule.label() + ", 켜기 가능)");
      }
      return;
    }
    if (rule.decision() == CritEffectTable.CoreDecision.SKILL_ONLY) {
      var target = CritEffectTable.CORE_SKILL_TARGETS.get(rule.core());
      if (target != null) targetCoreBonus(slot, target, input, skillBonuses, conditionalRate);
      else namedCoreDamage(slot, skillBonuses);
      return;
    }
    if (rule.decision() != CritEffectTable.CoreDecision.INCLUDE) return;
    // 스킬 이름이 붙은 '운명' 치명타 적중률("'운명: 연파' : 연환파신권의 치명타 적중률이 100.0% 증가")은 기본이 아니라 그 스킬에만 더하고, 운명
    // 효과를 조건으로 붙인다 — 다른 스킬을 쓰면 얻는 스킬 운용 상태라 플레이로 맞추는 조건이다(PM 총괄 11-30 G3·G4).
    for (var option : slot.core().options()) {
      if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
      var skillFate = CORE_SKILL_FATE.matcher(option.text());
      while (skillFate.find())
        skillBonuses.add(
            new NodeBonus(
                slot.name() + " " + option.threshold() + "P",
                Axis.CRIT,
                CritEffectTable.Target.SKILL,
                skillFate.group(2).strip(),
                new BigDecimal(skillFate.group(3)),
                option.text(),
                "'" + skillFate.group(1) + "' 효과 중"));
    }
    namedCoreDamage(slot, skillBonuses);
    for (var axis : List.of(Axis.CRIT, Axis.CRIT_DAMAGE)) {
      var pattern = axis == Axis.CRIT ? CORE_RATE_ONLY : CORE_DAMAGE_ONLY;
      var total = BigDecimal.ZERO;
      var texts = new ArrayList<String>();
      for (var option : slot.core().options()) {
        if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
        var text = option.text().strip();
        var matcher = pattern.matcher(text);
        if (!matcher.matches()) {
          // '운명' 상태의 치명타 적중률("'운명: X' : 치명타 적중률이 N% 증가하고, …", M40 R1). 스킬 이름이 붙은 문구는 맞지 않는다.
          if (axis != Axis.CRIT) continue;
          matcher = CORE_RATE_FATE.matcher(text);
          if (!matcher.find()) continue;
        }
        total = total.add(new BigDecimal(matcher.group(1)));
        texts.add(option.text());
      }
      if (total.signum() != 0)
        sources.add(
            new Source(
                Kind.OBSERVED,
                Category.ARK_GRID,
                axis,
                slot.name() + " " + slot.point() + "P",
                total,
                String.join(" ", texts)));
    }
  }

  /**
   * 직업 코어(INCLUDE)의 달성 구간 문구. 대상이 스킬 분류 전체인 "일반 스킬의"·"충격 스킬의"는 비교 기준처럼 기본에 더한다(M40 R1·R3). 스킬 이름이
   * 붙은 문구(예: "섬열란아 치명타 피해량", "연환파신권의 치명타 적중률")는 맞지 않아 기본에 더하지 않는다('운명' 스킬 한정 치명타 적중률은
   * CORE_SKILL_FATE로 그 스킬에만).
   */
  private static final String CORE_SKILL_CATEGORY = "(?:(?:일반|충격) 스킬의\\s*)?";

  private static final Pattern CORE_RATE_ONLY =
      Pattern.compile(CORE_SKILL_CATEGORY + "치명타 적중률이\\s*" + NUMBER + "%\\s*증가한다\\.");
  private static final Pattern CORE_DAMAGE_ONLY =
      Pattern.compile(CORE_SKILL_CATEGORY + "치명타 피해(?:량이|가)\\s*" + NUMBER + "%\\s*증가한다\\.");

  /** 직업 코어 '운명' 상태의 치명타 적중률: "'운명: 불완전 연소' : 치명타 적중률이 10.0% 증가하고, …" */
  private static final Pattern CORE_RATE_FATE =
      Pattern.compile("'운명: [^']+'\\s*:\\s*치명타 적중률이\\s*" + NUMBER + "%\\s*증가(?:한다\\.|하고)");

  /** 직업 코어 '운명' 상태의 스킬 한정 치명타 적중률: "'운명: 연파' : 연환파신권의 치명타 적중률이 100.0% 증가하고, …" */
  private static final Pattern CORE_SKILL_FATE =
      Pattern.compile("'(운명: [^']+)'\\s*:\\s*([^'.:]+?)의 치명타 적중률이\\s*" + NUMBER + "%\\s*증가");

  /**
   * 직업 코어의 스킬 이름이 붙은 치명타 피해(스킬별 치명타 피해, PM 총괄 12-01): "가디언의 낙뢰의 치명타 피해량이 10.0% 증가", "섬열란아 치명타 피해량이
   * 25.0% 증가", "무상신권의 피해량이 16.0%, 치명타 피해량이 20.0% 증가", "'운명: 회오리' : 허리케인 소드의 치명타 피해량이 60.0% 증가". 분류
   * 전체("일반 스킬의"·"충격 스킬의")는 CORE_DAMAGE_ONLY로 기본에 더한다.
   */
  private static final Pattern CORE_SKILL_DAMAGE =
      Pattern.compile(
          "(?:'(운명: [^']+)'\\s*:\\s*(?:효과가 강화되어\\s*)?)?([^'.,:\\[\\]]+?)(?:의)?\\s*(?:피해량이\\s*[0-9.]+%,\\s*)?치명타 피해량이\\s*"
              + NUMBER
              + "%\\s*증가");

  /** 직업 코어의 급소 노출: "급소 노출 효과가 적용되어, 대상이 자신 및 파티원에게 받는 치명타 저항률이 … X% 감소" */
  private static final Pattern CORE_WEAK_POINT =
      Pattern.compile("급소 노출 효과가 적용되어[^.]*?치명타 저항률이(?:\\s*[0-9.]+초 동안)?\\s*" + NUMBER + "%\\s*감소");

  /** 달성한 직업 코어(표의 WEAK_POINT) 옵션 중 급소 노출(치적 시너지) 문구. 없으면 null. */
  private static CharacterLoadout.CoreOption coreWeakPoint(CharacterLoadout loadout) {
    if (loadout.arkGrid() == null) return null;
    for (var slot : loadout.arkGrid().slots()) {
      if (slot == null || slot.core() == null || slot.point() == null) continue;
      var rule = CritEffectTable.classCore(slot.name());
      if (rule == null || rule.decision() != CritEffectTable.CoreDecision.WEAK_POINT) continue;
      for (var option : slot.core().options())
        if (option != null
            && option.text() != null
            && option.threshold() <= slot.point()
            && CORE_WEAK_POINT.matcher(option.text()).find()) return option;
    }
    return null;
  }

  /**
   * 직업 코어의 '운명' 상태 공이속(표 고치기 D, CritEffectTable.CORE_SPEEDS). 달성 구간 문구에서 읽고 기본 켬 토글(가정 출처)로 둔다. 표에
   * 없는 직업 코어의 공이속은 더하지 않는다(비교 기준도 넣지 않음).
   */
  private static void classCoreSpeed(
      CharacterLoadout.GridSlot slot,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles) {
    var rule = CritEffectTable.coreSpeed(slot.name());
    if (rule == null) return;
    for (var option : slot.core().options()) {
      if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
      var read = namedSpeeds(rule.pattern(), option.text());
      if (read == null) continue;
      boolean on = input.on(rule.label(), true);
      for (var axis : List.of(Axis.ATTACK_SPEED, Axis.MOVE_SPEED)) {
        var value = axis == Axis.ATTACK_SPEED ? read[0] : read[1];
        if (value == null) continue;
        toggles.add(
            new ToggleState(
                rule.label(), rule.label(), axis, true, on, scale(value), option.text()));
        if (on)
          sources.add(
              new Source(
                  Kind.ASSUMED,
                  Category.ASSUMPTION,
                  axis,
                  rule.label() + "(" + slot.name() + ")",
                  value,
                  option.text()));
      }
      return;
    }
  }

  /** 혼돈의 해 "재빠른 공격" 달성 구간의 공격 속도(10P 1.00 + 17P 3.00 = 4, 비교 기준 2곳 포함, 10-10). */
  private static void commonCoreSpeed(CharacterLoadout.GridSlot slot, List<Source> sources) {
    var total = BigDecimal.ZERO;
    var texts = new ArrayList<String>();
    for (var option : slot.core().options()) {
      if (option == null || option.text() == null || option.threshold() > slot.point()) continue;
      var matcher = ATTACK_SPEED.matcher(option.text());
      while (matcher.find()) {
        if (matcher.group(1) != null) continue;
        total = total.add(signed(matcher.group(2), matcher.group(3)));
        texts.add(option.text());
      }
    }
    if (total.signum() != 0)
      sources.add(
          new Source(
              Kind.OBSERVED,
              Category.ARK_GRID,
              Axis.ATTACK_SPEED,
              slot.name() + " " + slot.point() + "P",
              total,
              String.join(" ", texts)));
  }

  /** 팔찌의 적중 시 8초 효과(대상 치명타 저항·치명타 피해 저항 감소). 기본 끔 토글. */
  private static void braceletToggles(
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles,
      List<String> conditionalRate,
      List<String> conditionalDamage) {
    for (var equipment : loadout.equipment()) {
      if (equipment == null || equipment.detail() == null) continue;
      for (var bracelet : equipment.detail().braceletEffects()) {
        if (bracelet == null || bracelet.text() == null) continue;
        for (var rule : CritEffectTable.BRACELET_TOGGLES) {
          var matcher = rule.pattern().matcher(bracelet.text());
          if (!matcher.find()) continue;
          var value = new BigDecimal(matcher.group(1));
          boolean on = input.on(rule.key(), false);
          toggles.add(
              new ToggleState(
                  rule.key(), rule.label(), rule.axis(), false, on, scale(value), bracelet.text()));
          if (on)
            sources.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    rule.axis(),
                    rule.label() + "(팔찌)",
                    value,
                    bracelet.text()));
          else
            (rule.axis() == Axis.CRIT ? conditionalRate : conditionalDamage)
                .add("팔찌 " + plain(value) + "%(" + rule.label() + ", 켜기 가능)");
        }
      }
    }
  }

  /**
   * 직업 자기 버프의 공이속(슬레이어 폭주 20, 표 고치기 D: 리퍼 혼돈 상태·스카우터 하이퍼 싱크·배틀마스터 바람의 속삭임). 같은 key의 치명 토글과 한 토글로 켜고
   * 끈다. 노드·스킬 관문이 있으면 장착했을 때만.
   */
  private static void classSpeedSources(
      CharacterProfile profile,
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles) {
    for (var buff : CritEffectTable.CLASS_SPEED_BUFFS) {
      if (!buff.className().equals(profile.className())) continue;
      if (buff.node() != null && !hasNode(loadout, buff.node())) continue;
      if (buff.skill() != null && !hasSkill(loadout, buff.skill())) continue;
      boolean on = input.on(buff.key(), true);
      for (var axis : List.of(Axis.ATTACK_SPEED, Axis.MOVE_SPEED)) {
        var value = axis == Axis.ATTACK_SPEED ? buff.attack() : buff.move();
        toggles.add(
            new ToggleState(buff.key(), buff.label(), axis, true, on, scale(value), buff.basis()));
        if (on)
          sources.add(
              new Source(
                  Kind.ASSUMED, Category.ASSUMPTION, axis, buff.label(), value, buff.basis()));
      }
    }
  }

  /** 장착한 아크 패시브 노드 이름(레벨 뺀)이 name인가. */
  private static boolean hasNode(CharacterLoadout loadout, String name) {
    if (loadout.arkPassive() == null) return false;
    for (var effect : loadout.arkPassive().effects())
      if (effect != null
          && effect.description() != null
          && nodeName(effect.description()).replaceFirst("\\s+Lv\\.\\d+$", "").strip().equals(name))
        return true;
    return false;
  }

  /** 공식 문구에서 자기 공이속을 이름 붙은 그룹(a 공격, m 이동, b 둘 다)으로 읽는다. 찾지 못하면 null. */
  static BigDecimal[] namedSpeeds(java.util.regex.Pattern pattern, String text) {
    if (text == null) return null;
    var matcher = pattern.matcher(text.replaceAll("\\s+", " "));
    if (!matcher.find()) return null;
    var groups = pattern.namedGroups();
    BigDecimal attack = null;
    BigDecimal move = null;
    if (groups.containsKey("b")) attack = move = new BigDecimal(matcher.group("b"));
    if (groups.containsKey("a")) attack = new BigDecimal(matcher.group("a"));
    if (groups.containsKey("m")) move = new BigDecimal(matcher.group("m"));
    return new BigDecimal[] {attack, move};
  }

  /** 문장 끝(마침표 뒤 공백). 8.0·24.0m 같은 숫자 안의 점은 뒤에 공백이 없어 나누지 않는다. */
  private static final Pattern SENTENCE_END = Pattern.compile("(?<=\\.)\\s+|(?<=\\.)(?=[가-힣])");

  /** 한 문장 안의 "자신 및 (범위 안의) 파티원의 ". 이 뒤가 자신과 파티원이 함께 받는 효과다. */
  private static final Pattern PARTY_SUBJECT = Pattern.compile("자신 및.{0,30}?파티원의\\s*");

  /** "공격 속도와 이동 속도가 각각 a%(, b%)": b가 없으면 둘 다 a. */
  private static final Pattern PARTY_EACH =
      Pattern.compile(
          "공격 ?속도(?:와| 및) 이동 ?속도(?:가)?\\s*각각\\s*"
              + NUMBER
              + "%(?:\\s*(?:,|와|및)\\s*"
              + NUMBER
              + "%)?"
              + DIRECTION);

  /**
   * 트라이포드 문구의 자신 및 파티원 공이속. attack·move는 그 절에서 읽은 합(없으면 null), rest는 파티 절을 뺀 나머지 문구. found()면 파티
   * 규칙을 쓴다.
   */
  public record PartySpeeds(BigDecimal attack, BigDecimal move, String rest) {
    public boolean found() {
      return attack != null || move != null;
    }
  }

  /**
   * 자신 및 파티원 공이속 절을 문장 단위로 읽는다(PM 총괄 11-09 규칙). 공식 줄바꿈은 공백으로 본다. 문장마다 "자신 및 … 파티원의 " 뒤만 자기 속도로
   * 읽고(같은 문장의 다른 "…의 공격 속도"는 여전히 다른 대상), 앞부분과 파티 주어가 없는 문장은 rest로 남긴다. 문장을 넘어 묶지 않는다.
   */
  public static PartySpeeds partyTripodSpeeds(String effect) {
    if (effect == null) return new PartySpeeds(null, null, null);
    BigDecimal attack = null;
    BigDecimal move = null;
    var rest = new StringBuilder();
    for (var sentence : SENTENCE_END.split(effect.replaceAll("\\s+", " ").strip())) {
      var subject = PARTY_SUBJECT.matcher(sentence);
      if (!subject.find()) {
        rest.append(sentence).append(' ');
        continue;
      }
      var clause = sentence.substring(subject.end());
      var found = new ArrayList<Source>();
      var eachSpans = new ArrayList<int[]>();
      var each = PARTY_EACH.matcher(clause);
      while (each.find()) {
        // '적의 공격 속도와 이동 속도가 각각 n%'처럼 다른 대상의 묶음은 자기 속도가 아니다.
        if (otherTarget(clause, each.start())) {
          eachSpans.add(new int[] {each.start(), each.end()});
          continue;
        }
        var direction = each.group(3);
        var a = signed(each.group(1), direction);
        var m = each.group(2) == null ? a : signed(each.group(2), direction);
        found.add(new Source(Kind.ASSUMED, Category.ASSUMPTION, Axis.ATTACK_SPEED, "", a, clause));
        found.add(new Source(Kind.ASSUMED, Category.ASSUMPTION, Axis.MOVE_SPEED, "", m, clause));
        eachSpans.add(new int[] {each.start(), each.end()});
      }
      var both = BOTH_SPEED.matcher(clause);
      while (both.find()) {
        if (inside(eachSpans, both.start())) continue;
        if (otherTarget(clause, both.start())) {
          eachSpans.add(new int[] {both.start(), both.end()});
          continue;
        }
        var value = signed(both.group(1), both.group(2));
        found.add(
            new Source(Kind.ASSUMED, Category.ASSUMPTION, Axis.ATTACK_SPEED, "", value, clause));
        found.add(
            new Source(Kind.ASSUMED, Category.ASSUMPTION, Axis.MOVE_SPEED, "", value, clause));
        eachSpans.add(new int[] {both.start(), both.end()});
      }
      speed(ATTACK_SPEED, Axis.ATTACK_SPEED, Category.ASSUMPTION, "", clause, eachSpans, found);
      speed(MOVE_SPEED, Axis.MOVE_SPEED, Category.ASSUMPTION, "", clause, eachSpans, found);
      if (found.isEmpty()) {
        rest.append(sentence).append(' ');
        continue;
      }
      rest.append(sentence, 0, subject.start()).append(' ');
      for (var source : found)
        if (source.axis() == Axis.ATTACK_SPEED)
          attack = attack == null ? source.value() : attack.add(source.value());
        else move = move == null ? source.value() : move.add(source.value());
    }
    return new PartySpeeds(attack, move, rest.toString().strip());
  }

  /** 문구의 start 앞이 '…의 '(자신의 제외)로 끝나면 다른 대상 한정이다(speed()와 같은 규칙). */
  private static boolean otherTarget(String text, int start) {
    var before = text.substring(0, start).stripTrailing();
    return before.endsWith("의") && !before.endsWith("자신의");
  }

  /** 레벨 2 이상 스킬의 선택 트라이포드 공이속을 트라이포드 표로 판정한다. */
  private static void tripodSpeedSources(
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles,
      List<String> notes) {
    if (loadout.skills() == null) return;
    for (var skill : loadout.skills()) {
      if (skill == null || skill.level() == null || skill.level() < 2) continue;
      for (var tripod : skill.tripods()) {
        if (tripod == null || tripod.effect() == null) continue;
        // 자신 및 파티원 공이속(PM 총괄 11-09 규칙)은 이름 표보다 먼저 문구로 판정한다. 그 문장의 "자신 및 … 파티원의 " 뒤만 자기 속도로
        // 읽는다(partyTripodSpeeds). 같은 이름이라도 자기만 오르는 트라이포드(붕천퇴 바람의 축복)는 표를 따른다.
        String name = skill.name() + " - " + tripod.name();
        var speeds = new ArrayList<Source>();
        // 표 고치기 D: 문구 패턴이 있는 행(스킬 한정)은 그 패턴으로 자기 속도만 읽는다(대상의 감소 같은 다른 문장은 읽지 않음).
        var patterned = CritEffectTable.tripodSpeed(skill.name(), tripod.name());
        var read =
            patterned == null || patterned.pattern() == null
                ? null
                : namedSpeeds(patterned.pattern(), tripod.effect());
        var partySpeeds =
            read != null ? new PartySpeeds(null, null, null) : partyTripodSpeeds(tripod.effect());
        boolean party = partySpeeds.found();
        if (read != null) {
          if (read[0] != null)
            speeds.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    Axis.ATTACK_SPEED,
                    tripod.name(),
                    read[0],
                    tripod.effect()));
          if (read[1] != null)
            speeds.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    Axis.MOVE_SPEED,
                    tripod.name(),
                    read[1],
                    tripod.effect()));
        } else if (party) {
          if (partySpeeds.attack() != null)
            speeds.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    Axis.ATTACK_SPEED,
                    tripod.name(),
                    partySpeeds.attack(),
                    tripod.effect()));
          if (partySpeeds.move() != null)
            speeds.add(
                new Source(
                    Kind.ASSUMED,
                    Category.ASSUMPTION,
                    Axis.MOVE_SPEED,
                    tripod.name(),
                    partySpeeds.move(),
                    tripod.effect()));
          // 같은 트라이포드의 파티 절 밖 자기 공이속은 키가 겹쳐 따로 토글을 낼 수 없다. 실제 원문엔 없고, 생기면 안내만 남긴다.
          var other = new ArrayList<Source>();
          scan(Category.ASSUMPTION, tripod.name(), partySpeeds.rest(), other, false);
          if (other.stream()
              .anyMatch(s -> s.axis() == Axis.ATTACK_SPEED || s.axis() == Axis.MOVE_SPEED))
            notes.add(name + "(파티 절 밖 공이속 분류 중)");
        } else {
          var scanned = new ArrayList<Source>();
          scan(Category.ASSUMPTION, tripod.name(), tripod.effect(), scanned, false);
          scanned.stream()
              .filter(s -> s.axis() == Axis.ATTACK_SPEED || s.axis() == Axis.MOVE_SPEED)
              .forEach(speeds::add);
        }
        if (speeds.isEmpty()) continue;
        if (read == null && patterned != null && patterned.pattern() != null) {
          // 문구 패턴 행인데 문구가 달라 읽지 못하면 일반 해석으로 세지 않는다(대상 감소 등을 잘못 더하지 않게).
          notes.add(name + "(분류 중)");
          continue;
        }
        var rule =
            party
                ? CritEffectTable.partyTripodSpeed(tripod.name())
                : CritEffectTable.tripodSpeed(skill.name(), tripod.name());
        if (rule == null) {
          notes.add(name + "(분류 중)");
          continue;
        }
        switch (rule.decision()) {
          case EXCLUDE -> notes.add(name + "(" + rule.basis() + ")");
          case INCLUDE, CORE_STATE, SITUATIONAL -> {
            // 트라이포드는 공식 출처 분류가 없어 기본 포함도 기본 켬 토글(가정 출처)로 낸다.
            boolean core = rule.decision() != CritEffectTable.SpeedDecision.SITUATIONAL;
            boolean on = input.on(rule.key(), core);
            for (var s : speeds) {
              toggles.add(
                  new ToggleState(
                      rule.key(),
                      rule.label(),
                      s.axis(),
                      core,
                      on,
                      scale(s.value()),
                      tripod.effect()));
              if (on)
                sources.add(
                    new Source(
                        Kind.ASSUMED,
                        Category.ASSUMPTION,
                        s.axis(),
                        rule.label() + "(" + name + ")",
                        s.value(),
                        tripod.effect()));
            }
            if (!on) notes.add(name + "(" + rule.label() + ", 켜기 가능)");
          }
        }
      }
    }
  }

  static final String BERSERKER_FRENZY = "폭주 상태 가정(특화 증폭)";

  private static final Pattern FRENZY_AMPLIFY =
      Pattern.compile("폭주 효과가\\s*([0-9]+(?:\\.[0-9]+)?)%\\s*증폭");

  /**
   * 버서커 폭주(표 고치기 A·D, PM 총괄 11-16 D1): 기본 치명타 적중률 30과 공격·이동 속도 20(공식 공지)에 특화 툴팁의 '폭주 효과가 X% 증폭됩니다'를
   * 곱한다(공식 툴팁 값 기준). 관문: 직업 버서커, 특화 툴팁에 그 줄이 있음, 깨달음 '광기' 노드가 없음(광기 표본 확인 전까지 광기면 더하지 않음). 기본 켬 토글.
   */
  private static void berserkerFrenzy(
      CharacterProfile profile,
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles,
      List<String> limitations) {
    if (!"버서커".equals(profile.className())) return;
    BigDecimal amplify = null;
    String text = null;
    for (var stat : profile.stats()) {
      if (stat == null || !"특화".equals(stat.type())) continue;
      // 표시 문구는 특화 툴팁 전체가 아니라 폭주 증폭 줄만(계산 검증 #981 P3).
      for (var line : stat.tooltip()) {
        if (line == null) continue;
        var matcher = FRENZY_AMPLIFY.matcher(line);
        if (matcher.find()) {
          amplify = new BigDecimal(matcher.group(1));
          text = line.strip();
        }
      }
    }
    if (amplify == null) return;
    if (loadout.arkPassive() != null)
      for (var effect : loadout.arkPassive().effects())
        if (effect != null
            && effect.description() != null
            && nodeName(effect.description())
                .replaceFirst("\\s+Lv\\.\\d+$", "")
                .strip()
                .equals("광기")) {
          limitations.add("광기 버서커의 폭주 치명타 적중률은 확인 전이라 더하지 않았어요.");
          return;
        }
    var value =
        FRENZY_BASE_CRIT.multiply(
            BigDecimal.ONE.add(amplify.divide(BigDecimal.valueOf(100))),
            java.math.MathContext.DECIMAL64);
    boolean on = input.on(BERSERKER_FRENZY, true);
    toggles.add(
        new ToggleState(
            BERSERKER_FRENZY, BERSERKER_FRENZY, Axis.CRIT, true, on, scale(value), text));
    if (on)
      sources.add(
          new Source(
              Kind.ASSUMED, Category.ASSUMPTION, Axis.CRIT, BERSERKER_FRENZY, scale(value), text));
    // 표 고치기 D(D1): 폭주 공격·이동 속도 20에 같은 특화 증폭을 곱한다. 같은 토글.
    var speed =
        FRENZY_BASE_SPEED.multiply(
            BigDecimal.ONE.add(amplify.divide(BigDecimal.valueOf(100))),
            java.math.MathContext.DECIMAL64);
    for (var axis : List.of(Axis.ATTACK_SPEED, Axis.MOVE_SPEED)) {
      toggles.add(
          new ToggleState(BERSERKER_FRENZY, BERSERKER_FRENZY, axis, true, on, scale(speed), text));
      if (on)
        sources.add(
            new Source(
                Kind.ASSUMED, Category.ASSUMPTION, axis, BERSERKER_FRENZY, scale(speed), text));
    }
  }

  /** 버서커 폭주 기본 치명타 적중률(공식 공지 13116, 공식 툴팁 값 기준). */
  static final BigDecimal FRENZY_BASE_CRIT = new BigDecimal("30");

  /** 버서커 폭주 기본 공격·이동 속도(공식 공지 13116, 특화 증폭 전). */
  static final BigDecimal FRENZY_BASE_SPEED = new BigDecimal("20");

  /** 노드 문구에 없는 직업 버프(정답표 1절 "일치 포함"). 트라이포드 문구가 있으면 그 값을, 없으면 표 값을 쓴다. */
  private static void classBuffSources(
      CharacterProfile profile,
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles) {
    for (var buff : CritEffectTable.CLASS_BUFFS) {
      if (buff.className() != null && !buff.className().equals(profile.className())) continue;
      BigDecimal value = null;
      String text = buff.basis();
      if (buff.skill() == null && buff.tripod() == null) value = buff.value();
      if (buff.skill() != null && hasSkill(loadout, buff.skill())) value = buff.value();
      if (buff.tripod() != null && buff.tripod().equals("급소 노출")) {
        // 직업 코어(예: 데빌헌터 "샷건 오버로드" 14P)가 급소 노출을 거는 경우도 같은 시너지다(중복 적용 없음).
        var core = coreWeakPoint(loadout);
        if (core != null) {
          var matcher = CORE_WEAK_POINT.matcher(core.text());
          if (matcher.find()) {
            value = new BigDecimal(matcher.group(1));
            text = core.text();
          }
        }
      }
      if (buff.tripod() != null) {
        var tripod = selectedTripod(loadout, buff.tripod());
        if (tripod != null) {
          value = buff.value();
          if (tripod.effect() != null) {
            var matcher = RATE_VALUE.matcher(tripod.effect());
            var stacked = STACK_MAX_RATE.matcher(tripod.effect());
            if (matcher.find()) {
              value = signed(matcher.group(1), matcher.group(2));
              text = tripod.effect();
            } else if (stacked.find()) {
              // 중첩 문구('치명타 적중률이 3.0초간 3.0% 씩 최대 15.0% 까지')는 최대 값(코드 리뷰 #979 P2 재실행).
              value = new BigDecimal(stacked.group(1));
              text = tripod.effect();
            }
          }
        }
      }
      if (value == null) continue;
      boolean on = input.on(buff.label(), buff.defaultOn());
      if (on
          && buff.exclusiveWith() != null
          && toggles.stream().anyMatch(t -> t.on() && t.key().equals(buff.exclusiveWith()))) {
        // 같은 효과의 노드 토글을 켰으면 그쪽만 센다(겹쳐 두 번 더하지 않음).
        on = false;
        text = text + " (" + buff.exclusiveWith() + " 토글과 같은 효과라 그쪽만 셈)";
      }
      toggles.add(
          new ToggleState(
              buff.label(), buff.label(), Axis.CRIT, buff.defaultOn(), on, scale(value), text));
      if (on)
        sources.add(
            new Source(Kind.ASSUMED, Category.ASSUMPTION, Axis.CRIT, buff.label(), value, text));
      if ("급소 노출".equals(buff.tripod()))
        weakPointDuplicates(loadout, value, input, sources, toggles);
    }
  }

  static final String WEAK_POINT_DUPLICATE = "급소 노출 중복 적용 (가정)";

  /**
   * 급소 노출 트라이포드를 둘 이상 고르면 첫째만 기본으로 세고, 나머지는 중첩 여부가 확인되지 않아 '가정' 토글(기본 끔) 하나로 둔다. 켜면 나머지 수 × 값을
   * 더한다(PM 총괄 11-09).
   */
  private static void weakPointDuplicates(
      CharacterLoadout loadout,
      BigDecimal value,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles) {
    if (loadout.skills() == null) return;
    var names = new ArrayList<String>();
    String official = null;
    for (var skill : loadout.skills()) {
      if (skill == null || skill.level() == null || skill.level() < 2) continue;
      for (var tripod : skill.tripods())
        if (tripod != null && "급소 노출".equals(tripod.name())) {
          names.add(skill.name());
          if (official == null && tripod.effect() != null) official = tripod.effect();
        }
    }
    if (names.size() < 2) return;
    var extra = value.multiply(BigDecimal.valueOf(names.size() - 1L));
    var text =
        "급소 노출 트라이포드 "
            + names.size()
            + "개("
            + String.join(", ", names)
            + "). 같은 효과가 중첩되는지 확인되지 않아 첫째만 기본으로 세요."
            + (official == null ? "" : " 공식 문구: " + official);
    boolean on = input.on(WEAK_POINT_DUPLICATE, false);
    toggles.add(
        new ToggleState(
            WEAK_POINT_DUPLICATE, WEAK_POINT_DUPLICATE, Axis.CRIT, false, on, scale(extra), text));
    if (on)
      sources.add(
          new Source(
              Kind.ASSUMED, Category.ASSUMPTION, Axis.CRIT, WEAK_POINT_DUPLICATE, extra, text));
  }

  private static boolean hasSkill(CharacterLoadout loadout, String name) {
    if (loadout.skills() == null) return false;
    return loadout.skills().stream()
        .anyMatch(
            skill ->
                skill != null
                    && name.equals(skill.name())
                    && skill.level() != null
                    && skill.level() > 1);
  }

  private static CharacterLoadout.Tripod selectedTripod(CharacterLoadout loadout, String name) {
    if (loadout.skills() == null) return null;
    for (var skill : loadout.skills()) {
      if (skill == null || skill.level() == null || skill.level() < 2) continue;
      for (var tripod : skill.tripods())
        if (tripod != null && name.equals(tripod.name())) return tripod;
    }
    return null;
  }

  /** 표에 있는 직업 상태 노드면 가정 출처를 만든다. 아니면 null. */
  static Source classState(String name, String text) {
    if (name == null || text == null) return null;
    for (var rule : CLASS_STATE_ASSUMPTIONS) {
      if (!name.startsWith(rule.node())) continue;
      var matcher = rule.pattern().matcher(text);
      if (matcher.find())
        return new Source(
            Kind.ASSUMED,
            Category.ASSUMPTION,
            Axis.CRIT,
            rule.state() + " 가정(" + name + ")",
            new BigDecimal(matcher.group(1)),
            text);
    }
    return null;
  }

  /** 일치 위치가 속한 문장(마침표로 나눔)에서 앞쪽에 조건 상태 말이 있는지. */
  static boolean conditionalState(String text, int matchStart) {
    int sentence = text.lastIndexOf('.', matchStart - 1);
    // 소수점(51.0)은 문장 끝이 아니다.
    while (sentence > 0
        && sentence + 1 < text.length()
        && Character.isDigit(text.charAt(sentence - 1))
        && Character.isDigit(text.charAt(sentence + 1)))
      sentence = text.lastIndexOf('.', sentence - 1);
    String before = text.substring(sentence + 1, matchStart);
    return CONDITIONAL_STATE.stream().anyMatch(before::contains);
  }

  private static void assumed(
      List<Source> sources, Axis axis, String name, BigDecimal value, String text) {
    if (value == null || value.signum() == 0) return;
    sources.add(new Source(Kind.ASSUMED, Category.ASSUMPTION, axis, name, value, text));
  }

  /** 문구에서 치명타 적중률과 공격/이동 속도 증가를 찾는다. '…의' 한정 효과는 건너뛴다. */
  static void scan(
      Category category, String name, String text, List<Source> sources, boolean allowStacked) {
    scan(category, name, text, sources, allowStacked, new ArrayList<>());
  }

  /** conditional에는 조건부라 합산하지 않은 치명타 피해를 "이름 값%"로 모은다. */
  static void scan(
      Category category,
      String name,
      String text,
      List<Source> sources,
      boolean allowStacked,
      List<String> conditional) {
    var stackedSpans = new ArrayList<int[]>();
    if (allowStacked) {
      Matcher stacked = STACKED_CRIT.matcher(text);
      while (stacked.find()) {
        var value = new BigDecimal(stacked.group(1)).multiply(new BigDecimal(stacked.group(2)));
        sources.add(new Source(Kind.OBSERVED, category, Axis.CRIT, name, value, text));
        stackedSpans.add(new int[] {stacked.start(), stacked.end()});
      }
    }
    Matcher crit = CRIT.matcher(text);
    while (crit.find()) {
      if (crit.group(1) != null || inside(stackedSpans, crit.start())) continue;
      sources.add(
          new Source(
              Kind.OBSERVED,
              category,
              Axis.CRIT,
              name,
              signed(crit.group(2), crit.group(3)),
              text));
    }
    Matcher damage = CRIT_DAMAGE.matcher(text);
    while (damage.find()) {
      if (damage.group(1) != null) continue;
      if (conditionalState(text, damage.start())) {
        conditional.add(
            name
                + " "
                + signed(damage.group(2), damage.group(3)).stripTrailingZeros().toPlainString()
                + "%");
        continue;
      }
      sources.add(
          new Source(
              Kind.OBSERVED,
              category,
              Axis.CRIT_DAMAGE,
              name,
              signed(damage.group(2), damage.group(3)),
              text));
    }
    Matcher both = BOTH_SPEED.matcher(text);
    var bothSpans = new ArrayList<int[]>();
    while (both.find()) {
      var value = signed(both.group(1), both.group(2));
      sources.add(new Source(Kind.OBSERVED, category, Axis.ATTACK_SPEED, name, value, text));
      sources.add(new Source(Kind.OBSERVED, category, Axis.MOVE_SPEED, name, value, text));
      bothSpans.add(new int[] {both.start(), both.end()});
    }
    speed(ATTACK_SPEED, Axis.ATTACK_SPEED, category, name, text, bothSpans, sources);
    speed(MOVE_SPEED, Axis.MOVE_SPEED, category, name, text, bothSpans, sources);
  }

  private static void speed(
      Pattern pattern,
      Axis axis,
      Category category,
      String name,
      String text,
      List<int[]> skip,
      List<Source> sources) {
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      // "…의 공격 속도"는 다른 대상 한정이지만 "자신의 이동속도"는 자기 속도다(아르데타인의 기술).
      boolean other =
          matcher.group(1) != null && !text.substring(0, matcher.start()).endsWith("자신");
      if (other || inside(skip, matcher.start())) continue;
      sources.add(
          new Source(
              Kind.OBSERVED,
              category,
              axis,
              name,
              signed(matcher.group(2), matcher.group(3)),
              text));
    }
  }

  private static BigDecimal signed(String number, String direction) {
    var value = new BigDecimal(number);
    return "감소".equals(direction) ? value.negate() : value;
  }

  private static boolean inside(List<int[]> spans, int index) {
    for (var span : spans) if (index >= span[0] && index < span[1]) return true;
    return false;
  }

  private static BluntThornRule bluntThorn(
      CharacterLoadout.PassiveEffect effect, List<String> limitations) {
    var text = effect.effect();
    var base = first(Pattern.compile("^진화형 피해가 " + NUMBER + "% 증가"), text);
    var cap = first(Pattern.compile("최대 " + NUMBER + "% ?로 제한"), text);
    var ratio = first(Pattern.compile("확률의 " + NUMBER + "%가 진화형 피해로 전환"), text);
    var max = first(Pattern.compile("최대 " + NUMBER + "%까지"), text);
    if (base == null || cap == null || ratio == null || max == null || ratio.signum() == 0) {
      limitations.add("장착한 뭉툭한 가시 문구를 해석하지 못해 Lv.2 기준값을 사용했어요.");
      return null;
    }
    return new BluntThornRule(level(effect.description()), base, cap, ratio, max);
  }

  private static SupersonicRule supersonic(
      CharacterLoadout.PassiveEffect effect, List<String> limitations) {
    var text = effect.effect();
    var r1 = first(Pattern.compile("이동 속도 증가량의 " + NUMBER + "%"), text);
    var bonus = first(Pattern.compile("추가로 " + NUMBER + "%"), text);
    var r2 = first(Pattern.compile("초과한 속도 증가량의 " + NUMBER + "%"), text);
    var max = first(Pattern.compile("최대 " + NUMBER + "%까지"), text);
    if (r1 == null
        || bonus == null
        || r2 == null
        || max == null
        || r1.signum() == 0
        || r2.signum() == 0) {
      limitations.add("장착한 음속 돌파 문구를 해석하지 못해 Lv.2 기준값을 사용했어요.");
      return null;
    }
    return new SupersonicRule(level(effect.description()), r1, bonus, r2, max);
  }

  /** 치명 스탯 → 치명타 적중률 %: floor(스탯 ÷ 0.2794) ÷ 100. */
  static BigDecimal critPercent(int stat) {
    return BigDecimal.valueOf((long) Math.floor(stat / CRIT_DIVISOR)).movePointLeft(2);
  }

  /** 신속 스탯 → 공격·이동 속도 %: floor(스탯 ÷ 0.5821) ÷ 100. */
  static BigDecimal speedPercent(int stat) {
    return BigDecimal.valueOf((long) Math.floor(stat / SPEED_DIVISOR)).movePointLeft(2);
  }

  /** 치명 펫(+160)의 %: 스탯에 더한 뒤 환산한 차(비교 기준 원본이 팔찌 치명을 스탯에 더해 한 번 버리는 것과 같음). 스탯을 모르면 160만 환산. */
  static BigDecimal petCrit(Integer critStat) {
    return critStat == null
        ? critPercent(CRIT_PET_STAT)
        : critPercent(critStat + CRIT_PET_STAT).subtract(critPercent(critStat));
  }

  /** 환산(버림)한 %가 percent 이상이 되는 가장 작은 스탯. percent ≤ 0이면 0. */
  static int statFor(BigDecimal percent, double divisor) {
    if (percent.signum() <= 0) return 0;
    long hundredths = percent.movePointRight(2).setScale(0, RoundingMode.CEILING).longValueExact();
    int stat = Math.max(0, (int) Math.floor(hundredths * divisor) - 1);
    while (Math.floor(stat / divisor) < hundredths) stat++;
    return stat;
  }

  /**
   * 필요 치명 스탯. 펫(+160)은 스탯으로 센다: 펫 %를 뺀 스탯 외 합계로 필요한 전체 스탯을 구한 뒤 160을 뺀다(원본처럼 스탯에 더해 한 번 버림 — 지금
   * 스탯에서 잰 펫 %를 쓰면 필요 스탯에서 버림 경계가 달라 1 차이 날 수 있다).
   */
  static CritTarget target(
      String key,
      BigDecimal targetRate,
      BigDecimal total,
      BigDecimal nonStat,
      Integer critStat,
      boolean pet) {
    boolean reached = total.compareTo(targetRate) >= 0;
    if (critStat == null) {
      int additional = statFor(targetRate.subtract(total), CRIT_DIVISOR);
      return new CritTarget(key, scale(targetRate), null, additional, reached);
    }
    int petStat = pet ? CRIT_PET_STAT : 0;
    var withoutPet = pet ? nonStat.subtract(petCrit(critStat)) : nonStat;
    int required = Math.max(0, statFor(targetRate.subtract(withoutPet), CRIT_DIVISOR) - petStat);
    return new CritTarget(
        key, scale(targetRate), required, reached ? 0 : Math.max(0, required - critStat), reached);
  }

  private record AxisSum(BigDecimal observed, BigDecimal assumed, BigDecimal total) {}

  private record StatSpeed(BigDecimal attack, BigDecimal move) {}

  private static AxisSum axis(List<Source> sources, Axis axis) {
    var observed = sum(sources, Kind.OBSERVED, axis);
    var assumed = sum(sources, Kind.ASSUMED, axis);
    return new AxisSum(observed, assumed, observed.add(assumed));
  }

  private static SpeedAxis scaled(AxisSum sum, BigDecimal skillLimited) {
    return new SpeedAxis(
        scale(sum.observed()),
        scale(sum.assumed()),
        scale(sum.total()),
        scale(sum.total().min(SPEED_CAP)),
        skillLimited);
  }

  /** 켠 스킬 한정 토글의 axis 합. 켠 것이 없으면 null(웹은 그 축의 '스킬 한정 효과 포함' 줄을 그리지 않는다). */
  private static BigDecimal skillLimited(List<ToggleState> toggles, Axis axis) {
    var values =
        toggles.stream()
            .filter(t -> t.skillLimited() && t.on() && t.axis() == axis)
            .map(ToggleState::value)
            .toList();
    return values.isEmpty()
        ? null
        : scale(values.stream().reduce(BigDecimal.ZERO, BigDecimal::add));
  }

  record MainSkill(BigDecimal rate, Integer count) {}

  /** 스킬별 값에 이미 들어 있는 가정(백어택 +10, 트라이포드 치명타)은 주력 스킬 치명타 적중률에 다시 더하지 않는다. */
  private static final java.util.Set<String> IN_SKILL_TOTAL = java.util.Set.of("백어택", "트라이포드 치명타");

  /**
   * 주력 스킬 치명타 적중률(#5, 계산 검증 11-09): 가장 많은 스킬이 같은 skills[].total(같은 수면 낮은 값) + skills[].total에 없는 켠
   * 가정(직업 상태 가정이 아닌 가정 출처: 시너지·펫·서포터·기타·자기 시너지 토글). 같은 수면 낮은 값을 고른다(필요 치명 스탯이 커지는 안전한 쪽). 스킬 한정 치명타
   * 적중률 토글은 그 빌드의 주력 스킬에 붙는다고 표(CritEffectTable.MAIN_SKILL_LIMITED)에 적은 것만 더한다. 값을 아는 스킬이 없으면 null.
   *
   * <p>그 빌드의 주력 스킬이 전투 스킬 목록 밖이면(CritEffectTable.MAIN_SKILL_OUTSIDE_LIST, 예: 포격 스킬은
   * 아이덴티티·Lv.1·트라이포드 없음) 목록 스킬의 값을 쓰지 않고 시트 쪽 값을 낸다: 관측 + 켠 가정(백어택·트라이포드 가정 제외, 주력이 아닌 스킬 한정 토글
   * 제외). 토글을 꺼도 그 빌드의 주력은 같아 시트 쪽 값(그 토글만 빠짐)이고, 같은 값을 쓰는 목록 스킬 수는 null이다(백엔드 2 검토 P1, 계산 검증 원문 확인
   * 11-09).
   */
  static MainSkill mainSkill(
      List<SkillCrit> skills, List<Source> sources, List<ToggleState> toggles) {
    var notMain =
        toggles.stream()
            .filter(
                t ->
                    t.skillLimited()
                        && t.on()
                        && t.axis() == Axis.CRIT
                        && !CritEffectTable.MAIN_SKILL_LIMITED.contains(t.key()))
            .map(ToggleState::value)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    if (toggles.stream().anyMatch(t -> CritEffectTable.MAIN_SKILL_OUTSIDE_LIST.contains(t.key()))) {
      var sheet =
          sources.stream()
              .filter(
                  source ->
                      source.axis() == Axis.CRIT
                          && !(source.kind() == Kind.ASSUMED
                              && IN_SKILL_TOTAL.contains(source.name())))
              .map(Source::value)
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      return new MainSkill(scale(sheet.subtract(notMain)), null);
    }
    // 분류 한정 노드 토글은 아래 extra(켠 가정)로 주력에 한 번 더하므로, 스킬별 값에서 빼고 가장 많은 값을 고른다(두 번 세지 않음).
    var categoryToggleLabels =
        toggles.stream()
            .filter(t -> CritEffectTable.CATEGORY_LIMITED_TOGGLES.containsKey(t.key()))
            .map(ToggleState::label)
            .collect(java.util.stream.Collectors.toSet());
    var counts = new java.util.TreeMap<BigDecimal, Integer>();
    for (var skill : skills)
      if (skill.total() != null) {
        var categoryPart =
            skill.nodes() == null
                ? BigDecimal.ZERO
                : skill.nodes().stream()
                    .filter(node -> categoryToggleLabels.contains(node.name()))
                    .map(SkillTripod::value)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        counts.merge(skill.total().subtract(categoryPart), 1, Integer::sum);
      }
    if (counts.isEmpty()) return null;
    BigDecimal mode = null;
    int best = 0;
    for (var entry : counts.entrySet())
      if (entry.getValue() > best) {
        mode = entry.getKey();
        best = entry.getValue();
      }
    var extra =
        sources.stream()
            .filter(
                source ->
                    source.kind() == Kind.ASSUMED
                        && source.axis() == Axis.CRIT
                        && !source.classState()
                        && !IN_SKILL_TOTAL.contains(source.name()))
            .map(Source::value)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    return new MainSkill(scale(mode.add(extra).subtract(notMain)), best);
  }

  /** 공식 원문 줄이 없는 직업 자기 공이속 가정(#5). 장착한 깨달음 노드가 표에 있으면 공격·이동 속도 토글(기본 켬)을 넣는다. */
  private static void assumedSpeedSynergies(
      CharacterLoadout loadout,
      Assumptions input,
      List<Source> sources,
      List<ToggleState> toggles) {
    if (loadout.arkPassive() == null) return;
    for (var effect : loadout.arkPassive().effects()) {
      if (effect == null) continue;
      var row = CritEffectTable.assumedSpeedSynergy(nodeName(effect.description()));
      if (row == null) continue;
      boolean on = input.on(row.node(), true);
      for (var entry :
          List.of(
              java.util.Map.entry(Axis.ATTACK_SPEED, row.attack()),
              java.util.Map.entry(Axis.MOVE_SPEED, row.move()))) {
        toggles.add(
            new ToggleState(
                row.node(),
                row.label(),
                entry.getKey(),
                true,
                on,
                scale(entry.getValue()),
                row.basis()));
        if (on)
          sources.add(
              new Source(
                  Kind.ASSUMED,
                  Category.ASSUMPTION,
                  entry.getKey(),
                  row.label(),
                  entry.getValue(),
                  row.basis()));
      }
      return;
    }
  }

  private static StatSpeed statSpeed(List<Source> sources) {
    BigDecimal attack = BigDecimal.ZERO;
    BigDecimal move = BigDecimal.ZERO;
    for (var source : sources) {
      if (source.category() != Category.STAT) continue;
      if (source.axis() == Axis.ATTACK_SPEED) attack = attack.add(source.value());
      if (source.axis() == Axis.MOVE_SPEED) move = move.add(source.value());
    }
    return new StatSpeed(attack, move);
  }

  private static BigDecimal sum(List<Source> sources, Kind kind, Axis axis) {
    return sources.stream()
        .filter(source -> source.kind() == kind && source.axis() == axis)
        .map(Source::value)
        .reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static boolean hasStatSource(List<Source> sources, Axis axis) {
    return sources.stream()
        .anyMatch(source -> source.category() == Category.STAT && source.axis() == axis);
  }

  private static Integer statValue(CharacterProfile profile, String type) {
    for (var stat : profile.stats()) {
      if (stat == null || !type.equals(stat.type()) || stat.value() == null) continue;
      try {
        return Integer.parseInt(stat.value().replace(",", "").strip());
      } catch (NumberFormatException exception) {
        return null;
      }
    }
    return null;
  }

  private static String nodeName(String description) {
    if (description == null) return null;
    return description.replaceFirst("^\\S+ \\d티어 ", "");
  }

  private static Integer level(String description) {
    if (description == null) return null;
    var matcher = LEVEL.matcher(description);
    return matcher.find() ? Integer.parseInt(matcher.group(1)) : null;
  }

  private static BigDecimal first(Pattern pattern, String text) {
    if (text == null) return null;
    var matcher = pattern.matcher(text);
    return matcher.find() ? new BigDecimal(matcher.group(1)) : null;
  }

  private static BigDecimal scale(BigDecimal value) {
    return value.setScale(2, RoundingMode.HALF_UP);
  }

  private static BigDecimal dec(String value) {
    return new BigDecimal(value);
  }

  private static final BigDecimal HUNDRED = new BigDecimal("100");
  private static final BigDecimal TWO = new BigDecimal("2");
}
