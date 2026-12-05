-- 거래소 일별 시세 표 보관 기간(#1337): 날짜(kst_date)로 오래된 행을 지우는 작업이 표 전체를 읽지 않게 하는 색인.
-- 쓰기를 막지 않도록 CONCURRENTLY로 만든다. 트랜잭션 안에서 돌 수 없어 이 마이그레이션만 트랜잭션 밖에서 돈다(같은 이름의 .conf).
-- 만들다 실패하면 INVALID 색인이 남을 수 있다: 보관 작업은 색인이 없거나 INVALID면 지우지 않고 건너뛴다(배포 뒤 pg_index.indisvalid 확인).
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_market_price_daily_kst_date ON market_price_daily (kst_date);
