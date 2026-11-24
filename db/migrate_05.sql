-- =====================================================================
-- 05. 최근 변화 (결과 화면 "최근 3개월 vs 그 전")
--   분석할 때 표본 리뷰를 작성일로 둘로 나눠 리뷰 수·만족 수·고장 수를 센다.
--   리뷰마다의 만족 여부는 저장하지 않으므로, 이 숫자만 남긴다.
--   이 파일 전에 분석한 결과는 값이 NULL → 화면에 "다시 분석하면 보여요".
--   DBeaver 에서 Alt+X. 여러 번 실행해도 됨
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

ALTER TABLE ANALYSIS_RESULTS
  ADD COLUMN IF NOT EXISTS RECENT_CNT      INT NULL COMMENT '최근 3개월 리뷰 수 (표본 중)'      AFTER LIMIT_TXT,
  ADD COLUMN IF NOT EXISTS RECENT_POS_CNT  INT NULL COMMENT '최근 3개월 만족 리뷰 수'            AFTER RECENT_CNT,
  ADD COLUMN IF NOT EXISTS RECENT_FAIL_CNT INT NULL COMMENT '최근 3개월 고장 리뷰 수'            AFTER RECENT_POS_CNT,
  ADD COLUMN IF NOT EXISTS OLD_CNT         INT NULL COMMENT '그 전 리뷰 수 (표본 중)'            AFTER RECENT_FAIL_CNT,
  ADD COLUMN IF NOT EXISTS OLD_POS_CNT     INT NULL COMMENT '그 전 만족 리뷰 수'                 AFTER OLD_CNT,
  ADD COLUMN IF NOT EXISTS OLD_FAIL_CNT    INT NULL COMMENT '그 전 고장 리뷰 수'                 AFTER OLD_POS_CNT;

SELECT COUNT(*) AS 전체_결과, COUNT(RECENT_CNT) AS 최근_변화_있는_결과 FROM ANALYSIS_RESULTS;
