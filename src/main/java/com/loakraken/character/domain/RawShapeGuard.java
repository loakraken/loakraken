package com.loakraken.character.domain;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * 2부 대비 원본 형태 검사: 공식 armories 응답이 오늘 알려진 모양인지 본다(계산 검증 명세 2026-11-28, H1–H7 · W1–W3, 12-01 영 모양
 * H8–H10 · W4–W5: 같은 값을 두 곳에서 읽을 수 있으면 어긋난 0은 HARD, 전투력에 닿지 않거나 실제 상태일 수 있는 0은 WATCH).
 *
 * <p>HARD 규칙(H)이 하나라도 어긋나면 그 원문은 전투력·스펙업 모델이 아는 모양이 아니다. WATCH 규칙(W)은 세기만 하고 막을 이유가 되지 않는다. 이 클래스는
 * 판정만 하고, 세기·로그·막기는 부르는 쪽이 정한다. 규칙 id는 고정된 문자열이라 지표 태그로 써도 개수가 늘지 않는다.
 *
 * <p>오늘의 실제 모양은 막지 않는다: 어빌리티 스톤·문장·보주·부적·완갑·장신구가 없는 경우, 고대·유물이 아닌 장신구의 연마 효과 없음, 아크 패시브 미개방(null 또는
 * 빈 Points), 보석·아크 그리드 없음, 최상위 키 일부 없음.
 */
public final class RawShapeGuard {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

  private static final Map<String, Integer> MAX_PARTS =
      Map.ofEntries(
          Map.entry("무기", 1),
          Map.entry("투구", 1),
          Map.entry("상의", 1),
          Map.entry("하의", 1),
          Map.entry("장갑", 1),
          Map.entry("어깨", 1),
          Map.entry("목걸이", 1),
          Map.entry("귀걸이", 2),
          Map.entry("반지", 2),
          Map.entry("어빌리티 스톤", 1),
          Map.entry("팔찌", 1),
          Map.entry("나침반", 1),
          Map.entry("부적", 1),
          Map.entry("문장", 1),
          Map.entry("보주", 1),
          Map.entry("완갑", 1));
  private static final List<String> CORE_PARTS = List.of("무기", "투구", "상의", "하의", "장갑", "어깨");
  private static final Set<String> ACCESSORIES = Set.of("목걸이", "귀걸이", "반지");
  private static final Set<String> QUALITY_PARTS =
      Set.of("무기", "투구", "상의", "하의", "장갑", "어깨", "목걸이", "귀걸이", "반지");
  private static final Set<String> POLISH_GRADES = Set.of("고대", "유물");
  private static final Set<String> POINT_NAMES = Set.of("진화", "깨달음", "도약");
  // 3티어 멸화·홍염도 오늘의 모양이다(전투력 보석 모델·장비 요약이 읽음, 2026-10 표본에 다수).
  private static final Pattern GEM_NAME =
      Pattern.compile("^\\d+레벨 (겁화|작열|광휘|멸화|홍염)의 보석( \\(귀속\\))?$");
  private static final List<Pattern> GEM_SKILL =
      List.of(
          Pattern.compile("^피해 [\\d.]+% 증가$"),
          Pattern.compile("^재사용 대기시간 [\\d.]+% 감소$"),
          Pattern.compile("^지원 효과 [\\d.]+ ?% 증가$"));
  private static final Pattern GRID_SLOT = Pattern.compile("^(질서|혼돈)의 (해|달|별) 코어 : .+$");
  private static final Set<String> ENGRAVING_KEYS =
      Set.of("AbilityStoneLevel", "Description", "Grade", "Level", "Name");
  private static final Set<String> TOP_LEVEL_KEYS =
      Set.of(
          "ArmoryProfile",
          "ArmoryEquipment",
          "ArmoryAvatars",
          "ArmorySkills",
          "ArmoryEngraving",
          "ArmoryCard",
          "ArmoryGem",
          "ArkPassive",
          "ArkGrid",
          "ColosseumInfo",
          "Collectibles");
  private static final Pattern POINT_DESCRIPTION =
      Pattern.compile("^((\\d+|\\?)랭크 (\\d+|\\?)레벨|미개방|)$");

