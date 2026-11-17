package egovframework.ri.analysis.engine;

import static egovframework.ri.analysis.engine.Json.list;
import static egovframework.ri.analysis.engine.Json.map;
import static egovframework.ri.analysis.engine.Json.num;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;

/**
 * 리뷰 분석 엔진 = ReviewInsight-Core 의 PipelineTest 를 서버용으로 옮긴 것.
 *   [2] 정리 → [3] 별점 비율 표본 → [4] Gemini 분류 → [5] 근거 검증
 *   → [6] 분석 범위 → [7] 장단점 묶음·근거 표시·고장 판정(코드 규칙) → [9] 화면용 결과
 * 파일 대신 메모리에서 처리하고, 결과는 analysis_minix.json 과 같은 모양의 Map 으로 돌려준다
 * (DB 저장은 AnalysisResultSaver 가 함).
 *
 * 쿠팡 음식물처리기용이던 예시 문구는 어떤 상품에도 맞게 일반적인 말로 바꿨다.
 */
public class ReviewAnalyzer {

    /** 진행 상황 알림 (진행 화면용) */
    public interface Listener {
        void stage(String status, String text);
    }

    private static final int BATCH_SIZE = 50;     // [4] 한 번에 보낼 리뷰 수
    private static final int LABEL_BATCH = 40;    // [7-2]
    private static final int SCREEN_CONS = 5;
    private static final int SCREEN_PROS = 4;

    private static final String[] COMPLAINT_TYPES = {
        "품질", "성능", "크기·무게", "소음", "냄새", "가격", "유지비", "사용법", "관리·세척", "내구성", "배송", "기타", "없음"};
    private static final String[] FAILURE_TYPES = {"작동 오류", "누수", "핵심 기능 불가", "파손", "불량 도착", "기타"};
    public static final String CRITICAL_RULE =
        "AI는 고장 사실(유형·원인·기간·반복)과 근거 구절만 뽑고, 판정은 코드 규칙으로 한다. "
      + "① 근거 구절이 원문에 없으면 고장으로 보지 않음 "
      + "② 원인이 사용자 과실·사고이고 그 근거 구절이 원문에 있으면 '제외' "
      + "③ 사용 기간이 1년 이상이고 그 근거 구절이 원문에 있으면 '내구성'(반복 여부와 함께 따로 집계) "
      + "④ 나머지(1년 이내 또는 기간 불명)는 '치명'. 근거가 확인 안 된 원인·기간은 '알 수 없음'으로 보고 치명 쪽에 남긴다(누락 방지).";

    private static final Pattern SPONSORED = Pattern.compile(
            "체험단|무료\\s*(로\\s*)?제공\\s*받|제공\\s*받아\\s*작성|협찬|원고료|소정의");

    private final GeminiClient gemini;
    private final Listener listener;

    /** 정리 단계에서 센 숫자 (진행 화면·이력 저장용) */
    public int noTextCount, sponsoredCount, duplicateCount, validCount, sampleCount;

    public ReviewAnalyzer(GeminiClient gemini, Listener listener) {
        this.gemini = gemini;
        this.listener = listener;
    }

    /** 예상 Gemini 호출 수 (진행률 분모) */
    public static int expectedCalls(int sample) {
        return (sample + BATCH_SIZE - 1) / BATCH_SIZE + 1 + (sample + LABEL_BATCH - 1) / LABEL_BATCH + 1 + 3;
    }

    private void stage(String status, String text) { if (listener != null) listener.stage(status, text); }

    // =====================================================================
    // 전체 실행
    // =====================================================================
    public Map<String, Object> run(List<Map<String, Object>> raw, Map<Integer, Integer> totalByStar,
                                   int sampleSize, String productName, String productId) throws Exception {
        // [2] 정리
        stage("CLEANING", "빈 리뷰·체험단 리뷰 제외");
        List<Map<String, Object>> reviews = clean(raw);
        validCount = reviews.size();
        if (reviews.isEmpty()) throw new IllegalStateException("글이 있는 리뷰가 없어서 분석할 수 없어요.");

        // [3] 표본
        List<Map<String, Object>> sample = stratifiedSample(reviews, totalByStar, sampleSize);
        sampleCount = sample.size();
        stage("ANALYZING", "Gemini로 " + BATCH_SIZE + "개씩 분류");

        // [4] Gemini 분류
        Map<String, Map<String, Object>> analyzed = new LinkedHashMap<>();
        int batches = (sample.size() + BATCH_SIZE - 1) / BATCH_SIZE;
        List<Callable<List<Object>>> jobs = new ArrayList<>();
        for (int b = 0; b < batches; b++) {
            List<Map<String, Object>> batch = sample.subList(b * BATCH_SIZE, Math.min((b + 1) * BATCH_SIZE, sample.size()));
            jobs.add(() -> classify(batch));
        }
        for (List<Object> part : parallel(jobs))          // 묶음들을 동시에 보내고 순서대로 받는다
            for (Object o : part) {
                Map<String, Object> r = map(o);
                analyzed.put(String.valueOf(r.get("review_id")), r);
            }

        // [5] 합치기 + 근거 검증
        List<Object> outReviews = new ArrayList<>();
        for (Map<String, Object> rv : sample) {
            Map<String, Object> ai = analyzed.get(rv.get("reviewId"));
            if (ai == null) continue;
            Map<String, Object> row = new LinkedHashMap<>(rv);
            for (String k : List.of("sentiment", "pros", "cons", "complaint_type", "severity", "evidence")) row.put(k, ai.get(k));
            String ev = norm(String.valueOf(ai.get("evidence")));
            row.put("evidence_found", norm(String.valueOf(rv.get("content"))).contains(ev)
                    || norm(String.valueOf(rv.get("title"))).contains(ev));
            outReviews.add(row);
        }
        if (outReviews.isEmpty()) throw new IllegalStateException("AI 분류 결과가 비어 있어요.");

        // [6] 분석 범위
        Map<String, Object> coverage = buildCoverage(totalByStar, reviews, outReviews.size());

        // [7] 상품 요약
        Map<String, Object> summary = summarizeProduct(outReviews);

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("analyzedAt", java.time.LocalDateTime.now().withNano(0).toString());
        meta.put("model", GeminiClient.MODEL);
        meta.put("productId", productId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("meta", meta);
        result.put("coverage", coverage);
        result.put("summary", summary);
        result.put("reviews", outReviews);

        // [9] 화면용 결과
        result.put("screen", buildScreen(result, productName));
        return result;
    }

    // =====================================================================
    // [2] 정리
    // =====================================================================
    private List<Map<String, Object>> clean(List<Map<String, Object>> raw) {
        List<Map<String, Object>> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> r : raw) {
            String content = cleanText((String) r.get("content"));
            if (content.isEmpty()) content = cleanText((String) r.get("title"));
            if (content.length() < 5) { noTextCount++; continue; }
            String id = String.valueOf(r.get("reviewId"));
            if (!seen.add(id)) { duplicateCount++; continue; }
            if (SPONSORED.matcher(content + " " + cleanText((String) r.get("title"))).find()) { sponsoredCount++; continue; }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reviewId", id);
            m.put("rating", num(r.get("rating")));
            m.put("title", cleanText((String) r.get("title")));
            m.put("content", content);
            m.put("reviewedAt", r.get("reviewedAt"));
            m.put("hasPhoto", r.get("hasPhoto"));
            m.put("sources", r.get("sources"));
            if (num(r.get("rating")) < 1 || num(r.get("rating")) > 5) continue;
            list.add(m);
        }
        return list;
    }

