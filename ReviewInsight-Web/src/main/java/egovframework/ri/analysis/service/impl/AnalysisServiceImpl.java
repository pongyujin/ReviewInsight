package egovframework.ri.analysis.service.impl;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;

import egovframework.ri.analysis.service.AnalysisService;

/**
 * 분석 결과를 MariaDB 에서 읽어 넥사크로 화면용 행으로 바꾼다.
 *   ANALYSIS_RESULTS  → ds_Screen (한 줄 판단·만족 수·고장 요약)
 *   ANALYSIS_ITEMS    → ds_Item   (아쉬운 점·좋은 점)
 *   ANALYSIS_EVIDENCE → ds_Evid   (항목을 눌렀을 때 근거 리뷰의 별점·작성일 + 근거 구절. 원문은 저장 안 함)
 *
 * productId = 쇼핑몰 상품번호 (PRODUCTS.MALL_PRODUCT_ID). 그 상품의 가장 최근 완료된 분석을 보여 준다.
 * 데모 데이터는 db/seed.sql 로 넣는다.
 */
@Service("analysisService")
public class AnalysisServiceImpl implements AnalysisService {

    @Resource(name = "analysisMapper")
    private AnalysisMapper analysisMapper;

    /** 분석 번호 찾기. 없으면 화면에 보일 메시지로 예외 */
    private long analysisSeq(String productId) {
        Long seq = analysisMapper.selectLatestAnalysisSeq(productId);
        if (seq == null) throw new IllegalStateException("이 상품의 분석 결과가 아직 없어요.");
        return seq;
    }

    // ------------------------------------------------------------------ 화면 한 장
    @Override
    public Map<String, Object> selectScreen(String productId) throws Exception {
        Map<String, Object> r = analysisMapper.selectScreen(analysisSeq(productId));
        String url = str(r.get("PRODUCT_URL"));
        String mall = url.contains("coupang.com") ? "쿠팡" : url.contains("naver.com") ? "네이버" : "";

        Map<String, Object> m = new LinkedHashMap<>();       // 컬럼 이름·순서 = 넥사크로 ds_Screen
        m.put("PRODUCT_NM", str(r.get("PRODUCT_NM")));
        m.put("META_TXT", (mall.isEmpty() ? "" : mall + " ") + "상품 " + str(r.get("MALL_PRODUCT_ID")) + " · "
                + str(r.get("DONE_TXT")) + " 분석 · 실구매 리뷰 " + str(r.get("SAT_TOTAL")) + "개를 AI가 읽고 정리했어요");
        for (String c : new String[] { "STRENGTH", "TRADEOFF", "WARNING", "SAT_CNT", "SAT_TOTAL", "FAIL_CNT",
                "FAIL_TYPE", "FAIL_PERIOD", "FAIL_Q1", "FAIL_Q1_STAR", "FAIL_Q2", "FAIL_Q2_STAR", "FOOTER" })
            m.put(c, str(r.get(c)));                          // ds_Screen 은 전부 string 컬럼
        m.put("PRODUCT_URL", url);                            // 팝업의 "원문 보기" 링크
        m.put("AVG_STAR", r.get("AVG_STAR") == null ? "-" : str(r.get("AVG_STAR")));
        m.put("FAIL_LEVEL", failLevel(num(r.get("FAIL_CNT")), num(r.get("SAT_TOTAL"))));
        putTrend(m, r);
        return m;
    }

    /**
     * 고장 정도 한 단어 (결과 화면 배지·고장 칸). 한 줄 판단과 같은 기준 (ReviewAnalyzer 의 failRule)
     *   0개 → "없어요" / 5% 미만 → "드물어요" / 10% 미만 → "가끔 있어요" / 그 이상 → "적지 않아요"
     */
    static String failLevel(int fail, int total) {
        if (fail <= 0) return "없어요";
        double rate = total > 0 ? (double) fail / total : 1;
        if (rate < 0.05) return "드물어요";
        if (rate < 0.10) return "가끔 있어요";
        return "적지 않아요";
    }

    /** 최근 변화 비교에 필요한 최소 리뷰 수 (양쪽 모두) */
    private static final int TREND_MIN = 10;

