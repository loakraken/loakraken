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
 * 딜러 점수 한 번(팔찌 합계 한 번)에 속도는 많아야 한 번만 잰다(PM 총괄 12-07 S5a). 예전에는 치적, 질풍노도 치피, 공속 비가 각자 다시 쟀다. 속도 계산만
 * 읽는 표 HZ를 코어마다 한 번 읽으므로, 읽은 수가 0이거나 코어 수와 같아야 한다.
 */
class KrakenScoreSpeedsOnceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  @Test
  void 딜러_점수_한_번에_속도는_많아야_한_번만_잰다() throws Exception {
    var doc = tablesDoc();
    var counting = new KrakenCountingTables((ObjectNode) doc.path("tables"));
    var tables = new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), counting);
    int measured = 0;
    for (var id : IDS) {
      var input = input(id);
      int cores = input.path("arkGrid").path("core").size();
      counting.speedReads = 0;
      KrakenScoreEngine.dealerScore(input, tables);
      assertThat(counting.speedReads).as(id + " 점수 한 번에 속도 표 읽기").isIn(0, cores);
      if (cores > 0 && counting.speedReads == cores) measured++;
    }
    // 빈 비교가 아니다: 속도를 잰 고정 자료가 있다.
    assertThat(measured).isGreaterThan(0);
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
