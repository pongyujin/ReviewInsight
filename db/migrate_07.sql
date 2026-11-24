-- =====================================================================
-- 07. 결과 화면 "AI에게 물어보기" 질문 기록
--   회원당 하루 질문 수 제한과 기록용. 리뷰 원문은 넣지 않는다
--   (답이 근거로 쓴 구절은 ANALYSIS_EVIDENCE 의 번호로만 남긴다).
--   DBeaver 에서 Alt+X. 여러 번 실행해도 됨
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

CREATE TABLE IF NOT EXISTS ASK_HISTORY (
  ASK_SEQ        BIGINT        NOT NULL AUTO_INCREMENT,
  USER_ID        VARCHAR(30)   NOT NULL COMMENT '질문한 회원',
  ANALYSIS_SEQ   BIGINT        NOT NULL COMMENT '어느 분석 결과에 대한 질문인지',
  QUESTION       VARCHAR(300)  NOT NULL,
  ANSWER         VARCHAR(2000)          COMMENT 'AI 답 (근거 구절만 보고 쓴 것)',
  ENOUGH_YN      CHAR(1)                COMMENT '리뷰에 답할 근거가 있었는지',
  QUOTE_CNT      INT                    COMMENT '답에 붙은 근거 구절 수',
  STATUS_CD      VARCHAR(10)   NOT NULL DEFAULT 'DONE' COMMENT 'DONE / FAILED',
  REQ_DT         DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (ASK_SEQ),
  KEY IX_ASK_USER_DT (USER_ID, REQ_DT),
  KEY IX_ASK_ANALYSIS (ANALYSIS_SEQ)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='AI에게 물어보기 기록';

SELECT COUNT(*) AS 질문_기록_수 FROM ASK_HISTORY;
