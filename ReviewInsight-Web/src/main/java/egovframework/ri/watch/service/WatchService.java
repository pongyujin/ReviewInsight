package egovframework.ri.watch.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;

import egovframework.ri.analysis.engine.GeminiClient;
import egovframework.ri.analysis.engine.Json;

/**
 * 비교 목록 (frm_WatchList)
 *   - 목록 조회 · 담기 · 빼기
 *   - 두 상품 비교: 저장된 분석 결과만 사용 (리뷰를 새로 수집하지 않음)
 *
 * 숫자는 "말한 리뷰 수 / 유효 리뷰 수" 로 보여 준다.
 * 두 상품은 유효 리뷰 수가 달라서, 어느 쪽이 나은지는 비율로 정한다.
 */
@Service("watchService")
public class WatchService {

    public static final int MAX_WATCH = 20;
    private static final double SAME_GAP = 0.03;      // 비율 차이가 3%p 안이면 "비슷함"
    private static final int AI_WAIT_SEC = 30;        // 비교 요약을 기다리는 최대 시간

    @Resource(name = "watchMapper")
    private WatchMapper mapper;

    /** ds_Watch: CHK, PRODUCT_ID, PRODUCT_NM, POS_RATE, MAIN_ISSUE, ADD_DT */
    public List<Map<String, Object>> selectList(String userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : mapper.selectWatchList(userId)) {
            int valid = num(r.get("VALID_CNT"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("CHK", "0");
            m.put("PRODUCT_ID", str(r.get("PRODUCT_ID")));
            m.put("PRODUCT_NM", str(r.get("PRODUCT_NM")));
            m.put("POS_RATE", valid > 0 ? num(r.get("POSITIVE_CNT")) + " / " + valid + "개" : "분석 전");
            m.put("MAIN_ISSUE", str(r.get("MAIN_ISSUE")));
            m.put("ADD_DT", str(r.get("ADD_DT")));
            out.add(m);
        }
        return out;
    }

    /** 담기. 이미 있으면 false */
    public boolean add(String userId, String productId) {
        Long seq = mapper.selectProductSeq(productId);
        if (seq == null) throw new IllegalStateException("분석된 적 없는 상품이에요.");
        if (mapper.countWatch(userId) >= MAX_WATCH)
            throw new IllegalStateException("비교 목록은 최대 " + MAX_WATCH + "개까지 담을 수 있어요.");
        return mapper.insertWatch(userId, seq) > 0;
    }

    public void delete(String userId, String productId) {
        mapper.deleteWatch(userId, productId);
    }

    /** 두 상품 비교 → ds_CmpProduct, ds_CmpRow, ds_CmpInfo */
    public Map<String, List<Map<String, Object>>> compare(String idA, String idB) {
        Side a = load(idA), b = load(idB);

        // ① 상품 카드
        List<Map<String, Object>> products = List.of(card(a), card(b));

        // ② 항목별 비교
        List<Map<String, Object>> rows = new ArrayList<>();
        rows.add(row("만족한 리뷰", a.positive, a.valid, b.positive, b.valid, true));
        rows.add(row("고장 경험", a.fail, a.valid, b.fail, b.valid, false));
        rows.add(starRow(a, b));
        for (String l : a.cons.keySet())
            if (b.cons.containsKey(l)) rows.add(row("아쉬움 · " + l, a.cons.get(l), a.valid, b.cons.get(l), b.valid, false));
        for (String l : a.pros.keySet())
            if (b.pros.containsKey(l)) rows.add(row("좋음 · " + l, a.pros.get(l), a.valid, b.pros.get(l), b.valid, true));
        Map<String, Object> cnt = new LinkedHashMap<>();
        cnt.put("ITEM", "분석한 유효 리뷰");
        cnt.put("VAL_A", a.valid + "개");
        cnt.put("VAL_B", b.valid + "개");
        cnt.put("WIN", "NONE");
        cnt.put("WIN_TXT", "");
        rows.add(cnt);

        // ③ AI 비교 요약 (실패하거나 오래 걸리면 규칙으로 만든 문장)
        Map<String, Object> info = new LinkedHashMap<>();
        info.put("SUMMARY", summary(a, b, rows));

        Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
        out.put("ds_CmpProduct", products);
        out.put("ds_CmpRow", rows);
        out.put("ds_CmpInfo", List.of(info));
        return out;
    }

    // ------------------------------------------------------------------

    /** 한 상품의 비교용 숫자 */
    private static class Side {
        String id, name, doneDt;
        int valid, positive, fail;
        String avgStar;
        Map<String, Integer> pros = new LinkedHashMap<>(), cons = new LinkedHashMap<>();
    }

    private Side load(String productId) {
        Map<String, Object> r = mapper.selectCompareBase(productId);
        if (r == null) throw new IllegalStateException("분석 결과가 없는 상품이 있어요. 먼저 분석해 주세요.");
        Side s = new Side();
        s.id = str(r.get("PRODUCT_ID"));
        s.name = str(r.get("PRODUCT_NM"));
        s.doneDt = str(r.get("DONE_DT"));
        s.valid = num(r.get("VALID_CNT"));
        s.positive = num(r.get("POSITIVE_CNT"));
        s.fail = num(r.get("FAIL_CNT"));
        s.avgStar = r.get("AVG_STAR") == null ? "-" : String.valueOf(r.get("AVG_STAR"));
        for (Map<String, Object> it : mapper.selectItems(((Number) r.get("ANALYSIS_SEQ")).longValue())) {
            Map<String, Integer> to = "PRO".equals(it.get("KIND_CD")) ? s.pros : s.cons;
            to.put(str(it.get("LABEL")), num(it.get("MENTION_CNT")));
        }
        return s;
    }

    private static Map<String, Object> card(Side s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("PRODUCT_ID", s.id);
        m.put("PRODUCT_NM", s.name);
        m.put("META_TXT", "유효 리뷰 " + s.valid + "개 · " + s.doneDt + " 분석");
        m.put("POS_RATE", s.positive + " / " + s.valid);
        m.put("AVG_STAR", s.avgStar);
        m.put("PROS", chips(s.pros));
        m.put("CONS", chips(s.cons));
        return m;
    }

    /** 칩 3개: "저소음 191" — 넥사크로에서 쉼표로 나눈다 */
    private static String chips(Map<String, Integer> m) {
        List<String> l = new ArrayList<>();
        for (Map.Entry<String, Integer> e : m.entrySet()) {
            if (l.size() >= 3) break;
            l.add(e.getKey().replace(",", " ") + " " + e.getValue());
        }
        return String.join(",", l);
    }

    private static Map<String, Object> row(String item, int ca, int va, int cb, int vb, boolean higherBetter) {
        double ra = va > 0 ? (double) ca / va : 0, rb = vb > 0 ? (double) cb / vb : 0;
        String win = Math.abs(ra - rb) < SAME_GAP ? "SAME" : ((ra > rb) == higherBetter ? "A" : "B");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ITEM", item);
        m.put("VAL_A", ca + " / " + va + "개");
        m.put("VAL_B", cb + " / " + vb + "개");
        m.put("WIN", win);
        m.put("WIN_TXT", "");
        return m;
    }

    private static Map<String, Object> starRow(Side a, Side b) {
        String win = "SAME";
        try {
            double x = Double.parseDouble(a.avgStar), y = Double.parseDouble(b.avgStar);
            if (Math.abs(x - y) >= 0.1) win = x > y ? "A" : "B";
        } catch (NumberFormatException ignore) { }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ITEM", "평균 별점 (유효 리뷰)");
        m.put("VAL_A", a.avgStar);
        m.put("VAL_B", b.avgStar);
        m.put("WIN", win);
        m.put("WIN_TXT", "");
        return m;
    }

    private String summary(Side a, Side b, List<Map<String, Object>> rows) {
        StringBuilder f = new StringBuilder();
        for (Side s : List.of(a, b)) {
            f.append("[").append(s.name).append("] 유효 리뷰 ").append(s.valid).append("개, 만족 ").append(s.positive)
             .append("개, 고장 ").append(s.fail).append("개, 평균 별점 ").append(s.avgStar).append("\n  장점: ");
            s.pros.forEach((k, v) -> f.append(k).append(" ").append(v).append("개, "));
            f.append("\n  아쉬운 점: ");
            s.cons.forEach((k, v) -> f.append(k).append(" ").append(v).append("개, "));
            f.append("\n");
        }
        String prompt = f + "\n두 상품을 고민하는 사람에게 비교 요약을 2~3문장으로 써라. 존댓말 '~해요' 체.\n"
                + "- 각 상품의 강점을 하나씩, 그리고 어떤 사람에게 어느 쪽이 맞는지.\n"
                + "- 두 상품은 리뷰 수가 다르니 개수를 직접 비교하지 말고 '더 자주 언급돼요'처럼 써라. 퍼센트와 숫자는 쓰지 마라.\n"
                + "- 위 목록에 없는 장단점은 지어내지 마라.";
        try {
            Object res = CompletableFuture.supplyAsync(() -> {
                try {
                    return new GeminiClient(null).call(prompt, Map.of("type", "OBJECT",
                            "properties", Map.of("summary", Map.of("type", "STRING")), "required", List.of("summary")));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }).get(AI_WAIT_SEC, TimeUnit.SECONDS);
            String s = str(Json.map(res).get("summary")).trim();
            if (!s.isEmpty()) return s;
        } catch (Exception e) {
            System.err.println("[compare] AI 요약 실패, 규칙 문장 사용: " + e);
        }
        return ruleSummary(a, b, rows);
    }

    /** AI 없이 만드는 요약: 더 나은 쪽이 갈린 항목을 나열 */
    private static String ruleSummary(Side a, Side b, List<Map<String, Object>> rows) {
        List<String> wa = new ArrayList<>(), wb = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String item = str(r.get("ITEM"));
            if ("A".equals(r.get("WIN"))) wa.add(item);
            if ("B".equals(r.get("WIN"))) wb.add(item);
        }
        if (wa.isEmpty() && wb.isEmpty()) return "두 상품의 리뷰 경향이 비슷해요. 아래 항목별 비교와 각 상품의 아쉬운 점을 확인해 보세요.";
        StringBuilder sb = new StringBuilder();
        if (!wa.isEmpty()) sb.append(a.name).append("은(는) ").append(String.join(", ", wa)).append("에서 앞서요. ");
        if (!wb.isEmpty()) sb.append(b.name).append("은(는) ").append(String.join(", ", wb)).append("에서 앞서요.");
        return sb.toString().trim();
    }

    private static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
