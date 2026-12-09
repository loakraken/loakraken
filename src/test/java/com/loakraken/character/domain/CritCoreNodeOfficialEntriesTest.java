package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CritSpeedCalculation.Assumptions;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 치명 효과 표의 "분류 중" 직업 코어·노드 가운데 저장한 공식 Tooltip(2026-11-29)에 문구가 있는 네 가지(#206). 문구는 저장한 공식 원문 그대로다.
 * 스킬 한정 효과라 기본 치명타 적중률·치명타 피해 합계는 그대로이고, 그 스킬의 스킬별 값만 바뀐다.
 */
class CritCoreNodeOfficialEntriesTest {
  /** 스트라이커 질서의 별 "섬호뇌격"(20P) 공식 문구. */
  private static final List<CharacterLoadout.CoreOption> FLASH_TIGER =
      List.of(
          new CharacterLoadout.CoreOption(
              10, "잠룡승천축의 '나선각' 트라이포드 적용 시 돌진 거리가 2.0m 증가하고 이동 중 모험가 및 가디언 몬스터까지 충돌이 무시된다."),
          new CharacterLoadout.CoreOption(14, "오의 : 뇌호격의 시전속도가 20.0% 증가하고, 치명타 피해량이 8.0% 증가한다."),
          new CharacterLoadout.CoreOption(17, "오의 : 뇌호격이 백 어택으로 적중 시 피해량이 9.5% 증가한다."),
          new CharacterLoadout.CoreOption(18, "오의 : 뇌호격의 피해량이 0.28% 증가한다."),
          new CharacterLoadout.CoreOption(19, "오의 : 뇌호격의 피해량이 0.28% 증가한다."),
          new CharacterLoadout.CoreOption(20, "오의 : 뇌호격의 피해량이 0.28% 증가한다."));

  /** 창술사 질서의 해 "연가 창식"(20P) 공식 문구: 치명 문구가 없다. */
  private static final List<CharacterLoadout.CoreOption> LANCE_SONG =
      List.of(
          new CharacterLoadout.CoreOption(10, "적에게 주는 피해량이 1.5% 증가한다."),
          new CharacterLoadout.CoreOption(
              14,
              "'운명' 발동 시 '운명: 연가 창식' 효과를 획득한다.'운명: 연가 창식' : 30.0초 동안 집중 스킬이 적에게 주는 피해가 7.0% 증가한다."),
          new CharacterLoadout.CoreOption(
              17, "'운명' 발동 시 '운명: 연가 난무' 효과를 획득한다.'운명: 연가 난무' : 30.0초 동안 난무 스킬의 피해량이 34.0% 증가한다."),
          new CharacterLoadout.CoreOption(18, "적에게 주는 피해량이 0.2% 증가한다."),
          new CharacterLoadout.CoreOption(19, "적에게 주는 피해량이 0.2% 증가한다."),
          new CharacterLoadout.CoreOption(20, "적에게 주는 피해량이 0.2% 증가한다."));

  private static final String BOND = "두둥실 여우곰의 공격 범위가 20.0% 증가하고, 치명타 피해가 205.0% 증가한다.";
  private static final String SUNLIGHT =
      "여름 햇살이 일반 조작으로 변경되며, 피해량이 36.0% 증가하고, 여우비 상태일 때 치명타 피해량이 75.0% 증가한다.";

  @Test
  void 섬호뇌격_14P_치명타_피해는_오의_뇌호격에만_더하고_합계는_그대로다() {
    var skills = List.of(skill("오의 : 뇌호격"), skill("오의 : 풍신초래"));
    var with =
        calculate(
            "스트라이커",
            List.of(),
            skills,
            grid(core("질서의 별 코어 : 섬호뇌격", 20, FLASH_TIGER)),
            Assumptions.NONE);
    var without = calculate("스트라이커", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "오의 : 뇌호격").damage())
        .isEqualByComparingTo(skill(without, "오의 : 뇌호격").damage().add(new BigDecimal("8")));
    assertThat(skill(with, "오의 : 뇌호격").damageNodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("질서의 별 코어 : 섬호뇌격 14P");
    assertThat(skill(with, "오의 : 풍신초래").damage())
        .isEqualByComparingTo(skill(without, "오의 : 풍신초래").damage());
    assertSameTotals(with, without);
    assertThat(with.limitations()).noneMatch(line -> line.contains("분류 중"));

    // 14P 미만이면 더하지 않는다.
    var low =
        calculate(
            "스트라이커",
            List.of(),
            skills,
            grid(core("질서의 별 코어 : 섬호뇌격", 13, FLASH_TIGER)),
            Assumptions.NONE);
    assertThat(skill(low, "오의 : 뇌호격").damage())
        .isEqualByComparingTo(skill(without, "오의 : 뇌호격").damage());
  }

  @Test
  void 섬호뇌격_대상_스킬_문장의_값만_읽고_다른_스킬_문장의_치명타_피해는_넣지_않는다() {
    // 가정 문구(공식 문구 아님): 한 구간에 다른 스킬의 치명타 피해 문장이 먼저 나온다.
    var options =
        List.of(
            new CharacterLoadout.CoreOption(
                14, "오의 : 풍신초래의 치명타 피해량이 30.0% 증가한다. 오의 : 뇌호격의 시전속도가 20.0% 증가한다."));
    var skills = List.of(skill("오의 : 뇌호격"), skill("오의 : 풍신초래"));
    var with =
        calculate(
            "스트라이커",
            List.of(),
            skills,
            grid(core("질서의 별 코어 : 섬호뇌격", 20, options)),
            Assumptions.NONE);
    var without = calculate("스트라이커", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "오의 : 뇌호격").damage())
        .isEqualByComparingTo(skill(without, "오의 : 뇌호격").damage());
  }

  @Test
  void 섬호뇌격_높은_구간에서_다시_나온_값은_가장_큰_값_한_번만_더한다() {
    // 가정 문구(공식 문구 아님): 17P에서 같은 효과가 더 큰 값으로 다시 나온다.
    var options = new java.util.ArrayList<>(FLASH_TIGER);
    options.add(new CharacterLoadout.CoreOption(17, "오의 : 뇌호격의 치명타 피해량이 12.0% 증가한다."));
    var skills = List.of(skill("오의 : 뇌호격"));
    var with =
        calculate(
            "스트라이커",
            List.of(),
            skills,
            grid(core("질서의 별 코어 : 섬호뇌격", 20, options)),
            Assumptions.NONE);
    var without = calculate("스트라이커", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "오의 : 뇌호격").damage())
        .isEqualByComparingTo(skill(without, "오의 : 뇌호격").damage().add(new BigDecimal("12")));
    assertThat(skill(with, "오의 : 뇌호격").damageNodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("질서의 별 코어 : 섬호뇌격 17P");
  }

  @Test
  void 결속_강화_치명타_피해는_두둥실_여우곰에만_더하고_합계는_그대로다() {
    var skills = List.of(skill("두둥실 여우곰"), skill("다른 스킬"));
    var with =
        calculate("환수사", List.of(node("도약 2티어 결속 강화 Lv.3", BOND)), skills, null, Assumptions.NONE);
    var without = calculate("환수사", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "두둥실 여우곰").damage())
        .isEqualByComparingTo(skill(without, "두둥실 여우곰").damage().add(new BigDecimal("205")));
    assertThat(skill(with, "다른 스킬").damage())
        .isEqualByComparingTo(skill(without, "다른 스킬").damage());
    assertSameTotals(with, without);
    assertThat(with.limitations())
        .anyMatch(line -> line.contains("결속 강화 Lv.3 205%(두둥실 여우곰에만)"))
        .noneMatch(line -> line.contains("분류 중"));
  }

  @Test
  void 햇살의_포옹은_여우비_토글이_기본_끔이고_켜면_여름_햇살에만_더한다() {
    var skills = List.of(skill("여름 햇살"), skill("다른 스킬"));
    var nodes = List.of(node("도약 2티어 햇살의 포옹 Lv.3", SUNLIGHT));
    var off = calculate("기상술사", nodes, skills, null, Assumptions.NONE);
    var on = calculate("기상술사", nodes, skills, null, toggle("햇살의 포옹", true));
    var without = calculate("기상술사", List.of(), skills, null, Assumptions.NONE);

    assertThat(off.toggles())
        .extracting(
            t ->
                t.key()
                    + "/"
                    + t.label()
                    + "/"
                    + t.axis()
                    + "/"
                    + t.on()
                    + "="
                    + t.value().stripTrailingZeros().toPlainString())
        .contains("햇살의 포옹/여우비 상태 가정/CRIT_DAMAGE/false=75");
    assertThat(skill(off, "여름 햇살").damage()).isEqualByComparingTo(skill(without, "여름 햇살").damage());
    assertThat(skill(on, "여름 햇살").damage())
        .isEqualByComparingTo(skill(without, "여름 햇살").damage().add(new BigDecimal("75")));
    assertThat(skill(on, "다른 스킬").damage()).isEqualByComparingTo(skill(without, "다른 스킬").damage());
    // 켜도 기본 합계에는 넣지 않는다.
    assertSameTotals(off, without);
    assertSameTotals(on, without);
    assertThat(off.limitations())
        .anyMatch(line -> line.contains("햇살의 포옹 Lv.3 75%(여름 햇살에만, 여우비 상태 가정)"))
        .noneMatch(line -> line.contains("분류 중"));
  }

  @Test
  void 연가_창식은_치명_효과가_없는_코어이고_치명_문구가_생기면_분류_중으로_남긴다() {
    var rule = CritEffectTable.classCore("질서의 해 코어 : 연가 창식");
    assertThat(rule).as("표에 판정이 있다").isNotNull();
    assertThat(rule.decision().name()).isEqualTo("NO_CRIT");

    var skills = List.of(skill("반월섬"));
    var with =
        calculate(
            "창술사",
            List.of(),
            skills,
            grid(core("질서의 해 코어 : 연가 창식", 20, LANCE_SONG)),
            Assumptions.NONE);
    var without = calculate("창술사", List.of(), skills, null, Assumptions.NONE);
    assertSameTotals(with, without);
    assertThat(skill(with, "반월섬").damage()).isEqualByComparingTo(skill(without, "반월섬").damage());
    assertThat(with.limitations()).noneMatch(line -> line.contains("분류 중"));

    // 달성 구간에 치명 문구가 다시 생기면 더하지 않고 분류 중으로 남긴다.
    var changed = new java.util.ArrayList<>(LANCE_SONG);
    changed.add(new CharacterLoadout.CoreOption(14, "치명타 적중률이 5.0% 증가한다."));
    var guarded =
        calculate(
            "창술사",
            List.of(),
            skills,
            grid(core("질서의 해 코어 : 연가 창식", 20, changed)),
            Assumptions.NONE);
    assertSameTotals(guarded, without);
    assertThat(guarded.limitations())
        .anyMatch(line -> line.contains("분류 중") && line.contains("질서의 해 코어 : 연가 창식"));
  }

  /** 기공사 질서의 별 "축기탄공" 공식 공지 13472(2026-06-24) 문구, 10P는 13496(2026-07-22)에서 바뀐 문구. */
  private static final List<CharacterLoadout.CoreOption> CHUK =
      List.of(
          new CharacterLoadout.CoreOption(
              10,
              "무공탄 '무아지경' 트라이포드 적용 시 무공탄 사용 중 경직 면역이 적용되고, 무공탄이 스택이 가능하게 변경되며, 최대 2회 까지 충전된다. 무공탄의 피해량이 20.0% 증가한다."),
          new CharacterLoadout.CoreOption(14, "기공장 스킬의 치명타 피해량이 20.0% 증가한다."),
          new CharacterLoadout.CoreOption(17, "기공장 스킬의 피해량이 10.0%/14.0% 증가한다."),
          new CharacterLoadout.CoreOption(18, "기공장 스킬의 피해량이 0.6% 증가한다."),
          new CharacterLoadout.CoreOption(19, "기공장 스킬의 피해량이 0.6% 증가한다."),
          new CharacterLoadout.CoreOption(20, "기공장 스킬의 피해량이 0.6% 증가한다."));

  /** 리퍼 질서의 별 "암살자의 그림자" 공식 공지 13472 문구, 14P는 13496에서 바뀐 문구. */
  private static final List<CharacterLoadout.CoreOption> SHADOW =
      List.of(
          new CharacterLoadout.CoreOption(
              10, "페르소나 상태에서 피니쉬 스텝의 치명타 적중률이 10.0% 감소하는 대신 피해량이 10.0% 증가한다."),
          new CharacterLoadout.CoreOption(
              14, "사일런트 스매셔의 '그림자 잔상' 트라이포드 적용 시 스킬 사용 중 피격이상에 면역이 되고, 피해량이 10.0% 증가한다."),
          new CharacterLoadout.CoreOption(17, "라스트 그래피티의 피해량이 10.0/13.0% 증가한다."),
          new CharacterLoadout.CoreOption(18, "페르소나 상태에서 적에게 주는 피해가 0.17% 증가한다."));

  @Test
  void 축기탄공_14P_치명타_피해는_기공장에만_더하고_합계는_그대로다() {
    var skills = List.of(skill("기공장"), skill("무공탄"));
    var with =
        calculate(
            "기공사", List.of(), skills, grid(core("질서의 별 코어 : 축기탄공", 20, CHUK)), Assumptions.NONE);
    var without = calculate("기공사", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "기공장").damage())
        .isEqualByComparingTo(skill(without, "기공장").damage().add(new BigDecimal("20")));
    assertThat(skill(with, "기공장").damageNodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("질서의 별 코어 : 축기탄공 14P");
    assertThat(skill(with, "무공탄").damage()).isEqualByComparingTo(skill(without, "무공탄").damage());
    assertSameTotals(with, without);
    assertThat(with.limitations()).noneMatch(line -> line.contains("분류 중"));

    var low =
        calculate(
            "기공사", List.of(), skills, grid(core("질서의 별 코어 : 축기탄공", 13, CHUK)), Assumptions.NONE);
    assertThat(skill(low, "기공장").damage()).isEqualByComparingTo(skill(without, "기공장").damage());
  }

  @Test
  void 암살자의_그림자_10P는_페르소나_가정일_때_피니쉬_스텝_치명타_적중률만_10_뺀다() {
    var skills = List.of(skill("피니쉬 스텝"), skill("라스트 그래피티"));
    var grid = grid(core("질서의 별 코어 : 암살자의 그림자", 20, SHADOW));
    var with = calculate("리퍼", List.of(), skills, grid, Assumptions.NONE);
    var without = calculate("리퍼", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "피니쉬 스텝").total())
        .isEqualByComparingTo(skill(without, "피니쉬 스텝").total().subtract(new BigDecimal("10")));
    assertThat(skill(with, "피니쉬 스텝").nodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("질서의 별 코어 : 암살자의 그림자 10P");
    assertThat(skill(with, "라스트 그래피티").total())
        .isEqualByComparingTo(skill(without, "라스트 그래피티").total());
    assertSameTotals(with, without);
    assertThat(with.limitations()).noneMatch(line -> line.contains("분류 중"));

    // 직업 상태(페르소나) 가정을 끄면 빼지 않는다.
    var stateOff = new Assumptions(false, false, 0, null, null, null, null, null, false);
    var off = calculate("리퍼", List.of(), skills, grid, stateOff);
    var offWithout = calculate("리퍼", List.of(), skills, null, stateOff);
    assertThat(skill(off, "피니쉬 스텝").total())
        .isEqualByComparingTo(skill(offWithout, "피니쉬 스텝").total());
    assertThat(off.limitations()).noneMatch(line -> line.contains("분류 중"));
    // 가정을 켜도 꺼도 기본에 넣지 않은 효과 줄에 스킬 한정 노드와 같은 말로 남는다(코드 리뷰 #1485). 끄면 스킬별 값에도 넣지 않았다고 붙인다.
    assertThat(with.limitations())
        .anyMatch(
            line ->
                line.startsWith("기본 치명타 적중률에 넣지 않은 효과")
                    && line.contains("질서의 별 코어 : 암살자의 그림자 10P -10%(피니쉬 스텝에만)"));
    assertThat(off.limitations())
        .anyMatch(
            line ->
                line.startsWith("기본 치명타 적중률에 넣지 않은 효과")
                    && line.contains("질서의 별 코어 : 암살자의 그림자 10P -10%(피니쉬 스텝에만, 직업 상태 가정을 꺼서 넣지 않음)"));
  }

  @Test
  void 암살자의_그림자로_피니쉬_스텝_치명타_적중률이_0보다_작아지면_적용_값은_0이다() {
    var skills = List.of(skill("피니쉬 스텝"));
    var grid = grid(core("질서의 별 코어 : 암살자의 그림자", 20, SHADOW));
    var crit = "치명타 적중률이 4.00% 증가합니다.";
    var with = calculate("리퍼", List.of(), skills, grid, Assumptions.NONE, crit);
    var without = calculate("리퍼", List.of(), skills, null, Assumptions.NONE, crit);

    var before = skill(without, "피니쉬 스텝");
    assertThat(before.total()).isLessThan(new BigDecimal("10")).isPositive();
    // 합은 그대로 더한 값(음수)이고, 적용 값만 0에서 멈춘다.
    assertThat(skill(with, "피니쉬 스텝").total())
        .isEqualByComparingTo(before.total().subtract(new BigDecimal("10")))
        .isNegative();
    assertThat(skill(with, "피니쉬 스텝").effective()).isEqualByComparingTo("0");
    assertSameTotals(with, without);
  }

  @Test
  void 암살자의_그림자_높은_구간에서_더_크게_감소하면_그_값_한_번만_뺀다() {
    // 가정 문구(공식 문구 아님): 17P에서 같은 효과가 더 큰 감소로 다시 나온다.
    var options = new java.util.ArrayList<>(SHADOW);
    options.add(new CharacterLoadout.CoreOption(17, "피니쉬 스텝의 치명타 적중률이 15.0% 감소한다."));
    var skills = List.of(skill("피니쉬 스텝"));
    var with =
        calculate(
            "리퍼",
            List.of(),
            skills,
            grid(core("질서의 별 코어 : 암살자의 그림자", 20, options)),
            Assumptions.NONE);
    var without = calculate("리퍼", List.of(), skills, null, Assumptions.NONE);

    assertThat(skill(with, "피니쉬 스텝").total())
        .isEqualByComparingTo(skill(without, "피니쉬 스텝").total().subtract(new BigDecimal("15")));
    assertThat(skill(with, "피니쉬 스텝").nodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("질서의 별 코어 : 암살자의 그림자 17P");
  }

  private static void assertSameTotals(
      CritSpeedCalculation.Result actual, CritSpeedCalculation.Result expected) {
    assertThat(actual.crit().totalRate()).isEqualByComparingTo(expected.crit().totalRate());
    assertThat(actual.crit().damage().total())
        .isEqualByComparingTo(expected.crit().damage().total());
  }

  private static Assumptions toggle(String key, boolean on) {
    return new Assumptions(false, false, 0, null, null, null, null, null, true, Map.of(key, on));
  }

  private static CritSpeedCalculation.SkillCrit skill(
      CritSpeedCalculation.Result result, String name) {
    return result.skills().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
  }

  private static CharacterLoadout.Skill skill(String name) {
    return new CharacterLoadout.Skill(
        name,
        null,
        12,
        null,
        null,
        null,
        List.of(),
        null,
        List.of(),
        CharacterLoadout.AttackType.NONE);
  }

  private static CharacterLoadout.PassiveEffect node(String description, String effect) {
    return new CharacterLoadout.PassiveEffect("도약", description, null, effect);
  }

  private static CharacterLoadout.ArkGrid grid(CharacterLoadout.GridSlot slot) {
    return new CharacterLoadout.ArkGrid(List.of(slot), List.of());
  }

  private static CharacterLoadout.GridSlot core(
      String name, int point, List<CharacterLoadout.CoreOption> options) {
    return new CharacterLoadout.GridSlot(
        0,
        null,
        name,
        point,
        "고대",
        List.of(),
        new CharacterLoadout.CoreDetail("질서", null, options, List.of()));
  }

  private static CritSpeedCalculation.Result calculate(
      String className,
      List<CharacterLoadout.PassiveEffect> nodes,
      List<CharacterLoadout.Skill> skills,
      CharacterLoadout.ArkGrid grid,
      Assumptions assumptions) {
    return calculate(className, nodes, skills, grid, assumptions, "치명타 적중률이 20.61% 증가합니다.");
  }

  private static CritSpeedCalculation.Result calculate(
      String className,
      List<CharacterLoadout.PassiveEffect> nodes,
      List<CharacterLoadout.Skill> skills,
      CharacterLoadout.ArkGrid grid,
      Assumptions assumptions,
      String critLine) {
    var profile =
        new CharacterProfile(
            "표본",
            "카단",
            className,
            70,
            null,
            null,
            null,
            null,
            null,
            null,
            List.of(
                new CharacterProfile.Stat("치명", "576", List.of(critLine)),
                new CharacterProfile.Stat(
                    "신속", "77", List.of("공격 속도가 1.32% 증가합니다.", "이동 속도가 1.32% 증가합니다."))));
    var loadout =
        new CharacterLoadout(
            List.of(),
            null,
            null,
            null,
            new CharacterLoadout.ArkPassive("각인", true, List.of(), nodes),
            grid,
            skills);
    return CritSpeedCalculation.calculate(profile, loadout, assumptions);
  }
}
