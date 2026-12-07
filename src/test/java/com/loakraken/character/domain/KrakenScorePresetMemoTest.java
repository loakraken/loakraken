package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 딜 지분 프리셋 메모(S10, PM 총괄 12-07): 프리셋을 정하는 입력이 같으면 앞서 고른 것을 다시 쓰고, 그 입력 하나(2차 직업, 서포터, 코어 포인트, 보석
 * 집합, 빠른 준비, 피해 보석 차례)가 바뀌면 다시 고른다. 다시 고른 값은 메모 없이 고른 값과 같다.
 */
class KrakenScorePresetMemoTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final KrakenScoreEngine.Tables TABLES = tables();

  @BeforeEach
  void clear() {
    KrakenScoreEngine.clearPresetMemo();
  }

  @Test
  void 같은_입력이면_앞서_고른_프리셋을_다시_쓴다() throws IOException {
    var input = input("g02");
    var first = KrakenScoreEngine.preset(input, TABLES);
    // 프리셋을 정하지 않는 값(보석 레벨)만 바뀐 입력도 같은 입력이다.
    var leveled = input.deepCopy();
    for (var gem : leveled.path("gem").path("gems")) ((ObjectNode) gem).put("level", 1);
    assertThat(KrakenScoreEngine.preset(input.deepCopy(), TABLES)).isSameAs(first);
    assertThat(KrakenScoreEngine.preset(leveled, TABLES)).isSameAs(first);
    assertThat(first).isEqualTo(KrakenScoreEngine.presetUncached(input, TABLES));
  }

  @Test
  void 지분은_바꿀_수_없다() throws IOException {
    var preset = KrakenScoreEngine.preset(input("g02"), TABLES);
    assertThat(preset.value()).isNotEmpty();
    assertThatThrownBy(() -> preset.value().put("x", 1.0))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void 표가_다르면_그_표로_다시_고른다() throws IOException {
    var input = input("g02");
    var first = KrakenScoreEngine.preset(input, TABLES);
    var other = tables();
    var again = KrakenScoreEngine.preset(input, other);
    assertThat(again).isNotSameAs(first).isEqualTo(first);
  }

  /** 지분 표(WR)에 맞는 줄이 없고 2차 직업 표(xV)에도 없는 딜러: '데이터 없음'(피해 보석 차례로 나눔). */
  @Test
  void 직업_서포터_피해_보석이_바뀌면_다시_고른다() throws IOException {
    var base = input("g02");
    var cores = base.withObject("/arkGrid").putArray("core");
    cores.addObject().put("name", "질서의 해 코어 : 없는 코어").put("point", 20);
    var gems = base.withObject("/gem").putArray("gems");
    gems.addObject().put("skill", "스킬 가").put("type", "damage").put("level", 10).put("valid", true);
    gems.addObject().put("skill", "스킬 나").put("type", "damage").put("level", 10).put("valid", true);
    base.withObject("/profile").put("secondClass", "없는 직업").put("supportCheck", false);
    var fallback = KrakenScoreEngine.preset(base, TABLES);
    assertThat(fallback.fallback()).isTrue();
    assertThat(fallback.value()).containsOnlyKeys("스킬 가", "스킬 나");

    var classKey = TABLES.tables().path("xV").properties().iterator().next().getKey();
    changed(
        base,
        fallback,
        e -> e.withObject("/profile").put("secondClass", classKey),
        p -> assertThat(p.tag()).isEqualTo(classKey));
    changed(
        base,
        fallback,
        e -> e.withObject("/profile").put("supportCheck", true),
        p -> assertThat(p.tag()).isEqualTo("서폿"));
    changed(
        base,
        fallback,
        e ->
            e.withArray("/gem/gems")
                .addObject()
                .put("skill", "스킬 다")
                .put("type", "damage")
                .put("level", 1)
                .put("valid", true),
        p -> assertThat(p.value()).containsOnlyKeys("스킬 가", "스킬 나", "스킬 다"));
    changed(
        base,
        fallback,
        e -> ((ObjectNode) e.withArray("/gem/gems").get(1)).put("valid", false),
        p -> assertThat(p.value()).containsOnlyKeys("스킬 가"));
  }

  /** 지분 표의 줄마다 그 조건을 딱 맞춘 입력에서 코어 포인트와 보석 집합을 바꾸면 다시 고른다. */
  @Test
  void 코어_포인트와_보석_집합이_바뀌면_다시_고른다() throws IOException {
    int coreChanged = 0;
    int gemChanged = 0;
    for (var row : TABLES.tables().path("WR")) {
      var base = matching(row);
      var matched = KrakenScoreEngine.preset(base, TABLES);
      if (!matched.tag().equals(row.path("tag").asString(""))) continue;
      // 앞줄이 먼저 맞는 줄도 있어 바꾼 입력이 같은 프리셋을 고를 수도 있다. 다시 고른 값이 메모 없이 고른 값과 같은지는 늘 보고, 달라진 줄을 센다.
      if (row.path("cores").size() > 0) {
        var after =
            recomputed(
                base,
                matched,
                e -> {
                  var core = (ObjectNode) e.withArray("/arkGrid/core").get(0);
                  core.put("point", core.path("point").asDouble() - 0.5);
                });
        if (!after.equals(matched)) coreChanged++;
      }
      if (row.path("gems").size() > 0) {
        var after = recomputed(base, matched, e -> e.withArray("/gem/gems").remove(0));
        if (!after.equals(matched)) gemChanged++;
      }
    }
    assertThat(coreChanged).isPositive();
    assertThat(gemChanged).isPositive();
  }

  /** 333 전탄과 333 전탄B는 종말의 전조의 빠른 준비로 갈린다. */
  @Test
  void 빠른_준비가_바뀌면_다시_고른다() throws IOException {
    int checked = 0;
    for (var row : TABLES.tables().path("WR")) {
      var tag = row.path("tag").asString("");
      if (!tag.equals("333 전탄") && !tag.equals("333 전탄B")) continue;
      var without = matching(row);
      without.putArray("skills");
      var with = without.deepCopy();
      with.withArray("/skills")
          .addObject()
          .put("name", "종말의 전조")
          .putArray("tripods")
          .addObject()
          .put("name", "빠른 준비");
      var before = KrakenScoreEngine.preset(without, TABLES);
      var after = KrakenScoreEngine.preset(with, TABLES);
      assertThat(after).isEqualTo(KrakenScoreEngine.presetUncached(with, TABLES));
      assertThat(before).isEqualTo(KrakenScoreEngine.presetUncached(without, TABLES));
      assertThat(after.tag()).isNotEqualTo(before.tag());
      checked++;
    }
    assertThat(checked).isPositive();
  }

  /** base를 먼저 고른(메모에 둔) 뒤 change를 적용한 입력은 다시 골라 메모 없이 고른 값과 같고 base의 값과 다르다. */
  private static void changed(
      ObjectNode base,
      KrakenScoreEngine.Preset before,
      Consumer<ObjectNode> change,
      Consumer<KrakenScoreEngine.Preset> check) {
    var after = recomputed(base, before, change);
    assertThat(after).isNotEqualTo(before);
    check.accept(after);
  }

  /** base를 먼저 고른(메모에 둔) 뒤 change를 적용한 입력을 골라, 메모 없이 고른 값과 같은지 본다. */
  private static KrakenScoreEngine.Preset recomputed(
      ObjectNode base, KrakenScoreEngine.Preset before, Consumer<ObjectNode> change) {
    assertThat(KrakenScoreEngine.preset(base, TABLES)).isSameAs(before);
    var copy = base.deepCopy();
    change.accept(copy);
    var after = KrakenScoreEngine.preset(copy, TABLES);
    assertThat(after).isEqualTo(KrakenScoreEngine.presetUncached(copy, TABLES));
    return after;
  }

  private static ObjectNode matching(JsonNode row) throws IOException {
    var copy = input("g02");
    var cores = copy.withObject("/arkGrid").putArray("core");
    for (var want : row.path("cores")) {
      var entry = want.properties().iterator().next();
      cores.addObject().put("name", entry.getKey()).put("point", entry.getValue().asDouble());
    }
    var gems = copy.withObject("/gem").putArray("gems");
    for (var want : row.path("gems")) {
      var entry = want.properties().iterator().next();
      gems.addObject()
          .put("skill", entry.getKey())
          .put("type", entry.getValue().asString(""))
          .put("level", 10)
          .put("valid", true);
    }
    return copy;
  }

  private static ObjectNode input(String name) throws IOException {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + name + ".json")
                .getContentAsString(StandardCharsets.UTF_8));
    return (ObjectNode) doc.path("input").deepCopy();
  }

  private static KrakenScoreEngine.Tables tables() {
    try {
      var doc =
          MAPPER.readTree(
              new ClassPathResource("kraken-score/reference-tables.json")
                  .getContentAsString(StandardCharsets.UTF_8));
      return new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }
}
