package egovframework.ri.member.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;
import egovframework.ri.member.service.MemberService;
import egovframework.ri.member.service.MemberVO;

/**
 * 로그인·회원가입 (frm_Login, frm_Signup)
 *
 *   /member/login.do    ds_LoginIn(USER_ID, USER_PW)        → ds_User(USER_ID, USER_NM, ROLE_CD, STATE_CD)
 *   /member/checkId.do  userId                               → ds_Check(EXIST_YN)
 *   /member/join.do     ds_JoinIn(USER_ID, USER_NM, USER_PW) → 성공 / ErrorCode -1
 *   /member/logout.do   세션 종료
 *
 * 입력값 규칙은 화면과 똑같이 서버에서도 한 번 더 검사한다 (화면 검사는 우회할 수 있으므로).
 */
@Controller
public class MemberController {

    /** 세션에 로그인 회원을 넣어 두는 이름 (다른 컨트롤러에서도 이 이름으로 꺼냄) */
    public static final String LOGIN_USER = "loginUser";

    @Resource(name = "memberService")
    private MemberService memberService;

    @RequestMapping("/member/login.do")
    public void login(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            Map<String, String> in = NexacroRequest.parse(request).firstRow("ds_LoginIn");
            MemberVO m = memberService.login(trim(in.get("USER_ID")), nvl(in.get("USER_PW")));

            // 실패하면 빈 ds_User 를 보낸다 → 화면이 "아이디 또는 비밀번호가 맞지 않아요" 표시
            List<String> cols = List.of("USER_ID", "USER_NM", "ROLE_CD", "STATE_CD");
            if (m == null) {
                out.dataset("ds_User", cols, List.of(), List.of());
            } else {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("USER_ID", m.getUserId());
                row.put("USER_NM", m.getUserNm());
                row.put("ROLE_CD", m.getUserRole());
                row.put("STATE_CD", "Y".equals(m.getUseYn()) ? "USE" : "STOP");   // 화면 기존 코드값에 맞춤
                out.dataset("ds_User", cols, List.of(), List.of(row));

                if ("Y".equals(m.getUseYn())) {
                    HttpSession old = request.getSession(false);
                    if (old != null) old.invalidate();             // 로그인할 때 세션을 새로 만든다 (세션 고정 공격 방지)
                    request.getSession(true).setAttribute(LOGIN_USER, m);
                }
            }
        } catch (Exception e) {
            out.error("로그인 중 오류가 발생했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/member/checkId.do")
    public void checkId(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            String id = trim(NexacroRequest.parse(request).param("userId"));
            if (!validId(id)) {
                out.error("아이디는 영문 · 숫자 4~20자로 만들어 주세요.");
            } else {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("EXIST_YN", memberService.existsId(id) ? "Y" : "N");
                out.dataset("ds_Check", List.of(row));
            }
        } catch (Exception e) {
            out.error("아이디 확인 중 오류가 발생했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/member/join.do")
    public void join(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            Map<String, String> in = NexacroRequest.parse(request).firstRow("ds_JoinIn");
            String id = trim(in.get("USER_ID")), nm = trim(in.get("USER_NM")), pw = nvl(in.get("USER_PW"));

            if (!validId(id))        out.error("아이디는 영문 · 숫자 4~20자로 만들어 주세요.");
            else if (nm.isEmpty() || nm.length() > 50) out.error("이름을 확인해 주세요.");
            else if (!validPw(pw))   out.error("비밀번호는 8자 이상, 영문과 숫자를 모두 넣어 주세요.");
            else {
                MemberVO vo = new MemberVO();
                vo.setUserId(id);
                vo.setUserNm(nm);
                memberService.join(vo, pw);
            }
        } catch (IllegalStateException e) {
            out.error(e.getMessage());                  // 이미 있는 아이디
        } catch (Exception e) {
            out.error("가입 중 오류가 발생했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/member/logout.do")
    public void logout(HttpServletRequest request, HttpServletResponse response) throws Exception {
        HttpSession s = request.getSession(false);
        if (s != null) s.invalidate();
        new NexacroXml().write(response);
    }

    // 화면(frm_Signup)과 같은 규칙
    private static boolean validId(String id) { return id.matches("^[A-Za-z0-9]{4,20}$"); }
    private static boolean validPw(String pw) { return pw.length() >= 8 && pw.length() <= 100 && pw.matches(".*[A-Za-z].*") && pw.matches(".*[0-9].*"); }
    private static String nvl(String s) { return s == null ? "" : s; }
    private static String trim(String s) { return nvl(s).trim(); }
}
