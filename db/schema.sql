-- =====================================================================
-- Review Insight DB 스키마 (MariaDB 10.x 이상)
--   계획서 '08. 주요 데이터베이스 구성'의 5개 테이블을 기본으로 하고,
--   분석 결과 화면(근거 원문 팝업, 고장 판정)에 필요한 세부 테이블을 더했다.
--
--   USERS ──┬─< ANALYSIS_HISTORY >── PRODUCTS ──< REVIEWS (원문)
--           │        ├── ANALYSIS_RESULTS    (화면 한 장: 한 줄 판단·만족 수·고장 요약)
--           │        └─< ANALYSIS_ITEMS      (아쉬운 점 CON · 좋은 점 PRO · 고장 FAIL)
--           │               └─< ANALYSIS_EVIDENCE (항목 ↔ 근거 리뷰 + 근거 구절, 원문 팝업)
--           └─< WATCHLIST >── PRODUCTS
--   (8개 테이블. 쇼핑몰은 네이버만 사용 → 쇼핑몰 구분 칸 없음)
--
--   규칙
--   - 글자는 utf8mb4 (리뷰에 이모지가 많음)
--   - 리뷰 작성자 이름·아이디 등 개인정보는 저장하지 않는다
--   - 비율은 저장하지 않는다 (개수만 저장, 비율은 조회할 때 계산 → "유효 리뷰 n개 중" 기준 유지)
-- =====================================================================

CREATE DATABASE IF NOT EXISTS review_insight
  DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE review_insight;

-- ---------------------------------------------------------------------
-- 1. USERS : 회원
-- ---------------------------------------------------------------------
CREATE TABLE USERS (
  USER_ID        VARCHAR(30)  NOT NULL COMMENT '로그인 아이디',
  USER_PW        VARCHAR(100) NOT NULL COMMENT '비밀번호 해시 (원문 저장 금지)',
  USER_NM        VARCHAR(50)  NOT NULL COMMENT '이름(닉네임)',
  EMAIL          VARCHAR(100)          COMMENT '이메일',
  USER_ROLE      VARCHAR(10)  NOT NULL DEFAULT 'USER' COMMENT 'USER / ADMIN',
  USE_YN         CHAR(1)      NOT NULL DEFAULT 'Y'    COMMENT '사용 여부 (탈퇴·정지 = N)',
  LAST_LOGIN_DT  DATETIME              COMMENT '마지막 로그인',
  REG_DT         DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UPD_DT         DATETIME              ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (USER_ID),
  UNIQUE KEY UK_USERS_EMAIL (EMAIL)
) ENGINE=InnoDB COMMENT='회원';

-- ---------------------------------------------------------------------
-- 2. PRODUCTS : 상품 (같은 상품은 한 번만 등록)
-- ---------------------------------------------------------------------
CREATE TABLE PRODUCTS (
  PRODUCT_SEQ      BIGINT       NOT NULL AUTO_INCREMENT,
  MALL_PRODUCT_ID  VARCHAR(30)  NOT NULL COMMENT '쇼핑몰 상품번호 (URL 에서 추출)',
  PRODUCT_NM       VARCHAR(300) NOT NULL,
  PRODUCT_URL      VARCHAR(500) NOT NULL,
  IMAGE_URL        VARCHAR(500)          COMMENT '대표 사진 주소 (네이버 이미지 서버, 파일은 저장 안 함)',
  -- 쇼핑몰에 표시된 상품 전체 별점별 리뷰 수 (분석 범위 표시용, 수집 시점 기준)
  TOTAL_STAR5      INT, TOTAL_STAR4 INT, TOTAL_STAR3 INT, TOTAL_STAR2 INT, TOTAL_STAR1 INT,
  REG_USER_ID      VARCHAR(30)           COMMENT '처음 등록한 회원',
  REG_DT           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  UPD_DT           DATETIME              ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (PRODUCT_SEQ),
  UNIQUE KEY UK_PRODUCTS_MALL (MALL_PRODUCT_ID),
  CONSTRAINT FK_PRODUCTS_USER FOREIGN KEY (REG_USER_ID) REFERENCES USERS (USER_ID)
) ENGINE=InnoDB COMMENT='상품';

