package com.loakraken.character.domain;

/**
 * 전투력 시뮬레이터의 미지원 이유를 화면용 코드와 고정 문장으로 맞춘다(#315 P2, #332). 시뮬레이터·전투력 기여·스펙업 가이드가 같은 reasonCode·문장을
 * 쓴다(PM-프론트 요청). 같은 코드는 늘 같은 문장이고, 원래 문장(슬롯 번호·툴팁 원문)은 따로 준다.
 */
public final class CombatPowerReasons {
  private CombatPowerReasons() {}

  public record Reason(String code, String text) {}

  public static final Reason MODEL_UNCONFIRMED =
      new Reason("MODEL_UNCONFIRMED", "이 항목의 전투력 계산식을 아직 확인하고 있어 계산하지 않았어요.");

  /** 크라켄 점수로만 비교하는 종류(장신구 연마·어빌리티 스톤·깨달음 카르마): 전투력 Δ를 내지 않는 것이 정상이다(오류 아님). */
  public static final Reason SCORE_ONLY =
      new Reason("SCORE_ONLY", "이 종류는 전투력을 계산하지 않고 크라켄 점수로 비교해요.");

  /**
   * 스펙업 목록의 아크 패시브 포인트 줄(PM 총괄 12-08 (b)): 포인트의 전투력은 시뮬레이터가 계산하지만(M13 이후 확인된 식), 포인트를 얻는 공식 비용이 없어
   * 목록에는 Δ·효율을 넣지 않는다. 모든 트리가 최대면 줄 자체를 빼므로 최대보다 낮은 캐릭터에게만 나온다.
   */
  public static final Reason NO_COST_SOURCE =
      new Reason(
          "NO_COST_SOURCE",
          "포인트를 얻는 비용을 공식 자료에서 찾을 수 없어 목록에는 전투력과 효율을 넣지 않았어요. 전투력 변화는 시뮬레이터에서 볼 수 있어요.");

  public static final Reason SUPPORTER_MODEL_PENDING =
      new Reason("SUPPORTER_MODEL_PENDING", "서포터 전투력 계산식은 아직 적용하지 않았어요.");
  public static final Reason ROLE_UNKNOWN =
      new Reason("ROLE_UNKNOWN", "딜러·서포터를 판정하지 못해 계산하지 않았어요.");
  public static final Reason NO_OFFICIAL_COMBAT_POWER =
      new Reason("NO_OFFICIAL_COMBAT_POWER", "공식 전투력이 없어 계산하지 않았어요.");
  public static final Reason GEM_TIER_UNCONFIRMED =
      new Reason("GEM_TIER_UNCONFIRMED", "이 티어 보석의 계수를 아직 확인하지 않아 계산하지 않았어요.");
  public static final Reason GEM_LEVEL_UNCONFIRMED =
      new Reason("GEM_LEVEL_UNCONFIRMED", "이 레벨 보석의 기본 공격력 수치를 아직 확인하지 않아 계산하지 않았어요.");
  public static final Reason GEM_BASE_ATTACK_MISMATCH =
      new Reason("GEM_BASE_ATTACK_MISMATCH", "보석의 기본 공격력 표기가 계수표와 달라 계산하지 않았어요.");
  public static final Reason BASE_ATTACK_SOURCE_UNKNOWN =
      new Reason("BASE_ATTACK_SOURCE_UNKNOWN", "확인하지 않은 기본 공격력 % 효과가 있어 보석 변화는 계산하지 않았어요.");
  public static final Reason STONE_BONUS_UNCONFIRMED =
      new Reason("STONE_BONUS_UNCONFIRMED", "스톤 레벨 보너스가 아직 확인하지 않은 구간으로 바뀌어 계산하지 않았어요.");
  public static final Reason WEAPON_ADD_DAMAGE_UNREADABLE =
      new Reason("WEAPON_ADD_DAMAGE_UNREADABLE", "무기 추가 피해(공식 툴팁)를 읽지 못해 계산하지 않았어요.");
  public static final Reason QUALITY_VALUE_UNCONFIRMED =
      new Reason("QUALITY_VALUE_UNCONFIRMED", "이 품질의 무기 추가 피해 수치를 아직 확인하지 않아 계산하지 않았어요.");
  public static final Reason ENGRAVING_MISSING =
      new Reason("ENGRAVING_MISSING", "각인 정보가 없어 계산하지 않았어요.");
  public static final Reason ENGRAVING_MISMATCH =
      new Reason("ENGRAVING_MISMATCH", "공식 각인 설명값이 계수표와 달라 계산하지 않았어요.");
  public static final Reason ENGRAVING_LEVEL_UNCONFIRMED =
      new Reason("ENGRAVING_LEVEL_UNCONFIRMED", "이 레벨 조합의 각인 수치를 아직 확인하지 않아 계산하지 않았어요.");

