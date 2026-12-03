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

  /**
   * 지분이 없는 스킬(프리셋 값에 없고 넣어도 다른 프리셋이 맞지 않음)은 기본 공격력만 넣은 점수와 같다. 그래서 재지 않고, 그런 스킬만 남으면 기본 공격력만으로
   * 알린다(같은 점수에 첫 옵션 이름을 대지 않음, 계산 검증 12-01 P2).
   */
  @Test
  void 지분_없는_스킬은_기본_공격력만과_같아_고르지_않는다() throws IOException {
    var input = input("g02.json");
    var preset = KrakenScoreEngine.preset(input, TABLES);
    var flips = presetGemSkills();
    var plain =
        options("기상술사").stream()
            .filter(skill -> !preset.value().containsKey(skill) && !flips.contains(skill))
            .toList();
    assertThat(plain).isNotEmpty();

    var base = (ObjectNode) input.deepCopy();
    base.withArray("/gem/gems").add(row(SpecUpKrakenScore.NO_SKILL, false));
    double baseScore = KrakenScoreEngine.dealerScore(base, TABLES);
    for (var skill : plain) {
      var trial = (ObjectNode) input.deepCopy();
      trial.withArray("/gem/gems").add(row(skill, true));
      assertThat(KrakenScoreEngine.dealerScore(trial, TABLES)).as(skill).isEqualTo(baseScore);
    }

    var only = new SpecUpKrakenScore(TABLES, null, true);
    only.gemSkills(className -> plain);
    var chosen = new ArrayList<SpecUpKrakenScore.Fill>();
    var filled = (ObjectNode) input.deepCopy();
    assertThat(only.fillGems(filled, List.of(new int[] {0, 6}), chosen, false)).isTrue();
    assertThat(chosen).singleElement().satisfies(fill -> assertThat(fill.skill()).isNull());
    assertThat(filled.at("/gem/gems/0/valid").asBoolean(true)).isFalse();
  }

  /**
   * 한 추천 순서 안의 기억: 같은 프리셋·같은 채우기 수면 처음 고른 스킬 차례를 레벨이 높은 칸부터 다시 쓴다. 칸·레벨이 달라도 새로 고른 결과와 같고(점수도 같음),
   * 채우기 수가 다르면 다시 고른다.
   */
  @Test
  void 같은_수의_채우기는_기억한_스킬_차례를_다시_쓴다() throws IOException {
    var input = input("g02.json");
    var memo = new java.util.HashMap<String, List<SpecUpKrakenScore.Fill>>();
    var primed = (ObjectNode) input.deepCopy();
    assertThat(
            score.fillGems(
                primed,
                List.of(new int[] {0, 8}, new int[] {2, 6}, new int[] {4, 7}),
                new ArrayList<>(),
                false,
                memo))
        .isTrue();
    assertThat(memo).hasSize(1);

    // 다른 칸·레벨: 기억을 쓰면 옵션을 다시 재지 않는데(옵션 목록을 비워도) 새로 고른 결과와 같다.
    var levels = List.of(new int[] {3, 6}, new int[] {1, 7}, new int[] {5, 6});
    var fresh = new ArrayList<SpecUpKrakenScore.Fill>();
    var freshInput = (ObjectNode) input.deepCopy();
    assertThat(score.fillGems(freshInput, levels, fresh, false)).isTrue();
    var empty = new SpecUpKrakenScore(TABLES, null, true);
    empty.gemSkills(className -> List.of());
    var again = new ArrayList<SpecUpKrakenScore.Fill>();
    var memoInput = (ObjectNode) input.deepCopy();
    assertThat(empty.fillGems(memoInput, levels, again, false, memo)).isTrue();
    assertThat(again).isEqualTo(fresh);
    assertThat(again).extracting(SpecUpKrakenScore.Fill::slot).containsExactly(1, 3, 5);
    assertThat(again.get(0).skill()).isNotNull();
    assertThat(again.get(1).skill()).isNotNull().isNotEqualTo(again.get(0).skill());
    assertThat(KrakenScoreEngine.dealerScore(memoInput, TABLES))
        .isEqualTo(KrakenScoreEngine.dealerScore(freshInput, TABLES));

    var other = new ArrayList<SpecUpKrakenScore.Fill>();
    assertThat(
            empty.fillGems(
                (ObjectNode) input.deepCopy(), List.of(new int[] {0, 7}), other, false, memo))
        .isTrue();
    assertThat(other).singleElement().satisfies(fill -> assertThat(fill.skill()).isNull());
    assertThat(memo).hasSize(2);
  }

  /**
   * 서포터(계산 검증 12-01 W-SO P1): 딜 지분 프리셋이 없어도 서포터 점수식이 읽는 스킬(공증 A·B, 아피강 묶음)을 넣어 보고 점수로 고른다. 도화가 서포터
   * 표본(g04)에서 공증 B(묵법 : 해우물) 9레벨 피해 보석을 빼고 9레벨로 채우면 해우물을 고르고 점수가 원래와 같다.
   */
  @Test
  void 서포터는_점수식이_읽는_스킬에_넣어_보고_고른다() throws IOException {
    var original = input("g04.json");
    assertThat(original.at("/profile/supportCheck").asBoolean(false)).isTrue();
    double before = com.loakraken.character.domain.KrakenScoreSupport.score(original, TABLES);

    var input = (ObjectNode) original.deepCopy();
    var rows = (tools.jackson.databind.node.ArrayNode) input.at("/gem/gems");
    int removed = -1;
    for (int i = 0; i < rows.size(); i++)
      if ("묵법 : 해우물".equals(rows.get(i).path("skill").asString())
          && "damage".equals(rows.get(i).path("type").asString())) removed = i;
    assertThat(removed).isNotNegative();
    assertThat(rows.get(removed).path("level").asInt()).isEqualTo(9);
    rows.remove(removed);
    double without = com.loakraken.character.domain.KrakenScoreSupport.score(input, TABLES);
    assertThat(without).isLessThan(before);

    var chosen = new ArrayList<SpecUpKrakenScore.Fill>();
    assertThat(score.fillGems(input, List.of(new int[] {2, 9}), chosen, true)).isTrue();
    assertThat(chosen)
        .singleElement()
        .satisfies(fill -> assertThat(fill.skill()).isEqualTo("묵법 : 해우물"));
    assertThat(com.loakraken.character.domain.KrakenScoreSupport.score(input, TABLES))
        .isCloseTo(before, org.assertj.core.data.Offset.offset(1e-6));

    // 서포터 점수식이 읽지 않는 스킬만 남으면 기본 공격력만이다.
    var plain = new SpecUpKrakenScore(TABLES, null, true);
    plain.gemSkills(className -> List.of("필법 : 콩콩이", "묵법 : 난치기"));
    var none = new ArrayList<SpecUpKrakenScore.Fill>();
    var other = (ObjectNode) original.deepCopy();
    ((tools.jackson.databind.node.ArrayNode) other.at("/gem/gems")).remove(removed);
    assertThat(plain.fillGems(other, List.of(new int[] {2, 9}), none, true)).isTrue();
    assertThat(none).singleElement().satisfies(fill -> assertThat(fill.skill()).isNull());
  }

  /** 보석 칸 화면 이름은 1부터(칸 0 → 1번, 칸 10 → 11번, 프론트2 12-01). */
  @Test
  void 보석_칸_이름은_1부터_센다() {
    assertThat(SpecUpService.gemSlotLabel(0)).isEqualTo("보석 1번");
    assertThat(SpecUpService.gemSlotLabel(10)).isEqualTo("보석 11번");
  }

  private static ObjectNode row(String skill, boolean valid) {
    var row = MAPPER.createObjectNode();
    row.put("level", 6);
    row.put("type", "damage");
    row.put("skill", skill);
    row.put("attackBonus", gemPct6());
    row.put("valid", valid);
    return row;
  }

  /** 6레벨 겁화(4티어) 기본 공격력 %: 채우기가 넣는 값과 같게 실제 행에서 읽는다. */
  private static double gemPct6() {
    try {
      var input = input("g02.json");
      var filled = (ObjectNode) input.deepCopy();
      var only = new SpecUpKrakenScore(TABLES, null, true);
      only.gemSkills(className -> List.of());
      only.fillGems(filled, List.of(new int[] {0, 6}), new ArrayList<>(), false);
      return filled.at("/gem/gems/0/attackBonus").asDouble();
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static java.util.Set<String> presetGemSkills() {
    var names = new java.util.HashSet<String>();
    for (var preset : TABLES.tables().path("WR"))
      for (var want : preset.path("gems"))
        for (var entry : want.properties()) names.add(entry.getKey());
    return names;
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