  public static final String NO_EQUIPMENT = "H1_NO_EQUIPMENT";
  public static final String UNKNOWN_PART = "H1_UNKNOWN_PART";
  public static final String PART_COUNT = "H1_PART_COUNT";
  public static final String CORE_PART_MISSING = "H1_CORE_PART_MISSING";
  public static final String QUALITY = "H2_QUALITY";
  public static final String POLISH = "H3_POLISH";
  public static final String BRACELET = "H4_BRACELET";
  public static final String ARK_PASSIVE = "H5_ARK_PASSIVE";
  public static final String GEM = "H6_GEM";
  public static final String ARK_GRID = "H7_ARK_GRID";

  /** 무기 품질과 '추가 피해 +X%' 줄이 맞지 않거나 줄이 없다(X = 10 + 품질² ÷ 500, 0.011 안). */
  public static final String WEAPON_ADD_DAMAGE = "H8_WEAPON_ADD_DAMAGE";

  /** 고대·유물 장신구의 '연마 효과' 본문에 빈 줄만 있다. */
  public static final String POLISH_EMPTY = "H9_POLISH_EMPTY";

  /** 진화·도약 포인트가 0인데 그 이름의 노드가 있거나 설명에 랭크·레벨이 1 이상이다. */
  public static final String POINT_ZERO = "H10_POINT_ZERO";

  public static final String ENGRAVING_KEY_SET = "W1_ENGRAVING_KEYS";
  public static final String TOP_LEVEL_KEY = "W2_TOP_LEVEL_KEY";
  public static final String POINT_DESCRIPTION_FORM = "W3_POINT_DESCRIPTION";

  /** 방어구·장신구 품질 0(전투력에 닿지 않아 계산은 하고 세기만 한다. 스펙업 품질 줄은 무기만 낸다). */
  public static final String QUALITY_ZERO = "W4_QUALITY_ZERO";

  /** 진화·도약 포인트 0, 그 이름의 노드도 랭크·레벨도 없음(열지 않은 상태라 계산은 한다). */
  public static final String POINT_ZERO_UNOPENED = "W5_POINT_ZERO";

  private static final Set<String> ZERO_CHECKED_POINTS = Set.of("진화", "도약");
  private static final Pattern RANK_LEVEL = Pattern.compile("(\\d+)랭크 (\\d+)레벨");
  private static final Pattern WEAPON_ADD_DAMAGE_LINE =
      Pattern.compile("^추가 피해 \\+(\\d+(?:\\.\\d+)?)%$");
  private static final Pattern BR = Pattern.compile("(?i)<br\\s*/?>");
  private static final double ADD_DAMAGE_TOLERANCE = 0.011;

  private RawShapeGuard() {}

  /** 판정 결과. {@code hard}가 비어 있으면 오늘의 모양이다. 둘 다 정렬된 규칙 id 목록. */
  public record Verdict(List<String> hard, List<String> watch) {
    public Verdict {
      hard = List.copyOf(hard);
      watch = List.copyOf(watch);
    }

    public boolean supported() {
      return hard.isEmpty();
    }

    /** 지표 태그용 규칙 묶음(H1…H10, W1…W5). 세부 id의 첫 '_' 앞(H10이 H1로 섞이지 않게). */
    public static String group(String ruleId) {
      int cut = ruleId.indexOf('_');
      return cut < 0 ? ruleId : ruleId.substring(0, cut);
    }
  }

  public static Verdict check(JsonNode armory) {
    var hard = new TreeSet<String>();
    var watch = new TreeSet<String>();
    JsonNode root = armory == null ? MissingNode.getInstance() : armory;
    var equipment = root.path("ArmoryEquipment");
    if (!equipment.isArray()) hard.add(NO_EQUIPMENT);
    else checkEquipment(equipment, hard, watch);
    checkArkPassive(root.path("ArkPassive"), hard, watch);
    checkGems(root.path("ArmoryGem"), hard);
    checkArkGrid(root.path("ArkGrid").path("Slots"), hard);
    checkEngravings(root.path("ArmoryEngraving").path("ArkPassiveEffects"), watch);
    if (root.isObject())
      for (var entry : root.properties())
        if (!TOP_LEVEL_KEYS.contains(entry.getKey())) {
          watch.add(TOP_LEVEL_KEY);
          break;
        }
    return new Verdict(List.copyOf(hard), List.copyOf(watch));
  }