    /** null → "", HTML 문자 풀기, 공백 정리 (DB 에 넣는 원문도 같은 규칙) */
    public static String cleanText(String s) {
        if (s == null) return "";
        s = s.replace("&middot;", "·").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
             .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&");
        s = s.replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n");
        return s.trim();
    }

    // =====================================================================
    // [3] 별점 비율 표본 (상품 전체 별점 비율대로, seed 고정)
    // =====================================================================
    private static List<Map<String, Object>> stratifiedSample(List<Map<String, Object>> reviews,
                                                              Map<Integer, Integer> total, int size) {
        if (reviews.size() <= size) return new ArrayList<>(reviews);
        int totalSum = total.values().stream().mapToInt(Integer::intValue).sum();
        Map<Integer, List<Map<String, Object>>> byStar = new TreeMap<>();
        for (Map<String, Object> r : reviews) byStar.computeIfAbsent((Integer) r.get("rating"), k -> new ArrayList<>()).add(r);
        Random rnd = new Random(42);
        byStar.values().forEach(l -> Collections.shuffle(l, rnd));

        List<Map<String, Object>> picked = new ArrayList<>(), leftover = new ArrayList<>();
        for (int star = 5; star >= 1; star--) {
            List<Map<String, Object>> pool = byStar.getOrDefault(star, List.of());
            int quota = totalSum == 0 ? 0 : (int) Math.round((double) size * total.getOrDefault(star, 0) / totalSum);
            int take = Math.min(quota, pool.size());
            picked.addAll(pool.subList(0, take));
            leftover.addAll(pool.subList(take, pool.size()));
        }
        Collections.shuffle(leftover, rnd);
        for (int k = 0; picked.size() < size && k < leftover.size(); k++) picked.add(leftover.get(k));
        return picked.size() > size ? new ArrayList<>(picked.subList(0, size)) : picked;
    }

