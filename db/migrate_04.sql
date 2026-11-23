-- =====================================================================
-- 04. 상품 대표 사진 주소 (대시보드 카드용)
--   사진 파일은 저장하지 않고 네이버 이미지 서버 주소만 보관한다.
--   DBeaver 에서 Alt+X. 여러 번 실행해도 됨
-- =====================================================================
SET NAMES utf8mb4;
USE review_insight;

ALTER TABLE PRODUCTS
  ADD COLUMN IF NOT EXISTS IMAGE_URL VARCHAR(500) NULL COMMENT '대표 사진 주소 (네이버 이미지 서버, 파일은 저장 안 함)' AFTER PRODUCT_URL;

SELECT COUNT(*) AS 전체_상품, COUNT(IMAGE_URL) AS 사진_주소_있는_상품 FROM PRODUCTS;
