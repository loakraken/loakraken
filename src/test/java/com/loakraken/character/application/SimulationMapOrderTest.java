package com.loakraken.character.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 시뮬레이터 상태의 맵은 넣은 순서와 상관없이 키 순서로 돈다(PM 총괄 12-06). 계산은 맵을 도는 순서대로 배수를 곱하고 곱할 때마다 반올림하므로, 도는 순서가 같으면
 * 같은 요청의 결과가 비트까지 같다. 운영의 Map.copyOf는 도는 순서가 JVM마다 달라 서버마다 마지막 자리가 갈릴 수 있었다. 상태 기록은 바깥에서 쓰지 않는 내부
 * 타입이라 리플렉션으로 만든다: 맵 성분을 모두 찾아 채우므로 나중에 더한 맵 성분도 함께 확인한다.
 */
class SimulationMapOrderTest {
  /**
   * 1·17·33은 기본 크기 HashMap에서 같은 칸에 들어가 넣은 순서대로 돈다(코드 리뷰 #1361): 0~13만 쓰면 HashMap도 정렬된 순서로 돌아
   * HashMap으로 되돌린 것을 잡지 못한다.
   */
  private static final List<Integer> INT_KEYS = List.of(33, 11, 3, 7, 17, 1, 9, 5, 0, 13);

  private static final List<String> STRING_KEYS =
      List.of(
          "치명타 피해", "공격력", "추가 피해", "보스 피해", "낙인력", "아군 공격 강화", "아군 피해 강화", "3:1", "0:2", "10:0");

  private static Class<?> nested(String name) {
    for (var type : CombatPowerSimulationService.class.getDeclaredClasses())
      if (type.getSimpleName().equals(name)) return type;
    throw new AssertionError("no nested type " + name);
  }

  /** 맵 성분은 키를 앞→뒤 또는 뒤→앞 순서로 넣은 LinkedHashMap(값은 null), 나머지는 0·null. */
  private static Object build(Class<?> record, boolean reversed) throws Exception {
    var components = record.getRecordComponents();
    var types = new Class<?>[components.length];
    var args = new Object[components.length];
    for (int i = 0; i < components.length; i++) {
      types[i] = components[i].getType();
      if (Map.class.equals(types[i])) args[i] = inserted(components[i], reversed);
      else if (types[i] == int.class) args[i] = 0;
      else args[i] = null;
    }
    var constructor = record.getDeclaredConstructor(types);
    constructor.setAccessible(true);
    return constructor.newInstance(args);
  }

  private static Map<Object, Object> inserted(RecordComponent component, boolean reversed) {
    var keyType = ((ParameterizedType) component.getGenericType()).getActualTypeArguments()[0];
    var keys = new ArrayList<Object>(Integer.class.equals(keyType) ? INT_KEYS : STRING_KEYS);
    if (reversed) java.util.Collections.reverse(keys);
    var map = new LinkedHashMap<Object, Object>();
    for (var key : keys) map.put(key, null);
    return map;
  }

  /** 맵 성분 이름 → 도는 키 순서. */
  private static Map<String, List<Object>> order(Object value) throws Exception {
    var out = new LinkedHashMap<String, List<Object>>();
    for (var component : value.getClass().getRecordComponents()) {
      if (!Map.class.equals(component.getType())) continue;
      var accessor = component.getAccessor();
      accessor.setAccessible(true);
      out.put(component.getName(), List.copyOf(((Map<?, ?>) accessor.invoke(value)).keySet()));
    }
    return out;
  }

  @Test
  void 상태의_맵은_넣은_순서와_상관없이_키_순서로_돈다() throws Exception {
    var state = nested("State");
    var forward = order(build(state, false));
    var backward = order(build(state, true));
    // 보석·각인·재련·팔찌·연마·코어·패시브·젬 교체·아바타.
    assertThat(forward).hasSize(9);
    assertThat(backward).isEqualTo(forward);
    for (var keys : forward.values())
      assertThat(keys).isSortedAccordingTo((a, b) -> compare(a, b)).hasSize(INT_KEYS.size());
  }

  @Test
  void 젬_교체의_새_옵션은_넣은_순서와_상관없이_이름_순서로_돈다() throws Exception {
    var swap = nested("ArkGridGemEffect");
    var forward = order(build(swap, false));
    var backward = order(build(swap, true));
    assertThat(forward).containsOnlyKeys("options");
    assertThat(backward).isEqualTo(forward);
    assertThat(forward.get("options")).isSortedAccordingTo((a, b) -> compare(a, b));
  }

  /**
   * 바뀌지 않은 맵은 다시 만들지 않는다(PM 총괄 12-08 컷 2, 계산 시간): 변경 하나는 맵 하나만 바꾸므로, 앞 상태가 키 순서로 고정한 맵을 그대로 받으면 같은
   * 맵을 쓴다. 바깥에서 만든 정렬 맵(바뀔 수 있음)은 지금처럼 키 순서 사본을 만든다.
   */
  @Test
  void 상태가_이미_고정한_맵은_다시_만들지_않고_바깥_정렬_맵은_사본을_만든다() throws Exception {
    var state = nested("State");
    var first = build(state, false);
    var components = state.getRecordComponents();
    var types = new Class<?>[components.length];
    var kept = new Object[components.length];
    var sorted = new Object[components.length];
    int maps = 0;
    for (int i = 0; i < components.length; i++) {
      types[i] = components[i].getType();
      var accessor = components[i].getAccessor();
      accessor.setAccessible(true);
      kept[i] = accessor.invoke(first);
      sorted[i] = kept[i];
      if (Map.class.equals(types[i])) {
        sorted[i] = new java.util.TreeMap<>((Map<?, ?>) kept[i]);
        maps++;
      }
    }
    assertThat(maps).isEqualTo(9);
    var constructor = state.getDeclaredConstructor(types);
    constructor.setAccessible(true);
    var again = constructor.newInstance(kept);
    var copied = constructor.newInstance(sorted);
    for (int i = 0; i < components.length; i++) {
      if (!Map.class.equals(types[i])) continue;
      var accessor = components[i].getAccessor();
      var name = components[i].getName();
      assertThat(accessor.invoke(again)).as(name).isSameAs(kept[i]);
      assertThat(accessor.invoke(copied)).as(name).isNotSameAs(sorted[i]).isEqualTo(kept[i]);
    }
    assertThat(order(again)).isEqualTo(order(first));
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static int compare(Object a, Object b) {
    return ((Comparable) a).compareTo(b);
  }
}
