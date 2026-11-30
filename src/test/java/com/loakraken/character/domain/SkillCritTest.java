package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CharacterLoadout.AttackType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 스킬별 치명타 적중률(#168). 트라이포드 문구는 공식 armory(10-09 리퍼 표본) 형식이다. */
class SkillCritTest {
  private static final BigDecimal OBSERVED = new BigDecimal("40.00");

  @Test
  void 관측_치적에_백_어택과_선택_트라이포드를_더한다() {
    var limitations = new ArrayList<String>();
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "라스트 그래피티",
                    AttackType.BACK_ATTACK,
                    tripod(
                        "유언", "더욱 높이 뛰어올라 강하게 내려찍어 치명타 적중률이 20.0% 증가하며, 기본 피해량의 150.0% 피해를 준다.")),
                skill(
                    "사일런트 스매셔",
                    AttackType.HEAD_ATTACK,
                    tripod(
                        "지면 강타",
                        "[암] 속성으로 변경되고, 리퍼가 더욱 강하게 하강하여 치명타 적중률이 20.0%, 적에게 주는 피해가 60.0% 증가한다.")),
                skill("나이트메어", AttackType.NONE, tripod("빠른 준비", "재사용 대기시간이 5.0초 감소한다."))),
            OBSERVED,
            new BigDecimal("100"),
            limitations);
    assertThat(skills)
        .extracting(CritSpeedCalculation.SkillCrit::name)
        .containsExactly("나이트메어", "라스트 그래피티", "사일런트 스매셔");
    var graffiti = skills.get(1);
    assertThat(graffiti.backAttack()).isEqualByComparingTo("10");
    assertThat(graffiti.tripod()).isEqualByComparingTo("20");
    assertThat(graffiti.total()).isEqualByComparingTo("70");
    assertThat(graffiti.tripods())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("유언");
    var smasher = skills.get(2);
    assertThat(smasher.backAttack()).isZero();
    assertThat(smasher.total()).isEqualByComparingTo("60");
    assertThat(skills.get(0).total()).isEqualByComparingTo("40");
    assertThat(limitations).isEmpty();
  }

  /**
   * 다른 대상의 치명타 적중률('폭발의 …')·'…상태에서'·스킬 밖 조건(생명력)은 더하지 않고 따로 둔다. 스킬을 쓰는 방법으로 맞추는 '…시'(오버차지 시)는 더하고
   * 조건을 붙인다(PM 총괄 11-30 G3).
   */
  @Test
  void 조건부_트라이포드는_더하지_않고_따로_둔다() {
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "차징 샷",
                    AttackType.NONE,
                    tripod("오버차지", "오버차지 시 치명타 적중률이 30.0% 증가한다."),
                    tripod("폭발 화살", "폭발의 치명타 적중률이 15.0% 증가한다."),
                    tripod("재정비", "다시 사용할 수 있게 되며 치명타 적중률이 10.0% 증가한다."),
                    tripod("집중", "집중 상태에서 치명타 적중률이 5.0% 증가한다."),
                    tripod("위기", "생명력이 30% 이하 시 치명타 적중률이 7.0% 증가한다."))),
            OBSERVED,
            new BigDecimal("100"),
            new ArrayList<>());
    var shot = skills.getFirst();
    assertThat(shot.tripod()).isEqualByComparingTo("40");
    assertThat(shot.tripods())
        .extracting(
            CritSpeedCalculation.SkillTripod::name, CritSpeedCalculation.SkillTripod::condition)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("오버차지", "오버차지 시"),
            org.assertj.core.groups.Tuple.tuple("재정비", null));
    assertThat(shot.conditional())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("폭발 화살", "집중", "위기");
  }

  /** 각성기·초각성기(SkillType 1·100·101)는 늘 Lv.1이라도 넣고, 일반 스킬 Lv.1은 그대로 뺀다(계산 검증 11-30 G1). */
  @Test
  void 각성기와_초각성기는_레벨_1이어도_넣는다() {
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                typed("각성", 1, 1),
                typed("초각성 하나", 1, 100),
                typed("초각성 둘", 1, 101),
                typed("안 올린 일반", 1, 0),
                typed("옛 캐시", 1, null),
                typed("올린 일반", 12, 0)),
            OBSERVED,
            new BigDecimal("100"),
            new ArrayList<>());
    assertThat(skills)
        .extracting(CritSpeedCalculation.SkillCrit::name)
        .containsExactly("각성", "올린 일반", "초각성 둘", "초각성 하나");
    assertThat(skills.getFirst().total()).isEqualByComparingTo("40");
  }

  /** '스킬 및 스택트 효과의 치명타 적중률'은 이 스킬 자신이라 더한다(계산 검증 11-30 G2, 공식 문구 그대로). */
  @Test
  void 스킬_및_스택트_효과의_치명타_적중률은_더한다() {
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "포 카드",
                    AttackType.NONE,
                    tripod(
                        "풀 하우스",
                        "스킬 및 스택트 효과의 치명타 적중률이 44.0% 증가하고, 피격이상 면역인 적에게 주는 피해가 36.0% 증가한다.")),
                skill(
                    "스트림 오브 엣지",
                    AttackType.NONE,
                    tripod("다크니스 엣지", "적중 시 마다 아르카나의 치명타 적중률이 5.5% 증가한다."))),
            OBSERVED,
            new BigDecimal("200"),
            new ArrayList<>());
    // 이름순: 스트림 오브 엣지, 포 카드.
    var card = skills.get(1);
    assertThat(card.name()).isEqualTo("포 카드");
    assertThat(card.tripod()).isEqualByComparingTo("44");
    assertThat(card.total()).isEqualByComparingTo("84");
    assertThat(card.conditional()).isEmpty();
    // 다른 대상(아르카나)의 치명타 적중률은 그대로 조건부.
    var edge = skills.getFirst();
    assertThat(edge.tripod()).isZero();
    assertThat(edge.conditional())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("다크니스 엣지");
  }

  /** '퍼펙트 존 성공 시'는 스킬을 쓰는 방법으로 맞추는 조건이라 더하고 조건을 붙인다(PM 총괄 11-30 G3, 공식 문구 그대로). */
  @Test
  void 퍼펙트_존_성공_시는_더하고_조건을_붙인다() {
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "스나이프",
                    AttackType.NONE,
                    tripod(
                        "손쉬운 먹잇감",
                        "퍼펙트 존의 크기가 증가하고, 퍼펙트 존 성공 시 치명타 적중률이 40.0%, 몬스터에게 주는 피해가 60.0% 증가한다."))),
            OBSERVED,
            new BigDecimal("200"),
            new ArrayList<>());
    var snipe = skills.getFirst();
    assertThat(snipe.tripod()).isEqualByComparingTo("40");
    assertThat(snipe.conditional()).isEmpty();
    assertThat(snipe.tripods().getFirst().condition()).isEqualTo("퍼펙트 존 성공 시");
    // 앞 절이 '…하며'로 이어져도 조건은 그 뒤만(공식 문구 그대로).
    var perfect =
        CritSpeedCalculation.skillCrits(
                loadout(
                    skill(
                        "퍼펙트 샷",
                        AttackType.NONE,
                        tripod(
                            "정밀 사격",
                            "퍼펙트 존 구간이 좁아지지만, 방향 전환 속도가 대폭 증가하며 퍼펙트 존 성공 시 치명타 적중률이 80.0% 증가한다."))),
                OBSERVED,
                new BigDecimal("200"),
                new ArrayList<>())
            .getFirst();
    assertThat(perfect.tripod()).isEqualByComparingTo("80");
    assertThat(perfect.tripods().getFirst().condition()).isEqualTo("퍼펙트 존 성공 시");
  }

  /**
   * 플레이 조건 가장자리(코드 리뷰 #1189 P3, 실제 원문에는 아직 없음): 같은 문장에 '…상태에서'가 있으면 조건부, '시,'처럼 쉼표가 붙어도 조건 구가 남고,
   * '…시'가 둘이면 수치에 가까운 마지막 것이 조건이다.
   */
  @Test
  void 플레이_조건은_상태_조건과_섞이면_빼고_마지막_시를_조건으로_삼는다() {
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "가",
                    AttackType.NONE,
                    tripod("상태", "집중 상태에서 적중 시 치명타 적중률이 10.0% 증가한다."),
                    tripod("쉼표", "강타 시, 치명타 적중률이 15.0% 증가한다."),
                    tripod("두 조건", "돌진 시 속도가 빨라지며 내려찍기 적중 시 치명타 적중률이 20.0% 증가한다."))),
            OBSERVED,
            new BigDecimal("200"),
            new ArrayList<>());
    var row = skills.getFirst();
    assertThat(row.conditional())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("상태");
    assertThat(row.tripods())
        .extracting(
            CritSpeedCalculation.SkillTripod::name, CritSpeedCalculation.SkillTripod::condition)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("쉼표", "강타 시"),
            org.assertj.core.groups.Tuple.tuple("두 조건", "내려찍기 적중 시"));
    assertThat(row.tripod()).isEqualByComparingTo("35");
  }

  private static CharacterLoadout.Skill typed(String name, int level, Integer skillType) {
    return new CharacterLoadout.Skill(
        name,
        null,
        level,
        null,
        null,
        null,
        List.of(),
        null,
        List.of(),
        AttackType.NONE,
        null,
        List.of(),
        List.of(),
        List.of(),
        skillType);
  }

  @Test
  void 피격이상_면역인_적과_차지_완료는_기본으로_더하고_화면_값은_상한이다() {
    // crit-speed-v7(PM-백엔드 10-11 21:57). 공식 트라이포드 문구(10-12 조회), 계산 검증 표본 c04: 유성강천·굉열파 115.94 →
    // 100.
    var observed = new BigDecimal("15.94");
    var toggles = new ArrayList<CritSpeedCalculation.ToggleState>();
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "유성강천",
                    AttackType.NONE,
                    tripod(
                        "강력한 마무리",
                        "더욱 빠르게 뛰고 강하게 내려찍어 피격이상 면역인 적에게 공격 적중 시 치명타 적중률이 100.0% 증가하며 치명타 피해가 60.0% 증가한다.")),
                skill(
                    "굉열파",
                    AttackType.NONE,
                    tripod(
                        "공파섬",
                        "차지 조작으로 변경되며, 차지 완료 시 적에게 주는 피해가 83.0% 증가하고 치명타 적중률이 40.0% 증가한다."))),
            observed,
            new BigDecimal("100"),
            BigDecimal.valueOf(200),
            new ArrayList<>(),
            List.of(),
            CritSpeedCalculation.Assumptions.NONE,
            toggles);
    var finish = skills.get(1);
    assertThat(finish.name()).isEqualTo("유성강천");
    assertThat(finish.total()).isEqualByComparingTo("115.94");
    assertThat(finish.effective()).isEqualByComparingTo("100");
    assertThat(finish.conditional()).isEmpty();
    var charge = skills.get(0);
    // 표본의 115.94는 다른 트라이포드(+60)까지 더한 값이다. 여기서는 공파섬 +40만 확인한다.
    assertThat(charge.total()).isEqualByComparingTo("55.94");
    assertThat(charge.tripods())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("공파섬");
    assertThat(toggles)
        .extracting(CritSpeedCalculation.ToggleState::key)
        .containsExactly("피격이상 면역인 적", "차지 완료");
    assertThat(toggles).allMatch(CritSpeedCalculation.ToggleState::on);
    assertThat(toggles).allMatch(CritSpeedCalculation.ToggleState::coreState);

    // 끄면 예전처럼 조건부로 따로 둔다.
    var off =
        new CritSpeedCalculation.Assumptions(
            false,
            false,
            0,
            null,
            null,
            null,
            null,
            null,
            true,
            java.util.Map.of("피격이상 면역인 적", false));
    var offSkills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "유성강천",
                    AttackType.NONE,
                    tripod(
                        "강력한 마무리",
                        "더욱 빠르게 뛰고 강하게 내려찍어 피격이상 면역인 적에게 공격 적중 시 치명타 적중률이 100.0% 증가하며 치명타 피해가 60.0% 증가한다."))),
            observed,
            new BigDecimal("100"),
            BigDecimal.valueOf(200),
            new ArrayList<>(),
            List.of(),
            off,
            new ArrayList<>());
    assertThat(offSkills.getFirst().total()).isEqualByComparingTo("15.94");
    assertThat(offSkills.getFirst().conditional())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("강력한 마무리");
  }

  @Test
  void 상한을_적용하고_공격_타입이나_트라이포드_문구를_모르면_null이다() {
    var limitations = new ArrayList<String>();
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill("가", AttackType.BACK_ATTACK, tripod("강화", "치명타 적중률이 40.0% 증가한다.")),
                skill("나", null, tripod("강화", "치명타 적중률이 10.0% 증가한다.")),
                skill("다", AttackType.NONE, new CharacterLoadout.Tripod(1, 1, "옛 캐시", null))),
            OBSERVED,
            new BigDecimal("80"),
            limitations);
    assertThat(skills.get(0).total()).isEqualByComparingTo("90");
    assertThat(skills.get(0).effective()).isEqualByComparingTo("80");
    assertThat(skills.get(1).backAttack()).isNull();
    assertThat(skills.get(1).total()).isNull();
    assertThat(skills.get(2).tripod()).isNull();
    assertThat(skills.get(2).effective()).isNull();
    assertThat(limitations).singleElement().asString().contains("갱신 전 캐시");
  }

  private static CharacterLoadout loadout(CharacterLoadout.Skill... skills) {
    return new CharacterLoadout(List.of(), null, null, null, null, null, List.of(skills));
  }

  private static CharacterLoadout.Skill skill(
      String name, AttackType attackType, CharacterLoadout.Tripod... tripods) {
    return new CharacterLoadout.Skill(
        name, null, 12, null, null, null, List.of(tripods), null, List.of(), attackType);
  }

  private static CharacterLoadout.Tripod tripod(String name, String effect) {
    return new CharacterLoadout.Tripod(1, 1, name, null, effect);
  }
}
