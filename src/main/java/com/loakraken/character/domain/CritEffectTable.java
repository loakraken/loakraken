package com.loakraken.character.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 직업별 치명 효과 정답표(crit-speed-v4~, #189·#198). 계산 검증 정답표(2026-10-09, 비교 기준 2곳 55명·53명 대조)를 공식 노드 문구(같은
 * 날 표본 50명 armory)와 맞춰 고정한 표다.
 *
 * <ul>
 *   <li>아크 패시브 노드는 이름으로 판정한다. 문구 키워드로 추측하지 않는다.
 *   <li>INCLUDE: 기본 치적·치피에 넣는다. EXCLUDE: 넣지 않는다. SKILL: 공식 문구의 대상 스킬(이름·스킬 분류·백 어택)의 스킬별 치적·치피에만
 *       넣는다. TOGGLE: 켜고 끄는 효과(핵심 상태는 기본 켬, 상황 조건은 기본 끔). 갈림 항목은 PM 총괄 23:00·23:24 기준(다수결, 그다음 공식
 *       Tooltip 조건 문구)으로 이 넷 중 하나로 정했다.
 *   <li>표에 없는 노드의 치명 문구는 합산하지 않고 미분류로 남긴다(지표·테스트로 잡는다).
 *   <li>노드 문구에 없는 직업 버프(폭주 상태, 용맹의 포효 등)는 직업·스킬·트라이포드 기준 가정으로 더한다.
 * </ul>
 */
public final class CritEffectTable {
  private CritEffectTable() {}

  public enum Decision {
    INCLUDE,
    EXCLUDE,
    /** 공식 문구의 대상 스킬에만(SkillBonus 표). */
    SKILL,
    /** 기본에 넣지 않고 켜고 끄는 효과(PM 총괄 23:24). Toggle 표를 따른다. */
    TOGGLE
  }

  /** rate·damage는 그 노드의 치명타 적중률·치명타 피해 판정이다. 해당 효과가 없으면 null. */
  public record NodeRule(String node, Decision rate, Decision damage) {}

  private static final List<NodeRule> RULES =
      List.of(
          // 0. 공통(진화)
          new NodeRule("예리한 감각", Decision.INCLUDE, null),
          new NodeRule("혼신의 강타", Decision.INCLUDE, null),
          // 치명타 피해는 방향성 공격 스킬에만(스킬별, PM 총괄 12-01 판정 (2))
          new NodeRule("일격", Decision.INCLUDE, Decision.SKILL),
          new NodeRule("달인", Decision.INCLUDE, null),
          // 1. 직업 각인
          new NodeRule("격분", null, Decision.INCLUDE),
          new NodeRule("광기", Decision.INCLUDE, null),
          new NodeRule("분노 자극", null, Decision.INCLUDE),
          new NodeRule("피냄새", Decision.INCLUDE, null),
          new NodeRule("유령 무희", Decision.INCLUDE, null),
          new NodeRule("곡예사", null, Decision.SKILL),
          new NodeRule("그림자 맹수", Decision.SKILL, Decision.EXCLUDE),
          new NodeRule("영혼친화력", Decision.INCLUDE, null),
          new NodeRule("어둠의 장송곡", null, Decision.SKILL),
          new NodeRule("숙련된 힘", null, Decision.SKILL),
          new NodeRule("치명적인 베기", null, Decision.SKILL),
          // "마력 해방 중 치명타 적중률이 30.0% 증가한다." · "마력 해방 중 … 치명타 피해가 55.0% 증가한다." 비교 기준은 합계·주력기·스킬별 어디에도
          // 더하지 않는다(계산 검증 11-16) → 마력 해방 상태 토글, 기본 끔(PM 총괄 11-16 치적·공속 표 C).
          new NodeRule("점화의 불씨", Decision.TOGGLE, null),
          new NodeRule("발화", null, Decision.TOGGLE),
          new NodeRule("혼돈 강화", Decision.TOGGLE, null),
          new NodeRule("잠식 제어", Decision.INCLUDE, null),
          // 디스트로이어 해방 스킬 코어 3개 소모: 비교 기준은 합계에 넣는다(계산 검증 11-16 표 고치기 A) → 기본 켬 토글(스킬 한정 알림), 코어 3개
          // 가정.
          new NodeRule("날카로운 해머", Decision.TOGGLE, null),
          new NodeRule("분노의 망치", null, Decision.TOGGLE),
          new NodeRule("영역 강화", Decision.EXCLUDE, null),
          new NodeRule("중력 수련", Decision.EXCLUDE, null),
          new NodeRule("정교함", Decision.INCLUDE, null),
          new NodeRule("전술 훈련", Decision.INCLUDE, null),
          // "일반 스킬의 치명타 피해량이 6.0% 증가" — 비교 기준처럼 합계에(M40 R3, PM 총괄 11-22 13:37, 전술 훈련과 같게)
          new NodeRule("치명적인 체술", null, Decision.INCLUDE),
          new NodeRule("체술 강화", Decision.INCLUDE, null),
          new NodeRule("무상진결", Decision.INCLUDE, null),
          new NodeRule("운기행공", Decision.INCLUDE, null),
          new NodeRule("날카로운 기공", null, Decision.INCLUDE),
          new NodeRule("연가비기", Decision.TOGGLE, null),
          new NodeRule("절정 II", null, Decision.INCLUDE),
          // 공식 문구 "…치명타 적중률이 25.0% 증가한다."는 조건이 없어 기본 포함(정답표 6-1, 비교 기준 한 곳이 뺀 것은 틀림)
          new NodeRule("회귀", Decision.INCLUDE, null),
          new NodeRule("관통 필살", Decision.SKILL, null),
          new NodeRule("충격 폭발", Decision.SKILL, null),
          new NodeRule("암살자의 발자취", Decision.SKILL, null),
          new NodeRule("평화주의자", Decision.INCLUDE, null),
          // "… '퀵 드로우' 버프가 9초간 지속된다. 퀵 드로우 : 치명타 적중률이 1.0% 증가한다." 비교 기준 2곳 포함(계산 검증 10-10 01:55)
          new NodeRule("퀵 드로우", Decision.INCLUDE, null),
          new NodeRule("라이플 숙련", Decision.INCLUDE, null),
          new NodeRule("급소 전문가", null, Decision.EXCLUDE),
          new NodeRule("정밀 사격 훈련", Decision.INCLUDE, Decision.INCLUDE),
          // 블래스터 포격 빌드 자기 시너지(#5): 포격 스킬 한정이지만 그 빌드의 주력 스킬이라 스킬 한정 토글(기본 켬)로 합계에 넣는다
          new NodeRule("포격 출력 강화", Decision.TOGGLE, null),
          new NodeRule("신속 포격", null, Decision.EXCLUDE),
          new NodeRule("코어 인챈트", Decision.INCLUDE, null),
          new NodeRule("페일 노트", null, Decision.INCLUDE),
          new NodeRule("마에스트로", Decision.INCLUDE, null),
          new NodeRule("격노의 악장", null, Decision.INCLUDE),
          new NodeRule("교감 강화", Decision.SKILL, null),
          // 비교 기준은 합계에 넣는다(표 고치기 A) → 기본 켬 토글(스킬 한정 알림).
          new NodeRule("고대의 힘", Decision.TOGGLE, null),
          new NodeRule("기민함", Decision.INCLUDE, Decision.INCLUDE),
          new NodeRule("단련", Decision.TOGGLE, Decision.TOGGLE),
          new NodeRule("피스메이커 - 샷건", Decision.TOGGLE, null),
          new NodeRule("가속 강화", Decision.INCLUDE, null),
          new NodeRule("분침 강화", Decision.INCLUDE, null),
          // 비교 기준은 합계에 넣는다(표 고치기 A) → 기본 켬 토글(둔갑 스킬 한정 알림).
          new NodeRule("깨어난 잠재력", Decision.TOGGLE, null),
          new NodeRule("환수의 정기", null, Decision.SKILL),
          new NodeRule("깨어나는 힘", Decision.INCLUDE, null),
          new NodeRule("완전 연소", Decision.INCLUDE, null),
          // "일반 스킬의 치명타 피해량이 4.0% 증가" — 비교 기준처럼 합계에(M40 R3)
          new NodeRule("할버드의 대가", null, Decision.INCLUDE),
          // 워로드 고독한 기사 빌드 자기 시너지(#5): "진격 태세 중 랜스 스킬의 치명타 피해량이 45.0% 증가한다." 스킬 한정 토글(기본 켬)
          new NodeRule("선봉장의 함성", null, Decision.TOGGLE),
          // #206: 저장한 공식 Tooltip(2026-11-29) 환수사 도약 2티어 "두둥실 여우곰의 공격 범위가 20.0% 증가하고, 치명타 피해가 205.0%
          // 증가한다." — 그 스킬에만.
          new NodeRule("결속 강화", null, Decision.SKILL),
          // #206: 저장한 공식 Tooltip(2026-11-29) 기상술사 도약 2티어 "여름 햇살이 일반 조작으로 변경되며, 피해량이 36.0% 증가하고, 여우비
          // 상태일 때 치명타 피해량이 75.0% 증가한다." — 여름 햇살에만, 여우비 상태 토글(상황 조건이라 기본 끔).
          new NodeRule("햇살의 포옹", null, Decision.SKILL));

