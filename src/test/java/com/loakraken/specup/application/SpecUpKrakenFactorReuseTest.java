package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.outcome;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.tables;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.application.CombatPowerSimulationService.Change;
import com.loakraken.character.application.CombatPowerSimulationService.Kind;
import com.loakraken.character.domain.KrakenScoreBracelet;
import com.loakraken.character.domain.KrakenScoreEngine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 요소 11개 다시 쓰기(PM 총괄 12-07 (5) 요소 다음). 요소마다 읽는 곳 표(FACTOR_READS)는 손으로 적었으므로 고정 자료 값과 상관없이 모두 본다: 고정
 * 자료마다, 요소마다, 그 요소가 읽지 않는 곳마다 그곳을 다른 모든 고정 자료의 것과 빈 값·없는 값으로 바꿔도 값이 비트까지 같다. 그리고 모든 후보의 Δ점수가 다시 쓰지
 * 않은 점수와 비트까지 같고, 모르는 곳·빈 경로·표가 없는 줄 종류는 모두 새로 잰다.
 */
class SpecUpKrakenFactorReuseTest {
  private static final List<String> FACTORS = KrakenScoreEngine.FACTOR_NAMES;

  /** 일부러 틀린 바탕 값: 다시 쓴 값이면 이 값이 나온다. */
  private static final KrakenScoreEngine.Factors WRONG =
      new KrakenScoreEngine.Factors(2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31);

  @Test
  void 요소_이름과_읽는_곳_표가_요소_칸과_맞는다() {
    assertThat(FACTORS)
        .containsExactly(
            java.util.Arrays.stream(KrakenScoreEngine.Factors.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName)
                .toArray(String[]::new));
    assertThat(KrakenScoreEngine.FACTOR_READS.keySet())
        .containsExactlyInAnyOrderElementsOf(FACTORS);
    for (var reads : KrakenScoreEngine.FACTOR_READS.values())
      assertThat(KrakenScoreBracelet.SECTIONS).containsAll(reads);
  }

  @Test
  void 요소가_읽지_않는_곳을_다른_자료나_빈_값으로_바꿔도_값이_비트까지_같다() throws Exception {
    var inputs = new HashMap<String, ObjectNode>();
    for (var id : IDS) inputs.put(id, sample(id).input());
    var tables = tables();
    int compared = 0;
    var failures = new ArrayList<String>();
    for (var id : IDS) {
      var base = inputs.get(id);
      var expected = KrakenScoreEngine.factors(base, tables);
      for (var section : KrakenScoreBracelet.SECTIONS)
        for (var donor : donors(inputs, id, section)) {
          var swapped = swap(base, section, donor.node());
          for (var factor : FACTORS) {
            if (KrakenScoreEngine.FACTOR_READS.get(factor).contains(section)) continue;
            compared++;
            String got;
            try {
              double actual = KrakenScoreEngine.factor(factor, swapped, tables);
              if (bits(actual) == bits(value(expected, factor))) continue;
              got = "달라짐";
            } catch (RuntimeException exception) {
              got = "예외 " + exception.getClass().getSimpleName();
            }
            failures.add(
                id
                    + " "
                    + factor
                    + " 이(가) 읽지 않는다는 "
                    + section
                    + " 을(를) "
                    + donor.name()
                    + " 로 바꾸니 "
                    + got);
          }
        }
    }
    assertThat(failures).as("읽는 곳 표에 빠진 곳").isEmpty();
    assertThat(compared).as("비교 수").isGreaterThan(IDS.size() * 12 * 20);
  }

  @Test
  void 요소_하나만_잰_값이_요소_11개의_그_칸과_같다() throws Exception {
    var tables = tables();
    for (var id : IDS) {
      var input = sample(id).input();
      var all = KrakenScoreEngine.factors(input, tables);
      for (var factor : FACTORS)
        assertThat(bits(KrakenScoreEngine.factor(factor, input, tables)))
            .as(id + " " + factor)
            .isEqualTo(bits(value(all, factor)));
    }
  }