    // =====================================================================
    // [4] Gemini 분류
    // =====================================================================
    private List<Object> classify(List<Map<String, Object>> batch) throws Exception {
        StringBuilder prompt = new StringBuilder();
        prompt.append("너는 쇼핑몰 상품 리뷰 분석기다. 아래 리뷰 각각을 분석해라.\n")
              .append("- sentiment: 긍정/부정/중립 중 하나\n")
              .append("- pros: 리뷰에서 언급한 장점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- cons: 리뷰에서 언급한 단점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- complaint_type: cons 중 가장 주된 것의 유형 하나\n")
              .append("    품질(마감·재질)/성능(제 기능을 잘 하는지)/크기·무게/소음/냄새/가격(구매 가격)/유지비(소모품·전기세)\n")
              .append("    /사용법/관리·세척/내구성/배송/기타\n")
              .append("    cons가 빈 배열이면 반드시 '없음', cons가 있으면 '없음'을 고르지 마라\n")
              .append("- severity: 단점의 심각도\n")
              .append("    치명 = 고장·불량·작동 안 함·안전 문제·환불/반품·설명과 다름 (사지 말아야 할 이유가 되는 것)\n")
              .append("    아쉬움 = 가격·크기·관리 번거로움처럼 감수할 수 있는 불편\n")
              .append("    없음 = cons가 빈 배열\n")
              .append("- evidence: 장점이나 단점이 드러난 문장 하나를 리뷰 원문에서 한 글자도 바꾸지 말고 그대로 복사\n")
              .append("    (단점이 있으면 단점 문장을 우선. 인사말·도입부·총평 문장은 고르지 마라)\n")
              .append("리뷰에 없는 내용은 지어내지 마라. 모든 리뷰에 대해 빠짐없이 답해라.\n\n");
        for (Map<String, Object> r : batch) {
            prompt.append("[review_id=").append(r.get("reviewId")).append(", 별점=").append(r.get("rating")).append("]\n");
            if (!String.valueOf(r.get("title")).isEmpty()) prompt.append("제목: ").append(r.get("title")).append("\n");
            prompt.append(cut(String.valueOf(r.get("content")), 1500)).append("\n\n");
        }
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("review_id", Map.of("type", "STRING"));
        props.put("sentiment", Map.of("type", "STRING", "enum", List.of("긍정", "부정", "중립")));
        props.put("pros", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        props.put("cons", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        props.put("complaint_type", Map.of("type", "STRING", "enum", List.of(COMPLAINT_TYPES)));
        props.put("severity", Map.of("type", "STRING", "enum", List.of("치명", "아쉬움", "없음")));
        props.put("evidence", Map.of("type", "STRING"));
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "OBJECT");
        item.put("properties", props);
        item.put("required", new ArrayList<>(props.keySet()));
        return list(gemini.call(prompt.toString(), Map.of("type", "ARRAY", "items", item)));
    }

    // =====================================================================
    // [6] 분석 범위
    // =====================================================================
    private Map<String, Object> buildCoverage(Map<Integer, Integer> total, List<Map<String, Object>> reviews, int analyzed) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("analyzedReviews", analyzed);
        c.put("label", "유효 리뷰 " + analyzed + "개");
        Map<String, Object> ex = new LinkedHashMap<>();
        ex.put("duplicates", duplicateCount);
        ex.put("noText", noTextCount);
        ex.put("sponsored", sponsoredCount);
        c.put("excluded", ex);

        List<Object> byStar = new ArrayList<>();
        for (int star = 5; star >= 1; star--) {
            int s = star;
            List<Map<String, Object>> l = reviews.stream().filter(r -> (Integer) r.get("rating") == s).toList();
            List<String> dates = l.stream().map(r -> (String) r.get("reviewedAt")).filter(Objects::nonNull).sorted().toList();
            long photo = l.stream().filter(r -> Boolean.TRUE.equals(r.get("hasPhoto"))).count();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rating", s);
            m.put("analyzed", l.size());
            m.put("productTotal", total.getOrDefault(s, 0));
            m.put("from", dates.isEmpty() ? null : dates.get(0).substring(0, 10));
            m.put("to", dates.isEmpty() ? null : dates.get(dates.size() - 1).substring(0, 10));
            m.put("photoReviews", photo);
            byStar.add(m);
        }
        c.put("byStar", byStar);
        c.put("limitations", List.of(
            "숫자는 분석한 유효 리뷰 " + analyzed + "개 중 그 내용을 말한 리뷰 수이며, 전체 구매자의 비율이 아닙니다.",
            "무작위 표본이 아닙니다. 네이버 최신순·랭킹순으로 받은 리뷰를 상품 전체 별점 비율에 맞춰 뽑았습니다.",
            "체험단·무료 제공 고지 문구가 있는 리뷰는 제외했습니다. 문구가 없는 리뷰가 실구매자임을 보장하지는 않습니다."));
        return c;
    }

