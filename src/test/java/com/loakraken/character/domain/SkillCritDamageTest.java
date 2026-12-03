package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import com.loakraken.character.domain.CharacterLoadout.AttackType;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 스킬별 치명타 피해(PM 총괄 12-01 판정 6개, 계산 검증 범위 기록 M40 나머지). 트라이포드·노드·코어 문구는 계산 검증 27명 원본의 공식 문구 그대로다. */
class SkillCritDamageTest {
  private static final BigDecimal TOTAL = new BigDecimal("283.2");

  /** 선택 트라이포드 "치명타 피해가 60.0% 증가"는 그 스킬에만 더한다(표본 A 굉열파 343.2, 비교 기준과 같음). */
  @Test
  void 트라이포드_치명타_피해는_그_스킬에만_더한다() {
    var skills =
        crits(
            List.of(),
            skill(
                "굉열파",
                AttackType.NONE,
                tripod("파괴하는 창", "치명타 적중률이 60.0% 증가하며 치명타 피해가 60.0% 증가한다.")),
            skill("광룡진", AttackType.NONE, tripod("빠른 준비", "재사용 대기시간이 5.0초 감소한다.")));
    var burst = find(skills, "굉열파");
    assertThat(burst.damage()).isEqualByComparingTo("343.2");
    assertThat(burst.damageTripod()).isEqualByComparingTo("60");
    assertThat(burst.damageTripods())
        .extracting(
            CritSpeedCalculation.SkillTripod::name, CritSpeedCalculation.SkillTripod::condition)
        .containsExactly(tuple("파괴하는 창", null));
    // 치명타 적중률 몫은 예전 그대로(60).
    assertThat(burst.tripod()).isEqualByComparingTo("60");
    var other = find(skills, "광룡진");
    assertThat(other.damage()).isEqualByComparingTo("283.2");
    assertThat(other.damageTripod()).isZero();
    assertThat(other.damageTripods()).isEmpty();
  }

