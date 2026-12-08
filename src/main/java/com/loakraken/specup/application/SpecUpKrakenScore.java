package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService.Change;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterPosition;
import com.loakraken.character.domain.CombatPowerRefineModel;
import com.loakraken.character.domain.GemBaseAttack;
import com.loakraken.character.domain.KrakenScoreBracelet;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreSupport;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 스펙업 후보 하나의 Δ크라켄 점수. 캐릭터 결과에 캐시된 점수 엔진 입력의 <b>사본</b>에 그 후보만 적용해 딜러 점수를 다시 계산한다(원본 입력은 그대로, 공식 호출
 * 없음). 바꾸는 곳은 엔진이 읽는 필드뿐이다: 보석 레벨·기본 공격력 %(순서·합 다시), 각인 레벨, 무기 품질, 재련 부위 스탯(전투력 재련 모델 단계표의 Δ), 깨달음
 * 카르마 레벨, 스톤 세공 레벨·레벨 보너스, 장신구 연마 줄(#575). 근거가 없으면(빈 칸 보석·서포터·상급 재련 등) null이고 근사하지 않는다.
 */
@Component
public class SpecUpKrakenScore {
  public static final String RULE_VERSION = "spec-up-kraken-v1";
  private static final JsonNodeFactory F = JsonNodeFactory.instance;

  /** 입력 매퍼와 같은 부위 키. */
  static final Map<String, String> PARTS =
      Map.of(
          "무기", "weapon",
          "투구", "helmet",
          "상의", "armor",
          "하의", "pants",
          "장갑", "gloves",
          "어깨", "shoulder");

  private final KrakenScoreEngine.Tables tables;
  private final CombatPowerRefineModel.Coefficients refine;
  private final boolean enabled;

  public SpecUpKrakenScore(
      KrakenScoreEngine.Tables tables,
      CombatPowerRefineModel.Coefficients refine,
      @Value("${kraken-score.enabled:false}") boolean enabled) {
    this.tables = tables;
    this.refine = refine;
    this.enabled = enabled;
  }

  /**
   * 캐릭터 하나의 계산 기준. unavailable이 있으면 모든 후보의 Δ점수는 null이고 KRAKEN 정렬은 효율 순으로 되돌린다. unavailable 값:
   * DISABLED(점수 기능 꺼짐), INPUT_PENDING(점수 입력이 없는 이전 조회), ROLE_UNKNOWN, CHARACTER_DATA_UNREADABLE(점수
   * 입력에 읽지 못한 칸), SCORE_UNAVAILABLE(점수가 음수·수 아님). support = 서포터 점수식(서폿 스펙 포인트)으로 계산했는가 — 비교 기준 B도
   * 역할에 따라 점수 키만 바꾸고 후보는 같게 만든다.
   */
  public record Context(
      JsonNode input,
      double before,
      String unavailable,
      boolean support,
      KrakenScoreBracelet.Parts bracelet,
      KrakenScoreEngine.Factors factors) {
    Context(
        JsonNode input,
        double before,
        String unavailable,
        boolean support,
        KrakenScoreBracelet.Parts bracelet) {
      this(input, before, unavailable, support, bracelet, null);
    }

    Context(JsonNode input, double before, String unavailable, boolean support) {
      this(input, before, unavailable, support, null, null);
    }

    Context(JsonNode input, double before, String unavailable) {
      this(input, before, unavailable, false, null, null);
    }

    boolean available() {
      return unavailable == null;
    }

    /** 화면 점수(소수 둘째 자리). */
    BigDecimal shown() {
      return available() ? round2(before) : null;
    }
  }

  /**
   * 2부 대비 막기(계약 2026-11-28): 막으면 점수 문맥이 없다(GAME_UPDATE_UNSUPPORTED): Δ점수 null, KRAKEN은 효율 순으로. 세기는
   * 화면 입구에서 한 번만 한다. guard는 요청 처음에 한 번 읽은 스펙업 끄기·막기 스위치 값이다(PM 총괄 12-07 S8, 여기서 설정을 다시 읽지 않음).
   */
  private static boolean blocked(
      CharacterResult snapshot, com.loakraken.character.application.CombatPowerGuard.Read guard) {
    return com.loakraken.character.application.CombatPowerGuard.isBlocked(snapshot, guard);
  }

  Context context(
      CharacterResult snapshot, com.loakraken.character.application.CombatPowerGuard.Read guard) {
    if (blocked(snapshot, guard)) return new Context(null, Double.NaN, BLOCKED);
    if (!enabled) return new Context(null, Double.NaN, "DISABLED");
    return internalContext(snapshot, guard);
  }

  static final String BLOCKED =
      com.loakraken.character.domain.CombatPowerReasons.GAME_UPDATE_UNSUPPORTED.code();

  /**
   * 점수 표시 스위치(kraken-score.enabled)와 상관없이 만든 점수 문맥. 화면에 점수를 보이지 않을 때도 비교 기준처럼 점수로 정하는 것(스톤 배치)에만
   * 쓴다(PM 총괄 11-15).
   */
  Context internalContext(
      CharacterResult snapshot, com.loakraken.character.application.CombatPowerGuard.Read guard) {
    if (blocked(snapshot, guard)) return new Context(null, Double.NaN, BLOCKED);
    var input = snapshot.krakenScoreInput();
    if (input == null || !input.isObject()) return new Context(null, Double.NaN, "INPUT_PENDING");
    var details = snapshot.details();
    var position =
        CharacterPosition.judge(details.profile().className(), details.loadout().arkPassive());
    if (position.role() == null) return new Context(null, Double.NaN, "ROLE_UNKNOWN");
    // 서포터는 서포터 점수식(점수 API와 같은 KrakenScoreSupport.score). 후보·바꾸는 필드는 딜러와 같다(PM 총괄 10-25: 서포터 점수 기준
    // 줄).
    boolean support = position.role() == CharacterPosition.Role.SUPPORT;
    // 점수 서비스와 같은 조건·같은 이유: 무기·아크 패시브가 비거나 읽지 못한 칸 표시가 있으면 엔진이 그 칸을 0이나 ×1로 계산한다 — 점수 값 문제
    // (SCORE_UNAVAILABLE)가 아니라 캐릭터 정보를 읽지 못한 것(PM 총괄 11-30, 계산 검증 20:26).
    if (!com.loakraken.character.application.KrakenScoreService.scorable(input))
      return new Context(
          null,
          Double.NaN,
          com.loakraken.character.domain.CombatPowerReasons.CHARACTER_DATA_UNREADABLE.code(),
          support);
    // 딜러는 바탕 입력의 팔찌 총배율 여덟 값을 문맥에 둔다: 후보마다 그 후보가 바꾸지 않는 곳만 읽는 값은 다시 쓴다(PM 총괄 12-07 (5) 팔찌 먼저).
    // 요소 11개도 같다(PM 총괄 12-07 (5) 요소 다음).
    var bracelet = support ? null : braceletParts(input, null, null);
    var factors = bracelet == null ? null : factors(input, null, null);
    double before =
        factors == null ? score(input, support) : KrakenScoreEngine.dealerScore(factors, bracelet);
    if (!usable(before)) return new Context(null, Double.NaN, "SCORE_UNAVAILABLE", support);
    return new Context(input, before, null, support, bracelet, factors);
  }

  /** 팔찌 총배율 여덟 값(before·written이 있으면 다시 쓰는 값). 재지 못하면 null(점수는 예전 길로 재어 같은 실패를 낸다). */
  private KrakenScoreBracelet.Parts braceletParts(
      JsonNode input, KrakenScoreBracelet.Parts before, Set<String> written) {
    try {
      return before == null
          ? KrakenScoreBracelet.parts(input, tables)
          : KrakenScoreBracelet.parts(input, tables, before, written);
    } catch (RuntimeException exception) {
      return null;
    }
  }

  /** 요소 11개(before·written이 있으면 다시 쓰는 값). 재지 못하면 null(점수는 예전 길로 재어 같은 실패를 낸다). */
  private KrakenScoreEngine.Factors factors(
      JsonNode input, KrakenScoreEngine.Factors before, Set<String> written) {
    try {
      return before == null
          ? KrakenScoreEngine.factors(input, tables)
          : KrakenScoreEngine.factors(input, tables, before, written);
    } catch (RuntimeException exception) {
      return null;
    }
  }

  /** writes의 경로를 '.'으로 이은 바뀐 곳(KrakenScoreBracelet.SECTIONS와 같은 표기). */
  static Set<String> sections(String[][] paths) {
    var out = new java.util.LinkedHashSet<String>();
    for (var path : paths) out.add(String.join(".", path));
    return out;
  }

  /**
   * 시뮬레이터 입력으로 나타낼 수 없는 후보(점수 입력에서 만든 후보)의 바꿀 값. Karma = 깨달음 카르마 레벨, Stone = 스톤 증가 각인 두 개의 세공 레벨(스톤
   * 줄 순서), Polish = 장신구 한 부위(입력 키 necklace·earing1·…)의 연마 줄 전체.
   */
  sealed interface Edit permits Karma, Stone, Polish, Avatar {}

  /**
   * 아바타 등급 줄(PM 총괄 12-04): deltaPct = 목표 % − 그 부위 지금 %(%p, 시뮬레이터가 읽은 값), simulatorSum = 시뮬레이터가 읽은 네
   * 부위 % 합. 점수 입력의 합이 simulatorSum과 다르면 재지 않는다.
   */
  record Avatar(double deltaPct, double simulatorSum) implements Edit {}

  record Karma(int level) implements Edit {}

  record Stone(Map<String, Integer> levels) implements Edit {}

  /**
   * 연마 교체: slot은 점수 입력의 부위, option은 목표 장신구의 점수 줄. index·current·lines는 전투력 계산용(장비 순번, 목표를 만든 지금 줄,
   * 지금 줄 순서대로 바꿀 줄, null은 빠진 줄)이고 없으면 null(서포터 후보 등).
   */
  record Polish(
      String slot, List<String> option, Integer index, List<String> current, List<String> lines)
      implements Edit {
    Polish(String slot, List<String> option) {
      this(slot, option, null, null, null);
    }
  }

  /** 후보 하나를 적용한 Δ점수(반올림 전). 계산할 수 없으면 null. */
  Double delta(Context context, CharacterLoadout loadout, Change change) {
    if (context == null || !context.available() || change == null || change.kind() == null)
      return null;
    // 빈 보석 칸 줄(겁화)은 추천 순서와 같은 채우기로 잰다: 넣을 스킬을 점수로 골라 그 Δ(계산 검증 12-01 W-SO P2, 목록과 추천 순서 첫 단계가 같게).
    // 고를 근거가 없으면(딜 지분 프리셋 '데이터 없음') null이고 줄은 KRAKEN_SCORE_EMPTY_GEM_SLOT 이유를 그대로 준다.
    if (change.kind()
            == com.loakraken.character.application.CombatPowerSimulationService.Kind.GEM_LEVEL
        && change.slot() != null
        && change.level() != null
        && emptyGemSlot(loadout, change.slot())) {
      var scored =
          chainedScored(
              context, loadout, Map.of("GEM_LEVEL:" + change.slot(), List.of(change)), Map.of());
      return scored == null ? null : scored.score() - context.before();
    }
    var written = writes(change);
    var copy = edited(copyFor(context.input(), written), loadout, change);
    return rescore(context, copy, copy != null, written);
  }

  /**
   * 목록 후보 change가 점수 입력에서 쓰는 곳(맨 위부터의 경로). copyFor는 이 경로만 새로 복사하고 나머지는 원본 입력을 함께 쓴다(PM 총괄 12-07
   * S1). 편집 함수가 쓰는 곳을 바꾸면 여기도 바꾼다. 시험이 편집 종류마다 전체 복사와 같은 사본인지 본다.
   */
  static String[][] writes(Change change) {
    return switch (change.kind()) {
      case GEM_LEVEL -> new String[][] {{"gem"}};
      case ENGRAVING_LEVEL -> new String[][] {{"engraving"}};
      case EQUIPMENT_QUALITY, EQUIPMENT_REFINE, EQUIPMENT_ADVANCED_REFINE, ARM_GUARD ->
          new String[][] {{"armory", "equipment"}};
      case ARK_GRID_CORE -> new String[][] {{"arkGrid"}};
      default -> new String[0][];
    };
  }

  /** 목록 후보 change를 copy에 적용한다. 적용하지 못하면 null. */
  ObjectNode edited(ObjectNode copy, CharacterLoadout loadout, Change change) {
    boolean applied =
        switch (change.kind()) {
          case GEM_LEVEL -> gem(copy, loadout, change.slot(), change.level());
          case ENGRAVING_LEVEL -> engraving(copy, change.name(), change.level());
          case EQUIPMENT_QUALITY -> quality(copy, change.quality());
          case EQUIPMENT_REFINE -> refine(copy, loadout, change.index(), change.refine());
          // 목록 상급 재련 줄(일반 재련은 지금 그대로, 단계표 (재련, 지금 상급) → (재련, 목표 상급) Δ).
          case EQUIPMENT_ADVANCED_REFINE ->
              change.level() != null
                  && refineTo(copy, loadout, change.index(), null, change.level());
          case ARM_GUARD -> armGuard(copy, loadout, change.level(), change.grade());
          // 목록 코어 줄(PM 총괄 12-01): 점수 입력의 그 코어(공식 이름이 같은 행)의 포인트·등급만 바꾼다. 점수 표는 비교 기준처럼 구간
          // 포인트(10·14·17~20)만 있다.
          case ARK_GRID_CORE ->
              arkGridCore(copy, loadout, change.slotIndex(), change.grade(), change.point());
          default -> false;
        };
    return applied ? copy : null;
  }

  /**
   * 점수 입력 input의 사본: paths의 경로마다 가는 길의 객체는 얕게, 경로 끝은 깊게 복사하고, 나머지 부분은 input과 같은 노드를 함께 쓴다. 후보마다 입력
   * 전체를 깊게 복사하던 것을 바꾼 것이다(PM 총괄 12-07 S1, 목록 CPU의 약 5%). 함께 쓰는 부분은 편집 함수가 쓰지 않고(writes) 점수 엔진은 입력을
   * 읽기만 한다(시험이 모든 고정 자료로 확인).
   *
   * <p>지킬 것은 "함께 쓰는 입력에 쓰지 않는다" 하나다. 스레드 수가 아니다. 입력 나무는 이미 여러 스레드가 같이 읽을 수 있다(캐릭터 한 번 읽기가 같은 결과를
   * 기다린 요청들에게 나눠 주고, 카드 계산은 같은 입력을 비동기로 읽는다). 아무도 쓰지 않으니 안전하다. writes가 편집 종류마다 빠짐없는 한, 후보를 여러 스레드에서
   * 채점해도 읽기 전용 형은 필요 없다(코드 리뷰 #1384 P3-4).
   */
  static ObjectNode copyFor(JsonNode input, String[][] paths) {
    var root = shallow((ObjectNode) input);
    for (var path : paths) {
      ObjectNode parent = root;
      for (int i = 0; i < path.length; i++) {
        var child = parent.get(path[i]);
        if (child == null) break;
        if (i < path.length - 1 && child instanceof ObjectNode next) {
          var copy = shallow(next);
          parent.set(path[i], copy);
          parent = copy;
        } else {
          parent.set(path[i], child.deepCopy());
          break;
        }
      }
    }
    return root;
  }

  /** 같은 순서·같은 노드 팩토리의 얕은 복사(자식 노드는 함께 씀). */
  private static ObjectNode shallow(ObjectNode node) {
    return node.objectNode().setAll(node);
  }

  /**
   * 코어 젬 교체 줄의 Δ크라켄 점수(반올림 전, PM 총괄 12-02 계획 (a) 2단계): 교체 끝 분포의 기대값. 끝마다 점수 입력의 그 코어 포인트와 공격력·추가
   * 피해·보스 피해 젬 효과(레벨 합과 그 레벨의 툴팁 값)를 바꿔 다시 잰다. 같은 (코어, 포인트, 세 레벨)은 cache로 한 번만 잰다(같은 목록 만들기 안에서).
   * 하나라도 잴 수 없으면 null.
   */
  Double coreSwapDelta(
      Context context,
      CharacterLoadout loadout,
      int slotIndex,
      String grade,
      Map<CorePointPricing.Outcome, Double> outcomes,
      Map<String, Double> cache) {
    if (context == null || !context.available() || outcomes == null || outcomes.isEmpty())
      return null;
    double sum = 0;
    for (var entry : outcomes.entrySet()) {
      var outcome = entry.getKey();
      var key =
          slotIndex
              + "|"
              + outcome.point()
              + "|"
              + outcome.attack()
              + "|"
              + outcome.addDamage()
              + "|"
              + outcome.bossDamage()
              // 서포터 끝(계산 검증 12-04): 서포터 젬 효과 셋도 열쇠에 넣는다. 딜러 열쇠는 예전과 같다.
              + (outcome.support()
                  ? "|s|"
                      + outcome.allyAttack()
                      + "|"
                      + outcome.allyDamage()
                      + "|"
                      + outcome.brand()
                  : "");
      double delta =
          cache.computeIfAbsent(
              key,
              k -> {
                var written = new String[][] {{"arkGrid"}};
                var copy = copyFor(context.input(), written);
                boolean applied =
                    arkGridCore(copy, loadout, slotIndex, grade, outcome.point())
                        && gemEffects(copy, outcome);
                var value = rescore(context, copy, applied, written);
                return value == null ? Double.NaN : value;
              });
      if (Double.isNaN(delta)) return null;
      sum += entry.getValue() * delta;
    }
    return sum;
  }

  /**
   * 점수 입력 arkGrid.gemEffects의 공격력·추가 피해·보스 피해를 그 레벨 합과 툴팁 값(⌊레벨 × 비율 × 100⌋ ÷ 100)으로 바꾼다. 없는 효과는
   * 레벨이 있을 때만 더한다. arkGrid가 없으면 false.
   */
  static boolean gemEffects(ObjectNode input, CorePointPricing.Outcome outcome) {
    if (!(input.get("arkGrid") instanceof ObjectNode grid)) return false;
    ArrayNode effects =
        grid.get("gemEffects") instanceof ArrayNode existing
            ? existing
            : grid.putArray("gemEffects");
    if (outcome.support()) {
      // 서포터 끝(계산 검증 12-04): 서포터 점수식이 읽는 젬 효과 셋.
      setGemEffect(effects, "아군 공격 강화", outcome.allyAttack());
      setGemEffect(effects, "아군 피해 강화", outcome.allyDamage());
      setGemEffect(effects, "낙인력", outcome.brand());
      return true;
    }
    setGemEffect(effects, "공격력", outcome.attack());
    setGemEffect(effects, "추가 피해", outcome.addDamage());
    setGemEffect(effects, "보스 피해", outcome.bossDamage());
    return true;
  }

  private static void setGemEffect(ArrayNode effects, String name, int level) {
    var value = com.loakraken.character.domain.ArkGridGemEffectValue.value(name, level);
    for (var effect : effects)
      if (effect instanceof ObjectNode node && name.equals(node.path("name").asString(""))) {
        node.put("level", level);
        node.put("effect", value);
        return;
      }
    if (level > 0) {
      var node = effects.addObject();
      node.put("name", name);
      node.put("level", level);
      node.put("effect", value);
    }
  }

  /** 점수 입력 arkGrid.core에서 slotIndex 코어(공식 이름으로 찾음)의 포인트·등급을 바꾼다. 찾지 못하면 false. */
  static boolean arkGridCore(
      ObjectNode input, CharacterLoadout loadout, Integer slotIndex, String grade, Integer point) {
    if (slotIndex == null || point == null || loadout.arkGrid() == null) return false;
    String name = null;
    for (var slot : loadout.arkGrid().slots())
      if (slot != null && slotIndex.equals(slot.index())) name = slot.name();
    if (name == null) return false;
    ObjectNode target = null;
    for (var row : input.path("arkGrid").path("core"))
      if (name.strip().equals(row.path("name").asString("").strip())) {
        if (target != null) return false; // 같은 이름이 둘이면 어느 코어인지 모른다
        target = (ObjectNode) row;
      }
    if (target == null) return false;
    target.put("point", point);
    if (grade != null) target.put("grade", grade);
    return true;
  }

  /** 점수 입력에서 만든 후보 하나를 적용한 Δ점수(반올림 전). 계산할 수 없으면 null. */
  Double delta(Context context, Edit edit) {
    if (context == null || !context.available() || edit == null) return null;
    var written = writes(edit);
    var copy = edited(copyFor(context.input(), written), edit);
    return rescore(context, copy, copy != null, written);
  }

  /**
   * 점수 입력에서 만든 후보 edit가 쓰는 곳(writes(Change)와 같은 뜻). 연마는 그 부위만 쓴다(polish가
   * armory.accessory.부위.option만 바꿈). 부위가 없으면 장신구 전체(예전 경로).
   */
  static String[][] writes(Edit edit) {
    return switch (edit) {
      case Karma karma -> new String[][] {{"arkPassive", "enlightenment"}};
      case Stone stone -> new String[][] {{"engraving"}, {"armory", "abilityStone"}};
      case Polish polish ->
          polish.slot() == null
              ? new String[][] {{"armory", "accessory"}}
              : new String[][] {{"armory", "accessory", polish.slot()}};
      case Avatar avatar -> new String[][] {{"avatar"}};
    };
  }

  /** 점수 입력에서 만든 후보 edit를 copy에 적용한다. 적용하지 못하면 null. */
  static ObjectNode edited(ObjectNode copy, Edit edit) {
    boolean applied =
        switch (edit) {
          case Karma karma -> karma(copy, karma.level());
          case Stone stone -> stone(copy, stone.levels());
          case Polish polish -> polish(copy, polish.slot(), polish.option());
          case Avatar avatar -> avatar(copy, avatar);
        };
    return applied ? copy : null;
  }

  /**
   * 아바타 등급 줄(PM 총괄·계산 검증 12-04): 점수 입력의 아바타 주스탯 % 합(avatar.avatarStats)을 그 부위의 (목표 % − 지금 %)만큼 바꾼다.
   * 점수 입력의 합이 시뮬레이터가 읽은 네 부위 합과 다르면(0.01 넘게) 적용하지 않는다(두 읽기가 다른 칸이 있을 수 있음, 지금 값에서 잴 수 없음).
   */
  static boolean avatar(ObjectNode copy, Avatar avatar) {
    var node = copy.path("avatar");
    if (!(node instanceof ObjectNode avatarNode) || !node.path("avatarStats").isNumber())
      return false;
    double sum = node.path("avatarStats").asDouble();
    if (!avatarMatches(sum, avatar.simulatorSum())) return false;
    avatarNode.put("avatarStats", sum + avatar.deltaPct());
    return true;
  }

  /** 점수 입력의 아바타 % 합과 시뮬레이터의 네 부위 합이 같은가(0.01 안). */
  static boolean avatarMatches(double inputSum, double simulatorSum) {
    return Math.abs(inputSum - simulatorSum) <= 0.01 + 1e-9;
  }

  /** 점수 입력의 아바타 % 합. 없으면 null. */
  static Double avatarSum(Context context) {
    if (context == null || context.input() == null) return null;
    var node = context.input().path("avatar").path("avatarStats");
    return node.isNumber() ? node.asDouble() : null;
  }

  /**
   * 추천 순서(sort=KRAKEN)의 점수(반올림 전): 처음 점수 입력에 칸마다 그 칸의 마지막 단계 변경을 모두 적용한 점수. 점수 입력 편집은 처음 장비 기준(목표
   * 값으로 바꿈)이라 단계를 이어 붙이지 않고 매번 처음 입력에서 다시 적용한다(시뮬레이터 flatten(applied)와 같은 뜻). edits는 연마 교체 칸의 점수 입력
   * 편집(그 칸의 POLISH 변경 대신). 하나라도 적용할 수 없거나 점수를 낼 수 없으면 null.
   */
  Double chainedScore(
      Context context,
      CharacterLoadout loadout,
      Map<String, List<Change>> slots,
      Map<String, Edit> edits) {
    var scored = chainedScored(context, loadout, slots, edits);
    return scored == null ? null : scored.score();
  }

  /** chainedScore와 같고, 빈 보석 칸을 채운 단계가 있으면 점수가 가정한 스킬도 준다. */
  Scored chainedScored(
      Context context,
      CharacterLoadout loadout,
      Map<String, List<Change>> slots,
      Map<String, Edit> edits) {
    return chainedScored(context, loadout, slots, edits, null);
  }

  /** chainedScored와 같고, fillMemo(한 추천 순서 안에서만)로 같은 채우기의 스킬 고르기를 다시 쓴다(fillGems). */
  Scored chainedScored(
      Context context,
      CharacterLoadout loadout,
      Map<String, List<Change>> slots,
      Map<String, Edit> edits,
      Map<String, List<Fill>> fillMemo) {
    if (context == null || !context.available() || slots == null) return null;
    var copy = (ObjectNode) context.input().deepCopy();
    // 빈 보석 칸(지금 장비에 보석이 없는 칸)을 채우는 변경은 모아 마지막에 넣는다(넣을 스킬을 다른 변경을 적용한 뒤 점수로 고름).
    var fills = new ArrayList<int[]>();
    // 같은 장비의 일반 재련·상급 재련 변경은 모아 한 번에 적용한다(refineTo). 칸이 둘로 나뉘어 있어도 부위 stat은 하나다.
    var refines = new LinkedHashMap<Integer, Integer[]>();
    for (var changes : slots.values())
      for (var change : changes)
        if (change != null
            && (change.kind()
                    == com.loakraken.character.application.CombatPowerSimulationService.Kind
                        .EQUIPMENT_REFINE
                || change.kind()
                    == com.loakraken.character.application.CombatPowerSimulationService.Kind
                        .EQUIPMENT_ADVANCED_REFINE)) {
          if (change.index() == null) return null;
          var target = refines.computeIfAbsent(change.index(), index -> new Integer[2]);
          if (change.kind()
              == com.loakraken.character.application.CombatPowerSimulationService.Kind
                  .EQUIPMENT_REFINE) {
            if (change.refine() == null) return null;
            target[0] = change.refine();
          } else {
            if (change.level() == null) return null;
            target[1] = change.level();
          }
        }
    for (var entry : refines.entrySet())
      if (!refineTo(copy, loadout, entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
        return null;
    for (var entry : slots.entrySet()) {
      var edit = edits == null ? null : edits.get(entry.getKey());
      var stone = new LinkedHashMap<String, Integer>();
      for (var change : entry.getValue()) {
        if (change == null || change.kind() == null) return null;
        boolean applied =
            switch (change.kind()) {
              case GEM_LEVEL -> {
                if (change.slot() != null
                    && change.level() != null
                    && emptyGemSlot(loadout, change.slot())) {
                  fills.add(new int[] {change.slot(), change.level()});
                  yield true;
                }
                yield gem(copy, loadout, change.slot(), change.level());
              }
              case ENGRAVING_LEVEL -> engraving(copy, change.name(), change.level());
              case EQUIPMENT_QUALITY -> quality(copy, change.quality());
              // 위에서 장비마다 함께 적용했다.
              case EQUIPMENT_REFINE, EQUIPMENT_ADVANCED_REFINE -> true;
              case ARM_GUARD -> armGuard(copy, loadout, change.level(), change.grade());
              case STONE_ENGRAVING -> {
                if (change.name() == null || change.level() == null) yield false;
                stone.put(change.name(), change.level());
                yield true;
              }
              case POLISH -> edit instanceof Polish;
              case ARK_PASSIVE_POINT ->
                  com.loakraken.character.application.CombatPowerSimulationService.karmaChange(
                          change)
                      && karma(copy, change.karmaLevel());
              default -> false;
            };
        if (!applied) return null;
      }
      if (!stone.isEmpty() && !stone(copy, stone)) return null;
      if (edit != null) {
        boolean applied =
            switch (edit) {
              case Karma karma -> karma(copy, karma.level());
              case Stone levels -> stone(copy, levels.levels());
              case Polish polish -> polish(copy, polish.slot(), polish.option());
              // 아바타 줄은 추천 순서·목표 경로에 없다(목록에만). 들어와도 적용하지 않는다.
              case Avatar avatar -> false;
            };
        if (!applied) return null;
      }
    }
    var chosen = new ArrayList<Fill>();
    if (!fillGems(copy, fills, chosen, context.support(), fillMemo)) return null;
    double score = score(copy, context.support());
    return usable(score) ? new Scored(score, List.copyOf(chosen)) : null;
  }

  /** 보석 정보를 받았고 그 칸에 보석이 없다. */
  static boolean emptyGemSlot(CharacterLoadout loadout, int slot) {
    if (!com.loakraken.character.domain.CombatPowerGemModel.observed(loadout.gems())) return false;
    for (var gem : loadout.gems().items())
      if (gem != null && gem.slot() != null && gem.slot() == slot) return false;
    return true;
  }

  /**
   * 후보 사본의 Δ점수. written은 사본을 만든 경로(writes)다. 딜러이고 문맥에 바탕 팔찌 값이 있으면 후보가 바꾸지 않은 곳만 읽는 팔찌 값과 요소를 다시
   * 쓴다(문맥에 바탕 요소가 없으면 요소는 모두 새로 잰다). 모르는 경로가 있거나 경로가 없으면 KrakenScoreBracelet·KrakenScoreEngine이 모두
   * 새로 잰다. 점수 값은 예전과 비트까지 같다.
   */
  private Double rescore(Context context, ObjectNode copy, boolean applied, String[][] written) {
    if (!applied) return null;
    double after;
    if (context.support() || context.bracelet() == null) after = score(copy, context.support());
    else {
      var sections = sections(written);
      var bracelet = braceletParts(copy, context.bracelet(), sections);
      var factors =
          bracelet == null
              ? null
              : context.factors() == null
                  ? factors(copy, null, null)
                  : factors(copy, context.factors(), sections);
      after =
          factors == null ? score(copy, false) : KrakenScoreEngine.dealerScore(factors, bracelet);
    }
    return usable(after) ? after - context.before() : null;
  }

  private double score(JsonNode input, boolean support) {
    try {
      return support
          ? KrakenScoreSupport.score(input, tables)
          : KrakenScoreEngine.dealerScore(input, tables);
    } catch (RuntimeException exception) {
      return Double.NaN;
    }
  }

  private static boolean usable(double value) {
    return Double.isFinite(value) && value > 0;
  }

  /** 점수·Δ 표시: 비교 기준 B 원본의 ▲Δ toFixed(2)와 같이 배정밀도 정확값에서 반올림(1.005 → 1.00, 이진값이 1.00499…). */
  static BigDecimal round2(double value) {
    return new BigDecimal(value).setScale(2, RoundingMode.HALF_UP);
  }

  /**
   * 효율 표시: 비교 기준 B 원본의 효율은 Intl.NumberFormat(소수 둘째 자리)이라 가장 짧은 십진 표기에서 반올림한다(1.005 → 1.01). Δ
   * 표시(toFixed)와 규칙이 다르다.
   */
  static BigDecimal roundEfficiency(double value) {
    return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
  }

  /**
   * 보석 칸 slot을 level로. 입력 행은 {level, type, skill, attackBonus, valid}이고 슬롯이 없어 스킬·종류(딜·쿨)·지금 레벨로
   * 찾는다. 새 레벨의 기본 공격력 %는 출처가 확인된 표(GemBaseAttack, 4티어 6~10레벨), 순서는 입력 매퍼와 같게(딜 → 쿨, 레벨 높은 순, 같은 레벨은
   * 원래 행 순서), gem.attackBonus는 그 순서대로 다시 더한다(끝자리). 빈 칸은 붙는 스킬이 없어 계산하지 않는다.
   */
  static boolean gem(ObjectNode input, CharacterLoadout loadout, Integer slot, Integer level) {
    if (slot == null || level == null || loadout.gems() == null) return false;
    var current =
        loadout.gems().items().stream()
            .filter(item -> item != null && slot.equals(item.slot()))
            .findFirst()
            .orElse(null);
    if (current == null || current.level() == null) return false;
    String skill = null;
    String type = null;
    if (loadout.gems().effects() != null)
      for (var effect : loadout.gems().effects().skills())
        if (effect != null && slot.equals(effect.gemSlot())) {
          skill = effect.name();
          type =
              String.join(" ", effect.description()).contains("재사용 대기시간") ? "cooldown" : "damage";
          break;
        }
    if (skill == null) return false;
    var bonus =
        GemBaseAttack.of(
            new CharacterLoadout.Gem(
                current.slot(),
                current.name(),
                current.icon(),
                level,
                current.grade(),
                current.extraLines(),
                current.titleLine(),
                current.itemLevel(),
                current.tier(),
                current.tradeLines()),
            List.of());
    if (bonus == null) return false;
    var rows = input.path("gem").path("gems");
    if (!rows.isArray()) return false;
    ObjectNode target = null;
    for (var row : rows)
      if (skill.equals(row.path("skill").asString(null))
          && type.equals(row.path("type").asString(null))
          && row.path("level").asInt(-1) == current.level()) {
        if (target != null) return false; // 같은 행이 둘이면 어느 칸인지 모른다
        target = (ObjectNode) row;
      }
    if (target == null) return false;
    target.put("level", level);
    target.put("attackBonus", bonus.pct().doubleValue());
    resortGems(input, rows);
    return true;
  }

  /** 보석 행을 입력 매퍼 순서(딜 → 쿨, 레벨 높은 순, 같은 레벨은 원래 행 순서)로 다시 놓고 gem.attackBonus를 그 순서대로 다시 더한다. */
  private static void resortGems(ObjectNode input, JsonNode rows) {
    var ordered = new ArrayList<JsonNode>();
    rows.forEach(ordered::add);
    // List.sort는 안정 정렬이라 같은 종류·레벨은 원래 행 순서가 남는다.
    ordered.sort(
        (a, b) -> {
          int byType =
              Integer.compare(
                  "cooldown".equals(a.path("type").asString(null)) ? 1 : 0,
                  "cooldown".equals(b.path("type").asString(null)) ? 1 : 0);
          if (byType != 0) return byType;
          return Integer.compare(b.path("level").asInt(), a.path("level").asInt());
        });
    var sorted = F.arrayNode();
    double total = 0;
    for (var row : ordered) {
      sorted.add(row);
      total += row.path("attackBonus").asDouble(0);
    }
    var gem = (ObjectNode) input.path("gem");
    gem.set("gems", sorted);
    gem.put("attackBonus", total);
  }

  /** 빈 칸을 채울 때 점수가 가정하는 스킬(칸 → 스킬, 딜 지분 스킬이 남지 않으면 기본 공격력만이라 null). */
  public record Fill(int slot, int level, String skill) {}

  /** 점수와 빈 칸 채우기에 가정한 스킬. */
  public record Scored(double score, List<Fill> fills) {}

  /** 빈 칸에 넣는 가상 보석의 스킬 이름(딜 지분 스킬이 남지 않을 때, 기본 공격력만). 지분 계산은 '없음'·valid=false를 무시한다. */
  static final String NO_SKILL = "없음";

  /**
   * 빈 보석 칸 채우기(계산 검증 범위 기록 '크라켄 점수 빈 보석 칸 채우기 범위' 12-01, PM 총괄): 칸마다 4티어 겁화 level 보석 한 행을 넣는다. 스킬은
   * 그 직업의 공식 보석 스킬 옵션 가운데 아직 유효한 피해 보석이 없는 스킬을 하나씩 넣어 보고 점수가 가장 큰 것(같으면 공식 옵션 순서). 남는 지분 스킬이 없으면 기본
   * 공격력만('없음', valid=false). 레벨이 높은 칸부터 고른다. 딜 지분 프리셋이 없으면(보석·표 맞음이 없는 '데이터 없음') 고를 근거가 없어 false.
   */
  boolean fillGems(ObjectNode input, List<int[]> fills, List<Fill> chosen, boolean support) {
    return fillGems(input, fills, chosen, support, null);
  }

  /**
   * fillGems와 같고, memo가 있으면 같은 프리셋·같은 채우기 수의 고른 스킬 차례를 다시 쓴다(한 추천 순서 안에서, 레벨이 높은 칸부터 차례로). 보석 피해 몫은
   * 지분 × 보석 피해라 레벨이 높은 칸부터 남은 지분이 가장 큰 스킬을 고르는 차례는 칸·레벨과 다른 단계 변경(각인·재련 등)에 따라 바뀌지 않는다. 후보는 지분 스킬과
   * 넣으면 프리셋이 바뀔 수 있는 스킬만이고, 기본 공격력만 넣은 점수보다 커야 고른다(같으면 기본 공격력만, 계산 검증 12-01 P1·P2).
   */
  boolean fillGems(
      ObjectNode input,
      List<int[]> fills,
      List<Fill> chosen,
      boolean support,
      Map<String, List<Fill>> memo) {
    if (fills.isEmpty()) return true;
    if (!input.path("gem").isObject()) return false;
    if (support) return fillSupportGems(input, fills, chosen);
    var preset = KrakenScoreEngine.preset(input, tables);
    if (preset.fallback() && preset.value().isEmpty()) return false;
    var ordered = new ArrayList<>(fills);
    ordered.sort(
        (a, b) -> a[1] != b[1] ? Integer.compare(b[1], a[1]) : Integer.compare(a[0], b[0]));
    String key = null;
    if (memo != null) {
      key = preset.tag() + '|' + preset.value() + '|' + ordered.size();
      var known = memo.get(key);
      if (known != null) {
        for (int i = 0; i < ordered.size(); i++) {
          var fill = ordered.get(i);
          var skill = known.get(i).skill();
          var pct = fillPct(fill[1]);
          if (pct == null) return false;
          addGemRow(input, skill == null ? NO_SKILL : skill, fill[1], pct, skill != null);
          chosen.add(new Fill(fill[0], fill[1], skill));
        }
        return true;
      }
    }
    var className = input.path("profile").path("class").asString("");
    var options = gemSkills == null ? List.<String>of() : gemSkills.apply(className);
    var flips = presetGemSkills();
    var picked = new ArrayList<Fill>();
    for (var fill : ordered) {
      var pct = fillPct(fill[1]);
      if (pct == null) return false;
      // 기준: 기본 공격력만('없음', 지분 없음). 스킬은 이보다 점수가 커야 고른다.
      var base = (ObjectNode) input.deepCopy();
      addGemRow(base, NO_SKILL, fill[1], pct, false);
      double baseScore = score(base, support);
      double bestScore = usable(baseScore) ? baseScore : Double.NEGATIVE_INFINITY;
      String best = null;
      // 지분 없는 스킬은 기본 공격력만과 같은 점수라 재지 않는다. 다만 프리셋이 '데이터 없음'(가진 피해 보석 몫을 똑같이 나눔)이면 넣은
      // 스킬도 몫을 받으므로 그런 스킬 하나만 재 본다(어느 스킬이든 몫이 같음).
      boolean plainTried = false;
      for (var skill : options) {
        if (heldDamageSkill(input, skill)) continue;
        if (!preset.value().containsKey(skill) && !flips.contains(skill)) {
          if (!preset.fallback() || plainTried) continue;
          plainTried = true;
        }
        var trial = (ObjectNode) input.deepCopy();
        addGemRow(trial, skill, fill[1], pct, true);
        double value = score(trial, support);
        if (usable(value) && value > bestScore) {
          bestScore = value;
          best = skill;
        }
      }
      addGemRow(input, best == null ? NO_SKILL : best, fill[1], pct, best != null);
      picked.add(new Fill(fill[0], fill[1], best));
    }
    chosen.addAll(picked);
    if (key != null) memo.put(key, List.copyOf(picked));
    return true;
  }

  /**
   * 서포터 빈 보석 칸 채우기(계산 검증 12-01 W-SO P1, PM 총괄 (a)): 서포터 점수식에는 딜 지분 프리셋이 없고, 피해 보석은 이름이 정해진 스킬(공증
   * A·B, 아피강 묶음)의 레벨만 읽는다. 그래서 후보는 그 직업의 공식 보석 스킬 옵션 가운데 서포터 점수식이 읽는 스킬이고, 딜러처럼 하나씩 넣어 엔진 점수가 가장 큰
   * 것을 고른다(기본 공격력만보다 커야, 같으면 공식 옵션 순서). 레벨이 높은 칸부터. 점수식의 값이 다른 단계(쿨 보석·신속 등 가동률)에 따라 바뀌므로 고른 차례를 다시
   * 쓰지 않는다(후보가 직업마다 두셋이라 계산 시간이 작다).
   */
  private boolean fillSupportGems(ObjectNode input, List<int[]> fills, List<Fill> chosen) {
    var ordered = new ArrayList<>(fills);
    ordered.sort(
        (a, b) -> a[1] != b[1] ? Integer.compare(b[1], a[1]) : Integer.compare(a[0], b[0]));
    var className = input.path("profile").path("class").asString("");
    var options = gemSkills == null ? List.<String>of() : gemSkills.apply(className);
    var picked = new ArrayList<Fill>();
    for (var fill : ordered) {
      var pct = fillPct(fill[1]);
      if (pct == null) return false;
      var base = (ObjectNode) input.deepCopy();
      addGemRow(base, NO_SKILL, fill[1], pct, false);
      double baseScore = score(base, true);
      double bestScore = usable(baseScore) ? baseScore : Double.NEGATIVE_INFINITY;
      String best = null;
      for (var skill : options) {
        if (!KrakenScoreSupport.DAMAGE_GEM_SKILLS.contains(skill)) continue;
        if (heldDamageSkill(input, skill)) continue;
        var trial = (ObjectNode) input.deepCopy();
        addGemRow(trial, skill, fill[1], pct, true);
        double value = score(trial, true);
        if (usable(value) && value > bestScore) {
          bestScore = value;
          best = skill;
        }
      }
      addGemRow(input, best == null ? NO_SKILL : best, fill[1], pct, best != null);
      picked.add(new Fill(fill[0], fill[1], best));
    }
    chosen.addAll(picked);
    return true;
  }

  /** 딜 지분 표(WR)의 보석 조건에 나오는 스킬: 그 스킬 보석을 넣으면 다른 프리셋이 맞을 수 있다. */
  private Set<String> presetGemSkills() {
    var known = presetGemSkills;
    if (known != null) return known;
    var names = new java.util.HashSet<String>();
    for (var preset : tables.tables().path("WR"))
      for (var want : preset.path("gems"))
        for (var entry : want.properties()) names.add(entry.getKey());
    known = Set.copyOf(names);
    presetGemSkills = known;
    return known;
  }

  private volatile Set<String> presetGemSkills;

  /** 이미 유효한 피해 보석이 있는 스킬(한 스킬에는 피해 보석 하나만 지분에 든다). */
  private static boolean heldDamageSkill(ObjectNode input, String skill) {
    for (var row : input.path("gem").path("gems"))
      if (skill.equals(row.path("skill").asString(null))
          && "damage".equals(row.path("type").asString(null))
          && row.path("valid").asBoolean(false)) return true;
    return false;
  }

  /** 4티어 겁화 level 보석의 기본 공격력 %(공식 확인 표). 표 밖이면 null. */
  private static Double fillPct(int level) {
    var value =
        GemBaseAttack.of(
            new CharacterLoadout.Gem(null, level + "레벨 겁화의 보석", null, level, "고대"), List.of());
    return value == null ? null : value.pct().doubleValue();
  }

  private static void addGemRow(
      ObjectNode input, String skill, int level, double pct, boolean valid) {
    var rows = input.path("gem").path("gems");
    var row = F.objectNode();
    row.put("level", level);
    row.put("type", "damage");
    row.put("skill", skill);
    row.put("attackBonus", pct);
    row.put("valid", valid);
    if (rows.isArray()) ((ArrayNode) rows).add(row);
    else {
      var created = F.arrayNode();
      created.add(row);
      ((ObjectNode) input.path("gem")).set("gems", created);
    }
    resortGems(input, input.path("gem").path("gems"));
  }

  /** 직업 → 공식 보석 스킬 옵션 가운데 겁화로 찾을 수 있는 스킬 이름(옵션 순서). 손으로 만든 시험 객체에는 없다(빈 칸 채우기에 스킬을 고르지 않음). */
  private java.util.function.Function<String, List<String>> gemSkills;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void gemSkillFilter(com.loakraken.market.application.GemSkillFilterService service) {
    this.gemSkills = className -> service.skillNames(className, "겁화");
  }

  /** 시험용: 직업 → 스킬 이름. */
  void gemSkills(java.util.function.Function<String, List<String>> gemSkills) {
    this.gemSkills = gemSkills;
  }

  /** 각인 name의 레벨을 level로(등급·스톤 그대로). */
  static boolean engraving(ObjectNode input, String name, Integer level) {
    if (name == null || level == null) return false;
    var rows = input.path("engraving");
    if (!rows.isArray()) return false;
    for (var row : (ArrayNode) rows)
      if (name.equals(row.path("name").asString(null))) {
        ((ObjectNode) row).put("level", level);
        return true;
      }
    return false;
  }

  /** 무기 품질. */
  static boolean quality(ObjectNode input, Integer quality) {
    var weapon = input.path("armory").path("equipment").path("weapon");
    if (quality == null || !weapon.isObject()) return false;
    ((ObjectNode) weapon).put("quality", quality);
    return true;
  }

  /**
   * 일반 재련 +1: 그 부위 stat(방어구 주스탯·무기 무기 공격력)에 단계표 Δ를 더한다. 엔진의 주스탯은 부위 stat 합이라 그 부위만 바꾸면 반영된다. 단계표가
   * 없는 칸(상급 재련이 있는 전율 등)은 계산하지 않는다.
   */
  boolean refine(ObjectNode input, CharacterLoadout loadout, Integer index, Integer target) {
    if (target == null) return false;
    return refineTo(input, loadout, index, target, null);
  }

  /**
   * 일반 재련·상급 재련을 함께 목표 단계로(null이면 지금 단계 그대로): 그 부위 stat에 단계표 (지금 재련, 지금 상급) → (목표 재련, 목표 상급) Δ를 한
   * 번에 더한다. 업화 단계표는 5 × 재련 + 상급 지수의 값이라 두 변경을 따로 더하면 맞지 않는다(코드 리뷰 #1029 P2: 추천 순서 KRAKEN이 상급 재련을
   * 고르게). 단계표가 없는 칸이면 계산하지 않는다.
   */
  boolean refineTo(
      ObjectNode input,
      CharacterLoadout loadout,
      Integer index,
      Integer targetRefine,
      Integer targetAdvanced) {
    if (index == null || index < 0 || index >= loadout.equipment().size()) return false;
    var item = loadout.equipment().get(index);
    if (item == null || item.detail() == null || item.detail().refineLevel() == null) return false;
    var key = item.type() == null ? null : PARTS.get(item.type());
    var grade = SpecUpService.refineGrade(item.name());
    if (key == null || grade == null) return false;
    var family =
        grade == com.loakraken.refining.domain.RefiningRules.Grade.JEONYUL
            ? CombatPowerRefineModel.Family.JEONYUL
            : CombatPowerRefineModel.Family.UPGRADE;
    int advanced =
        item.detail().advancedRefineLevel() == null ? 0 : item.detail().advancedRefineLevel();
    var from =
        CombatPowerRefineModel.stat(
            refine, item.type(), family, item.detail().refineLevel(), advanced);
    var to =
        CombatPowerRefineModel.stat(
            refine,
            item.type(),
            family,
            targetRefine == null ? item.detail().refineLevel() : targetRefine,
            targetAdvanced == null ? advanced : targetAdvanced);
    var part = input.path("armory").path("equipment").path(key);
    if (from == null || to == null || !part.path("stat").isNumber()) return false;
    ((ObjectNode) part).put("stat", part.path("stat").asDouble() + to.subtract(from).doubleValue());
    return true;
  }

  /**
   * 팔 보호구(완갑) 재련: 단계표(armGuardTable)의 주스탯·무기 공격력·기본 공격력 +N을 목표 단계 값으로, 기본 공격력 %를 grade의 등급 효과로. 지금
   * 단계와 목표 단계가 모두 확인된 칸이고 입력 값이 지금 단계·지금 등급과 같을 때만 바꾼다.
   */
  boolean armGuard(ObjectNode input, CharacterLoadout loadout, Integer level, String grade) {
    if (level == null || grade == null) return false;
    var item = armGuardItem(loadout);
    if (item == null || item.detail() == null || item.detail().refineLevel() == null) return false;
    var from = refine.armGuardTable().get(item.detail().refineLevel());
    var to = refine.armGuardTable().get(level);
    var fromPct = refine.armGuardGradePct().get(item.grade());
    var toPct = refine.armGuardGradePct().get(grade);
    var part = input.path("armory").path("equipment").path("vambrace");
    if (from == null
        || to == null
        || !from.confirmed()
        || !to.confirmed()
        || fromPct == null
        || toPct == null
        || !part.isObject()) return false;
    if (part.path("stat").asLong(-1) != from.mainStat()
        || part.path("weaponAtkFlat").asLong(-1) != from.weaponAttack()
        || part.path("baseAtkFlat").asLong(-1) != from.baseAttack()
        || part.path("baseAtkPercent").asDouble(-1) != fromPct.doubleValue() * 100) return false;
    var vambrace = (ObjectNode) part;
    vambrace.put("stat", to.mainStat());
    vambrace.put("weaponAtkFlat", to.weaponAttack());
    vambrace.put("baseAtkFlat", to.baseAttack());
    vambrace.put("baseAtkPercent", toPct.doubleValue() * 100);
    return true;
  }

  /** 팔 보호구 등급 순서. */
  static final List<String> ARM_GUARD_GRADES = List.of("영웅", "전설", "유물", "고대");

  /**
   * 목표 단계의 팔 보호구 등급: 지금 등급의 최대 단계(armGuardGradeRange 끝)를 넘으면 다음 등급(승급), 목표가 그 등급의 끝도 넘으면 그다음 등급까지
   * 이어서 올린다(여러 단계 줄, 예: 유물 +15 → +21은 고대). 모르는 등급이거나 마지막 등급을 넘으면 null.
   */
  String armGuardGrade(String current, int target) {
    int at = ARM_GUARD_GRADES.indexOf(current);
    if (at < 0) return null;
    for (; at < ARM_GUARD_GRADES.size(); at++) {
      var range = refine.armGuardGradeRange().get(ARM_GUARD_GRADES.get(at));
      if (range == null || range.size() < 2) return null;
      if (target <= range.get(1)) return ARM_GUARD_GRADES.get(at);
    }
    return null;
  }

  static CharacterLoadout.Equipment armGuardItem(CharacterLoadout loadout) {
    return loadout.equipment().stream()
        .filter(equipment -> equipment != null && "완갑".equals(equipment.type()))
        .findFirst()
        .orElse(null);
  }

  /** 깨달음 카르마 레벨(엔진은 레벨 × 0.1%를 무기 공격력 %에 더한다). */
  static boolean karma(ObjectNode input, int level) {
    var enlightenment = input.path("arkPassive").path("enlightenment");
    if (!enlightenment.isObject() || !enlightenment.path("karmalevel").isNumber()) return false;
    ((ObjectNode) enlightenment).put("karmalevel", level);
    return true;
  }

  /** 스톤 [레벨 보너스]: 증가 각인 두 개의 세공 레벨 합이 5 이상이면 기본 공격력 1.5%(공식 가이드, 전투력 장비 모델과 같은 규칙). */
  static final double STONE_BONUS = 1.5;

  static final int STONE_BONUS_SUM = 5;

  private static final Pattern STONE_LINE = Pattern.compile("(.+) Lv\\.(\\d+)");

  /**
   * 스톤 증가 각인 두 개의 세공 레벨을 levels로: 각인 행의 stone, 스톤 줄('이름 Lv.N'), 레벨 보너스(합 5 이상 1.5%). 지금 값이 서로 맞을 때만
   * 바꾼다(각인 행의 stone = 스톤 줄 레벨, 지금 보너스 = 규칙 값).
   */
  static boolean stone(ObjectNode input, Map<String, Integer> levels) {
    var current = stoneLevels(input);
    if (current == null || levels == null || !current.keySet().equals(levels.keySet()))
      return false;
    var stone = (ObjectNode) input.path("armory").path("abilityStone");
    int sum = current.values().stream().mapToInt(Integer::intValue).sum();
    if (stone.path("attackbonus").asDouble(0) != (sum >= STONE_BONUS_SUM ? STONE_BONUS : 0))
      return false;
    var targets = new LinkedHashMap<String, ObjectNode>();
    for (var row : input.path("engraving")) {
      var name = row.path("name").asString(null);
      if (!levels.containsKey(name)) continue;
      if (row.path("stone").asInt(0) != current.get(name)) return false;
      targets.put(name, (ObjectNode) row);
    }
    if (targets.size() != levels.size()) return false;
    targets.forEach((name, row) -> row.put("stone", levels.get(name)));
    var option = (ArrayNode) stone.path("option");
    for (int i = 0; i < option.size(); i++) {
      var m = STONE_LINE.matcher(option.get(i).asString(""));
      if (m.matches() && levels.containsKey(m.group(1)))
        option.set(i, F.stringNode(m.group(1) + " Lv." + levels.get(m.group(1))));
    }
    int next = levels.values().stream().mapToInt(Integer::intValue).sum();
    stone.put("attackbonus", next >= STONE_BONUS_SUM ? STONE_BONUS : 0);
    return true;
  }

  /** 스톤 줄의 앞 두 줄(증가 각인) 이름 → 세공 레벨, 스톤 줄 순서. 두 줄로 읽히지 않으면 null. */
  static Map<String, Integer> stoneLevels(JsonNode input) {
    var option = input.path("armory").path("abilityStone").path("option");
    if (!option.isArray() || option.size() < 2) return null;
    var levels = new LinkedHashMap<String, Integer>();
    for (int i = 0; i < 2; i++) {
      var m = STONE_LINE.matcher(option.get(i).asString(""));
      if (!m.matches()) return null;
      levels.put(m.group(1), Integer.parseInt(m.group(2)));
    }
    return levels.size() == 2 ? levels : null;
  }

  /** 장신구 한 부위의 연마 줄을 option으로(줄 글자는 툴팁과 같은 '이름 +값' 꼴). */
  static boolean polish(ObjectNode input, String slot, List<String> option) {
    if (slot == null || option == null) return false;
    var item = input.path("armory").path("accessory").path(slot);
    if (!item.isObject() || !item.path("option").isArray()) return false;
    var lines = F.arrayNode();
    option.forEach(lines::add);
    ((ObjectNode) item).set("option", lines);
    return true;
  }
}
