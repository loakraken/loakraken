package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 정리 PR(PM 총괄 12-07)의 값이 예전과 비트까지 같다. 요소 계산은 팔찌를 뺀 공격력만 쓰므로 그 값만 재는 메서드를 쓰고(팔찌를 넣은 스탯·무기 공격력은 재지
 * 않음), 보주 이름 식은 한 번만 만든다. 점수 고정 자료 전부(딜러·서포터, 표본 A·B)로 본다.
 */
class KrakenScoreSideFindsTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  @Test
  void 팔찌_뺀_공격력만_잰_값이_공격력_전체의_그_칸과_비트까지_같고_무기_칸은_한_번만_읽는다() throws Exception {
    var tables = tables();
    int checked = 0;
    for (var id : IDS) {
      var input = input(id);
      long expected =
          Double.doubleToRawLongBits(KrakenScoreEngine.attack(input, tables).attackNoBracelet());
      assertThat(Double.doubleToRawLongBits(KrakenScoreEngine.attackNoBracelet(input, tables)))
          .as(id)
          .isEqualTo(expected);
      assertThat(Double.doubleToRawLongBits(KrakenScoreEngine.factors(input, tables).attack()))
          .as(id + " 요소의 공격력 칸")
          .isEqualTo(expected);
      assertThat(Double.doubleToRawLongBits(KrakenScoreEngine.factor("attack", input, tables)))
          .as(id + " 요소 하나")
          .isEqualTo(expected);
      var copy = (ObjectNode) input.deepCopy();
      var armory = (ObjectNode) copy.path("armory");
      var counting =
          new KrakenScoreWeaponOnceTest.CountingEquipment((ObjectNode) armory.path("equipment"));
      armory.set("equipment", counting);
      KrakenScoreEngine.attackNoBracelet(copy, tables);
      assertThat(counting.weaponReads).as(id + " 무기 칸 읽기(팔찌 뺀 값 한 번)").isEqualTo(1);
      checked++;
    }
    assertThat(checked).isEqualTo(IDS.size());
  }

  @Test
  void 보주_이름_식은_예전_식과_같다() {
    assertThat(KrakenScoreEngine.ORB_20.pattern())
        .isEqualTo("영험한 비전의 보주|신비로운 투영의 보주|응축된 자연의 보주|눈부신 비전의 보주");
    assertThat(KrakenScoreEngine.ORB_14.pattern()).isEqualTo("신성한 자연의 보주|온화한 투영의 보주|생명의 대지 보주");
    assertThat(KrakenScoreEngine.ORB_20.flags()).isZero();
    assertThat(KrakenScoreEngine.ORB_14.flags()).isZero();
  }

  private static KrakenScoreEngine.Tables tables() throws Exception {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/reference-tables.json")
                .getContentAsString(StandardCharsets.UTF_8));
    return new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
  }

  private static JsonNode input(String id) throws Exception {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + id + ".json")
                .getContentAsString(StandardCharsets.UTF_8));
    var raw = doc.path("raw");
    return raw.isMissingNode() ? doc.path("input") : KrakenScoreInputMapper.from(raw);
  }
}
