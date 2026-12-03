package com.loakraken.character.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 크라켄 점수(#559): 공식 armories 응답 → 점수 엔진 입력. 엔진이 실제로 읽는 필드만 만든다(1인당 약 7KB, 원문은 남기지 않음).
 *
 * <p>대응 규칙은 같은 시각에 받은 기준 캐릭터 6명의 공식 원문과 비교 기준 B 입력을 필드마다 맞춰 정했다(6명 모두 엔진 점수 double 끝자리까지 같음).
 *
 * <ul>
 *   <li>스탯(치명·특화·신속) = 공식 프로필 값 − 팔찌의 같은 고정 스탯
 *   <li>아크 그리드 코어 순서 = 질서 해·달·별 → 혼돈 해·달·별, 젬 포인트·효과는 젬 툴팁
 *   <li>보석 순서 = 딜 보석 → 쿨 보석, 같은 종류는 레벨 높은 순, 같으면 공식 슬롯 순서(기본 공격력 합은 이 순서로 더함)
 *   <li>아바타 = 부위마다 안쪽 아바타(없으면 그 부위 아바타)의 주 스탯 % 합(덧입기 바깥 스탯은 적용 안 됨)
 *   <li>서포터 = 서포터 각인 직업, 에스더 무기 = 엘라 부여 단계, 팔찌 옵션 = 옵션 아이콘 단위(여러 줄 옵션 한 줄로)
 *   <li>점수·젬 효율에 쓰이지 않는 전투력 경로 값(보정 지수·펫 스탯)은 엔진 기본값
 * </ul>
 *
 * 객체 키 순서도 원본과 같게 둔다(엔진이 키 순서대로 더하는 곳이 있음). 읽을 수 없는 값은 null이고 근사하지 않는다.
 */
public final class KrakenScoreInputMapper {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final JsonNodeFactory F = JsonNodeFactory.instance;
  private static final Pattern BR = Pattern.compile("<br\\s*/?>", Pattern.CASE_INSENSITIVE);
  private static final Pattern GRAY = Pattern.compile("#686660", Pattern.CASE_INSENSITIVE);
  private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");
  private static final Pattern KARMA = Pattern.compile("(\\d+)랭크\\s*(\\d+)레벨");

  /**
   * 카르마를 아직 열지 않은 포인트의 공식 설명. 출처: 공식 Open API armories 캐릭터 응답의 ArkPassive.Points[].Description,
   * 2026-11-15 20:18 KST 수집 직업 표본 하나(계산 검증 표본 C-1115-b, 진화·도약 '미개방', 깨달음 '1랭크 1레벨').
   */
  private static final String KARMA_CLOSED = "미개방";

  private static final Pattern NODE = Pattern.compile("(\\d+)티어\\s+(.+?)\\s+Lv\\.(\\d+)");
  private static final Pattern GEM_POINT = Pattern.compile("(?:질서|혼돈) 포인트 : (\\d+)");
  private static final Pattern GEM_EFFECT = Pattern.compile("\\[([^\\]]+)\\] Lv\\.(\\d+)");
  private static final Pattern CORE = Pattern.compile("의 (해|달|별) 코어");
  private static final Pattern MAIN_STAT = Pattern.compile("^(힘|민첩|지능) \\+(\\d+)");
  private static final Pattern WEAPON_ATK = Pattern.compile("^무기 공격력 \\+(\\d+)");
  private static final Pattern BASE_ATK_FLAT = Pattern.compile("^기본 공격력 \\+(\\d+)$");
  private static final Pattern BASE_ATK_PERCENT = Pattern.compile("^기본 공격력 \\+(\\d+(?:\\.\\d+)?)%");
  private static final Pattern TIER = Pattern.compile("티어 (\\d+)");
  private static final Pattern ELLA = Pattern.compile("엘라 부여 (\\d+) 단계");
  private static final Pattern STONE_BONUS =
      Pattern.compile("\\[레벨 보너스\\] 기본 공격력 \\+(\\d+(?:\\.\\d+)?)%");
  private static final Pattern STONE_ENGRAVING =
      Pattern.compile("^\\s*\\[([^\\]]+)\\]\\s*Lv\\.(\\d+)");
  // 저장된 실제 응답은 쉼표 없이 오지만, 쉼표가 붙어도 첫 묶음만 읽지 않게 쉼표까지 받아 뺀다(장비 요약 낙원력과 같은 규칙).
  private static final Pattern ORB = Pattern.compile("달성 최대 낙원력\\s*:\\s*(\\d[\\d,]*)");
  static final Pattern BRACELET_ICON =
      Pattern.compile(
          // 태그 안은 '<'·'>'를 넘지 않는다(닫는 '>' 없는 긴 줄에서 시작점마다 끝까지 다시 훑지 않게).
          "<img[^<>]*emoticon_tooltip_bracelet[^<>]*>(?:\\s*</img>)?", Pattern.CASE_INSENSITIVE);
  private static final Pattern BRACELET_STAT = Pattern.compile("^(치명|특화|신속)\\+(\\d+)$");
  private static final Pattern GEM_BONUS = Pattern.compile("기본 공격력 (\\d+(?:\\.\\d+)?)% 증가");
  private static final Pattern AVATAR_STAT =
      Pattern.compile("(?:힘|민첩|지능)\\s*\\+\\s*(\\d+(?:\\.\\d+)?)%");
  private static final Map<String, String> ARK_PASSIVE =
      Map.of("진화", "evolution", "깨달음", "enlightenment", "도약", "leap");
  private static final Map<String, String> EQUIPMENT =
      Map.of(
          "무기",
          "weapon",
          "투구",
          "helmet",
          "상의",
          "armor",
          "하의",
          "pants",
          "장갑",
          "gloves",
          "어깨",
          "shoulder",
          "완갑",
          "vambrace");
  private static final Map<String, String> BRACELET_STATS =
      Map.of("치명", "critical", "특화", "special", "신속", "haste");

  private KrakenScoreInputMapper() {}

  /**
   * 읽지 못한 칸(unparsed) 값: 완갑이 둘(#1175, 재련 모델 #1171과 같은 규칙). 어느 완갑 값을 써야 할지 몰라 완갑 칸을 비우고, 크라켄 점수·딜러
   * 전투력을 내지 않는다.
   */
  public static final String UNPARSED_VAMBRACE_COUNT = "armory.equipment.vambrace.count";

  /**
   * 읽지 못한 칸 값: 공식 글의 정수가 int·long을 넘음(#1179). 그 칸은 null이 되고 엔진은 0으로 읽으므로 크라켄 점수·딜러 전투력을 내지 않는다(코드
   * 리뷰 #1181 P1: 낮은 점수를 OK로 내지 않음).
   */
  public static final String UNPARSED_NUMBER_OVERFLOW = "number.overflow";

  /** 읽지 못한 칸 값: Type이 없는 장비(#1179). 어느 칸인지 몰라 합에서 빠지므로 점수를 내지 않는다(코드 리뷰 #1181 P1). */
  public static final String UNPARSED_EQUIPMENT_TYPE = "armory.equipment.type";

  /** from() 한 번 안에서 정수 넘침이 있었는지(intNode·longNode가 표시, unparsed가 읽음). */
  private static final ThreadLocal<boolean[]> OVERFLOW =
      ThreadLocal.withInitial(() -> new boolean[1]);

  /** 공식 원문의 직업·아크 패시브 효과 설명으로 딜러·서포터 판정(CharacterPosition과 같은 규칙). 근거가 없으면 role null. */
  public static CharacterPosition position(JsonNode raw, String className) {
    var descriptions = new ArrayList<String>();
    for (var e : raw.path("ArkPassive").path("Effects"))
      descriptions.add(strip(e.path("Description").asString("")));
    return CharacterPosition.judgeDescriptions(className, descriptions);
  }

  private static final Pattern CARD_SET = Pattern.compile("^(.+?) \\d세트 \\((\\d+)각성합계\\)$");
  // 재련 단계는 세 자리까지(더 긴 수는 깨진 이름으로 보고 0, 정수 변환이 터져 점수 입력 전체가 비지 않게, 코드 리뷰 #1027 P3).
  private static final Pattern REFORGE = Pattern.compile("^\\+(\\d{1,3})(?!\\d)");

  /**
   * 카드 세트 효과 문자열: 공식 ArmoryCard.Effects 묶음마다 '… N세트 (M각성합계)' 줄 가운데 마지막 줄을 '<세트 이름> M각'으로, 묶음 순서대로 '
   * + '로 잇는다(비교 기준 계산기 입력 형식, 계산 검증 11-21). 각성합계 줄이 하나도 없으면 null.
   */
  static String cardSets(JsonNode raw) {
    var parts = new java.util.ArrayList<String>();
    for (var group : raw.path("ArmoryCard").path("Effects")) {
      String last = null;
      for (var item : group.path("Items")) {
        var matcher = CARD_SET.matcher(strip(item.path("Name").asString("")).strip());
        if (matcher.matches()) last = matcher.group(1) + " " + matcher.group(2) + "각";
      }
      if (last != null) parts.add(last);
    }
    return parts.isEmpty() ? null : String.join(" + ", parts);
  }

  /** 장비 이름 앞 '+N'의 재련 단계(태그를 떼고, 카드 줄과 같은 길이 상한). 없거나 읽을 수 없으면 0. */
  static int reforge(String name) {
    var matcher = REFORGE.matcher(strip(name).strip());
    return matcher.find() ? Integer.parseInt(matcher.group(1)) : 0;
  }

  /** 공식 armories 응답 본문(JSON 트리) → 엔진 입력. */
  public static ObjectNode from(JsonNode raw) {
    OVERFLOW.get()[0] = false;
    try {
      return build(raw);
    } finally {
      OVERFLOW.remove();
    }
  }

  private static ObjectNode build(JsonNode raw) {
    var out = F.objectNode();
    var armory = armory(raw);
    var secondClass = text(raw.path("ArkPassive").path("Title"));
    var className = text(raw.path("ArmoryProfile").path("CharacterClassName"));
    var profile = out.putObject("profile");
    profile.set("class", textNode(raw.path("ArmoryProfile").path("CharacterClassName")));
    profile.put("secondClass", secondClass);
    // 딜러·서포터는 서비스 전체와 같은 규칙(CharacterPosition: 깨달음 노드)으로 판정한다.
    profile.put("supportCheck", position(raw, className).role() == CharacterPosition.Role.SUPPORT);
    // 전투력(절대값) 경로에 쓰는 전투 레벨(공식 ArmoryProfile.CharacterLevel). 없으면 null.
    profile.set("level", copy(raw.path("ArmoryProfile").path("CharacterLevel")));
    out.putObject("avatar").set("avatarStats", number(avatarStats(raw)));
    out.set("skills", skills(raw));
    // 카드 세트 효과 문자열(전투력 경로): 묶음마다 '<세트 이름> N각', ' + '로 잇는다. 없으면 null.
    var card = cardSets(raw);
    if (card == null) out.putNull("card");
    else out.put("card", card);
    // 전투력 경로 기본값(가정, 비교 기준 계산기 상수 — 공식 응답에 없는 펫·음식 효과): 펫 피해 1%, 펫 주스탯 1%, 펫 체력 효과 5,
    // 펫 체력 순찰 2, 음식 0, 아제나 축복 있음. 딜러 전투력에는 petDamage·petStat만 움직인다(계산 검증 11-21).
    var baseEffect = out.putObject("baseEffect");
    baseEffect.set("petDamage", number(1));
    baseEffect.set("petStat", number(1));
    baseEffect.set("petHpEffect", number(5));
    baseEffect.set("petHpPatrol", number(2));
    baseEffect.set("dinner", number(0));
    baseEffect.put("isAzena", true);
    out.set("gem", gem(raw));
    out.set("armory", armory);
    out.set("stats", stats(raw, braceletStats(armory)));
    out.set("arkPassive", arkPassive(raw));
    out.set("engraving", engraving(raw));
    out.set("arkGrid", arkGrid(raw));
    // 원문에 줄이 있는데 읽지 못한 칸(PM 총괄 11-21, #1036): 없어서 null인 칸(×1)과 구별한다. 있을 때만 넣어 지금 입력은 그대로.
    var unparsed = unparsed(raw, out);
    if (!unparsed.isEmpty()) {
      var list = out.putArray("unparsed");
      unparsed.forEach(list::add);
    }
    return out;
  }

  /**
   * 원문에 그 줄이 있는데 읽은 값이 비어 있는 칸 경로. 값을 채운 파싱 결과(out)를 보고 정한다(코드 리뷰 #1040 P2: 따로 다시 읽으면 태그가 있는 설명처럼
   * 둘이 갈라질 수 있다). '있음'은 길이 상한 전 원문 글로 본다(코드 리뷰 #1040 P3: 상한에 걸려 빈 값이 된 칸도 읽지 못한 것).
   *
   * <ul>
   *   <li>카르마: 포인트 설명이 비어 있지 않고 '미개방'(카르마를 열지 않음, 랭크 0·레벨 0, 비교 기준 ×1)도 아닌데 랭크·레벨이 null.
   *   <li>돌 보너스: 어빌리티 스톤 툴팁 원문에 '레벨 보너스'가 있는데 보너스가 null.
   * </ul>
   *
   * 설명이 비었거나 '미개방'이거나 줄이 없으면 넣지 않는다(null = ×1).
   */
  static List<String> unparsed(JsonNode raw, JsonNode out) {
    var result = new ArrayList<String>();
    int vambraces = 0;
    for (var item : raw.path("ArmoryEquipment"))
      if ("완갑".equals(item.path("Type").asString(""))) vambraces++;
    if (vambraces > 1) result.add(UNPARSED_VAMBRACE_COUNT);
    for (var item : raw.path("ArmoryEquipment"))
      if (item.path("Type").asString("").isBlank()) {
        result.add(UNPARSED_EQUIPMENT_TYPE);
        break;
      }
    if (OVERFLOW.get()[0]) result.add(UNPARSED_NUMBER_OVERFLOW);
    for (var p : raw.path("ArkPassive").path("Points")) {
      var key = ARK_PASSIVE.get(p.path("Name").asString(""));
      if (key == null) continue;
      var description = p.path("Description").asString("").strip();
      if (description.isEmpty() || KARMA_CLOSED.equals(description)) continue;
      var parsed = out.path("arkPassive").path(key);
      if (!parsed.path("karmaRank").isNumber() || !parsed.path("karmalevel").isNumber())
        result.add("arkPassive." + key + ".karma");
    }
    var stone = out.path("armory").path("abilityStone");
    if (stone.isObject() && !stone.path("attackbonus").isNumber())
      for (var item : raw.path("ArmoryEquipment")) {
        if (!"어빌리티 스톤".equals(item.path("Type").asString(""))) continue;
        var tooltip = item.path("Tooltip");
        var text = tooltip.isString() ? tooltip.asString("") : tooltip.toString();
        if (text.contains("레벨 보너스")) result.add("abilityStone.attackbonus");
      }
    return result;
  }

  /**
   * 서폿 공증 가동률이 스킬 이름과 고른 트라이포드 이름을 본다(예: 특정 스킬 + '빠른 준비'면 공증 재사용 대기시간이 줄어듦). 레벨 2 이상이거나 트라이포드를 고른
   * 스킬, 공식 순서.
   */
  private static ArrayNode skills(JsonNode raw) {
    var out = F.arrayNode();
    for (var s : raw.path("ArmorySkills")) {
      var selected = new ArrayList<JsonNode>();
      for (var t : s.path("Tripods")) if (t.path("IsSelected").asBoolean(false)) selected.add(t);
      if (s.path("Level").asDouble() <= 1 && selected.isEmpty()) continue;
      var skill = out.addObject();
      skill.set("name", copy(s.path("Name")));
      var tripods = skill.putArray("tripods");
      for (var t : selected) tripods.addObject().set("name", copy(t.path("Name")));
    }
    return out;
  }

  private static ObjectNode stats(JsonNode raw, Map<String, Double> bracelet) {
    var byType = new LinkedHashMap<String, Double>();
    for (var s : raw.path("ArmoryProfile").path("Stats"))
      byType.put(s.path("Type").asString(""), firstNumber(s.path("Value")));
    var out = F.objectNode();
    out.set("critical", minus(byType, "치명", bracelet.get("critical")));
    out.set("special", minus(byType, "특화", bracelet.get("special")));
    out.set("haste", minus(byType, "신속", bracelet.get("haste")));
    return out;
  }

  private static JsonNode minus(Map<String, Double> byType, String type, Double bracelet) {
    var value = byType.get(type);
    return number((value == null ? 0 : value) - (bracelet == null ? 0 : bracelet));
  }

  /** 공식 글의 정수 칸. int를 넘으면 읽지 못한 값(null, 500이 아님, #1179). */
  private static JsonNode intNode(String digits) {
    try {
      return number(Integer.parseInt(digits));
    } catch (NumberFormatException exception) {
      OVERFLOW.get()[0] = true;
      return F.nullNode();
    }
  }

  /** 공식 글의 긴 정수 칸. long을 넘으면 읽지 못한 값(null, #1179). */
  private static JsonNode longNode(String digits) {
    try {
      return number(Long.parseLong(digits));
    } catch (NumberFormatException exception) {
      OVERFLOW.get()[0] = true;
      return F.nullNode();
    }
  }

  private static ObjectNode arkPassive(JsonNode raw) {
    var out = F.objectNode();
    for (var p : raw.path("ArkPassive").path("Points")) {
      var key = ARK_PASSIVE.get(p.path("Name").asString(""));
      if (key == null) continue;
      // 태그를 떼고 읽는다('6랭크 <b>21</b>레벨'도 21, PM 총괄 11-21). 그래도 읽지 못하면 null이고 unparsed에 남는다.
      var m = KARMA.matcher(strip(p.path("Description").asString("")));
      boolean found = m.find();
      var group = out.putObject(key);
      group.set("points", p.path("Value").isMissingNode() ? F.nullNode() : p.get("Value"));
      group.set("karmaRank", found ? intNode(m.group(1)) : F.nullNode());
      group.set("karmalevel", found ? intNode(m.group(2)) : F.nullNode());
      group.putArray("nodes");
    }
    for (var e : raw.path("ArkPassive").path("Effects")) {
      var key = ARK_PASSIVE.get(e.path("Name").asString(""));
      if (key == null || !out.has(key)) continue;
      var m = NODE.matcher(strip(e.path("Description").asString("")));
      if (!m.find()) continue;
      var node = ((ArrayNode) out.get(key).get("nodes")).addObject();
      node.put("name", m.group(2));
      node.set("level", intNode(m.group(3)));
      node.set("tier", intNode(m.group(1)));
    }
    return out;
  }

  private static ArrayNode engraving(JsonNode raw) {
    var out = F.arrayNode();
    for (var e : raw.path("ArmoryEngraving").path("ArkPassiveEffects")) {
      var row = out.addObject();
      row.set("name", copy(e.path("Name")));
      row.set("grade", copy(e.path("Grade")));
      row.set("level", copy(e.path("Level")));
      row.set("stone", copy(e.path("AbilityStoneLevel")));
    }
    return out;
  }

  private static ObjectNode arkGrid(JsonNode raw) {
    var cores = new ArrayList<ObjectNode>();
    for (var s : raw.path("ArkGrid").path("Slots")) {
      var core = F.objectNode();
      core.set("name", copy(s.path("Name")));
      core.set("grade", copy(s.path("Grade")));
      core.set("point", copy(s.path("Point")));
      var gems = core.putArray("gem");
      for (var g : s.path("Gems")) {
        var text = new StringBuilder();
        var tooltip = tooltip(g.path("Tooltip"));
        for (var e : elements(tooltip))
          if ("ItemPartBox".equals(e.path("type").asString("")))
            text.append(strip(write(e.path("value")))).append('\n');
        var gem = gems.addObject();
        var point = GEM_POINT.matcher(text);
        gem.set("orderChaosPoint", point.find() ? intNode(point.group(1)) : F.nullNode());
        var effects = gem.putArray("effects");
        var m = GEM_EFFECT.matcher(text);
        while (m.find()) {
          var effect = effects.addObject();
          effect.put("name", m.group(1));
          effect.set("level", intNode(m.group(2)));
        }
      }
      cores.add(core);
    }
    // 원본 입력은 질서 해·달·별 → 혼돈 해·달·별 순서다 — 공식 슬롯 순서를 이 순서로 다시 정렬한다. 같은 순위는 원래 순서(안정 정렬).
    cores.sort(
        (a, b) ->
            Integer.compare(
                coreRank(a.path("name").asString("")), coreRank(b.path("name").asString(""))));
    var out = F.objectNode();
    var core = out.putArray("core");
    cores.forEach(core::add);
    var effects = out.putArray("gemEffects");
    for (var e : raw.path("ArkGrid").path("Effects")) {
      var effect = effects.addObject();
      effect.set("name", copy(e.path("Name")));
      effect.set("level", copy(e.path("Level")));
      // 원본: 태그를 지운 문장에서 마지막 '+' 뒤 수.
      var value = firstNumber(afterLastPlus(strip(e.path("Tooltip").asString(""))));
      effect.set("effect", value == null ? F.nullNode() : number(value));
    }
    return out;
  }

  private static int coreRank(String name) {
    int series = name.startsWith("혼돈") ? 3 : 0;
    var m = CORE.matcher(name);
    if (!m.find()) return series + 9;
    return series
        + switch (m.group(1)) {
          case "해" -> 0;
          case "달" -> 1;
          default -> 2;
        };
  }

  private static ObjectNode armory(JsonNode raw) {
    var out = F.objectNode();
    var equipment = out.putObject("equipment");
    var accessory = out.putObject("accessory");
    int earing = 0;
    int ring = 0;
    for (var item : raw.path("ArmoryEquipment")) {
      var type = item.path("Type").asString("");
      var tooltip = tooltip(item.path("Tooltip"));
      var base = part(tooltip, "기본 효과");
      var key = EQUIPMENT.get(type);
      if ("weapon".equals(key)) {
        JsonNode grade = copy(item.path("Grade"));
        if ("에스더".equals(grade.asString(""))) {
          var ella = ELLA.matcher(strip(write(tooltip)));
          if (ella.find()) grade = F.stringNode("에스더 - " + ella.group(1));
        }
        var weapon = equipment.putObject("weapon");
        weapon.set("grade", grade);
        // 재련 단계(이름 앞 '+N', 없으면 0): 전투력 경로의 에스더 무기 항에만 쓴다.
        weapon.put("reforge", reforge(item.path("Name").asString("")));
        weapon.set("quality", copy(itemTitle(tooltip).path("qualityValue")));
        weapon.set("stat", lineValue(base, WEAPON_ATK));
      } else if ("vambrace".equals(key)) {
        if (equipment.has("vambrace")) {
          // 둘째 완갑: 앞 값을 덮지 않고 칸을 비운다(unparsed가 점수를 막는다, #1175).
          var vambrace = equipment.putObject("vambrace");
          for (var field : List.of("stat", "weaponAtkFlat", "baseAtkFlat", "baseAtkPercent"))
            vambrace.putNull(field);
          continue;
        }
        var vambrace = equipment.putObject("vambrace");
        vambrace.set("stat", mainStat(base));
        vambrace.set("weaponAtkFlat", lineValue(base, WEAPON_ATK));
        vambrace.set("baseAtkFlat", lineValue(base, BASE_ATK_FLAT));
        vambrace.set("baseAtkPercent", lineValue(part(tooltip, "추가 효과"), BASE_ATK_PERCENT));
      } else if (key != null) {
        equipment.putObject(key).set("stat", mainStat(base));
      } else if (type.equals("목걸이") || type.equals("귀걸이") || type.equals("반지")) {
        var name =
            switch (type) {
              case "목걸이" -> "necklace";
              case "귀걸이" -> "earing" + ++earing;
              default -> "ring" + ++ring;
            };
        var acc = accessory.putObject(name);
        acc.set("stat", mainStat(base));
        var option = acc.putArray("option");
        lines(part(tooltip, "연마 효과"), true).forEach(option::add);
      } else if (type.equals("팔찌")) {
        var bangle = accessory.putObject("bangle");
        bangle.set("grade", copy(item.path("Grade")));
        var tier = TIER.matcher(strip(itemTitle(tooltip).path("leftStr2").asString("")));
        bangle.set("tier", tier.find() ? intNode(tier.group(1)) : F.nullNode());
        var option = bangle.putArray("option");
        // 옵션 하나가 여러 줄일 수 있어 줄이 아니라 옵션 앞 아이콘으로 자른다.
        var html = part(tooltip, "팔찌 효과");
        for (var chunk : BRACELET_ICON.split(html == null ? "" : html, -1)) {
          var line = strip(BR.matcher(chunk).replaceAll("")).replaceAll("\\s+", "");
          if (!line.isEmpty()) option.add(line);
        }
      } else if (type.equals("어빌리티 스톤")) {
        var m = STONE_BONUS.matcher(strip(write(tooltip)));
        var stone = out.putObject("abilityStone");
        // 무작위 각인 효과 줄 '[이름] Lv.N'(감소 줄 포함, 원문 순서) → '이름 Lv.N'. 질풍노도 등은 이동·공격속도 감소 레벨을 읽는다.
        var option = stone.putArray("option");
        for (var e : elements(tooltip))
          if ("IndentStringGroup".equals(e.path("type").asString("")))
            for (var group : e.path("value"))
              for (var line : group.path("contentStr")) {
                var engraving =
                    STONE_ENGRAVING.matcher(strip(line.path("contentStr").asString("")));
                if (engraving.find()) option.add(engraving.group(1) + " Lv." + engraving.group(2));
              }
        stone.set("attackbonus", m.find() ? number(Double.parseDouble(m.group(1))) : F.nullNode());
      } else if (type.equals("보주")) {
        var m = ORB.matcher(strip(write(tooltip)));
        var orb = out.putObject("orb");
        orb.set("name", copy(item.path("Name")));
        orb.set("trinity", m.find() ? longNode(m.group(1).replace(",", "")) : F.nullNode());
      }
    }
    return out;
  }

  /** 팔찌 옵션의 치명·특화·신속 고정값(공식 프로필 스탯에서 빼서 입력 스탯을 만든다). */
  private static Map<String, Double> braceletStats(ObjectNode armory) {
    var out = new LinkedHashMap<String, Double>();
    for (var option : armory.path("accessory").path("bangle").path("option")) {
      var m = BRACELET_STAT.matcher(option.asString(""));
      if (m.find())
        out.merge(BRACELET_STATS.get(m.group(1)), Double.parseDouble(m.group(2)), Double::sum);
    }
    return out;
  }

  private static ObjectNode gem(JsonNode raw) {
    var bySlot = new LinkedHashMap<String, JsonNode>();
    for (var s : raw.path("ArmoryGem").path("Effects").path("Skills"))
      bySlot.put(s.path("GemSlot").asString(""), s);
    var ordered = new ArrayList<JsonNode>();
    raw.path("ArmoryGem").path("Gems").forEach(ordered::add);
    // 원본 순서: 딜 보석 → 쿨 보석, 같은 종류는 레벨 높은 순, 같으면 공식 슬롯 순서.
    ordered.sort(
        (a, b) -> {
          int byType =
              Integer.compare(
                  cooldown(bySlot.get(a.path("Slot").asString(""))) ? 1 : 0,
                  cooldown(bySlot.get(b.path("Slot").asString(""))) ? 1 : 0);
          if (byType != 0) return byType;
          int byLevel = Double.compare(b.path("Level").asDouble(), a.path("Level").asDouble());
          if (byLevel != 0) return byLevel;
          return Double.compare(a.path("Slot").asDouble(), b.path("Slot").asDouble());
        });
    var out = F.objectNode();
    var gems = out.putArray("gems");
    double total = 0;
    for (var g : ordered) {
      var skill = bySlot.get(g.path("Slot").asString(""));
      var desc = description(skill);
      var row = gems.addObject();
      row.set("level", copy(g.path("Level")));
      // 효과 줄에 재사용 대기시간이 있으면 쿨 보석, 그 밖(피해·지원 효과)은 딜 보석.
      row.set(
          "type",
          desc.isEmpty()
              ? F.nullNode()
              : F.stringNode(desc.contains("재사용 대기시간") ? "cooldown" : "damage"));
      var name = skill == null ? null : text(skill.path("Name"));
      row.put("skill", name);
      var bonus = GEM_BONUS.matcher(skill == null ? "" : skill.path("Option").asString(""));
      double value = bonus.find() ? Double.parseDouble(bonus.group(1)) : 0;
      row.set("attackBonus", number(value));
      row.put("valid", name != null && !name.isEmpty());
      total += value; // 원본처럼 보석 순서대로 더한다(소수 끝자리).
    }
    out.set("attackBonus", number(total));
    return out;
  }

  private static boolean cooldown(JsonNode skill) {
    return description(skill).contains("재사용 대기시간");
  }

  private static String description(JsonNode skill) {
    if (skill == null) return "";
    var parts = new ArrayList<String>();
    for (var d : skill.path("Description")) parts.add(d.asString(""));
    return String.join(" ", parts);
  }

  /** 아바타 주 스탯 % 합: 부위마다 안쪽 아바타가 있으면 그것만, 없으면 그 부위 아바타. */
  private static double avatarStats(JsonNode raw) {
    var bySlot = new LinkedHashMap<String, JsonNode>();
    for (var a : raw.path("ArmoryAvatars")) {
      var type = a.path("Type").asString("");
      var current = bySlot.get(type);
      if (current == null
          || (a.path("IsInner").asBoolean(false) && !current.path("IsInner").asBoolean(false)))
        bySlot.put(type, a);
    }
    double sum = 0;
    for (var a : bySlot.values()) {
      var m = AVATAR_STAT.matcher(strip(write(tooltip(a.path("Tooltip")))));
      if (m.find()) sum += Double.parseDouble(m.group(1));
    }
    return sum;
  }

  /** 툴팁에서 머리글(Element_000)이 title인 ItemPartBox 본문(HTML). 없으면 null. */
  private static String part(JsonNode tooltip, String title) {
    for (var e : elements(tooltip))
      if ("ItemPartBox".equals(e.path("type").asString(""))
          && strip(e.path("value").path("Element_000").asString("")).contains(title)) {
        var body = e.path("value").path("Element_001");
        return body.isString() ? body.asString() : write(body);
      }
    return null;
  }

  /** HTML 본문을 &lt;BR&gt; 줄로. keepGray가 아니면 회색(적용 안 되는 주 스탯) 줄은 뺀다. */
  private static List<String> lines(String html, boolean keepGray) {
    var out = new ArrayList<String>();
    if (html == null) return out;
    for (var line : BR.split(html, -1)) {
      if (!keepGray && GRAY.matcher(line).find()) continue;
      var text = strip(line).trim();
      if (!text.isEmpty()) out.add(text);
    }
    return out;
  }

  private static JsonNode mainStat(String html) {
    for (var line : lines(html, false)) {
      var m = MAIN_STAT.matcher(line.replace(",", ""));
      if (m.find()) return longNode(m.group(2));
    }
    return F.nullNode();
  }

  private static JsonNode lineValue(String html, Pattern pattern) {
    for (var line : lines(html, true)) {
      // 천 단위 쉼표가 있어도 수 전체를 읽는다(일부만 읽지 않게).
      var m = pattern.matcher(line.replace(",", ""));
      if (m.find()) return number(Double.parseDouble(m.group(1)));
    }
    return F.nullNode();
  }

  private static JsonNode itemTitle(JsonNode tooltip) {
    for (var e : elements(tooltip))
      if ("ItemTitle".equals(e.path("type").asString(""))) return e.path("value");
    return F.missingNode();
  }

  private static List<JsonNode> elements(JsonNode tooltip) {
    var out = new ArrayList<JsonNode>();
    if (tooltip != null && tooltip.isObject())
      for (var e : tooltip.properties()) if (e.getValue().isObject()) out.add(e.getValue());
    return out;
  }

  private static JsonNode tooltip(JsonNode node) {
    if (node == null || node.isMissingNode() || node.isNull()) return F.objectNode();
    if (!node.isString()) return node;
    if (!OfficialTextLimit.fits(node.asString())) return F.objectNode();
    try {
      return MAPPER.readTree(node.asString());
    } catch (JacksonException exception) {
      return F.objectNode();
    }
  }

  private static String write(JsonNode node) {
    try {
      return MAPPER.writeValueAsString(node);
    } catch (JacksonException exception) {
      return "";
    }
  }

  /**
   * 마지막 '+' 뒤 글. 결과는 {@code replaceFirst(".*\\+", "")}와 같지만 한 번만 훑는다: '.'은 줄 끝 문자를 넘지 않으므로, 첫 '+'가
   * 있는 줄의 처음부터 그 줄의 마지막 '+'까지를 뗀다(패턴은 '+' 없는 줄에서 시작점마다 줄 끝까지 다시 훑음). '+'가 없으면 그대로.
   */
  static String afterLastPlus(String text) {
    int first = text.indexOf('+');
    if (first < 0) return text;
    int start = first;
    while (start > 0 && !lineEnd(text.charAt(start - 1))) start--;
    int end = first;
    while (end < text.length() && !lineEnd(text.charAt(end))) end++;
    int last = text.lastIndexOf('+', end - 1);
    return text.substring(0, start) + text.substring(last + 1);
  }

  /** java.util.regex의 '.'이 넘지 않는 줄 끝 문자(UNIX_LINES 없음). */
  private static boolean lineEnd(char c) {
    return c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' ';
  }

  /**
   * 태그('<'부터 다음 '>'까지)를 뗀다. 결과는 패턴 {@code <[^>]*>}의 replaceAll과 같지만 한 번만 훑는다: '<' 뒤에 '>'가 없으면 그 뒤로는
   * 맞는 태그가 없으므로 나머지를 그대로 붙이고 끝낸다(패턴은 그 '<'마다 끝까지 다시 훑어 길이의 제곱). 상한을 넘는 칸은 읽지 않는다.
   */
  static String strip(String html) {
    if (html == null || !OfficialTextLimit.fits(html)) return "";
    var out = new StringBuilder(html.length());
    int from = 0;
    while (from < html.length()) {
      int open = html.indexOf('<', from);
      if (open < 0) break;
      int close = html.indexOf('>', open + 1);
      if (close < 0) break;
      out.append(html, from, open);
      from = close + 1;
    }
    return out.append(html, from, html.length()).toString();
  }

  private static Double firstNumber(JsonNode node) {
    return node == null || node.isNull() || node.isMissingNode()
        ? null
        : firstNumber(node.asString(""));
  }

  private static Double firstNumber(String text) {
    Matcher m = NUMBER.matcher(text.replace(",", ""));
    return m.find() ? Double.parseDouble(m.group()) : null;
  }

  private static String text(JsonNode node) {
    return node == null || node.isNull() || node.isMissingNode() ? null : node.asString("");
  }

  private static JsonNode textNode(JsonNode node) {
    var value = text(node);
    return value == null ? F.nullNode() : F.stringNode(value);
  }

  private static JsonNode copy(JsonNode node) {
    return node == null || node.isMissingNode() ? F.nullNode() : node.deepCopy();
  }

  /** 원본(JS 수)처럼 정수 값은 정수 노드로, 그 밖은 double. */
  static JsonNode number(double value) {
    if (Double.isFinite(value) && value == Math.rint(value) && Math.abs(value) < 9.0e15)
      return F.numberNode((long) value);
    return F.numberNode(value);
  }
}
