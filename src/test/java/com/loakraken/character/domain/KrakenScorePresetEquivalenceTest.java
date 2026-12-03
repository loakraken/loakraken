package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 딜 지분 프리셋 고르기를 빠르게 바꾼 뒤에도(표를 한 번 읽고 입력의 코어·보석을 한 번 모음) 예전 식과 같은 프리셋을 고른다. 예전 식은 아래에 그대로 옮겨 두고, 시험
 * 입력 전부와 표의 줄마다 맞추거나 한 끗 모자라게 만든 입력에서 비교한다.
 */
class KrakenScorePresetEquivalenceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final KrakenScoreEngine.Tables TABLES = tables();
  private static final List<String> FIXTURES =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  @Test
  void 시험_입력과_그_변형에서_예전_식과_같은_프리셋을_고른다() throws IOException {
    int compared = 0;
    for (var name : FIXTURES) {
      var input = input(name);
      // 점수 입력이 아닌 고정 자료(입력 없이 결과만 담은 것)는 건너뛴다.
      if (input == null) continue;
      compared += compare(name, input);
      // 보석을 하나씩 뺀다(보석 조건이 풀림).
      var gems = input.path("gem").path("gems");
      for (int i = 0; i < gems.size(); i++) {
        var copy = (ObjectNode) input.deepCopy();
        ((ArrayNode) copy.path("gem").path("gems")).remove(i);
        compared += compare(name + " -gem" + i, copy);
      }
      // 코어를 하나씩 빼거나 포인트를 1 낮춘다(코어 조건이 풀림).
      var cores = input.path("arkGrid").path("core");
      for (int i = 0; i < cores.size(); i++) {
        var copy = (ObjectNode) input.deepCopy();
        ((ArrayNode) copy.path("arkGrid").path("core")).remove(i);
        compared += compare(name + " -core" + i, copy);
        var lower = (ObjectNode) input.deepCopy();
        var core = (ObjectNode) lower.path("arkGrid").path("core").get(i);
        core.put("point", core.path("point").asDouble() - 1);
        compared += compare(name + " core" + i + "-1", lower);
        // 같은 이름 코어가 하나 더 있고 그 포인트가 NaN이어도 원래 코어로 맞는다.
        var twin = (ObjectNode) input.deepCopy();
        var twins = (ArrayNode) twin.path("arkGrid").path("core");
        twins.add(twins.get(i).deepCopy());
        ((ObjectNode) twins.get(twins.size() - 1)).put("point", Double.NaN);
        compared += compare(name + " core" + i + " NaN twin", twin);
      }
    }
    assertThat(compared).isGreaterThan(100);
  }

  /** 표의 줄마다 그 조건을 딱 맞춘 입력과 코어 포인트가 0.5 모자란 입력을 만들어 비교한다(대부분의 줄이 한 번은 맞음). */
  @Test
  void 표의_줄마다_맞춘_입력과_모자란_입력에서_예전_식과_같다() throws IOException {
    var base = input("g02");
    int matched = 0;
    for (var row : TABLES.tables().path("WR")) {
      for (double short_ : new double[] {0, 0.5}) {
        var copy = (ObjectNode) base.deepCopy();
        var cores = copy.withObject("/arkGrid").putArray("core");
        for (var want : row.path("cores")) {
          var entry = want.properties().iterator().next();
          cores
              .addObject()
              .put("name", entry.getKey())
              .put("point", entry.getValue().asDouble() - short_);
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
        compare(row.path("tag").asString("") + " short " + short_, copy);
        if (short_ == 0
            && KrakenScoreEngine.preset(copy, TABLES).tag().equals(row.path("tag").asString("")))
          matched++;
      }
    }
    // 앞줄이 먼저 맞는 줄도 있어 모두는 아니다. 맞춘 줄이 실제로 골라지는지 센다.
    System.out.println("WR rows " + TABLES.tables().path("WR").size() + " matched " + matched);
    assertThat(matched).isGreaterThan(TABLES.tables().path("WR").size() / 2);
  }

  private static int compare(String label, ObjectNode input) {
    var now = KrakenScoreEngine.preset(input, TABLES);
    var before = legacy(input, TABLES.tables());
    assertThat(now).as(label).isEqualTo(before);
    return 1;
  }

  // ---------------------------------------------------------------- 예전 식(바꾸기 전 그대로)

  private static KrakenScoreEngine.Preset legacy(JsonNode e, JsonNode tables) {
    var cores = e.path("arkGrid").path("core");
    var gems = e.path("gem").path("gems");
    var skills = e.path("skills");
    var secondClass = e.path("profile").path("secondClass").asString("");
    boolean support = e.path("profile").path("supportCheck").asBoolean(false);
    for (var preset : tables.path("WR")) {
      boolean hasCores = preset.path("cores").size() > 0;
      boolean coresMatch = true;
      for (var want : preset.path("cores")) {
        var entry = want.properties().iterator().next();
        var wantName = coreName(entry.getKey());
        double min = entry.getValue().asDouble();
        boolean found = false;
        for (var core : cores)
          if (coreName(core.path("name").asString("")).equals(wantName)
              && core.path("point").asDouble() >= min) found = true;
        if (!found) coresMatch = false;
      }
      boolean hasGems = preset.path("gems").size() > 0;
      boolean gemsMatch = true;
      for (var want : preset.path("gems")) {
        var entry = want.properties().iterator().next();
        boolean found = false;
        for (var gem : gems)
          if (entry.getKey().equals(gem.path("skill").asString(null))
              && entry.getValue().asString("").equals(gem.path("type").asString(null)))
            found = true;
        if (!found) gemsMatch = false;
      }
      boolean matches =
          hasCores && hasGems && coresMatch && gemsMatch
              || hasCores && !hasGems && coresMatch
              || !hasCores && hasGems && gemsMatch;
      var tag = preset.path("tag").asString("");
      boolean tagOk =
          tag.equals("333 전탄") ? quickReady(skills) : !tag.equals("333 전탄B") || !quickReady(skills);
      if (matches && tagOk)
        return new KrakenScoreEngine.Preset(tag, shares(preset.path("value")), false);
    }
    var byClass = tables.path("xV").path(secondClass);
    if (KrakenScoreEngine.truthy(byClass))
      return new KrakenScoreEngine.Preset(secondClass, shares(byClass), false);
    if (support) return new KrakenScoreEngine.Preset("서폿", Map.of(), false);
    var value = new LinkedHashMap<String, Double>();
    var damage = new ArrayList<JsonNode>();
    for (var gem : gems)
      if ("damage".equals(gem.path("type").asString(""))
          && gem.path("valid").asBoolean(false)
          && !"없음".equals(gem.path("skill").asString(""))) damage.add(gem);
    if (!damage.isEmpty()) {
      double a = Math.floor(1.0 / damage.size() * 100) / 100;
      for (var gem : damage) value.merge(gem.path("skill").asString(""), a, Double::sum);
    }
    return new KrakenScoreEngine.Preset("데이터 없음", value, true);
  }

  private static String coreName(String name) {
    int t = name.indexOf("코어 :");
    return (t == -1 ? name : name.substring(t + 4)).trim();
  }

  private static boolean quickReady(JsonNode skills) {
    for (var skill : skills)
      if ("종말의 전조".equals(skill.path("name").asString("")))
        for (var tripod : skill.path("tripods"))
          if ("빠른 준비".equals(tripod.path("name").asString(""))) return true;
    return false;
  }

  private static Map<String, Double> shares(JsonNode value) {
    var result = new LinkedHashMap<String, Double>();
    if (value.isArray())
      for (var item : value)
        for (var entry : item.properties()) result.put(entry.getKey(), entry.getValue().asDouble());
    else
      for (var entry : value.properties()) result.put(entry.getKey(), entry.getValue().asDouble());
    return result;
  }

  private static ObjectNode input(String name) throws IOException {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + name + ".json")
                .getContentAsString(StandardCharsets.UTF_8));
    var input = doc.path("input");
    return input.isObject() ? (ObjectNode) input.deepCopy() : null;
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
