package egovframework.ri.dashboard.service.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;

import egovframework.ri.analysis.job.AnalysisJobService;
import egovframework.ri.dashboard.service.DashboardService;
import egovframework.ri.watch.service.WatchService;

/**
 * 대시보드. 화면 Dataset 컬럼 이름에 맞춰 행을 만든다.
 * 비율(%) 대신 "몇 개 리뷰 중 몇 개" 로 보여 준다 (분석 결과 화면과 같은 원칙).
 */
@Service("dashboardService")
public class DashboardServiceImpl implements DashboardService {

    @Resource(name = "dashboardMapper")
    private DashboardMapper mapper;

    @Resource(name = "watchService")
    private WatchService watchService;

    /** ds_Stat: LABEL, VALUE, NOTE 4행 */
    @Override
    public List<Map<String, Object>> selectStats(String userId) {
        Map<String, Object> c = mapper.selectCounts(userId);
        int today = num(c.get("TODAY_CNT"));
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(stat("분석된 상품", num(c.get("PRODUCT_CNT")) + "개", "전체 회원"));
        out.add(stat("내 분석 요청", num(c.get("MY_REQ_CNT")) + "회", "지금까지"));
        out.add(stat("오늘 남은 요청", Math.max(0, AnalysisJobService.DAILY_LIMIT - today) + "회",
                "하루 " + AnalysisJobService.DAILY_LIMIT + "회"));
        out.add(stat("진행 중인 분석", num(c.get("RUNNING_CNT")) + "개", ""));
        return out;
    }

    /** ds_Recent: PRODUCT_ID, PRODUCT_NM, REVIEW_CNT, POS_RATE, MAIN_ISSUE, ANALYZED_DT */
    @Override
    public List<Map<String, Object>> selectRecent() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : mapper.selectRecentProducts()) {
            int valid = num(r.get("VALID_CNT"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("PRODUCT_ID", str(r.get("PRODUCT_ID")));
            m.put("PRODUCT_NM", str(r.get("PRODUCT_NM")));
            m.put("REVIEW_CNT", "유효 " + valid + "개");
            m.put("POS_RATE", num(r.get("POSITIVE_CNT")) + " / " + valid + "개");   // 컬럼 이름은 예전 그대로, 값은 개수
            m.put("MAIN_ISSUE", str(r.get("MAIN_ISSUE")));
            m.put("ANALYZED_DT", str(r.get("ANALYZED_DT")));
            out.add(m);
        }
        return out;
    }

    /** ds_Activity: MSG, TIME_TXT, PRODUCT_ID, STATUS_CD (오른쪽 좁은 칸이라 상품명은 줄여서) */
    @Override
    public List<Map<String, Object>> selectActivity(String userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : mapper.selectMyActivity(userId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            String nm = str(r.get("PRODUCT_NM"));
            if (nm.length() > 12) nm = nm.substring(0, 12) + "…";
            m.put("MSG", nm + " · " + AnalysisJobService.stateText(r));
            m.put("TIME_TXT", str(r.get("TIME_TXT")));
            m.put("PRODUCT_ID", str(r.get("PRODUCT_ID")));
            m.put("STATUS_CD", str(r.get("STATUS_CD")));
            out.add(m);
        }
        return out;
    }

    /** ds_Watch: 비교 목록 화면과 같은 값 (POS_RATE = "만족 리뷰 / 유효 리뷰") */
    @Override
    public List<Map<String, Object>> selectWatch(String userId) {
        return watchService.selectList(userId);
    }

    private static Map<String, Object> stat(String label, String value, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("LABEL", label);
        m.put("VALUE", value);
        m.put("NOTE", note);
        return m;
    }

    private static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
