package com.loakraken.character.infrastructure;

/**
 * 시기가 바뀐 캐릭터 행의 장비 관측 값 비우기(2부 대비, 계산 검증 #1325 지적 12-04). 프로필만 읽는 기록(원정대 불러오기·수집기)도 그 행을 지금 시기로
 * 적는데, 젬 평균 레벨·팔찌·젬 효율·원본 형태 판정·포지션은 장비를 관측할 때만 바뀐다. 그래서 시기가 바뀐 첫 기록에서 이 값들을 비운다. 그러지 않으면 개편 전 값이
 * 지금 시기 순위·통계에 들어간다. 다음 장비 관측이 다시 채운다(카드 기록의 '관측 시각이 없으면 씀' 조건).
 *
 * <p>characters 행의 ON CONFLICT DO UPDATE SET 안에 넣는 조각이다. 비교는 바꾸기 전 행(characters.last_observed_era)과
 * 새 시기 (EXCLUDED.last_observed_era)로 한다.
 */
final class GameEraSql {
  private GameEraSql() {}

  static final String RESET_ON_ERA_CHANGE =
      """
        gem_mean_level = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.gem_mean_level END,
        bracelet_efficiency_pct = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.bracelet_efficiency_pct END,
        bracelet_rule_version = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.bracelet_rule_version END,
        ark_grid_gem_pct = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.ark_grid_gem_pct END,
        ark_grid_rule_version = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.ark_grid_rule_version END,
        bracelet_real_pct = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.bracelet_real_pct END,
        bracelet_real_rule_version = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.bracelet_real_rule_version END,
        ark_grid_real_pct = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.ark_grid_real_pct END,
        ark_grid_real_rule_version = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.ark_grid_real_rule_version END,
        shape_verdict = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.shape_verdict END,
        efficiency_observed_at = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.efficiency_observed_at END,
        position = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.position END,
        position_observed_at = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era THEN characters.position_observed_at END,
      """;
}
