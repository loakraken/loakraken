package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 공격력(attack) 한 번에 무기 공격력은 팔찌를 넣은 값 한 번, 뺀 값 한 번만 잰다(PM 총괄 12-07 S4). 예전에는 팔찌를 넣은 값을 두 번 쟀다. 무기 공격력
 * 계산만 읽는 장비의 무기 칸을 몇 번 읽는지로 센다.
 */
class KrakenScoreWeaponOnceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  /** 장비 칸: 무기 칸을 몇 번 읽는지 센다. */
  static final class CountingEquipment extends ObjectNode {
    int weaponReads;

    CountingEquipment(ObjectNode source) {
      super(JsonNodeFactory.instance);
      setAll(source);
    }

    @Override
    public JsonNode path(String name) {
      if ("weapon".equals(name)) weaponReads++;
      return super.path(name);
    }
  }

  @Test
  void 공격력_한_번에_무기_공격력은_팔찌_넣은_값과_뺀_값을_한_번씩만_잰다() throws Exception {
    var doc = tablesDoc();
    var tables = new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
    int checked = 0;
    for (var id : IDS) {
      var input = (ObjectNode) input(id).deepCopy();
      var armory = (ObjectNode) input.path("armory");
      var counting = new CountingEquipment((ObjectNode) armory.path("equipment"));
      armory.set("equipment", counting);
      KrakenScoreEngine.attack(input, tables);
      assertThat(counting.weaponReads).as(id + " 공격력 한 번에 무기 칸 읽기").isEqualTo(2);
      checked++;
    }
    assertThat(checked).isEqualTo(IDS.size());
  }

  private static JsonNode input(String id) throws Exception {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + id + ".json")
                .getContentAsString(StandardCharsets.UTF_8));
    var raw = doc.path("raw");
    return raw.isMissingNode() ? doc.path("input") : KrakenScoreInputMapper.from(raw);
  }

  private static JsonNode tablesDoc() throws Exception {
    return MAPPER.readTree(
        new ClassPathResource("kraken-score/reference-tables.json")
            .getContentAsString(StandardCharsets.UTF_8));
  }
}
