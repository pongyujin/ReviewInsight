package egovframework.ri.member.service;

/** 회원 서비스: 로그인, 아이디 중복 확인, 가입 */
public interface MemberService {

    /** 아이디·비밀번호가 맞으면 회원 정보, 틀리면 null */
    MemberVO login(String userId, String rawPw) throws Exception;

    /** 이미 있는 아이디인지 */
    boolean existsId(String userId) throws Exception;

    /** 가입 (비밀번호는 여기서 해시로 바꿔 저장). 이미 있는 아이디면 IllegalStateException */
    void join(MemberVO vo, String rawPw) throws Exception;
}
