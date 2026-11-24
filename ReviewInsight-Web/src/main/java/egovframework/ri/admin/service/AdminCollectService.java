package egovframework.ri.admin.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;

import egovframework.ri.analysis.job.AnalysisJobService;

/**
 * 관리자 · 수집 현황 (frm_AdminCollect)
 *   - 숫자 카드 4개 (최근 24시간 요청 · 진행 중 · 실패 · 평균 걸린 시간)
 *   - 오늘 사용량 2줄 (수집한 리뷰 · Gemini 호출)
 *   - 요청 목록 (전체 / 진행 중 / 실패만), 실패 요청 다시 시도
 * 다시 시도는 관리자 이름으로 새 요청을 넣는다 (관리자의 하루 한도에 포함, 7일 재사용 규칙도 그대로).
 */
@Service("adminCollectService")
public class AdminCollectService {

    @Resource(name = "adminMapper")
    private AdminMapper mapper;

    @Resource(name = "analysisJobService")
    private AnalysisJobService jobService;

    /** ds_Stat: LABEL, VALUE_TXT, NOTE, HL_YN(빨강 강조) 4행 */
    public List<Map<String, Object>> stat() {
        Map<String, Object> s = mapper.selectCollectStat();
        int req = num(s.get("REQ_CNT")), reuse = num(s.get("REUSE_CNT")), run = num(s.get("RUN_CNT")),
            fail = num(s.get("FAIL_CNT")), done = num(s.get("DONE_CNT"));
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(row4("최근 24시간 요청", req + "건", "새 분석 " + (req - reuse) + " · 재사용 " + reuse, "N"));
        out.add(row4("진행 중", run + "건", run > 0 ? str(s.get("RUN_STEP")) : "지금 돌고 있는 분석 없음", "N"));
        out.add(row4("실패", fail + "건", fail > 0 ? "아래 목록에서 사유 확인" : "최근 24시간 실패 없음", fail > 0 ? "Y" : "N"));
        out.add(row4("평균 걸린 시간", done == 0 ? "-" : duration(num(s.get("AVG_SEC"))),
                done == 0 ? "끝난 새 분석 없음" : "새 분석 " + done + "건 기준 (요청 → 완료)", "N"));
        return out;
    }

    /**
     * ds_Use: LABEL, VALUE_TXT, NOTE, A, B, C 2행 (A·B·C = 막대 세 칸 비율용 숫자)
     *   1행 오늘 수집한 리뷰: A 유효, B 체험단, C 글 없음·중복
     *   2행 오늘 Gemini 호출: A 호출 수, B·C 0
     */
    public List<Map<String, Object>> todayUse() {
        Map<String, Object> u = mapper.selectTodayUse();
        int col = num(u.get("COLLECTED")), valid = num(u.get("VALID")), sp = num(u.get("SPONSOR")),
            rest = Math.max(0, col - valid - sp), calls = num(u.get("AI_CALLS")), jobs = num(u.get("JOB_CNT"));
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> a = row4("오늘 수집한 리뷰", String.format("%,d개 (유효 %,d개)", col, valid),
                String.format("유효 %,d · 체험단 %,d · 글 없음·중복 %,d", valid, sp, rest), "N");
        a.put("A", valid); a.put("B", sp); a.put("C", rest);
        out.add(a);
        Map<String, Object> b = row4("오늘 Gemini 호출", String.format("%,d회", calls),
                "새 분석 " + jobs + "건에서 보낸 질문 묶음 수", "N");
        b.put("A", calls); b.put("B", 0); b.put("C", 0);
        out.add(b);
        return out;
    }

