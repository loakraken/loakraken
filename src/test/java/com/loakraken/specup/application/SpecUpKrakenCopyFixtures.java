package com.loakraken.specup.application;

import com.loakraken.character.application.CombatPowerSimulationService.Change;
import com.loakraken.character.application.CombatPowerSimulationService.Kind;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CombatPowerRefineModel;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 점수 입력 사본 시험의 고정 자료와 후보: 고정 자료마다 목록 후보의 모든 편집 종류를 만든다(PM 총괄 12-07 S1). */
final class SpecUpKrakenCopyFixtures {
  static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** l01의 투구를 업화 이름으로 바꾼 표본(상급 재련 후보가 적용되는 장비, 표본에 업화 장비가 없음). */
  static final String UPGRADE = "l01-upgrade";

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05", UPGRADE);

  record Sample(String id, ObjectNode input, CharacterLoadout loadout) {}

  /** 편집 종류(Kind 또는 Edit 이름)와 후보. */
  record Candidate(String kind, Change change, SpecUpKrakenScore.Edit edit) {}

  private SpecUpKrakenCopyFixtures() {}

  static Sample sample(String id) throws Exception {
    var file = UPGRADE.equals(id) ? "l01" : id;
    var doc =
        MAPPER.readTree(
            new ClassPathResource("kraken-score/" + file + ".json")
                .getContentAsString(StandardCharsets.UTF_8));
    var raw = doc.path("raw").deepCopy();
    // g 고정 자료는 점수 입력만 있다(원문 장비 없음): 장비가 필요한 후보는 만들지 않는다.
    if (raw.isMissingNode()) return new Sample(id, (ObjectNode) doc.path("input").deepCopy(), null);
    if (UPGRADE.equals(id))
      for (var item : raw.path("ArmoryEquipment"))
        if ("투구".equals(item.path("Type").asString(""))) {
          ((ObjectNode) item).put("Name", item.path("Name").asString("").replace("전율", "업화"));
          break;
        }
    var input = (ObjectNode) KrakenScoreInputMapper.from(raw);
    var old = ArmoryRawFixtures.loadout(raw);
    // 고정 자료의 장비 읽기에는 아크 그리드 칸이 없다: 점수 입력의 코어 행(이름·포인트·등급)으로 칸을 채워 코어 후보를 만든다.
    var slots = new ArrayList<CharacterLoadout.GridSlot>();
    int index = 0;
    for (var core : input.path("arkGrid").path("core"))
      slots.add(
          new CharacterLoadout.GridSlot(
              index++,
              null,
              core.path("name").asString(""),
              core.path("point").asInt(),
              core.path("grade").asString(null),
              List.of(),
              null,
              null));
    var loadout =
        new CharacterLoadout(
            old.equipment(),
            old.engravings(),
            old.gems(),
            old.cards(),
            old.arkPassive(),
            new CharacterLoadout.ArkGrid(slots, List.of()),
            old.skills());
    return new Sample(id, input, loadout);
  }

