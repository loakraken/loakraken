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
 * 팔찌 총배율 값 다시 쓰기(PM 총괄 12-07 (5) 팔찌 먼저). 값마다 읽는 곳 표(READS)는 손으로 적었으므로 고정 자료 값과 상관없이 모두 본다: 고정 자료마다,
 * 값마다, 그 값이 읽지 않는 곳마다 그곳을 다른 모든 고정 자료의 것과 빈 값·없는 값으로 바꿔도 값이 비트까지 같다. 그리고 모든 후보의 Δ점수가 다시 쓰지 않은 점수와
 * 비트까지 같고, 모르는 곳·빈 경로·표가 없는 줄 종류는 모두 새로 잰다.
 */
class SpecUpKrakenBraceletReuseTest {
  private static final List<String> PARTS =
      List.of("g", "p", "r", "w", "speed", "i", "staggered", "x");

  /** 일부러 틀린 바탕 값: 다시 쓴 값이면 이 값이 나온다. */
  private static final KrakenScoreBracelet.Parts WRONG =
      new KrakenScoreBracelet.Parts(false, 2, 3, 5, 7, 11, 13, 17, 19);

  @Test
  void 값이_읽지_않는_곳을_다른_자료나_빈_값으로_바꿔도_값이_비트까지_같다() throws Exception {
    var inputs = new HashMap<String, ObjectNode>();
    for (var id : IDS) inputs.put(id, sample(id).input());
    var tables = tables();
    int compared = 0;
    var failures = new ArrayList<String>();
    for (var id : IDS) {
      var base = inputs.get(id);
      var expected = KrakenScoreBracelet.parts(base, tables);
      for (var section : KrakenScoreBracelet.SECTIONS)
        for (var donor : donors(inputs, id, section)) {
          var swapped = swap(base, section, donor.node());
          var actual = KrakenScoreBracelet.parts(swapped, tables);
          for (var part : PARTS) {
            if (KrakenScoreBracelet.READS.get(part).contains(section)) continue;
            compared++;
            if (bits(value(actual, part)) != bits(value(expected, part)))
              failures.add(
                  id
                      + " "
                      + part
                      + " 이(가) 읽지 않는다는 "
                      + section
                      + " 을(를) "
                      + donor.name()
                      + " 로 바꾸니 달라짐");
          }
        }
    }
    assertThat(failures).as("읽는 곳 표에 빠진 곳").isEmpty();
    assertThat(compared).as("비교 수").isGreaterThan(IDS.size() * 12 * 20);
  }

