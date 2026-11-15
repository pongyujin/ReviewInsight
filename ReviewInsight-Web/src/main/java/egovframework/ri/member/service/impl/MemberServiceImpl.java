package egovframework.ri.member.service.impl;

import javax.annotation.Resource;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import egovframework.ri.member.service.MemberService;
import egovframework.ri.member.service.MemberVO;

@Service("memberService")
public class MemberServiceImpl implements MemberService {

    @Resource(name = "memberMapper")
    private MemberMapper memberMapper;

    /**
     * 비밀번호는 BCrypt 로 저장한다.
     *  - 같은 비밀번호라도 저장될 때마다 값이 달라서(소금값) DB 가 유출돼도 원래 비밀번호를 알기 어렵다.
     *  - 비교는 matches(입력값, 저장값) 로만 한다.
     */
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    @Override
    public MemberVO login(String userId, String rawPw) throws Exception {
        MemberVO m = memberMapper.selectMember(userId);
        // 아이디가 없거나 비밀번호가 틀리면 똑같이 null (어느 쪽이 틀렸는지 알려 주지 않음)
        if (m == null || !encoder.matches(rawPw, m.getUserPw())) return null;
        if ("Y".equals(m.getUseYn())) memberMapper.updateLastLogin(userId);
        m.setUserPw(null);   // 해시도 밖으로 내보내지 않음
        return m;
    }

    @Override
    public boolean existsId(String userId) throws Exception {
        return memberMapper.countMember(userId) > 0;
    }

    @Override
    @Transactional
    public void join(MemberVO vo, String rawPw) throws Exception {
        if (existsId(vo.getUserId())) throw new IllegalStateException("이미 쓰고 있는 아이디예요.");
        vo.setUserPw(encoder.encode(rawPw));
        vo.setUserRole("USER");        // 가입은 항상 일반 회원 (관리자는 DB 에서 직접 지정)
        memberMapper.insertMember(vo);
    }
}