  private static void checkEquipment(JsonNode equipment, Set<String> hard, Set<String> watch) {
    var count = new HashMap<String, Integer>();
    for (var item : equipment) {
      var type = item.path("Type").asString("");
      var seen = count.merge(type, 1, Integer::sum);
      var max = MAX_PARTS.get(type);
      if (max == null) hard.add(UNKNOWN_PART);
      else if (seen > max) hard.add(PART_COUNT);
      var tooltip = item.path("Tooltip").asString("");
      var tree = parse(tooltip);
      var quality = tree.path("Element_001").path("value").path("qualityValue");
      if (QUALITY_PARTS.contains(type)) {
        if (!quality.isNumber()) hard.add(QUALITY);
        else if ("무기".equals(type)) checkWeaponAddDamage(tree, quality.doubleValue(), hard);
        else if (quality.doubleValue() == 0) watch.add(QUALITY_ZERO);
      }
      if (ACCESSORIES.contains(type) && POLISH_GRADES.contains(item.path("Grade").asString(""))) {
        if (!strip(tooltip).contains("연마 효과")) hard.add(POLISH);
        else if (polishBodyEmpty(tree)) hard.add(POLISH_EMPTY);
      }
      if ("팔찌".equals(type) && !strip(tooltip).contains("팔찌 효과")) hard.add(BRACELET);
    }
    for (var core : CORE_PARTS) if (!count.containsKey(core)) hard.add(CORE_PART_MISSING);
  }

  /** 툴팁 JSON. 상한을 넘거나 읽지 못하면 빈 노드(다른 툴팁 파서와 같은 규칙). */
  private static JsonNode parse(String tooltip) {
    if (!OfficialTextLimit.fits(tooltip)) return MissingNode.getInstance();
    try {
      return MAPPER.readTree(tooltip);
    } catch (JacksonException exception) {
      return MissingNode.getInstance();
    }
  }

  /** H8: 무기 품질 q면 '추가 피해 +X%' 줄이 있고 X가 10 + q² ÷ 500에서 0.011 안이다(게임의 올림 0.01을 넘지 않음). */
  private static void checkWeaponAddDamage(JsonNode tree, double quality, Set<String> hard) {
    Double shown = null;
    for (var line : partLines(tree)) {
      var m = WEAPON_ADD_DAMAGE_LINE.matcher(line);
      if (m.matches()) {
        shown = Double.parseDouble(m.group(1));
        break;
      }
    }
    double expected = 10 + quality * quality / 500;
    if (shown == null || Math.abs(shown - expected) > ADD_DAMAGE_TOLERANCE)
      hard.add(WEAPON_ADD_DAMAGE);
  }

  /** H9: '연마 효과' 칸이 있는데 그 본문에 빈 줄만 있다(태그를 뗀 뒤). */
  private static boolean polishBodyEmpty(JsonNode tree) {
    for (var e : tree.properties()) {
      var value = e.getValue().path("value");
      if ("ItemPartBox".equals(e.getValue().path("type").asString(""))
          && strip(value.path("Element_000").asString("")).contains("연마 효과"))
        return lines(value.path("Element_001")).isEmpty();
    }
    return false;
  }

  /** 모든 ItemPartBox 본문 줄(태그를 떼고 빈 줄은 뺌). */
  private static List<String> partLines(JsonNode tree) {
    var out = new java.util.ArrayList<String>();
    for (var e : tree.properties())
      if ("ItemPartBox".equals(e.getValue().path("type").asString("")))
        out.addAll(lines(e.getValue().path("value").path("Element_001")));
    return out;
  }

  private static List<String> lines(JsonNode body) {
    var out = new java.util.ArrayList<String>();
    var html = body.isString() ? body.asString() : body.isMissingNode() ? "" : body.toString();
    for (var line : BR.split(html, -1)) {
      var text = strip(line);
      if (!text.isEmpty()) out.add(text);
    }
    return out;
  }

