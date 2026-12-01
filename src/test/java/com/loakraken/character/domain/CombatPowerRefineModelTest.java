package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CharacterLoadout.EffectGrade;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 재련 단계 모델(#319): 계산 검증 표본(baseline-a-refine-model-2026-10-11.json)의 세 캐릭터를 공식 응답과 같은 형식의 입력으로 다시
 * 만들어, 기대 전투력을 ±0.01로 맞춘다.
 */
class CombatPowerRefineModelTest {
  private static CombatPowerRefineModel.Coefficients coefficients;

  @BeforeAll
  static void 계수() throws IOException {
    try (var input =
        new ClassPathResource("combat-power/refine-coefficients.json").getInputStream()) {
      coefficients = new JsonMapper().readValue(input, CombatPowerRefineModel.Coefficients.class);
    }
  }

  @Test
  void 표본_A_전율_무기와_투구_단계() {
    // B 188,163, q 7.45%, F 2,030, W 고정 222,947(무기 208,130 + 팔 보호구 14,817), 무공% 1.80 + 0.80 + 카르마
    // 29 × 0.1.
    var loadout =
        loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of("+1.80%", "+0.80%"), 29);
    var model =
        CombatPowerRefineModel.of(coefficients, loadout, stats("188163"), new BigDecimal("7.45"));
    assertThat(model.unsupportedReason()).isNull();
    assertThat(after("3345.24", model, Map.of(1, 20))).isEqualByComparingTo("3352.32");
    assertThat(after("3345.24", model, Map.of(0, 20))).isEqualByComparingTo("3383.60");
    assertThat(after("3345.24", model, Map.of(0, 25)).subtract(new BigDecimal("3583.14")).abs())
        .isLessThanOrEqualTo(new BigDecimal("0.01"));
    assertThat(after("3345.24", model, Map.of(0, 16))).isEqualByComparingTo("3233.15");
    // 팔찌 "민첩 +15360"(S 항, 계산 검증 #332 회신): 목걸이 같은 수치와 같은 ×1.010768.
    assertThat(
            model
                .ratio(Map.of(), BigDecimal.ZERO, new BigDecimal("15360"))
                .setScale(6, RoundingMode.HALF_UP))
        .isEqualByComparingTo("1.010768");
    // 연마 무공 줄 교체(L31-b, 계산 검증 10-13 04:49): 귀걸이 무공 1.80% 줄을 0.80%·3.00%로 바꾼 비교 기준 B 시뮬레이터 비율
    // 0.995316·1.005590과 ±0.00002 안이다.
    assertThat(
            model
                .ratioFull(
                    Map.of(), BigDecimal.ZERO, new BigDecimal("-0.010"), BigDecimal.ZERO, null)
                .subtract(new BigDecimal("0.995316"))
                .abs())
        .isLessThanOrEqualTo(new BigDecimal("0.00002"));
    assertThat(
            model
                .ratioFull(
                    Map.of(), BigDecimal.ZERO, new BigDecimal("0.012"), BigDecimal.ZERO, null)
                .subtract(new BigDecimal("1.005590"))
                .abs())
        .isLessThanOrEqualTo(new BigDecimal("0.00002"));
    // 무공% 변화가 없으면 기존 식과 같다.
    assertThat(
            model.ratioFull(
                Map.of(1, new CombatPowerRefineModel.Target(20, 0)),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                null))
        .isEqualByComparingTo(
            model.ratioTargets(
                Map.of(1, new CombatPowerRefineModel.Target(20, 0)),
                BigDecimal.ZERO,
                BigDecimal.ZERO));
  }

  @Test
  void 혼돈의_별_코어_무기는_무기_공격력_고정값과_퍼센트로_W에_들어간다() {
    // 코드 리뷰·계산 검증 10-25 P0-3: 무기 코어가 있어도 Δ가 같던 문제. 고대 17P = +5,200, +3%.
    var base =
        loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of("+1.80%", "+0.80%"), 29);
    var withCore =
        new CharacterLoadout(
            base.equipment(),
            base.engravings(),
            base.gems(),
            base.cards(),
            base.arkPassive(),
            new CharacterLoadout.ArkGrid(
                List.of(
                    new CharacterLoadout.GridSlot(0, null, "혼돈의 별 코어 : 무기", 17, "고대", List.of())),
                List.of()),
            base.skills(),
            base.avatars(),
            base.collectibles());
    var none =
        CombatPowerRefineModel.of(coefficients, base, stats("188163"), new BigDecimal("7.45"));
    var core =
        CombatPowerRefineModel.of(coefficients, withCore, stats("188163"), new BigDecimal("7.45"));
    assertThat(core.unsupportedReason()).isNull();
    // W = (무기 208,130 + 팔 보호구 14,817 + 코어 5,200) × (1 + 무공% 2.6 + 카르마 2.9 + 코어 3).
    assertThat(none.w())
        .isEqualByComparingTo(new BigDecimal("222947").multiply(new BigDecimal("1.055")));
    assertThat(core.w())
        .isEqualByComparingTo(new BigDecimal("228147").multiply(new BigDecimal("1.085")));
    var afterNone = after("3345.24", none, Map.of(0, 20));
    var afterCore = after("3345.24", core, Map.of(0, 20));
    assertThat(afterNone).isEqualByComparingTo("3383.60");
    // 코어가 W를 키우면 같은 무기 단계 차이의 비중이 줄어 Δ가 작아진다. S는 장비 주스탯으로 정해져 W가 커져도 줄지 않으므로(계산 검증 11-09)
    // 표시 기본 공격력에서 S를 거꾸로 구하던 때의 손계산 3382.73보다 0.01 크다.
    assertThat(afterCore).isEqualByComparingTo("3382.74");
  }

  @Test
  void 무기_코어는_포인트_구간과_등급별_값이고_모르는_등급은_계산하지_않는다() {
    assertThat(core(15, "고대").flat()).isEqualByComparingTo("1300");
    assertThat(core(15, "고대").pct()).isEqualByComparingTo("0.75");
    assertThat(core(20, "유물").flat()).isEqualByComparingTo("3900");
    assertThat(core(20, "유물").pct()).isEqualByComparingTo("2.94");
    assertThat(core(12, "유물").pct()).isZero();
    assertThat(core(12, "유물").flat()).isEqualByComparingTo("1300");
    assertThat(core(9, "고대").flat()).isZero();
    assertThat(core(17, "전설").reason()).contains("전설");
    assertThat(core(null, "고대").reason()).isNotNull();
    // 이름을 읽지 못한 코어는 무기 코어인지 몰라 0으로 두지 않는다(코드 리뷰 10-25 P2).
    var unnamed =
        CombatPowerRefineModel.weaponCore(
            new CharacterLoadout(
                List.of(),
                null,
                null,
                null,
                null,
                new CharacterLoadout.ArkGrid(
                    List.of(new CharacterLoadout.GridSlot(0, null, null, 17, "고대", List.of())),
                    List.of()),
                List.of(),
                List.of(),
                List.of()));
    assertThat(unnamed.reason()).contains("코어 이름");
  }

  private static CombatPowerRefineModel.WeaponCore core(Integer point, String grade) {
    return CombatPowerRefineModel.weaponCore(
        new CharacterLoadout(
            List.of(),
            null,
            null,
            null,
            null,
            new CharacterLoadout.ArkGrid(
                List.of(
                    new CharacterLoadout.GridSlot(
                        0, null, "혼돈의 별 코어 : 무기", point, grade, List.of())),
                List.of()),
            List.of(),
            List.of(),
            List.of()));
  }

  @Test
  void 에스더_무기는_계산하지_않고_전율_방어구는_계산한다() {
    // c01: B 267,396, q 17.7%, F 9,050, W 고정 283,652(에스더 259,554 + 22,940 + 장신구 960 + 195 + 3),
    // 무공% 3 + 3 + 3.0.
    var c01 =
        loadout(
            10,
            25,
            "에스더 테스트 검",
            "259554",
            "9050",
            "22940",
            List.of("+960", "+195", "+3", "+3.00%", "+3.00%"),
            30,
            844_751);
    var model =
        CombatPowerRefineModel.of(coefficients, c01, stats("267396"), new BigDecimal("17.7"));
    assertThat(after("11028.4", model, Map.of(1, 24))).isEqualByComparingTo("11007.13");
    assertThat(after("11028.4", model, Map.of(1, 19))).isEqualByComparingTo("10907.74");
    assertThat(model.cannotSet(0, 11)).contains("전율·업화 장비만");
    // c02: W 고정 285,374(장신구 960 × 3).
    var manbae =
        loadout(
            10,
            25,
            "에스더 테스트 검",
            "259554",
            "9050",
            "22940",
            List.of("+960", "+960", "+960", "+3.00%", "+3.00%"),
            30,
            842_008);
    var other =
        CombatPowerRefineModel.of(coefficients, manbae, stats("267757"), new BigDecimal("17.7"));
    assertThat(after("10724.16", other, Map.of(1, 24))).isEqualByComparingTo("10703.41");
  }

  @Test
  void 입력을_읽지_못하면_계산하지_않는다() {
    var loadout = loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of(), 29);
    assertThat(
            CombatPowerRefineModel.of(coefficients, loadout, List.of(), new BigDecimal("7.45"))
                .unsupportedReason())
        .contains("기본 공격력");
    assertThat(
            CombatPowerRefineModel.of(coefficients, loadout, stats("188163"), null)
                .unsupportedReason())
        .contains("기본 공격력 % 합");
    var model =
        CombatPowerRefineModel.of(coefficients, loadout, stats("188163"), new BigDecimal("7.45"));
    assertThat(model.cannotSet(1, 26)).contains("26단계의 수치를 아직 확인하지 않아");
  }

  @Test
  void 업화_수치는_공식_표_T에_상급_보너스를_곱해_버린다() {
    // 공식 아이템 사전 T(5 × 일반 + 상급) × (1 + 30단계 2% + 40단계 3%)를 버림. #333 표본 투구 칸은 모두 정확히 같다(전에는 보간으로 ±1).
    var helmet =
        Map.of(
            "11/2", 59632, "12/3", 61379, "15/3", 66175, "17/4", 70020, "20/1", 74560, "21/2",
            76974);
    for (var entry : helmet.entrySet()) {
      var cell = entry.getKey().split("/");
      assertThat(
              stat(
                  "투구",
                  CombatPowerRefineModel.Family.UPGRADE,
                  Integer.parseInt(cell[0]),
                  Integer.parseInt(cell[1])))
          .as(entry.getKey())
          .isEqualByComparingTo(String.valueOf(entry.getValue()));
    }
    // 무기 +17·상급 40 = T(125) × 1.05, +11·상급 0 = 102,384(공식 관측). 전에는 확인하지 않았던 +11·상급 1도 공식 표에 있다.
    assertThat(stat("무기", CombatPowerRefineModel.Family.UPGRADE, 17, 40))
        .isEqualByComparingTo("154350");
    assertThat(stat("무기", CombatPowerRefineModel.Family.UPGRADE, 11, 0))
        .isEqualByComparingTo("102384");
    assertThat(stat("무기", CombatPowerRefineModel.Family.UPGRADE, 11, 1))
        .isEqualByComparingTo("102863");
    // 버림(반올림이면 69,960·122,484): 투구 +11·상급 30, 무기 +11·상급 32.
    assertThat(stat("투구", CombatPowerRefineModel.Family.UPGRADE, 11, 30))
        .isEqualByComparingTo("69959");
    assertThat(stat("무기", CombatPowerRefineModel.Family.UPGRADE, 11, 32))
        .isEqualByComparingTo("122483");
    // 지수 140 이상도 공식 표에 있다: #333 표본 투구 +22·상급 32 = 95,094(반올림이면 95,095), +24·상급 38 = 104,110.
    assertThat(stat("투구", CombatPowerRefineModel.Family.UPGRADE, 22, 32))
        .isEqualByComparingTo("95094");
    assertThat(stat("투구", CombatPowerRefineModel.Family.UPGRADE, 24, 38))
        .isEqualByComparingTo("104110");
    // 전율은 상급 재련 수치가 없다.
    assertThat(stat("투구", CombatPowerRefineModel.Family.JEONYUL, 19, 1)).isNull();
  }

  @Test
  void 업화_방어구는_일반과_상급_재련을_계산하고_전율_상급은_계산하지_않는다() {
    var loadout =
        loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of("+1.80%", "+0.80%"), 29);
    var equipment = new ArrayList<>(loadout.equipment());
    // 투구를 업화 +21·상급 30(지수 135, 공식 표 안)으로 바꾼다.
    equipment.set(
        1,
        new CharacterLoadout.Equipment(
            "투구",
            "+21 운명의 업화 모자",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                21,
                null,
                null,
                4,
                null,
                List.of(new CharacterLoadout.EffectGroup("기본 효과", List.of("힘 +100"))),
                List.of(),
                List.of(),
                List.of(),
                null,
                List.of(),
                null,
                List.of(),
                30)));
    var upgraded =
        new CharacterLoadout(
            equipment,
            null,
            null,
            null,
            loadout.arkPassive(),
            null,
            List.of(),
            loadout.avatars(),
            List.of());
    var model =
        CombatPowerRefineModel.of(coefficients, upgraded, stats("188163"), new BigDecimal("7.45"));
    assertThat(model.cannotSetAdvanced(1, 34)).isNull();
    assertThat(model.cannotSet(1, 20)).isNull();
    // 상급 40을 넘는 칸은 없다.
    assertThat(model.cannotSetAdvanced(1, 41)).isNotNull();
    var up =
        model.ratioTargets(
            Map.of(1, new CombatPowerRefineModel.Target(21, 34)), BigDecimal.ZERO, BigDecimal.ZERO);
    assertThat(up).isGreaterThan(BigDecimal.ONE);
    // 상급 30 → 34 수치 차이를 S 항에 그대로 쓴다. 지금과 같은 칸이면 비율 1.
    var same =
        model.ratioTargets(
            Map.of(1, new CombatPowerRefineModel.Target(21, 30)), BigDecimal.ZERO, BigDecimal.ZERO);
    assertThat(same).isEqualByComparingTo("1");
    // 전율 상의(순번 2)의 상급 재련은 계산하지 않는다.
    // E21: 전율 장비에는 상급 재련이 없다(공식 가이드·툴팁, 검증 표본 official-jeonyul-refine-stats).
    assertThat(model.cannotSetAdvanced(2, 10)).isEqualTo("전율 장비에는 상급 재련이 없어요.");
  }

  @Test
  void 장비_주스탯으로_만든_S로_표본_캐릭터의_방어구_단계가_비교_기준과_같다() {
    // 계산 검증 11-09 방어구 전투력 근본 원인: 11-08 공식 응답(전투력 3,180.29)으로 만든 입력, 비교 기준 실시간 값과 ±0.01.
    var model =
        CombatPowerRefineModel.of(
            coefficients, sampleLoadout(), stats("211867"), new BigDecimal("4.50"));
    assertThat(model.unsupportedReason()).isNull();
    assertThat(model.armGuardReason()).isNull();
    var cp = new BigDecimal("3180.29");
    var tolerance = new BigDecimal("0.01");
    // 투구 +20→+21(주스탯 +3,081): 6.38. 표시 기본 공격력에서 S를 구하던 때는 6.34.
    assertThat(delta(cp, model.ratio(Map.of(1, 21))).subtract(new BigDecimal("6.38")).abs())
        .isLessThanOrEqualTo(tolerance);
    // 장갑 +21→+22(+3,788): 7.84. 예전 7.79.
    assertThat(delta(cp, model.ratio(Map.of(4, 22))).subtract(new BigDecimal("7.84")).abs())
        .isLessThanOrEqualTo(tolerance);
    // 완갑 고대 +21→+22(주스탯 +6,672, 무기 공격력·기본 공격력 같음): 13.80. 예전 13.71.
    var guard =
        model.ratioFull(
            Map.of(),
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            new CombatPowerRefineModel.ArmGuard(22, "고대"));
    assertThat(delta(cp, guard).subtract(new BigDecimal("13.80")).abs())
        .isLessThanOrEqualTo(tolerance);
    // 무기 +25→+24(무기 공격력 −5,887): −33.85, 예전과 같다.
    assertThat(delta(cp, model.ratio(Map.of(0, 24))).subtract(new BigDecimal("-33.85")).abs())
        .isLessThanOrEqualTo(tolerance);
    // S = (Σ 741,989 + 2,400) × mS 1.09(펫 1% + 아바타 전설 4부위 8%), W = (무기 241,367 + 완갑 20,832 + 귀걸이
    // 480 + 팔찌
    // 7,200) × (1 + 연마 2.6% + 카르마 28 × 0.1%). 팔찌 조건부 2,000·중첩 1,320은 넣지 않는다.
    assertThat(model.s()).isEqualByComparingTo("811384.01");
    assertThat(model.w()).isEqualByComparingTo("284452.466");
  }

  /**
   * 팔 보호구 기본 공격력 +N(F)은 한 곳에서 읽는다(#1170, PM 총괄 21:58): 재련 모델과 아바타 모델이 같은 규칙이다. 팔 보호구가 없을 때만 F =
   * 0이고, 상세(툴팁)가 없거나, 기본 공격력 +N 줄이 없거나 숫자로 읽지 못하거나, 팔 보호구가 둘이면 계산하지 않는다(읽지 못한 값을 0으로 보지 않음).
   */
  @Test
  void 팔_보호구_기본_공격력은_한_곳에서_읽고_읽지_못하면_0으로_보지_않는다() {
    var base = sampleLoadout();
    var noDetail = new ArrayList<>(base.equipment());
    noDetail.set(6, new CharacterLoadout.Equipment("완갑", "+21 운명의 전율 완갑", null, "고대", null));
    var twoGuards = new ArrayList<>(base.equipment());
    twoGuards.add(base.equipment().get(6));
    var badNumber = new ArrayList<>(base.equipment());
    badNumber.set(
        6,
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +", "기본 공격력 +3.00%")));
    var noLine = new ArrayList<>(base.equipment());
    noLine.set(
        6, item("완갑", "+21 운명의 전율 완갑", 21, List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +3.00%")));
    for (var equipment : List.of(noDetail, twoGuards, badNumber, noLine)) {
      var model =
          CombatPowerRefineModel.of(
              coefficients,
              withEquipment(base, equipment),
              stats("211867"),
              new BigDecimal("4.50"));
      assertThat(model.unsupportedReason()).as(equipment.get(6).name()).contains("팔 보호구");
      assertThat(model.avatar().reason()).contains("팔 보호구");
    }
    // 팔 보호구가 없으면 두 모델 모두 F = 0.
    var none = new ArrayList<>(base.equipment());
    none.removeIf(item -> "완갑".equals(item.type()));
    var model =
        CombatPowerRefineModel.of(
            coefficients, withEquipment(base, none), stats("211867"), new BigDecimal("4.50"));
    assertThat(model.unsupportedReason()).isNull();
    assertThat(model.f()).isEqualByComparingTo("0");
    assertThat(model.avatar().f()).isEqualByComparingTo("0");
    // 읽히는 팔 보호구는 지금과 같은 값(+5,980).
    var read =
        CombatPowerRefineModel.of(coefficients, base, stats("211867"), new BigDecimal("4.50"));
    assertThat(read.f()).isEqualByComparingTo("5980");
    assertThat(read.avatar().f()).isEqualByComparingTo("5980");
  }

  @Test
  void 장비_주스탯을_읽지_못하면_계산하지_않고_팔찌_주스탯_줄은_S에_더한다() {
    var base =
        loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of("+1.80%", "+0.80%"), 29);
    var noLine = new ArrayList<>(base.equipment());
    noLine.add(accessory("목걸이", 0, List.of()));
    var missing =
        CombatPowerRefineModel.of(
            coefficients, withEquipment(base, noLine), stats("188163"), new BigDecimal("7.45"));
    assertThat(missing.unsupportedReason()).contains("목걸이").contains("힘·민첩·지능");
    assertThat(missing.cannotSet(1, 20)).contains("힘·민첩·지능");
    // 방어구 주스탯(힘)과 같은 팔찌 "힘 +15360" 줄은 Σ에 들어간다: S가 15,360 × mS 1.09만큼 크다.
    var withBracelet = new ArrayList<>(base.equipment());
    withBracelet.add(bracelet(List.of("힘 +15360", "특화 +111")));
    var plain =
        CombatPowerRefineModel.of(coefficients, base, stats("188163"), new BigDecimal("7.45"));
    var more =
        CombatPowerRefineModel.of(
            coefficients,
            withEquipment(base, withBracelet),
            stats("188163"),
            new BigDecimal("7.45"));
    assertThat(more.s().subtract(plain.s())).isEqualByComparingTo("16742.4");
    // 다른 직업 몫(민첩) 줄은 넣지 않는다(계산 검증·코드 리뷰 11-09, 실제 원문 110명에는 없음).
    var offStat = new ArrayList<>(base.equipment());
    offStat.add(bracelet(List.of("민첩 +15360", "특화 +111")));
    var same =
        CombatPowerRefineModel.of(
            coefficients, withEquipment(base, offStat), stats("188163"), new BigDecimal("7.45"));
    assertThat(same.unsupportedReason()).isNull();
    assertThat(same.s()).isEqualByComparingTo(plain.s());
  }

  /** 표본 캐릭터(11-08 공식 응답의 값): 장비 순번 0 무기, 1 투구, 2 상의, 3 하의, 4 장갑, 5 어깨, 6 완갑, 7~11 장신구, 12 팔찌. */
  private static CharacterLoadout sampleLoadout() {
    var equipment = new ArrayList<CharacterLoadout.Equipment>();
    equipment.add(item("무기", "+25 운명의 전율 런처", 25, List.of("무기 공격력 +241367")));
    equipment.add(item("투구", "+20 운명의 전율 모자", 20, List.of("민첩 +123155")));
    equipment.add(item("상의", "+20 운명의 전율 상의", 20, List.of("민첩 +98524")));
    equipment.add(item("하의", "+20 운명의 전율 하의", 20, List.of("민첩 +106441")));
    equipment.add(item("장갑", "+21 운명의 전율 장갑", 21, List.of("민첩 +151483")));
    equipment.add(item("어깨", "+21 운명의 전율 견갑", 21, List.of("민첩 +134351")));
    equipment.add(
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +5980", "기본 공격력 +3.00%")));
    equipment.add(accessory("목걸이", 16706, List.of()));
    equipment.add(accessory("귀걸이", 13660, List.of("+0.80%")));
    equipment.add(accessory("귀걸이", 12973, List.of("+1.80%", "+480")));
    equipment.add(accessory("반지", 12569, List.of()));
    equipment.add(accessory("반지", 11911, List.of()));
    equipment.add(
        bracelet(
            List.of(
                "특화 +111",
                "치명 +70",
                "무기 공격력이 7200 증가한다. 자신의 생명력이 50% 이상일 경우 적에게 공격 적중 시 5초 동안 무기 공격력이 2000 증가한다.",
                "적에게 주는 피해가 2.5% 증가한다. 공격 적중 시 매 초마다 10초 동안 무기 공격력이 1320 , 공격 및 이동 속도가 1% 증가한다. (최대"
                    + " 6중첩)")));
    var avatars = new ArrayList<CharacterLoadout.Avatar>();
    for (var type : List.of("무기 아바타", "머리 아바타", "상의 아바타", "하의 아바타")) {
      avatars.add(avatar(type, "전설", true, new BigDecimal("2")));
      avatars.add(avatar(type, "영웅", false, new BigDecimal("1")));
    }
    var arkPassive =
        new CharacterLoadout.ArkPassive(
            "깨달음",
            true,
            List.of(new CharacterLoadout.PassivePoint("깨달음", 101, "6랭크 28레벨")),
            List.of());
    return new CharacterLoadout(
        equipment, null, null, null, arkPassive, null, List.of(), avatars, List.of());
  }

  /** 기본 효과 힘·민첩·지능 세 줄(값 mainStat, 0이면 기본 효과 없음)과 연마 무기 공격력 줄을 가진 고대 장신구. */
  private static CharacterLoadout.Equipment accessory(
      String type, int mainStat, List<String> polishWeaponAttack) {
    var effects =
        mainStat == 0
            ? List.<CharacterLoadout.EffectGroup>of()
            : List.of(
                new CharacterLoadout.EffectGroup(
                    "기본 효과", List.of("힘 +" + mainStat, "민첩 +" + mainStat, "지능 +" + mainStat)));
    return new CharacterLoadout.Equipment(
        type,
        "테스트 " + type,
        null,
        "고대",
        new CharacterLoadout.EquipmentDetail(
            null,
            90,
            null,
            4,
            null,
            effects,
            List.of(),
            polishWeaponAttack.stream()
                .map(value -> new CharacterLoadout.PolishEffect("무기 공격력", value, EffectGrade.MID))
                .toList(),
            List.of()));
  }

  private static CharacterLoadout.Equipment bracelet(List<String> lines) {
    return new CharacterLoadout.Equipment(
        "팔찌",
        "테스트 팔찌",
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
            lines.stream()
                .map(text -> new CharacterLoadout.BraceletEffect(text, EffectGrade.MID))
                .toList()));
  }

  private static CharacterLoadout withEquipment(
      CharacterLoadout loadout, List<CharacterLoadout.Equipment> equipment) {
    return new CharacterLoadout(
        equipment,
        null,
        null,
        null,
        loadout.arkPassive(),
        null,
        List.of(),
        loadout.avatars(),
        List.of());
  }

  private static BigDecimal delta(BigDecimal combatPower, BigDecimal ratio) {
    return combatPower.multiply(ratio).subtract(combatPower).setScale(2, RoundingMode.HALF_UP);
  }

  @Test
  void 팔_보호구_단계와_등급을_바꾸면_표본_7건과_같다() {
    // #341 표본(baseline-a-bracer-armguard-2026-10-11.json): 표본 A 완갑 +13 전설, q 7.45%(보석 4.95 + 스톤
    // 1.50
    // +
    // 완갑 1.00).
    var base =
        loadout(19, 19, "운명의 전율 검", "208130", "2030", "14817", List.of("+1.80%", "+0.80%"), 29);
    var equipment = new ArrayList<>(base.equipment());
    for (int i = 0; i < equipment.size(); i++)
      if ("완갑".equals(equipment.get(i).type())) {
        var guard = equipment.get(i);
        equipment.set(
            i,
            new CharacterLoadout.Equipment(guard.type(), guard.name(), null, "전설", guard.detail()));
      }
    var loadout =
        new CharacterLoadout(
            equipment,
            null,
            null,
            null,
            base.arkPassive(),
            null,
            List.of(),
            base.avatars(),
            List.of());
    // 완갑 단계는 일반 재련 단계 칸(refineLevel)에서 읽는다.
    var model =
        CombatPowerRefineModel.of(
            coefficients, withGuardLevel(loadout, 13), stats("188163"), new BigDecimal("7.45"));
    assertThat(model.armGuardReason()).isNull();
    var cases =
        Map.of(
            "14/전설", "1.004434958",
            "25/전설", "1.081164192",
            "15/유물", "1.023350492",
            "20/고대", "1.064382077",
            "25/고대", "1.101288248",
            "10/영웅", "0.977893544",
            "15/전설", "1.013914368");
    for (var entry : cases.entrySet()) {
      var key = entry.getKey().split("/");
      var target = new CombatPowerRefineModel.ArmGuard(Integer.parseInt(key[0]), key[1]);
      assertThat(model.cannotSetArmGuard(target.level(), target.grade()))
          .as(entry.getKey())
          .isNull();
      var ratio =
          model.ratioFull(Map.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, target);
      var q = new BigDecimal("1.0745");
      ratio =
          ratio
              .multiply(q.add(model.armGuardPctDelta(target)))
              .divide(q, java.math.MathContext.DECIMAL64);
      // 전투력 3,345.24 기준 ±0.01 → 비율 차이 3e-6 이하.
      assertThat(ratio.subtract(new BigDecimal(entry.getValue())).abs())
          .as(entry.getKey())
          .isLessThan(new BigDecimal("0.000003"));
    }
    // 5단계 주기로 채운 단계(+4)는 계산하지 않는다.
    assertThat(model.cannotSetArmGuard(4, "영웅")).contains("아직 확인하지 않아");
  }

  /** 완갑 장비의 refineLevel을 level로 바꾼 로드아웃(테스트 도우미). */
  private static CharacterLoadout withGuardLevel(CharacterLoadout loadout, int level) {
    var equipment = new ArrayList<CharacterLoadout.Equipment>();
    for (var item : loadout.equipment()) {
      if (!"완갑".equals(item.type())) {
        equipment.add(item);
        continue;
      }
      var detail = item.detail();
      equipment.add(
          new CharacterLoadout.Equipment(
              item.type(),
              item.name(),
              null,
              item.grade(),
              new CharacterLoadout.EquipmentDetail(
                  level, null, null, 4, null, detail.effects(), List.of(), List.of(), List.of())));
    }
    return new CharacterLoadout(
        equipment,
        null,
        null,
        null,
        loadout.arkPassive(),
        null,
        List.of(),
        loadout.avatars(),
        List.of());
  }

  private static BigDecimal stat(
      String type, CombatPowerRefineModel.Family family, int level, int advanced) {
    return CombatPowerRefineModel.stat(coefficients, type, family, level, advanced);
  }

  private static BigDecimal after(
      String combatPower, CombatPowerRefineModel.Model model, Map<Integer, Integer> levels) {
    return new BigDecimal(combatPower)
        .multiply(model.ratio(levels))
        .setScale(2, RoundingMode.HALF_UP);
  }

  /**
   * 숫자 없이 쉼표·점만 있는 툴팁 값(#1172, #1171 코드 리뷰 P3)은 예외(500)가 아니라 읽지 못한 값이다: 재련 모델은 이유 문장으로 계산하지 않고, 연마
   * 줄·팔찌 스탯은 그 줄을 읽지 않는다. 숫자가 있는 값은 그대로.
   */
  @Test
  void 숫자_없이_쉼표나_점만_있는_값은_예외가_아니라_읽지_못한_값이다() {
    var base = sampleLoadout();
    var cases = new java.util.LinkedHashMap<String, List<CharacterLoadout.Equipment>>();
    var guard = new ArrayList<>(base.equipment());
    guard.set(
        6,
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +,", "기본 공격력 +3.00%")));
    cases.put("완갑 기본 공격력 +,", guard);
    var helmet = new ArrayList<>(base.equipment());
    helmet.set(1, item("투구", "+20 운명의 전율 모자", 20, List.of("민첩 +,")));
    cases.put("투구 민첩 +,", helmet);
    var weapon = new ArrayList<>(base.equipment());
    weapon.set(0, item("무기", "+25 운명의 전율 런처", 25, List.of("무기 공격력 +,")));
    cases.put("무기 공격력 +,", weapon);
    var polishFlat = new ArrayList<>(base.equipment());
    polishFlat.set(9, accessory("귀걸이", 12973, List.of("+1.80%", "+,")));
    cases.put("연마 무기 공격력 +,", polishFlat);
    var polishPct = new ArrayList<>(base.equipment());
    polishPct.set(8, accessory("귀걸이", 13660, List.of("+.%")));
    cases.put("연마 무기 공격력 +.%", polishPct);
    for (var entry : cases.entrySet()) {
      var holder = new CombatPowerRefineModel.Model[1];
      org.assertj.core.api.Assertions.assertThatCode(
              () ->
                  holder[0] =
                      CombatPowerRefineModel.of(
                          coefficients,
                          withEquipment(base, entry.getValue()),
                          stats("211867"),
                          new BigDecimal("4.50")))
          .as(entry.getKey())
          .doesNotThrowAnyException();
      assertThat(holder[0].unsupportedReason()).as(entry.getKey()).isNotNull();
    }
    // 공격력 툴팁의 기본 공격력이 ','뿐이거나 아바타 %가 '.'뿐이어도 예외가 아니다.
    org.assertj.core.api.Assertions.assertThatCode(
            () ->
                assertThat(
                        CombatPowerRefineModel.of(
                                coefficients, base, stats(","), new BigDecimal("4.50"))
                            .unsupportedReason())
                    .contains("기본 공격력"))
        .doesNotThrowAnyException();
    var avatars = new ArrayList<>(base.avatars());
    avatars.add(
        new CharacterLoadout.Avatar("무기 아바타", "무기", null, "영웅", false, true, List.of("민첩 +.%")));
    org.assertj.core.api.Assertions.assertThatCode(
            () -> CombatPowerRefineModel.avatarStat(coefficients, avatars))
        .doesNotThrowAnyException();
    // 연마 줄 몫: '+,'·'+.%'는 읽지 못한 수치(null), 숫자가 있으면 그대로.
    org.assertj.core.api.Assertions.assertThatCode(
            () -> {
              assertThat(CombatPowerPolishModel.line("공격력", "+,")).isNull();
              assertThat(CombatPowerPolishModel.line("공격력", "+.%")).isNull();
            })
        .doesNotThrowAnyException();
    assertThat(CombatPowerPolishModel.line("공격력", "+390")).isNotNull();
    // int 범위를 넘는 숫자: 카르마 레벨은 읽지 못함(null), 아바타 '+1.2.3%'도 읽지 못한 칸.
    org.assertj.core.api.Assertions.assertThatCode(
            () -> assertThat(CombatPowerRefineModel.karmaLevel("6랭크 99999999999레벨")).isNull())
        .doesNotThrowAnyException();
    var odd = new ArrayList<>(base.avatars());
    odd.removeIf(item -> "상의 아바타".equals(item.type()));
    odd.add(
        new CharacterLoadout.Avatar(
            "상의 아바타", "상의", null, "전설", false, true, List.of("민첩 +1.2.3%")));
    org.assertj.core.api.Assertions.assertThatCode(
            () ->
                assertThat(
                        CombatPowerRefineModel.avatarParts(coefficients, odd).part("상의 아바타").pct())
                    .isNull())
        .doesNotThrowAnyException();
    // 딜러 전투력 팔찌 스탯 줄 '치명 +,'는 읽지 않는다(스탯 배수 1).
    var bangle =
        new JsonMapper()
            .readTree("{\"armory\":{\"accessory\":{\"bangle\":{\"option\":[\"치명 +,\"]}}}}");
    org.assertj.core.api.Assertions.assertThatCode(
            () -> assertThat(DealerCombatPower.stats(bangle)).isEqualTo(1.0))
        .doesNotThrowAnyException();
  }

  /**
   * 팔 보호구 기본 공격력 +N 읽기의 시험 공백(#1171 코드 리뷰 P3): 맞는 줄과 숫자 없는 줄이 섞이면 계산하지 않고, 천 단위 쉼표 값(+5,980)은
   * 5980으로 읽는다. 이유 코드는 CHARACTER_DATA_UNREADABLE(캐릭터 정보를 읽지 못함).
   */
  @Test
  void 팔_보호구_기본_공격력은_섞인_줄을_막고_쉼표_값을_읽는다() {
    var base = sampleLoadout();
    var mixed = new ArrayList<>(base.equipment());
    mixed.set(
        6,
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +5980", "기본 공격력 +", "기본 공격력 +3.00%")));
    var flat = CombatPowerRefineModel.armGuardFlat(withEquipment(base, mixed));
    assertThat(flat.reason()).contains("팔 보호구");
    assertThat(CombatPowerReasons.classify(flat.reason()).code())
        .isEqualTo("CHARACTER_DATA_UNREADABLE");
    var comma = new ArrayList<>(base.equipment());
    comma.set(
        6,
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +5,980", "기본 공격력 +3.00%")));
    var read = CombatPowerRefineModel.armGuardFlat(withEquipment(base, comma));
    assertThat(read.reason()).isNull();
    assertThat(read.value()).isEqualByComparingTo("5980");
  }

  private static List<CharacterProfile.Stat> stats(String baseAttack) {
    return List.of(
        new CharacterProfile.Stat(
            "공격력",
            "0",
            List.of(
                "적에게 주는 피해를 계산할 때 기준이 되는 값입니다.",
                "힘, 민첩, 지능과 무기 공격력을 기반으로 증가한 기본 공격력은 " + baseAttack + " 입니다.")));
  }

  /**
   * 표본 A 표본의 장비 주스탯 합 Σ. 표본에는 장비 주스탯이 없어, 장비로 만든 S = (Σ + 2,400) × mS 1.09가 표본 S(공식 기본 공격력에서 구한
   * 6R²/W = 764,231.7)와 같아지는 값이다(698,730.0001로 정수에 맞음). c01·c02도 같은 방법(844,750.54 → 844,751,
   * 842,008.27 → 842,008).
   */
  private static final long BASE_MAIN_STAT_SUM = 698_730;

  /** 장비 순번: 0 무기, 1 투구, 2 상의, 3 하의, 4 장갑, 5 어깨, 6 완갑, 7~ 장신구(연마 무기 공격력). */
  private static CharacterLoadout loadout(
      int weaponLevel,
      int armorLevel,
      String weaponName,
      String weaponAttack,
      String armGuardBase,
      String armGuardWeapon,
      List<String> polishWeaponAttack,
      int karma) {
    return loadout(
        weaponLevel,
        armorLevel,
        weaponName,
        weaponAttack,
        armGuardBase,
        armGuardWeapon,
        polishWeaponAttack,
        karma,
        BASE_MAIN_STAT_SUM);
  }

  /** 장비 주스탯 합이 mainStatSum이 되도록 투구에 나머지를 둔다(나머지 방어구·완갑·장신구는 각 100). */
  private static CharacterLoadout loadout(
      int weaponLevel,
      int armorLevel,
      String weaponName,
      String weaponAttack,
      String armGuardBase,
      String armGuardWeapon,
      List<String> polishWeaponAttack,
      int karma,
      long mainStatSum) {
    long helmet = mainStatSum - 100L * (4 + 1 + polishWeaponAttack.size());
    var equipment = new ArrayList<CharacterLoadout.Equipment>();
    equipment.add(
        item(
            "무기",
            "+" + weaponLevel + " " + weaponName,
            weaponLevel,
            List.of("무기 공격력 +" + weaponAttack)));
    for (var part : List.of("투구", "상의", "하의", "장갑", "어깨"))
      equipment.add(
          item(
              part,
              "+" + armorLevel + " 운명의 전율 " + part,
              armorLevel,
              List.of("힘 +" + ("투구".equals(part) ? helmet : 100))));
    equipment.add(
        item(
            "완갑",
            "+13 운명의 전율 완갑",
            null,
            List.of("힘 +100", "무기 공격력 +" + armGuardWeapon, "기본 공격력 +" + armGuardBase)));
    for (var value : polishWeaponAttack)
      equipment.add(
          new CharacterLoadout.Equipment(
              "귀걸이",
              "테스트 귀걸이",
              null,
              "고대",
              new CharacterLoadout.EquipmentDetail(
                  null,
                  80,
                  null,
                  4,
                  null,
                  List.of(
                      new CharacterLoadout.EffectGroup(
                          "기본 효과", List.of("힘 +100", "민첩 +100", "지능 +100"))),
                  List.of(),
                  List.of(new CharacterLoadout.PolishEffect("무기 공격력", value, EffectGrade.MID)),
                  List.of())));
    var avatars = new ArrayList<CharacterLoadout.Avatar>();
    for (var type : List.of("무기 아바타", "머리 아바타", "상의 아바타", "하의 아바타")) {
      avatars.add(
          new CharacterLoadout.Avatar(type, "전설 " + type, null, "전설", false, true, List.of()));
      avatars.add(
          new CharacterLoadout.Avatar(type, "영웅 " + type, null, "영웅", false, false, List.of()));
    }
    var arkPassive =
        new CharacterLoadout.ArkPassive(
            "깨달음",
            true,
            List.of(new CharacterLoadout.PassivePoint("깨달음", 101, "6랭크 " + karma + "레벨")),
            List.of());
    return new CharacterLoadout(
        equipment, null, null, null, arkPassive, null, List.of(), avatars, List.of());
  }

  private static CharacterLoadout.Equipment item(
      String type, String name, Integer refine, List<String> base) {
    return new CharacterLoadout.Equipment(
        type,
        name,
        null,
        "고대",
        new CharacterLoadout.EquipmentDetail(
            refine,
            null,
            null,
            4,
            null,
            List.of(new CharacterLoadout.EffectGroup("기본 효과", base)),
            List.of(),
            List.of(),
            List.of()));
  }

  @Test
  void 아바타_주스탯은_공식_툴팁_퍼센트를_읽고_부위마다_큰_값을_더한다() throws IOException {
    // E29 표본(official-avatar-stat-2026-10-12.json): 한벌이 아닌 34줄은 전설 2%·영웅 1%로 표와 같다.
    var sample =
        new JsonMapper()
            .readTree(
                new ClassPathResource(
                        "verification/combat-power/official-avatar-stat-2026-10-12.json")
                    .getInputStream());
    var byId = new java.util.LinkedHashMap<String, List<CharacterLoadout.Avatar>>();
    var expected = new java.util.LinkedHashMap<String, Map<String, BigDecimal>>();
    for (var row : sample.path("rows")) {
      var id = row.path("id").asText();
      var type = row.path("type").asText();
      var pct = row.path("officialStatPct").decimalValue();
      byId.computeIfAbsent(id, key -> new ArrayList<>())
          .add(avatar(type, row.path("grade").asText(), row.path("inner").asBoolean(), pct));
      var slots = expected.computeIfAbsent(id, key -> new java.util.HashMap<>());
      if (row.path("onePiece").asBoolean()) {
        var half = pct.divide(BigDecimal.TWO);
        slots.merge("상의 아바타", half, BigDecimal::max);
        slots.merge("하의 아바타", half, BigDecimal::max);
      } else slots.merge(type, pct, BigDecimal::max);
    }
    for (var entry : byId.entrySet()) {
      var stat = CombatPowerRefineModel.avatarStat(coefficients, entry.getValue());
      var sum =
          expected.get(entry.getKey()).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
      assertThat(stat.sum().multiply(BigDecimal.valueOf(100)))
          .as(entry.getKey())
          .isEqualByComparingTo(sum);
      assertThat(stat.reason()).isNull();
    }
  }

  @Test
  void 한벌_아바타는_상의_칸의_퍼센트를_상의와_하의에_나눈다() {
    // 한벌만(영웅, 공식 2%): 상의 1% + 하의 1% = 2%. 예전에는 상의 칸을 1%로 보고 하의를 놓쳤다.
    var onePiece = avatar("상의 아바타", "영웅", false, new BigDecimal("2"));
    assertThat(CombatPowerRefineModel.avatarStat(coefficients, List.of(onePiece)).sum())
        .isEqualByComparingTo("0.02");
    // 한벌 + 안쪽 전설 상의·하의(각 2%): 부위마다 큰 값 → 4%.
    assertThat(
            CombatPowerRefineModel.avatarStat(
                    coefficients,
                    List.of(
                        onePiece,
                        avatar("상의 아바타", "전설", true, new BigDecimal("2")),
                        avatar("하의 아바타", "전설", true, new BigDecimal("2"))))
                .sum())
        .isEqualByComparingTo("0.04");
    // 한벌 + 안쪽 전설 상의만: 상의 2% + 하의 1%(한벌 절반) = 3%.
    assertThat(
            CombatPowerRefineModel.avatarStat(
                    coefficients,
                    List.of(onePiece, avatar("상의 아바타", "전설", true, new BigDecimal("2"))))
                .sum())
        .isEqualByComparingTo("0.03");
    // 공식 줄이 없으면 등급 표(영웅 1%), 표에도 없는 등급이면 이유 문장.
    var noLine = new CharacterLoadout.Avatar("무기 아바타", "무기", null, "영웅", false, false, List.of());
    assertThat(CombatPowerRefineModel.avatarStat(coefficients, List.of(noLine)).sum())
        .isEqualByComparingTo("0.01");
    var unknown = new CharacterLoadout.Avatar("무기 아바타", "무기", null, "희귀", false, false, List.of());
    assertThat(CombatPowerRefineModel.avatarStat(coefficients, List.of(unknown)).reason())
        .contains("희귀");
  }

  /** 덧입기 표시 줄이 있는 아바타(effectsDisabled=true)는 아래에 안쪽이 없어도 효과에서 뺀다. 표시 줄이 없거나 모르면(null) 센다. */
  @Test
  void 덧입기_표시_줄이_있는_아바타는_안쪽이_없어도_효과에서_뺀다() {
    var overlay =
        new CharacterLoadout.Avatar(
            "상의 아바타", "영웅 상의 아바타", null, "영웅", false, false, List.of("민첩 +1.00%"), List.of(), true);
    var weapon = avatar("무기 아바타", "전설", true, new BigDecimal("2"));
    assertThat(CombatPowerRefineModel.avatarStat(coefficients, List.of(weapon, overlay)).sum())
        .isEqualByComparingTo("0.02");
    // 같은 아바타라도 표시 줄이 없으면(혼자 입은 IsInner=false) 센다
    var lone =
        new CharacterLoadout.Avatar(
            "상의 아바타",
            "영웅 상의 아바타",
            null,
            "영웅",
            false,
            false,
            List.of("민첩 +1.00%"),
            List.of(),
            false);
    assertThat(CombatPowerRefineModel.avatarStat(coefficients, List.of(weapon, lone)).sum())
        .isEqualByComparingTo("0.03");
  }

  /**
   * 아바타 등급 편집(계산 검증 명세 2026-11-29 §2·§3, 사용자 게임 안 표본 11-12): 전설 상의를 벗으면 mS 1.09 → 1.07, B 195,973·F
   * 3,690·q 8.45%에서 R = B/(1 + q) − F, 비 = (R·√(mS'/mS) + F)/(R + F) = 0.990971, 전투력 3,648.15 →
   * 3,615.21(관측과 같음). 공식 응답 모양의 입력으로 Model.of가 만든 아바타 모델을 쓴다. 이 장비의 장비 주스탯 R(√(S·W/6))은 B에서 구한 R과
   * 달라, 그 R로 계산하면 이 값이 나오지 않는다(코드 리뷰 #1169 P1).
   */
  @Test
  void 아바타_편집은_B에서_구한_R로_계산해_사용자_표본과_같다() {
    var base = sampleLoadout();
    var equipment = new ArrayList<>(base.equipment());
    equipment.set(
        6,
        item(
            "완갑",
            "+21 운명의 전율 완갑",
            21,
            List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +3690", "기본 공격력 +3.00%")));
    var model =
        CombatPowerRefineModel.of(
            coefficients, withEquipment(base, equipment), stats("195973"), new BigDecimal("8.45"));
    var avatar = model.avatar();
    assertThat(avatar.reason()).isNull();
    assertThat(avatar.f()).isEqualByComparingTo("3690");
    assertThat(avatar.statMultiplier()).isEqualByComparingTo("1.09");
    var ratio = avatar.ratio(new BigDecimal("1.07"));
    assertThat(ratio.setScale(6, RoundingMode.HALF_UP)).isEqualByComparingTo("0.990971");
    var cp = new BigDecimal("3648.15");
    assertThat(cp.multiply(ratio).setScale(2, RoundingMode.HALF_UP))
        .isEqualByComparingTo("3615.21");
    // 장비 주스탯 R로는 0.01 넘게 벗어난다(이 시험이 장비 R을 가려낸다).
    var equipmentRoute =
        model.ratioFull(
            Map.of(),
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            null,
            new BigDecimal("1.07"));
    assertThat(
            cp.multiply(equipmentRoute)
                .setScale(2, RoundingMode.HALF_UP)
                .subtract(new BigDecimal("3615.21"))
                .abs())
        .isGreaterThan(new BigDecimal("0.01"));
    // mS가 그대로면 재련 모델은 지금 식과 바이트 단위로 같다.
    assertThat(
            model.ratioFull(
                Map.of(),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                new BigDecimal("1000"),
                null,
                model.statMultiplier()))
        .isEqualTo(
            model.ratioFull(
                Map.of(), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("1000"), null));
  }

  /** 아바타 모델은 B·q·F·아바타 %만 읽는다. 깨달음 카르마는 F ≠ 0일 때만 요구한다(F = 0이면 비 = √(mS'/mS), PM 총괄 20:48). */
  @Test
  void 아바타_모델은_F가_있을_때만_깨달음_카르마를_요구한다() {
    var base = sampleLoadout();
    var emptyKarma =
        new CharacterLoadout.ArkPassive(
            "깨달음", true, List.of(new CharacterLoadout.PassivePoint("깨달음", 80, "")), List.of());
    var noKarma =
        new CharacterLoadout(
            base.equipment(),
            null,
            null,
            null,
            emptyKarma,
            null,
            List.of(),
            base.avatars(),
            List.of());
    var withGuard =
        CombatPowerRefineModel.of(coefficients, noKarma, stats("211867"), new BigDecimal("4.50"));
    assertThat(withGuard.unsupportedReason()).contains("깨달음");
    assertThat(withGuard.avatar().reason()).contains("깨달음");
    var equipment = new ArrayList<>(base.equipment());
    equipment.removeIf(item -> "완갑".equals(item.type()));
    var noGuard =
        CombatPowerRefineModel.of(
            coefficients,
            new CharacterLoadout(
                equipment,
                null,
                null,
                null,
                emptyKarma,
                null,
                List.of(),
                base.avatars(),
                List.of()),
            stats("211867"),
            new BigDecimal("4.50"));
    assertThat(noGuard.unsupportedReason()).contains("깨달음");
    assertThat(noGuard.avatar().reason()).isNull();
    assertThat(noGuard.avatar().f()).isEqualByComparingTo("0");
    // 부위 몫을 알 수 없는 상의(영웅인데 3%, 두 배가 아님)가 있으면 다른 부위를 바꿔도 계산하지 않는다(mS 추정 금지, 코드 리뷰 #1169 P2).
    var oddAvatars = new ArrayList<>(base.avatars());
    oddAvatars.removeIf(item -> "상의 아바타".equals(item.type()));
    oddAvatars.add(avatar("상의 아바타", "영웅", true, new BigDecimal("3")));
    var odd =
        CombatPowerRefineModel.of(
            coefficients,
            new CharacterLoadout(
                base.equipment(),
                null,
                null,
                null,
                base.arkPassive(),
                null,
                List.of(),
                oddAvatars,
                List.of()),
            stats("211867"),
            new BigDecimal("4.50"));
    assertThat(odd.avatar().reason()).contains("툴팁");
    // 팔 보호구 툴팁을 읽지 못했거나(상세 없음) 둘이면 F = 0으로 보지 않고 계산하지 않는다(코드 리뷰 #1169 P2).
    var noDetail = new ArrayList<>(base.equipment());
    noDetail.set(6, new CharacterLoadout.Equipment("완갑", "+21 운명의 전율 완갑", null, "고대", null));
    assertThat(
            CombatPowerRefineModel.of(
                    coefficients,
                    withEquipment(base, noDetail),
                    stats("211867"),
                    new BigDecimal("4.50"))
                .avatar()
                .reason())
        .contains("팔 보호구");
    // 툴팁을 읽었는데 기본 공격력 +N 줄이 없는 팔 보호구도 계산하지 않는다. F = 0은 팔 보호구가 없을 때만(PM 총괄 21:58, #1170).
    var noFlat = new ArrayList<>(base.equipment());
    noFlat.set(
        6, item("완갑", "+21 운명의 전율 완갑", 21, List.of("민첩 +60216", "무기 공격력 +20832", "기본 공격력 +3.00%")));
    var noFlatAvatar =
        CombatPowerRefineModel.of(
                coefficients, withEquipment(base, noFlat), stats("211867"), new BigDecimal("4.50"))
            .avatar();
    assertThat(noFlatAvatar.reason()).contains("팔 보호구");
    var twoGuards = new ArrayList<>(base.equipment());
    twoGuards.add(base.equipment().get(6));
    assertThat(
            CombatPowerRefineModel.of(
                    coefficients,
                    withEquipment(base, twoGuards),
                    stats("211867"),
                    new BigDecimal("4.50"))
                .avatar()
                .reason())
        .contains("팔 보호구");
    // 공식 기본 공격력을 읽지 못하면 아바타도 계산하지 않는다.
    assertThat(
            CombatPowerRefineModel.of(coefficients, base, List.of(), new BigDecimal("4.50"))
                .avatar()
                .reason())
        .contains("기본 공격력");
  }

  /**
   * 팔 보호구가 없어 F = 0이고 등급이 섞인 캐릭터(무기·상의 전설 2%, 머리·하의 영웅 1%: mS 1.07). 전설 두 부위를 영웅으로 내리면 mS 1.05, 비 =
   * √(1.05/1.07) 그대로(계산 검증 넓이 확인 11-29, F 항이 없음).
   */
  @Test
  void 팔_보호구가_없고_등급이_섞이면_비는_mS_비율의_제곱근이다() {
    var base = sampleLoadout();
    var equipment = new ArrayList<>(base.equipment());
    equipment.removeIf(item -> "완갑".equals(item.type()));
    var avatars =
        List.of(
            avatar("무기 아바타", "전설", true, new BigDecimal("2")),
            avatar("머리 아바타", "영웅", true, new BigDecimal("1")),
            avatar("상의 아바타", "전설", true, new BigDecimal("2")),
            avatar("하의 아바타", "영웅", true, new BigDecimal("1")));
    var loadout =
        new CharacterLoadout(
            equipment, null, null, null, base.arkPassive(), null, List.of(), avatars, List.of());
    var model =
        CombatPowerRefineModel.of(coefficients, loadout, stats("211867"), new BigDecimal("4.50"));
    assertThat(model.unsupportedReason()).isNull();
    assertThat(model.f()).isEqualByComparingTo("0");
    assertThat(model.statMultiplier()).isEqualByComparingTo("1.07");
    assertThat(model.avatar().f()).isEqualByComparingTo("0");
    var ratio = model.avatar().ratio(new BigDecimal("1.05"));
    var math = java.math.MathContext.DECIMAL64;
    var expected = new BigDecimal("1.05").divide(new BigDecimal("1.07"), math).sqrt(math);
    assertThat(ratio.subtract(expected).abs()).isLessThan(new BigDecimal("1E-15"));
  }

  /** 같은 요청의 주스탯 단계(팔찌 등)와 함께 바꾸면 S' = (S/mS + Δ주스탯) × mS'(명세 §2, 순서와 상관없음). */
  @Test
  void 아바타와_주스탯_단계를_함께_바꾸면_새_mS로_다시_쌓는다() {
    var model =
        CombatPowerRefineModel.of(
            coefficients, sampleLoadout(), stats("211867"), new BigDecimal("4.50"));
    assertThat(model.statMultiplier()).isEqualByComparingTo("1.09");
    var delta = new BigDecimal("15360");
    var next = new BigDecimal("1.05");
    var ratio = model.ratioFull(Map.of(), BigDecimal.ZERO, BigDecimal.ZERO, delta, null, next);
    var math = java.math.MathContext.DECIMAL64;
    var nextS = model.s().divide(model.statMultiplier(), math).add(delta).multiply(next, math);
    var expected =
        model
            .r()
            .multiply(nextS.divide(model.s(), math).sqrt(math), math)
            .add(model.f(), math)
            .divide(model.r().add(model.f(), math), math);
    assertThat(ratio.subtract(expected).abs()).isLessThan(new BigDecimal("1E-12"));
    // 투구 단계(+20 → +21, 주스탯 +3,081)도 같은 규칙: Δ에 장비 몫을 더한 값과 같다.
    var helmet =
        model.ratioFull(
            Map.of(1, new CombatPowerRefineModel.Target(21, 0)),
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            null,
            next);
    var helmetFlat =
        model.ratioFull(
            Map.of(), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("3081"), null, next);
    assertThat(helmet.subtract(helmetFlat).abs()).isLessThan(new BigDecimal("1E-12"));
  }

  @Test
  void 아바타_부위_네_칸은_지금_규칙의_합과_같고_한벌_덧입기_읽지_못함을_가른다() {
    // 기준 표본(안쪽 전설·겉 영웅 네 부위): 부위마다 2%, 합 = avatarStat.
    var base = sampleLoadout().avatars();
    var parts = CombatPowerRefineModel.avatarParts(coefficients, base);
    assertThat(parts.parts()).hasSize(4);
    for (var part : parts.parts()) {
      assertThat(part.pct()).as(part.type()).isEqualByComparingTo("0.02");
      assertThat(part.overlay()).isFalse();
      assertThat(part.onePiece()).isFalse();
    }
    assertThat(
            parts.parts().stream()
                .map(CombatPowerRefineModel.AvatarPart::pct)
                .reduce(BigDecimal.ZERO, BigDecimal::add))
        .isEqualByComparingTo(CombatPowerRefineModel.avatarStat(coefficients, base).sum());
    // 영웅 한벌만: 상의·하의 1%씩, 둘 다 onePiece, 무기·머리는 아바타 없음(0%, 덧입기 아님).
    var onePiece =
        CombatPowerRefineModel.avatarParts(
            coefficients, List.of(avatar("상의 아바타", "영웅", false, new BigDecimal("2"))));
    assertThat(onePiece.onePiece()).isTrue();
    assertThat(onePiece.bothBottoms()).isFalse();
    assertThat(onePiece.part("상의 아바타").pct()).isEqualByComparingTo("0.01");
    assertThat(onePiece.part("하의 아바타").pct()).isEqualByComparingTo("0.01");
    assertThat(onePiece.part("하의 아바타").onePiece()).isTrue();
    assertThat(onePiece.part("하의 아바타").overlay()).isFalse();
    assertThat(onePiece.part("무기 아바타").pct()).isEqualByComparingTo("0");
    assertThat(onePiece.part("무기 아바타").overlay()).isFalse();
    // 한벌 + 따로 입은 하의(효과 있음): 하의 몫을 어느 쪽에서 오는지 모름.
    assertThat(
            CombatPowerRefineModel.avatarParts(
                    coefficients,
                    List.of(
                        avatar("상의 아바타", "영웅", false, new BigDecimal("2")),
                        avatar("하의 아바타", "전설", true, new BigDecimal("2"))))
                .bothBottoms())
        .isTrue();
    // 한벌 + 효과가 적용되는 0% 하의도 하의 몫을 모름(%와 상관없이 센다, 코드 리뷰 #1169 P3).
    assertThat(
            CombatPowerRefineModel.avatarParts(
                    coefficients,
                    List.of(
                        avatar("상의 아바타", "영웅", false, new BigDecimal("2")),
                        avatar("하의 아바타", "영웅", true, BigDecimal.ZERO)))
                .bothBottoms())
        .isTrue();
    // 등급 %보다 크지만 두 배가 아닌 상의(영웅 3%)는 한벌로 보지 않고 상의·하의 모두 읽지 못함(추정 금지).
    var odd =
        CombatPowerRefineModel.avatarParts(
            coefficients, List.of(avatar("상의 아바타", "영웅", false, new BigDecimal("3"))));
    assertThat(odd.onePiece()).isFalse();
    assertThat(odd.part("상의 아바타").pct()).isNull();
    assertThat(odd.part("하의 아바타").pct()).isNull();
    // 덧입기만 있는 상의: 0%, overlay. 같은 칸에 효과 있는 아바타가 있으면 overlay 아님.
    var overlay =
        new CharacterLoadout.Avatar(
            "상의 아바타", "영웅 상의 아바타", null, "영웅", false, false, List.of("민첩 +1.00%"), List.of(), true);
    var only = CombatPowerRefineModel.avatarParts(coefficients, List.of(overlay));
    assertThat(only.part("상의 아바타").pct()).isEqualByComparingTo("0");
    assertThat(only.part("상의 아바타").overlay()).isTrue();
    var covered =
        CombatPowerRefineModel.avatarParts(
            coefficients, List.of(overlay, avatar("상의 아바타", "전설", true, new BigDecimal("2"))));
    assertThat(covered.part("상의 아바타").overlay()).isFalse();
    assertThat(covered.part("상의 아바타").pct()).isEqualByComparingTo("0.02");
    // % 줄도 등급 표도 없으면 그 칸만 읽지 못함(null).
    var unknown =
        CombatPowerRefineModel.avatarParts(
            coefficients,
            List.of(
                new CharacterLoadout.Avatar("머리 아바타", "머리", null, "희귀", false, false, List.of())));
    assertThat(unknown.part("머리 아바타").pct()).isNull();
    assertThat(unknown.part("상의 아바타").pct()).isEqualByComparingTo("0");
  }

  private static CharacterLoadout.Avatar avatar(
      String type, String grade, boolean inner, BigDecimal pct) {
    return new CharacterLoadout.Avatar(
        type,
        grade + " " + type,
        null,
        grade,
        false,
        inner,
        List.of("민첩 +" + pct.setScale(2, RoundingMode.HALF_UP).toPlainString() + "%"));
  }

  /**
   * 공식 아이템 사전 업화 표 모든 칸(재련 0~25, 상급 0~40 at +11·+15·+19·+22, 상급 26~40 at +25)과 같다(상급 보너스 칸은 버림).
   */
  @Test
  void 업화_재련_상급_재련_수치는_공식_아이템_사전_모든_칸과_같다() throws IOException {
    var sample =
        new JsonMapper()
            .readTree(
                new ClassPathResource(
                        "verification/combat-power/official-upgrade-refine-2026-11-02.json")
                    .getInputStream())
            .path("cells");
    int cells = 0;
    int bonus = 0;
    for (var cell : sample) {
      var part = cell.path("part").asText();
      int refine = cell.path("refine").asInt();
      int advanced = cell.path("advanced").asInt();
      assertThat(stat(part, CombatPowerRefineModel.Family.UPGRADE, refine, advanced))
          .as(part + " +" + refine + " 상급 " + advanced)
          .isEqualByComparingTo(cell.path("value").decimalValue());
      cells++;
      if (advanced >= 30) bonus++;
    }
    assertThat(cells).isEqualTo(1206);
    assertThat(bonus).isEqualTo(330);
  }

  @Test
  void 전율_재련_단계표는_공식_아이템_사전_0에서_25단계와_같다() throws IOException {
    // E20: 공식 아이템 사전 6부위 × 0~25(검증 표본). 예전에는 11~25만 있어 0~10단계 변화는 계산하지 않았다.
    var sample =
        new JsonMapper()
            .readTree(
                new ClassPathResource(
                        "verification/combat-power/official-jeonyul-refine-stats-2026-10-12.json")
                    .getInputStream())
            .path("table");
    int cells = 0;
    for (var part : sample.propertyNames())
      for (int level = 0; level <= 25; level++) {
        assertThat(
                CombatPowerRefineModel.stat(
                    coefficients, part, CombatPowerRefineModel.Family.JEONYUL, level, 0))
            .as(part + " " + level)
            .isEqualByComparingTo(sample.path(part).path(String.valueOf(level)).decimalValue());
        cells++;
      }
    assertThat(cells).isEqualTo(6 * 26);
  }

  /**
   * 관측한 깨달음 카르마 레벨(코드 리뷰 #1004 재실행 P2·#1050 P3): 줄이 있으면 0레벨도 관측한 0이라 0, 아크 패시브나 깨달음 포인트 줄이 없으면 관측하지
   * 않은 것이라 null. 재련 모델 W 항의 karmaLevel(loadout)은 지금처럼 없으면 0.
   */
  @Test
  void 관측한_깨달음_카르마는_0레벨도_0이고_줄이_없으면_null이다() {
    var observed0 = karmaLoadout(List.of(new CharacterLoadout.PassivePoint("깨달음", 0, "0랭크 0레벨")));
    assertThat(CombatPowerRefineModel.observedKarmaLevel(observed0)).isZero();
    var observed29 =
        karmaLoadout(List.of(new CharacterLoadout.PassivePoint("깨달음", 101, "6랭크 29레벨")));
    assertThat(CombatPowerRefineModel.observedKarmaLevel(observed29)).isEqualTo(29);
    var noRow = karmaLoadout(List.of(new CharacterLoadout.PassivePoint("진화", 140, "6랭크 21레벨")));
    assertThat(CombatPowerRefineModel.observedKarmaLevel(noRow)).isNull();
    assertThat(CombatPowerRefineModel.karmaLevel(noRow)).isZero();
    var noArkPassive = new CharacterLoadout(List.of(), null, null, null, null, null, List.of());
    assertThat(CombatPowerRefineModel.observedKarmaLevel(noArkPassive)).isNull();
  }

  private static CharacterLoadout karmaLoadout(List<CharacterLoadout.PassivePoint> points) {
    return new CharacterLoadout(
        List.of(),
        null,
        null,
        null,
        new CharacterLoadout.ArkPassive("아크패시브", true, points, List.of()),
        null,
        List.of());
  }
}
