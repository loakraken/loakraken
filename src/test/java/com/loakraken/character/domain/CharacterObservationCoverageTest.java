package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** #1479: 목록 상태 지도의 키 순서는 넣은 순서·JVM과 상관없이 이름 순서다. 값과 검사는 예전과 같다. */
class CharacterObservationCoverageTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static Map<String, ObservationState> ordered(List<String> keys) {
    var map = new LinkedHashMap<String, ObservationState>();
    for (var key : keys) map.put(key, ObservationState.PROVIDED);
    map.put("effects", ObservationState.PROVIDED_EMPTY);
    return map;
  }

  @Test
  void 넣은_순서와_상관없이_키를_이름_순서로_들고_같은_바이트로_쓴다() {
    var forward =
        new CharacterObservationCoverage.Section(
            ObservationState.PROVIDED, ordered(List.of("slots", "effects", "arkPassiveEffects")));
    var backward =
        new CharacterObservationCoverage.Section(
            ObservationState.PROVIDED, ordered(List.of("arkPassiveEffects", "effects", "slots")));
    var immutable =
        new CharacterObservationCoverage.Section(
            ObservationState.PROVIDED,
            Map.of(
                "slots", ObservationState.PROVIDED,
                "effects", ObservationState.PROVIDED_EMPTY,
                "arkPassiveEffects", ObservationState.PROVIDED));

    for (var section : List.of(forward, backward, immutable))
      assertThat(section.collections().keySet())
          .containsExactly("arkPassiveEffects", "effects", "slots");
    // 키 셋은 Map.copyOf의 JVM마다 다른 순서가 우연히 이름 순서일 수 있다. 키 열 개면 그럴 일이 거의 없어 예전 코드에서 늘 실패한다.
    var many = new LinkedHashMap<String, ObservationState>();
    for (int i = 9; i >= 0; i--) many.put("k" + i, ObservationState.PROVIDED);
    assertThat(
            new CharacterObservationCoverage.Section(ObservationState.PROVIDED, many)
                .collections()
                .keySet())
        .containsExactly("k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7", "k8", "k9");
    assertThat(backward).isEqualTo(forward).isEqualTo(immutable);
    var bytes = MAPPER.writeValueAsBytes(forward);
    assertThat(MAPPER.writeValueAsBytes(backward)).isEqualTo(bytes);
    assertThat(MAPPER.writeValueAsBytes(immutable)).isEqualTo(bytes);
    assertThat(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
        .isEqualTo(
            "{\"state\":\"PROVIDED\",\"collections\":{\"arkPassiveEffects\":\"PROVIDED\","
                + "\"effects\":\"PROVIDED_EMPTY\",\"slots\":\"PROVIDED\"}}");
  }

  @Test
  void 다른_순서로_저장된_캐시_글도_풀면_이름_순서가_된다() {
    var stored =
        "{\"state\":\"PROVIDED\",\"collections\":{\"slots\":\"PROVIDED\",\"effects\":\"PROVIDED_EMPTY\","
            + "\"arkPassiveEffects\":\"NOT_PROVIDED\"}}";
    var section = MAPPER.readValue(stored, CharacterObservationCoverage.Section.class);
    assertThat(section.collections().keySet())
        .containsExactly("arkPassiveEffects", "effects", "slots");
    assertThat(section.collections())
        .containsEntry("arkPassiveEffects", ObservationState.NOT_PROVIDED)
        .containsEntry("effects", ObservationState.PROVIDED_EMPTY);
  }

  @Test
  void 예전처럼_null_값과_빈_목록_상태_섹션은_받지_않고_바꿀_수_없다() {
    var withNull = new HashMap<String, ObservationState>();
    withNull.put("items", null);
    assertThatThrownBy(
            () -> new CharacterObservationCoverage.Section(ObservationState.PROVIDED, withNull))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () -> new CharacterObservationCoverage.Section(ObservationState.PROVIDED, null))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () ->
                new CharacterObservationCoverage.Section(ObservationState.PROVIDED_EMPTY, Map.of()))
        .isInstanceOf(IllegalArgumentException.class);
    var section =
        new CharacterObservationCoverage.Section(
            ObservationState.PROVIDED, ordered(List.of("items")));
    assertThatThrownBy(() -> section.collections().put("x", ObservationState.PROVIDED))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
