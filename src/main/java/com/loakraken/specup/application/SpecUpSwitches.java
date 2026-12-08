package com.loakraken.specup.application;

import com.loakraken.character.application.CombatPowerGuard;
import java.util.Objects;

/**
 * 스펙업 스위치를 요청 하나가 처음에 한 번 읽은 값(PM 총괄 12-07 S8). 줄·후보마다 설정(Environment)을 다시 읽으면 목록·줄 상세 요청 표본의 약 5%가
 * 설정 읽기였다. 요청 입구(목록·줄 상세·추천 순서·목표 경로)와 요청 밖 일(예열)이 일을 시작할 때 {@link SpecUpService#switches()}로 한 벌
 * 받아 아래로 넘긴다. S12(PM 총괄 12-07)부터 이 한 벌은 api가 시작할 때 한 번 읽는다 — 스위치는 환경 변수·yaml에서만 오고 api를 다시 띄워야 바뀐다.
 *
 * @param armGuard 팔 보호구(완갑) 재련 줄·단계(spec-up.arm-guard.enabled, 기본 켬).
 * @param advancedRefineCost 상급 재련 기대 비용(#1081, spec-up.advanced-refine-cost.enabled, 기본 끔). 꺼져 있으면
 *     상급 재련 줄·단계의 비용은 #1081 전과 같이 REFINE_COST_UNCONFIRMED이고 풀이를 하지 않는다.
 * @param polishCp 연마 교체 줄의 Δ전투력(spec-up.polish-cp.enabled, 기본 끔). 켜면 딜러 연마 교체 줄에 Δ크라켄 점수와 같은 목표
 *     장신구로 Δ전투력을 낸다. 꺼져 있으면 점수만.
 * @param stoneCp 어빌리티 스톤 줄의 Δ전투력(spec-up.stone-cp.enabled, 기본 끔). 켜면 추천 순서와 같은 변경으로 Δ전투력을 낸다.
 * @param avatarGrade 아바타 등급 줄(spec-up.avatar-grade.enabled, 기본 끔, PM 총괄 12-04). 시뮬레이터 아바타 등급 스위치도
 *     켜져 있어야 줄이 생긴다.
 * @param karmaCp 깨달음 카르마 줄의 Δ전투력(spec-up.karma-cp.enabled, 기본 끔, PM 총괄 11-15 (f)). 딜러만, 레벨마다 무기 공격력
 *     +0.1%(W 항).
 * @param polishPath 추천 순서·목표 경로의 연마 단계(spec-up.polish-path.enabled, 기본 끔, 목록 연마 전투력 스위치와 따로).
 * @param supportOrder 추천 순서 sort=KRAKEN(spec-up.support-order.enabled, 기본 끔). 끄면 KRAKEN 요청은
 *     EFFICIENCY로 되돌리고 그 이유를 준다.
 * @param corePath 추천 순서·목표 경로의 아크 그리드 코어 교체 단계(spec-up.core-path.enabled, 기본 끔). 켜면 목록의 값 매긴 코어 줄(젬
 *     교체 기대 비용)을 코어 칸마다 한 번까지 단계로 넣는다. 웹이 change 없는 단계를 처리한 뒤 켠다.
 * @param removed 없어지는 시스템의 단계 종류(spec-up.removed-kinds, 기본 빈 값).
 * @param guard 스펙업 화면의 끄기(combat-power.kill.spec-up)·막기(combat-power.raw-shape-guard.enforce) 스위치.
 */
record SpecUpSwitches(
    boolean armGuard,
    boolean advancedRefineCost,
    boolean polishCp,
    boolean stoneCp,
    boolean avatarGrade,
    boolean karmaCp,
    boolean polishPath,
    boolean supportOrder,
    boolean corePath,
    SpecUpRemovedKinds removed,
    CombatPowerGuard.Read guard) {
  SpecUpSwitches {
    Objects.requireNonNull(removed);
    Objects.requireNonNull(guard);
    if (guard.surface() != CombatPowerGuard.Surface.SPEC_UP)
      throw new IllegalArgumentException("spec-up switches need the SPEC_UP guard read");
  }
}
