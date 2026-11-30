package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.market.domain.GemSkillCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 크라켄 점수 빈 보석 칸 채우기(계산 검증 범위 기록 '크라켄 점수 빈 보석 칸 채우기 범위' 12-01): 칸마다 공식 보석 스킬 옵션 가운데 피해 보석이 없는 스킬을
 * 하나씩 넣어 보고 점수가 가장 큰 것을 고른다. 딜 지분 프리셋이 없으면 고를 근거가 없어 점수를 내지 않는다.
 */
class SpecUpKrakenGemFillTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final KrakenScoreEngine.Tables TABLES = tables();
  private final SpecUpKrakenScore score = score();

  /** 보석이 없는 캐릭터(직업 각인 표 프리셋): 첫 칸은 지분이 가장 큰 공식 옵션 스킬, 둘째 칸은 다른 스킬이고 점수가 오른다. */
  @Test
  void 빈_칸은_지분이_큰_공식_옵션_스킬부터_채운다() throws IOException {
    var input = input("g02.json");
    double before = KrakenScoreEngine.dealerScore(input, TABLES);
    var preset = KrakenScoreEngine.preset(input, TABLES);
    assertThat(preset.fallback()).isFalse();

    var one = (ObjectNode) input.deepCopy();
    var chosen = new ArrayList<SpecUpKrakenScore.Fill>();
    assertThat(score.fillGems(one, List.of(new int[] {0, 6}), chosen, false)).isTrue();
    assertThat(chosen).singleElement().satisfies(fill -> assertThat(fill.skill()).isNotNull());
    var first = chosen.getFirst().skill();
    double afterOne = KrakenScoreEngine.dealerScore(one, TABLES);
    assertThat(afterOne).isGreaterThan(before);
    // 고른 스킬은 공식 옵션 가운데 점수가 가장 큰 스킬이다(다른 어느 옵션을 넣어도 더 크지 않음).
    for (var skill : options("기상술사")) {
      var trial = (ObjectNode) input.deepCopy();
      var other = new SpecUpKrakenScore(TABLES, null, true);
      other.gemSkills(className -> List.of(skill));
      if (other.fillGems(trial, List.of(new int[] {0, 6}), new ArrayList<>(), false))
        assertThat(KrakenScoreEngine.dealerScore(trial, TABLES))
            .as(skill)
            .isLessThanOrEqualTo(afterOne);
    }
    assertThat(preset.value()).containsKey(first);

    var two = (ObjectNode) input.deepCopy();
    var both = new ArrayList<SpecUpKrakenScore.Fill>();
    assertThat(score.fillGems(two, List.of(new int[] {3, 6}, new int[] {1, 7}), both, false))
        .isTrue();
    // 레벨이 높은 칸(1번, 7레벨)이 먼저 고르고, 두 칸은 다른 스킬이다.
    assertThat(both).extracting(SpecUpKrakenScore.Fill::slot).containsExactly(1, 3);
    assertThat(both.get(0).skill()).isEqualTo(first);
    assertThat(both.get(1).skill()).isNotEqualTo(both.get(0).skill());
    assertThat(KrakenScoreEngine.dealerScore(two, TABLES)).isGreaterThan(afterOne);
  }

  /** 딜 지분 프리셋이 없고 보석도 없으면('데이터 없음'이 빈 값) 고를 스킬의 근거가 없어 점수를 내지 않는다. */
  @Test
  void 프리셋이_없으면_빈_칸_점수를_내지_않는다() throws IOException {
    var input = input("g02.json");
    ((ObjectNode) input.path("profile")).put("secondClass", "없는 각인");
    if (input.path("arkGrid").isObject()) ((ObjectNode) input.path("arkGrid")).putArray("core");
    assertThat(KrakenScoreEngine.preset(input, TABLES).value()).isEmpty();
    assertThat(score.fillGems(input, List.of(new int[] {0, 6}), new ArrayList<>(), false))
        .isFalse();
  }

  /** 공식 보석 스킬 옵션이 없는 직업(목록 밖)은 기본 공격력만 넣는다(스킬 null, '없음' 행). */
  @Test
  void 옵션이_없으면_기본_공격력만_넣는다() throws IOException {
    var input = input("g02.json");
    ((ObjectNode) input.path("profile")).put("class", "목록에 없는 직업");
    var chosen = new ArrayList<SpecUpKrakenScore.Fill>();
    double before = KrakenScoreEngine.dealerScore(input, TABLES);
    assertThat(score.fillGems(input, List.of(new int[] {0, 6}), chosen, false)).isTrue();
    assertThat(chosen).singleElement().satisfies(fill -> assertThat(fill.skill()).isNull());
    assertThat(input.at("/gem/gems/0/skill").asString()).isEqualTo(SpecUpKrakenScore.NO_SKILL);
    assertThat(input.at("/gem/gems/0/valid").asBoolean(true)).isFalse();
    assertThat(KrakenScoreEngine.dealerScore(input, TABLES)).isGreaterThanOrEqualTo(before);
  }

  private static List<String> options(String className) {
    return catalog().find(className).orElseThrow().skills().stream()
        .map(GemSkillCatalog.GemSkill::name)
        .toList();
  }

  private static ObjectNode input(String file) throws IOException {
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + file)
                .getContentAsString(StandardCharsets.UTF_8));
    return (ObjectNode) doc.path("input").deepCopy();
  }

  private static SpecUpKrakenScore score() {
    var score = new SpecUpKrakenScore(TABLES, null, true);
    // 실제 공식 옵션 목록(market/gem-skill-options.json)의 겁화 스킬, 서비스 GemSkillFilterService.skillNames와 같은
    // 규칙.
    score.gemSkills(
        className ->
            catalog()
                .find(className)
                .map(
                    gemClass ->
                        gemClass.skills().stream()
                            .filter(skill -> skill.kinds().contains("겁화"))
                            .map(GemSkillCatalog.GemSkill::name)
                            .toList())
                .orElse(List.of()));
    return score;
  }

  private static GemSkillCatalog catalog() {
    try (var in = new ClassPathResource("market/gem-skill-options.json").getInputStream()) {
      return MAPPER.readValue(in, GemSkillCatalog.class);
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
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
