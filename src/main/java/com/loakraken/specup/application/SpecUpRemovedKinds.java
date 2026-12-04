package com.loakraken.specup.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 게임 업데이트로 없어지는 시스템의 스펙업 단계 종류를 목록·추천 순서·목표 경로에서 빼는 스위치(spec-up.removed-kinds, 쉼표 목록, 기본 빈 값). 빈
 * 값이면 지금과 같다(캐시 키·응답 모두). 그날은 환경 값 한 줄로 끈다.
 *
 * <p>뺄 수 있는 종류는 아래 여덟뿐이다.
 *
 * <ul>
 *   <li>공지 13608이 없앤다고 한 다섯: 상급 재련·품질·연마·스톤·카르마. 2부 날 값이다(PM 총괄 12-04 승인).
 *   <li>공지가 개편만 알리고 규칙은 아직 없는 셋: 재련(EQUIPMENT_REFINE)·팔 보호구 재련(ARM_GUARD)·각인(ENGRAVING_LEVEL). 업데이트
 *       노트를 보고 배포 없이 설정으로 숨길 수 있게 둔다(PM 총괄 12-04, 기본은 넣지 않음).
 * </ul>
 *
 * 깨달음 포인트(ARK_PASSIVE_POINT)와 그 밖의 종류는 이 스위치로 빠지지 않는다. 목록에 없는 값은 무시하고 시작할 때 경고 로그 한 줄만 남긴다(시작을 막지
 * 않음).
 *
 * <p>팔 보호구 재련 줄은 목록 종류가 EQUIPMENT_REFINE이고 변경 종류가 ARM_GUARD다. 빼기는 {@link #kindOf}로 ARM_GUARD로 본다:
 * ARM_GUARD는 팔 보호구 줄만, EQUIPMENT_REFINE은 그 밖의 재련 줄만 뺀다(목표 경로의 종류와 같음).
 */
record SpecUpRemovedKinds(Set<String> kinds, List<String> ignored) {
  /** 이 스위치로 뺄 수 있는 단계 종류. KARMA_LEVEL은 카르마 레벨 단계이고 깨달음 포인트(ARK_PASSIVE_POINT)는 아니다. */
  static final Set<String> REMOVABLE =
      Set.of(
          "EQUIPMENT_ADVANCED_REFINE",
          "EQUIPMENT_QUALITY",
          "POLISH",
          "ABILITY_STONE",
          "KARMA_LEVEL",
          "EQUIPMENT_REFINE",
          "ARM_GUARD",
          "ENGRAVING_LEVEL");

  /** 빼기에 쓰는 종류: 팔 보호구 재련 줄(변경 종류 ARM_GUARD)은 ARM_GUARD, 그 밖에는 목록 종류. */
  static String kindOf(String listKind, String changeKind) {
    return "ARM_GUARD".equals(changeKind) ? "ARM_GUARD" : listKind;
  }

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
