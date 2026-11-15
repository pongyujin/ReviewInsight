package egovframework.ri.member.service;

/** 회원 (USERS 테이블 한 행) */
public class MemberVO {
    private String userId;     // 로그인 아이디
    private String userPw;     // 비밀번호 해시 (BCrypt) - 화면으로 절대 내보내지 않음
    private String userNm;     // 이름
    private String email;
    private String userRole;   // USER / ADMIN
    private String useYn;      // Y / N(정지·탈퇴)

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }
    public String getUserPw() { return userPw; }
    public void setUserPw(String userPw) { this.userPw = userPw; }
    public String getUserNm() { return userNm; }
    public void setUserNm(String userNm) { this.userNm = userNm; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getUserRole() { return userRole; }
    public void setUserRole(String userRole) { this.userRole = userRole; }
    public String getUseYn() { return useYn; }
    public void setUseYn(String useYn) { this.useYn = useYn; }
}
