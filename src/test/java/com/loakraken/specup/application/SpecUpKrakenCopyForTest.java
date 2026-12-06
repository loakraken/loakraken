package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * copyFor의 모양별 경우(코드 리뷰 #1384 P3-1): 경로에 없는 키, null, 배열, 겹치거나 되풀이한 경로. 어느 경우든 사본은 원본과 같은 값이고, 사본의
 * 쓰는 곳을 바꿔도 원본은 그대로이며, 쓰지 않는 옆 가지는 원본과 같은 노드다.
 */
class SpecUpKrakenCopyForTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static ObjectNode input() {
    return (ObjectNode)
        MAPPER.readTree(
            """
            {"a": {"b": {"x": 1}, "c": {"y": 2}}, "n": null, "arr": [{"z": 3}], "keep": {"k": 4}}
            """);
  }

  @Test
  void 경로의_키가_없으면_가는_길만_새로_만들고_멈춘다() {
    var input = input();
    var before = input.deepCopy();
    var part = SpecUpKrakenScore.copyFor(input, new String[][] {{"a", "missing", "deeper"}});
    assertThat(part).isEqualTo(before);
    assertThat(part).isNotSameAs(input);
    assertThat(part.get("a")).isNotSameAs(input.get("a"));
    assertThat(part.get("a").get("b")).isSameAs(input.get("a").get("b"));
    assertThat(part.get("keep")).isSameAs(input.get("keep"));
    ((ObjectNode) part.get("a")).put("missing", 9);
    assertThat(input).isEqualTo(before);
  }

  @Test
  void null인_곳은_통째로_복사하고_멈춘다() {
    var input = input();
    var before = input.deepCopy();
    var part = SpecUpKrakenScore.copyFor(input, new String[][] {{"n", "below"}});
    assertThat(part).isEqualTo(before);
    assertThat(part.get("n").isNull()).isTrue();
    assertThat(part.get("a")).isSameAs(input.get("a"));
    part.put("n", 5);
    assertThat(input).isEqualTo(before);
  }

  @Test
  void 배열은_통째로_깊게_복사하고_멈춘다() {
    var input = input();
    var before = input.deepCopy();
    var part = SpecUpKrakenScore.copyFor(input, new String[][] {{"arr", "0", "z"}});
    assertThat(part).isEqualTo(before);
    assertThat(part.get("arr")).isNotSameAs(input.get("arr"));
    assertThat(part.get("arr").get(0)).isNotSameAs(input.get("arr").get(0));
    ((ObjectNode) ((ArrayNode) part.get("arr")).get(0)).put("z", 30);
    assertThat(input).isEqualTo(before);
    assertThat(part.get("keep")).isSameAs(input.get("keep"));
  }

  @Test
  void 겹치거나_되풀이한_경로도_원본을_건드리지_않는다() {
    var input = input();
    var before = input.deepCopy();
    var part =
        SpecUpKrakenScore.copyFor(
            input, new String[][] {{"a", "b"}, {"a"}, {"a", "b"}, {"a", "c", "y"}});
    assertThat(part).isEqualTo(before);
    // {"a"}가 끝인 경로가 있으니 a 아래는 모두 새 노드다.
    assertThat(part.get("a")).isNotSameAs(input.get("a"));
    assertThat(part.get("a").get("b")).isNotSameAs(input.get("a").get("b"));
    assertThat(part.get("a").get("c")).isNotSameAs(input.get("a").get("c"));
    assertThat(part.get("keep")).isSameAs(input.get("keep"));
    ((ObjectNode) part.get("a").get("b")).put("x", 10);
    ((ObjectNode) part.get("a").get("c")).put("y", 20);
    ((ObjectNode) part.get("a")).put("added", true);
    assertThat(input).isEqualTo(before);
  }

  @Test
  void 끝이_객체면_그_아래도_새_노드이고_옆_가지는_함께_쓴다() {
    var input = input();
    var before = input.deepCopy();
    var part = SpecUpKrakenScore.copyFor(input, new String[][] {{"a", "b"}});
    JsonNode b = part.get("a").get("b");
    assertThat(b).isNotSameAs(input.get("a").get("b"));
    assertThat(part.get("a").get("c")).isSameAs(input.get("a").get("c"));
    ((ObjectNode) b).put("x", 100);
    assertThat(input).isEqualTo(before);
  }
}