  static final Map<String, NodeRule> NODES =
      RULES.stream().collect(Collectors.toUnmodifiableMap(NodeRule::node, Function.identity()));

  /** "광기 Lv.3" → 광기의 규칙. 없으면 null. */
  public static NodeRule node(String nodeName) {
    if (nodeName == null) return null;
    return NODES.get(nodeName.replaceFirst("\\s+Lv\\.\\d+$", "").strip());
  }

  /**
   * 스킬 한정 효과의 대상. SKILL은 스킬 이름, CATEGORY는 공식 스킬 Tooltip 제목의 분류("[해방 스킬]"), BACK_ATTACK은 공격 타입,
   * DIRECTIONAL은 '방향성 공격 스킬'(공식 공격 타입 백 어택·헤드 어택, PM 총괄 12-01 판정 (2)).
   */
  public enum Target {
    SKILL,
    CATEGORY,
    BACK_ATTACK,
    DIRECTIONAL
  }

  /**
   * 스킬 한정 노드(정답표 6-1, PM-백엔드 10-10 01:16). 값은 공식 문구 첫 값 × multiplier다. classState면 직업 핵심
   * 상태(혼돈·페르소나·환수 각성) 조건이라 직업 상태 가정(요청 classState)과 함께 켜고 끈다.
   */
  public record SkillBonus(
      String node,
      CritSpeedCalculation.Axis axis,
      Target target,
      String skill,
      int multiplier,
      boolean classState,
      String basis) {}

  public static final List<SkillBonus> SKILL_BONUSES =
      List.of(
          // "혼돈 상태일 때 … 백어택 적중 시 추가로 치명타 적중률이 20.0% 증가"
          new SkillBonus(
              "암살자의 발자취", CritSpeedCalculation.Axis.CRIT, Target.BACK_ATTACK, null, 1, true, null),
          // "적룡필살의 돌진 공격 거리가 … 치명타 적중률이 100.0% 증가"
          new SkillBonus(
              "관통 필살", CritSpeedCalculation.Axis.CRIT, Target.SKILL, "적룡필살", 1, false, null),
          // "성운멸쇄권 스킬 시전 시 치명타 적중률이 20.0% 증가"
          new SkillBonus(
              "충격 폭발", CritSpeedCalculation.Axis.CRIT, Target.SKILL, "성운멸쇄권", 1, false, null),
          // "피니쉬 스텝의 치명타 적중률이 30.0% 증가"
          new SkillBonus(
              "그림자 맹수", CritSpeedCalculation.Axis.CRIT, Target.SKILL, "피니쉬 스텝", 1, false, null),
          // "소환 스킬의 치명타 적중률이 2.8% 증가"
          new SkillBonus(
              "교감 강화", CritSpeedCalculation.Axis.CRIT, Target.CATEGORY, "소환 스킬", 1, false, null),
          // "환수 각성 상태에서 환수 스킬의 치명타 피해량이 60.0% 증가"
          new SkillBonus(
              "환수의 정기",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.CATEGORY,
              "환수 스킬",
              1,
              true,
              null),
          // 할버드의 대가·치명적인 체술('일반 스킬의 치명타 피해량')은 M40 R3부터 합계에 넣는다(노드 표 INCLUDE).
          // "페르소나 상태일 때 급습 스킬 적중 시 적에게 주는 치명타 피해량이 3.0% 증가"
          new SkillBonus(
              "곡예사",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.CATEGORY,
              "급습 스킬",
              1,
              true,
              null),
          // 스킬별 치명타 피해(PM 총괄 12-01, 계산 검증 범위 기록 M40 나머지). "방향성 공격 스킬의 치명타 피해가 32.0% 증가"(공식 범위만, 판정
          // (2))
          new SkillBonus(
              "일격",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.DIRECTIONAL,
              null,
              1,
              false,
              null),
          // "사신화 상태에서 사용 시 적에게 주는 치명타 피해량이 45.0% 증가" — 직업 상태(사신화) 가정과 함께
          new SkillBonus(
              "어둠의 장송곡",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.SKILL,
              "데스 피날레",
              1,
              true,
              null),
          // "플레임 블레이드의 피해량이 30.0% 증가하고, 치명타 피해가 90.0% 증가하며, …"
          new SkillBonus(
              "숙련된 힘",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.SKILL,
              "플레임 블레이드",
              1,
              false,
              null),
          // "난무 스킬 치명타 피해량이 8.0% 증가" — 공식 Tooltip 분류 '[난무 스킬]'(계산 검증 12-01 확인)
          new SkillBonus(
              "치명적인 베기",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.CATEGORY,
              "난무 스킬",
              1,
              false,
              null),
          // "두둥실 여우곰의 공격 범위가 20.0% 증가하고, 치명타 피해가 205.0% 증가한다."(#206)
          new SkillBonus(
              "결속 강화",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.SKILL,
              "두둥실 여우곰",
              1,
              false,
              null),
          // "… 여우비 상태일 때 치명타 피해량이 75.0% 증가한다."(#206) — SKILL_BONUS_TOGGLES의 여우비 토글을 켰을 때만.
          new SkillBonus(
              "햇살의 포옹",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              Target.SKILL,
              "여름 햇살",
              1,
              false,
              null));

  /**
   * 상황 조건이 붙은 스킬 한정 노드(#206): 노드 이름 → 토글 이름. 토글 key는 노드 이름이고 기본 끔이다(상황 조건, PM 총괄 23:24). 켜면 그 스킬의
   * 스킬별 값에만 더하고, 기본 치적·치피 합계에는 켜도 넣지 않는다.
   */
  public static final Map<String, String> SKILL_BONUS_TOGGLES = Map.of("햇살의 포옹", "여우비 상태 가정");

  /** 소속 스킬을 공식 자료로 가릴 수 없는 분류의 치명타 피해 노드(PM 총괄 12-01 판정 (5)): 노드 이름과 분류. */
  public record UnsourcedGroup(String node, String group) {}

  private static final List<UnsourcedGroup> UNSOURCED_GROUPS =
      List.of(
          // "포격 스킬의 치명타 피해량이 8.0% 증가한다." — 포격 스킬을 가리는 공식 분류 표시가 없다(계산 검증 12-01).
          new UnsourcedGroup("신속 포격", "포격 스킬"),
          // "핸드건 및 라이플 스킬의 치명타 피해가 4.5% 증가한다." — Tooltip에 스탠스만 있고 무기 구분이 없다.
          new UnsourcedGroup("급소 전문가", "핸드건 및 라이플 스킬"));

  /** "신속 포격 Lv.2" → 그 분류. 없으면 null. */
  public static UnsourcedGroup unsourcedGroup(String nodeName) {
    if (nodeName == null) return null;
    var base = nodeName.replaceFirst("\\s+Lv\\.\\d+$", "").strip();
    for (var group : UNSOURCED_GROUPS) if (group.node().equals(base)) return group;
    return null;
  }

  static SkillBonus skillBonus(String base, CritSpeedCalculation.Axis axis) {
    for (var bonus : SKILL_BONUSES)
      if (bonus.node().equals(base) && bonus.axis() == axis) return bonus;
    return null;
  }

