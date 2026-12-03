package com.loakraken.specup.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 게임 업데이트로 없어지는 시스템의 스펙업 단계 종류를 목록·추천 순서·목표 경로에서 빼는 스위치(spec-up.removed-kinds, 쉼표 목록, 기본 빈 값). 빈
 * 값이면 지금과 같다(캐시 키·응답 모두). 그날은 환경 값 한 줄로 끈다.
 *
 * <p>뺄 수 있는 종류는 아래 다섯뿐이다(공지 13608: 상급 재련·품질·연마·스톤·카르마). 깨달음 포인트(ARK_PASSIVE_POINT)와 그 밖의 종류는 이 스위치로
 * 빠지지 않는다. 목록에 없는 값은 무시하고 시작할 때 경고 로그 한 줄만 남긴다(시작을 막지 않음).
 */
record SpecUpRemovedKinds(Set<String> kinds, List<String> ignored) {
  /** 이 스위치로 뺄 수 있는 단계 종류. KARMA_LEVEL은 카르마 레벨 단계이고 깨달음 포인트(ARK_PASSIVE_POINT)는 아니다. */
  static final Set<String> REMOVABLE =
      Set.of(
          "EQUIPMENT_ADVANCED_REFINE",
          "EQUIPMENT_QUALITY",
          "POLISH",
          "ABILITY_STONE",
          "KARMA_LEVEL");

  static final SpecUpRemovedKinds NONE = new SpecUpRemovedKinds(Set.of(), List.of());

  /** 원문과 해석(같은 원문이면 다시 해석하지 않게). */
  record Parsed(String raw, SpecUpRemovedKinds kinds) {}

  SpecUpRemovedKinds {
    kinds = Set.copyOf(kinds);
    ignored = List.copyOf(ignored);
  }

  /** 쉼표 목록을 읽는다. 앞뒤 공백·빈 칸은 건너뛰고, 뺄 수 없는 값은 ignored로 모은다(대소문자 그대로 비교). */
  static SpecUpRemovedKinds parse(String raw) {
    if (raw == null || raw.isBlank()) return NONE;
    var kinds = new TreeSet<String>();
    var ignored = new ArrayList<String>();
    for (var part : raw.split(",")) {
      var value = part.strip();
      if (value.isEmpty()) continue;
      if (REMOVABLE.contains(value)) kinds.add(value);
      else if (!ignored.contains(value)) ignored.add(value);
    }
    return kinds.isEmpty() && ignored.isEmpty() ? NONE : new SpecUpRemovedKinds(kinds, ignored);
  }

  boolean removes(String kind) {
    return kind != null && kinds.contains(kind);
  }

  boolean isEmpty() {
    return kinds.isEmpty();
  }

  /** 캐시 키 꼬리. 비면 빈 글이라 지금과 같은 키다. */
  String signature() {
    return kinds.isEmpty() ? "" : ":rk" + String.join("+", new TreeSet<>(kinds));
  }
}
