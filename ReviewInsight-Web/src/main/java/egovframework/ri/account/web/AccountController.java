package egovframework.ri.account.web;

import java.util.List;
import java.util.Map;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.account.service.AccountService;
import egovframework.ri.analysis.web.AnalysisJobController;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;

/**
 * 내 계정 (frm_MyAccount)
 *   /member/selectMyAccount.do            → ds_MyInfo(JOIN_DT), ds_Usage(LABEL, VALUE_TXT, PCT, NOTE)
 *   /member/changePw.do  ds_PwIn(CUR_PW, NEW_PW) → 성공 / ErrorCode -1
 * 비밀번호를 바꾸는 회원은 화면이 보낸 USER_ID 가 아니라 로그인한 회원으로 정한다.
 */
@Controller
public class AccountController {

    @Resource(name = "accountService")
    private AccountService accountService;

    @Resource(name = "analysisJobController")
    private AnalysisJobController login;

    @RequestMapping("/member/selectMyAccount.do")
    public void select(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            String userId = login.loginUser(request, NexacroRequest.parse(request));
            out.dataset("ds_MyInfo", List.of("JOIN_DT"), List.of(), List.of(accountService.myInfo(userId)));
            out.dataset("ds_Usage", List.of("LABEL", "VALUE_TXT", "PCT", "NOTE"), List.of("PCT"), accountService.usage(userId));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("계정 정보를 불러오지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/member/changePw.do")
    public void changePw(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = login.loginUser(request, req);
            Map<String, String> in = req.firstRow("ds_PwIn");
            accountService.changePw(userId, nvl(in == null ? null : in.get("CUR_PW")), nvl(in == null ? null : in.get("NEW_PW")));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("비밀번호를 바꾸지 못했어요.");
        }
        out.write(response);
    }

    private static String nvl(String s) { return s == null ? "" : s; }
}