  /**
   * 켜고 끄는 치명타 적중률 효과(PM 총괄 23:24, 정답표 6-4). coreState면 직업 핵심 상태(각성형 변신·직업 게이지)라 기본 켬, 아니면 상황 조건이라
   * 기본 끔이다. pattern이 null이면 첫 "치명타 적중률이 X%" 값을 쓴다. incremental이면 그 노드의 기본 값을 뺀 차이만 더한다(전술 훈련 방어 태세
   * 1.6 - 기본 0.8). exclusiveWith는 동시에 적용되지 않는 다른 토글 key다. 둘 다 켜면 exclusiveWith 쪽만 적용한다.
   */
  public record Toggle(
      String node,
      String key,
      CritSpeedCalculation.Axis axis,
      String label,
      boolean coreState,
      Pattern pattern,
      boolean incremental,
      String exclusiveWith,
      boolean skillLimited,
      int multiplier) {
    /** multiplier = 문구 값에 곱하는 수(디스트로이어 코어 3개 소모 가정 등). */
    Toggle(
        String node,
        String key,
        CritSpeedCalculation.Axis axis,
        String label,
        boolean coreState,
        Pattern pattern,
        boolean incremental,
        String exclusiveWith,
        boolean skillLimited) {
      this(node, key, axis, label, coreState, pattern, incremental, exclusiveWith, skillLimited, 1);
    }

    Toggle(String node, String label, boolean coreState, Pattern pattern, boolean incremental) {
      this(
          node,
          node,
          CritSpeedCalculation.Axis.CRIT,
          label,
          coreState,
          pattern,
          incremental,
          null,
          false);
    }

    Toggle(
        String node,
        String key,
        CritSpeedCalculation.Axis axis,
        String label,
        boolean coreState,
        Pattern pattern,
        boolean incremental,
        String exclusiveWith) {
      this(node, key, axis, label, coreState, pattern, incremental, exclusiveWith, false);
    }
  }