  /**
   * 조건 규칙은 치명타 적중률과 같다: 보스 대상('피격이상 면역인 적')은 기본 켬 가정, 스킬을 쓰는 방법으로 맞추는 '…시'는 더하고 조건을 붙인다(운명의 부름, 판정
   * (3)). 확률로 걸리는 것(세렌디피티, 판정 (4))·'…상태에서'는 조건부로 두고 조건을 늘 적는다.
   */
  @Test
  void 조건_규칙은_치명타_적중률과_같고_확률은_조건부다() {
    var skills =
        crits(
            List.of(),
            skill(
                "유성강천",
                AttackType.NONE,
                tripod(
                    "강력한 마무리",
                    "더욱 빠르게 뛰고 강하게 내려찍어 피격이상 면역인 적에게 공격 적중 시 치명타 적중률이 100.0% 증가하며 치명타 피해가 60.0% 증가한다.")),
            skill(
                "운명의 부름",
                AttackType.NONE,
                tripod("어두운 운명", "공격 적중 시 5.0초간 적에게 주는 치명타 피해가 77.5% 증가한다.")),
            skill(
                "세렌디피티",
                AttackType.NONE,
                tripod("우연한 일격", "스택트 중첩당 20.0% 확률로 루인으로 주는 치명타 피해가 504.0% 증가한다.")),
            skill("가르기", AttackType.NONE, tripod("집중", "집중 상태에서 치명타 피해가 30.0% 증가한다.")));
    assertThat(find(skills, "유성강천").damage()).isEqualByComparingTo("343.2");
    assertThat(find(skills, "유성강천").damageTripods())
        .extracting(CritSpeedCalculation.SkillTripod::condition)
        .containsExactly("피격이상 면역인 적(보스) 적중 가정");
    var fate = find(skills, "운명의 부름");
    assertThat(fate.damage()).isEqualByComparingTo("360.7");
    assertThat(fate.damageTripods())
        .extracting(CritSpeedCalculation.SkillTripod::condition)
        .containsExactly("공격 적중 시");
    var chance = find(skills, "세렌디피티");
    assertThat(chance.damage()).isEqualByComparingTo("283.2");
    assertThat(chance.damageTripods()).isEmpty();
    assertThat(chance.damageConditional())
        .extracting(
            CritSpeedCalculation.SkillTripod::value, CritSpeedCalculation.SkillTripod::condition)
        .containsExactly(tuple(new BigDecimal("504.00"), "확률로 걸리는 효과"));
    var state = find(skills, "가르기");
    assertThat(state.damage()).isEqualByComparingTo("283.2");
    assertThat(state.damageConditional())
        .singleElement()
        .satisfies(row -> assertThat(row.condition()).isNotBlank());

    // 보스 가정을 끄면 조건부로 옮긴다.
    var off =
        new CritSpeedCalculation.Assumptions(
            false, false, 0, null, null, null, null, null, true, Map.of("피격이상 면역인 적", false));
    var offSkills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill(
                    "유성강천",
                    AttackType.NONE,
                    tripod(
                        "강력한 마무리",
                        "피격이상 면역인 적에게 공격 적중 시 치명타 적중률이 100.0% 증가하며 치명타 피해가 60.0% 증가한다."))),
            BigDecimal.TEN,
            new BigDecimal("100"),
            TOTAL,
            new ArrayList<>(),
            List.of(),
            off,
            new ArrayList<>());
    assertThat(offSkills.getFirst().damage()).isEqualByComparingTo("283.2");
    assertThat(offSkills.getFirst().damageConditional())
        .extracting(CritSpeedCalculation.SkillTripod::condition)
        .containsExactly("피격이상 면역인 적(보스) 적중 가정");
  }

  /** '치명타로 적중 시 주는 피해'는 치명타 피해가 아니다(판정 (6)). '받는 치명타 피해'도 넣지 않는다. */
  @Test
  void 치명타로_적중_시_주는_피해와_받는_치명타_피해는_넣지_않는다() {
    var skills =
        crits(
            List.of(),
            skill(
                "회심 스킬",
                AttackType.NONE,
                tripod("회심", "공격이 치명타로 적중 시 적에게 주는 피해가 12.0% 증가한다."),
                tripod("방어", "받는 치명타 피해가 20.0% 감소한다.")));
    var only = skills.getFirst();
    assertThat(only.damage()).isEqualByComparingTo("283.2");
    assertThat(only.damageTripods()).isEmpty();
    assertThat(only.damageConditional()).isEmpty();
  }

  /** 일격 "방향성 공격 스킬의 치명타 피해"는 공식 공격 타입 백 어택·헤드 어택 스킬에만(판정 (2), 표본 A 240.4 / 208.4). */
  @Test
  void 일격은_방향성_공격_스킬에만_더한다() {
    var bonus =
        new CritSpeedCalculation.NodeBonus(
            "일격 Lv.2",
            CritSpeedCalculation.Axis.CRIT_DAMAGE,
            CritEffectTable.Target.DIRECTIONAL,
            null,
            new BigDecimal("32"),
            "치명타 적중률이 20.0% 증가하고, 방향성 공격 스킬의 치명타 피해가 32.0% 증가합니다.");
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill("백", AttackType.BACK_ATTACK),
                skill("헤드", AttackType.HEAD_ATTACK),
                skill("없음", AttackType.NONE)),
            BigDecimal.TEN,
            new BigDecimal("100"),
            new BigDecimal("208.4"),
            new ArrayList<>(),
            List.of(bonus),
            CritSpeedCalculation.Assumptions.NONE,
            new ArrayList<>());
    assertThat(find(skills, "백").damage()).isEqualByComparingTo("240.4");
    assertThat(find(skills, "헤드").damage()).isEqualByComparingTo("240.4");
    assertThat(find(skills, "없음").damage()).isEqualByComparingTo("208.4");
    assertThat(find(skills, "백").damageNodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("일격 Lv.2");
  }

  /** 트라이포드 문구를 못 읽은 스킬(갱신 전 캐시)은 트라이포드 몫을 null로 두고 더하지 않는다. */
  @Test
  void 트라이포드_문구를_모르면_트라이포드_몫은_null이다() {
    var skills =
        crits(
            List.of(),
            skill("옛", AttackType.NONE, new CharacterLoadout.Tripod(1, 1, "옛 캐시", null)));
    assertThat(skills.getFirst().damageTripod()).isNull();
    assertThat(skills.getFirst().damageTripods()).isEmpty();
    assertThat(skills.getFirst().damage()).isEqualByComparingTo("283.2");
  }

  /**
   * 직업 코어의 스킬 이름이 붙은 치명타 피해는 그 스킬에만: 광역 낙뢰 10P 가디언의 낙뢰 +10, 파천격 14P 섬열란아 +25, 불영세 17P 무상신권 +20.
   * '운명' 문구는 높은 구간에서 다시 나와도 한 번(회오리 +60), 분류 전체('일반 스킬의')와 중첩 문구는 넣지 않는다.
   */
  @Test
  void 코어의_스킬_이름_치명타_피해는_그_스킬에만_한_번() {
    var bonuses = new ArrayList<CritSpeedCalculation.NodeBonus>();
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 별 코어 : 광역 낙뢰",
            17,
            new CharacterLoadout.CoreOption(10, "가디언의 낙뢰의 치명타 피해량이 10.0% 증가한다.")),
        bonuses);
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 별 코어 : 파천격",
            20,
            new CharacterLoadout.CoreOption(14, "[14P] 섬열란아 치명타 피해량이 25.0% 증가한다."),
            new CharacterLoadout.CoreOption(18, "일반 스킬의 치명타 피해량이 0.5% 증가한다.")),
        bonuses);
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 별 코어 : 불영세",
            17,
            new CharacterLoadout.CoreOption(17, "무상신권의 피해량이 16.0%, 치명타 피해량이 20.0% 증가한다.")),
        bonuses);
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 해 코어 : 회오리",
            17,
            new CharacterLoadout.CoreOption(10, "'운명: 회오리' : 허리케인 소드의 치명타 피해량이 60.0% 증가한다."),
            new CharacterLoadout.CoreOption(
                17, "'운명: 회오리': 효과가 강화되어 허리케인 소드의 치명타 피해량이 60.0% 증가하고, 피해량이 60.0% 증가한다.")),
        bonuses);
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 별 코어 : 스트림 오브 엣지",
            17,
            new CharacterLoadout.CoreOption(
                17, "스트림 오브 엣지의 '다크니스 엣지' 트라이포드 적용 시 획득하는 치명타 적중률 증가 버프 중첩 당 치명타 피해량이 2.2% 증가한다.")),
        bonuses);
    assertThat(bonuses)
        .extracting(
            CritSpeedCalculation.NodeBonus::skill,
            bonus -> bonus.value().stripTrailingZeros().toPlainString(),
            CritSpeedCalculation.NodeBonus::condition)
        .containsExactly(
            tuple("가디언의 낙뢰", "10", null),
            tuple("섬열란아", "25", null),
            tuple("무상신권", "20", null),
            tuple("허리케인 소드", "60", "'운명: 회오리' 효과 중"));
  }

  /** 소속 출처 없는 분류의 알림 문장(PM 총괄 12-01 모양), 화면에 그대로 보인다. */
  @Test
  void 출처_없는_분류_알림은_줄_이름_분류_값을_담은_한_문장이다() {
    assertThat(
            CritSpeedCalculation.unconfirmedGroupSentence(
                "신속 포격 Lv.2", "포격 스킬", new BigDecimal("8.0")))
        .isEqualTo("신속 포격의 포격 스킬 치명타 피해 +8%는 어떤 스킬이 해당하는지 공식 자료로 확인하지 못해 넣지 않았어요.");
    assertThat(
            CritSpeedCalculation.unconfirmedGroupSentence(
                "급소 전문가 Lv.1", "핸드건 및 라이플 스킬", new BigDecimal("4.5")))
        .isEqualTo("급소 전문가의 핸드건 및 라이플 스킬 치명타 피해 +4.5%는 어떤 스킬이 해당하는지 공식 자료로 확인하지 못해 넣지 않았어요.");
  }

  /** 스킬 이름 치명타 피해인데 그 스킬이 스킬 목록에 없으면(불영세 → 무상신권) 알림 줄을 남긴다. 목록에 있으면 남기지 않는다. */
  @Test
  void 스킬_목록에_없는_스킬의_치명타_피해는_알림으로_남긴다() {
    var notes = new ArrayList<CritSpeedCalculation.SkillTripod>();
    CritSpeedCalculation.missingSkillDamage(
        loadout(skill("섬열란아", AttackType.NONE)),
        List.of(
            new CritSpeedCalculation.NodeBonus(
                "질서의 별 코어 : 불영세 17P",
                CritSpeedCalculation.Axis.CRIT_DAMAGE,
                CritEffectTable.Target.SKILL,
                "무상신권",
                new BigDecimal("20.0"),
                "무상신권의 피해량이 16.0%, 치명타 피해량이 20.0% 증가한다."),
            new CritSpeedCalculation.NodeBonus(
                "질서의 별 코어 : 파천격 14P",
                CritSpeedCalculation.Axis.CRIT_DAMAGE,
                CritEffectTable.Target.SKILL,
                "섬열란아",
                new BigDecimal("25.0"),
                "섬열란아 치명타 피해량이 25.0% 증가한다.")),
        notes);
    assertThat(notes)
        .singleElement()
        .satisfies(
            note -> {
              assertThat(note.value()).isEqualByComparingTo("20");
              assertThat(note.condition())
                  .isEqualTo("불영세 17P의 무상신권 치명타 피해 +20%는 이 캐릭터의 스킬 목록에 무상신권이 없어 넣지 않았어요.");
            });
    assertThat(CritSpeedCalculation.subjectParticle("허리케인 소드")).isEqualTo("가");
  }

  /** 코어의 대상 구('적에게 주는 치명타 피해량')는 스킬 이름이 아니라 넣지 않는다(코드 리뷰 #1216 P3). */
  @Test
  void 코어의_대상_구는_스킬_이름으로_읽지_않는다() {
    var bonuses = new ArrayList<CritSpeedCalculation.NodeBonus>();
    CritSpeedCalculation.namedCoreDamage(
        core(
            "질서의 해 코어 : 가상",
            17,
            new CharacterLoadout.CoreOption(17, "적에게 주는 치명타 피해량이 12.0% 증가한다.")),
        bonuses);
    assertThat(bonuses).isEmpty();
  }

  /**
   * 스킬별 기본 치명타 피해(damageBase, 계산 검증 12-01): damage = damageBase + damageTripod + damageNodes 합이 그대로
   * 맞는다(기본이 소수 셋째 자리여도).
   */
  @Test
  void 기본_트라이포드_노드를_더하면_스킬_치명타_피해다() {
    var bonus =
        new CritSpeedCalculation.NodeBonus(
            "일격 Lv.2",
            CritSpeedCalculation.Axis.CRIT_DAMAGE,
            CritEffectTable.Target.DIRECTIONAL,
            null,
            new BigDecimal("32"),
            "방향성 공격 스킬의 치명타 피해가 32.0% 증가합니다.");
    var skills =
        CritSpeedCalculation.skillCrits(
            loadout(
                skill("백", AttackType.BACK_ATTACK, tripod("파괴하는 창", "치명타 피해가 60.0% 증가한다.")),
                skill("없음", AttackType.NONE),
                skill("옛", AttackType.NONE, new CharacterLoadout.Tripod(1, 1, "옛 캐시", null))),
            BigDecimal.TEN,
            new BigDecimal("100"),
            new BigDecimal("208.437"),
            new ArrayList<>(),
            List.of(bonus),
            CritSpeedCalculation.Assumptions.NONE,
            new ArrayList<>());
    for (var skill : skills) {
      assertThat(skill.damageBase()).as(skill.name()).isEqualByComparingTo("208.44");
      var sum =
          skill
              .damageBase()
              .add(skill.damageTripod() == null ? BigDecimal.ZERO : skill.damageTripod())
              .add(
                  skill.damageNodes().stream()
                      .map(CritSpeedCalculation.SkillTripod::value)
                      .reduce(BigDecimal.ZERO, BigDecimal::add));
      assertThat(sum).as(skill.name()).isEqualByComparingTo(skill.damage());
    }
    assertThat(find(skills, "백").damage()).isEqualByComparingTo("300.44");
  }

  /** 켠 치명타 피해 가정 가운데 스킬별 값에 넣지 않은 것은 한 문장으로 알린다. 직업 상태 가정·분류 한정 토글은 스킬별 값에 있어 빼고 센다. */
  @Test
  void 스킬별_값에_넣지_않은_켠_가정은_한_문장으로_알린다() {
    var sources =
        List.of(
            // 바깥 가정(자기 상태·분류 한정이 아닌 이름)의 예. 지금 표에는 이런 치명타 피해 가정이 없다.
            assumed("파티 치명타 피해 가정(시험)", "18"),
            assumed("악마화 상태 가정(악마화)", "30"),
            assumed("해방 스킬 코어 3개 소모 가정(치명타 피해)(분노의 망치)", "51"),
            // 분류 한정 토글(랜스 스킬 몫)도 스킬별 값에 있어 빠진다(계산 검증 12-01).
            assumed("선봉장의 함성(진격 태세 랜스 스킬)(선봉장의 함성)", "45"));
    assertThat(CritSpeedCalculation.skillExcludedDamageNote(sources))
        .isEqualTo("켠 가정(파티 치명타 피해 가정) 치명타 피해 +18%는 스킬별 값에 넣지 않았어요.");
    assertThat(CritSpeedCalculation.skillExcludedDamageNote(List.of(sources.get(1)))).isNull();
    assertThat(CritSpeedCalculation.skillExcludedDamageNote(List.of(sources.get(3)))).isNull();
  }

  private static CritSpeedCalculation.Source assumed(String name, String value) {
    return new CritSpeedCalculation.Source(
        CritSpeedCalculation.Kind.ASSUMED,
        CritSpeedCalculation.Category.ASSUMPTION,
        CritSpeedCalculation.Axis.CRIT_DAMAGE,
        name,
        new BigDecimal(value),
        "가정");
  }

  private static CharacterLoadout.GridSlot core(
      String name, int point, CharacterLoadout.CoreOption... options) {
    return new CharacterLoadout.GridSlot(
        0,
        null,
        name,
        point,
        "고대",
        List.of(),
        new CharacterLoadout.CoreDetail("질서", 17, List.of(options), List.of()));
  }

  private static List<CritSpeedCalculation.SkillCrit> crits(
      List<CritSpeedCalculation.NodeBonus> bonuses, CharacterLoadout.Skill... skills) {
    return CritSpeedCalculation.skillCrits(
        loadout(skills),
        BigDecimal.TEN,
        new BigDecimal("100"),
        TOTAL,
        new ArrayList<>(),
        bonuses,
        CritSpeedCalculation.Assumptions.NONE,
        new ArrayList<>());
  }

  private static CritSpeedCalculation.SkillCrit find(
      List<CritSpeedCalculation.SkillCrit> skills, String name) {
    return skills.stream().filter(skill -> skill.name().equals(name)).findFirst().orElseThrow();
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
