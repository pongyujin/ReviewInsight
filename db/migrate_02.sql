-- =====================================================================
-- 02. 새 상품 분석(네이버 URL) 진행 상태 칸 추가
--   이미 schema.sql 로 만든 DB 에 실행 (여러 번 실행해도 됨). DBeaver 에서 Alt+X
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

ALTER TABLE ANALYSIS_HISTORY
  ADD COLUMN IF NOT EXISTS REQ_SAMPLE_CNT INT          COMMENT '요청한 분석 리뷰 수 (100/200/300)',
  ADD COLUMN IF NOT EXISTS SAMPLE_CNT     INT          COMMENT '실제 분석 표본 수',
  ADD COLUMN IF NOT EXISTS PROGRESS_PCT   INT NOT NULL DEFAULT 0 COMMENT '진행률 0~100',
  ADD COLUMN IF NOT EXISTS STEP_TXT       VARCHAR(200) COMMENT '지금 하는 일 (진행 화면 표시)',
  ADD COLUMN IF NOT EXISTS AI_CALL_DONE   INT NOT NULL DEFAULT 0 COMMENT 'Gemini 호출 완료 수',
  ADD COLUMN IF NOT EXISTS AI_CALL_TOTAL  INT          COMMENT 'Gemini 호출 예상 수',
  ADD COLUMN IF NOT EXISTS REUSED_SEQ     BIGINT       COMMENT '최근 결과를 재사용했으면 그 분석 번호';

-- 결과 화면의 고장 대표 문장 칸 (seed.sql 에도 같은 문장이 있음)
ALTER TABLE ANALYSIS_RESULTS
  ADD COLUMN IF NOT EXISTS FAIL_Q1_REVIEW_SEQ BIGINT COMMENT '고장 대표 리뷰 1',
  ADD COLUMN IF NOT EXISTS FAIL_Q1_TXT VARCHAR(500) COMMENT '고장 대표 문장 1',
  ADD COLUMN IF NOT EXISTS FAIL_Q2_REVIEW_SEQ BIGINT COMMENT '고장 대표 리뷰 2',
  ADD COLUMN IF NOT EXISTS FAIL_Q2_TXT VARCHAR(500) COMMENT '고장 대표 문장 2';

SELECT '완료' AS 결과;
