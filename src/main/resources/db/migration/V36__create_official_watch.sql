-- 공식 소식 감시(일일 배치 ③, PM 총괄 12-02): 공식 공지·이벤트 목록에 새로 든 것을 알아채려고 번호·제목·날짜만 쌓는다(본문·이미지·개인정보 없음).
-- 공식 응답의 시각(TIMESTAMP)은 KST 지역 시각 그대로다. 마지막으로 본 지 400일이 지난 줄은 감시 작업이 지운다(목록에 계속 있는 공지는 남음).
-- 추가만 하는 마이그레이션이다(새 표뿐).
CREATE TABLE official_notice_watch (
    notice_id BIGINT PRIMARY KEY,
    title VARCHAR(256) NOT NULL,
    official_type VARCHAR(16),
    published_at TIMESTAMP,
    kinds VARCHAR(64) NOT NULL,
    first_seen_at TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL
);

CREATE TABLE official_event_watch (
    event_key VARCHAR(512) PRIMARY KEY,
    title VARCHAR(256) NOT NULL,
    start_at TIMESTAMP,
    end_at TIMESTAMP,
    reward_at TIMESTAMP,
    first_seen_at TIMESTAMPTZ NOT NULL,
    last_seen_at TIMESTAMPTZ NOT NULL,
    end_alerted_at TIMESTAMPTZ
);

COMMENT ON TABLE official_notice_watch IS '공식 공지 감시: 처음 본 공지마다 한 줄(번호·제목·날짜만). 마지막으로 본 지 400일 지나면 지움.';
COMMENT ON COLUMN official_notice_watch.notice_id IS '공식 공지 번호(공지 주소의 번호).';
COMMENT ON COLUMN official_notice_watch.title IS '공식 공지 제목(256자까지).';
COMMENT ON COLUMN official_notice_watch.official_type IS '공식 분류: 공지·점검·이벤트·상점(모르면 NULL).';
COMMENT ON COLUMN official_notice_watch.published_at IS '공식 게시 시각(KST 지역 시각).';
COMMENT ON COLUMN official_notice_watch.kinds IS '맞은 감시 종류(쉼표): NOTICE, PART2, UPDATE, SHOP, MAINTENANCE.';
COMMENT ON COLUMN official_notice_watch.first_seen_at IS '처음 본 시각.';
COMMENT ON COLUMN official_notice_watch.last_seen_at IS '마지막으로 목록에서 본 시각(보관 기준).';
COMMENT ON TABLE official_event_watch IS '공식 이벤트 감시: 처음 본 이벤트마다 한 줄(제목·날짜만). 마지막으로 본 지 400일 지나면 지움.';
COMMENT ON COLUMN official_event_watch.event_key IS '공식 이벤트 주소. 없으면 제목|시작 시각.';
COMMENT ON COLUMN official_event_watch.title IS '공식 이벤트 제목(256자까지).';
COMMENT ON COLUMN official_event_watch.start_at IS '시작 시각(KST 지역 시각).';
COMMENT ON COLUMN official_event_watch.end_at IS '끝 시각(KST 지역 시각).';
COMMENT ON COLUMN official_event_watch.reward_at IS '보상 받기 끝 시각(KST 지역 시각).';
COMMENT ON COLUMN official_event_watch.first_seen_at IS '처음 본 시각.';
COMMENT ON COLUMN official_event_watch.last_seen_at IS '마지막으로 목록에서 본 시각(보관 기준).';
COMMENT ON COLUMN official_event_watch.end_alerted_at IS '끝나기 48시간 전 알림을 낸 시각(한 번만).';