    // =====================================================================
    // [7] 상품 요약: ① 묶음 이름 ② 리뷰마다 묶음+근거+고장 사실 ③ 코드가 검증·집계 ④ 판정 문장
    // =====================================================================
    private Map<String, Object> summarizeProduct(List<Object> rows) throws Exception {
        int n = rows.size();
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        int positive = 0;
        StringBuilder lines = new StringBuilder();
        for (Object o : rows) {
            Map<String, Object> r = map(o);
            byId.put(String.valueOf(r.get("reviewId")), r);
            if ("긍정".equals(r.get("sentiment"))) positive++;
            lines.append("[별점=").append(r.get("rating")).append(" | 장점=").append(r.get("pros"))
                 .append(" | 단점=").append(r.get("cons")).append("]\n");
        }

        // ① 묶음 이름
        Map<String, Integer> typeCnt = new LinkedHashMap<>();
        for (Object o : rows) {
            String t = String.valueOf(map(o).get("complaint_type"));
            if (!"없음".equals(t)) typeCnt.merge(t, 1, Integer::sum);
        }
        String prompt1 = "아래는 한 상품의 실제 구매자 리뷰 " + n + "개에서 뽑은 장점·단점이다 (리뷰 한 줄씩).\n"
            + "참고: 리뷰별 주된 단점 유형 개수 = " + typeCnt + "\n\n"
            + "- cons_labels: 반복되는 단점 묶음 이름, 많이 나온 순서로 최대 10개 (3개 이상 리뷰에서 나온 주제는 모두)\n"
            + "- pros_labels: 반복되는 장점 묶음 이름, 많이 나온 순서로 최대 5개\n"
            + "규칙:\n"
            + "  · 한 묶음에는 한 가지 문제만 담아라. '및', '/', '과' 로 두 가지를 합치지 마라.\n"
            + "    (나쁜 예: '소음 및 냄새' → 좋은 예: '작동 소음', '사용 중 냄새')\n"
            + "  · 10개 이상 리뷰에서 나온 단점은 빠뜨리지 마라. 장점에 같은 주제가 있어도 단점으로 따로 만들어라.\n"
            + "    (예: 장점 '조용함' 이 있어도, 시끄럽다는 리뷰가 많으면 단점 '작동 소음' 도 만든다)\n"
            + "  · 서로 다른 문제는 나눠라: '제품 고장'(작동 오류·누수) 과 'AS 응대'(연락·접수·처리 지연),\n"
            + "    '구매 가격' 과 '소모품 비용'.\n"
            + "  · 이름은 구매자가 읽고 바로 알 수 있는 짧은 말 (10자 안팎)\n\n" + lines;
        Map<String, Object> p1 = new LinkedHashMap<>();
        p1.put("cons_labels", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        p1.put("pros_labels", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        Map<String, Object> ai1 = map(gemini.call(prompt1, Map.of("type", "OBJECT", "properties", p1,
                "required", List.of("cons_labels", "pros_labels"))));
        List<String> consLabels = topLabels(ai1.get("cons_labels"), 10);
        List<String> prosLabels = topLabels(ai1.get("pros_labels"), 5);

        // ② 리뷰마다 묶음 + 근거 + 고장 사실
        List<Object> answers = new ArrayList<>();
        List<String> ids = new ArrayList<>(byId.keySet());
        int batches = (ids.size() + LABEL_BATCH - 1) / LABEL_BATCH;
        List<Callable<List<Object>>> labelJobs = new ArrayList<>();
        for (int b = 0; b < batches; b++) {
            List<String> part = ids.subList(b * LABEL_BATCH, Math.min((b + 1) * LABEL_BATCH, ids.size()));
            labelJobs.add(() -> {
                StringBuilder sb = new StringBuilder();
                sb.append("아래 각 리뷰를 읽고 답하라. 모든 리뷰에 대해 빠짐없이 답하라.\n")
                  .append("단점 묶음: ").append(consLabels).append("\n")
                  .append("장점 묶음: ").append(prosLabels).append("\n\n")
                  .append("- cons: 이 리뷰 작성자가 '직접 겪은' 단점에 해당하는 묶음과 그 근거 문장\n")
                  .append("- pros: 이 리뷰 작성자가 직접 느낀 장점에 해당하는 묶음과 그 근거 문장\n")
                  .append("    quote 는 리뷰 원문에서 한 글자도 바꾸지 않고 복사한 짧은 구절 (80자 이내)\n")
                  .append("    반대 뜻이면 표시하지 마라. 예) '세척이 너무 쉬움' 은 '세척 번거로움' 이 아니다.\n")
                  .append("    '소리가 안 나요' 는 소음 단점이 아니라 장점이다.\n")
                  .append("    다른 사람 이야기, 구매 전 걱정, 남에게 주는 조언은 표시하지 마라.\n")
                  .append("    해당 없으면 빈 배열.\n")
                  .append("- failure: 제품을 정상적으로 쓸 수 없게 된 일에 대한 '사실'만 적어라 (판정은 하지 마라)\n")
                  .append("    has_failure: 고장·작동 멈춤·오류·누수·핵심 기능이 아예 안 됨·파손·불량 도착을 작성자가 직접 겪었으면 true\n")
                  .append("        소음·냄새·관리 불편·느림처럼 쓰면서 감수하는 불편은 false\n")
                  .append("        흠집·스크래치·코팅 벗겨짐처럼 겉이 상했어도 계속 쓸 수 있으면 false (내구성 단점 묶음으로 표시)\n")
                  .append("    failure_quote: 그 일을 말한 구절 (원문 그대로, 없으면 빈 문자열)\n")
                  .append("    failure_type: 작동 오류 / 누수 / 핵심 기능 불가 / 파손 / 불량 도착 / 기타\n")
                  .append("    cause: 원인이 리뷰에 쓰여 있는 대로. 이사 중 파손·떨어뜨림처럼 작성자 쪽 사고면 '사용자 과실·사고',\n")
                  .append("        그런 말이 없으면 '제품 결함', 판단할 내용이 없으면 '알 수 없음'\n")
                  .append("    cause_quote: cause 가 '사용자 과실·사고' 면 그 근거 구절 (원문 그대로), 아니면 빈 문자열\n")
                  .append("    period: 구매(사용 시작) 후 그 일이 생기기까지 기간. 리뷰에 쓰여 있을 때만 고르고, 없으면 '알 수 없음'\n")
                  .append("    period_quote: 기간을 말한 구절 (원문 그대로, '알 수 없음'이면 빈 문자열)\n")
                  .append("    repeated: 같은 고장이 두 번 이상 났거나 수리 후 다시 났으면 true\n")
                  .append("    has_failure 가 false 면 나머지는 빈 문자열/알 수 없음/false\n\n");
                for (String id : part) {
                    Map<String, Object> r = byId.get(id);
                    sb.append("[review_id=").append(id).append(", 별점=").append(r.get("rating")).append("]\n");
                    if (!String.valueOf(r.get("title")).isEmpty()) sb.append("제목: ").append(r.get("title")).append("\n");
                    sb.append(cut(String.valueOf(r.get("content")), 1500)).append("\n\n");
                }
                Map<String, Object> fp = new LinkedHashMap<>();
                fp.put("has_failure", Map.of("type", "BOOLEAN"));
                fp.put("failure_quote", Map.of("type", "STRING"));
                fp.put("failure_type", Map.of("type", "STRING", "enum", List.of(FAILURE_TYPES)));
                fp.put("cause", Map.of("type", "STRING", "enum", List.of("제품 결함", "사용자 과실·사고", "알 수 없음")));
                fp.put("cause_quote", Map.of("type", "STRING"));
                fp.put("period", Map.of("type", "STRING", "enum", List.of("1개월 이내", "1~12개월", "1년 이상", "알 수 없음")));
                fp.put("period_quote", Map.of("type", "STRING"));
                fp.put("repeated", Map.of("type", "BOOLEAN"));
                Map<String, Object> ip = new LinkedHashMap<>();
                ip.put("review_id", Map.of("type", "STRING"));
                ip.put("cons", Map.of("type", "ARRAY", "items", labelQuote(consLabels)));
                ip.put("pros", Map.of("type", "ARRAY", "items", labelQuote(prosLabels)));
                ip.put("failure", Map.of("type", "OBJECT", "properties", fp, "required", new ArrayList<>(fp.keySet())));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", "OBJECT");
                item.put("properties", ip);
                item.put("required", List.of("review_id", "cons", "pros", "failure"));
                return list(gemini.call(sb.toString(), Map.of("type", "ARRAY", "items", item)));
            });
        }
        for (List<Object> part : parallel(labelJobs)) answers.addAll(part);

        // ③ 검증·집계
        Map<String, Map<String, String>> consHits = new LinkedHashMap<>(), prosHits = new LinkedHashMap<>();
        consLabels.forEach(l -> consHits.put(l, new LinkedHashMap<>()));
        prosLabels.forEach(l -> prosHits.put(l, new LinkedHashMap<>()));
        List<Object> critical = new ArrayList<>(), durability = new ArrayList<>(), excludedFailures = new ArrayList<>();
        int rejected = 0;
        Set<String> seen = new HashSet<>();
        for (Object o : answers) {
            Map<String, Object> m = map(o);
            String id = String.valueOf(m.get("review_id"));
            if (!seen.add(id)) continue;
            Map<String, Object> row = byId.get(id);
            if (row == null) continue;
            List<Object> c = new ArrayList<>(), p = new ArrayList<>();
            rejected += addVerified(m.get("cons"), consHits, row, id, c);
            rejected += addVerified(m.get("pros"), prosHits, row, id, p);
            row.put("consLabels", c);
            row.put("prosLabels", p);
            Map<String, Object> f = decideFailure(m.get("failure"), row);
            if (f != null && "근거 없음".equals(f.get("decision"))) { rejected++; f = null; }
            if (f != null) {
                f.put("reviewId", id);
                f.put("rating", row.get("rating"));
                f.put("labels", c.stream().map(x -> map(x).get("label")).toList());
                row.put("failureDecision", f.get("decision"));
                if ("치명".equals(f.get("decision"))) critical.add(f);
                else if ("내구성".equals(f.get("decision"))) durability.add(f);
                else excludedFailures.add(f);
            }
        }
        critical.sort(Comparator.comparingInt(x -> num(map(x).get("rating"))));

        Set<String> quotedIds = new HashSet<>();
        List<Object> consTop = buildGroups(consHits, byId, n, true, quotedIds);
        List<Object> prosTop = buildGroups(prosHits, byId, n, false, quotedIds);

        // ④ 판정 문장 (코드가 센 숫자만 넘김)
        StringBuilder facts = new StringBuilder();
        facts.append("유효 리뷰 ").append(n).append("개 중 긍정 ").append(positive).append("개, ")
             .append("제품 결함으로 사용할 수 없게 된 경험(치명) ").append(critical.size()).append("개, ")
             .append("1년 이상 사용 후 고장 ").append(durability.size()).append("개\n");
        for (Object o : consTop) facts.append("단점 '").append(map(o).get("label")).append("': ").append(map(o).get("mentions")).append("개 리뷰에서 언급\n");
        for (Object o : prosTop) facts.append("장점 '").append(map(o).get("label")).append("': ").append(map(o).get("mentions")).append("개 리뷰에서 언급\n");
        String prompt4 = "아래 숫자는 리뷰를 직접 세어 확정한 값이다.\n" + facts
            + "\n구매를 고민하는 사람에게 3문장 이내로 판정을 써라.\n"
            + "  · 숫자는 위에 있는 것만 쓰고, 반드시 '유효 리뷰 " + n + "개 중 n개' 처럼 기준을 붙여라.\n"
            + "  · '전체 구매자의 몇 %', '대부분의 사용자' 같은 표현은 쓰지 마라.\n"
            + "  · 장점 1~2개, 가장 많이 나온 단점 1~2개, 치명 경험이 있으면 그 사실을 함께 말하라.";
        Map<String, Object> v = map(gemini.call(prompt4, Map.of("type", "OBJECT",
                "properties", Map.of("verdict", Map.of("type", "STRING")), "required", List.of("verdict"))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("analyzedCount", n);
        out.put("positiveCount", positive);
        out.put("verdict", v.get("verdict"));
        out.put("criticalCount", critical.size());
        out.put("critical", critical);
        out.put("criticalRule", CRITICAL_RULE);
        out.put("durability", durability);
        out.put("excludedFailures", excludedFailures);
        out.put("consTop", consTop);
        out.put("prosTop", prosTop);
        out.put("rejectedMarks", rejected);
        return out;
    }

    // =====================================================================
    // [9] 화면용 결과
    // =====================================================================
    private Map<String, Object> buildScreen(Map<String, Object> saved, String productName) throws Exception {
        Map<String, Object> s = map(saved.get("summary"));
        Map<String, Object> cov = map(saved.get("coverage"));
        int n = num(s.get("analyzedCount"));
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Object o : list(saved.get("reviews"))) byId.put(String.valueOf(map(o).get("reviewId")), map(o));

        // 화면에는 최소 minM개 리뷰가 말한 묶음만 올림 (1개짜리는 우연일 수 있음)
        int minM = n >= 150 ? 3 : 2;
        List<Object> allCons = list(s.get("consTop")).stream().filter(o -> num(map(o).get("mentions")) >= minM).toList();
        List<Object> prosAll = list(s.get("prosTop")).stream().filter(o -> num(map(o).get("mentions")) >= minM).toList();
        List<Object> consG = new ArrayList<>(allCons.subList(0, Math.min(SCREEN_CONS, allCons.size())));
        List<Object> prosG = new ArrayList<>(prosAll.subList(0, Math.min(SCREEN_PROS, prosAll.size())));

        // ⓪ 장점과 정면으로 부딪히는 단점 (리뷰 5개 이상이면 순위 밖이어도 넣음)
        Map<String, String> conflict = new LinkedHashMap<>();
        List<String> prosLabels = prosG.stream().map(o -> String.valueOf(map(o).get("label"))).toList();
        List<String> consLabels = allCons.stream().map(o -> String.valueOf(map(o).get("label"))).toList();
        if (!prosLabels.isEmpty() && !consLabels.isEmpty()) {
            String p0 = "장점 목록: " + prosLabels + "\n단점 목록: " + consLabels + "\n"
                + "같은 성질을 서로 반대로 말하는 (장점, 단점) 쌍만 골라라. 예) '조용함' ↔ '작동 소음', '가벼움' ↔ '무거운 무게'.\n"
                + "주제가 다르면 고르지 마라. 없으면 빈 배열.";
            Map<String, Object> pair = new LinkedHashMap<>();
            pair.put("type", "OBJECT");
            pair.put("properties", Map.of("pro", enumOrString(prosLabels), "con", enumOrString(consLabels)));
            pair.put("required", List.of("pro", "con"));
            for (Object o : list(gemini.call(p0, Map.of("type", "ARRAY", "items", pair))))
                conflict.put(String.valueOf(map(o).get("con")), String.valueOf(map(o).get("pro")));
            for (Object o : allCons) {
                String l = String.valueOf(map(o).get("label"));
                if (conflict.containsKey(l) && !consG.contains(o) && num(map(o).get("mentions")) >= 5) consG.add(o);
            }
        }

        // ① 대표 문장 후보 → ② Gemini 주제 확인 → ③ 선택
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Object o : consG) groups.add(candidates(map(o), byId, "consLabels", true));
        for (Object o : prosG) groups.add(candidates(map(o), byId, "prosLabels", false));
        Map<Integer, List<Integer>> valid = new HashMap<>();
        boolean anyCand = groups.stream().anyMatch(g -> !list(g.get("cands")).isEmpty());
        if (anyCand) {
            StringBuilder sb = new StringBuilder("각 주제마다 후보 문장들이 있다. 문장이 그 주제를 '직접' 말하면 번호를 고르고,\n"
                + "다른 주제이거나 반대 뜻이거나 가정·남의 이야기면 고르지 마라.\n\n");
            for (int g = 0; g < groups.size(); g++) {
                Map<String, Object> gr = groups.get(g);
                sb.append("[주제 ").append(g).append("] ").append(gr.get("kind")).append(" '").append(gr.get("label")).append("'\n");
                List<Object> cs = list(gr.get("cands"));
                for (int c = 0; c < cs.size(); c++) sb.append("  ").append(c).append(") ").append(map(cs.get(c)).get("text")).append("\n");
            }
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("type", "OBJECT");
            it.put("properties", Map.of("topic", Map.of("type", "INTEGER"), "valid", Map.of("type", "ARRAY", "items", Map.of("type", "INTEGER"))));
            it.put("required", List.of("topic", "valid"));
            for (Object o : list(gemini.call(sb.toString(), Map.of("type", "ARRAY", "items", it)))) {
                Map<String, Object> m = map(o);
                List<Integer> v = new ArrayList<>();
                for (Object x : list(m.get("valid"))) v.add(num(x));
                valid.put(num(m.get("topic")), v);
            }
        }
        Set<String> used = new HashSet<>();
        List<Object> cons = new ArrayList<>(), pros = new ArrayList<>();
        for (int g = 0; g < groups.size(); g++) {
            Map<String, Object> gr = groups.get(g);
            List<Object> cs = list(gr.get("cands"));
            Map<String, Object> pick = null;
            for (int pass = 0; pass < 2 && pick == null; pass++)
                for (int c : valid.getOrDefault(g, List.of())) {
                    if (c < 0 || c >= cs.size()) continue;
                    Map<String, Object> cand = map(cs.get(c));
                    if (pass == 0 && used.contains(cand.get("reviewId"))) continue;
                    pick = cand; break;
                }
            if (pick != null) used.add(String.valueOf(pick.get("reviewId")));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", gr.get("label"));
            row.put("mentions", num(gr.get("mentions")));
            row.put("quote", pick);
            if ("단점".equals(gr.get("kind")) && conflict.containsKey(String.valueOf(gr.get("label"))))
                row.put("conflictsWith", conflict.get(String.valueOf(gr.get("label"))));
            row.put("reviewIds", gr.get("reviewIds"));
            ("단점".equals(gr.get("kind")) ? cons : pros).add(row);
        }

        // ④ 고장
        List<Object> crit = list(s.get("critical"));
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Object o : crit) byType.merge(String.valueOf(map(o).get("failureType")), 1, Integer::sum);
        StringBuilder typeLine = new StringBuilder();
        byType.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue())
              .forEach(e -> typeLine.append(typeLine.length() > 0 ? " · " : "").append(e.getKey()).append(" ").append(e.getValue()));
        long known = crit.stream().filter(o -> !"알 수 없음".equals(map(o).get("period"))).count();
        List<Object> sorted = new ArrayList<>(crit);
        sorted.sort(Comparator.comparingInt((Object o) -> num(map(o).get("rating")))
                .thenComparing(o -> "알 수 없음".equals(map(o).get("period")) ? 1 : 0)
                .thenComparingInt(o -> String.valueOf(map(o).get("failureQuote")).length()));
        List<Object> fq = new ArrayList<>();
        Set<Object> types = new HashSet<>();
        for (Object o : sorted) {
            Map<String, Object> c = map(o);
            if (fq.size() >= 2) break;
            if (types.contains(c.get("failureType")) || String.valueOf(c.get("failureQuote")).length() > 45) continue;
            types.add(c.get("failureType"));
            fq.add(Map.of("reviewId", c.get("reviewId"), "rating", num(c.get("rating")), "text", c.get("failureQuote")));
        }
        Map<String, Object> failures = new LinkedHashMap<>();
        failures.put("count", crit.size());
        failures.put("typeLine", typeLine.toString());
        failures.put("periodLine", known > 0 ? "기간이 적힌 " + known + "개는 모두 구매 후 1년 안에 발생" : "");
        failures.put("quotes", fq);
        failures.put("reviewIds", crit.stream().map(o -> map(o).get("reviewId")).toList());

        // ⑤ 한 줄 판단
        StringBuilder facts = new StringBuilder("유효 리뷰 " + n + "개 분석 결과 (숫자 = 그 내용을 말한 리뷰 수)\n");
        for (Object o : prosG) facts.append("장점 ").append(map(o).get("label")).append(": ").append(num(map(o).get("mentions"))).append("\n");
        for (Object o : consG) facts.append("단점 ").append(map(o).get("label")).append(": ").append(num(map(o).get("mentions"))).append("\n");
        // 고장 비율에 맞는 어조를 코드에서 정해 줌 (모델이 과장하지 않게)
        double failRate = n > 0 ? (double) crit.size() / n : 0;
        String failRule;
        if (crit.isEmpty())        failRule = "고장 경험은 없음. 고장 얘기는 쓰지 말고 가장 많이 나온 단점을 20자 안팎으로";
        else if (failRate < 0.05)  failRule = "고장 경험은 드묾. '드물지만 고장 사례가 있어요'처럼 담담하게 20자 안팎. '적지 않다', '많다', '자주' 금지";
        else if (failRate < 0.10)  failRule = "고장 경험이 가끔 있음. '가끔 고장 사례가 보여요'처럼 20자 안팎. '많다' 금지";
        else                       failRule = "고장 경험이 적지 않음. '고장 경험담이 적지 않아요'처럼 20자 안팎";
        facts.append("고장으로 못 쓰게 된 경험: ").append(crit.size()).append("\n");
        String prompt = facts + "\n구매를 고민하는 사람에게 줄 한 줄 판단을 3조각으로 써라. 숫자는 쓰지 마라. 존댓말 '~해요' 체.\n"
            + "- strength: 확실한 장점 (예: '조용하고 가벼운 건 확실해요') 20자 안팎\n"
            + "- tradeoff: 감수해야 할 점 (예: '대신 가격과 크기는 감수해야 하고') 25자 안팎\n"
            + "- warning : " + failRule + "\n"
            + "위 목록에 없는 장단점은 지어내지 마라. 단점이 하나도 없으면 tradeoff는 '눈에 띄는 단점은 적고'처럼 써라.";
        Map<String, Object> hl = map(gemini.call(prompt, Map.of("type", "OBJECT",
                "properties", Map.of("strength", Map.of("type", "STRING"), "tradeoff", Map.of("type", "STRING"),
                                     "warning", Map.of("type", "STRING")),
                "required", List.of("strength", "tradeoff", "warning"))));

        Map<String, Object> ex = map(cov.get("excluded"));
        String footer = "분석 범위: 유효 리뷰 " + n + "개 (체험단 " + num(ex.get("sponsored")) + "개·글 없는 리뷰 제외) · "
                + "숫자는 \"이 내용을 말한 리뷰 수\"이고 전체 구매자 비율이 아니에요 · 네이버 최신순·랭킹순 수집 · 리뷰 원문은 보관 안 함";

        Map<String, Object> screen = new LinkedHashMap<>();
        screen.put("productName", productName);
        screen.put("headline", hl);
        screen.put("satisfied", Map.of("count", num(s.get("positiveCount")), "total", n));
        screen.put("failures", failures);
        screen.put("cons", cons);
        screen.put("pros", pros);
        screen.put("footer", footer);
        return screen;
    }