  public static final List<Toggle> TOGGLES =
      List.of(
          // "악마화 중 치명타 적중률이 30.0% 증가한다."
          new Toggle("혼돈 강화", "악마화 상태 가정", true, null, false),
          // "연가비기 사용 시 연가공법을 발동시켜 16.0초 동안 치명타 적중률이 20.0% 증가"
          new Toggle("연가비기", "연가공법 16초 유지 가정", false, null, false),
          // "우산 스킬 사용 후 치명타 적중률이 8.0초간 2.0% 증가 … 두 효과는 동시에 적용되지 않는다"
          new Toggle(
              "단련",
              "우산 스킬 사용 후 8초 가정",
              false,
              Pattern.compile("치명타 적중률이\\s*[0-9.]+초간\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false),
          // "기상 스킬 사용 후 치명타 피해량이 8.0초간 8.0% 증가한다. 단, 두 효과는 동시에 적용되지 않는다."
          new Toggle(
              "단련",
              "단련 치명타 피해",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              "기상 스킬 사용 후 8초 가정",
              false,
              Pattern.compile("치명타 피해량이\\s*[0-9.]+초간\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              // "단, 두 효과는 동시에 적용되지 않는다." → 치명타 적중률 쪽("단련")을 켜면 이 토글은 꺼진다
              "단련"),
          // "마력 해방 중 치명타 적중률이 30.0% 증가한다." 기본 끔(비교 기준은 보이는 수치에 더하지 않음, 계산 검증 11-16).
          new Toggle(
              "점화의 불씨",
              "마력 해방 상태 가정",
              false,
              Pattern.compile("마력 해방 중 치명타 적중률이\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false),
          // "마력 해방 중 무력화 피해량이 20.0% 증가하고, 치명타 피해가 55.0% 증가한다." 기본 끔(점화의 불씨와 같은 상태).
          new Toggle(
              "발화",
              "발화 치명타 피해",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              "마력 해방 상태 가정(치명타 피해)",
              false,
              Pattern.compile("치명타 피해가\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              null),
          // "샷건 스탠스로 변경 시 치명타 적중률이 10.0% … 9초동안"
          new Toggle("피스메이커 - 샷건", "샷건 스탠스 변경 후 9초 가정", false, null, false),
          // "일반 스킬의 치명타 적중률이 0.8% 증가하며, 방어 태세 중에는 1.6% 증가한다."
          new Toggle(
              "전술 훈련",
              "방어 태세 가정",
              false,
              Pattern.compile("방어 태세 중에는\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              true),
          // 표 고치기 A(PM 총괄 11-16, 계산 검증 출처 표): 비교 기준이 합계에 넣는 노드. 기본 켬, 스킬 한정으로 알린다.
          // "해방 스킬 사용 중 소모한 코어 당 치명타 적중률이 6.0% 증가한다." 코어 최대 3개(직업 가이드) 가정.
          new Toggle(
              "날카로운 해머",
              "날카로운 해머",
              CritSpeedCalculation.Axis.CRIT,
              "해방 스킬 코어 3개 소모 가정",
              true,
              Pattern.compile("코어 당 치명타 적중률이\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              null,
              true,
              3),
          // "해방 스킬 사용 시 소모한 코어 당 치명타 피해가 17.0% 증가한다."
          new Toggle(
              "분노의 망치",
              "분노의 망치",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              "해방 스킬 코어 3개 소모 가정(치명타 피해)",
              true,
              Pattern.compile("코어 당 치명타 피해(?:량)?(?:이|가)?\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              null,
              true,
              3),
          // "일반 및 고대의 정령 스킬의 치명타 적중률이 16.0% 증가한다."
          new Toggle(
              "고대의 힘",
              "고대의 힘",
              CritSpeedCalculation.Axis.CRIT,
              "고대의 힘(일반·고대의 정령 스킬)",
              true,
              null,
              false,
              null,
              true),
          // "둔갑 스킬 치명타 적중률이 30.0% 증가한다."
          new Toggle(
              "깨어난 잠재력",
              "깨어난 잠재력",
              CritSpeedCalculation.Axis.CRIT,
              "깨어난 잠재력(둔갑 스킬)",
              true,
              null,
              false,
              null,
              true),
          // 직업 자기 시너지 중 스킬 한정(#5, 계산 검증 최종 합본 11-09). 합계에 넣고 skillLimited로 알린다(PM 총괄).
          // 포격 스킬은 전투 스킬 목록에 없어(아이덴티티) 스킬별 치명타 적중률에는 없고, 주력 스킬 치명타 적중률에만 더한다.
          new Toggle(
              "포격 출력 강화",
              "포격 출력 강화",
              CritSpeedCalculation.Axis.CRIT,
              "포격 출력 강화(포격 스킬)",
              true,
              Pattern.compile("포격 스킬의.*?치명타 적중률이\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              null,
              true),
          new Toggle(
              "선봉장의 함성",
              "선봉장의 함성",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              "선봉장의 함성(진격 태세 랜스 스킬)",
              true,
              Pattern.compile("랜스 스킬의 치명타 피해량이\\s*([0-9]+(?:\\.[0-9]+)?)%"),
              false,
              null,
              true));

  static List<Toggle> toggles(String base) {
    return TOGGLES.stream().filter(toggle -> toggle.node().equals(base)).toList();
  }

  /**
   * 노드 문구에 없는 직업 버프. 직업·장착 스킬·선택 트라이포드로 판정한다. 값은 정답표(비교 기준 2곳 일치) 값이고 문구가 있으면 문구 값을 쓴다. defaultOn:
   * 아이덴티티·각성 상태(폭주)는 기본 켬, 스킬·트라이포드 버프 가정은 기본 끔(중복 기능은 전투력 시뮬레이터 비교 기준, 근거는 내부 검증 기록).
   */
  public record ClassBuff(
      String label,
      String className,
      String skill,
      String tripod,
      BigDecimal value,
      String basis,
      boolean defaultOn,
      String exclusiveWith) {
    /** exclusiveWith = 같은 효과라 동시에 세지 않는 노드 토글 key(그 토글을 켜면 이 가정은 끈다). */
    public ClassBuff(
        String label,
        String className,
        String skill,
        String tripod,
        BigDecimal value,
        String basis,
        boolean defaultOn) {
      this(label, className, skill, tripod, value, basis, defaultOn, null);
    }
  }

  public static final List<ClassBuff> CLASS_BUFFS =
      List.of(
          new ClassBuff(
              "폭주 상태 가정",
              "슬레이어",
              null,
              null,
              new BigDecimal("30"),
              "슬레이어 폭주 상태 치명타 적중률(아이덴티티 상태, 기본 켬)",
              true),
          new ClassBuff(
              "용맹의 포효 버프 유지 가정",
              "배틀마스터",
              "용맹의 포효",
              null,
              new BigDecimal("20"),
              "용맹의 포효 8초 버프(스킬 버프 가정, 기본 켬)",
              true),
          new ClassBuff(
              "번개의 속삭임 버프 유지 가정",
              "스트라이커",
              "번개의 속삭임",
              null,
              new BigDecimal("10"),
              "번개의 속삭임 12초 버프(스킬·트라이포드 버프 가정, 기본 끔)",
              false),
          new ClassBuff(
              "급소 노출 시너지(자신)",
              null,
              null,
              "급소 노출",
              new BigDecimal("10"),
              "자기 스킬 트라이포드 '급소 노출' 치명타 적중률 시너지(직업 자기 시너지, 기본 켬)",
              true),
          new ClassBuff(
              "나를 위한 연주 버프 상시 유지 가정",
              "바드",
              null,
              "나를 위한 연주",
              new BigDecimal("20"),
              "천상의 연주 트라이포드 '나를 위한 연주'(스킬·트라이포드 버프 가정, 기본 끔)",
              false),
          new ClassBuff(
              "빛의 성장 버프 상시 유지 가정",
              "서머너",
              null,
              "빛의 성장",
              new BigDecimal("11.8"),
              "슈르디 트라이포드 '빛의 성장'(트라이포드 버프 가정, 기본 켬)",
              true),
          // 표 고치기 A(계산 검증 출처 표 11-16): 비교 기준이 합계에 넣는 스킬·트라이포드 자기 버프, 기본 켬.
          // 창술사 청룡진 "스킬 시전 시 연가공법을 발동시켜 6초 동안 치명타 적중률이 20.0% 증가한다."
          new ClassBuff(
              "청룡진 연가공법 유지 가정",
              "창술사",
              "청룡진",
              null,
              new BigDecimal("20"),
              "청룡진 연가공법 6초(스킬 버프 가정, 기본 켬)",
              true,
              // 연가비기 토글(연가공법 16초)과 같은 연가공법 +20이라 함께 세지 않는다(코드 리뷰 #979 P2).
              "연가비기"),
          // 아르카나 스트림 오브 엣지 '다크니스 엣지' "적중 시 마다 … 치명타 적중률이 3.0초간 5.5% 씩 최대 27.6% 까지 증가한다."(2026-11-15
          // 공식 원문, 최대 레벨). 값은 트라이포드 문구의 '최대 X%'를 읽고 고정값을 두지 않는다(레벨마다 다름, 코드 리뷰 #979 P2 재실행).
          new ClassBuff(
              "다크니스 엣지 최대 중첩 가정",
              "아르카나",
              null,
              "다크니스 엣지",
              null,
              "스트림 오브 엣지 트라이포드 '다크니스 엣지' 최대 중첩(트라이포드 버프 가정, 기본 켬)",
              true),
          // 소울이터 아스타로스 '데런의 족쇄' "치명타 적중률이 20.0% 증가하고 적에게 주는 피해가 100.0% 증가한다."
          new ClassBuff(
              "데런의 족쇄 버프 가정",
              "소울이터",
              null,
              "데런의 족쇄",
              new BigDecimal("20"),
              "아스타로스 트라이포드 '데런의 족쇄'(트라이포드 버프 가정, 기본 켬)",
              true));

  /** 공용 아크 그리드 코어. 비교 기준 2곳이 기본에 넣는다. 직업 코어의 치명 효과는 비교 기준으로 넣지 않는다. */
  public static final Map<String, CritSpeedCalculation.Axis> COMMON_CORES =
      Map.of(
          "부수는 일격", CritSpeedCalculation.Axis.CRIT,
          "재빠른 공격", CritSpeedCalculation.Axis.CRIT_DAMAGE);

  static final Pattern ANY_CRIT = Pattern.compile("치명타 (?:적중률|피해)");

  /**
   * 직업 아크 그리드 코어(질서의 해·달·별) 판정(계산 검증 10-10 01:55, PM-백엔드 01:46). INCLUDE는 달성 구간의 "치명타 적중률·피해량이 X%
   * 증가한다." 문장을 기본에 더하고, WEAK_POINT는 급소 노출(치적 시너지)로, SITUATIONAL은 기본 끔 토글로 둔다. 표에 없는 직업 코어의 치명 문구는
   * "분류 중"으로 남긴다.
   */
  public enum CoreDecision {
    INCLUDE,
    WEAK_POINT,
    SITUATIONAL,
    /** 스킬 이름이 붙은 치명타 피해 문구만 그 스킬에 더한다(기본·합계에는 아무것도 더하지 않음, 스킬별 치명타 피해 PM 총괄 12-01). */
    SKILL_ONLY,
    /** 공식 문구에 치명 효과가 없는 코어(#206). 아무것도 더하지 않는다. 달성 구간에 치명 문구가 다시 생기면 표에 없는 코어처럼 "분류 중"으로 남긴다. */
    NO_CRIT
  }

  public record ClassCore(String core, CoreDecision decision, String label) {}

  public static final List<ClassCore> CLASS_CORES =
      List.of(
          // 스트라이커 질서의 별 "초극뇌연격" 18~20P "치명타 피해량이 0.52% 증가한다." — 비교 기준 2곳 포함(환업 +1.56)
          new ClassCore("초극뇌연격", CoreDecision.INCLUDE, null),
          // 데빌헌터 질서의 해 "샷건 오버로드" 14P "… 급소 노출 효과가 적용되어 … 치명타 저항률이 5.0초 동안 10.0% 감소" — 비교 기준 2곳 시너지
          // 10
          new ClassCore("샷건 오버로드", CoreDecision.WEAK_POINT, null),
          // 워로드 질서의 해 "천둥" 17P "'운명: 천둥'을 소모하면 20.0초 간 … 자신의 치명타 적중률이 6.0% 증가" — 상황 조건(PM 23:24)
          new ClassCore("천둥", CoreDecision.SITUATIONAL, "운명: 천둥의 가호 20초 가정"),
          // M40 R1(계산 검증 11-22 13:36, PM 총괄 13:37 — 비교 기준과 같게). 11-15 표본 공식 원문:
          // 소서리스 질서의 해 "불완전 연소" 14P "'운명: 불완전 연소' : 치명타 적중률이 10.0% 증가하고, 종말의 날, …의 피해량이 125.0%
          // 증가한다."
          new ClassCore("불완전 연소", CoreDecision.INCLUDE, null),
          // 배틀마스터 질서의 달 "초순환" 10P "일반 스킬의 치명타 피해량이 3.0% 증가한다."
          new ClassCore("초순환", CoreDecision.INCLUDE, null),
          // 배틀마스터 질서의 별 "파천격" 18~20P "일반 스킬의 치명타 피해량이 0.5% 증가한다." (14P 섬열란아는 스킬 한정이라 더하지 않음)
          new ClassCore("파천격", CoreDecision.INCLUDE, null),
          // 인파이터 질서의 해 "충격파" 18~20P "충격 스킬의 치명타 피해량이 0.4% 증가한다." (17P '운명: 연파' 연환파신권 +100은 기본이 아니라
          // 그 스킬에만 조건을 붙여 더함, PM 총괄 11-30 G4)
          new ClassCore("충격파", CoreDecision.INCLUDE, null),
          // 스킬 이름이 붙은 치명타 피해만(스킬별, 계산 검증 12-01 범위 기록·Q1): 워로드 "광역 낙뢰" 10P 가디언의 낙뢰 +10, 기공사 "불영세"
          // 17P
          // 무상신권 +20, 슬레이어 "회오리" '운명: 회오리' 허리케인 소드 +60(17P에서 다시 나와도 한 번).
          new ClassCore("광역 낙뢰", CoreDecision.SKILL_ONLY, null),
          new ClassCore("불영세", CoreDecision.SKILL_ONLY, null),
          new ClassCore("회오리", CoreDecision.SKILL_ONLY, null),
          // #206: 저장한 공식 Tooltip(2026-11-29) 스트라이커 질서의 별 "섬호뇌격" 14P "오의 : 뇌호격의 시전속도가 20.0% 증가하고,
          // 치명타
          // 피해량이 8.0% 증가한다." — 스킬 이름에 ':'가 있어 CORE_SKILL_TARGETS로 스킬을 정한다.
          new ClassCore("섬호뇌격", CoreDecision.SKILL_ONLY, null),
          // #206: 저장한 공식 Tooltip(2026-11-29) 창술사 질서의 해 "연가 창식" 10~20P에는 치명 문구가 없다(피해량·집중 스킬·난무 스킬
          // 피해만).
          new ClassCore("연가 창식", CoreDecision.NO_CRIT, null),
          // #206: 공식 공지 13472(2026-06-24 업데이트 내역) 기공사 질서의 별 "축기탄공" 14P "기공장 스킬의 치명타 피해량이 20.0%
          // 증가한다." 기공장은 스킬 하나의 이름이다(공식 스킬 분류는 기공 스킬·무공 스킬). 13496(07-22)은 10P만 바꿨다(치명 문구 없음).
          new ClassCore("축기탄공", CoreDecision.SKILL_ONLY, null),
          // #206: 공식 공지 13472 리퍼 질서의 별 "암살자의 그림자" 10P "페르소나 상태에서 피니쉬 스텝의 치명타 적중률이 10.0% 감소하는 대신
          // 피해량이 10.0% 증가한다." 그 스킬에만, 직업 상태(페르소나) 가정과 함께. 13496(07-22)은 14P만 바꿨다(치명 문구 없음).
          new ClassCore("암살자의 그림자", CoreDecision.SKILL_ONLY, null));

  /**
   * 대상 스킬을 표에서 정한 SKILL_ONLY 코어의 대상(#206). skill은 공식 스킬 이름 그대로, axis는 읽을 값(치명타 적중률·치명타 피해),
   * classState면 직업 핵심 상태(혼돈·페르소나·환수 각성) 조건이라 직업 상태 가정(요청 classState)이 켜져 있을 때만 더한다.
   */
  public record CoreTarget(String skill, CritSpeedCalculation.Axis axis, boolean classState) {}

  /**
   * 스킬 이름을 문구에서 가려 읽을 수 없는 SKILL_ONLY 코어(#206): 코어 이름 → 대상. 달성 구간 문구 가운데 그 스킬 이름과 그 값(감소면 음수)이 함께
   * 있는 문장만 그 스킬에 더한다.
   */
  public static final Map<String, CoreTarget> CORE_SKILL_TARGETS =
      Map.of(
          "섬호뇌격", new CoreTarget("오의 : 뇌호격", CritSpeedCalculation.Axis.CRIT_DAMAGE, false),
          "축기탄공", new CoreTarget("기공장", CritSpeedCalculation.Axis.CRIT_DAMAGE, false),
          "암살자의 그림자", new CoreTarget("피니쉬 스텝", CritSpeedCalculation.Axis.CRIT, true));

  static ClassCore classCore(String slotName) {
    if (slotName == null) return null;
    for (var core : CLASS_CORES) if (slotName.endsWith(" : " + core.core())) return core;
    return null;
  }

  /**
   * 팔찌의 상황 조건 효과(적중 시 8초, 기본 끔 토글, PM-백엔드 01:46 (가)). 대상의 치명타 저항 감소는 치명타 적중률, 치명타 피해 저항 감소는 치명타 피해로
   * 본다.
   */
  public record BraceletToggle(
      String key, CritSpeedCalculation.Axis axis, String label, Pattern pattern) {}

  public static final List<BraceletToggle> BRACELET_TOGGLES =
      List.of(
          new BraceletToggle(
              "팔찌 치명타 저항 감소",
              CritSpeedCalculation.Axis.CRIT,
              "팔찌 치명타 저항 감소 8초 가정",
              Pattern.compile("공격 적중 시 8초 동안 대상의 치명타 저항을\\s*([0-9]+(?:\\.[0-9]+)?)% 감소")),
          new BraceletToggle(
              "팔찌 치명타 피해 저항 감소",
              CritSpeedCalculation.Axis.CRIT_DAMAGE,
              "팔찌 치명타 피해 저항 감소 8초 가정",
              Pattern.compile("공격 적중 시 8초 동안 대상의 치명타 피해 저항을\\s*([0-9]+(?:\\.[0-9]+)?)% 감소")));

  /**
   * 아크 패시브 노드의 공격·이동 속도 판정(#198). INCLUDE는 기본에 넣고, CORE_STATE는 기본 켬 토글, SITUATIONAL은 기본 끔 토글,
   * EXCLUDE는 다른 대상(소환수·특정 스킬)의 속도라 넣지 않는다. 표에 없는 노드의 속도 문구는 합산하지 않고 "분류 중"으로 남긴다.
   */
  public enum SpeedDecision {
    INCLUDE,
    EXCLUDE,
    CORE_STATE,
    SITUATIONAL
  }

  public record SpeedRule(String node, SpeedDecision decision, String label, String basis) {}

  private static final List<SpeedRule> SPEED_RULES =
      List.of(
          // 비교 기준 2곳 일치(c09 기민함 48 = 신속 29.25 + 질풍노도 12)
          new SpeedRule("질풍노도", SpeedDecision.INCLUDE, null, "기본 포함"),
          // "진화형 피해가 12.0% 증가하고, 공격 속도가 4.0% 증가합니다."
          new SpeedRule("파괴 전차", SpeedDecision.INCLUDE, null, "조건 없는 문구"),
          // "이동 속도가 10.0% 증가하고, …"
          new SpeedRule("고대의 바람", SpeedDecision.INCLUDE, null, "조건 없는 문구"),
          // "전투 중 자신 및 주변 파티원에게 '전투 축복 III' … (20초 지속, 매 초마다 갱신) … 공격 및 이동 속도 9.0% 증가"
          new SpeedRule("축복의 여신", SpeedDecision.INCLUDE, null, "전투 중 매 초 갱신"),
          // 직업 핵심 상태(각성형 변신·직업 게이지)
          new SpeedRule("광기", SpeedDecision.CORE_STATE, "광기 상태 가정", "광기 상태에서는 공격속도 및 이동속도가 15.0%"),
          new SpeedRule("환수 각성", SpeedDecision.CORE_STATE, "환수 각성 상태 가정", "환수 각성 상태에서는 … 20.0% 증가"),
          new SpeedRule(
              "고독한 기사", SpeedDecision.SITUATIONAL, "진격 태세 가정", "기본 제외(진격 태세 동안 이동속도가 10.0% 감소)"),
          new SpeedRule(
              "두 번째 동료", SpeedDecision.CORE_STATE, "실버호크 소환 가정", "실버호크 소환 중 … 이동속도가 8.0% 증가"),
          new SpeedRule(
              "아르데타인의 기술", SpeedDecision.CORE_STATE, "드론 부착 가정", "드론이 부착된 상태에서 자신의 이동속도가 10.0% 증가"),
          // 표 고치기 D(계산 검증 출처 표 11-16): 비교 기준이 합계에 넣는 직업 상태 노드, 기본 켬.
          // 브레이커 "수라결 : … 공격속도 및 이동속도가 15.0% 증가한다"
          new SpeedRule(
              "무아지경", SpeedDecision.CORE_STATE, "수라결 상태 가정", "수라결 : 공격속도 및 이동속도가 15.0% 증가"),
          // 같은 수라결 이동 속도라 무아지경과 함께 세지 않는다(비교 기준 이동 속도 15, 30 아님).
          new SpeedRule("수라의 길", SpeedDecision.EXCLUDE, null, "수라결 이동 속도는 무아지경과 같은 효과라 함께 세지 않음"),
          // 가디언나이트 "초월 상태에선 피격이상에 면역이 되며 공격 속도가 15.0% 증가하고…"
          new SpeedRule("한계 초월", SpeedDecision.CORE_STATE, "초월 상태 가정", "초월 상태에선 … 공격 속도가 15.0% 증가"),
          // 상황 조건(스킬·전환 직후 N초, 모드·스탠스)
          new SpeedRule("달의 소리", SpeedDecision.SITUATIONAL, "달의 소리 효과 가정", "기본 제외(페르소나 전환 시)"),
          new SpeedRule("피스메이커 - 핸드건", SpeedDecision.SITUATIONAL, "핸드건 스탠스 변경 후 9초 가정", "9초동안"),
          // 표 고치기 D: 비교 기준이 합계에 넣어 기본 켬(공격 속도 16).
          new SpeedRule("평화주의자", SpeedDecision.CORE_STATE, "스탠스 변경 후 12초 가정", "12.0초동안"),
          new SpeedRule("전술 이동", SpeedDecision.SITUATIONAL, "이동기 사용 후 8초 가정", "8.0초 동안"),
          new SpeedRule("고속 진입", SpeedDecision.SITUATIONAL, "간섭 사용 후 20초 가정", "20.0초 동안"),
          new SpeedRule("징벌의 서막", SpeedDecision.SITUATIONAL, "징벌 스킬 사용 후 5초 가정", "5.0초간"),
          new SpeedRule("잔불", SpeedDecision.SITUATIONAL, "화신 해제 후 16초 가정", "16.0초간"),
          new SpeedRule("폭풍의 사냥꾼", SpeedDecision.SITUATIONAL, "사냥꾼의 발걸음 5초 가정", "5.0초 동안"),
          new SpeedRule("마나 순환", SpeedDecision.SITUATIONAL, "마나 순환 효과 가정", "마력 방출 종료 시 최대 30초"),
          new SpeedRule("중력 가속", SpeedDecision.SITUATIONAL, "중력 모드 가정", "중력 가중영역 및 중력 해방 모드일 때"),
          // 표 고치기 D: 비교 기준이 집중 공격 속도 15와 난무 이동 속도 15를 모두 합계에 넣어 기본 켬.
          new SpeedRule("절정 I", SpeedDecision.CORE_STATE, "스탠스 전환 가정", "난무·집중 스탠스 전환 시"),
          new SpeedRule(
              "깨어난 잠재력", SpeedDecision.SITUATIONAL, "여우 둔갑 가정", "여우 둔갑 : 공격 속도가 20.0% 증가"),
          new SpeedRule("핸드 거너", SpeedDecision.SITUATIONAL, "맹공 6초 가정", "'끊임없는 맹공' 사용 시 6초"),
          new SpeedRule("황후의 속삭임", SpeedDecision.SITUATIONAL, "루인 적중 후 6초 가정", "6.0초간"),
          new SpeedRule("정령 폭주", SpeedDecision.SITUATIONAL, "아키르 폭주 가정", "8.0~12.0초간"),
          // 자신이 아닌 대상의 속도
          new SpeedRule("넘치는 교감", SpeedDecision.EXCLUDE, null, "소환수(마리린·파우루·엘씨드·슈르디) 문장"),
          new SpeedRule("야성", SpeedDecision.EXCLUDE, null, "둔갑 스킬의 공격속도"),
          new SpeedRule("난무 강화", SpeedDecision.EXCLUDE, null, "오의 스킬의 공격속도"),
          new SpeedRule("막을 수 없는 분노", SpeedDecision.EXCLUDE, null, "블러드러스트의 공격 속도"),
          new SpeedRule("초비행", SpeedDecision.EXCLUDE, null, "활공의 이동 속도"),
          // "선봉장의 함성 : 공격속도가 10.0% 증가한다."(전장의 창 사용 후 10초) — 비교 기준 효율표가 넣지 않음(#5)
          new SpeedRule("선봉장의 함성", SpeedDecision.EXCLUDE, null, "전장의 창 사용 후 10초 자기 공격 속도, 기본 제외"));

  static final Map<String, SpeedRule> SPEED =
      SPEED_RULES.stream()
          .collect(Collectors.toUnmodifiableMap(SpeedRule::node, Function.identity()));

  /**
   * 선택 트라이포드의 공이속(#198 재대조 10-10 02:10). 표에 없는 트라이포드의 공이속 문구는 더하지 않고 "분류 중"으로 남긴다. 갈림 항목(비교 기준 한 곳만
   * 포함)은 PM 총괄 23:24 기준(공식 문구가 상황 조건 → 기본 끔 토글)으로 두고 PM 판단을 기다린다.
   */
  public record TripodSpeed(
      String skill,
      String tripod,
      SpeedDecision decision,
      String label,
      String basis,
      Pattern pattern) {
    /**
     * skill: 그 스킬의 트라이포드에만(null이면 이름만 보고 모든 스킬). pattern: 자기 공이속만 읽는 공식 문구(이름 붙은 그룹 a = 공격, m = 이동,
     * b = 둘 다). null이면 일반 문구 해석을 쓴다.
     */
    public TripodSpeed(String tripod, SpeedDecision decision, String label, String basis) {
      this(null, tripod, decision, label, basis, null);
    }

    /** 토글 key. 스킬 한정 행은 '스킬 - 트라이포드'(같은 이름의 다른 스킬 트라이포드와 겹치지 않게). */
    public String key() {
      return skill == null ? tripod : skill + " - " + tripod;
    }
  }

  private static final String SPEED_NUMBER = "([0-9]+(?:\\.[0-9]+)?)";

  public static final List<TripodSpeed> TRIPOD_SPEEDS =
      List.of(
          // 표 고치기 D(계산 검증 출처 표 11-16): 비교 기준이 합계에 넣는 자기 공이속 트라이포드, 기본 켬. 공식 문구에서 자기 속도만 읽는다.
          // 배틀마스터 바람의 속삭임 "스킬 시전 시 자신의 공격 속도가 8.0초간 12.8% 증가한다."(붕천퇴의 같은 이름 트라이포드와 다름)
          new TripodSpeed(
              "바람의 속삭임",
              "바람의 축복",
              SpeedDecision.INCLUDE,
              "바람의 축복 8초 유지 가정",
              "트라이포드 자기 버프 가정, 기본 켬",
              Pattern.compile("자신의 공격 ?속도가\\s*[0-9.]+초\\s*간\\s*(?<a>" + SPEED_NUMBER + ")%\\s*증가")),
          // 건슬링어 퀵 스텝 "스킬 시전 시 자신의 공격 속도와 이동 속도가 8.0초간 13.8% 증가하며, 공격 적중 시 적중된 대상의 공격 속도와 이동 속도가
          // 4.0초간 5.0% 감소한다." 대상의 감소는 자기 속도가 아니다.
          new TripodSpeed(
              "퀵 스텝",
              "생기 흡수",
              SpeedDecision.INCLUDE,
              "생기 흡수 8초 유지 가정",
              "트라이포드 자기 버프 가정, 기본 켬",
              Pattern.compile(
                  "자신의 공격 ?속도와 이동 ?속도가\\s*[0-9.]+초\\s*간\\s*(?<b>" + SPEED_NUMBER + ")%\\s*증가")),
          // 아르카나 스크래치 딜러 "… 스킬 사용 시 5.0초간 공격속도가 19.2% 증가하고, 이동속도가 30.0% 증가한다."
          new TripodSpeed(
              "스크래치 딜러",
              "안전 장치",
              SpeedDecision.INCLUDE,
              "안전 장치 5초 유지 가정",
              "트라이포드 자기 버프 가정, 기본 켬",
              Pattern.compile(
                  "공격 ?속도가\\s*(?<a>"
                      + SPEED_NUMBER
                      + ")%\\s*증가하고,\\s*이동 ?속도가\\s*(?<m>"
                      + SPEED_NUMBER
                      + ")%\\s*증가")),
          // 건슬링어 기동 타격 "구르기 이후 8.0초 동안 공격 속도와 이동 속도가 19.2% 증가한다." — 비교 기준 2곳 포함(c10)
          new TripodSpeed("날렵함", SpeedDecision.SITUATIONAL, "날렵함 8초 유지 가정", "트라이포드 버프 가정, 기본 끔"),
          // 배틀마스터 붕천퇴 "적에게 콤보 공격 적중 시 4.0초간 공격속도가 19.2% 증가하고 이동속도가 19.2% 증가한다." — 비교 기준 한 곳만(c11)
          new TripodSpeed(
              "바람의 축복", SpeedDecision.SITUATIONAL, "바람의 축복 4초 가정", "공식 문구 상황 조건이라 기본 끔"),
          // 버서커 마운틴 크래쉬 "스킬 사용 시 공격 속도가 4.0초 간 30.0% 증가한다." — 비교 기준 한 곳만(c16)
          new TripodSpeed("속공 준비", SpeedDecision.SITUATIONAL, "속공 준비 4초 가정", "공식 문구 상황 조건이라 기본 끔"));

  /**
   * 선택한 트라이포드 문구가 자신 및 파티원의 공격·이동 속도를 올리면 기본 켬 토글(가정 출처)이다(PM 총괄 11-09 규칙: '자신 및 파티원' 치명·공이속 줄은 공식
   * 문구로 기본 켬, 직업별 행 없이). 예: 스트라이커 번개의 축복 +8(비교 기준 '자시너지 8'과 같음), 발키리 마나의 축복·바람의 축복, 워로드 리더쉽.
   */
  static TripodSpeed partyTripodSpeed(String name) {
    return new TripodSpeed(
        name, SpeedDecision.INCLUDE, name + "(자신 및 파티원)", "자신 및 파티원 공이속 트라이포드, 기본 켬");
  }

  /** 트라이포드 공이속 판정. 그 스킬 한정 행이 먼저고, 없으면 이름만 같은 행. */
  static TripodSpeed tripodSpeed(String skill, String name) {
    for (var rule : TRIPOD_SPEEDS)
      if (rule.skill() != null && rule.skill().equals(skill) && rule.tripod().equals(name))
        return rule;
    for (var rule : TRIPOD_SPEEDS)
      if (rule.skill() == null && rule.tripod().equals(name)) return rule;
    return null;
  }

  /**
   * 노드 문구에 없는 직업 자기 버프의 공이속. key는 같은 상태의 치명 토글과 같으면 한 토글로 켜고 끈다. 관문: 직업, node(깨달음 노드 장착, null이면
   * 없음), skill(레벨 2 이상 스킬, null이면 없음). 기본 켬.
   */
  public record ClassSpeedBuff(
      String key,
      String label,
      String className,
      String node,
      String skill,
      BigDecimal attack,
      BigDecimal move,
      String basis) {}

  public static final List<ClassSpeedBuff> CLASS_SPEED_BUFFS =
      List.of(
          // 슬레이어 폭주: 비교 기준 2곳 공이속 +20(c02 21.86/31.86 → 41.86/51.86, 계산 검증 10-10 02:10)
          new ClassSpeedBuff(
              "폭주 상태 가정",
              "폭주 상태 가정",
              "슬레이어",
              null,
              null,
              new BigDecimal("20"),
              new BigDecimal("20"),
              "폭주 상태 공격·이동 속도 20%(상태 가정, 기본 켬)"),
          // 표 고치기 D(계산 검증 출처 표 11-16). 리퍼 혼돈 상태: 피냄새 혼돈 상태 토글(치명타 적중률)과 한 토글. 출처: 공식 공지(2023-10-18)
          // 공격 속도 10%, 이동 속도 10%.
          new ClassSpeedBuff(
              "피냄새",
              "혼돈 상태 가정",
              "리퍼",
              "피냄새",
              null,
              new BigDecimal("10"),
              new BigDecimal("10"),
              "혼돈 상태 공격 속도 10%, 이동 속도 10%(공식 공지 값, 상태 가정, 기본 켬)"),
          // 스카우터 하이퍼 싱크(변신 상태): 공식 가이드는 수치 없이 '속도 증가'만, 수치는 게임 내 툴팁 캡처(2025-01-15)와 비교 기준이 같음. 보이는
          // 문구에는 날짜·내부 표현을 넣지 않는다.
          new ClassSpeedBuff(
              "하이퍼 싱크 상태 가정",
              "하이퍼 싱크 상태 가정",
              "스카우터",
              "진화의 유산",
              null,
              new BigDecimal("15"),
              new BigDecimal("30"),
              "하이퍼 싱크 공격 속도 15%, 이동 속도 30%(상태 가정, 기본 켬)"),
          // 배틀마스터 바람의 속삭임 "자신 및 24m 범위 안에 파티원은 … 8초 동안 이동속도가 16.0% 증가하고, 공격속도가 8.0% 증가한다."
          new ClassSpeedBuff(
              "바람의 속삭임 버프 유지 가정",
              "바람의 속삭임 버프 유지 가정",
              "배틀마스터",
              null,
              "바람의 속삭임",
              new BigDecimal("8"),
              new BigDecimal("16"),
              "바람의 속삭임 8초 이동 속도 16%, 공격 속도 8%(스킬 버프 가정, 기본 켬)"));

  /**
   * 직업 코어의 '운명' 상태 공이속(표 고치기 D, 기본 켬). pattern의 이름 붙은 그룹 b = 공격·이동 둘 다, m = 이동만. 달성 구간 문구에서 읽는다.
   */
  public record CoreSpeed(String core, String label, Pattern pattern) {}

  public static final List<CoreSpeed> CORE_SPEEDS =
      List.of(
          // 데모닉 질서의 해 "'운명: 서프레서' : 공격 속도와 이동 속도가 10.0% 증가하고, 일반 스킬의 피해량이 3.0% 증가한다."(30초)
          new CoreSpeed(
              "서프레서",
              "운명: 서프레서 유지 가정",
              Pattern.compile(
                  "운명: 서프레서.{0,2}\\s*:\\s*공격 ?속도와 이동 ?속도가\\s*(?<b>" + SPEED_NUMBER + ")%\\s*증가")),
          // 환수사 질서의 해 "'운명: 곰은 사람을 찢어' : 금술 : 찢 곰 스킬이 상시 강화되며 공격 및 이동 속도가 15.0% 증가한다."
          new CoreSpeed(
              "곰은 사람을 찢어",
              "운명: 곰은 사람을 찢어 유지 가정",
              Pattern.compile(
                  "운명: 곰은 사람을 찢어.{0,2}\\s*:[^.]*?공격 및 이동 ?속도가\\s*(?<b>"
                      + SPEED_NUMBER
                      + ")%\\s*증가")),
          // M40 R6(계산 검증 11-22, 다른 '운명' 공이속과 같게 기본 켬). 소울이터 질서의 해 "망자의 발걸음" 14P "… 10.0초 동안 '운명: 데스
          // 스텝' 효과를
          // 획득한다. '운명: 데스 스텝' : 이동 속도가 5.0% 증가한다." — 이동 속도만
          new CoreSpeed(
              "망자의 발걸음",
              "운명: 데스 스텝 유지 가정",
              Pattern.compile(
                  "운명: 데스 스텝.{0,2}\\s*:\\s*이동 ?속도가\\s*(?<m>" + SPEED_NUMBER + ")%\\s*증가")));

  static CoreSpeed coreSpeed(String slotName) {
    if (slotName == null) return null;
    for (var core : CORE_SPEEDS) if (slotName.endsWith(" : " + core.core())) return core;
    return null;
  }

  /**
   * 공식 원문 줄이 없는 직업 자기 공이속(#5). 비교 기준 효율표 값을 그 빌드의 깨달음 노드 장착을 조건으로 '가정' 토글(기본 켬, key = 노드 이름)로 넣는다.
   * 같은 직업의 다른 빌드는 읽은 값이 없어 넣지 않는다.
   */
  /**
   * 스킬 한정 치명타 적중률 토글 중 그 빌드의 주력 스킬에 붙는 것(key). 주력 스킬 치명타 적중률(필요 치명 스탯 기준)에 더한다. 여기 없는 스킬 한정 치명타 적중률
   * 토글은 합계에는 넣지만 주력 스킬 값에는 넣지 않는다(주력이 아닌 스킬이면 필요 스탯을 줄여 잡게 되므로).
   */
  public static final java.util.Set<String> MAIN_SKILL_LIMITED =
      java.util.Set.of(
          // 블래스터 포격 강화 빌드의 주력 피해는 포격 스킬(계산 검증 11-09 확인: '포격 출력 강화' Lv.3 = 포격 강화 빌드 노드)
          "포격 출력 강화",
          // 표 고치기 A(계산 검증 11-16): 비교 기준 주력기에 들어가는 노드(디스트로이어 해방·서머너 일반·고대의 정령·환수사 둔갑이 주력).
          "날카로운 해머",
          "고대의 힘",
          "깨어난 잠재력");

  /**
   * 합계·주력 스킬에는 넣고 스킬별로는 그 분류 스킬에만 붙는 노드 토글 key → 분류들(계산 검증 11-16: 환수사 깨어난 잠재력은 둔갑 스킬).
   *
   * <p>서머너 고대의 힘은 노드 문구('일반 및 고대의 정령 스킬')대로 [일반 스킬]과 [고대의 정령] 스킬에 붙는다. [소환 스킬]은 아니다. 비교 기준은 일반 스킬에만
   * 붙이므로 여기는 비교 기준과 다르다(공식 문구 우선, 계산 검증 11-19 23:16, PM 총괄 11-19 23:17). 출처: 공식 전투정보실 서머너 깨달음 노드
   * 툴팁, 스킬 툴팁 분류 '[고대의 정령]'(11-15 저장 응답).
   */
  public static final Map<String, List<String>> CATEGORY_LIMITED_TOGGLES =
      Map.of(
          "고대의 힘",
          List.of("일반 스킬", "고대의 정령"),
          "깨어난 잠재력",
          List.of("둔갑 스킬"),
          // 디스트로이어 날카로운 해머·분노의 망치 "해방 스킬 사용 중(시) 소모한 코어 당 …"(2026-11-15 공식 원문): 합계·주력(해방 스킬)에는 넣고
          // 스킬별로는 '[해방 스킬]'에만(집속 스킬에는 없음, 코드 리뷰 #979 P2 재실행). 치명타 피해(분노의 망치)도 같다.
          "날카로운 해머",
          List.of("해방 스킬"),
          "분노의 망치",
          List.of("해방 스킬"),
          // 워로드 고독한 기사 '선봉장의 함성' "진격 태세 중 랜스 스킬의 치명타 피해량이 45.0% 증가"(계산 검증 12-01: 스킬 툴팁 분류 '[랜스 스킬]'
          // 9개 — 각성기 포함, 방패 스킬은 '[일반 스킬]'). 합계에는 예전처럼 넣고 스킬별로는 랜스 스킬에만 '진격 태세 중' 조건으로 붙인다.
          "선봉장의 함성",
          List.of("랜스 스킬"));

  /** 분류 한정 노드 토글이 스킬별 몫으로 붙을 때 화면에 보일 조건(없으면 조건 없음). */
  public static final Map<String, String> CATEGORY_TOGGLE_CONDITIONS = Map.of("선봉장의 함성", "진격 태세 중");

  /**
   * 사용자 자신의 상태 가정 라벨(계산 검증 12-01 (a)). 켜면 스킬별 기본(skills[].total·damageBase)에도 넣는다. 출처 이름이 라벨 그대로거나
   * '라벨('로 시작하면 해당한다(노드 토글 출처는 '라벨(노드 Lv.N)', 팔찌는 '라벨(팔찌)'). 여기 없는 가정은 바깥 가정이라 스킬별 값에 넣지
   * 않는다(시너지·펫·서포터·기타 요청 가정, 자기 시너지 스킬 한정 토글, 급소 노출 중복). 분류 한정 노드 토글은 이 표와 상관없이 그 분류 스킬의 노드 몫에만 붙는다.
   *
   * <p>예전에는 이름에 ' 가정('이 있는지로 정해 라벨 문구를 고치면 소리 없이 쪽이 바뀌었다. 지금은 이 표로 정하고, 표
   * 시험(CritOwnStateTableTest)이 모든 표의 라벨을 자기 상태와 바깥 가정 가운데 하나로 고정한다.
   */
  public static final java.util.Set<String> OWN_STATE_LABELS =
      java.util.Set.of(
          // 노드 토글(TOGGLES)
          "악마화 상태 가정",
          "연가공법 16초 유지 가정",
          "우산 스킬 사용 후 8초 가정",
          "기상 스킬 사용 후 8초 가정",
          "마력 해방 상태 가정",
          "마력 해방 상태 가정(치명타 피해)",
          "샷건 스탠스 변경 후 9초 가정",
          "방어 태세 가정",
          // 직업 상태 가정(CritSpeedCalculation.CLASS_STATE_ASSUMPTIONS: 상태 + ' 가정')
          "혼돈 상태 가정",
          // 직업 코어 상황 토글(CLASS_CORES SITUATIONAL)
          "운명: 천둥의 가호 20초 가정",
          // 팔찌(BRACELET_TOGGLES)
          "팔찌 치명타 저항 감소 8초 가정",
          "팔찌 치명타 피해 저항 감소 8초 가정",
          // 직업 버프(CLASS_BUFFS). 버서커 폭주('폭주 상태 가정(특화 증폭)')도 '폭주 상태 가정('으로 해당한다.
          "폭주 상태 가정",
          "용맹의 포효 버프 유지 가정",
          "번개의 속삭임 버프 유지 가정",
          "급소 노출 시너지(자신)",
          "나를 위한 연주 버프 상시 유지 가정",
          "빛의 성장 버프 상시 유지 가정",
          "청룡진 연가공법 유지 가정",
          "다크니스 엣지 최대 중첩 가정",
          "데런의 족쇄 버프 가정");

  /** 가정 출처 이름이 사용자 자신의 상태 가정(OWN_STATE_LABELS)인가. 분류 한정 노드 토글은 아니다. */
  public static boolean ownStateSource(String sourceName) {
    if (sourceName == null || categoryLimitedToggleSource(sourceName)) return false;
    if (OWN_STATE_LABELS.contains(sourceName)) return true;
    for (var label : OWN_STATE_LABELS) if (sourceName.startsWith(label + "(")) return true;
    return false;
  }

  /**
   * 분류 한정 노드 토글(CATEGORY_LIMITED_TOGGLES)의 가정 출처 이름('라벨(노드 Lv.N)')인가. 모든 스킬 기본에 넣는 직업 상태 가정이 아니다.
   */
  public static boolean categoryLimitedToggleSource(String sourceName) {
    if (sourceName == null) return false;
    for (var toggle : TOGGLES)
      if (CATEGORY_LIMITED_TOGGLES.containsKey(toggle.key())
          && sourceName.startsWith(toggle.label() + "(")) return true;
    return false;
  }

  /**
   * 합계에는 넣고 스킬별로는 그 분류(공식 스킬 Tooltip 제목)의 스킬에만 붙는 직업 버프 가정 출처 이름 → 분류. 이름이 같거나 '이름(' 으로 시작하면(노드 토글
   * 출처는 '라벨(노드 Lv.N)') 해당한다. 비교 기준과 같음(계산 검증 11-16: 창술사 연가공법은 '[난무 스킬]'에만, '[집중 스킬]'에는 없음 —
   * 청룡진·연가비기 모두 같은 연가공법, 코드 리뷰 #979 P2 후속).
   */
  public static final Map<String, String> CATEGORY_LIMITED_BUFFS =
      Map.of("청룡진 연가공법 유지 가정", "난무 스킬", "연가공법 16초 유지 가정", "난무 스킬");

  /** 출처 이름의 분류 한정(CATEGORY_LIMITED_BUFFS). 해당하지 않으면 null. */
  public static String categoryLimit(String sourceName) {
    if (sourceName == null) return null;
    for (var entry : CATEGORY_LIMITED_BUFFS.entrySet())
      if (sourceName.equals(entry.getKey()) || sourceName.startsWith(entry.getKey() + "("))
        return entry.getValue();
    return null;
  }

  /**
   * 그 빌드의 주력 스킬이 전투 스킬 목록(스킬별 치명타 적중률) 밖인 토글 key. 이 토글이 있으면(켬·끔 무관) 주력 스킬 치명타 적중률은 목록 스킬이 아니라 시트 쪽
   * 값으로 잰다.
   */
  public static final java.util.Set<String> MAIN_SKILL_OUTSIDE_LIST =
      java.util.Set.of(
          // 포격 스킬은 [포격 모드] 아이덴티티, Lv.1·트라이포드 0·백/헤드 어택 표시 없음(계산 검증 원문 11-09)
          "포격 출력 강화");

  public record AssumedSpeedSynergy(
      String node, String label, BigDecimal attack, BigDecimal move, String basis) {}

  public static final List<AssumedSpeedSynergy> ASSUMED_SPEED_SYNERGIES =
      List.of(
          // 블레이드 버스트 강화 빌드(레퍼런스 11-09: 비교 기준 효율표 머리말 '블레이드 · 버스트'에서 읽은 값)
          new AssumedSpeedSynergy(
              "버스트 강화",
              "버스트 강화 자기 공이속(가정)",
              new BigDecimal("32.79"),
              new BigDecimal("22.80"),
              "버스트 빌드 자기 공격·이동 속도(공식 문구에 수치 없음, 가정, 기본 켬)"));

  static AssumedSpeedSynergy assumedSpeedSynergy(String nodeName) {
    if (nodeName == null) return null;
    var base = nodeName.replaceFirst("\\s+Lv\\.\\d+$", "").strip();
    for (var row : ASSUMED_SPEED_SYNERGIES) if (row.node().equals(base)) return row;
    return null;
  }

  static SpeedRule speed(String nodeName) {
    if (nodeName == null) return null;
    return SPEED.get(nodeName.replaceFirst("\\s+Lv\\.\\d+$", "").strip());
  }
}