  private static void checkArkPassive(JsonNode arkPassive, Set<String> hard, Set<String> watch) {
    var points = arkPassive.path("Points");
    if (!points.isArray() || points.isEmpty()) return;
    var nodes = new HashSet<String>();
    for (var effect : arkPassive.path("Effects")) nodes.add(effect.path("Name").asString(""));
    var names = new HashSet<String>();
    var unknown = false;
    for (var point : points) {
      var name = point.path("Name").asString("");
      names.add(name);
      if (!POINT_NAMES.contains(name)) unknown = true;
      var description = point.path("Description");
      var text =
          description.isNull() || description.isMissingNode() ? "" : description.asString("");
      if (!POINT_DESCRIPTION.matcher(strip(text)).matches()) watch.add(POINT_DESCRIPTION_FORM);
      var value = point.path("Value");
      if (ZERO_CHECKED_POINTS.contains(name) && value.isNumber() && value.doubleValue() == 0) {
        if (nodes.contains(name) || rankShown(strip(text))) hard.add(POINT_ZERO);
        else watch.add(POINT_ZERO_UNOPENED);
      }
    }
    if (unknown || !names.contains("진화") || !names.contains("도약")) hard.add(ARK_PASSIVE);
  }

  /** 설명의 'N랭크 M레벨'에서 N이나 M이 1 이상인가. */
  private static boolean rankShown(String description) {
    var m = RANK_LEVEL.matcher(description);
    // 수로 바꾸지 않고 0만인지 본다(자릿수가 길어도 넘치지 않음).
    return m.find() && (!m.group(1).matches("0+") || !m.group(2).matches("0+"));
  }

  private static void checkGems(JsonNode gem, Set<String> hard) {
    for (var g : gem.path("Gems"))
      if (!GEM_NAME.matcher(strip(g.path("Name").asString(""))).matches()) hard.add(GEM);
    for (var skill : gem.path("Effects").path("Skills")) {
      var description = skill.path("Description");
      Iterable<JsonNode> lines = description.isArray() ? description : List.of(description);
      for (var line : lines) {
        if (line.isMissingNode() || line.isNull()) continue;
        var text = strip(line.asString(""));
        if (GEM_SKILL.stream().noneMatch(p -> p.matcher(text).matches())) hard.add(GEM);
      }
    }
  }

  private static void checkArkGrid(JsonNode slots, Set<String> hard) {
    for (var slot : slots) {
      if (!GRID_SLOT.matcher(strip(slot.path("Name").asString(""))).matches()) hard.add(ARK_GRID);
      for (var g : slot.path("Gems"))
        if (!g.path("Index").isNumber() || !g.path("IsActive").isBoolean()) hard.add(ARK_GRID);
    }
  }

  private static void checkEngravings(JsonNode effects, Set<String> watch) {
    for (var effect : effects) {
      var keys = new HashSet<String>();
      for (var entry : effect.properties()) keys.add(entry.getKey());
      if (!keys.equals(ENGRAVING_KEYS)) watch.add(ENGRAVING_KEY_SET);
    }
  }

  /**
   * 태그를 공백으로 바꾸고 공백을 하나로 모은다. 상한({@link OfficialTextLimit})을 넘는 칸은 깨진 응답으로 보고 빈 값이다. 태그 떼기는 한 번
   * 훑기다(코덱스 #1125 P2: '<[^>]+>' 패턴은 닫는 '>' 없는 '<'가 많으면 시작점마다 끝까지 다시 훑어 길이의 제곱이 된다). 결과는 그 패턴과 같다:
   * 태그는 '<' 뒤 다음 '>'까지(사이에 '<'가 있어도 한 태그, 빈 '<>'는 태그가 아님), 뒤에 '>'가 없으면 나머지는 그대로.
   */
  static String strip(String text) {
    if (!OfficialTextLimit.fits(text)) return "";
    return SPACES.matcher(stripTags(text)).replaceAll(" ").strip();
  }

  static String stripTags(String text) {
    var out = new StringBuilder(text.length());
    int i = 0;
    while (i < text.length()) {
      char c = text.charAt(i);
      if (c != '<') {
        out.append(c);
        i++;
        continue;
      }
      int close = text.indexOf('>', i + 1);
      if (close < 0) {
        // 뒤에 '>'가 없으니 더 이상 태그가 없다 — 나머지를 그대로 두고 끝낸다(다시 훑지 않음).
        out.append(text, i, text.length());
        break;
      }
      if (close == i + 1) {
        // '<>'는 태그가 아니다(패턴의 [^>]+는 한 글자 이상).
        out.append(c);
        i++;
        continue;
      }
      out.append(' ');
      i = close + 1;
    }
    return out.toString();
  }
}
