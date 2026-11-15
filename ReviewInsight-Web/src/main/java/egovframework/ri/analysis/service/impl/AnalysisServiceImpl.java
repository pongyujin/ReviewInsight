package egovframework.ri.analysis.service.impl;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import egovframework.ri.analysis.service.AnalysisService;

/**
 * analysis_minix.json (src/main/resources/data) 을 읽어서 넥사크로 화면용 행으로 바꾼다.
 *   - screen 칸   : PipelineTest 의 [9] 가 만든 화면용 결과 (Gemini 호출 없이 저장된 값)
 *   - reviews 칸  : 원문 리뷰 + 리뷰마다 묶음·근거 구절 (팝업용)
 *   - summary 칸  : 고장(critical) 리뷰의 근거 구절 (팝업용)
 * 파일은 처음 한 번만 읽고 메모리에 둔다.
 */
@Service("analysisService")
public class AnalysisServiceImpl implements AnalysisService {

    private static final String DATA_FILE = "/data/analysis_minix.json";
    private JsonNode root;   // 읽어 둔 분석 결과

    private synchronized JsonNode root() throws Exception {
        if (root == null) {
            try (InputStream in = getClass().getResourceAsStream(DATA_FILE)) {
                if (in == null) throw new IllegalStateException("분석 결과 파일이 없습니다: " + DATA_FILE);
                root = new ObjectMapper().readTree(in);
            }
        }
        return root;
    }

    // ------------------------------------------------------------------ 화면 한 장
    @Override
    public Map<String, Object> selectScreen(String productId) throws Exception {
        JsonNode r = root();
        JsonNode sc = r.path("screen");
        JsonNode h = sc.path("headline");
        JsonNode f = sc.path("failures");
        JsonNode q = f.path("quotes");
        String date = r.path("meta").path("analyzedAt").asText("").replace('-', '.');
        if (date.length() >= 10) date = date.substring(0, 10);

        Map<String, Object> m = new LinkedHashMap<>();       // 컬럼 이름 = 넥사크로 ds_Screen 컬럼
        m.put("PRODUCT_NM", sc.path("productName").asText());
        m.put("META_TXT", "쿠팡 상품 " + r.path("meta").path("productId").asText() + " · " + date + " 분석 · 실구매 리뷰 "
                + sc.path("satisfied").path("total").asInt() + "개를 AI가 읽고 정리했어요");
        m.put("STRENGTH", h.path("strength").asText());
        m.put("TRADEOFF", h.path("tradeoff").asText());
        m.put("WARNING", h.path("warning").asText());
        m.put("SAT_CNT", String.valueOf(sc.path("satisfied").path("count").asInt()));
        m.put("SAT_TOTAL", String.valueOf(sc.path("satisfied").path("total").asInt()));
        m.put("FAIL_CNT", String.valueOf(f.path("count").asInt()));
        m.put("FAIL_TYPE", f.path("typeLine").asText());
        m.put("FAIL_PERIOD", f.path("periodLine").asText());
        m.put("FAIL_Q1", q.size() > 0 ? q.get(0).path("text").asText() : "");
        m.put("FAIL_Q1_STAR", q.size() > 0 ? String.valueOf(q.get(0).path("rating").asInt()) : "");
        m.put("FAIL_Q2", q.size() > 1 ? q.get(1).path("text").asText() : "");
        m.put("FAIL_Q2_STAR", q.size() > 1 ? String.valueOf(q.get(1).path("rating").asInt()) : "");
        m.put("FOOTER", sc.path("footer").asText());
        return m;
    }