-- ---------------------------------------------------------------------
-- 3. REVIEWS : 리뷰 원문 (수집한 것 전부. 분석 제외 리뷰도 사유와 함께 보관)
-- ---------------------------------------------------------------------
CREATE TABLE REVIEWS (
  REVIEW_SEQ       BIGINT       NOT NULL AUTO_INCREMENT,
  PRODUCT_SEQ      BIGINT       NOT NULL,
  MALL_REVIEW_ID   VARCHAR(30)  NOT NULL COMMENT '쇼핑몰 리뷰 번호 (중복 판단 기준)',
  RATING           TINYINT      NOT NULL COMMENT '별점 1~5',
  TITLE            VARCHAR(500),
  CONTENT          TEXT                  COMMENT '본문 — 저장하지 않음(항상 NULL). 근거는 ANALYSIS_EVIDENCE 의 짧은 구절만',
  REVIEWED_AT      DATETIME              COMMENT '작성일',
  HAS_PHOTO_YN     CHAR(1)      NOT NULL DEFAULT 'N',
  EXCLUDE_CD       VARCHAR(20)           COMMENT 'NULL=유효 / NO_TEXT=글 없음 / SPONSORED=체험단·무료제공',
  COLLECT_SOURCE   VARCHAR(200)          COMMENT '어떤 수집 방식으로 들어왔는지 (편향 표시용)',
  COLLECTED_AT     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (REVIEW_SEQ),
  UNIQUE KEY UK_REVIEWS_MALL (PRODUCT_SEQ, MALL_REVIEW_ID),
  KEY IX_REVIEWS_VALID (PRODUCT_SEQ, EXCLUDE_CD, RATING),
  CONSTRAINT FK_REVIEWS_PRODUCT FOREIGN KEY (PRODUCT_SEQ) REFERENCES PRODUCTS (PRODUCT_SEQ),
  CONSTRAINT CK_REVIEWS_RATING CHECK (RATING BETWEEN 1 AND 5)
) ENGINE=InnoDB COMMENT='리뷰 원문 (작성자 개인정보 저장 안 함)';

-- ---------------------------------------------------------------------
-- 4. ANALYSIS_HISTORY : 분석 요청·진행 상태·회원별 이력 (분석 1회 = 1행)
-- ---------------------------------------------------------------------
CREATE TABLE ANALYSIS_HISTORY (
  ANALYSIS_SEQ     BIGINT       NOT NULL AUTO_INCREMENT,
  PRODUCT_SEQ      BIGINT       NOT NULL,
  USER_ID          VARCHAR(30)  NOT NULL COMMENT '요청한 회원',
  ANALYSIS_TYPE    VARCHAR(10)  NOT NULL DEFAULT 'QUICK' COMMENT 'QUICK=빠른 분석(약 50개) / DEEP=확장 분석',
  STATUS_CD        VARCHAR(20)  NOT NULL DEFAULT 'REQUESTED'
                   COMMENT 'REQUESTED → COLLECTING → CLEANING → ANALYZING → SAVING → DONE / FAILED',
  COLLECTED_CNT    INT                   COMMENT '수집한 리뷰 수 (중복 제외)',
  VALID_CNT        INT                   COMMENT '분석한 유효 리뷰 수',
  EXCL_NO_TEXT_CNT INT                   COMMENT '제외: 글 없음',
  EXCL_SPONSOR_CNT INT                   COMMENT '제외: 체험단·무료 제공',
  AI_MODEL         VARCHAR(50)           COMMENT '예: gemini-3.5-flash-lite',
  ERROR_MSG        VARCHAR(1000),
  REQ_SAMPLE_CNT   INT                   COMMENT '요청한 분석 리뷰 수 (100/200/300)',
  SAMPLE_CNT       INT                   COMMENT '실제 분석 표본 수',
  PROGRESS_PCT     INT          NOT NULL DEFAULT 0 COMMENT '진행률 0~100',
  STEP_TXT         VARCHAR(200)          COMMENT '지금 하는 일 (진행 화면 표시)',
  AI_CALL_DONE     INT          NOT NULL DEFAULT 0 COMMENT 'Gemini 호출 완료 수',
  AI_CALL_TOTAL    INT                   COMMENT 'Gemini 호출 예상 수',
  REUSED_SEQ       BIGINT                COMMENT '최근 결과를 재사용했으면 그 분석 번호',
  REQ_DT           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  DONE_DT          DATETIME,
  PRIMARY KEY (ANALYSIS_SEQ),
  KEY IX_HISTORY_USER (USER_ID, REQ_DT),
  KEY IX_HISTORY_PRODUCT (PRODUCT_SEQ, STATUS_CD, DONE_DT),
  CONSTRAINT FK_HISTORY_PRODUCT FOREIGN KEY (PRODUCT_SEQ) REFERENCES PRODUCTS (PRODUCT_SEQ),
  CONSTRAINT FK_HISTORY_USER    FOREIGN KEY (USER_ID)     REFERENCES USERS (USER_ID)
) ENGINE=InnoDB COMMENT='분석 요청·이력';

