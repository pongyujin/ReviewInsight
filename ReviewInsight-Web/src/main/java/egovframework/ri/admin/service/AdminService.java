package egovframework.ri.admin.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import egovframework.ri.analysis.job.AnalysisJobService;

/**
 * 관리자 · 회원 관리 (frm_AdminMember)
 *   - 숫자 카드 4개, 회원 목록
 *   - 권한 변경 (모아서 저장), 정지 / 정지 풀기, 오늘 한도 초기화 (바로 반영)
 * 관리자 본인의 권한·정지는 바꿀 수 없다 (관리자가 0명이 되는 것도 이걸로 막힘).
 */
@Service("adminService")
public class AdminService {

    @Resource(name = "adminMapper")
    private AdminMapper mapper;

    /** 관리자가 아니면 화면에 보일 메시지로 예외 */
    public void checkAdmin(String userId) {
        if (!"ADMIN".equals(mapper.selectRole(userId)))
            throw new IllegalStateException("관리자만 쓸 수 있는 화면이에요.");
    }

    /** ds_Stat: LABEL, VALUE_TXT, NOTE, HL_YN 4행 */
    public List<Map<String, Object>> memberStat() {
        Map<String, Object> s = mapper.selectMemberStat();
        int limit = AnalysisJobService.DAILY_LIMIT;
        int full = 0;
        for (Map<String, Object> r : mapper.selectMembers(null))
            if ("Y".equals(r.get("USE_YN")) && num(r.get("TODAY_CNT")) >= limit) full++;

        List<Map<String, Object>> out = new ArrayList<>();
        out.add(stat("전체 회원", num(s.get("TOTAL_CNT")) + "명",
                "관리자 " + num(s.get("ADMIN_CNT")) + " · 정지 " + num(s.get("STOP_CNT")), "N"));
        out.add(stat("오늘 로그인", num(s.get("LOGIN_CNT")) + "명", "오늘 한 번 이상 로그인", "N"));
        out.add(stat("오늘 분석 요청", num(s.get("REQ_CNT")) + "건",
                num(s.get("REUSE_CNT")) > 0 ? "재사용 " + num(s.get("REUSE_CNT")) + "건 포함" : "재사용 없음", "N"));
        out.add(stat("오늘 한도(" + limit + "회) 다 쓴 회원", full + "명", "요청 수가 보라색으로 보여요", full > 0 ? "Y" : "N"));
        return out;
    }

    /**
     * ds_Member 목록
     *   USER_ID, USER_NM, ROLE_CD, TODAY_TXT("3 / 10"), LIMIT_YN(한도 다 씀), TOTAL_TXT("24건"),
     *   LAST_LOGIN_TXT, USE_YN, STATE_TXT("사용"/"정지"), SELF_YN(관리자 본인)
     */
    public List<Map<String, Object>> members(String adminId, String keyword) {
        int limit = AnalysisJobService.DAILY_LIMIT;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : mapper.selectMembers(keyword == null ? null : keyword.trim())) {
            int today = num(r.get("TODAY_CNT"));
            String id = str(r.get("USER_ID"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("USER_ID", id);
            m.put("USER_NM", str(r.get("USER_NM")));
            m.put("ROLE_CD", str(r.get("ROLE_CD")));
            m.put("TODAY_TXT", today + " / " + limit);
            m.put("LIMIT_YN", today >= limit ? "Y" : "N");
            m.put("TOTAL_TXT", num(r.get("TOTAL_CNT")) + "건");
            m.put("LAST_LOGIN_TXT", str(r.get("LAST_LOGIN_DT")).isEmpty() ? "-" : str(r.get("LAST_LOGIN_DT")));
            m.put("USE_YN", str(r.get("USE_YN")));
            m.put("STATE_TXT", "Y".equals(r.get("USE_YN")) ? "사용" : "정지");
            m.put("SELF_YN", id.equals(adminId) ? "Y" : "N");
            out.add(m);
        }
        return out;
    }

    /** 권한 변경 저장. rows = 화면이 보낸 (USER_ID, ROLE_CD). 바뀐 수를 돌려준다 */
    @Transactional
    public int saveRoles(String adminId, List<Map<String, String>> rows) {
        int changed = 0;
        for (Map<String, String> r : rows) {
            String id = str(r.get("USER_ID")), role = str(r.get("ROLE_CD"));
            if (id.isEmpty() || "system".equals(id)) continue;
            if (!"ADMIN".equals(role) && !"USER".equals(role))
                throw new IllegalStateException("권한 값이 올바르지 않아요: " + role);
            if (id.equals(adminId)) {
                if (!"ADMIN".equals(role)) throw new IllegalStateException("내 권한은 바꿀 수 없어요.");
                continue;
            }
            changed += mapper.updateRole(id, role);
        }
        return changed;
    }

    /** 정지(N) / 정지 풀기(Y) */
    public void setUseYn(String adminId, String targetId, String useYn) {
        if (!"Y".equals(useYn) && !"N".equals(useYn)) throw new IllegalStateException("상태 값이 올바르지 않아요.");
        if (targetId.equals(adminId)) throw new IllegalStateException("내 계정은 정지할 수 없어요.");
        if ("system".equals(targetId)) throw new IllegalStateException("내부용 계정은 바꿀 수 없어요.");
        if (mapper.updateUseYn(targetId, useYn) == 0) throw new IllegalStateException("없는 회원이에요.");
    }

    /** 오늘 한도 초기화: 지금부터 다시 하루 한도만큼 요청할 수 있다 (기록은 지우지 않음) */
    public void resetLimit(String targetId) {
        if (mapper.updateLimitReset(targetId) == 0) throw new IllegalStateException("없는 회원이에요.");
    }

    private static Map<String, Object> stat(String label, String value, String note, String hl) {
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