  @Test
  void 모든_후보의_Δ점수가_다시_쓰지_않은_점수와_비트까지_같다() throws Exception {
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var tables = tables();
    int compared = 0;
    int reusedSomewhere = 0;
    for (var id : IDS) {
      var sample = sample(id);
      var bracelet = KrakenScoreBracelet.parts(sample.input(), tables);
      double before = KrakenScoreEngine.dealerScore(sample.input(), tables, bracelet);
      assertThat(bits(before))
          .as(id + " 바탕 점수")
          .isEqualTo(bits(KrakenScoreEngine.dealerScore(sample.input(), tables)));
      var reuse = new SpecUpKrakenScore.Context(sample.input(), before, null, false, bracelet);
      var full = new SpecUpKrakenScore.Context(sample.input(), before, null, false, null);
      if (!bracelet.one()) reusedSomewhere++;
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
    assertThat(reusedSomewhere).as("팔찌가 있는 고정 자료").isPositive();
    assertThat(compared).as("Δ를 비교한 후보").isGreaterThan(IDS.size() * 10);
  }

  @Test
  void 바뀐_곳을_읽지_않는_값만_바탕에서_온다() throws Exception {
    var tables = tables();
    int checked = 0;
    for (var id : IDS) {
      var input = sample(id).input();
      var full = KrakenScoreBracelet.parts(input, tables);
      if (full.one()) continue;
      for (var section : KrakenScoreBracelet.SECTIONS) {
        var got = KrakenScoreBracelet.parts(input, tables, WRONG, Set.of(section));
        for (var part : PARTS) {
          boolean reads = KrakenScoreBracelet.READS.get(part).contains(section);
          assertThat(bits(value(got, part)))
              .as(id + " " + section + " " + part)
              .isEqualTo(bits(value(reads ? full : WRONG, part)));
        }
        checked++;
      }
    }
    assertThat(checked).as("팔찌가 있는 고정 자료 × 곳").isPositive();
  }

  @Test
  void 모르는_곳이나_빈_경로나_바탕이_없으면_모두_새로_잰다() throws Exception {
    var tables = tables();
    List<Set<String>> unknown =
        new ArrayList<>(
            List.of(
                Set.of(),
                Set.of("armory.accessory"),
                Set.of("armory.accessory.bangle"),
                Set.of("stats"),
                Set.of("gem", "profile"),
                Set.of("arkPassive"),
                Set.of("arkPassive.evolution")));
    int checked = 0;
    for (var id : IDS) {
      var input = sample(id).input();
      var full = KrakenScoreBracelet.parts(input, tables);
      if (full.one()) continue;
      for (var written : unknown) {
        assertSame(KrakenScoreBracelet.parts(input, tables, WRONG, written), full, id + written);
        checked++;
      }
      assertSame(KrakenScoreBracelet.parts(input, tables, WRONG, null), full, id + " null");
      assertSame(
          KrakenScoreBracelet.parts(input, tables, null, Set.of("gem")), full, id + " 바탕 없음");
    }
    assertThat(checked).isPositive();
  }

  /** 줄 종류마다 쓰는 곳: 표에 있는 종류는 아는 곳만, 표가 없는 종류는 빈 경로라 모두 새로 잰다. */
  @Test
  void 쓰는_곳_표가_없는_줄_종류는_모두_새로_잰다() throws Exception {
    var tables = tables();
    var input = firstWithBangle(tables);
    var full = KrakenScoreBracelet.parts(input, tables);
    var mapped =
        Set.of(
            Kind.GEM_LEVEL,
            Kind.ENGRAVING_LEVEL,
            Kind.EQUIPMENT_QUALITY,
            Kind.EQUIPMENT_REFINE,
            Kind.EQUIPMENT_ADVANCED_REFINE,
            Kind.ARM_GUARD,
            Kind.ARK_GRID_CORE);
    for (var kind : Kind.values()) {
      var written = SpecUpKrakenScore.sections(SpecUpKrakenScore.writes(change(kind)));
      if (mapped.contains(kind))
        assertThat(KrakenScoreBracelet.SECTIONS).as(kind.name()).containsAll(written);
      else {
        assertThat(written).as(kind.name()).isEmpty();
        assertSame(KrakenScoreBracelet.parts(input, tables, WRONG, written), full, kind.name());
      }
    }
    List<SpecUpKrakenScore.Edit> edits =
        List.of(
            new SpecUpKrakenScore.Karma(1),
            new SpecUpKrakenScore.Stone(Map.of("a", 1)),
            new SpecUpKrakenScore.Polish("ring1", List.of()),
            new SpecUpKrakenScore.Avatar(1, 1));
    for (var edit : edits)
      assertThat(KrakenScoreBracelet.SECTIONS)
          .as(edit.getClass().getSimpleName())
          .containsAll(SpecUpKrakenScore.sections(SpecUpKrakenScore.writes(edit)));
    // 부위를 모르는 연마는 장신구 전체(모르는 곳)라 모두 새로 잰다.
    var wholeAccessory =
        SpecUpKrakenScore.sections(
            SpecUpKrakenScore.writes(new SpecUpKrakenScore.Polish(null, List.of())));
    assertSame(KrakenScoreBracelet.parts(input, tables, WRONG, wholeAccessory), full, "연마 부위 없음");
  }

  private static JsonNode firstWithBangle(KrakenScoreEngine.Tables tables) throws Exception {
    for (var id : IDS) {
      var input = sample(id).input();
      if (!KrakenScoreBracelet.parts(input, tables).one()) return input;
    }
    throw new AssertionError("팔찌가 있는 고정 자료가 없다");
  }

  private static Change change(Kind kind) {
    return new Change(
        kind, null, null, null, null, null, null, null, null, null, null, null, null, null);
  }

  private static void assertSame(
      KrakenScoreBracelet.Parts actual, KrakenScoreBracelet.Parts expected, String as) {
    assertThat(actual.one()).as(as).isEqualTo(expected.one());
    for (var part : PARTS)
      assertThat(bits(value(actual, part)))
          .as(as + " " + part)
          .isEqualTo(bits(value(expected, part)));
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

  private static double value(KrakenScoreBracelet.Parts parts, String name) {
    return switch (name) {
      case "g" -> parts.g();
      case "p" -> parts.p();
      case "r" -> parts.r();
      case "w" -> parts.w();
      case "speed" -> parts.speed();
      case "i" -> parts.i();
      case "staggered" -> parts.staggered();
      case "x" -> parts.x();
      default -> throw new AssertionError(name);
    };
  }

  private static long bits(double value) {
    return Double.doubleToRawLongBits(value);
  }
}
