package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CritSpeedCalculation.Assumptions;
import com.loakraken.character.domain.CritSpeedCalculation.Axis;
import com.loakraken.character.domain.CritSpeedCalculation.Category;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 직업별 치명 효과 정답표(#189). 노드 문구는 2026-10-09 공식 armory 표본(정답표 표본 캐릭터)의 형식이다. 판정은 계산 검증팀의 직업별 치명 효과 정답표를
 * 따른다.
 */
class CritEffectTableTest {
  private static final String MADNESS =
      "일반 상태에서 분노 게이지가 항상 최대치로 유지되며, 폭주 시 어둠의 힘을 이용한 광기 상태가 된다. 광기 상태에서는 공격속도 및 이동속도가 15.0%, 치명타 적중률이 30.0% 증가하며 분노 게이지가 자연소모되지 않는다.";

  @Test
  void 일치_포함_노드는_조건_문구와_관계없이_더하고_핵심_상태는_기본_켬_토글로_더하며_스킬_한정은_빼고_표에_없는_노드는_합산하지_않는다() {
    var result =
        calculate(
            "버서커",
            List.of(
                node("깨달음 1티어 광기 Lv.3", MADNESS),
                node("깨달음 2티어 분노 자극 Lv.1", "폭주 및 광기 상태에서 치명타 피해량이 3.0% 증가한다."),
                node("깨달음 1티어 혼돈 강화 Lv.3", "악마화 중 치명타 적중률이 30.0% 증가한다."),
                node("도약 1티어 관통 필살 Lv.3", "적룡필살의 돌진 공격 거리가 4.0m 증가하고, 치명타 적중률이 100.0% 증가한다."),
                node("깨달음 2티어 격노의 악장 Lv.2", "적에게 주는 치명타 피해가 8.0% 증가한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(values(result, Axis.CRIT, Category.ARK_PASSIVE)).containsExactly("광기 Lv.3=30");
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_PASSIVE))
        .containsExactly("분노 자극 Lv.1=3", "격노의 악장 Lv.2=8");
    // 데모닉 혼돈 강화 "악마화 중"은 핵심 상태라 기본 켬 토글(PM 총괄 23:24)
    assertThat(values(result, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("악마화 상태 가정(혼돈 강화 Lv.3)=30");
    assertThat(result.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.coreState() + "/" + t.on())
        .containsExactlyInAnyOrder(
            "혼돈 강화/CRIT/true/true",
            // 광기 "공격속도 및 이동속도가 15.0%"는 핵심 상태 공이속 토글(#198)
            "광기/ATTACK_SPEED/true/true",
            "광기/MOVE_SPEED/true/true");
    assertThat(result.limitations())
        .anyMatch(line -> line.contains("관통 필살 Lv.3 100%(적룡필살에만)"))
        .allSatisfy(com.loakraken.SiteNames::assertAbsent);
  }

  /** 계산 검증 10-10 01:55 환업·데니멀즈·소녀양점순 공식 코어 문구. */
  @Test
  void 직업_코어는_이름_표로_판정하고_표에_없는_치명_문구는_분류_중으로_남긴다() {
    var grid =
        new CharacterLoadout.ArkGrid(
            List.of(
                core(
                    "질서의 별 코어 : 초극뇌연격",
                    20,
                    List.of(
                        new CharacterLoadout.CoreOption(10, "오의 : 뇌호격의 피해량이 3.0% 증가한다."),
                        new CharacterLoadout.CoreOption(18, "치명타 피해량이 0.52% 증가한다."),
                        new CharacterLoadout.CoreOption(19, "치명타 피해량이 0.52% 증가한다."),
                        new CharacterLoadout.CoreOption(20, "치명타 피해량이 0.52% 증가한다."))),
                core(
                    "질서의 해 코어 : 샷건 오버로드",
                    20,
                    List.of(
                        new CharacterLoadout.CoreOption(
                            14,
                            "샷건 스킬이 적에게 적중 시 급소 노출 효과가 적용되어, 대상이 자신 및 파티원에게 받는 치명타 저항률이 5.0초 동안 10.0% 감소한다."))),
                core(
                    "질서의 해 코어 : 천둥",
                    19,
                    List.of(
                        new CharacterLoadout.CoreOption(
                            17,
                            "'운명: 천둥'을 소모하면 20.0초 간 '운명: 천둥의 가호' 효과를 획득한다. '운명: 천둥의 가호' : 자신의 치명타 적중률이 6.0% 증가하고, 이동 속도가 10.0% 증가한다."))),
                core(
                    "질서의 달 코어 : 표에 없는 코어",
                    20,
                    List.of(new CharacterLoadout.CoreOption(14, "치명타 적중률이 5.0% 증가한다.")))),
            List.of());
    var result = calculate("데빌헌터", List.of(), List.of(), grid, Assumptions.NONE);
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_GRID))
        .containsExactly("질서의 별 코어 : 초극뇌연격 20P=1.56");
    assertThat(values(result, Axis.CRIT, Category.ARK_GRID)).isEmpty();
    // 샷건 오버로드의 급소 노출은 자기 시너지 10(트라이포드 없이도) — 기본 켬(PM 총괄 #5, 11-09)
    assertThat(values(result, Axis.CRIT, Category.ASSUMPTION)).containsExactly("급소 노출 시너지(자신)=10");
    assertThat(result.toggles())
        .extracting(
            t -> t.key() + "=" + t.value().stripTrailingZeros().toPlainString() + "/" + t.on())
        .contains("급소 노출 시너지(자신)=10/true");
    assertThat(result.toggles())
        .extracting(
            t -> t.key() + "=" + t.value().stripTrailingZeros().toPlainString() + "/" + t.on())
        .contains("천둥=6/false");
    assertThat(result.limitations())
        .anyMatch(line -> line.contains("분류 중") && line.contains("질서의 달 코어 : 표에 없는 코어"));
  }

  /**
   * M40 켜기 기준 R1(계산 검증 11-22 13:36, PM 총괄 13:37): 공식 코어 문구(11-15 표본 원본)의 달성 구간 치명 효과를 기본에 더한다. '운명'
   * 상태의 치명타 적중률, "일반 스킬의"·"충격 스킬의" 치명타 피해량은 더하고, 스킬 이름이 붙은 문구(섬열란아, 연환파신권)는 스킬 한정이라 기본에 넣지 않는다.
   */
  @Test
  void 직업_코어_불완전_연소_초순환_파천격_충격파의_달성_구간_치명_효과를_기본에_더한다() {
    var sorceress =
        calculate(
            "소서리스",
            List.of(),
            List.of(),
            new CharacterLoadout.ArkGrid(
                List.of(
                    core(
                        "질서의 해 코어 : 불완전 연소",
                        20,
                        List.of(
                            new CharacterLoadout.CoreOption(
                                14,
                                "신비한 마력을 최대치까지 획득할 수 없지만, '운명' 발동 시 마력 강화 중 유지되는 '운명: 불완전 연소' 효과를 획득한다. '운명: 불완전 연소' : 치명타 적중률이 10.0% 증가하고, 종말의 날, 익스플로전, 천벌의 피해량이 125.0% 증가한다.")))),
                List.of()),
            Assumptions.NONE);
    assertThat(values(sorceress, Axis.CRIT, Category.ARK_GRID))
        .containsExactly("질서의 해 코어 : 불완전 연소 20P=10");
    assertThat(sorceress.limitations()).noneMatch(line -> line.contains("불완전 연소"));

    var battleMaster =
        calculate(
            "배틀마스터",
            List.of(),
            List.of(),
            new CharacterLoadout.ArkGrid(
                List.of(
                    core(
                        "질서의 달 코어 : 초순환",
                        20,
                        List.of(new CharacterLoadout.CoreOption(10, "일반 스킬의 치명타 피해량이 3.0% 증가한다."))),
                    core(
                        "질서의 별 코어 : 파천격",
                        20,
                        List.of(
                            new CharacterLoadout.CoreOption(
                                10, "일반 스킬이 치명타로 적중 시 적에게 주는 피해가 1.2% 증가한다."),
                            new CharacterLoadout.CoreOption(14, "섬열란아 치명타 피해량이 25.0% 증가한다."),
                            new CharacterLoadout.CoreOption(18, "일반 스킬의 치명타 피해량이 0.5% 증가한다."),
                            new CharacterLoadout.CoreOption(19, "일반 스킬의 치명타 피해량이 0.5% 증가한다."),
                            new CharacterLoadout.CoreOption(20, "일반 스킬의 치명타 피해량이 0.5% 증가한다.")))),
                List.of()),
            Assumptions.NONE);
    // 초순환 3 + 파천격 0.5 × 3 = 4.5(섬열란아 25는 스킬 한정, '치명타로 적중 시 피해'는 치명타 피해가 아님).
    assertThat(values(battleMaster, Axis.CRIT_DAMAGE, Category.ARK_GRID))
        .containsExactly("질서의 달 코어 : 초순환 20P=3", "질서의 별 코어 : 파천격 20P=1.5");
    assertThat(battleMaster.limitations())
        .noneMatch(line -> line.contains("초순환") || line.contains("파천격"));

    var infighter =
        calculate(
            "인파이터",
            List.of(),
            List.of(),
            new CharacterLoadout.ArkGrid(
                List.of(
                    core(
                        "질서의 해 코어 : 충격파",
                        20,
                        List.of(
                            new CharacterLoadout.CoreOption(
                                17,
                                "'운명: 충격파' 효과 보유 중 풍신권을 사용하면 '운명: 연파' 효과를 획득한다. '운명: 연파' : 연환파신권의 치명타 적중률이 100.0% 증가하고, 적에게 주는 피해가 50.0% 증가한다."),
                            new CharacterLoadout.CoreOption(18, "충격 스킬의 치명타 피해량이 0.4% 증가한다."),
                            new CharacterLoadout.CoreOption(19, "충격 스킬의 치명타 피해량이 0.4% 증가한다."),
                            new CharacterLoadout.CoreOption(20, "충격 스킬의 치명타 피해량이 0.4% 증가한다.")))),
                List.of()),
            Assumptions.NONE);
    assertThat(values(infighter, Axis.CRIT_DAMAGE, Category.ARK_GRID))
        .containsExactly("질서의 해 코어 : 충격파 20P=1.2");
    // 17P 연환파신권 치명타 적중률은 스킬 한정이라 기본에 넣지 않는다.
    assertThat(values(infighter, Axis.CRIT, Category.ARK_GRID)).isEmpty();
  }

  /**
   * 각성기·초각성기 줄(G1, 늘 Lv.1)은 스킬별 줄에는 나오지만 주력 스킬 치명타 적중률(가장 흔한 스킬별 값)을 고를 때는 예전처럼 빼, 목표 기준이 바뀌지 않는다.
   */
  @Test
  void 각성기_줄은_주력_스킬_치명타_적중률을_바꾸지_않는다() {
    var leveled =
        new CharacterLoadout.Skill(
            "올린 스킬",
            null,
            12,
            null,
            null,
            null,
            List.of(new CharacterLoadout.Tripod(1, 1, "강화", null, "치명타 적중률이 40.0% 증가한다.")),
            null,
            List.of(),
            CharacterLoadout.AttackType.NONE);
    var awakenings = new java.util.ArrayList<CharacterLoadout.Skill>();
    for (int i = 0; i < 3; i++)
      awakenings.add(
          new CharacterLoadout.Skill(
              "각성 " + i,
              null,
              1,
              null,
              null,
              null,
              List.of(),
              null,
              List.of(),
              CharacterLoadout.AttackType.NONE,
              null,
              List.of(),
              List.of(),
              List.of(),
              i == 0 ? 1 : 100 + i - 1));
    var only = calculate("인파이터", List.of(), List.of(leveled), null, Assumptions.NONE);
    var all = new java.util.ArrayList<CharacterLoadout.Skill>(awakenings);
    all.add(leveled);
    var with = calculate("인파이터", List.of(), all, null, Assumptions.NONE);
    assertThat(with.skills()).hasSize(4);
    assertThat(with.crit().mainSkillRate()).isEqualByComparingTo(only.crit().mainSkillRate());
    assertThat(with.crit().mainSkillCount()).isEqualTo(1);
  }

  /**
   * 충격파 17P "'운명: 연파' : 연환파신권의 치명타 적중률이 100.0% 증가"는 기본이 아니라 연환파신권 줄에만 더하고 운명 효과를 조건으로 붙인다(PM 총괄
   * 11-30 G4: 풍신권을 쓰면 얻는 스킬 운용 상태). 다른 스킬과 17P 미달 코어는 그대로.
   */
  @Test
  void 충격파_17P_연파는_연환파신권_줄에만_조건과_함께_더한다() {
    var option17 =
        new CharacterLoadout.CoreOption(
            17,
            "'운명: 충격파' 효과 보유 중 풍신권을 사용하면 '운명: 연파' 효과를 획득한다. '운명: 연파' : 연환파신권의 치명타 적중률이 100.0% 증가하고, 적에게 주는 피해가 50.0% 증가한다.");
    var skills =
        List.of(
            new CharacterLoadout.Skill(
                "연환파신권",
                null,
                12,
                null,
                null,
                null,
                List.of(),
                null,
                List.of(),
                CharacterLoadout.AttackType.NONE),
            new CharacterLoadout.Skill(
                "풍신권",
                null,
                12,
                null,
                null,
                null,
                List.of(),
                null,
                List.of(),
                CharacterLoadout.AttackType.NONE));
    var reached =
        calculate(
            "인파이터",
            List.of(),
            skills,
            new CharacterLoadout.ArkGrid(
                List.of(core("질서의 해 코어 : 충격파", 17, List.of(option17))), List.of()),
            Assumptions.NONE);
    var chain =
        reached.skills().stream().filter(s -> s.name().equals("연환파신권")).findFirst().orElseThrow();
    var wind =
        reached.skills().stream().filter(s -> s.name().equals("풍신권")).findFirst().orElseThrow();
    assertThat(chain.node()).isEqualByComparingTo("100");
    assertThat(chain.total().subtract(wind.total())).isEqualByComparingTo("100");
    assertThat(chain.nodes())
        .singleElement()
        .satisfies(
            node -> {
              assertThat(node.name()).isEqualTo("질서의 해 코어 : 충격파 17P");
              assertThat(node.condition()).isEqualTo("'운명: 연파' 효과 중");
            });
    assertThat(wind.node()).isZero();
    // 기본(전체) 치명타 적중률에는 넣지 않는다.
    assertThat(values(reached, Axis.CRIT, Category.ARK_GRID)).isEmpty();

    var below =
        calculate(
            "인파이터",
            List.of(),
            skills,
            new CharacterLoadout.ArkGrid(
                List.of(core("질서의 해 코어 : 충격파", 16, List.of(option17))), List.of()),
            Assumptions.NONE);
    assertThat(below.skills()).allSatisfy(skill -> assertThat(skill.node()).isZero());
  }

  /**
   * M40 R6(계산 검증 11-22, 소울이터 11-15 표본 원본): 달성한 직업 코어 '망자의 발걸음' 20P의 "'운명: 데스 스텝' : 이동 속도가 5.0%
   * 증가한다."를 다른 '운명' 공이속 상태처럼 기본 켬 가정 토글로 센다(이동 속도만).
   */
  @Test
  void 소울이터_망자의_발걸음_운명_데스_스텝_이동_속도를_가정_토글로_센다() {
    var result =
        calculate(
            "소울이터",
            List.of(),
            List.of(),
            new CharacterLoadout.ArkGrid(
                List.of(
                    core(
                        "질서의 해 코어 : 망자의 발걸음",
                        20,
                        List.of(
                            new CharacterLoadout.CoreOption(
                                14,
                                "'운명' 발동 시 망자 스킬의 재사용 대기시간이 50% 감소하고 10.0초 동안 '운명: 데스 스텝' 효과를 획득한다. '운명: 데스 스텝' : 이동 속도가 5.0% 증가한다.")))),
                List.of()),
            Assumptions.NONE);
    assertThat(values(result, Axis.MOVE_SPEED, Category.ASSUMPTION))
        .containsExactly("운명: 데스 스텝 유지 가정(질서의 해 코어 : 망자의 발걸음)=5");
    assertThat(values(result, Axis.ATTACK_SPEED, Category.ASSUMPTION)).isEmpty();
    assertThat(result.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .contains("운명: 데스 스텝 유지 가정/MOVE_SPEED/true")
        .noneMatch(line -> line.startsWith("운명: 데스 스텝 유지 가정/ATTACK_SPEED"));
  }

  /** M40 R3(PM 총괄 11-22 13:37): '일반 스킬에만' 치명타 피해(치명적인 체술·할버드의 대가)는 비교 기준처럼 합계에 넣는다(전술 훈련과 같게). */
  @Test
  void 일반_스킬의_치명타_피해_노드는_합계에_넣는다() {
    var result =
        calculate(
            "배틀마스터",
            List.of(
                node("깨달음 1티어 치명적인 체술 Lv.3", "일반 스킬의 치명타 피해량이 6.0% 증가한다."),
                node("깨달음 2티어 할버드의 대가 Lv.1", "일반 스킬의 치명타 피해량이 4.0% 증가한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_PASSIVE))
        .containsExactly("치명적인 체술 Lv.3=6", "할버드의 대가 Lv.1=4");
    assertThat(result.limitations()).noneMatch(line -> line.contains("일반 스킬에만"));
  }

  /** #198 재대조(계산 검증 10-10 02:10) c02·c09·c10·스카우터 공식 문구. */
  @Test
  void 공이속_직업_버프_공용_코어_트라이포드와_자신의_이동속도를_읽는다() {
    var slayer = calculate("슬레이어", List.of(), List.of(), null, Assumptions.NONE);
    // 신속 1.32 + 폭주 20(치명 폭주와 같은 토글)
    assertThat(slayer.speed().attack().total()).isEqualByComparingTo("21.32");
    assertThat(slayer.toggles())
        .extracting(t -> t.key() + "/" + t.axis())
        .contains("폭주 상태 가정/CRIT", "폭주 상태 가정/ATTACK_SPEED", "폭주 상태 가정/MOVE_SPEED");

    var grid =
        new CharacterLoadout.ArkGrid(
            List.of(
                core(
                    "혼돈의 해 코어 : 재빠른 공격",
                    20,
                    List.of(
                        new CharacterLoadout.CoreOption(10, "공격 속도가 1.00% 증가한다."),
                        new CharacterLoadout.CoreOption(
                            17, "공격 속도가 3.00% 증가하고, 치명타 피해가 5.60% 증가한다.")))),
            List.of());
    var core = calculate("블레이드", List.of(), List.of(), grid, Assumptions.NONE);
    assertThat(values(core, Axis.ATTACK_SPEED, Category.ARK_GRID))
        .containsExactly("혼돈의 해 코어 : 재빠른 공격 20P=4");

    var nimble =
        new CharacterLoadout.Skill(
            "기동 타격",
            null,
            12,
            null,
            null,
            null,
            List.of(
                new CharacterLoadout.Tripod(
                    1, 2, "날렵함", null, "구르기 이후 8.0초 동안 공격 속도와 이동 속도가 19.2% 증가한다."),
                new CharacterLoadout.Tripod(2, 1, "표에 없는 트라이포드", null, "공격 속도가 5.0% 증가한다.")),
            null,
            List.of(),
            CharacterLoadout.AttackType.NONE);
    var drone =
        node(
            "깨달음 1티어 아르데타인의 기술 Lv.3",
            "배터리 최대량이 20.0% 증가하고 진화된 드론 전투 기술을 적용하여 드론의 이동속도가 증가한다. 또한 드론이 부착된 상태에서 자신의 이동속도가 10.0% 증가한다.");
    var gunner = calculate("스카우터", List.of(drone), List.of(nimble), null, Assumptions.NONE);
    // 날렵함은 트라이포드 버프 가정이라 기본 끔(10-10 18:26) → 신속 1.32만
    assertThat(gunner.speed().attack().total()).isEqualByComparingTo("1.32");
    // 이동 속도: 신속 1.32 + 드론 부착 10(자신의 이동속도, 핵심 상태라 기본 켬)
    assertThat(gunner.speed().move().total()).isEqualByComparingTo("11.32");
    assertThat(gunner.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .contains("날렵함/ATTACK_SPEED/false", "아르데타인의 기술/MOVE_SPEED/true");
    assertThat(gunner.limitations()).anyMatch(line -> line.contains("기동 타격 - 표에 없는 트라이포드(분류 중)"));
  }

  /** #203 재대조(10-10): 속공 준비 "공격 속도가 4.0초 간 30.0%"는 토글로 읽고, 고독한 기사 이속 −10은 비교 기준 두 곳 모두 제외라 기본 끔. */
  @Test
  void 지속_시간이_낀_공이속_문구를_읽고_고독한_기사는_기본_끔이다() {
    var quick =
        new CharacterLoadout.Skill(
            "마운틴 크래쉬",
            null,
            12,
            null,
            null,
            null,
            List.of(
                new CharacterLoadout.Tripod(
                    1, 2, "속공 준비", null, "스킬 사용 시 공격 속도가 4.0초 간 30.0% 증가한다.")),
            null,
            List.of(),
            CharacterLoadout.AttackType.NONE);
    var knight = node("깨달음 1티어 고독한 기사 Lv.3", "Z 스킬이 진격 태세 스킬로 변경된다. 진격 태세 동안 이동속도가 10.0% 감소한다.");
    var result = calculate("워로드", List.of(knight), List.of(quick), null, Assumptions.NONE);
    assertThat(result.toggles())
        .extracting(
            t ->
                t.key()
                    + "/"
                    + t.axis()
                    + "="
                    + t.value().stripTrailingZeros().toPlainString()
                    + "/"
                    + t.on())
        .contains("속공 준비/ATTACK_SPEED=30/false", "고독한 기사/MOVE_SPEED=-10/false");
    // 신속 1.32만
    assertThat(result.speed().attack().total()).isEqualByComparingTo("1.32");
    assertThat(result.speed().move().total()).isEqualByComparingTo("1.32");
  }

  /**
   * PM-백엔드 10-10 01:46 P1: 켠 상황 조건 토글도 스킬별 치명타 적중률에 들어간다. 연가공법은 공식 분류 '[난무 스킬]' 스킬에만(PM 총괄 11-16
   * D3, 계산 검증 비교 기준) — 집중 스킬은 그대로.
   */
  @Test
  void 켠_치명타_적중률_토글은_그_효과가_붙는_스킬별_값에도_들어간다() {
    var nodes =
        List.of(
            node(
                "깨달음 4티어 연가비기 Lv.3",
                "연가비기 사용 시 연가공법을 발동시켜 16.0초 동안 치명타 적중률이 20.0% 증가하며, 적중 시 최대 마나의 15.0%를 즉시 회복한다."));
    var skills = List.of(categorized("반월섬", "난무 스킬"), categorized("적룡포", "집중 스킬"));
    var off = calculate("창술사", nodes, skills, null, Assumptions.NONE);
    var on =
        calculate(
            "창술사",
            nodes,
            skills,
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("연가비기", true)));
    assertThat(skill(on, "반월섬").total())
        .isEqualByComparingTo(skill(off, "반월섬").total().add(new BigDecimal("20")));
    assertThat(skill(on, "적룡포").total()).isEqualByComparingTo(skill(off, "적룡포").total());
    assertThat(on.crit().totalRate())
        .isEqualByComparingTo(off.crit().totalRate().add(new BigDecimal("20")));
  }

  /** PHNTM 팔찌(2026-10-10 공식 문구): 적중 시 8초 효과는 상황 조건이라 기본 끔. */
  @Test
  void 팔찌_적중_시_8초_치명_저항_감소는_기본_끔_토글이다() {
    var bracelet =
        new CharacterLoadout.Equipment(
            "팔찌",
            "팔찌",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                null,
                null,
                4,
                null,
                List.of(),
                List.of(),
                List.of(),
                List.of(
                    new CharacterLoadout.BraceletEffect(
                        "몬스터에게 공격 적중 시 8초 동안 대상의 치명타 저항을 2.5% 감소시킨다.", null),
                    new CharacterLoadout.BraceletEffect(
                        "몬스터에게 공격 적중 시 8초 동안 대상의 치명타 피해 저항을 3.6% 감소시킨다.", null))));
    var profile =
        new CharacterProfile(
            "표본", "카단", "홀리나이트", 70, null, null, null, null, null, null, List.of());
    var loadout = new CharacterLoadout(List.of(bracelet), null, null, null, null, null);
    var off = CritSpeedCalculation.calculate(profile, loadout, Assumptions.NONE);
    assertThat(off.crit().totalRate()).isEqualByComparingTo("0");
    assertThat(off.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .containsExactly("팔찌 치명타 저항 감소/CRIT/false", "팔찌 치명타 피해 저항 감소/CRIT_DAMAGE/false");
    var on =
        CritSpeedCalculation.calculate(
            profile,
            loadout,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("팔찌 치명타 저항 감소", true)));
    assertThat(on.crit().totalRate()).isEqualByComparingTo("2.5");
  }

  /**
   * 소서리스 마력 해방(PM 총괄 11-16 치적·공속 표 C): 점화의 불씨·발화는 비교 기준이 보이는 수치(합계·주력기·스킬별)에 더하지 않아 기본 끔 토글이고, 켜면
   * 치명타 적중률 30·치명타 피해 55를 더한다.
   */
  @Test
  void 소서리스_마력_해방_효과는_기본_끔이고_켜면_더한다() {
    var nodes =
        List.of(
            node("깨달음 1티어 점화의 불씨 Lv.3", "마력 해방 중 치명타 적중률이 30.0% 증가한다."),
            node("깨달음 2티어 발화 Lv.3", "마력 해방 중 무력화 피해량이 20.0% 증가하고, 치명타 피해가 55.0% 증가한다."));
    var off = calculate("소서리스", nodes, List.of(), null, Assumptions.NONE);
    assertThat(values(off, Axis.CRIT, Category.ARK_PASSIVE)).isEmpty();
    assertThat(values(off, Axis.CRIT, Category.ASSUMPTION)).isEmpty();
    assertThat(values(off, Axis.CRIT_DAMAGE, Category.ARK_PASSIVE)).isEmpty();
    assertThat(values(off, Axis.CRIT_DAMAGE, Category.ASSUMPTION)).isEmpty();
    assertThat(off.toggles())
        .extracting(
            t -> t.key() + "=" + t.value().stripTrailingZeros().toPlainString() + "/" + t.on())
        .containsExactlyInAnyOrder("점화의 불씨=30/false", "발화 치명타 피해=55/false");
    var on =
        calculate(
            "소서리스",
            nodes,
            List.of(),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("점화의 불씨", true, "발화 치명타 피해", true)));
    assertThat(values(on, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("마력 해방 상태 가정(점화의 불씨 Lv.3)=30");
    assertThat(values(on, Axis.CRIT_DAMAGE, Category.ASSUMPTION))
        .containsExactly("마력 해방 상태 가정(치명타 피해)(발화 Lv.3)=55");
    // 켜면 합계에 30이 더해진다(표본 프로필의 치명 스탯 몫은 그대로).
    assertThat(on.crit().totalRate())
        .isEqualByComparingTo(off.crit().totalRate().add(new BigDecimal("30")));
  }

  @Test
  void 상황_조건_효과는_기본_끔이고_요청_토글로_켠다() {
    var nodes =
        List.of(
            node(
                "깨달음 4티어 연가비기 Lv.3",
                "연가비기 사용 시 연가공법을 발동시켜 16.0초 동안 치명타 적중률이 20.0% 증가하며, 적중 시 최대 마나의 15.0%를 즉시 회복한다."),
            node(
                "깨달음 3티어 단련 Lv.2",
                "우산 스킬 사용 후 치명타 적중률이 8.0초간 2.0% 증가하고, 기상 스킬 사용 후 치명타 피해량이 8.0초간 8.0% 증가한다. 단, 두 효과는 동시에 적용되지 않는다."),
            node(
                "깨달음 3티어 전술 훈련 Lv.1",
                "일반 스킬의 치명타 적중률이 0.8% 증가하며, 방어 태세 중에는 1.6% 증가한다. 전장의 방패 치명타 적중률이 1.6% 증가한다."),
            node(
                "깨달음 2티어 피스메이커 - 샷건 Lv.3",
                "샷건 스탠스로 변경 시 치명타 적중률이 10.0%, 적에게 주는 피해가 28.0% 증가하는 효과를 9초동안 획득한다."));
    var off = calculate("워로드", nodes, List.of(), null, Assumptions.NONE);
    // 전술 훈련은 "일반 스킬 0.8"을 기본으로 읽는다(방어 태세 1.6이 아님).
    assertThat(values(off, Axis.CRIT, Category.ARK_PASSIVE)).containsExactly("전술 훈련 Lv.1=0.8");
    assertThat(values(off, Axis.CRIT, Category.ASSUMPTION)).isEmpty();
    assertThat(off.toggles())
        .extracting(
            t -> t.key() + "=" + t.value().stripTrailingZeros().toPlainString() + "/" + t.on())
        .containsExactlyInAnyOrder(
            "연가비기=20/false",
            "단련=2/false",
            "단련 치명타 피해=8/false",
            "전술 훈련=0.8/false",
            "피스메이커 - 샷건=10/false");
    var on =
        calculate(
            "워로드",
            nodes,
            List.of(),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("연가비기", true, "전술 훈련", true, "단련 치명타 피해", true)));
    assertThat(values(on, Axis.CRIT, Category.ASSUMPTION))
        .containsExactlyInAnyOrder("연가공법 16초 유지 가정(연가비기 Lv.3)=20", "방어 태세 가정(전술 훈련 Lv.1)=0.8");
    assertThat(values(on, Axis.CRIT_DAMAGE, Category.ASSUMPTION))
        .containsExactly("기상 스킬 사용 후 8초 가정(단련 Lv.2)=8");
    assertThat(on.toggles())
        .filteredOn(t -> t.key().equals("단련 치명타 피해"))
        .extracting(CritSpeedCalculation.ToggleState::axis)
        .containsExactly(Axis.CRIT_DAMAGE);
    // 단련 두 효과는 "동시에 적용되지 않는다" → 둘 다 켜면 치명타 적중률 쪽만 적용한다.
    var both =
        calculate(
            "기상술사",
            nodes,
            List.of(),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("단련", true, "단련 치명타 피해", true)));
    assertThat(values(both, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("우산 스킬 사용 후 8초 가정(단련 Lv.2)=2");
    assertThat(values(both, Axis.CRIT_DAMAGE, Category.ASSUMPTION)).isEmpty();
    assertThat(both.toggles())
        .extracting(t -> t.key() + "/" + t.on())
        .contains("단련/true", "단련 치명타 피해/false");
    assertThat(both.limitations()).anyMatch(line -> line.contains("동시에 적용되지 않아 끔"));
    // 치명타 피해 토글은 스킬별 치명타 적중률 기본에 더하지 않는다.
    var damageOnly =
        calculate(
            "기상술사",
            nodes,
            List.of(categorized("우산", "일반 스킬")),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("단련 치명타 피해", true)));
    assertThat(skill(damageOnly, "우산").base())
        .isEqualByComparingTo(damageOnly.crit().observedRate());
  }

  /** 디스트로이어 코어 노드(표 고치기 A, PM 총괄 11-16): 비교 기준은 합계에 넣는다 → 기본 켬 토글, 코어 3개 소모 가정(스킬 한정 알림). */
  @Test
  void 디스트로이어_코어_노드는_기본_켬_토글로_코어_3개만큼_합계에_더한다() {
    var nodes =
        List.of(
            node("깨달음 2티어 날카로운 해머 Lv.3", "해방 스킬 사용 중 소모한 코어 당 치명타 적중률이 6.0% 증가한다."),
            node("깨달음 3티어 분노의 망치 Lv.3", "해방 스킬 사용 시 소모한 코어 당 치명타 피해가 17.0% 증가한다."));
    var skills =
        List.of(
            categorized("풀 스윙", "해방 스킬"),
            categorized("헤비 크러쉬", "집속 스킬"),
            categorized("옛 캐시", null));
    var result = calculate("디스트로이어", nodes, skills, null, Assumptions.NONE);
    assertThat(values(result, Axis.CRIT, Category.ARK_PASSIVE)).isEmpty();
    assertThat(values(result, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("해방 스킬 코어 3개 소모 가정(날카로운 해머 Lv.3)=18");
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ASSUMPTION))
        .containsExactly("해방 스킬 코어 3개 소모 가정(치명타 피해)(분노의 망치 Lv.3)=51");
    assertThat(result.toggles())
        .extracting(
            t ->
                t.key()
                    + "="
                    + t.value().stripTrailingZeros().toPlainString()
                    + "/"
                    + t.on()
                    + "/"
                    + t.skillLimited())
        .containsExactlyInAnyOrder("날카로운 해머=18/true/true", "분노의 망치=51/true/true");
    // 끄면 더하지 않는다.
    var off =
        calculate(
            "디스트로이어",
            nodes,
            skills,
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("날카로운 해머", false, "분노의 망치", false)));
    assertThat(result.crit().totalRate())
        .isEqualByComparingTo(off.crit().totalRate().add(new BigDecimal("18")));
    assertThat(values(off, Axis.CRIT_DAMAGE, Category.ASSUMPTION)).isEmpty();
    // 비교 기준 주력기에도 들어간다(계산 검증 11-16: 디스트로이어 주력 99.22).
    assertThat(result.crit().mainSkillRate())
        .isEqualByComparingTo(off.crit().mainSkillRate().add(new BigDecimal("18")));
    // 스킬별로는 '[해방 스킬]'에만(코드 리뷰 #979 P2 재실행): 풀 스윙 +18·+51, 헤비 크러쉬·분류 없는 옛 캐시는 그대로.
    assertThat(skill(result, "풀 스윙").total())
        .isEqualByComparingTo(skill(off, "풀 스윙").total().add(new BigDecimal("18")));
    assertThat(skill(result, "풀 스윙").damage())
        .isEqualByComparingTo(skill(off, "풀 스윙").damage().add(new BigDecimal("51")));
    for (var name : List.of("헤비 크러쉬", "옛 캐시")) {
      assertThat(skill(result, name).total())
          .as(name)
          .isEqualByComparingTo(skill(off, name).total());
      assertThat(skill(result, name).damage())
          .as(name)
          .isEqualByComparingTo(skill(off, name).damage());
    }
  }

  private static CharacterLoadout.Skill categorized(String name, String category) {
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
        CharacterLoadout.AttackType.NONE,
        category);
  }

  private static final String FOOTSTEPS =
      "혼돈 상태일 때 피니쉬 스텝의 적에게 주는 피해가 28.0% 증가하고 백어택 적중 시 추가로 치명타 적중률이 20.0% 증가한다.";

  @Test
  void 스킬_한정_노드는_기본에서_빼고_그_스킬의_스킬별_치적에만_더한다() {
    var nodes =
        List.of(
            node("도약 2티어 관통 필살 Lv.3", "적룡필살의 돌진 공격 거리가 4.0m 증가하고, 치명타 적중률이 100.0% 증가한다."),
            node("깨달음 2티어 암살자의 발자취 Lv.3", FOOTSTEPS));
    var skills =
        List.of(
            attack("적룡필살", CharacterLoadout.AttackType.NONE),
            attack("쉐도우 닷", CharacterLoadout.AttackType.BACK_ATTACK),
            attack("디스토션", CharacterLoadout.AttackType.NONE));
    var on = calculate("리퍼", nodes, skills, null, Assumptions.NONE);
    var off =
        calculate(
            "리퍼",
            nodes,
            skills,
            null,
            new Assumptions(false, false, 0, null, null, null, null, null, false));
    // 기본 치적에는 들어가지 않는다.
    assertThat(values(on, Axis.CRIT, Category.ARK_PASSIVE)).isEmpty();
    assertThat(on.crit().totalRate()).isEqualByComparingTo(off.crit().totalRate());
    var base = on.crit().observedRate();
    assertThat(skill(on, "적룡필살").total()).isEqualByComparingTo(base.add(new BigDecimal("100")));
    // 암살자의 발자취는 백 어택 스킬에만, 직업 상태 가정과 함께 켜고 끈다.
    assertThat(skill(on, "쉐도우 닷").total()).isEqualByComparingTo(base.add(new BigDecimal("30")));
    assertThat(skill(on, "쉐도우 닷").nodes())
        .extracting(CritSpeedCalculation.SkillTripod::name)
        .containsExactly("암살자의 발자취 Lv.3");
    assertThat(skill(off, "쉐도우 닷").total()).isEqualByComparingTo(base.add(BigDecimal.TEN));
    assertThat(skill(on, "디스토션").total()).isEqualByComparingTo(base);
    assertThat(on.limitations())
        .anyMatch(line -> line.contains("암살자의 발자취 Lv.3 20%(백 어택 스킬에만)"))
        .noneMatch(line -> line.contains("분류 중"));
    // 직업 상태 가정을 끄면 스킬별 값에도 넣지 않았다고 붙인다(계산 검증 #1485).
    assertThat(off.limitations())
        .anyMatch(line -> line.contains("암살자의 발자취 Lv.3 20%(백 어택 스킬에만, 직업 상태 가정을 꺼서 넣지 않음)"));
  }

  private static CritSpeedCalculation.SkillCrit skill(
      CritSpeedCalculation.Result result, String name) {
    return result.skills().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
  }

  private static CharacterLoadout.Skill attack(String name, CharacterLoadout.AttackType type) {
    return new CharacterLoadout.Skill(
        name, null, 12, null, null, null, List.of(), null, List.of(), type);
  }

  /**
   * 표 고치기 A+B(PM 총괄 11-16, 계산 검증 출처 표): 비교 기준이 합계에 넣는 스킬·트라이포드·노드 자기 시너지는 기본 켬이고, 원문에 그
   * 스킬·트라이포드·노드가 있을 때만.
   */
  @Test
  void 비교_기준이_합계에_넣는_자기_시너지는_원문에_있을_때만_기본_켬으로_더한다() {
    var lance = calculate("창술사", List.of(), List.of(skill("청룡진")), null, Assumptions.NONE);
    assertThat(values(lance, Axis.CRIT, Category.ASSUMPTION)).containsExactly("청룡진 연가공법 유지 가정=20");
    // 연가공법은 합계에 넣고 스킬별로는 '[난무 스킬]'에만(비교 기준 창술사: 집중 스킬 119.22 그대로, 난무 스킬 +20, 계산 검증 11-16).
    var lanceSkills =
        List.of(
            skill("청룡진"),
            categorized("반월섬", "난무 스킬"),
            categorized("적룡포", "집중 스킬"),
            categorized("유성강천", "집중 스킬"));
    var lanceOn = calculate("창술사", List.of(), lanceSkills, null, Assumptions.NONE);
    var lanceOff = calculate("창술사", List.of(), lanceSkills, null, toggle("청룡진 연가공법 유지 가정", false));
    assertThat(lanceOn.crit().totalRate())
        .isEqualByComparingTo(lanceOff.crit().totalRate().add(new BigDecimal("20")));
    assertThat(skill(lanceOn, "반월섬").total())
        .isEqualByComparingTo(skill(lanceOff, "반월섬").total().add(new BigDecimal("20")));
    assertThat(skill(lanceOn, "적룡포").total()).isEqualByComparingTo(skill(lanceOff, "적룡포").total());
    // 주력(가장 많은 스킬 값)은 집중 스킬 쪽이라 그대로.
    assertThat(lanceOn.crit().mainSkillRate())
        .isEqualByComparingTo(lanceOff.crit().mainSkillRate());
    // 연가비기 토글(같은 연가공법)을 켜도 같다: 합계 +20 한 번, 스킬별로는 난무 스킬에만(코드 리뷰 #979 P2 후속).
    var yeongaNodes =
        List.of(
            node(
                "깨달음 4티어 연가비기 Lv.3",
                "연가비기 사용 시 연가공법을 발동시켜 16.0초 동안 치명타 적중률이 20.0% 증가하며, 적중 시 최대 마나의 15.0%를 즉시 회복한다."));
    var yeonga = calculate("창술사", yeongaNodes, lanceSkills, null, toggle("연가비기", true));
    assertThat(yeonga.crit().totalRate())
        .isEqualByComparingTo(lanceOff.crit().totalRate().add(new BigDecimal("20")));
    assertThat(skill(yeonga, "적룡포").total()).isEqualByComparingTo(skill(lanceOff, "적룡포").total());
    assertThat(skill(yeonga, "반월섬").total())
        .isEqualByComparingTo(skill(lanceOff, "반월섬").total().add(new BigDecimal("20")));
    assertThat(yeonga.crit().mainSkillRate()).isEqualByComparingTo(lanceOff.crit().mainSkillRate());
    assertThat(
            values(
                calculate("창술사", List.of(), List.of(), null, Assumptions.NONE),
                Axis.CRIT,
                Category.ASSUMPTION))
        .isEmpty();
    // 연가비기 토글(같은 연가공법 +20)을 켜면 청룡진 가정은 꺼져 두 번 세지 않는다(코드 리뷰 #979 P2).
    var both =
        calculate(
            "창술사",
            List.of(
                node(
                    "깨달음 4티어 연가비기 Lv.3",
                    "연가비기 사용 시 연가공법을 발동시켜 16.0초 동안 치명타 적중률이 20.0% 증가하며, 적중 시 최대 마나의 15.0%를 즉시 회복한다.")),
            List.of(skill("청룡진")),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("연가비기", true)));
    assertThat(values(both, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("연가공법 16초 유지 가정(연가비기 Lv.3)=20");
    // 다크니스 엣지는 트라이포드 문구의 '최대 X%'를 읽는다(2026-11-15 공식 원문, 최대 레벨). 문구가 없으면 고정값으로 채우지 않는다(코드 리뷰 #979 P2
    // 재실행).
    var arcanaSkill =
        new CharacterLoadout.Skill(
            "스트림 오브 엣지",
            null,
            12,
            null,
            null,
            null,
            List.of(
                new CharacterLoadout.Tripod(
                    1,
                    1,
                    "다크니스 엣지",
                    null,
                    "[암] 속성으로 변경되고, 적중 시 마다 아르카나의 치명타 적중률이 3.0초간 5.5% 씩 최대 27.6% 까지 증가한다.")),
            null,
            List.of(),
            null);
    var arcana = calculate("아르카나", List.of(), List.of(arcanaSkill), null, Assumptions.NONE);
    assertThat(values(arcana, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("다크니스 엣지 최대 중첩 가정=27.6");
    assertThat(
            values(
                calculate(
                    "아르카나",
                    List.of(),
                    List.of(skill("스트림 오브 엣지", "다크니스 엣지")),
                    null,
                    Assumptions.NONE),
                Axis.CRIT,
                Category.ASSUMPTION))
        .isEmpty();
    var soul =
        calculate("소울이터", List.of(), List.of(skill("아스타로스", "데런의 족쇄")), null, Assumptions.NONE);
    assertThat(values(soul, Axis.CRIT, Category.ASSUMPTION)).containsExactly("데런의 족쇄 버프 가정=20");
    var summoner =
        calculate(
            "서머너",
            List.of(node("깨달음 3티어 고대의 힘 Lv.3", "일반 및 고대의 정령 스킬의 치명타 적중률이 16.0% 증가한다.")),
            List.of(skill("슈르디", "빛의 성장"), categorized("마력의 질주", "일반 스킬")),
            null,
            Assumptions.NONE);
    assertThat(values(summoner, Axis.CRIT, Category.ASSUMPTION))
        .containsExactlyInAnyOrder("고대의 힘(일반·고대의 정령 스킬)(고대의 힘 Lv.3)=16", "빛의 성장 버프 상시 유지 가정=11.8");
    // 고대의 힘은 스킬별로 일반 스킬에 더한다(비교 기준 서머너 스킬 92.41, 계산 검증 #979).
    var summonerOff =
        calculate(
            "서머너",
            List.of(node("깨달음 3티어 고대의 힘 Lv.3", "일반 및 고대의 정령 스킬의 치명타 적중률이 16.0% 증가한다.")),
            List.of(skill("슈르디", "빛의 성장"), categorized("마력의 질주", "일반 스킬")),
            null,
            toggle("고대의 힘", false));
    assertThat(skill(summoner, "마력의 질주").total())
        .isEqualByComparingTo(skill(summonerOff, "마력의 질주").total().add(new BigDecimal("16")));
    // 노드 문구('일반 및 고대의 정령 스킬')대로 [고대의 정령] 스킬에도 더한다. [소환 스킬]은 아니다(비교 기준과 다른 점,
    // 공식 문구 우선, PM 총괄 11-19). 합계는 그대로다.
    var ancientNodes = List.of(node("깨달음 3티어 고대의 힘 Lv.3", "일반 및 고대의 정령 스킬의 치명타 적중률이 16.0% 증가한다."));
    var ancientSkills =
        List.of(
            skill("슈르디", "빛의 성장"),
            categorized("마력의 질주", "일반 스킬"),
            categorized("정령 스킬", "고대의 정령"),
            categorized("소환 스킬", "소환 스킬"));
    var ancientOn = calculate("서머너", ancientNodes, ancientSkills, null, Assumptions.NONE);
    var ancientOff = calculate("서머너", ancientNodes, ancientSkills, null, toggle("고대의 힘", false));
    assertThat(skill(ancientOn, "정령 스킬").total())
        .isEqualByComparingTo(skill(ancientOff, "정령 스킬").total().add(new BigDecimal("16")));
    assertThat(skill(ancientOn, "소환 스킬").total())
        .isEqualByComparingTo(skill(ancientOff, "소환 스킬").total());
    // 합계·주력은 같은 묶음에서 [고대의 정령] 스킬만 뺀 계산과 같다(PM 총괄 11-20 23:03 P3: 다른 묶음과 비교하지 않음).
    var withoutSpirit =
        calculate(
            "서머너",
            ancientNodes,
            ancientSkills.stream().filter(each -> !"정령 스킬".equals(each.name())).toList(),
            null,
            Assumptions.NONE);
    assertThat(withoutSpirit.skills()).noneMatch(each -> "정령 스킬".equals(each.name()));
    assertThat(ancientOn.crit().totalRate()).isEqualByComparingTo(withoutSpirit.crit().totalRate());
    assertThat(ancientOn.crit().mainSkillRate())
        .isEqualByComparingTo(withoutSpirit.crit().mainSkillRate());
    var spiritNodes = List.of(node("깨달음 2티어 깨어난 잠재력 Lv.3", "둔갑 스킬 치명타 적중률이 30.0% 증가한다."));
    var spirit =
        calculate(
            "환수사", spiritNodes, List.of(categorized("여우 둔갑", "둔갑 스킬")), null, Assumptions.NONE);
    assertThat(values(spirit, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("깨어난 잠재력(둔갑 스킬)(깨어난 잠재력 Lv.3)=30");
    // 비교 기준 주력기(둔갑)에도 들어간다(환수사 주력 82.01, 계산 검증 11-16).
    var spiritOff =
        calculate(
            "환수사",
            spiritNodes,
            List.of(categorized("여우 둔갑", "둔갑 스킬")),
            null,
            toggle("깨어난 잠재력", false));
    assertThat(spirit.crit().mainSkillRate())
        .isEqualByComparingTo(spiritOff.crit().mainSkillRate().add(new BigDecimal("30")));
    // 스킬별로는 둔갑 스킬에 더한다(비교 기준 곰·둔갑 스킬 82.01, 계산 검증 #979).
    assertThat(skill(spirit, "여우 둔갑").total())
        .isEqualByComparingTo(skill(spiritOff, "여우 둔갑").total().add(new BigDecimal("30")));
  }

  @Test
  void 노드_문구에_없는_직업_버프는_직업_스킬_트라이포드로_더하고_끄면_뺀다() {
    var skills = List.of(skill("용맹의 포효", "급소 노출", "빠른 준비"), skill("뇌명각", "급소 노출", "섬뢰"));
    // 스킬·트라이포드 버프 가정은 기본 끔(중복 기능은 비교 기준 A 기준, PM 총괄 승인 10-10 18:26). 급소 노출(자신)만 기본 켬(PM 총괄 #5,
    // 11-09)
    // 용맹의 포효는 비교 기준이 합계에 넣어 기본 켬(표 고치기 B, PM 총괄 11-16).
    var defaults = calculate("배틀마스터", List.of(), skills, null, Assumptions.NONE);
    assertThat(values(defaults, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("용맹의 포효 버프 유지 가정=20", "급소 노출 시너지(자신)=10");
    assertThat(defaults.toggles())
        .extracting(t -> t.key() + "/" + t.coreState() + "/" + t.on())
        .containsExactly(
            "용맹의 포효 버프 유지 가정/true/true",
            "급소 노출 시너지(자신)/true/true",
            // 급소 노출 트라이포드가 둘 이상이면 중첩 여부를 모르니 나머지는 '가정' 토글(기본 끔)로 둔다(PM 총괄 11-09)
            "급소 노출 중복 적용 (가정)/false/false");
    var duplicate =
        calculate(
            "배틀마스터",
            List.of(),
            skills,
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("급소 노출 중복 적용 (가정)", true)));
    assertThat(values(duplicate, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("용맹의 포효 버프 유지 가정=20", "급소 노출 시너지(자신)=10", "급소 노출 중복 적용 (가정)=10");
    assertThat(duplicate.toggles())
        .filteredOn(t -> t.key().equals("급소 노출 중복 적용 (가정)"))
        .singleElement()
        .satisfies(t -> assertThat(t.text()).contains("용맹의 포효", "뇌명각"));
    var on =
        calculate(
            "배틀마스터",
            List.of(),
            skills,
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("용맹의 포효 버프 유지 가정", true, "급소 노출 시너지(자신)", true)));
    assertThat(values(on, Axis.CRIT, Category.ASSUMPTION))
        .containsExactly("용맹의 포효 버프 유지 가정=20", "급소 노출 시너지(자신)=10");
    // 아이덴티티 상태(폭주)는 기본 켬 유지
    var slayer = calculate("슬레이어", List.of(), List.of(), null, Assumptions.NONE);
    assertThat(values(slayer, Axis.CRIT, Category.ASSUMPTION)).containsExactly("폭주 상태 가정=30");
    var off =
        calculate(
            "배틀마스터",
            List.of(),
            skills,
            null,
            new Assumptions(false, false, 0, null, null, null, null, null, false));
    assertThat(values(off, Axis.CRIT, Category.ASSUMPTION)).isEmpty();
    // 레벨 1(투자 안 함) 스킬은 장착으로 보지 않는다.
    var unused =
        calculate(
            "스트라이커",
            List.of(),
            List.of(
                new CharacterLoadout.Skill(
                    "번개의 속삭임", null, 1, null, null, null, List.of(), null, List.of(), null)),
            null,
            Assumptions.NONE);
    assertThat(values(unused, Axis.CRIT, Category.ASSUMPTION)).isEmpty();
  }

  @Test
  void 공용_코어는_달성한_구간의_치명_문구를_더한다() {
    var grid =
        new CharacterLoadout.ArkGrid(
            List.of(
                core(
                    "혼돈의 해 코어 : 재빠른 공격",
                    20,
                    List.of(
                        new CharacterLoadout.CoreOption(10, "공격 속도가 1.00% 증가한다."),
                        new CharacterLoadout.CoreOption(14, "치명타 피해가 1.40% 증가한다."),
                        new CharacterLoadout.CoreOption(
                            17, "공격 속도가 3.00% 증가하고, 치명타 피해가 5.60% 증가한다."),
                        new CharacterLoadout.CoreOption(18, "치명타 피해가 0.45% 증가한다."),
                        new CharacterLoadout.CoreOption(19, "치명타 피해가 0.45% 증가한다."),
                        new CharacterLoadout.CoreOption(20, "치명타 피해가 0.45% 증가한다."))),
                core(
                    "혼돈의 달 코어 : 부수는 일격",
                    19,
                    List.of(
                        new CharacterLoadout.CoreOption(14, "치명타 적중률이 0.65% 증가한다."),
                        new CharacterLoadout.CoreOption(
                            17, "치명타 적중률이 2.60% 증가하며, 부위 파괴 공격의 재발동 대기시간이 15.0 초 감소한다."),
                        new CharacterLoadout.CoreOption(18, "치명타 적중률이 0.21% 증가한다."),
                        new CharacterLoadout.CoreOption(19, "치명타 적중률이 0.21% 증가한다."),
                        new CharacterLoadout.CoreOption(20, "치명타 적중률이 0.21% 증가한다.")))),
            List.of());
    var result = calculate("블레이드", List.of(), List.of(), grid, Assumptions.NONE);
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_GRID))
        .containsExactly("혼돈의 해 코어 : 재빠른 공격 20P=8.35");
    assertThat(values(result, Axis.CRIT, Category.ARK_GRID))
        .containsExactly("혼돈의 달 코어 : 부수는 일격 19P=3.67");
  }

  @Test
  void 기민함은_상한을_적용한_이동_공격_속도에_비율을_곱한다() {
    var result =
        calculate(
            "기상술사",
            List.of(
                node(
                    "깨달음 1티어 기민함 Lv.3",
                    "기본 공격 속도 증가량 %의 120.0% 만큼 치명타 피해량이 증가하고 기본 이동 속도 증가량 %의 30.0% 만큼 치명타 적중률이 증가한다.")),
            List.of(),
            null,
            new Assumptions(
                false, false, 0, null, null, null, new BigDecimal("50"), new BigDecimal("50")));
    // 신속 1.32 + 가정 50 → 상한 40
    assertThat(values(result, Axis.CRIT, Category.ARK_PASSIVE))
        .containsExactly("기민함(이동 속도 40%)=12");
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_PASSIVE))
        .containsExactly("기민함(공격 속도 40%)=48");
  }

  /** c09(질풍노도·질량 증가, 2026-10-09): 신속 29.25 + 질풍노도 12 - 질량 증가 10. 비교 기준 두 곳은 감소를 빼지 않고 48로 본다. */
  @Test
  void 기민함의_속도_증가량은_감소_효과를_빼지_않는다() {
    var engravings =
        new CharacterLoadout.Engravings(
            List.of(),
            List.of(),
            List.of(
                new CharacterLoadout.PassiveEngraving(
                    null, "유물", 4, "질량 증가", "공격속도가 10.00% 감소하지만, 적에게 주는 피해가 22.75% 증가한다.")));
    var result =
        calculate(
            "기상술사",
            List.of(
                node(
                    "깨달음 1티어 기민함 Lv.3",
                    "기본 공격 속도 증가량 %의 120.0% 만큼 치명타 피해량이 증가하고 기본 이동 속도 증가량 %의 30.0% 만큼 치명타 적중률이 증가한다.")),
            List.of(),
            null,
            engravings,
            new Assumptions(false, false, 0, null, null, null, new BigDecimal("39.93"), null));
    // 공격 속도 증가분: 신속 1.32 + 가정 39.93 = 41.25 → 상한 40 (질량 증가 -10은 빼지 않음)
    assertThat(values(result, Axis.CRIT_DAMAGE, Category.ARK_PASSIVE))
        .containsExactly("기민함(공격 속도 40%)=48");
  }

  /**
   * 선봉장의 함성의 스킬별 몫(계산 검증 12-01 판정): 공식 툴팁 분류 '[랜스 스킬]'인 스킬에만 +45를 노드 몫으로 '진격 태세 중' 조건과 함께 붙인다. 방패
   * 스킬('[일반 스킬]')과 분류 모르는 스킬은 그대로다. 합계는 예전처럼 245이고, 스킬별 값에 들어가므로 알림 문장에 넣지 않는다. 끄면 어디에도 없다.
   */
  @Test
  void 선봉장의_함성은_랜스_스킬에만_진격_태세_조건으로_붙는다() {
    var node =
        node(
            "깨달음 4티어 선봉장의 함성 Lv.3",
            "진격 태세 중 랜스 스킬의 치명타 피해량이 45.0% 증가한다. 전장의 창 스킬 사용 시 자신에게 '선봉장의 함성' 효과를 10.0초간 부여한다. 선봉장의 함성 : 공격속도가 10.0% 증가한다.");
    var skills =
        List.of(
            categorized("차지 스팅거", "랜스 스킬"),
            categorized("실드 차지", "일반 스킬"),
            categorized("옛 캐시", null));
    var on = calculate("워로드", List.of(node), skills, null, Assumptions.NONE);
    assertThat(on.crit().damage().total()).isEqualByComparingTo("245");
    assertThat(on.crit().damage().skillExcludedNote()).isNull();
    var lance = skillNamed(on, "차지 스팅거");
    assertThat(lance.damageNodes())
        .singleElement()
        .satisfies(
            part -> {
              assertThat(part.value()).isEqualByComparingTo("45");
              assertThat(part.condition()).isEqualTo("진격 태세 중");
            });
    assertThat(lance.damage()).isEqualByComparingTo(lance.damageBase().add(new BigDecimal("45")));
    for (var name : List.of("실드 차지", "옛 캐시")) {
      var other = skillNamed(on, name);
      assertThat(other.damageNodes()).as(name).isEmpty();
      assertThat(other.damage()).as(name).isEqualByComparingTo(other.damageBase());
    }

    var off =
        calculate(
            "워로드",
            List.of(node),
            skills,
            null,
            new Assumptions(
                false, false, 0, null, null, null, null, null, true, Map.of("선봉장의 함성", false)));
    assertThat(off.crit().damage().total()).isEqualByComparingTo("200");
    assertThat(skillNamed(off, "차지 스팅거").damageNodes()).isEmpty();
  }

  private static CritSpeedCalculation.SkillCrit skillNamed(
      CritSpeedCalculation.Result result, String name) {
    return result.skills().stream()
        .filter(skill -> skill.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /**
   * 직업 자기 시너지(#5, 계산 검증 최종 합본 11-09). 워로드 고독한 기사 빌드 '선봉장의 함성'은 진격 태세 중 랜스 스킬 한정 치명타 피해라 스킬 한정 토글(기본
   * 켬)로 합계에 넣고 축별 합으로 알린다.
   */
  @Test
  void 스킬_한정_자기_시너지는_기본_켬으로_합계에_넣고_축별_합을_낸다() {
    var node =
        node(
            "깨달음 4티어 선봉장의 함성 Lv.3",
            "진격 태세 중 랜스 스킬의 치명타 피해량이 45.0% 증가한다. 전장의 창 스킬 사용 시 자신에게 '선봉장의 함성' 효과를 10.0초간 부여한다. 선봉장의 함성 : 공격속도가 10.0% 증가한다.");
    var on = calculate("워로드", List.of(node), List.of(), null, Assumptions.NONE);
    assertThat(on.toggles())
        .extracting(
            t ->
                t.key()
                    + "/"
                    + t.axis()
                    + "/"
                    + t.coreState()
                    + "/"
                    + t.on()
                    + "/"
                    + t.value().stripTrailingZeros().toPlainString()
                    + "/"
                    + t.skillLimited())
        .contains("선봉장의 함성/CRIT_DAMAGE/true/true/45/true");
    assertThat(on.crit().damage().total()).isEqualByComparingTo("245");
    assertThat(on.crit().damage().skillLimited()).isEqualByComparingTo("45");
    assertThat(on.crit().skillLimitedRate()).isNull();
    // 함께 붙는 자기 공격 속도 +10(전장의 창 사용 후 10초)은 비교 기준이 넣지 않아 기본에서 빼고 이유를 남긴다
    assertThat(on.speed().attack().total()).isEqualByComparingTo("1.32");
    assertThat(on.limitations()).noneMatch(line -> line.contains("분류 중"));

    var off =
        calculate(
            "워로드",
            List.of(node),
            List.of(),
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("선봉장의 함성", false)));
    assertThat(off.crit().damage().total()).isEqualByComparingTo("200");
    assertThat(off.crit().damage().skillLimited()).isNull();
  }

  /**
   * 블래스터 포격 빌드 '포격 출력 강화'(포격 스킬 치명타 적중률 +40)는 스킬 한정 토글로 합계와 주력 스킬 치명타 적중률에 넣고, 끄면 필요 치명 스탯이 움직인다.
   * 포격 스킬은 전투 스킬 목록 밖(아이덴티티)이라 백 어택·트라이포드가 없으므로, 켜면 주력 스킬 값은 시트 쪽(관측 20.61 + 포격 40 = 60.61)이다(백엔드 2
   * 검토 P1). 끄더라도 그 빌드의 주력은 포격 스킬이라 시트 쪽 20.61이다. 포격 스킬은 Lv.1·트라이포드 0이라 스킬별 목록에도 없다(계산 검증 원문 확인). 같은
   * 값을 쓰는 목록 스킬 수(mainSkillCount)는 null.
   */
  @Test
  void 주력_스킬_치명타로_필요_치명_스탯을_재고_스킬_한정_치적_토글을_끄면_움직인다() {
    var node = node("깨달음 1티어 포격 출력 강화 Lv.3", "포격 스킬의 치명타 적중률이 40.0% 증가한다.");
    var skills =
        List.of(
            tripodSkill("가", CharacterLoadout.AttackType.BACK_ATTACK),
            tripodSkill("나", CharacterLoadout.AttackType.BACK_ATTACK),
            tripodSkill("다", CharacterLoadout.AttackType.NONE),
            // 원문처럼 포격 스킬은 Lv.1이라 스킬별 치명타 적중률 목록에서 빠진다
            new CharacterLoadout.Skill(
                "포격 : 시험", null, 1, null, null, null, List.of(), null, List.of(), null));
    var on = calculate("블래스터", List.of(node), skills, null, Assumptions.NONE);
    assertThat(on.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on() + "/" + t.skillLimited())
        .contains("포격 출력 강화/CRIT/true/true");
    assertThat(on.crit().totalRate()).isEqualByComparingTo("60.61");
    assertThat(on.crit().skillLimitedRate()).isEqualByComparingTo("40");
    assertThat(on.crit().mainSkillRate()).isEqualByComparingTo("60.61");
    // 목록 밖 스킬이 주력이라 같은 값을 쓰는 목록 스킬 수는 없음
    assertThat(on.crit().mainSkillCount()).isNull();
    // 필요 총량 = 올림((목표 − (주력 60.61 − 스탯 20.61)) × 27.94): 100 → 60% → 1677, 120 → 80% → 2236
    assertThat(on.crit().targets())
        .extracting(
            t -> t.key() + "=" + t.requiredCritStat() + "/" + t.requiredAdditionalCritStat())
        .containsExactly("CRIT_100=1677/1101", "BLUNT_THORN_OPTIMAL=2236/1660");

    // 백어택 가정은 목록 밖 포격 스킬에 붙지 않으니 합계(70.61)에만 넣고 주력 스킬 값에는 넣지 않는다
    var back =
        calculate(
            "블래스터",
            List.of(node),
            skills,
            null,
            new Assumptions(true, false, 0, null, null, null, null, null, true));
    assertThat(back.crit().totalRate()).isEqualByComparingTo("70.61");
    assertThat(back.crit().mainSkillRate()).isEqualByComparingTo("60.61");

    var off =
        calculate(
            "블래스터",
            List.of(node),
            skills,
            null,
            new Assumptions(
                false,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                true,
                java.util.Map.of("포격 출력 강화", false)));
    assertThat(off.crit().mainSkillRate()).isEqualByComparingTo("20.61");
    assertThat(off.crit().mainSkillCount()).isNull();
    assertThat(off.crit().skillLimitedRate()).isNull();
    // 주력 20.61은 전부 스탯 몫(스탯 % 20.61)이라 스탯 외 몫 0: 100 → 100% → 2794(+2218), 120 → 120% → 3353(+2777)
    assertThat(off.crit().targets())
        .extracting(
            t -> t.key() + "=" + t.requiredCritStat() + "/" + t.requiredAdditionalCritStat())
        .containsExactly("CRIT_100=2794/2218", "BLUNT_THORN_OPTIMAL=3353/2777");

    // 주력이 목록 밖 포격 스킬이면 스킬 목록이 비어도 시트 쪽 값을 낸다
    var noList = calculate("블래스터", List.of(node), List.of(), null, Assumptions.NONE);
    assertThat(noList.crit().mainSkillRate()).isEqualByComparingTo("60.61");

    // 그 밖에 스킬을 모르면 주력 스킬 값은 null이고 목표는 예전처럼 totalRate(20.61, 전부 스탯 몫)로 잰다: 100 → 100% → 2794
    var unknown = calculate("블래스터", List.of(), List.of(), null, Assumptions.NONE);
    assertThat(unknown.crit().mainSkillRate()).isNull();
    assertThat(unknown.crit().mainSkillCount()).isNull();
    assertThat(unknown.crit().targets().getFirst().requiredCritStat()).isEqualTo(2794);
  }

  /**
   * 계산 검증 기준 값(11-09): 치명 576(20.61%), 주력 스킬 치명타 88.71 → 필요 총량 올림(31.90 × 27.94) = 892(+316), 뭉툭한
   * 가시 120% 올림(51.90 × 27.94) = 1451(+875). 버림이면 315·874라 올림을 한 번만 한다.
   */
  @Test
  void 주력_스킬_치명타_기준_필요_치명_스탯은_계산_검증_기준값과_같다() {
    var rate = new BigDecimal("88.71");
    var nonStat = rate.subtract(new BigDecimal("20.61"));
    var crit100 =
        CritSpeedCalculation.target("CRIT_100", new BigDecimal("100"), rate, nonStat, 576, false);
    assertThat(crit100.requiredCritStat()).isEqualTo(892);
    assertThat(crit100.requiredAdditionalCritStat()).isEqualTo(316);
    var thorn =
        CritSpeedCalculation.target(
            "BLUNT_THORN_OPTIMAL", new BigDecimal("120"), rate, nonStat, 576, false);
    assertThat(thorn.requiredCritStat()).isEqualTo(1451);
    assertThat(thorn.requiredAdditionalCritStat()).isEqualTo(875);
  }

  /** 같은 값을 쓰는 스킬 수가 같으면 낮은 값을 주력으로 본다(필요 치명 스탯이 커지는 안전한 쪽). */
  @Test
  void 주력_스킬_치명타는_같은_수면_낮은_값을_고른다() {
    var result =
        calculate(
            "블래스터",
            List.of(),
            List.of(
                tripodSkill("가", CharacterLoadout.AttackType.BACK_ATTACK),
                tripodSkill("다", CharacterLoadout.AttackType.NONE)),
            null,
            Assumptions.NONE);
    assertThat(result.crit().mainSkillRate()).isEqualByComparingTo("25.01");
    assertThat(result.crit().mainSkillCount()).isEqualTo(1);
  }

  /** 주력 스킬 치명타가 목표 이상이면 추가 필요 치명은 0(음수 아님)이고 도달로 본다. */
  @Test
  void 주력_스킬_치명타가_목표_이상이면_추가_필요_치명은_0이다() {
    var result =
        calculate(
            "블래스터",
            List.of(node("깨달음 1티어 포격 출력 강화 Lv.3", "포격 스킬의 치명타 적중률이 40.0% 증가한다.")),
            List.of(
                tripodSkill("가", CharacterLoadout.AttackType.BACK_ATTACK),
                tripodSkill("나", CharacterLoadout.AttackType.BACK_ATTACK)),
            null,
            new Assumptions(false, false, 3, null, null, new BigDecimal("10"), null, null, true));
    // 시트 쪽 20.61 + 포격 40 + 시너지 30 + 기타 10 = 100.61
    assertThat(result.crit().mainSkillRate()).isEqualByComparingTo("100.61");
    var crit100 = result.crit().targets().getFirst();
    assertThat(crit100.reached()).isTrue();
    assertThat(crit100.requiredAdditionalCritStat()).isZero();
    assertThat(result.crit().targets().get(1).reached()).isFalse();
  }

  /** 주력 스킬 치명타에는 스킬별 값에 이미 있는 백어택·트라이포드 가정을 다시 더하지 않고, 시너지·펫 같은 가정은 더한다. */
  @Test
  void 주력_스킬_치명타는_백어택_트라이포드_가정을_두_번_세지_않는다() {
    var skills =
        List.of(
            tripodSkill("가", CharacterLoadout.AttackType.BACK_ATTACK),
            tripodSkill("나", CharacterLoadout.AttackType.BACK_ATTACK));
    var result =
        calculate(
            "블래스터",
            List.of(),
            skills,
            null,
            new Assumptions(true, false, 1, null, new BigDecimal("4.4"), null, null, null, true));
    // 스킬별 35.01 + 시너지 10(백어택 +10·트라이포드 4.4 가정은 스킬별 값에 이미 있음)
    assertThat(result.crit().mainSkillRate()).isEqualByComparingTo("45.01");
  }

  /**
   * 블레이드 버스트 강화 빌드의 자기 공이속은 공식 원문 줄이 없어 비교 기준 효율표 값(공격 32.79·이동 22.80)을 '가정' 토글(기본 켬)로 넣는다. 다른 블레이드
   * 빌드는 읽은 값이 없어 넣지 않는다.
   */
  @Test
  void 블레이드_버스트_강화_빌드는_공이속_가정_토글을_넣는다() {
    var burst =
        calculate(
            "블레이드",
            List.of(node("깨달음 1티어 버스트 강화 Lv.1", "블레이드 아츠가 버스트 강화로 바뀐다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(burst.toggles())
        .extracting(
            t ->
                t.key()
                    + "/"
                    + t.axis()
                    + "/"
                    + t.on()
                    + "/"
                    + t.value().stripTrailingZeros().toPlainString()
                    + "/"
                    + t.skillLimited())
        .contains("버스트 강화/ATTACK_SPEED/true/32.79/false", "버스트 강화/MOVE_SPEED/true/22.8/false");
    assertThat(burst.toggles()).anyMatch(t -> t.label().contains("가정"));
    // 신속 1.32 + 32.79 / 1.32 + 22.80
    assertThat(burst.speed().attack().total()).isEqualByComparingTo("34.11");
    assertThat(burst.speed().move().total()).isEqualByComparingTo("24.12");
    assertThat(burst.speed().attack().skillLimited()).isNull();

    var other =
        calculate(
            "블레이드",
            List.of(node("깨달음 1티어 잔재된 기운 Lv.1", "잔재된 기운을 얻는다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(other.speed().attack().total()).isEqualByComparingTo("1.32");
  }

  private static CharacterLoadout.Skill tripodSkill(String name, CharacterLoadout.AttackType type) {
    return new CharacterLoadout.Skill(
        name,
        null,
        12,
        null,
        null,
        null,
        List.of(new CharacterLoadout.Tripod(1, 1, "정밀", null, "치명타 적중률이 4.4% 증가한다.")),
        null,
        List.of(),
        type);
  }

  @Test
  void 표의_노드_이름은_레벨과_관계없이_찾는다() {
    assertThat(CritEffectTable.node("광기 Lv.3").rate()).isEqualTo(CritEffectTable.Decision.INCLUDE);
    assertThat(CritEffectTable.node("곡예사 Lv.1").damage()).isEqualTo(CritEffectTable.Decision.SKILL);
    assertThat(CritEffectTable.node("없는 노드 Lv.1")).isNull();
  }

  /**
   * '자신 및 파티원' 공이속 트라이포드(PM 총괄 11-09 규칙, 계산 검증 21:13): 선택한 트라이포드 문구가 자신 및 파티원의 공격·이동 속도를 올리면 기본 켬
   * 토글(가정 출처)로 더한다. 표본 캐릭터(11-09 공식 원문) 번개의 속삭임 '번개의 축복' +8. 자기만 콤보 적중 시 오르는 붕천퇴 '바람의 축복'은 지금처럼 상황
   * 조건(기본 끔)이다. 이름이 같아도 문구가 자신 및 파티원이면(발키리 숭고한 도약 '바람의 축복') 파티 공이속으로 본다.
   */
  @Test
  void 자신_및_파티원_공이속_트라이포드는_기본_켬_토글로_더한다() {
    var party =
        tripodSkill("번개의 속삭임", "번개의 축복", "스킬 시전 시 8.0 초간 24.0m 내 자신 및 파티원의 공격속도가 8.0% 증가한다.");
    var self =
        tripodSkill("붕천퇴", "바람의 축복", "적에게 콤보 공격 적중 시 4.0 초간 공격속도가 19.2% 증가하고 이동속도가 19.2% 증가한다.");
    var striker = calculate("스트라이커", List.of(), List.of(party, self), null, Assumptions.NONE);
    // 신속 1.32 + 번개의 축복 8
    assertThat(striker.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(striker.speed().move().total()).isEqualByComparingTo("1.32");
    assertThat(striker.toggles())
        .extracting(
            t ->
                t.key()
                    + "/"
                    + t.axis()
                    + "="
                    + t.value().stripTrailingZeros().toPlainString()
                    + "/"
                    + t.on())
        .contains("번개의 축복/ATTACK_SPEED=8/true", "바람의 축복/ATTACK_SPEED=19.2/false");
    assertThat(striker.limitations()).noneMatch(line -> line.contains("번개의 축복(분류 중)"));

    var off =
        calculate(
            "스트라이커",
            List.of(),
            List.of(party),
            null,
            new Assumptions(
                false, false, 0, null, null, null, null, null, true, Map.of("번개의 축복", false)));
    assertThat(off.speed().attack().total()).isEqualByComparingTo("1.32");

    var valkyrie =
        calculate(
            "발키리",
            List.of(),
            List.of(
                tripodSkill(
                    "숭고한 도약",
                    "바람의 축복",
                    "스킬 시전 시 8.0 초간 자신 및 24.0m 범위 내의 파티원의 공격 속도와 이동 속도가 각각 8.0% 증가한다.")),
            null,
            Assumptions.NONE);
    assertThat(valkyrie.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(valkyrie.speed().move().total()).isEqualByComparingTo("9.32");
  }

  @Test
  void 자신_및_파티원_문구는_그_문장만_파티로_읽는다() {
    // (1) 따로 있는 파티원만 오르는 문장은 자기 속도가 아니고, 적에게 거는 감소도 자기 속도가 아니다.
    var partyOnly =
        party(
            "스킬 시전 시 8.0초간 자신 및 파티원의 공격 속도가 8.0% 증가한다. 파티원의 이동 속도가 12.0% 증가한다."
                + " 적의 공격 속도와 이동 속도가 각각 10.0% 감소한다.");
    assertThat(partyOnly.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(partyOnly.speed().move().total()).isEqualByComparingTo("1.32");

    // (2) '각각 a%, b%'는 축마다 다른 값
    var each = party("8.0초간 자신 및 파티원의 공격 속도와 이동 속도가 각각 8.0%, 12.0% 증가한다.");
    assertThat(each.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(each.speed().move().total()).isEqualByComparingTo("13.32");

    // (3) 문장을 넘어 묶지 않는다: 앞 문장의 '자신 및 파티원'은 뒤 문장 공격 속도의 대상이 아니다(이름 표의 기본 끔 그대로).
    var crossed =
        calculate(
            "스트라이커",
            List.of(),
            List.of(
                tripodSkill(
                    "붕천퇴", "바람의 축복", "자신 및 파티원의 방어력이 10.0% 증가한다. 4.0초간 공격 속도가 19.2% 증가한다.")),
            null,
            Assumptions.NONE);
    assertThat(crossed.speed().attack().total()).isEqualByComparingTo("1.32");
    assertThat(crossed.toggles())
        .extracting(t -> t.key() + "/" + t.on())
        .containsExactly("바람의 축복/false");

    // (5) 공식 문구 그대로(발키리 마나의 축복): 공격 속도 값 뒤에 다른 값이 이어져도 공격 속도 +8, 마나 회복 속도는 속도가 아니다.
    var mana = party("스킬 시전 시 8.0초간 자신 및 24.0m 범위 내의 파티원의 공격 속도가 8.0%, 마나 회복 속도가 50.0% 증가한다.");
    assertThat(mana.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(mana.speed().move().total()).isEqualByComparingTo("1.32");
    assertThat(mana.toggles())
        .extracting(t -> t.label() + "/" + t.axis() + "/" + t.on())
        .containsExactly("축복(자신 및 파티원)/ATTACK_SPEED/true");

    // (4) 절 안의 줄바꿈(공식 <br>)이 있어도 읽는다.
    var lineBreak = party("스킬 시전 시 8.0초간 자신 및\n파티원의 공격속도가 8.0% 증가한다.");
    assertThat(lineBreak.speed().attack().total()).isEqualByComparingTo("9.32");
  }

  @Test
  void 자신_및_파티원_문장의_적_대상_공이속_묶음과_띄어쓰기_없는_다음_문장은_파티로_읽지_않는다() {
    // (1) 같은 문장 안 '적의 공격 속도와 이동 속도가 각각 n% 감소'는 다른 대상이다.
    var enemy =
        CritSpeedCalculation.partyTripodSpeeds(
            "자신 및 파티원의 방어력이 10.0% 증가하고, 적의 공격 속도와 이동 속도가 각각 10.0% 감소한다.");
    assertThat(enemy.found()).isFalse();
    var enemyBoth =
        CritSpeedCalculation.partyTripodSpeeds(
            "자신 및 파티원의 방어력이 10.0% 증가하고, 적의 공격 및 이동 속도가 10.0% 감소한다.");
    assertThat(enemyBoth.found()).isFalse();
    // (2) 마침표 뒤에 띄어쓰기 없이 이어진 다음 문장(태그를 지운 원문)은 다른 문장이다.
    var joined =
        CritSpeedCalculation.partyTripodSpeeds("자신 및 파티원의 방어력이 10.0% 증가한다.공격 속도가 8.0% 증가한다.");
    assertThat(joined.found()).isFalse();
    // 소수점(8.0)·거리(24.0m)는 문장 끝이 아니다.
    var decimal =
        CritSpeedCalculation.partyTripodSpeeds("8.0초간 24.0m 내 자신 및 파티원의 공격속도가 8.0% 증가한다.");
    assertThat(decimal.attack()).isEqualByComparingTo("8.0");
  }

  /**
   * 표 고치기 D(계산 검증 출처 표 11-16): 비교 기준이 합계에 넣는 직업 상태 노드의 공이속을 기본 켬으로 더한다. 공식 원문(11-15) 그대로. 브레이커 무아지경
   * 15/15(수라의 길의 같은 수라결 이동 속도는 함께 세지 않음), 가디언나이트 한계 초월 공격 15, 창술사 절정 I 15/15, 건슬링어 평화주의자 공격 16,
   * 호크아이 두 번째 동료 '자신 및 … 파티원의' 이동 8.
   */
  @Test
  void 표_고치기_D_직업_상태_노드_공이속은_기본_켬으로_더한다() {
    var breaker =
        calculate(
            "브레이커",
            List.of(
                node(
                    "깨달음 1티어 수라의 길 Lv.1",
                    "투기 : 이동속도가 15.0% 증가한다.수라 상태 : '수라결' 효과를 획득하며 이동기 스킬이 변경된다.수라결 : 진정한 수라가 되어"
                        + " 일시적으로 야성적인 기운이 몸을 감싸며 강력한 힘을 얻고 이동속도가 15.0% 증가한다."),
                node(
                    "깨달음 4티어 무아지경 Lv.3",
                    "적에게 주는 피해량이 16.0% 증가한다.수라결 기본 공격의 연속타격 시전 속도가 10.0% 증가하고, 피해량이 15.0% 증가한다."
                        + " 또한, '수라결' 효과가 강화된다.수라결 : 진정한 수라가 되어 일시적으로 야성적인 기운이 몸을 감싸며 강력한 힘을 얻고"
                        + " 공격속도 및 이동속도가 15.0% 증가한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(breaker.speed().attack().total()).isEqualByComparingTo("16.32");
    assertThat(breaker.speed().move().total()).isEqualByComparingTo("16.32");
    assertThat(breaker.toggles())
        .extracting(t -> t.key() + "/" + t.label() + "/" + t.axis() + "/" + t.on())
        .contains("무아지경/수라결 상태 가정/ATTACK_SPEED/true", "무아지경/수라결 상태 가정/MOVE_SPEED/true");
    assertThat(breaker.limitations())
        .anyMatch(line -> line.contains("수라의 길 Lv.1(수라결 이동 속도는 무아지경과 같은 효과라 함께 세지 않음)"))
        .noneMatch(line -> line.contains("무아지경 Lv.3(분류 중)"));
    var breakerOff = calculate("브레이커", breakerNodes(), List.of(), null, toggle("무아지경", false));
    assertThat(breakerOff.speed().attack().total()).isEqualByComparingTo("1.32");

    var guardian =
        calculate(
            "가디언나이트",
            List.of(
                node(
                    "깨달음 4티어 한계 초월 Lv.3",
                    "가디언 피어 사용 시 5.0초간 '초월' 상태로 전환한다.초월 상태에선 피격이상에 면역이 되며 공격 속도가 15.0% 증가하고,"
                        + " 일반 스킬 간의 연계가 빨라진다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(guardian.speed().attack().total()).isEqualByComparingTo("16.32");
    assertThat(guardian.speed().move().total()).isEqualByComparingTo("1.32");

    var lancer =
        calculate(
            "창술사",
            List.of(
                node(
                    "깨달음 1티어 절정 I Lv.3",
                    "난무 스탠스 전환 시 이동속도가 15.0% 증가하고, 집중 스탠스 전환 시 공격속도가 15.0% 증가한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(lancer.speed().attack().total()).isEqualByComparingTo("16.32");
    assertThat(lancer.speed().move().total()).isEqualByComparingTo("16.32");

    var gunslinger =
        calculate(
            "건슬링어",
            List.of(
                node(
                    "깨달음 4티어 평화주의자 Lv.3",
                    "평화주의자 : 스탠스 변경 시 공격 속도 16.0%, 치명타 적중률 15.0%, 적에게 주는 피해가 50.0% 증가하는 효과를 12.0초동안"
                        + " 획득한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(gunslinger.speed().attack().total()).isEqualByComparingTo("17.32");

    var hawkeye =
        calculate(
            "호크아이",
            List.of(
                node(
                    "깨달음 1티어 두 번째 동료 Lv.3",
                    "실버호크 MK-II 를 소환하며, 실버호크 소환 중 자신 및 24m 범위 내에 있는 파티원의 이동속도가 8.0% 증가한다.실버호크의 기본"
                        + " 공격 범위가 60% 및 유지 시간이 100.0% 증가한다.")),
            List.of(),
            null,
            Assumptions.NONE);
    assertThat(hawkeye.speed().attack().total()).isEqualByComparingTo("1.32");
    assertThat(hawkeye.speed().move().total()).isEqualByComparingTo("9.32");
    assertThat(hawkeye.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .containsExactly("두 번째 동료/MOVE_SPEED/true");
  }

  private static List<CharacterLoadout.PassiveEffect> breakerNodes() {
    return List.of(
        node(
            "깨달음 4티어 무아지경 Lv.3",
            "수라결 : 진정한 수라가 되어 일시적으로 야성적인 기운이 몸을 감싸며 강력한 힘을 얻고 공격속도 및 이동속도가 15.0% 증가한다."));
  }

  /**
   * 표 고치기 D: 자기 공이속 트라이포드는 그 스킬 한정 행의 공식 문구로 자기 속도만 읽는다(기본 켬). 퀵 스텝 '생기 흡수'의 대상 감소(−5)는 자기 속도가 아니다.
   * 바람의 속삭임 '바람의 축복'은 붕천퇴의 같은 이름 트라이포드(상황 조건, 기본 끔)와 다른 행이고 토글 key도 '스킬 - 트라이포드'.
   */
  @Test
  void 표_고치기_D_자기_공이속_트라이포드는_스킬_한정_행의_문구로_읽는다() {
    var quickStep =
        tripodSkill(
            "퀵 스텝",
            "생기 흡수",
            "스킬 시전 시 자신의 공격 속도와 이동 속도가 8.0초간 13.8% 증가하며, 공격 적중 시 적중된 대상의 공격 속도와 이동 속도가"
                + " 4.0초간 5.0% 감소한다.");
    var gunslinger = calculate("건슬링어", List.of(), List.of(quickStep), null, Assumptions.NONE);
    assertThat(gunslinger.speed().attack().total()).isEqualByComparingTo("15.12");
    assertThat(gunslinger.speed().move().total()).isEqualByComparingTo("15.12");
    assertThat(gunslinger.toggles())
        .extracting(t -> t.key() + "/" + t.label() + "/" + t.on())
        .containsOnly("퀵 스텝 - 생기 흡수/생기 흡수 8초 유지 가정/true");

    var whisper = tripodSkill("바람의 속삭임", "바람의 축복", "스킬 시전 시 자신의 공격 속도가 8.0초간 12.8% 증가한다.");
    var battleMaster = calculate("배틀마스터", List.of(), List.of(whisper), null, Assumptions.NONE);
    // 신속 1.32 + 바람의 축복 12.8 + 바람의 속삭임 스킬 버프 8(이동 16)
    assertThat(battleMaster.speed().attack().total()).isEqualByComparingTo("22.12");
    assertThat(battleMaster.speed().move().total()).isEqualByComparingTo("17.32");
    assertThat(battleMaster.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .contains("바람의 속삭임 - 바람의 축복/ATTACK_SPEED/true");
    var whisperOff =
        calculate("배틀마스터", List.of(), List.of(whisper), null, toggle("바람의 속삭임 - 바람의 축복", false));
    assertThat(whisperOff.speed().attack().total()).isEqualByComparingTo("9.32");

    var safety =
        tripodSkill(
            "스크래치 딜러",
            "안전 장치",
            "콤보 조작이 3회로 증가한다. 마지막 콤보를 사용 시 후방으로 7.0m 순간이동을 하며 스킬 사용 시 5.0초간 공격속도가 19.2% 증가하고,"
                + " 이동속도가 30.0% 증가한다.");
    var arcana = calculate("아르카나", List.of(), List.of(safety), null, Assumptions.NONE);
    assertThat(arcana.speed().attack().total()).isEqualByComparingTo("20.52");
    assertThat(arcana.speed().move().total()).isEqualByComparingTo("31.32");

    // 문구가 달라 패턴으로 읽지 못하면 일반 해석으로 더하지 않고 분류 중으로 남긴다.
    var changed =
        calculate(
            "건슬링어",
            List.of(),
            List.of(
                tripodSkill("퀵 스텝", "생기 흡수", "적중된 대상의 이동 속도가 4.0초간 5.0% 감소한다. 이동 속도가 10.0% 증가한다.")),
            null,
            Assumptions.NONE);
    assertThat(changed.speed().move().total()).isEqualByComparingTo("1.32");
    assertThat(changed.limitations()).anyMatch(line -> line.contains("퀵 스텝 - 생기 흡수(분류 중)"));
  }

  /**
   * 표 고치기 D: 노드 문구에 없는 직업 상태 공이속(기본 켬). 리퍼 혼돈 상태 10/10은 피냄새 노드가 있을 때 피냄새 토글과 한 토글, 스카우터 하이퍼 싱크
   * 15/30은 진화의 유산 노드가 있을 때, 배틀마스터 바람의 속삭임 8/16은 스킬(레벨 2 이상)이 있을 때만.
   */
  @Test
  void 표_고치기_D_직업_상태_공이속은_노드와_스킬이_있을_때만_더한다() {
    var reaper =
        calculate("리퍼", List.of(node("깨달음 1티어 피냄새 Lv.3", "")), List.of(), null, Assumptions.NONE);
    assertThat(reaper.speed().attack().total()).isEqualByComparingTo("11.32");
    assertThat(reaper.speed().move().total()).isEqualByComparingTo("11.32");
    assertThat(reaper.toggles())
        .extracting(t -> t.key() + "/" + t.label() + "/" + t.axis())
        .contains("피냄새/혼돈 상태 가정/ATTACK_SPEED", "피냄새/혼돈 상태 가정/MOVE_SPEED");
    var reaperOff =
        calculate(
            "리퍼", List.of(node("깨달음 1티어 피냄새 Lv.3", "")), List.of(), null, toggle("피냄새", false));
    assertThat(reaperOff.speed().attack().total()).isEqualByComparingTo("1.32");
    var reaperOther =
        calculate("리퍼", List.of(node("깨달음 1티어 달의 소리 Lv.3", "")), List.of(), null, Assumptions.NONE);
    assertThat(reaperOther.speed().attack().total()).isEqualByComparingTo("1.32");

    var scouter =
        calculate(
            "스카우터", List.of(node("깨달음 1티어 진화의 유산 Lv.3", "")), List.of(), null, Assumptions.NONE);
    assertThat(scouter.speed().attack().total()).isEqualByComparingTo("16.32");
    assertThat(scouter.speed().move().total()).isEqualByComparingTo("31.32");
    var scouterOther =
        calculate(
            "스카우터", List.of(node("깨달음 1티어 아르데타인의 기술 Lv.3", "")), List.of(), null, Assumptions.NONE);
    assertThat(scouterOther.speed().attack().total()).isEqualByComparingTo("1.32");

    var battleMaster =
        calculate("배틀마스터", List.of(), List.of(skill("바람의 속삭임")), null, Assumptions.NONE);
    assertThat(battleMaster.speed().attack().total()).isEqualByComparingTo("9.32");
    assertThat(battleMaster.speed().move().total()).isEqualByComparingTo("17.32");
    var noSkill = calculate("배틀마스터", List.of(), List.of(), null, Assumptions.NONE);
    assertThat(noSkill.speed().attack().total()).isEqualByComparingTo("1.32");
  }

  /** 표 고치기 D: 직업 코어 '운명' 상태 공이속(데모닉 서프레서 10/10, 환수사 곰은 사람을 찢어 15/15). 달성 구간만, 기본 켬. */
  @Test
  void 표_고치기_D_직업_코어_운명_공이속은_달성_구간만_기본_켬으로_더한다() {
    var suppressor =
        List.of(
            new CharacterLoadout.CoreOption(10, "일반 및 잠식 스킬의 피해량이 1.5% 증가한다."),
            new CharacterLoadout.CoreOption(
                14,
                "'운명' 발동 시 30.0초 동안 '운명: 서프레서' 효과를 획득한다.'운명: 서프레서' : 공격 속도와 이동 속도가 10.0% 증가하고,"
                    + " 일반 스킬의 피해량이 3.0% 증가한다."));
    var demonic =
        calculate(
            "데모닉",
            List.of(),
            List.of(),
            grid(core("질서의 해 코어 : 서프레서", 20, suppressor)),
            Assumptions.NONE);
    assertThat(demonic.speed().attack().total()).isEqualByComparingTo("11.32");
    assertThat(demonic.speed().move().total()).isEqualByComparingTo("11.32");
    assertThat(demonic.toggles())
        .extracting(t -> t.key() + "/" + t.axis() + "/" + t.on())
        .containsExactly("운명: 서프레서 유지 가정/ATTACK_SPEED/true", "운명: 서프레서 유지 가정/MOVE_SPEED/true");
    var low =
        calculate(
            "데모닉",
            List.of(),
            List.of(),
            grid(core("질서의 해 코어 : 서프레서", 10, suppressor)),
            Assumptions.NONE);
    assertThat(low.speed().attack().total()).isEqualByComparingTo("1.32");
    var off =
        calculate(
            "데모닉",
            List.of(),
            List.of(),
            grid(core("질서의 해 코어 : 서프레서", 20, suppressor)),
            toggle("운명: 서프레서 유지 가정", false));
    assertThat(off.speed().move().total()).isEqualByComparingTo("1.32");

    var bear =
        calculate(
            "환수사",
            List.of(),
            List.of(),
            grid(
                core(
                    "질서의 해 코어 : 곰은 사람을 찢어",
                    17,
                    List.of(
                        new CharacterLoadout.CoreOption(
                            17,
                            "금술 : 찢 곰의 피해량이 10.5% 증가한다.'운명' 발동 시 60.0초 동안 '운명: 곰은 사람을 찢어' 효과를 획득한다."
                                + "'운명: 곰은 사람을 찢어' : 금술 : 찢 곰 스킬이 상시 강화되며 공격 및 이동 속도가 15.0%"
                                + " 증가한다.")))),
            Assumptions.NONE);
    assertThat(bear.speed().attack().total()).isEqualByComparingTo("16.32");
    assertThat(bear.speed().move().total()).isEqualByComparingTo("16.32");
  }

  private static CharacterLoadout.ArkGrid grid(CharacterLoadout.GridSlot slot) {
    return new CharacterLoadout.ArkGrid(List.of(slot), List.of());
  }

  /**
   * 화면에 보이는 표 문구(토글 이름·근거)에는 내부 표현(비교 기준·표 고치기·계산 검증·정답표·캡처)과 날짜를 넣지 않는다(PM 총괄 11-16 04:33). 출처는 코드
   * 주석에 둔다.
   */
  @Test
  void 화면에_보이는_표_문구에는_내부_표현과_날짜가_없다() {
    var texts = new java.util.ArrayList<String>();
    CritEffectTable.SKILL_BONUSES.forEach(b -> texts.add(b.basis()));
    CritEffectTable.TOGGLES.forEach(t -> texts.add(t.label()));
    CritEffectTable.CLASS_BUFFS.forEach(
        b -> texts.addAll(java.util.Arrays.asList(b.label(), b.basis())));
    CritEffectTable.CLASS_CORES.forEach(c -> texts.add(c.label()));
    CritEffectTable.BRACELET_TOGGLES.forEach(b -> texts.add(b.label()));
    CritEffectTable.SPEED
        .values()
        .forEach(r -> texts.addAll(java.util.Arrays.asList(r.label(), r.basis())));
    CritEffectTable.TRIPOD_SPEEDS.forEach(
        r -> texts.addAll(java.util.Arrays.asList(r.label(), r.basis())));
    CritEffectTable.CLASS_SPEED_BUFFS.forEach(
        b -> texts.addAll(java.util.Arrays.asList(b.label(), b.basis())));
    CritEffectTable.CORE_SPEEDS.forEach(c -> texts.add(c.label()));
    CritEffectTable.ASSUMED_SPEED_SYNERGIES.forEach(
        r -> texts.addAll(java.util.Arrays.asList(r.label(), r.basis())));
    var banned =
        java.util.regex.Pattern.compile(
            "비교 기준|표 고치기|계산 검증|정답표|캡처|PM 총괄|코드 리뷰|\\d{4}-\\d{2}-\\d{2}|(?<![0-9.])\\d{1,2}-\\d{1,2}(?![0-9])");
    assertThat(
            texts.stream().filter(java.util.Objects::nonNull).filter(t -> banned.matcher(t).find()))
        .isEmpty();
  }

  private static CritSpeedCalculation.Result party(String effect) {
    return calculate(
        "발키리", List.of(), List.of(tripodSkill("숭고한 도약", "축복", effect)), null, Assumptions.NONE);
  }

  private static CharacterLoadout.Skill tripodSkill(String skill, String tripod, String effect) {
    return new CharacterLoadout.Skill(
        skill,
        null,
        12,
        null,
        null,
        null,
        List.of(new CharacterLoadout.Tripod(1, 1, tripod, null, effect)),
        null,
        List.of(),
        CharacterLoadout.AttackType.NONE);
  }

  private static Assumptions toggle(String key, boolean on) {
    return new Assumptions(
        false, false, 0, null, null, null, null, null, true, java.util.Map.of(key, on));
  }

  private static List<String> values(
      CritSpeedCalculation.Result result, Axis axis, Category category) {
    return result.sources().stream()
        .filter(source -> source.axis() == axis && source.category() == category)
        .map(source -> source.name() + "=" + source.value().stripTrailingZeros().toPlainString())
        .toList();
  }

  private static CritSpeedCalculation.Result calculate(
      String className,
      List<CharacterLoadout.PassiveEffect> nodes,
      List<CharacterLoadout.Skill> skills,
      CharacterLoadout.ArkGrid grid,
      Assumptions assumptions) {
    return calculate(className, nodes, skills, grid, null, assumptions);
  }

  private static CritSpeedCalculation.Result calculate(
      String className,
      List<CharacterLoadout.PassiveEffect> nodes,
      List<CharacterLoadout.Skill> skills,
      CharacterLoadout.ArkGrid grid,
      CharacterLoadout.Engravings engravings,
      Assumptions assumptions) {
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
                new CharacterProfile.Stat("치명", "576", List.of("치명타 적중률이 20.61% 증가합니다.")),
                new CharacterProfile.Stat(
                    "신속", "77", List.of("공격 속도가 1.32% 증가합니다.", "이동 속도가 1.32% 증가합니다."))));
    var loadout =
        new CharacterLoadout(
            List.of(),
            engravings,
            null,
            null,
            new CharacterLoadout.ArkPassive("각인", true, List.of(), nodes),
            grid,
            skills);
    return CritSpeedCalculation.calculate(profile, loadout, assumptions);
  }

  private static CharacterLoadout.PassiveEffect node(String description, String effect) {
    return new CharacterLoadout.PassiveEffect("깨달음", description, null, effect);
  }

  private static CharacterLoadout.Skill skill(String name, String... tripods) {
    return new CharacterLoadout.Skill(
        name,
        null,
        12,
        null,
        null,
        null,
        java.util.Arrays.stream(tripods)
            .map(t -> new CharacterLoadout.Tripod(1, 1, t, null))
            .toList(),
        null,
        List.of(),
        null);
  }

  private static CharacterLoadout.GridSlot core(
      String name, int point, List<CharacterLoadout.CoreOption> options) {
    return new CharacterLoadout.GridSlot(
        0,
        null,
        name,
        point,
        "유물",
        List.of(),
        new CharacterLoadout.CoreDetail("혼돈", null, options, List.of()));
  }
}