    /**
     * 최근 변화 (최근 3개월 vs 그 전). 숫자는 분석할 때 저장한 값, 문구는 여기서 코드가 정한다.
     *   TREND_TXT  : 한 줄 문구. 비교할 수 없으면 이유를 적는다
     *   TREND_FLAG : UP_FAIL / DOWN_FAIL / UP_SAT / DOWN_SAT / SAME / FEW / NONE (화면 색 고르기용)
     *   TREND_OLD_* / TREND_NEW_* : "43 / 48개" 처럼 화면에 그대로 쓰는 글자
     * 고장 비율 차이를 먼저 보고, 3%p 안이면 만족 비율 차이를 본다. 둘 다 3%p 안이면 "비슷해요".
     */
    private static void putTrend(Map<String, Object> m, Map<String, Object> r) {
        String txt, flag;
        String oldSat = "", oldFail = "", newSat = "", newFail = "", oldCnt = "", newCnt = "";
        if (r.get("RECENT_CNT") == null || r.get("OLD_CNT") == null) {
            flag = "NONE";
            txt = "이 결과는 최근 변화 기능 전에 분석했어요. 다시 분석하면 보여요.";
        } else {
            int nc = num(r.get("RECENT_CNT")), np = num(r.get("RECENT_POS_CNT")), nf = num(r.get("RECENT_FAIL_CNT"));
            int oc = num(r.get("OLD_CNT")),    op = num(r.get("OLD_POS_CNT")),    of = num(r.get("OLD_FAIL_CNT"));
            newCnt = String.valueOf(nc);
            oldCnt = String.valueOf(oc);
            newSat = np + " / " + nc + "개";
            newFail = nf + " / " + nc + "개";
            oldSat = op + " / " + oc + "개";
            oldFail = of + " / " + oc + "개";
            if (nc < TREND_MIN || oc < TREND_MIN) {
                flag = "FEW";
                txt = "최근 3개월 리뷰 " + nc + "개, 그 전 " + oc + "개라 비교하기엔 적어요.";
            } else {
                double failDiff = 100.0 * nf / nc - 100.0 * of / oc;
                double satDiff = 100.0 * np / nc - 100.0 * op / oc;
                if (failDiff > 3)       { flag = "UP_FAIL";   txt = "최근 리뷰에서 고장 언급이 늘었어요"; }
                else if (failDiff < -3) { flag = "DOWN_FAIL"; txt = "최근 리뷰에서 고장 언급이 줄었어요"; }
                else if (satDiff < -3)  { flag = "DOWN_SAT";  txt = "최근 리뷰에서 만족이 줄었어요"; }
                else if (satDiff > 3)   { flag = "UP_SAT";    txt = "최근 리뷰에서 만족이 늘었어요"; }
                else                    { flag = "SAME";      txt = "최근 리뷰도 그 전과 비슷해요"; }
            }
        }
        m.put("TREND_TXT", txt);
        m.put("TREND_FLAG", flag);
        m.put("TREND_OLD_CNT", oldCnt);
        m.put("TREND_OLD_SAT", oldSat);
        m.put("TREND_OLD_FAIL", oldFail);
        m.put("TREND_NEW_CNT", newCnt);
        m.put("TREND_NEW_SAT", newSat);
        m.put("TREND_NEW_FAIL", newFail);
    }

    // ------------------------------------------------------------------ 아쉬운 점 · 좋은 점
    @Override
    public List<Map<String, Object>> selectItems(String productId) throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : analysisMapper.selectItems(analysisSeq(productId))) {
            Map<String, Object> m = new LinkedHashMap<>();   // 컬럼 이름·순서 = ds_Item
            m.put("KIND", str(r.get("KIND")));
            m.put("LABEL", str(r.get("LABEL")));
            m.put("MENTIONS", num(r.get("MENTIONS")));
            m.put("QUOTE", str(r.get("QUOTE")));
            m.put("QUOTE_STAR", num(r.get("QUOTE_STAR")));
            m.put("CONFLICT", str(r.get("CONFLICT")));
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------------ 원문 팝업
    @Override
    public List<Map<String, Object>> selectEvidence(String productId, String itemKey) throws Exception {
        String kind, label = "";
        if ("FAIL".equals(itemKey)) {
            kind = "FAIL";
        } else if (itemKey != null && itemKey.indexOf(':') > 0) {
            kind = itemKey.substring(0, itemKey.indexOf(':'));
            label = itemKey.substring(itemKey.indexOf(':') + 1);
            // 화면이 encodeURIComponent 로 보낸 이름 되돌리기 (%EB%86%92... → 높은 가격). '+' 는 화면에서 %2B 로 온다
            if (label.indexOf('%') >= 0) {
                try { label = java.net.URLDecoder.decode(label, java.nio.charset.StandardCharsets.UTF_8); }
                catch (IllegalArgumentException e) { throw new IllegalArgumentException("항목 값이 올바르지 않아요."); }
            }
        } else {
            throw new IllegalArgumentException("항목 값이 올바르지 않아요.");
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : analysisMapper.selectEvidence(analysisSeq(productId), kind, label)) {
            String quote = str(r.get("QUOTE"));
            // 리뷰 원문은 저장하지 않으므로 CONTENT 는 비워 보낸다. 화면은 근거 구절만 보여 주고,
            // 전체 글은 "원문 보기" 링크(상품 페이지)로 연다.
            String content = "";

            Map<String, Object> m = new LinkedHashMap<>();   // 컬럼 이름·순서 = ds_Evid
            m.put("ITEM_KEY", itemKey);
            m.put("RATING", num(r.get("RATING")));
            m.put("REVIEWED_AT", str(r.get("REVIEWED_AT")));
            m.put("CONTENT", content);
            m.put("QUOTE", quote);
            m.put("DECO", "");                               // 강조 꾸밈은 화면에서 만든다
            out.add(m);
        }
        return out;
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }
    private static int num(Object v)    { return v instanceof Number ? ((Number) v).intValue() : 0; }
}