  /**
   * 방어구 재련·상급 재련·완갑 전투력 문 밖(spec-up.armor-cp-gate.enabled가 켜져 있고 공식 전투력이 장비로 지은 전투력에서 0.10%보다 벗어남).
   * 스위치가 꺼져 있으면 나오지 않는다.
   */
  public static final Reason ARMOR_CP_RESIDUAL_HIGH =
      new Reason(
          "ARMOR_CP_RESIDUAL_HIGH",
          "장비로 계산한 전투력이 공식 전투력과 맞지 않아 방어구 재련 · 상급 재련 · 완갑 전투력은 계산하지 않았어요.");

  /**
   * 아크 그리드 젬 교체 뒤 그 코어의 활성 젬 필요 의지력 합이 공급 의지력을 넘는다(M49 G1). 어느 젬이 꺼질지 공식 문구가 없어 계산하지 않고, 순위에도 넣지
   * 않는다.
   */
  public static final Reason ARK_GRID_WILL_SHORT =
      new Reason("ARK_GRID_WILL_SHORT", "젬을 바꾸면 그 코어의 의지력이 모자라 어느 젬이 꺼질지 알 수 없어 계산하지 않았어요.");

  /**
   * 2부 대비 원본 형태 검사(계약 2026-11-28): 공식 장비 정보가 오늘 알려진 모양이 아니고 막기 스위치가 켜져 있거나, 그 화면의 끄기 스위치가 켜져 있다.
   * 숫자를 하나도 내지 않는다. 스위치가 모두 꺼져 있으면 나오지 않는다.
   */
  public static final Reason GAME_UPDATE_UNSUPPORTED =
      new Reason("GAME_UPDATE_UNSUPPORTED", "게임 업데이트로 바뀐 캐릭터 정보라 아직 계산하지 않아요");

  /**
   * 캐릭터 자신의 공식 정보(툴팁 숫자·줄)를 읽지 못해 계산하지 않음(QA v0.3.17 P2-2, PM 총괄 11-30 (A)): 완갑 기본 공격력 +N, 아바타 %,
   * 주스탯·무기 공격력·기본 공격력·카르마·아크 패시브·아크 그리드·팔찌 줄 등. 계산식이 확인 중(MODEL_UNCONFIRMED)인 것과 다르다. 원래 문장은 basis에
   * 그대로 준다. 무기 추가 피해는 기존 코드(WEAPON_ADD_DAMAGE_UNREADABLE) 그대로.
   */
  public static final Reason CHARACTER_DATA_UNREADABLE =
      new Reason("CHARACTER_DATA_UNREADABLE", "캐릭터 정보를 읽지 못해 계산하지 않았어요.");

  /** 시뮬레이터 이유 문장 → 코드. 모르는 문장은 MODEL_UNCONFIRMED로 둔다(계산하지 않았다는 뜻은 같음). */
  public static Reason classify(String simulatorReason) {
    if (simulatorReason == null) return MODEL_UNCONFIRMED;
    if (simulatorReason.equals(GAME_UPDATE_UNSUPPORTED.text())) return GAME_UPDATE_UNSUPPORTED;
    if (simulatorReason.equals(ARMOR_CP_RESIDUAL_HIGH.text())) return ARMOR_CP_RESIDUAL_HIGH;
    if (simulatorReason.equals(ARK_GRID_WILL_SHORT.text())) return ARK_GRID_WILL_SHORT;
    if (simulatorReason.contains("서포터 전투력 계산식")) return SUPPORTER_MODEL_PENDING;
    if (simulatorReason.contains("딜러·서포터를 판정하지 못해")) return ROLE_UNKNOWN;
    if (simulatorReason.contains("공식 전투력이 없어")) return NO_OFFICIAL_COMBAT_POWER;
    if (simulatorReason.contains("티어 보석 계수")) return GEM_TIER_UNCONFIRMED;
    if (simulatorReason.contains("보석의 기본 공격력 수치")) return GEM_LEVEL_UNCONFIRMED;
    if (simulatorReason.contains("기본 공격력 표기")) return GEM_BASE_ATTACK_MISMATCH;
    if (simulatorReason.contains("기본 공격력 % 효과")) return BASE_ATTACK_SOURCE_UNKNOWN;
    if (simulatorReason.contains("레벨 보너스")) return STONE_BONUS_UNCONFIRMED;
    if (simulatorReason.contains("무기 추가 피해(공식 툴팁)를 읽지")) return WEAPON_ADD_DAMAGE_UNREADABLE;
    if (simulatorReason.contains("무기 추가 피해 수치")) return QUALITY_VALUE_UNCONFIRMED;
    if (simulatorReason.contains("각인 정보가 없어")) return ENGRAVING_MISSING;
    if (simulatorReason.contains("각인 설명값이 계수표와 달라")) return ENGRAVING_MISMATCH;
    if (simulatorReason.contains("레벨 조합의 각인 수치")) return ENGRAVING_LEVEL_UNCONFIRMED;
    // 위의 구체적인 코드에 들지 않은 '…을 읽지 못해 …'·'…을 읽지 못했습니다'는 모두 캐릭터 공식 정보를 읽지 못한 경우다.
    if (simulatorReason.contains("읽지 못")) return CHARACTER_DATA_UNREADABLE;
    return MODEL_UNCONFIRMED;
  }
}