-- ---------------------------------------------------------------------
-- 5. ANALYSIS_RESULTS : 결과 화면 한 장 (analysis_minix.json 의 screen 칸)
-- ---------------------------------------------------------------------
CREATE TABLE ANALYSIS_RESULTS (
  ANALYSIS_SEQ     BIGINT       NOT NULL,
  STRENGTH_TXT     VARCHAR(200) COMMENT 'AI 한 줄 판단 - 확실한 장점',
  TRADEOFF_TXT     VARCHAR(200) COMMENT 'AI 한 줄 판단 - 감수할 점',
  WARNING_TXT      VARCHAR(200) COMMENT 'AI 한 줄 판단 - 주의할 점',
  POSITIVE_CNT     INT          COMMENT '만족(긍정) 리뷰 수',
  FAIL_CNT         INT          COMMENT '제품 결함으로 사용 불가(치명) 리뷰 수',
  FAIL_TYPE_TXT    VARCHAR(300) COMMENT '예: 작동 오류 12 · 누수 3 ...',
  FAIL_PERIOD_TXT  VARCHAR(300) COMMENT '예: 기간이 적힌 13개는 모두 1년 안에 발생',
  LIMIT_TXT        VARCHAR(1000) COMMENT '분석 범위·한계 한 줄 (화면 맨 아래)',
  FAIL_Q1_REVIEW_SEQ BIGINT     COMMENT '고장 대표 리뷰 1',
  FAIL_Q1_TXT      VARCHAR(500) COMMENT '고장 대표 문장 1 (원문에서 검증된 구절)',
  FAIL_Q2_REVIEW_SEQ BIGINT     COMMENT '고장 대표 리뷰 2',
  FAIL_Q2_TXT      VARCHAR(500) COMMENT '고장 대표 문장 2',
  PRIMARY KEY (ANALYSIS_SEQ),
  CONSTRAINT FK_RESULTS_HISTORY FOREIGN KEY (ANALYSIS_SEQ) REFERENCES ANALYSIS_HISTORY (ANALYSIS_SEQ)
) ENGINE=InnoDB COMMENT='분석 결과 요약';

