package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 치명타 가정 출처의 자기 상태 / 바깥 가정 표(CritEffectTable.OWN_STATE_LABELS, 계산 검증 12-01 (a))를 고정한다. 자기 상태면 스킬별
 * 기본(skills[].total ·damageBase)에 들고, 바깥 가정은 들지 않는다.
 *
 * <ul>
 *   <li>모든 표(노드 토글·직업 상태·직업 코어·팔찌·직업 버프·버서커 폭주·급소 노출 중복·요청 가정)가 만들 수 있는 치명타 축 가정 출처 이름을 모아, 아래 고정
 *       표와 쪽이 같아야 한다. 라벨을 고치거나 새 토글을 더하면 이 시험이 실패해 쪽을 정하게 한다.
 *   <li>예전 이름 규칙(' 가정(' 포함 또는 직업 버프 라벨, 분류 한정 노드 토글 제외)과도 모두 같다(값 변경 없음).
 * </ul>
 */
class CritOwnStateTableTest {
  /** 라벨(출처 이름에서 '(노드…)'를 뺀 것) → 자기 상태면 true, 바깥 가정이면 false. 분류 한정 노드 토글은 'CATEGORY'. */
  private static final Map<String, Object> PINNED = pinned();

  @Test
  void 모든_치명타_가정_출처는_고정_표의_쪽과_예전_이름_규칙이_같다() {
    var names = producibleSourceNames();
    assertThat(names).hasSizeGreaterThan(30);
    var unpinned = new ArrayList<String>();
    for (var entry : names.entrySet()) {
      var name = entry.getKey();
      var label = entry.getValue();
      boolean now = source(name).classState();
      assertThat(now).as(name).isEqualTo(legacy(name));
      if (!PINNED.containsKey(label)) {
        unpinned.add(label);
        continue;
      }
      var side = PINNED.get(label);
      assertThat(now).as(name).isEqualTo(side.equals(Boolean.TRUE));
    }
    assertThat(unpinned).as("고정 표에 없는 라벨(쪽을 정해 PINNED와 OWN_STATE_LABELS에 적는다)").isEmpty();
    // 고정 표의 자기 상태 라벨과 운영 표가 같다(한쪽만 고치지 않게).
    var own =
        PINNED.entrySet().stream()
            .filter(entry -> entry.getValue().equals(Boolean.TRUE))
            .map(Map.Entry::getKey)
            .collect(java.util.stream.Collectors.toSet());
    assertThat(CritEffectTable.OWN_STATE_LABELS).isEqualTo(own);
  }

  @Test
  void 관측_출처와_이름_없는_출처는_자기_상태가_아니다() {
    assertThat(
            new CritSpeedCalculation.Source(
                    CritSpeedCalculation.Kind.OBSERVED,
                    CritSpeedCalculation.Category.ARK_PASSIVE,
                    CritSpeedCalculation.Axis.CRIT,
                    "악마화 상태 가정(혼돈 강화 Lv.1)",
                    BigDecimal.TEN,
                    "")
                .classState())
        .isFalse();
    assertThat(source(null).classState()).isFalse();
    assertThat(source("").classState()).isFalse();
  }

