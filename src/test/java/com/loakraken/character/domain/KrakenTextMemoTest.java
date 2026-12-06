package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 크라켄 점수 글 메모(PM 총괄 12-07 S2). 메모가 돌려주는 값은 바꾸기 전 엔진이 정규식으로 바로 푼 값과 비트까지 같다(기준은 바꾸기 전 식을 그대로 옮긴
 * {@link KrakenTextOldParse}). 메모를 만드는 도중에 비워도(넘쳐 비우든, 다른 스레드가 비우든) 점수는 같다.
 */
class KrakenTextMemoTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  /** 고정 자료에 없는 모양(쉼표, 소수, 공백, 여러 스탯, 빈 효과 줄)과 목록 연마 후보의 줄. */
  private static final List<String> EXTRA =
      List.of(
          "힘 +1,234",
          "힘 +,5",
          "민첩  +12 지능 +3",
          "힘 +5 힘 +7",
          "치명 +12.5",
          "특화 +1,000",
          "제압 +40",
          "체력 +3,000",
          "효과 부여 가능",
          "  효과  부여  가능  ",
          "[긴급수혈] 체력이 낮을 때 회복",
          "무기 공격력 +3.00%",
          "공격력 +1.55%",
          "",
          " ");

  @Test
  void 모든_고정_자료의_팔찌_줄과_각인_이름은_바꾸기_전_식과_같은_값이다() throws Exception {
    var lines = new LinkedHashSet<String>(EXTRA);
    var names = new LinkedHashSet<String>();
    for (var input : inputs()) collect(input, lines, names);
    assertThat(lines.size()).as("견준 팔찌 줄").isGreaterThan(EXTRA.size() + 20);
    assertThat(names.size()).as("견준 각인 이름").isGreaterThan(10);

    var memo = new KrakenTextMemo();
    for (int pass = 0; pass < 2; pass++) { // 둘째는 메모에서 꺼낸 값
      for (var raw : lines) KrakenTextOldParse.assertLine(memo, raw);
      for (var raw : names) KrakenTextOldParse.assertName(memo, raw);
    }
    assertThat(memo.parsed()).as("서로 다른 글마다 한 번").isEqualTo(lines.size() + names.size());
  }

  @Test
  void 키는_원래_글이라_공백만_다른_줄도_따로_둔다() {
    var memo = new KrakenTextMemo();
    var a = memo.line("힘 +5");
    var b = memo.line("힘  +5");
    assertThat(a.compact()).isEqualTo(b.compact());
    assertThat(memo.parsed()).isEqualTo(2);
    assertThat(memo.line("힘 +5")).isSameAs(a);
  }

  @Test
  void 넘치면_통째로_비우고_값은_그대로다() {
    var memo = new KrakenTextMemo();
    var first = memo.line("치명 +100");
    for (int i = 0; i < KrakenTextMemo.LIMIT; i++) memo.line("특화 +" + i);
    long before = memo.parsed();
    var again = memo.line("치명 +100");
    assertThat(memo.parsed()).as("비운 뒤 다시 풂").isEqualTo(before + 1);
    assertThat(again).isEqualTo(first);
  }

  @Test
  void 점수를_재는_도중에_메모를_비워도_점수는_비트까지_같다() throws Exception {
    var doc = tablesDoc();
    for (var input : inputs()) {
      // 기준: 새 메모로 잰 점수.
      var fresh =
          new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
      Double dealer = dealer(input, fresh);
      Double support = support(input, fresh);

      // 1) 넘쳐 비우기: 한도 바로 아래까지 채워 두면 재는 도중에 통째로 비운다.
      var full = new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
      for (int i = 0; i < KrakenTextMemo.LIMIT - 1; i++) full.text().line("채움 " + i);
      for (int i = 0; i < KrakenTextMemo.LIMIT - 1; i++) full.text().compactName("채움 " + i);
      assertThat(dealer(input, full)).isEqualTo(dealer);
      assertThat(support(input, full)).isEqualTo(support);

      // 2) 다른 스레드가 쉬지 않고 비우는 동안 잰다.
      var shared =
          new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
      var stop = new AtomicBoolean();
      var clearer =
          new Thread(
              () -> {
                while (!stop.get()) shared.text().clear();
              });
      clearer.start();
      try {
        for (int i = 0; i < 5; i++) {
          assertThat(dealer(input, shared)).isEqualTo(dealer);
          assertThat(support(input, shared)).isEqualTo(support);
        }
      } finally {
        stop.set(true);
        clearer.join();
      }
    }
  }

  // ---------------------------------------------------------------- 도움

  /**
   * 딜러 점수. Double로 견주어 비트까지 같은지 본다. 예외를 삼키지 않고 유한한 값을 요구한다(코드 리뷰 #1387 P3): 삼키면 두 번 다 던지는 회귀도 같은
   * 값으로 지나간다.
   */
  private static Double dealer(JsonNode input, KrakenScoreEngine.Tables tables) {
    double score = KrakenScoreEngine.dealerScore(input, tables);
    assertThat(score).as("딜러 점수").isFinite();
    return score;
  }

  /** 서포터 점수(딜러와 같이 유한한 값을 요구한다). */
  private static Double support(JsonNode input, KrakenScoreEngine.Tables tables) {
    double score = KrakenScoreSupport.score(input, tables);
    assertThat(score).as("서포터 점수").isFinite();
    return score;
  }

  private static void collect(JsonNode input, Set<String> lines, Set<String> names) {
    for (var line : input.path("armory").path("accessory").path("bangle").path("option"))
      lines.add(line.asString(""));
    for (var item : input.path("engraving")) names.add(item.path("name").asString(""));
  }

  private static List<JsonNode> inputs() throws Exception {
    var out = new ArrayList<JsonNode>();
    for (var id : IDS) {
      var doc =
          MAPPER.readTree(
              new ClassPathResource("kraken-score/" + id + ".json")
                  .getContentAsString(StandardCharsets.UTF_8));
      var raw = doc.path("raw");
      out.add(raw.isMissingNode() ? doc.path("input") : KrakenScoreInputMapper.from(raw));
    }
    return out;
  }

  private static JsonNode tablesDoc() throws Exception {
    return MAPPER.readTree(
        new ClassPathResource("kraken-score/reference-tables.json")
            .getContentAsString(StandardCharsets.UTF_8));
  }
}