-- ---------------------------------------------------------------------
-- 6. ANALYSIS_ITEMS : 아쉬운 점(CON)·좋은 점(PRO)·고장(FAIL) 묶음
-- ---------------------------------------------------------------------
CREATE TABLE ANALYSIS_ITEMS (
  ITEM_SEQ         BIGINT       NOT NULL AUTO_INCREMENT,
  ANALYSIS_SEQ     BIGINT       NOT NULL,
  KIND_CD          VARCHAR(4)   NOT NULL COMMENT 'CON / PRO / FAIL(제품 결함으로 사용 불가)',
  LABEL            VARCHAR(50)  NOT NULL COMMENT '묶음 이름 (예: 건조 중 냄새 / 고장)',
  MENTION_CNT      INT          NOT NULL COMMENT '이 묶음을 말한 유효 리뷰 수 (코드가 셈)',
  SORT_NO          INT          NOT NULL,
  SHOW_YN          CHAR(1)      NOT NULL DEFAULT 'Y' COMMENT '결과 화면에 보이는지',
  CONFLICT_LABEL   VARCHAR(50)  COMMENT '반대되는 장점 이름 (예: 냄새 차단)',
  QUOTE_REVIEW_SEQ BIGINT       COMMENT '대표 리뷰',
  QUOTE_TXT        VARCHAR(500) COMMENT '대표 문장 (원문에서 검증된 구절)',
  PRIMARY KEY (ITEM_SEQ),
  UNIQUE KEY UK_ITEMS (ANALYSIS_SEQ, KIND_CD, LABEL),
  CONSTRAINT FK_ITEMS_HISTORY FOREIGN KEY (ANALYSIS_SEQ)     REFERENCES ANALYSIS_HISTORY (ANALYSIS_SEQ),
  CONSTRAINT FK_ITEMS_REVIEW  FOREIGN KEY (QUOTE_REVIEW_SEQ) REFERENCES REVIEWS (REVIEW_SEQ)
) ENGINE=InnoDB COMMENT='장단점 묶음';

-- ---------------------------------------------------------------------
-- 7. ANALYSIS_EVIDENCE : 항목 ↔ 근거 리뷰 (원문 팝업, 리뷰 수 계산의 근거)
-- ---------------------------------------------------------------------
CREATE TABLE ANALYSIS_EVIDENCE (
  ITEM_SEQ         BIGINT       NOT NULL,
  REVIEW_SEQ       BIGINT       NOT NULL,
  QUOTE_TXT        VARCHAR(500) NOT NULL COMMENT '원문에 실제로 있는 근거 구절 (검증 통과한 것만, 120자 이내)',
  DETAIL_TXT       VARCHAR(300)          COMMENT 'FAIL 항목만: 고장 유형·사용 기간·적용 규칙 (예: 누수 · 1~12개월 · ④)',
  PRIMARY KEY (ITEM_SEQ, REVIEW_SEQ),
  CONSTRAINT FK_EVID_ITEM   FOREIGN KEY (ITEM_SEQ)   REFERENCES ANALYSIS_ITEMS (ITEM_SEQ),
  CONSTRAINT FK_EVID_REVIEW FOREIGN KEY (REVIEW_SEQ) REFERENCES REVIEWS (REVIEW_SEQ)
) ENGINE=InnoDB COMMENT='묶음별 근거 리뷰';

-- ---------------------------------------------------------------------
-- 8. WATCHLIST : 비교 목록 (회원이 담은 상품)
-- ---------------------------------------------------------------------
CREATE TABLE WATCHLIST (
  USER_ID          VARCHAR(30)  NOT NULL,
  PRODUCT_SEQ      BIGINT       NOT NULL,
  MEMO             VARCHAR(200),
  REG_DT           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (USER_ID, PRODUCT_SEQ),
  CONSTRAINT FK_WATCH_USER    FOREIGN KEY (USER_ID)     REFERENCES USERS (USER_ID),
  CONSTRAINT FK_WATCH_PRODUCT FOREIGN KEY (PRODUCT_SEQ) REFERENCES PRODUCTS (PRODUCT_SEQ)
) ENGINE=InnoDB COMMENT='비교 목록';
