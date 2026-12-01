package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 딜러 전투력 요소 가장자리(계산 검증 11-21 'PR2 formula'): 핀 표본에 드문 경우. */
class DealerCombatPowerFactorTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  @Test
  void 카드는_문자열_전체를_먼저_보고_없으면_조각마다_모르는_조각은_곱하지_않는다() throws Exception {
    var tables = DealerCombatPowerPinTest.cpTables();
    assertThat(DealerCombatPower.card(input("{\"card\":null}"), tables)).isEqualTo(1);
    // 원소 6세트 30각 = 1500(공식 문구 누적 15%).
    assertThat(DealerCombatPower.card(input("{\"card\":\"세상을 구하는 빛 30각\"}"), tables))
        .isCloseTo(1.15, org.assertj.core.api.Assertions.within(1e-12));
    // 모르는 조각은 ×1, 아는 조각만 곱한다.
    assertThat(DealerCombatPower.card(input("{\"card\":\"없는 세트 9각 + 세상을 구하는 빛 30각\"}"), tables))
        .isCloseTo(1.15, org.assertj.core.api.Assertions.within(1e-12));
  }

  @Test
  void 에스더_무기는_재련과_엘라_단계의_정확한_키만이고_없으면_곱하지_않는다() throws Exception {
    var tables = DealerCombatPowerPinTest.cpTables();
    assertThat(DealerCombatPower.esther(weapon("에스더 - 2", 8), tables))
        .isCloseTo(1.019, org.assertj.core.api.Assertions.within(1e-12));
    assertThat(DealerCombatPower.esther(weapon("에스더 - 2", 5), tables)).isEqualTo(1);
    assertThat(DealerCombatPower.esther(weapon("고대", 8), tables)).isEqualTo(1);
  }

  /**
   * 아크 그리드 코어 포인트는 표 구간으로 내린다(계산 검증 D10, PM 총괄 12-01 (ii): 효과는 정해진 포인트에서 켜지고 쌓인다). 11~13은 10,
   * 15~16은 14와 같고 17~20은 각 값, 10 미만은 곱하지 않는다. 예전에는 표에 없는 포인트(11 등)의 코어를 곱하지 않았다(×1).
   */
  @Test
  void 아크_그리드_코어_포인트는_표_구간으로_내린다() throws Exception {
    var tables = DealerCombatPowerPinTest.cpTables();
    java.util.function.IntFunction<Double> sun =
        point -> {
          try {
            return DealerCombatPower.arkGridCore(
                input(
                    "{\"arkGrid\":{\"core\":[{\"name\":\"질서의 해 코어 : 시험\",\"grade\":\"유물\",\"point\":"
                        + point
                        + "}]}}"),
                tables);
          } catch (Exception exception) {
            throw new IllegalStateException(exception);
          }
        };
    assertThat(sun.apply(10)).isEqualTo(1.015);
    for (int point : new int[] {11, 12, 13})
      assertThat(sun.apply(point)).as("" + point).isEqualTo(1.015);
    assertThat(sun.apply(14)).isEqualTo(1.04);
    for (int point : new int[] {15, 16})
      assertThat(sun.apply(point)).as("" + point).isEqualTo(1.04);
    assertThat(sun.apply(17)).isEqualTo(1.075);
    assertThat(sun.apply(19)).isEqualTo(1.0783);
    assertThat(sun.apply(20)).isEqualTo(1.08);
    // 10 미만은 구간이 없어 곱하지 않는다(예전과 같음).
    assertThat(sun.apply(9)).isEqualTo(1);
    assertThat(sun.apply(0)).isEqualTo(1);
  }

  @Test
  void 아크_패시브는_곱을_소수_넷째_자리로_자른다() throws Exception {
    var e =
        input(
            "{\"arkPassive\":{\"evolution\":{\"points\":140},\"enlightenment\":{\"points\":101},\"leap\":{\"points\":70}}}");
    // (75·100/1e4+1)(min(7070,7000)/1e4+1)(1400/1e4+1) = 1.75 × 1.7 × 1.14 = 3.3915
    assertThat(DealerCombatPower.arkPassive(e))
        .isCloseTo(3.3915, org.assertj.core.api.Assertions.within(1e-12));
  }

  @Test
  void 펫_피해와_레벨_없으면_계산하지_않는다() throws Exception {
    var tables = DealerCombatPowerPinTest.cpTables();
    assertThat(DealerCombatPower.pet(input("{\"baseEffect\":{\"petDamage\":1}}"), tables))
        .isEqualTo(1.0077);
    assertThat(DealerCombatPower.pet(input("{}"), tables)).isEqualTo(1);
    assertThat(
            DealerCombatPower.of(
                input("{\"profile\":{},\"stats\":{}}"),
                DealerCombatPowerPinTest.engineTables(),
                tables))
        .isNull();
    // 서포터는 딜러 식을 쓰지 않는다(null).
    assertThat(
            DealerCombatPower.of(
                input("{\"profile\":{\"level\":70,\"supportCheck\":true},\"stats\":{}}"),
                DealerCombatPowerPinTest.engineTables(),
                tables))
        .isNull();
  }

  private static tools.jackson.databind.JsonNode weapon(String grade, int reforge) {
    return input(
        "{\"armory\":{\"equipment\":{\"weapon\":{\"grade\":\""
            + grade
            + "\",\"reforge\":"
            + reforge
            + "}}}}");
  }

  private static tools.jackson.databind.JsonNode input(String json) {
    return MAPPER.readTree(json);
  }
}
