package egovframework.ri.admin.web;

import java.util.List;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.admin.service.AdminCollectService;
import egovframework.ri.admin.service.AdminService;
import egovframework.ri.analysis.web.AnalysisJobController;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;

/**
 * 관리자 · 회원 관리 (frm_AdminMember). 모든 요청은 로그인한 회원이 ADMIN 인지 먼저 확인한다.
 *   /admin/selectMembers.do  keyword               → ds_Stat(4행), ds_Member
 *   /admin/saveRoles.do      ds_Save(USER_ID, ROLE_CD) → 성공 메시지는 콜백의 errorMsg
 *   /admin/setUseYn.do       targetId, useYn(Y/N)
 *   /admin/resetLimit.do     targetId
 * 관리자 · 수집 현황 (frm_AdminCollect)
 *   /admin/selectCollect.do  filter(ALL/RUN/FAIL)  → ds_Stat(4행), ds_Use(2행), ds_Job
 *   /admin/retryJob.do       analysisSeq           → 실패 요청을 같은 주소·리뷰 수로 다시 요청
 */
@Controller
public class AdminController {

    static final List<String> MEMBER_COLS = List.of("USER_ID", "USER_NM", "ROLE_CD", "TODAY_TXT", "LIMIT_YN",
            "TOTAL_TXT", "LAST_LOGIN_TXT", "USE_YN", "STATE_TXT", "SELF_YN");

    static final List<String> JOB_COLS = List.of("ANALYSIS_SEQ", "REQ_TIME", "PRODUCT_NM", "MALL_PRODUCT_ID", "USER_ID",
            "SAMPLE_TXT", "STATE_CD", "STATE_TXT", "DETAIL_TXT", "RESULT_YN", "RETRY_YN");

    @Resource(name = "adminService")
    private AdminService adminService;

    @Resource(name = "adminCollectService")
    private AdminCollectService collectService;

    @Resource(name = "analysisJobController")
    private AnalysisJobController login;

    /** 로그인 + 관리자 확인 → 관리자 아이디 */
    private String admin(HttpServletRequest request, NexacroRequest req) {
        String id = login.loginUser(request, req);
        adminService.checkAdmin(id);
        return id;
    }

    @RequestMapping("/admin/selectMembers.do")
    public void selectMembers(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String adminId = admin(request, req);
            out.dataset("ds_Stat", List.of("LABEL", "VALUE_TXT", "NOTE", "HL_YN"), List.of(), adminService.memberStat());
            out.dataset("ds_Member", MEMBER_COLS, List.of(), adminService.members(adminId, req.param("keyword")));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("회원 목록을 불러오지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/admin/saveRoles.do")
    public void saveRoles(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String adminId = admin(request, req);
            int n = adminService.saveRoles(adminId, req.rows("ds_Save"));
            out.ok(n == 0 ? "바뀐 권한이 없어요." : "회원 " + n + "명의 권한을 바꿨어요.");
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("권한을 저장하지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/admin/setUseYn.do")
    public void setUseYn(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String adminId = admin(request, req);
            adminService.setUseYn(adminId, req.param("targetId").trim(), req.param("useYn").trim());
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("회원 상태를 바꾸지 못했어요.");
        }
        out.write(response);
    }

    // ================================================================== 수집 현황

    @RequestMapping("/admin/selectCollect.do")
    public void selectCollect(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            admin(request, req);
            out.dataset("ds_Stat", List.of("LABEL", "VALUE_TXT", "NOTE", "HL_YN"), List.of(), collectService.stat());
            out.dataset("ds_Use", List.of("LABEL", "VALUE_TXT", "NOTE", "HL_YN", "A", "B", "C"), List.of("A", "B", "C"),
                    collectService.todayUse());
            out.dataset("ds_Job", JOB_COLS, List.of(), collectService.jobs(req.param("filter")));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("수집 현황을 불러오지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/admin/retryJob.do")
    public void retryJob(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String adminId = admin(request, req);
            long seq;
            try { seq = Long.parseLong(req.param("analysisSeq").trim()); }
            catch (NumberFormatException e) { throw new IllegalStateException("요청 번호가 올바르지 않아요."); }
            long newSeq = collectService.retry(adminId, seq);
            out.ok("다시 요청했어요. (새 요청 번호 " + newSeq + ")");
        } catch (IllegalStateException | IllegalArgumentException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("다시 요청하지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/admin/resetLimit.do")
    public void resetLimit(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            admin(request, req);
            adminService.resetLimit(req.param("targetId").trim());
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("한도를 초기화하지 못했어요.");
        }
        out.write(response);
    }
}
