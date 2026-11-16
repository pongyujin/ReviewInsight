-- =====================================================================
-- 03. 리뷰 원문 지우기 (원문은 저장하지 않고 근거 구절만 보관하는 방식으로 변경)
--   DBeaver 에서 Alt+X. 여러 번 실행해도 됨
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

-- 이미 들어 있는 리뷰 원문·제목 비우기 (별점·작성일·리뷰번호는 남김)
UPDATE REVIEWS SET CONTENT = NULL, TITLE = NULL WHERE CONTENT IS NOT NULL OR TITLE IS NOT NULL;

-- 근거 구절은 짧게 (120자)
UPDATE ANALYSIS_EVIDENCE SET QUOTE_TXT = LEFT(QUOTE_TXT, 120) WHERE CHAR_LENGTH(QUOTE_TXT) > 120;

SELECT COUNT(*) AS 원문_남은_리뷰 FROM REVIEWS WHERE CONTENT IS NOT NULL;
