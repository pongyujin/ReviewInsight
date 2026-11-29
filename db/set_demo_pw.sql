-- 시연 계정 3개 비밀번호를 demo1234 로 (BCrypt 해시)
USE review_insight;
UPDATE USERS SET USER_PW = '$2a$10$R9PfJlyRLnNfxGQSkdDpd.n1jJ318vtAyHVsdQUXpQ74FfksA80iK'
 WHERE USER_ID IN ('user01', 'user02', 'admin01');
SELECT USER_ID, USER_ROLE, LEFT(USER_PW, 7) 해시앞 FROM USERS ORDER BY USER_ID;
