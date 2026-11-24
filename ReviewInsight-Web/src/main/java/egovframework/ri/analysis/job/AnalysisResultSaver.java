package egovframework.ri.analysis.job;

import static egovframework.ri.analysis.engine.Json.list;
import static egovframework.ri.analysis.engine.Json.map;
import static egovframework.ri.analysis.engine.Json.num;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import javax.annotation.Resource;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import egovframework.ri.analysis.engine.ReviewAnalyzer;

/**
 * 분석 결과(ReviewAnalyzer 가 만든 Map, analysis_minix.json 과 같은 모양)를 DB 에 저장한다.
 * db/gen_seed.py 가 seed.sql 을 만드는 규칙과 똑같이 넣는다.
 */
@Service("analysisResultSaver")
public class AnalysisResultSaver {

    /** 근거 구절 최대 길이 (짧은 인용만 보관) */
    static final int QUOTE_MAX = 120;

    private static final Pattern SPONSORED = Pattern.compile(
            "체험단|무료\\s*(로\\s*)?제공\\s*받|제공\\s*받아\\s*작성|협찬|원고료|소정의");

    @Resource(name = "analysisJobMapper")
    private AnalysisJobMapper mapper;

    /**
     * 수집한 리뷰의 "목록 정보"만 저장한다: 리뷰번호·별점·작성일·사진 여부·제외 사유.
     * 리뷰 원문(CONTENT)은 저장하지 않는다 → 분석은 메모리에서만 하고, 근거는 짧은 구절로만 남긴다.
     * (리뷰 글은 작성자의 저작물일 수 있어서 복제·보관을 최소화)
     */
    @Transactional
    public void saveReviews(long productSeq, List<Map<String, Object>> raw) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            String content = ReviewAnalyzer.cleanText((String) r.get("content"));   // 분석과 같은 글자로 저장해야 근거 구절 강조가 맞음
            int rating = num(r.get("rating"));
            if (rating < 1 || rating > 5) continue;
            Map<String, Object> m = new HashMap<>();
            m.put("mallReviewId", cut(String.valueOf(r.get("reviewId")), 30));
            m.put("rating", rating);
            m.put("title", null);
            m.put("content", null);                                       // 원문 저장 안 함
            Object at = r.get("reviewedAt");
            m.put("reviewedAt", at == null ? null : String.valueOf(at).replace('T', ' ').substring(0, Math.min(19, String.valueOf(at).length())));
            m.put("hasPhotoYn", Boolean.TRUE.equals(r.get("hasPhoto")) ? "Y" : "N");
            m.put("excludeCd", content.length() < 5 ? "NO_TEXT" : SPONSORED.matcher(content).find() ? "SPONSORED" : null);
            m.put("collectSource", cut(String.join(", ", strList(r.get("sources"))), 200));
            rows.add(m);
        }
        for (int i = 0; i < rows.size(); i += 100)
            mapper.upsertReviews(productSeq, rows.subList(i, Math.min(i + 100, rows.size())));
    }

    /** 결과 화면 한 장 + 장단점 묶음 + 근거 리뷰 저장 */
    @Transactional
    public void saveResult(long analysisSeq, long productSeq, Map<String, Object> result) {
        Map<String, Long> seq = new HashMap<>();               // 쇼핑몰 리뷰번호 → REVIEW_SEQ
        for (Map<String, Object> r : mapper.selectReviewSeqs(productSeq))
            seq.put(String.valueOf(r.get("MALL_REVIEW_ID")), ((Number) r.get("REVIEW_SEQ")).longValue());
        Map<String, String> contentById = new HashMap<>();
        for (Object o : list(result.get("reviews"))) {
            Map<String, Object> r = map(o);
            contentById.put(String.valueOf(r.get("reviewId")), String.valueOf(r.get("content")));
        }

        Map<String, Object> sc = map(result.get("screen"));
        Map<String, Object> hl = map(sc.get("headline"));
        Map<String, Object> f = map(sc.get("failures"));
        List<Object> fq = list(f.get("quotes"));

        Map<String, Object> res = new HashMap<>();
        res.put("analysisSeq", analysisSeq);
        res.put("strength", cut(str(hl.get("strength")), 200));
        res.put("tradeoff", cut(str(hl.get("tradeoff")), 200));
        res.put("warning", cut(str(hl.get("warning")), 200));
        res.put("positiveCnt", num(map(sc.get("satisfied")).get("count")));
        res.put("failCnt", num(f.get("count")));
        res.put("failType", cut(str(f.get("typeLine")), 300));
        res.put("failPeriod", cut(str(f.get("periodLine")), 300));
        res.put("limitTxt", cut(str(sc.get("footer")), 1000));
        for (int k = 0; k < 2; k++) {
            Map<String, Object> q = fq.size() > k ? map(fq.get(k)) : null;
            res.put("q" + (k + 1) + "ReviewSeq", q == null ? null : seq.get(str(q.get("reviewId"))));
            res.put("q" + (k + 1) + "Txt", q == null ? null : cut(str(q.get("text")), 500));
        }
        putTrend(res, result);
        mapper.insertResult(res);

        // 아쉬운 점 · 좋은 점
        String[][] kinds = {{"CON", "cons", "consLabels"}, {"PRO", "pros", "prosLabels"}};
        Map<String, Map<String, Object>> reviewRows = new HashMap<>();
        for (Object o : list(result.get("reviews"))) reviewRows.put(str(map(o).get("reviewId")), map(o));
        for (String[] k : kinds) {
            int sort = 1;
            for (Object o : list(sc.get(k[1]))) {
                Map<String, Object> g = map(o);
                String label = str(g.get("label"));
                Map<String, Object> q = g.get("quote") == null ? null : map(g.get("quote"));
                long itemSeq = insertItem(analysisSeq, k[0], label, num(g.get("mentions")), sort++,
                        g.get("conflictsWith") == null ? null : str(g.get("conflictsWith")),
                        q == null ? null : seq.get(str(q.get("reviewId"))), q == null ? null : str(q.get("text")));
                List<Map<String, Object>> ev = new ArrayList<>();
                for (Object id : list(g.get("reviewIds"))) {
                    Long rs = seq.get(str(id));
                    Map<String, Object> row = reviewRows.get(str(id));
                    if (rs == null || row == null) continue;
                    String quote = "";
                    if (row.get(k[2]) != null)
                        for (Object mk : list(row.get(k[2])))
                            if (label.equals(map(mk).get("label"))) { quote = str(map(mk).get("quote")); break; }
                    ev.add(evidence(rs, exactSpan(contentById.getOrDefault(str(id), ""), quote), null));
                }
                insertEvidence(itemSeq, ev);
            }
        }

        // 고장 (FAIL)
        Map<String, Object> q1 = fq.isEmpty() ? null : map(fq.get(0));
        long failSeq = insertItem(analysisSeq, "FAIL", "고장", num(f.get("count")), 1, null,
                q1 == null ? null : seq.get(str(q1.get("reviewId"))), q1 == null ? null : str(q1.get("text")));
        List<Map<String, Object>> ev = new ArrayList<>();
        for (Object o : list(map(result.get("summary")).get("critical"))) {
            Map<String, Object> c = map(o);
            Long rs = seq.get(str(c.get("reviewId")));
            if (rs == null) continue;
            String reason = str(c.get("reason"));
            String detail = String.join(" · ", List.of(str(c.get("failureType")), str(c.get("period")),
                    reason.isEmpty() ? "" : reason.substring(0, 1)));
            ev.add(evidence(rs, exactSpan(contentById.getOrDefault(str(c.get("reviewId")), ""), str(c.get("failureQuote"))), cut(detail, 300)));
        }
        insertEvidence(failSeq, ev);
    }

    /**
     * 최근 변화: 분석한 표본 리뷰를 작성일로 "최근 3개월 / 그 전" 둘로 나눠
     * 리뷰 수 · 만족(긍정) 수 · 고장(치명) 수를 센다. 작성일 없는 리뷰는 빼고 센다.
     * 문구(늘었어요/비슷해요)는 조회할 때 AnalysisServiceImpl 이 정한다.
     */
    private static void putTrend(Map<String, Object> res, Map<String, Object> result) {
        java.util.Set<String> failIds = new java.util.HashSet<>();
        for (Object o : list(map(result.get("summary")).get("critical"))) failIds.add(str(map(o).get("reviewId")));

        java.time.LocalDate cutoff = java.time.LocalDate.now().minusMonths(3);
        int[] recent = new int[3], old = new int[3];             // [리뷰 수, 만족 수, 고장 수]
        for (Object o : list(result.get("reviews"))) {
            Map<String, Object> r = map(o);
            String at = str(r.get("reviewedAt"));
            if (at.length() < 10) continue;
            java.time.LocalDate d;
            try { d = java.time.LocalDate.parse(at.substring(0, 10)); } catch (Exception e) { continue; }
            int[] t = d.isBefore(cutoff) ? old : recent;
            t[0]++;
            if ("긍정".equals(r.get("sentiment"))) t[1]++;
            if (failIds.contains(str(r.get("reviewId")))) t[2]++;
        }
        res.put("recentCnt", recent[0]);
        res.put("recentPosCnt", recent[1]);
        res.put("recentFailCnt", recent[2]);
        res.put("oldCnt", old[0]);
        res.put("oldPosCnt", old[1]);
        res.put("oldFailCnt", old[2]);
    }

    private long insertItem(long analysisSeq, String kind, String label, int mentions, int sort,
                            String conflict, Long quoteSeq, String quoteTxt) {
        Map<String, Object> i = new HashMap<>();
        i.put("analysisSeq", analysisSeq);
        i.put("kindCd", kind);
        i.put("label", cut(label, 50));
        i.put("mentionCnt", mentions);
        i.put("sortNo", sort);
        i.put("conflictLabel", conflict == null ? null : cut(conflict, 50));
        i.put("quoteReviewSeq", quoteSeq);
        i.put("quoteTxt", quoteTxt == null ? null : cut(quoteTxt, 500));
        mapper.insertItem(i);
        return ((Number) i.get("itemSeq")).longValue();
    }

    private void insertEvidence(long itemSeq, List<Map<String, Object>> ev) {
        for (int i = 0; i < ev.size(); i += 200)
            mapper.insertEvidence(itemSeq, ev.subList(i, Math.min(i + 200, ev.size())));
    }

    private static Map<String, Object> evidence(long reviewSeq, String quote, String detail) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reviewSeq", reviewSeq);
        m.put("quoteTxt", cut(quote == null ? "" : quote, QUOTE_MAX));
        m.put("detailTxt", detail);
        return m;
    }

    /**
     * 근거 구절은 공백·문장부호를 빼고 검증했으므로, 원문에서 실제 글자 그대로를 찾아 돌려준다.
     * (화면 팝업이 원문에서 indexOf 로 바로 강조할 수 있게)
     */
    static String exactSpan(String content, String quote) {
        if (quote == null || quote.isEmpty() || content.contains(quote)) return quote == null ? "" : quote;
        StringBuilder normC = new StringBuilder();
        List<Integer> pos = new ArrayList<>();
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

    private static boolean keep(char ch) {
        return !Character.isWhitespace(ch) && "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~·~…!?。、".indexOf(ch) < 0;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static String cut(String s, int max) { return s == null ? null : s.length() > max ? s.substring(0, max) : s; }

    private static List<String> strList(Object o) {
        List<String> l = new ArrayList<>();
        if (o instanceof List) for (Object x : (List<?>) o) l.add(String.valueOf(x));
        return l;
    }
}
