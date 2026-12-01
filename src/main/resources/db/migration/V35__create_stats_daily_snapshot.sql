-- 랭킹·통계 일별 스냅숏(일일 배치 ②, PM 총괄 12-02): 순위 변화(▲▼)와 직업 비율 추이용. 우리 표(characters)로만 매일 한 번 만든다(공식 호출 없음).
-- 날짜는 KST 날짜다. 만든 날짜는 stats_daily_run에 한 줄(종류마다)이 있어야 읽는다(없거나 처리정지 목록 값이 다르면 그 날짜는 없는 것으로 본다).
-- 보관: 순위 35일, 직업 비율 365일. 오래된 행은 만드는 작업이 지운다. 추가만 하는 마이그레이션이다(새 표뿐, 기존 표 잠금 없음).
CREATE TABLE stats_daily_run (
    snapshot_date DATE NOT NULL,
    kind VARCHAR(32) NOT NULL CHECK (kind IN ('RANK', 'CLASS_SHARE')),
    built_at TIMESTAMPTZ NOT NULL,
    exclusion_revision VARCHAR(64) NOT NULL,
    row_count BIGINT NOT NULL CHECK (row_count >= 0),
    -- CLASS_SHARE만: 그날 모집단(직업 비율의 분모). RANK는 NULL.
    population BIGINT CHECK (population >= 0),
    PRIMARY KEY (snapshot_date, kind)
);

-- 캐릭터마다 지표마다 하루 한 줄. 순위는 /rankings 기본 조건(전체·서버만·직업 하나만)과 같은 RANK(동률 같은 순위)다.
-- 날짜 조회·보관 삭제는 snapshot_date로 시작하는 기본 키가 받는다. 처리정지 캐릭터 줄 지우기는 character_id 인덱스가 받는다.
CREATE TABLE ranking_daily (
    snapshot_date DATE NOT NULL,
    metric VARCHAR(16) NOT NULL CHECK (metric IN ('COMBAT_POWER', 'ITEM_LEVEL')),
    -- 캐릭터 행이 지워지면(보관 정리·삭제 요청) 그 캐릭터의 순위 줄도 함께 지운다.
    character_id UUID NOT NULL REFERENCES characters (character_id) ON DELETE CASCADE,
    rank_all INTEGER NOT NULL CHECK (rank_all >= 1),
    rank_server INTEGER NOT NULL CHECK (rank_server >= 1),
    rank_class INTEGER NOT NULL CHECK (rank_class >= 1),
    PRIMARY KEY (snapshot_date, metric, character_id)
);
CREATE INDEX ranking_daily_character ON ranking_daily (character_id, snapshot_date);

-- 전체 서버만, 직업마다 하루 한 줄(서버별 줄은 두지 않는다: 칸이 작아 한 사람 몫을 뺄 수 있음, 보안 12-02). 1~4명 칸은 NULL로 둔다:
-- characters가 1~4면 NULL, dealers·supports 가운데 하나라도 1~4면 둘 다 NULL. 모집단(분모)은 stats_daily_run.population이다.
CREATE TABLE class_share_daily (
    snapshot_date DATE NOT NULL,
    class_name VARCHAR(64) NOT NULL,
    characters BIGINT CHECK (characters = 0 OR characters >= 5),
    dealers BIGINT CHECK (dealers = 0 OR dealers >= 5),
    supports BIGINT CHECK (supports = 0 OR supports >= 5),
    PRIMARY KEY (snapshot_date, class_name)
);

COMMENT ON TABLE stats_daily_run IS '랭킹·통계 일별 스냅숏을 만든 날짜(종류마다 한 줄). 이 줄이 지금 처리정지 목록 값으로 있어야 그 날짜를 읽는다.';
COMMENT ON COLUMN stats_daily_run.snapshot_date IS '스냅숏 날짜(KST).';
COMMENT ON COLUMN stats_daily_run.kind IS '종류: RANK(순위) 또는 CLASS_SHARE(직업 비율).';
COMMENT ON COLUMN stats_daily_run.built_at IS '만든 시각.';
COMMENT ON COLUMN stats_daily_run.exclusion_revision IS '만들 때의 처리정지 목록 값(md5 앞 12자리, 빈 목록은 0).';
COMMENT ON COLUMN stats_daily_run.row_count IS '그날 넣은 줄 수.';
COMMENT ON COLUMN stats_daily_run.population IS 'CLASS_SHARE: 그날 모집단(직업 비율 분모). RANK는 NULL.';
COMMENT ON TABLE ranking_daily IS '캐릭터 일별 순위(랭킹 기본 조건, 전투력·아이템 레벨). 순위 변화(▲▼)용, 35일 보관.';
COMMENT ON COLUMN ranking_daily.snapshot_date IS '스냅숏 날짜(KST).';
COMMENT ON COLUMN ranking_daily.metric IS '지표: COMBAT_POWER 또는 ITEM_LEVEL.';
COMMENT ON COLUMN ranking_daily.character_id IS '캐릭터 ID(characters.character_id).';
COMMENT ON COLUMN ranking_daily.rank_all IS '전체 순위(동률 같은 순위).';
COMMENT ON COLUMN ranking_daily.rank_server IS '같은 서버 안 순위.';
COMMENT ON COLUMN ranking_daily.rank_class IS '같은 직업 안 순위(전체 서버).';
COMMENT ON TABLE class_share_daily IS '직업별 인원 일별 스냅숏(랭킹·통계 기본 조건, 전체 서버만). 직업 비율 추이용, 365일 보관. 1~4명 칸은 NULL.';
COMMENT ON COLUMN class_share_daily.snapshot_date IS '스냅숏 날짜(KST).';
COMMENT ON COLUMN class_share_daily.class_name IS '직업 이름.';
COMMENT ON COLUMN class_share_daily.characters IS '그 직업 캐릭터 수. 1~4명이면 NULL.';
COMMENT ON COLUMN class_share_daily.dealers IS '그 가운데 관측 역할이 딜러인 수. 딜러·서포터 가운데 하나라도 1~4명이면 NULL.';
COMMENT ON COLUMN class_share_daily.supports IS '그 가운데 관측 역할이 서포터인 수. 딜러·서포터 가운데 하나라도 1~4명이면 NULL.';
