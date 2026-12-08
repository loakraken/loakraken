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
 * 딜러 요소(factors) 한 번에 보석 [피해, 쿨감]을 한 번만 잰다(PM 총괄 12-07 S3). 예전에는 두 값을 따로 얻으려 같은 계산을 두 번 했다. 보석 계산만
 * 읽는 표 j1(딜 지분에서 뺄 스킬)을 몇 번 읽는지로 센다.
 */
class KrakenScoreGemsOnceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  @Test
  void 딜러_요소_한_번에_보석은_한_번만_잰다() throws Exception {
    var doc = tablesDoc();
    var counting = new KrakenCountingTables((ObjectNode) doc.path("tables"));
    var tables = new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), counting);
    for (var id : IDS) {
      var input = input(id);
      counting.gemReads = 0;
      KrakenScoreEngine.factors(input, tables);
      assertThat(counting.gemReads).as(id + " 요소 한 번에 보석 계산").isEqualTo(1);
    }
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