    // ------------------------------------------------------------------ 아쉬운 점 · 좋은 점
    @Override
    public List<Map<String, Object>> selectItems(String productId) throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        JsonNode sc = root().path("screen");
        addItems(out, "CON", sc.path("cons"));
        addItems(out, "PRO", sc.path("pros"));
        return out;
    }

    private void addItems(List<Map<String, Object>> out, String kind, JsonNode list) {
        for (JsonNode g : list) {
            Map<String, Object> m = new LinkedHashMap<>();   // 컬럼 이름 = ds_Item 컬럼
            m.put("KIND", kind);
            m.put("LABEL", g.path("label").asText());
            m.put("MENTIONS", g.path("mentions").asInt());
            m.put("QUOTE", g.path("quote").path("text").asText(""));
            m.put("QUOTE_STAR", g.path("quote").path("rating").asInt(0));
            m.put("CONFLICT", g.path("conflictsWith").asText(""));
            out.add(m);
        }
    }

    // ------------------------------------------------------------------ 원문 팝업
    @Override
    public List<Map<String, Object>> selectEvidence(String productId, String itemKey) throws Exception {
        JsonNode r = root();
        JsonNode sc = r.path("screen");

        // 리뷰 ID → 원문 행
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode rv : r.path("reviews")) byId.put(rv.path("reviewId").asText(), rv);

        // 어떤 리뷰들을, 어떤 근거 구절과 함께 보여 줄지 정한다
        Map<String, String> quoteById = new LinkedHashMap<>();   // 리뷰 ID → 근거 구절
        boolean lowFirst = true;                                  // 단점·고장은 낮은 별점부터
        if ("FAIL".equals(itemKey)) {
            for (JsonNode c : r.path("summary").path("critical"))
                quoteById.put(c.path("reviewId").asText(), c.path("failureQuote").asText());
        } else if (itemKey != null && itemKey.indexOf(':') > 0) {
            String kind = itemKey.substring(0, itemKey.indexOf(':'));
            String label = itemKey.substring(itemKey.indexOf(':') + 1);
            String field = "CON".equals(kind) ? "consLabels" : "prosLabels";
            lowFirst = "CON".equals(kind);
            for (JsonNode g : sc.path("CON".equals(kind) ? "cons" : "pros")) {
                if (!label.equals(g.path("label").asText())) continue;
                for (JsonNode id : g.path("reviewIds")) {
                    JsonNode rv = byId.get(id.asText());
                    String quote = "";
                    if (rv != null)
                        for (JsonNode mk : rv.path(field))
                            if (label.equals(mk.path("label").asText())) { quote = mk.path("quote").asText(); break; }
                    quoteById.put(id.asText(), quote);
                }
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String> e : quoteById.entrySet()) {
            JsonNode rv = byId.get(e.getKey());
            if (rv == null) continue;
            String at = rv.path("reviewedAt").asText("");
            Map<String, Object> m = new LinkedHashMap<>();   // 컬럼 이름 = ds_Evid 컬럼
            m.put("ITEM_KEY", itemKey);
            m.put("RATING", rv.path("rating").asInt());
            m.put("REVIEWED_AT", at.length() >= 10 ? at.substring(0, 10) : at);
            String content = rv.path("content").asText();
            m.put("CONTENT", content);
            m.put("QUOTE", exactSpan(content, e.getValue()));   // 화면이 indexOf 로 바로 찾을 수 있게
            m.put("DECO", "");                               // 강조 꾸밈은 화면에서 만든다
            out.add(m);
        }
        Comparator<Map<String, Object>> byStar = Comparator.comparingInt(m -> (Integer) m.get("RATING"));
        out.sort(lowFirst ? byStar : byStar.reversed());
        return out;
    }

    /**
     * 근거 구절은 "띄어쓰기·문장부호를 빼고 비교"해서 검증했기 때문에,
     * 원문과 줄바꿈·공백이 조금 다를 수 있다 (예: 원문은 두 줄, 구절은 한 줄).
     * 원문에서 실제로 해당하는 부분을 찾아 그 글자 그대로 돌려준다. 못 찾으면 구절 그대로.
     */
    static String exactSpan(String content, String quote) {
        if (quote == null || quote.isEmpty() || content.contains(quote)) return quote;
        StringBuilder normC = new StringBuilder();
        List<Integer> pos = new ArrayList<>();             // normC 의 i 번째 글자 = content 의 pos[i] 번째
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (keep(ch)) { normC.append(ch); pos.add(i); }
        }
        StringBuilder normQ = new StringBuilder();
        for (char ch : quote.toCharArray()) if (keep(ch)) normQ.append(ch);
        int at = normQ.length() == 0 ? -1 : normC.indexOf(normQ.toString());
        if (at < 0) return quote;
        return content.substring(pos.get(at), pos.get(at + normQ.length() - 1) + 1);
    }

    /** PipelineTest.norm() 과 같은 기준: 공백·문장부호는 비교에서 뺀다 */
    private static boolean keep(char ch) {
        return !Character.isWhitespace(ch) && "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~·~…!?。、".indexOf(ch) < 0;
    }
}
