package egovframework.ri.analysis.web;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.analysis.job.AnalysisJobService;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;
import egovframework.ri.member.service.MemberVO;
import egovframework.ri.member.web.MemberController;

/**
 * 새 상품 분석 화면(frm_NewAnalysis)
 *   /analysis/requestAnalysis.do  ds_AnalyzeIn(PRODUCT_URL, SAMPLE_SIZE) → ds_Request
 *   /analysis/selectStatus.do     reqId(없으면 최근 요청) → ds_Request, ds_Step, ds_Count, ds_Hist
 */
@Controller("analysisJobController")
public class AnalysisJobController {

    @Resource(name = "analysisJobService")
    private AnalysisJobService jobService;

    private static final List<String> REQ_COLS = List.of("REQ_ID", "PRODUCT_ID", "PRODUCT_NM", "STATUS", "PROGRESS", "ERROR_MSG");
    private static final List<String> HIST_COLS = List.of("REQ_ID", "PRODUCT_ID", "PRODUCT_NM", "REQ_TIME", "STATE");

    @RequestMapping("/analysis/requestAnalysis.do")
    public void request(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = loginUser(request, req);
            Map<String, String> in = req.firstRow("ds_AnalyzeIn");
            int size;
            try { size = Integer.parseInt(nvl(in.get("SAMPLE_SIZE")).trim()); } catch (NumberFormatException e) { size = 100; }
            long seq = jobService.request(userId, nvl(in.get("PRODUCT_URL")), size);
            out.dataset("ds_Request", REQ_COLS, List.of("PROGRESS"), List.of(reqRow(jobService.history(userId, seq))));
        } catch (IllegalArgumentException | IllegalStateException e) {
            out.error(e.getMessage());                     // 화면에 그대로 보여 줄 안내 문구
        } catch (Exception e) {
            e.printStackTrace();
            out.error("분석 요청 중 오류가 발생했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/analysis/selectStatus.do")
    public void status(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = loginUser(request, req);
            Long seq = null;
            String r = nvl(req.param("reqId")).trim();
            if (r.matches("\\d+")) seq = Long.parseLong(r);

            Map<String, Object> h = jobService.history(userId, seq);
            List<Map<String, Object>> reqRows = new ArrayList<>(), steps = new ArrayList<>(), counts = new ArrayList<>();
            if (h != null) {
                reqRows.add(reqRow(h));
                steps = AnalysisJobService.steps(h);
                counts = AnalysisJobService.counts(h);
            }
            List<Map<String, Object>> hist = new ArrayList<>();
            for (Map<String, Object> m : jobService.myHistory(userId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("REQ_ID", String.valueOf(m.get("ANALYSIS_SEQ")));
                row.put("PRODUCT_ID", String.valueOf(m.get("MALL_PRODUCT_ID")));
                row.put("PRODUCT_NM", String.valueOf(m.get("PRODUCT_NM")));
                row.put("REQ_TIME", String.valueOf(m.get("REQ_TIME")));
                row.put("STATE", AnalysisJobService.stateText(m));
                hist.add(row);
            }
            out.dataset("ds_Request", REQ_COLS, List.of("PROGRESS"), reqRows);
            out.dataset("ds_Step", List.of("NAME", "DESC_TXT", "STATE_TXT", "KIND"), List.of(), steps);
            out.dataset("ds_Count", List.of("LABEL", "VALUE"), List.of(), counts);
            out.dataset("ds_Hist", HIST_COLS, List.of(), hist);
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("진행 상태를 불러오지 못했어요.");
        }
        out.write(response);
    }

    private static Map<String, Object> reqRow(Map<String, Object> h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("REQ_ID", String.valueOf(h.get("ANALYSIS_SEQ")));
        m.put("PRODUCT_ID", String.valueOf(h.get("MALL_PRODUCT_ID")));
        m.put("PRODUCT_NM", String.valueOf(h.get("PRODUCT_NM")));
        m.put("STATUS", String.valueOf(h.get("STATUS_CD")));
        m.put("PROGRESS", h.get("PROGRESS_PCT") instanceof Number ? ((Number) h.get("PROGRESS_PCT")).intValue() : 0);
        m.put("ERROR_MSG", String.valueOf(h.get("ERROR_MSG")));
        return m;
    }

    /**
     * 로그인한 회원 아이디.
     * 세션이 있으면 세션 값을 쓴다. 넥사크로 실행기가 다른 주소(127.0.0.1:4098)에서 서버를 부를 때
     * 세션 쿠키가 안 따라오는 경우가 있어, 그때만 화면이 보낸 userId 를 회원 테이블에서 확인해 쓴다.
     * (실서비스라면 토큰 인증으로 바꿔야 하는 부분)
     */
    public String loginUser(HttpServletRequest request, NexacroRequest req) {
        HttpSession s = request.getSession(false);
        Object u = s == null ? null : s.getAttribute(MemberController.LOGIN_USER);
        if (u instanceof MemberVO) {
            String sid = ((MemberVO) u).getUserId();
            if (jobService.userExists(sid)) return sid;       // 로그인 뒤 관리자가 정지했으면 여기서 막힘
            s.invalidate();
            throw new IllegalStateException("사용이 정지된 계정이에요. 관리자에게 문의해 주세요.");
        }
        String id = nvl(req.param("userId")).trim();
        if (jobService.userExists(id)) return id;
        throw new IllegalStateException("로그인이 필요해요. 다시 로그인해 주세요.");
    }

    private static String nvl(String s) { return s == null ? "" : s; }
}