  @Test
  void 모든_후보의_Δ점수가_다시_쓰지_않은_점수와_비트까지_같다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var tables = tables();
    int compared = 0;
    for (var id : IDS) {
      var sample = sample(id);
      var bracelet = KrakenScoreBracelet.parts(sample.input(), tables);
      var factors = KrakenScoreEngine.factors(sample.input(), tables);
      double before = KrakenScoreEngine.dealerScore(factors, bracelet);
      assertThat(bits(before))
          .as(id + " 바탕 점수")
          .isEqualTo(bits(KrakenScoreEngine.dealerScore(sample.input(), tables)));
      var reuse =
          new SpecUpKrakenScore.Context(sample.input(), before, null, false, bracelet, factors);
      var full = new SpecUpKrakenScore.Context(sample.input(), before, null, false, null, null);
      for (var candidate : candidates(scorer, sample)) {
        var a =
            candidate.edit() != null
                ? scorer.delta(reuse, candidate.edit())
                : scorer.delta(reuse, sample.loadout(), candidate.change());
        var b =
            candidate.edit() != null
                ? scorer.delta(full, candidate.edit())
                : scorer.delta(full, sample.loadout(), candidate.change());
        assertThat(a == null ? null : bits(a))
            .as(id + " " + candidate.kind())
            .isEqualTo(b == null ? null : bits(b));
        if (a != null) compared++;
      }
      if (sample.loadout() != null && sample.loadout().arkGrid() != null)
        for (var slot : sample.loadout().arkGrid().slots()) {
          var a =
              scorer.coreSwapDelta(
                  reuse,
                  sample.loadout(),
                  slot.index(),
                  "고대",
                  Map.of(outcome(false), 1.0),
                  new HashMap<>());
          var b =
              scorer.coreSwapDelta(
                  full,
                  sample.loadout(),
                  slot.index(),
                  "고대",
                  Map.of(outcome(false), 1.0),
                  new HashMap<>());
          assertThat(a == null ? null : bits(a))
              .as(id + " 코어 교체 " + slot.index())
              .isEqualTo(b == null ? null : bits(b));
          if (a != null) compared++;
        }
    }
    assertThat(compared).as("Δ를 비교한 후보").isGreaterThan(IDS.size() * 10);
  }

  @Test
  void 바뀐_곳을_읽지_않는_요소만_바탕에서_온다() throws Exception {
    var tables = tables();
    int checked = 0;
    for (var id : IDS) {
      var input = sample(id).input();
      var full = KrakenScoreEngine.factors(input, tables);
      for (var section : KrakenScoreBracelet.SECTIONS) {
        var got = KrakenScoreEngine.factors(input, tables, WRONG, Set.of(section));
        for (var factor : FACTORS) {
          boolean reads = KrakenScoreEngine.FACTOR_READS.get(factor).contains(section);
          assertThat(bits(value(got, factor)))
              .as(id + " " + section + " " + factor)
              .isEqualTo(bits(value(reads ? full : WRONG, factor)));
        }
        checked++;
      }
    }
    assertThat(checked).as("고정 자료 × 곳").isEqualTo(IDS.size() * 12);
  }

  @Test
  void 모르는_곳이나_빈_경로나_바탕이_없으면_모두_새로_잰다() throws Exception {
    var tables = tables();
    List<Set<String>> unknown =
        List.of(
            Set.of(),
            Set.of("armory"),
            Set.of("armory.accessory"),
            Set.of("armory.accessory.bangle"),
            Set.of("armory.orb"),
            Set.of("stats"),
            Set.of("gem", "profile"),
            Set.of("skills"),
            Set.of("arkPassive"),
            Set.of("arkPassive.evolution"),
            Set.of("arkPassive.leap"));
    for (var id : IDS) {
      var input = sample(id).input();
      var full = KrakenScoreEngine.factors(input, tables);
      for (var written : unknown)
        assertSame(KrakenScoreEngine.factors(input, tables, WRONG, written), full, id + written);
      assertSame(KrakenScoreEngine.factors(input, tables, WRONG, null), full, id + " null");
      assertSame(
          KrakenScoreEngine.factors(input, tables, null, Set.of("gem")), full, id + " 바탕 없음");
    }
  }

  /** 줄 종류마다 쓰는 곳: 표에 있는 종류는 아는 곳만, 표가 없는 종류는 빈 경로라 요소를 모두 새로 잰다. */
  @Test
  void 쓰는_곳_표가_없는_줄_종류는_요소를_모두_새로_잰다() throws Exception {
    var tables = tables();
    var input = sample(IDS.get(0)).input();
    var full = KrakenScoreEngine.factors(input, tables);
    int unmapped = 0;
    for (var kind : Kind.values()) {
      var written = SpecUpKrakenScore.sections(SpecUpKrakenScore.writes(change(kind)));
      if (written.isEmpty()) {
        assertSame(KrakenScoreEngine.factors(input, tables, WRONG, written), full, kind.name());
        unmapped++;
      } else assertThat(KrakenScoreBracelet.SECTIONS).as(kind.name()).containsAll(written);
    }
    assertThat(unmapped).as("쓰는 곳 표가 없는 줄 종류").isPositive();
    var wholeAccessory =
        SpecUpKrakenScore.sections(
            SpecUpKrakenScore.writes(new SpecUpKrakenScore.Polish(null, List.of())));
    assertSame(KrakenScoreEngine.factors(input, tables, WRONG, wholeAccessory), full, "연마 부위 없음");
  }

  private static Change change(Kind kind) {
    return new Change(
        kind, null, null, null, null, null, null, null, null, null, null, null, null, null);
  }

  private static void assertSame(
      KrakenScoreEngine.Factors actual, KrakenScoreEngine.Factors expected, String as) {
    for (var factor : FACTORS)
      assertThat(bits(value(actual, factor)))
          .as(as + " " + factor)
          .isEqualTo(bits(value(expected, factor)));
  }

  private record Donor(String name, JsonNode node) {}

  /** 곳 section을 바꿀 값: 다른 모든 고정 자료의 것(없으면 없는 값), 빈 값, 없는 값(null). */
  private static List<Donor> donors(Map<String, ObjectNode> inputs, String self, String section) {
    var out = new ArrayList<Donor>();
    for (var id : IDS) {
      if (id.equals(self)) continue;
      var node = at(inputs.get(id), section);
      out.add(new Donor(id, node == null ? null : node.deepCopy()));
    }
    var own = at(inputs.get(self), section);
    var mapper = SpecUpKrakenCopyFixtures.MAPPER;
    out.add(
        new Donor(
            "빈 값",
            own != null && own.isArray() ? mapper.createArrayNode() : mapper.createObjectNode()));
    out.add(new Donor("없는 값", null));
    return out;
  }

  private static JsonNode at(JsonNode root, String section) {
    JsonNode node = root;
    for (var key : section.split("\\.")) {
      node = node.get(key);
      if (node == null) return null;
    }
    return node;
  }

  /** base의 사본에서 section을 node로 바꾼다(null이면 지운다). 가는 길의 객체가 없으면 만든다. */
  private static ObjectNode swap(ObjectNode base, String section, JsonNode node) {
    var copy = base.deepCopy();
    var keys = section.split("\\.");
    ObjectNode parent = copy;
    for (int i = 0; i < keys.length - 1; i++) {
      ObjectNode next;
      if (parent.get(keys[i]) instanceof ObjectNode existing) next = existing;
      else {
        if (node == null) return copy;
        next = parent.putObject(keys[i]);
      }
      parent = next;
    }
    var last = keys[keys.length - 1];
    if (node == null) parent.remove(last);
    else parent.set(last, node.deepCopy());
    return copy;
  }

  private static double value(KrakenScoreEngine.Factors f, String name) {
    return switch (name) {
      case "attack" -> f.attack();
      case "evolution" -> f.evolution();
      case "enlightenment" -> f.enlightenment();
      case "leap" -> f.leap();
      case "additionalDamage" -> f.additionalDamage();
      case "enemyDamage" -> f.enemyDamage();
      case "gemDamage" -> f.gemDamage();
      case "gemCooldown" -> f.gemCooldown();
      case "stats" -> f.stats();
      case "esther" -> f.esther();
      case "orb" -> f.orb();
      default -> throw new AssertionError(name);
    };
  }

  private static long bits(double value) {
    return Double.doubleToRawLongBits(value);
  }
}
