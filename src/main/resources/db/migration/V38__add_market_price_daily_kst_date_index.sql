-- 거래소 일별 시세 표 보관 기간(#1337): 날짜(kst_date)로 오래된 행을 지우는 작업이 표 전체를 읽지 않게 하는 색인.
-- 표는 약 66만 행·96MB라 몇 초면 만든다. 마이그레이션은 api가 뜰 때 작업들이 표에 쓰기 전에 돌고, 실패하면 통째로 되돌아가 반쯤 만든 색인이 남지 않는다.
CREATE INDEX IF NOT EXISTS idx_market_price_daily_kst_date ON market_price_daily (kst_date);

-- 보관 작업이 생겨 "지우지 않는다"는 설명이 맞지 않게 됐다(V33의 표 설명을 바꾼다).
COMMENT ON TABLE market_price_daily IS '거래소 품목 일별 시세. 이미 받은 공식 상세의 최근 14일에서 끝난 날(KST 오늘 이전)만 덮어쓴다. 보관 작업을 켜면(기본 꺼짐) 보관 일수(기본 400일)보다 오래된 날짜를 지운다.';