    /**
     * Gemini 요청 여러 개를 동시에 보내고 보낸 순서대로 결과를 모은다.
     * 예전에는 하나씩 보내고 3초씩 쉬어서, 리뷰 200개면 AI 분석만 몇 분씩 걸렸다.
     * 한꺼번에 너무 많이 보내면 429(요청 과다)가 나므로 동시에 PARALLEL 개까지만.
     * 429·503 은 GeminiClient 가 알아서 기다렸다 다시 보낸다.
     */
    private static final int PARALLEL = 4;

    private static <T> List<T> parallel(List<Callable<T>> jobs) throws Exception {
        if (jobs.size() <= 1) {
            List<T> one = new ArrayList<>();
            for (Callable<T> j : jobs) one.add(j.call());
            return one;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(PARALLEL, jobs.size()));
        try {
            List<T> out = new ArrayList<>();
            for (Future<T> f : pool.invokeAll(jobs)) {
                try {
                    out.add(f.get());
                } catch (ExecutionException e) {
                    throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // ===================== PipelineTest 에서 그대로 옮긴 보조 함수 =====================

    private static Map<String, Object> candidates(Map<String, Object> g, Map<String, Map<String, Object>> byId,
                                                  String field, boolean cons) {
        String label = String.valueOf(g.get("label"));
        List<Map<String, Object>> l = new ArrayList<>();
        for (Object id : list(g.get("reviewIds"))) {
            Map<String, Object> r = byId.get(String.valueOf(id));
            if (r == null || r.get(field) == null) continue;
            for (Object m : list(r.get(field))) {
                Map<String, Object> mk = map(m);
                String q = String.valueOf(mk.get("quote")).trim();
                if (!label.equals(mk.get("label")) || q.length() < 10 || q.length() > 70) continue;
                l.add(Map.of("reviewId", String.valueOf(id), "rating", num(r.get("rating")), "text", q));
            }
        }
        l.sort(Comparator.comparingInt((Map<String, Object> m) -> (cons ? 1 : -1) * num(m.get("rating")))
                .thenComparingInt(m -> Math.abs(String.valueOf(m.get("text")).length() - 28)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", cons ? "단점" : "장점");
        out.put("label", label);
        out.put("mentions", num(g.get("mentions")));
        out.put("reviewIds", g.get("reviewIds"));
        out.put("cands", new ArrayList<>(l.subList(0, Math.min(6, l.size()))));
        return out;
    }

    private static Map<String, Object> decideFailure(Object failureObj, Map<String, Object> row) {
        if (failureObj == null) return null;
        Map<String, Object> f = map(failureObj);
        if (!Boolean.TRUE.equals(f.get("has_failure"))) return null;
        Map<String, Object> d = new LinkedHashMap<>();
        String fq = String.valueOf(f.get("failure_quote"));
        if (!inOriginal(row, fq)) { d.put("decision", "근거 없음"); return d; }
        String cause = String.valueOf(f.get("cause")), cq = String.valueOf(f.get("cause_quote"));
        String period = String.valueOf(f.get("period")), pq = String.valueOf(f.get("period_quote"));
        if ("사용자 과실·사고".equals(cause) && !inOriginal(row, cq)) { cause = "알 수 없음"; cq = ""; }
        if (!"알 수 없음".equals(period) && !inOriginal(row, pq)) { period = "알 수 없음"; pq = ""; }
        boolean repeated = Boolean.TRUE.equals(f.get("repeated"));
        String decision, reason;
        if ("사용자 과실·사고".equals(cause)) {
            decision = "제외"; reason = "② 사용자 과실·사고 (근거: \"" + cq + "\")";
        } else if ("1년 이상".equals(period)) {
            decision = "내구성"; reason = "③ 1년 이상 사용 후 고장" + (repeated ? ", 반복 고장" : "") + " (근거: \"" + pq + "\")";
        } else {
            decision = "치명"; reason = "④ 제품 고장, 사용 기간 " + period + (repeated ? ", 반복 고장" : "");
        }
        d.put("decision", decision);
        d.put("reason", reason);
        d.put("failureType", f.get("failure_type"));
        d.put("failureQuote", fq);
        d.put("cause", cause);
        d.put("causeQuote", cq);
        d.put("period", period);
        d.put("periodQuote", pq);
        d.put("repeated", repeated);
        return d;
    }

    private static int addVerified(Object marks, Map<String, Map<String, String>> hits,
                                   Map<String, Object> row, String id, List<Object> kept) {
        int bad = 0;
        if (marks == null) return 0;
        for (Object o : list(marks)) {
            Map<String, Object> mk = map(o);
            String label = String.valueOf(mk.get("label")), quote = String.valueOf(mk.get("quote"));
            if (!hits.containsKey(label)) continue;
            if (!inOriginal(row, quote)) { bad++; continue; }
            if (hits.get(label).containsKey(id)) continue;
            hits.get(label).put(id, quote);
            kept.add(Map.of("label", label, "quote", quote));
        }
        return bad;
    }

    private static boolean inOriginal(Map<String, Object> row, String text) {
        String t = norm(text == null ? "" : text);
        if (t.length() < 2) return false;
        return norm(String.valueOf(row.get("content"))).contains(t) || norm(String.valueOf(row.get("title"))).contains(t);
    }

    private static Map<String, Object> labelQuote(List<String> labels) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "OBJECT");
        m.put("properties", Map.of("label", enumOrString(labels), "quote", Map.of("type", "STRING")));
        m.put("required", List.of("label", "quote"));
        return m;
    }

    private static List<Object> buildGroups(Map<String, Map<String, String>> hits, Map<String, Map<String, Object>> byId,
                                            int n, boolean cons, Set<String> quotedIds) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : hits.entrySet()) {
            Map<String, String> members = e.getValue();
            if (members.isEmpty()) continue;
            Map<Integer, Integer> byStar = new TreeMap<>(Comparator.reverseOrder());
            for (String id : members.keySet()) byStar.merge(num(byId.get(id).get("rating")), 1, Integer::sum);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", e.getKey());
            m.put("mentions", members.size());
            m.put("byStar", byStar);
            m.put("reviewIds", new ArrayList<>(members.keySet()));
            result.add(m);
        }
        result.sort((a, b) -> num(b.get("mentions")) - num(a.get("mentions")));
        return new ArrayList<>(result);
    }

    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) + "…" : s; }

    private static List<String> topLabels(Object o, int max) {
        List<String> l = new ArrayList<>();
        if (o != null) for (Object x : list(o)) { String s = String.valueOf(x).trim(); if (!s.isEmpty() && !l.contains(s)) l.add(s); }
        return l.size() > max ? new ArrayList<>(l.subList(0, max)) : l;
    }

    private static Map<String, Object> enumOrString(List<String> labels) {
        return labels.isEmpty() ? Map.of("type", "STRING") : Map.of("type", "STRING", "enum", labels);
    }

    /** 비교용: 공백과 문장부호를 모두 지운다 (PipelineTest.norm 과 같음) */
    public static String norm(String s) {
        return s.replaceAll("[\\s\\p{Punct}·~…!?。、]", "");
    }
}