    /**
     * ds_Job 목록
     *   ANALYSIS_SEQ, REQ_TIME, PRODUCT_NM, MALL_PRODUCT_ID, USER_ID, SAMPLE_TXT("200"),
     *   STATE_CD(RUN/DONE/REUSE/FAIL), STATE_TXT("진행 중 60%" / "완료" / "재사용" / "실패 · 수집"),
     *   DETAIL_TXT(단계·사유·걸린 시간), RESULT_YN(결과 보기), RETRY_YN(다시 시도)
     */
    public List<Map<String, Object>> jobs(String filter) {
        String f = "RUN".equals(filter) || "FAIL".equals(filter) ? filter : "ALL";
        String[] stage = {"접수", "수집", "정제", "AI", "저장"};
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> h : mapper.selectJobs(f)) {
            String st = str(h.get("STATUS_CD"));
            boolean reused = num(h.get("REUSED_SEQ")) > 0;
            String code, txt, detail;
            if ("FAILED".equals(st)) {
                code = "FAIL";
                txt = "실패 · " + stage[Math.min(4, AnalysisJobService.failedAt(h))];
                detail = str(h.get("ERROR_MSG")).isEmpty() ? "사유 기록 없음" : str(h.get("ERROR_MSG"));
            } else if ("DONE".equals(st) && reused) {
                code = "REUSE";
                txt = "재사용";
                detail = str(h.get("REUSED_DT")).isEmpty() ? "최근 결과 재사용" : str(h.get("REUSED_DT")) + " 결과 재사용";
            } else if ("DONE".equals(st)) {
                code = "DONE";
                txt = "완료";
                int sec = num(h.get("ELAPSED_SEC"));
                detail = "유효 " + Math.max(0, num(h.get("VALID_CNT"))) + "개" + (sec >= 0 ? " · " + duration(sec) : "");
            } else {
                code = "RUN";
                txt = "진행 중 " + num(h.get("PROGRESS_PCT")) + "%";
                int total = num(h.get("AI_CALL_TOTAL"));
                detail = "ANALYZING".equals(st) && total > 0
                        ? "AI 분석 " + num(h.get("AI_CALL_DONE")) + " / " + total + "묶음" : str(h.get("STEP_TXT"));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ANALYSIS_SEQ", String.valueOf(num(h.get("ANALYSIS_SEQ"))));
            m.put("REQ_TIME", str(h.get("REQ_TIME")));
            m.put("PRODUCT_NM", str(h.get("PRODUCT_NM")));
            m.put("MALL_PRODUCT_ID", str(h.get("MALL_PRODUCT_ID")));
            m.put("USER_ID", str(h.get("USER_ID")));
            m.put("SAMPLE_TXT", String.valueOf(num(h.get("REQ_SAMPLE_CNT"))));
            m.put("STATE_CD", code);
            m.put("STATE_TXT", txt);
            m.put("DETAIL_TXT", detail);
            m.put("RESULT_YN", "DONE".equals(code) || "REUSE".equals(code) ? "Y" : "N");
            m.put("RETRY_YN", "FAIL".equals(code) ? "Y" : "N");
            out.add(m);
        }
        return out;
    }

    /** 실패한 요청을 같은 주소·리뷰 수로 다시 요청한다. 새 분석 번호를 돌려준다 */
    public long retry(String adminId, long analysisSeq) {
        Map<String, Object> h = mapper.selectJobForRetry(analysisSeq);
        if (h == null) throw new IllegalStateException("없는 요청이에요.");
        if (!"FAILED".equals(h.get("STATUS_CD"))) throw new IllegalStateException("실패한 요청만 다시 시도할 수 있어요.");
        return jobService.request(adminId, str(h.get("PRODUCT_URL")), num(h.get("REQ_SAMPLE_CNT")));
    }

    private static String duration(int sec) {
        if (sec < 60) return sec + "초";
        return (sec / 60) + "분 " + (sec % 60) + "초";
    }

    private static Map<String, Object> row4(String label, String value, String note, String hl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("LABEL", label);
        m.put("VALUE_TXT", value);
        m.put("NOTE", note);
        m.put("HL_YN", hl);
        return m;
    }

    private static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
