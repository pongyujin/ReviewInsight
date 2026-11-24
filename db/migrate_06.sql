-- =====================================================================
-- 06. 관리자 "오늘 한도 초기화"
--   분석 기록(ANALYSIS_HISTORY)은 지우지 않고, 초기화한 시각을 USERS 에 남긴다.
--   오늘 요청 수 = 오늘 0시와 초기화 시각 중 늦은 때부터의 요청 수.
--   DBeaver 에서 Alt+X. 여러 번 실행해도 됨
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

ALTER TABLE USERS
  ADD COLUMN IF NOT EXISTS LIMIT_RESET_DT DATETIME NULL COMMENT '관리자가 오늘 한도를 초기화한 시각' AFTER LAST_LOGIN_DT;

SELECT USER_ID, USER_ROLE, USE_YN, LIMIT_RESET_DT FROM USERS ORDER BY REG_DT;