  /** 출처 이름 → 라벨. 각 표가 실제로 출처 이름을 만드는 방식 그대로 만든다. */
  private static Map<String, String> producibleSourceNames() {
    var names = new LinkedHashMap<String, String>();
    for (var toggle : CritEffectTable.TOGGLES)
      if (toggle.axis() == CritSpeedCalculation.Axis.CRIT
          || toggle.axis() == CritSpeedCalculation.Axis.CRIT_DAMAGE)
        names.put(toggle.label() + "(" + toggle.node() + " Lv.2)", toggle.label());
    for (var rule : CritSpeedCalculation.CLASS_STATE_ASSUMPTIONS)
      names.put(rule.state() + " 가정(" + rule.node() + " Lv.1)", rule.state() + " 가정");
    for (var core : CritEffectTable.CLASS_CORES)
      if (core.label() != null)
        names.put(core.label() + "(질서의 해 코어 : " + core.core() + ")", core.label());
    for (var rule : CritEffectTable.BRACELET_TOGGLES)
      names.put(rule.label() + "(팔찌)", rule.label());
    for (var buff : CritEffectTable.CLASS_BUFFS) names.put(buff.label(), buff.label());
    names.put(CritSpeedCalculation.BERSERKER_FRENZY, "폭주 상태 가정");
    names.put(CritSpeedCalculation.WEAK_POINT_DUPLICATE, CritSpeedCalculation.WEAK_POINT_DUPLICATE);
    // 요청 가정(assumptionSources): 이름이 그대로 출처 이름이다.
    for (var request : List.of("백어택", "치명 펫", "치명타 시너지 2개", "서포터 치명타 버프", "트라이포드 치명타", "기타 치명타"))
      names.put(request, request.startsWith("치명타 시너지") ? "치명타 시너지 N개" : request);
    return names;
  }

  private static Map<String, Object> pinned() {
    var map = new LinkedHashMap<String, Object>();
    // 자기 상태(스킬별 기본에 넣음)
    for (var label :
        List.of(
            "악마화 상태 가정",
            "연가공법 16초 유지 가정",
            "우산 스킬 사용 후 8초 가정",
            "기상 스킬 사용 후 8초 가정",
            "마력 해방 상태 가정",
            "마력 해방 상태 가정(치명타 피해)",
            "샷건 스탠스 변경 후 9초 가정",
            "방어 태세 가정",
            "혼돈 상태 가정",
            "운명: 천둥의 가호 20초 가정",
            "팔찌 치명타 저항 감소 8초 가정",
            "팔찌 치명타 피해 저항 감소 8초 가정",
            "폭주 상태 가정",
            "용맹의 포효 버프 유지 가정",
            "번개의 속삭임 버프 유지 가정",
            "급소 노출 시너지(자신)",
            "나를 위한 연주 버프 상시 유지 가정",
            "빛의 성장 버프 상시 유지 가정",
            "청룡진 연가공법 유지 가정",
            "다크니스 엣지 최대 중첩 가정",
            "데런의 족쇄 버프 가정")) map.put(label, Boolean.TRUE);
    // 분류 한정 노드 토글(스킬별로는 그 분류 스킬의 노드 몫)
    for (var label :
        List.of(
            "해방 스킬 코어 3개 소모 가정",
            "해방 스킬 코어 3개 소모 가정(치명타 피해)",
            "고대의 힘(일반·고대의 정령 스킬)",
            "깨어난 잠재력(둔갑 스킬)")) map.put(label, "CATEGORY");
    // 바깥 가정(스킬별 값에 넣지 않음)
    for (var label :
        List.of(
            "포격 출력 강화(포격 스킬)",
            "선봉장의 함성(진격 태세 랜스 스킬)",
            CritSpeedCalculation.WEAK_POINT_DUPLICATE,
            "백어택",
            "치명 펫",
            "치명타 시너지 N개",
            "서포터 치명타 버프",
            "트라이포드 치명타",
            "기타 치명타")) map.put(label, Boolean.FALSE);
    return map;
  }

  private static CritSpeedCalculation.Source source(String name) {
    return new CritSpeedCalculation.Source(
        CritSpeedCalculation.Kind.ASSUMED,
        CritSpeedCalculation.Category.ASSUMPTION,
        CritSpeedCalculation.Axis.CRIT,
        name,
        BigDecimal.TEN,
        "");
  }

  /** 바꾸기 전 이름 규칙 그대로. */
  private static boolean legacy(String name) {
    return name != null
        && !CritEffectTable.categoryLimitedToggleSource(name)
        && (name.contains(" 가정(")
            || CritEffectTable.CLASS_BUFFS.stream().anyMatch(buff -> buff.label().equals(name)));
  }
}
