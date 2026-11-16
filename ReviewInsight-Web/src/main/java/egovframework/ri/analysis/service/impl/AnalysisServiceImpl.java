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
 *   ANALYSIS_EVIDENCE → ds_Evid   (항목을 눌렀을 때 원문 리뷰 + 근거 구절)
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
        return m;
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
        } else {
            throw new IllegalArgumentException("항목 값이 올바르지 않아요.");
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : analysisMapper.selectEvidence(analysisSeq(productId), kind, label)) {
            String title = str(r.get("TITLE")), content = str(r.get("CONTENT")), quote = str(r.get("QUOTE"));
            // 근거 구절이 제목에만 있는 리뷰: 제목을 본문 앞에 붙여야 팝업에서 강조할 수 있다
            if (!quote.isEmpty() && !content.contains(quote) && title.contains(quote))
                content = title + "\n" + content;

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
