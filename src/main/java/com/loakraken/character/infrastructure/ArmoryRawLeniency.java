package com.loakraken.character.infrastructure;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2부 대비 관대한 읽기(PM 총괄 12-01). 공식 armory 원문을 엄격하게 읽지 못했을 때만 쓴다. 정해 둔 칸이 바뀐 형태로 왔으면 그 칸만 '없음'으로 바꿔 다시
 * 읽게 한다.
 *
 * <ul>
 *   <li>목록·객체 칸에 빈 문자열이나 다른 종류가 오면 null로 바꾼다. 0이나 빈 값을 지어내지 않는다.
 *   <li>정수 칸에 정수인 실수(120.0)가 오면 정수로 바꾼다. 소수가 남는 실수(0.5)는 그대로 둔다. 그러면 다시 읽기가 실패하고 오늘처럼 오류가 된다.
 *   <li>목록 밖의 칸은 건드리지 않는다.
 * </ul>
 *
 * 바꾼 칸은 고정된 경로 이름과 모양으로 돌려준다. 경로 이름은 캐릭터 이름·원문 값을 담지 않는다. 이렇게 읽은 조회는 전투력 모델이 쓰는 칸을 잃었을 수 있으므로, 호출하는
 * 쪽이 판정에 {@code CombatPowerGuard.DEGRADED}를 붙여 모든 계산 화면을 막는다.
 */
final class ArmoryRawLeniency {
  private ArmoryRawLeniency() {}

  enum Shape {
    EMPTY_STRING,
    WRONG_TYPE,
    INTEGRAL_FLOAT;

    String key() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /** 바꾼 칸 하나. field는 고정된 경로 이름(목록 항목은 []). */
  record Degraded(String field, Shape shape) {}

  private enum Kind {
    ARRAY,
    OBJECT,
    TEXT
  }

  /** 허용 목록 칸을 제자리에서 고친다. 바꾼 칸이 없으면 빈 목록이다. */
  static List<Degraded> normalize(JsonNode root) {
    var out = new ArrayList<Degraded>();
    if (!(root instanceof ObjectNode)) return out;
    container(root, "ArmoryEquipment", Kind.ARRAY, "ArmoryEquipment", out);
    for (var item : root.path("ArmoryEquipment"))
      container(item, "Tooltip", Kind.TEXT, "ArmoryEquipment[].Tooltip", out);

    container(root, "ArmoryEngraving", Kind.OBJECT, "ArmoryEngraving", out);
    var engraving = root.path("ArmoryEngraving");
    container(engraving, "ArkPassiveEffects", Kind.ARRAY, "ArmoryEngraving.ArkPassiveEffects", out);
    for (var effect : engraving.path("ArkPassiveEffects")) {
      integer(
          effect,
          "AbilityStoneLevel",
          "ArmoryEngraving.ArkPassiveEffects[].AbilityStoneLevel",
          out);
      integer(effect, "Level", "ArmoryEngraving.ArkPassiveEffects[].Level", out);
    }

    container(root, "ArkPassive", Kind.OBJECT, "ArkPassive", out);
    var passive = root.path("ArkPassive");
    container(passive, "Points", Kind.ARRAY, "ArkPassive.Points", out);
    container(passive, "Effects", Kind.ARRAY, "ArkPassive.Effects", out);
    for (var point : passive.path("Points"))
      integer(point, "Value", "ArkPassive.Points[].Value", out);

    container(root, "ArkGrid", Kind.OBJECT, "ArkGrid", out);
    var grid = root.path("ArkGrid");
    container(grid, "Slots", Kind.ARRAY, "ArkGrid.Slots", out);
    container(grid, "Effects", Kind.ARRAY, "ArkGrid.Effects", out);
    return out;
  }

  private static void container(
      JsonNode parent, String name, Kind kind, String field, List<Degraded> out) {
    if (!(parent instanceof ObjectNode object)) return;
    var node = object.get(name);
    if (node == null || node.isNull()) return;
    boolean fits =
        switch (kind) {
          case ARRAY -> node.isArray();
          case OBJECT -> node.isObject();
          case TEXT -> node.isString();
        };
    if (fits) return;
    var shape =
        node.isString() && node.asString("").isEmpty() ? Shape.EMPTY_STRING : Shape.WRONG_TYPE;
    object.putNull(name);
    out.add(new Degraded(field, shape));
  }

  private static void integer(JsonNode parent, String name, String field, List<Degraded> out) {
    if (!(parent instanceof ObjectNode object)) return;
    var node = object.get(name);
    if (node == null || !node.isFloatingPointNumber()) return;
    double value = node.doubleValue();
    if (value != Math.rint(value) || value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) return;
    object.put(name, (int) value);
    out.add(new Degraded(field, Shape.INTEGRAL_FLOAT));
  }
}
