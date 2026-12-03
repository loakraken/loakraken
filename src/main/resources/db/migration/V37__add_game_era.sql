-- 데이터 시기(2부 대비, PM 총괄 12-04). 저장하는 기록마다 어느 시기(1 개편 전, 2 2부부터)의 값인지 적어, 읽을 때 시기를 섞지 않는다.
-- 늘리기만 하는 마이그레이션이다: 상수 기본값이 있는 열 추가는 표를 다시 쓰지 않아 큰 표에서도 바로 끝난다. 기존 행은 모두 1(개편 전)이고 그게 맞다(채우기 없음).
-- 잠금을 오래 기다리지 않는다: 5초 안에 잠금을 못 얻으면 migrate가 실패하고, 쿼리를 막고 서 있지 않는다(배포·운영 12-04).
-- SET LOCAL: 이 마이그레이션의 트랜잭션 안에서만 적용되어, 연결이 풀로 돌아간 뒤 앱 쿼리에 남지 않는다.
SET LOCAL lock_timeout = '5s';

ALTER TABLE character_observation ADD COLUMN game_era SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE character_snapshot ADD COLUMN game_era SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE character_equipment_summary ADD COLUMN game_era SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE stats_daily_run ADD COLUMN game_era SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE stats_population_snapshot_meta ADD COLUMN game_era SMALLINT NOT NULL DEFAULT 1;
ALTER TABLE characters ADD COLUMN last_observed_era SMALLINT NOT NULL DEFAULT 1;

COMMENT ON COLUMN character_observation.game_era IS '데이터 시기(1 개편 전, 2 2부부터). 시기가 다른 관측은 이어 붙이지 않는다.';
COMMENT ON COLUMN character_snapshot.game_era IS '데이터 시기(1 개편 전, 2 2부부터).';
COMMENT ON COLUMN character_equipment_summary.game_era IS '데이터 시기(1 개편 전, 2 2부부터). 시기가 다른 요약은 이어 붙이지 않는다.';
COMMENT ON COLUMN stats_daily_run.game_era IS '그날 스냅숏을 만든 시기. ranking_daily·class_share_daily는 그날의 시기를 이 줄에서 읽는다.';
COMMENT ON COLUMN stats_population_snapshot_meta.game_era IS '그날 인구 스냅숏을 만든 시기.';
COMMENT ON COLUMN characters.last_observed_era IS '이 캐릭터를 마지막으로 관측한 시기. 순위·통계는 지금 시기에 관측한 캐릭터만 센다.';