  /**
   * 목록 후보: 보석 +1, 각인 4, 무기 품질 100, 재련 +1, 상급 재련 +1, 완갑 +1, 코어 20포인트, 카르마 +1, 스톤 +1, 연마 줄, 아바타 +1%.
   */
  static List<Candidate> candidates(SpecUpKrakenScore scorer, Sample sample) {
    var input = sample.input();
    var loadout = sample.loadout();
    var out = new ArrayList<Candidate>();
    if (loadout != null && loadout.gems() != null)
      for (var gem : loadout.gems().items())
        if (gem != null && gem.slot() != null && gem.level() != null && gem.level() < 10)
          out.add(change(Kind.GEM_LEVEL, gem.slot(), null, gem.level() + 1, null, null, null));
    for (var row : input.path("engraving"))
      out.add(
          change(Kind.ENGRAVING_LEVEL, null, null, 4, null, null, row.path("name").asString("")));
    out.add(
        new Candidate(
            Kind.EQUIPMENT_QUALITY.name(),
            new Change(
                Kind.EQUIPMENT_QUALITY,
                null,
                null,
                null,
                null,
                null,
                100,
                null,
                null,
                null,
                null,
                null,
                null,
                null),
            null));
    for (int i = 0; loadout != null && i < loadout.equipment().size(); i++) {
      var item = loadout.equipment().get(i);
      if (item == null || item.detail() == null || item.detail().refineLevel() == null) continue;
      out.add(
          change(
              Kind.EQUIPMENT_REFINE, null, i, null, item.detail().refineLevel() + 1, null, null));
      int advanced =
          item.detail().advancedRefineLevel() == null ? 0 : item.detail().advancedRefineLevel();
      out.add(change(Kind.EQUIPMENT_ADVANCED_REFINE, null, i, advanced + 1, null, null, null));
    }
    var guard = loadout == null ? null : SpecUpKrakenScore.armGuardItem(loadout);
    if (guard != null && guard.detail() != null && guard.detail().refineLevel() != null) {
      int level = guard.detail().refineLevel() + 1;
      out.add(
          change(
              Kind.ARM_GUARD,
              null,
              null,
              level,
              null,
              scorer.armGuardGrade(guard.grade(), level),
              null));
    }
    if (loadout != null && loadout.arkGrid() != null)
      for (var slot : loadout.arkGrid().slots())
        if (slot != null && slot.index() != null)
          out.add(
              new Candidate(
                  Kind.ARK_GRID_CORE.name(),
                  new Change(
                      Kind.ARK_GRID_CORE,
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      null,
                      "고대",
                      null,
                      null,
                      null,
                      slot.index(),
                      20),
                  null));
    var karma = input.path("arkPassive").path("enlightenment").path("karmalevel");
    if (karma.isNumber()) out.add(edit(new SpecUpKrakenScore.Karma(karma.asInt() + 1)));
    var stones = SpecUpKrakenScore.stoneLevels(input);
    if (stones != null) {
      var levels = new LinkedHashMap<String, Integer>();
      stones.forEach((name, level) -> levels.put(name, Math.min(level + 1, 10)));
      out.add(edit(new SpecUpKrakenScore.Stone(levels)));
    }
    for (var slot : input.path("armory").path("accessory").propertyNames())
      if (input.path("armory").path("accessory").path(slot).path("option").isArray())
        out.add(edit(new SpecUpKrakenScore.Polish(slot, List.of("무기 공격력 +3.00%", "공격력 +1.55%"))));
    var avatar = SpecUpKrakenScore.avatarSum(context(sample, 1));
    if (avatar != null) out.add(edit(new SpecUpKrakenScore.Avatar(1.0, avatar)));
    return out;
  }

  /** 코어 젬 교체 끝 하나(20포인트, 젬 효과 레벨 셋). */
  static CorePointPricing.Outcome outcome(boolean support) {
    return new CorePointPricing.Outcome(20, 12, 11, 10, 9, 8, 7, support);
  }

  static SpecUpKrakenScore.Context context(Sample sample, double before) {
    return new SpecUpKrakenScore.Context(sample.input(), before, null);
  }

  static SpecUpKrakenScore scorer() throws Exception {
    return new SpecUpKrakenScore(tables(), refine(), true);
  }

  private static KrakenScoreEngine.Tables tables;

  static synchronized KrakenScoreEngine.Tables tables() throws Exception {
    if (tables == null) {
      var doc =
          MAPPER.readTree(
              new ClassPathResource("kraken-score/reference-tables.json")
                  .getContentAsString(StandardCharsets.UTF_8));
      tables = new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
    }
    return tables;
  }

  static CombatPowerRefineModel.Coefficients refine() throws Exception {
    try (var stream =
        new ClassPathResource("combat-power/refine-coefficients.json").getInputStream()) {
      return MAPPER.readValue(stream, CombatPowerRefineModel.Coefficients.class);
    }
  }

  /** 순서까지 같은지 보려고 글자로 쓴다. */
  static String text(JsonNode node) {
    return MAPPER.writeValueAsString(node);
  }

  private static Candidate change(
      Kind kind,
      Integer slot,
      Integer index,
      Integer level,
      Integer refine,
      String grade,
      String name) {
    return new Candidate(
        kind.name(),
        new Change(
            kind, slot, index, null, level, refine, null, null, grade, name, null, null, null,
            null),
        null);
  }

  private static Candidate edit(SpecUpKrakenScore.Edit edit) {
    return new Candidate(edit.getClass().getSimpleName(), null, edit);
  }
}
