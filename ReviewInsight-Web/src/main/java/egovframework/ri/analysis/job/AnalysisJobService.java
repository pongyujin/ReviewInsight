package egovframework.ri.analysis.job;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;

import org.springframework.stereotype.Service;

import egovframework.ri.analysis.engine.GeminiClient;
import egovframework.ri.analysis.engine.NaverCollector;
import egovframework.ri.analysis.engine.ReviewAnalyzer;

/**
 * 새 상품 분석: 요청 접수 → (백그라운드) 수집 → 정리·표본 → AI 분석 → 저장.
 * 진행 상태는 ANALYSIS_HISTORY 한 행에 계속 덮어쓰고, 화면은 3초마다 그 행을 읽는다.
 * 분석은 한 번에 하나씩 차례로 (Gemini·Apify 한도 보호).
 */
@Service("analysisJobService")
public class AnalysisJobService {

    public static final int DAILY_LIMIT = 10;      // 회원당 하루 요청 수
    public static final int REUSE_DAYS = 7;        // 이 기간 안에 분석한 상품이면 결과 재사용

    @Resource(name = "analysisJobMapper")
    private AnalysisJobMapper mapper;

    @Resource(name = "analysisResultSaver")
    private AnalysisResultSaver saver;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "review-analysis");
        t.setDaemon(true);
        return t;
    });

    /** 서버가 켜질 때: 지난번에 돌다가 멈춘 요청은 실패로 정리 */
    @PostConstruct
    public void init() {
        try { mapper.failUnfinished(); } catch (Exception ignore) { /* DB 가 아직 없을 수도 있음 */ }
    }

    @PreDestroy
    public void shutdown() { worker.shutdownNow(); }

    public boolean userExists(String userId) { return userId != null && mapper.countUser(userId) > 0; }

    // ------------------------------------------------------------------ 요청 접수
    /** @return 접수된 분석 번호 */
    public long request(String userId, String url, int sampleSize) {
        String pid = NaverCollector.productId(url);
        if (pid == null)
            throw new IllegalArgumentException("네이버 쇼핑 상품 주소가 아니에요.\n예) https://smartstore.naver.com/가게이름/products/1234567890");
        if (sampleSize != 100 && sampleSize != 200 && sampleSize != 300) sampleSize = 100;
        if (mapper.countTodayRequests(userId) >= DAILY_LIMIT)
            throw new IllegalStateException("오늘 분석 요청을 " + DAILY_LIMIT + "번 다 썼어요. 내일 다시 요청해 주세요.");

        // 상품: 처음 보는 상품이면 등록 (이름은 수집하면서 채움)
        Map<String, Object> p = mapper.selectProduct(pid);
        long productSeq;
        if (p == null) {
            Map<String, Object> np = new HashMap<>();
            np.put("mallProductId", pid);
            np.put("productNm", "네이버 상품 " + pid);
            np.put("productUrl", url.trim());
            np.put("userId", userId);
            mapper.insertProduct(np);
            productSeq = ((Number) np.get("productSeq")).longValue();
        } else {
            productSeq = ((Number) p.get("PRODUCT_SEQ")).longValue();
        }

        Map<String, Object> h = new HashMap<>();
        h.put("productSeq", productSeq);
        h.put("userId", userId);
        h.put("analysisType", sampleSize >= 200 ? "DEEP" : "QUICK");
        h.put("reqSampleCnt", sampleSize);
        h.put("aiModel", GeminiClient.MODEL);

        // 최근에 같거나 더 많은 리뷰 수로 분석한 상품이면 수집·AI 분석 없이 그 결과를 보여 준다 (크레딧 절약)
        // 더 많은 리뷰 수를 고르면 7일 안이어도 새로 분석한다 (결과 화면의 "다시 분석")
        Long recent = mapper.selectRecentDone(productSeq, REUSE_DAYS, sampleSize);
        if (recent != null) {
            h.put("statusCd", "DONE");
            h.put("progressPct", 100);
            h.put("stepTxt", "최근 " + REUSE_DAYS + "일 안에 같거나 더 많은 리뷰로 분석한 결과를 보여 줘요");
            h.put("reusedSeq", recent);
            mapper.insertHistory(h);
            return ((Number) h.get("analysisSeq")).longValue();
        }

        h.put("statusCd", "REQUESTED");
        h.put("progressPct", 2);
        h.put("stepTxt", "순서를 기다리는 중");
        mapper.insertHistory(h);
        long seq = ((Number) h.get("analysisSeq")).longValue();
        final int size = sampleSize;
        worker.submit(() -> runJob(seq, productSeq, pid, url.trim(), size));
        return seq;
    }

    // ------------------------------------------------------------------ 백그라운드 작업
    private void runJob(long seq, long productSeq, String pid, String url, int sampleSize) {
        try {
            // 1) 수집: 최신순·랭킹순 각각 sampleSize 개 → 합쳐서 중복 제거
            update(seq, "COLLECTING", 5, "Apify로 네이버 리뷰 수집", null);
            NaverCollector collector = new NaverCollector();
            AtomicInteger runs = new AtomicInteger();
            NaverCollector.Result col = collector.collect(url, List.of("RECENT", "RANKING"), sampleSize, () -> {
                int done = runs.incrementAndGet();
                update(seq, null, 5 + 10 * done, "Apify로 네이버 리뷰 수집 (" + done + " / 2)", null);
            });
            if (col.reviews.isEmpty()) throw new IllegalStateException("이 상품은 리뷰를 하나도 받지 못했어요. 리뷰가 없거나 수집이 막힌 상품일 수 있어요. 다른 상품으로 해 주세요.");

            Map<String, Object> pu = new HashMap<>();
            pu.put("productSeq", productSeq);
            pu.put("productNm", col.productName.length() > 300 ? col.productName.substring(0, 300) : col.productName);
            pu.put("productUrl", url);
            pu.put("imageUrl", col.imageUrl);                         // 주소만. 사진 파일은 저장 안 함
            if (!col.totalByStar.isEmpty())
                for (int s = 1; s <= 5; s++) pu.put("star" + s, col.totalByStar.getOrDefault(s, 0));
            mapper.updateProduct(pu);
            saver.saveReviews(productSeq, col.reviews);

            Map<String, Object> cnt = new HashMap<>();
            cnt.put("collectedCnt", col.reviews.size());
            update(seq, "CLEANING", 28, "빈 리뷰·체험단 리뷰 제외, 별점 비율대로 표본 추출", cnt);

            // 2) 분석 (Gemini 호출마다 진행률 갱신)
            AtomicInteger calls = new AtomicInteger();
            int[] total = {0};
            ReviewAnalyzer[] holder = new ReviewAnalyzer[1];
            GeminiClient gemini = new GeminiClient(() -> {
                int done = calls.incrementAndGet();
                int pct = total[0] == 0 ? 35 : 35 + Math.min(55, 55 * done / total[0]);
                Map<String, Object> c = new HashMap<>();
                c.put("aiCallDone", done);
                update(seq, null, pct, null, c);
            });
            holder[0] = new ReviewAnalyzer(gemini, (status, text) -> {
                if (!"ANALYZING".equals(status)) return;
                ReviewAnalyzer a = holder[0];
                total[0] = ReviewAnalyzer.expectedCalls(a.sampleCount);
                Map<String, Object> c = new HashMap<>();
                c.put("validCnt", a.validCount);
                c.put("exclNoTextCnt", a.noTextCount);
                c.put("exclSponsorCnt", a.sponsoredCount);
                c.put("sampleCnt", a.sampleCount);
                c.put("aiCallTotal", total[0]);
                AI_START.putIfAbsent(seq, System.currentTimeMillis());   // 남은 시간 계산용
                update(seq, "ANALYZING", 35, text, c);
            });
            String name = col.productName.isEmpty() ? "네이버 상품 " + pid : col.productName;
            Map<String, Object> result = holder[0].run(col.reviews, col.totalByStar, sampleSize, name, pid);

            // 3) 저장
            update(seq, "SAVING", 95, "결과를 DB에 저장", null);
            saver.saveResult(seq, productSeq, result);
            Map<String, Object> c = new HashMap<>();
            c.put("validCnt", holder[0].validCount);
            update(seq, "DONE", 100, "분석 완료", c);
            AI_START.remove(seq);
        } catch (Throwable e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            e.printStackTrace();
            Map<String, Object> c = new HashMap<>();
            c.put("errorMsg", msg.length() > 1000 ? msg.substring(0, 1000) : msg);
            update(seq, "FAILED", null, "중단됨", c);
            AI_START.remove(seq);
        }
    }

    private void update(long seq, String status, Integer pct, String step, Map<String, Object> extra) {
        try {
            Map<String, Object> h = new HashMap<>();
            if (extra != null) h.putAll(extra);
            h.put("analysisSeq", seq);
            h.put("statusCd", status);
            h.put("progressPct", pct);
            h.put("stepTxt", step);
            mapper.updateHistory(h);
        } catch (Exception e) {
            e.printStackTrace();       // 진행률 기록 실패는 분석을 멈추지 않는다
        }
    }

    // ------------------------------------------------------------------ 진행 화면용
    /** 분석 번호 → AI 분석을 시작한 시각 (서버 메모리. 재시작하면 사라지지만 그땐 진행 중 분석도 실패 처리됨) */
    private static final java.util.Map<Long, Long> AI_START = new java.util.concurrent.ConcurrentHashMap<>();

    /** AI 단계 남은 시간 어림: 지금까지 걸린 시간 ÷ 끝난 요청 수 × 남은 요청 수 */
    public static String aiEta(Map<String, Object> h) {
        int done = num(h.get("AI_CALL_DONE")), total = num(h.get("AI_CALL_TOTAL"));
        if (total <= 0) return "";
        if (done >= total) return "거의 끝났어요";
        Object seqObj = h.get("ANALYSIS_SEQ");
        Long start = seqObj instanceof Number ? AI_START.get(((Number) seqObj).longValue()) : null;
        if (start == null || done == 0) return "보통 1~3분 걸려요";
        double sec = (System.currentTimeMillis() - start) / 1000.0 / done * (total - done);
        if (sec < 50) return "1분 안에 끝나요";
        return "약 " + Math.round(sec / 60.0) + "분 남았어요";
    }

    /** reqId 가 없으면 이 회원의 가장 최근 요청 */
    public Map<String, Object> history(String userId, Long seq) {
        return seq == null ? mapper.selectLatestHistory(userId) : mapper.selectHistory(seq, userId);
    }

    public List<Map<String, Object>> myHistory(String userId) { return mapper.selectMyHistory(userId); }

    /** 진행 단계 5칸 (ds_Step) */
    public static List<Map<String, Object>> steps(Map<String, Object> h) {
        String st = String.valueOf(h.get("STATUS_CD"));
        boolean reused = num(h.get("REUSED_SEQ")) > 0;
        String[] codes = {"REQUESTED", "COLLECTING", "CLEANING", "ANALYZING", "SAVING"};
        int now = 0;
        for (int i = 0; i < codes.length; i++) if (codes[i].equals(st)) now = i;
        if ("DONE".equals(st)) now = 5;

        String[] names = {"URL 확인", "리뷰 수집", "정제 · 표본", "AI 분석", "결과 저장"};
        String[] desc = {
            "상품 ID " + h.get("MALL_PRODUCT_ID"),
            num(h.get("COLLECTED_CNT")) >= 0 ? "리뷰 " + num(h.get("COLLECTED_CNT")) + "개 받음" : "Apify로 원문 수집",
            num(h.get("SAMPLE_CNT")) >= 0 ? "유효 " + num(h.get("VALID_CNT")) + "개 중 " + num(h.get("SAMPLE_CNT")) + "개 추출"
                                         : "빈 리뷰 제외, 표본 추출",
            "Gemini로 묶음·근거 분석",
            "DB 저장 후 화면 표시"};
        if (reused) desc[1] = desc[2] = desc[3] = "최근 결과 재사용";

        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String kind, state;
            if ("FAILED".equals(st)) {
                kind = i < failedAt(h) ? "DONE" : i == failedAt(h) ? "NOW" : "WAIT";
                state = i < failedAt(h) ? "완료" : i == failedAt(h) ? "실패" : "-";
            } else if (i < now) { kind = "DONE"; state = "완료"; }
            else if (i == now) {
                kind = "NOW";
                state = i == 3 && num(h.get("AI_CALL_TOTAL")) > 0
                        ? num(h.get("AI_CALL_DONE")) + " / " + num(h.get("AI_CALL_TOTAL")) + " · " + aiEta(h) : "진행 중";
            } else { kind = "WAIT"; state = "대기"; }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("NAME", names[i]);
            m.put("DESC_TXT", desc[i]);
            m.put("STATE_TXT", state);
            m.put("KIND", kind);
            out.add(m);
        }
        return out;
    }

    /** 실패한 단계 추정: 받은 리뷰 수가 없으면 수집, 표본이 없으면 정제, 그다음은 AI 분석 */
    public static int failedAt(Map<String, Object> h) {         // 관리자 수집 현황도 같은 규칙을 씀
        if (num(h.get("COLLECTED_CNT")) < 0) return 1;
        if (num(h.get("SAMPLE_CNT")) < 0) return 2;
        return num(h.get("AI_CALL_DONE")) >= num(h.get("AI_CALL_TOTAL")) && num(h.get("AI_CALL_TOTAL")) > 0 ? 4 : 3;
    }

    /** 숫자 4칸 (ds_Count) */
    public static List<Map<String, Object>> counts(Map<String, Object> h) {
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(count("수집한 리뷰", num(h.get("COLLECTED_CNT")), "건"));
        out.add(count("유효 리뷰", num(h.get("VALID_CNT")), "건"));
        out.add(count("분석 표본", num(h.get("SAMPLE_CNT")), "건"));
        int total = num(h.get("AI_CALL_TOTAL"));
        Map<String, Object> ai = new LinkedHashMap<>();
        ai.put("LABEL", "AI 분석 진행");       // Gemini 에 나눠 보낸 질문 묶음 수 (하루 분석 횟수와 다름)
        ai.put("VALUE", total > 0 ? num(h.get("AI_CALL_DONE")) + " / " + total + "묶음" : "-");
        out.add(ai);
        return out;
    }

    private static Map<String, Object> count(String label, int v, String unit) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("LABEL", label);
        m.put("VALUE", v < 0 ? "-" : String.format("%,d", v) + unit);
        return m;
    }

    /** 내 요청 목록의 상태 글자 */
    public static String stateText(Map<String, Object> h) {
        String st = String.valueOf(h.get("STATUS_CD"));
        if ("DONE".equals(st)) return num(h.get("REUSED_SEQ")) > 0 ? "결과 재사용" : "완료";
        if ("FAILED".equals(st)) return "실패";
        return "진행 중";
    }

    private static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
}
