import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * Review Insight - 3단계: 수집 → 정리 → 표본 추출 → Gemini 분류 → 집계 (DB 없이 한 번에)
 *
 * 흐름
 *   [1] 리뷰 가져오기   : USE_LOCAL=false 면 Apify 비동기 실행 후 저장, 그다음 저장된 파일들을 합침
 *   [2] 정리            : 본문 없는 리뷰 제외, HTML 문자 풀기, 작성자 정보 버리기
 *   [3] 표본 추출       : 상품 전체 별점 비율에 맞춰 뽑기 (최대 SAMPLE_SIZE개)
 *   [4] Gemini 분류     : BATCH_SIZE개씩 묶어서 요청
 *   [5] 집계            : 감정/불만 유형별 개수와 비율 (나중엔 SQL GROUP BY가 할 일)
 *   [6] 상품 요약       : 분류 결과를 모아 Gemini가 한 줄 판정·큰 단점·아쉬운 점·좋은 점 정리
 *   [7] 저장            : result.json (작성자 정보 없음)
 *
 * 필요한 환경변수: GEMINI_API_KEY (항상), APIFY_TOKEN (USE_LOCAL=false 일 때만)
 * 같은 폴더에 MiniJson.java 가 있어야 한다.
 */
public class PipelineTest {

    // ===================== 설정값 =====================

    // true : 이미 저장된 파일들만 읽는다 (Apify 크레딧 0원, 개발할 때)
    // false: Apify를 한 번 실행해서 COLLECT_FILE 로 저장한 뒤, 파일들을 합쳐서 분석한다
    private static final boolean USE_LOCAL = true;

    // 정렬: "newest"(최신순) 또는 "best"(도움순). 콘솔 Sort by 의 두 가지.
    // 도움순은 길고 자세한 리뷰가 위에 오고, 불만 리뷰도 섞일 가능성이 높다.
    private static final String SORT = "newest";  // "newest" 또는 "best" (둘 다 콘솔에서 확인한 값)
    // 도움순은 길고 홍보성 있는 리뷰로 쏠려서(105개 중 약 60%), 실제 분포에 가까운 최신순을 기준으로 한다.

    // 이번에 Apify로 모을 별점. 빈 목록이면 전체 별점. 값은 문자열 "1"~"5".
    // ※ 별점 필터를 넣으면 쿠팡 응답이 막혀서 0개가 오는 현상 확인 (2회) → 비워 둔다.
    private static final List<String> COLLECT_STARS = List.of();
    // 수집 방법: "BROWSER" = 크롬을 띄워 쿠팡 페이지에서 직접 (빠르고 무료, 2026-11-13~)
    //           "APIFY"   = Apify 액터 (느리거나 무료 한도 있음)
    private static final String COLLECTOR = "BROWSER";
    private static final String COLLECT_FILE = "reviews_browser.json";

    // 분석할 때 합쳐서 읽을 파일들 (없는 파일은 건너뜀, 같은 리뷰는 한 번만)
    private static final String[] LOCAL_FILES = {"merged_minix.json"};     // DatasetMerger가 만든 유효 리뷰 364개 (읽기만 함, 수정 안 함)

    // 분석 결과 저장 파일. 이미 있으면 Gemini를 다시 부르지 않고 이 파일을 그대로 보여 준다 (재현성)
    private static final String OUTPUT_FILE = "analysis_minix.json";
    private static final boolean REANALYZE = true;    // true 로 바꾸면 Gemini로 새로 분석해서 덮어씀 (이전 결과는 _prev.json 으로 백업)
    // REANALYZE 할 때 [4] 리뷰별 분류(감정·장단점)는 저장된 결과를 다시 쓰고 [7]만 새로 돌린다 (Gemini 호출 8번 절약)
    private static final boolean REUSE_CLASSIFY = true;
    // [7-2] 중간 저장 파일 (분석이 끝나면 자동 삭제)
    private static final String PROGRESS_FILE = "analysis_minix_progress.json";
    private static final String PROGRESS_VERSION = "v6";   // [7-2] 질문 형식이 바뀌면 같이 바꿈

    // true: 저장된 분석 결과(OUTPUT_FILE)는 그대로 두고, 화면에 나갈 "screen" 칸만 만든다 (Gemini 2번)
    //   - 묶음은 저장된 것을 그대로 씀 → 다시 돌려도 묶음이 안 바뀜 (고정)
    //   - 화면 대표 문장이 그 주제가 맞는지 한 번 더 확인
    //   - AI 한 줄 판단을 "장점 / 감수할 점 / 주의할 점" 3칸으로 받음
    private static final boolean SCREEN_ONLY = true;
    private static final boolean REBUILD_SCREEN = false;   // true: screen 칸을 Gemini로 새로 만듦
    private static final int SCREEN_CONS = 5;    // 화면에 보일 아쉬운 점 개수
    private static final int SCREEN_PROS = 4;    // 화면에 보일 좋은 점 개수

    // 이미 돌고 있거나 끝난 Apify 실행을 이어받을 때 runId를 넣는다 (새로 실행하지 않음 = 추가 비용 없음).
    // 비워 두면("") 새로 실행한다.
    private static final String RESUME_RUN_ID = "";

    private static final String PRODUCT_URL = "https://www.coupang.com/vp/products/8658187977";
    private static final int MAX_REVIEWS = 150;   // 본문 있는 리뷰 개수 (150개 ≈ $0.75, 테스트: 20개 5초)
    private static final int SAMPLE_SIZE = 400;   // 분석할 최대 리뷰 수 (계획서 기준)
    private static final int BATCH_SIZE = 50;     // Gemini 한 번에 보낼 리뷰 수
    private static final int LABEL_BATCH = 40;    // [7-2] 은 원문 전체 + 근거 문장을 주고받아서 조금 적게

    private static final String GEMINI_MODEL = "gemini-3.5-flash-lite";
    // 수집 액터 (2026-11-13 교체)
    //   이전: parsebird~coupang-review-scraper → 별점만 있는 리뷰까지 와서 82%가 빈 리뷰, 500개에 31분
    //   지금: zen-studio~coupang-review-scraper → 내용 있는 리뷰만 옴, 20개에 5초
    private static final String APIFY_ACTOR = "zen-studio~coupang-review-scraper";

    private static final String[] COMPLAINT_TYPES =
            {"소음", "크기", "냄새", "가격", "유지비", "성능", "관리", "내구성", "배송", "사용법", "기타", "없음"};

    private static final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    // =================================================

    public static void main(String[] args) throws Exception {

        // ---------- [9] 화면용 결과만 만들기 (SCREEN_ONLY) ----------
        if (SCREEN_ONLY) {
            String key = System.getenv("GEMINI_API_KEY");
            Path out = Path.of(OUTPUT_FILE);
            Map<String, Object> saved = asMap(MiniJson.parse(Files.readString(out, StandardCharsets.UTF_8)));
            // 이미 만든 screen 칸이 있으면 그대로 보여 주기만 한다 (매번 문장이 바뀌지 않게, Gemini 호출 0번)
            if (saved.get("screen") != null && !REBUILD_SCREEN) {
                System.out.println("저장된 화면 결과를 불러왔습니다 (다시 만들려면 REBUILD_SCREEN = true)");
                printScreen(asMap(saved.get("screen")));
                return;
            }
            Files.copy(out, Path.of(OUTPUT_FILE.replace(".json", "_before_screen.json")),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);        // 덮어쓰기 전 백업
            Map<String, Object> screen = buildScreen(saved, key);
            saved.put("screen", screen);                                      // ★ 넥사크로 화면은 이 칸만 읽으면 됨
            Files.writeString(out, MiniJson.stringify(saved), StandardCharsets.UTF_8);
            printScreen(screen);
            System.out.println("\n[9] 저장: " + out.toAbsolutePath() + " (screen 칸 추가)");
            return;
        }

        // ---------- [0] 저장된 분석 결과가 있으면 그대로 보여 주고 끝 (매번 Gemini를 부르지 않음) ----------
        if (!REANALYZE && Files.exists(Path.of(OUTPUT_FILE))) {
            Map<String, Object> saved = asMap(MiniJson.parse(Files.readString(Path.of(OUTPUT_FILE), StandardCharsets.UTF_8)));
            System.out.println("저장된 분석 결과를 불러왔습니다: " + OUTPUT_FILE
                    + " (분석 시각 " + asMap(saved.get("meta")).get("analyzedAt") + ")");
            printCoverage(asMap(saved.get("coverage")));
            printSummary(asMap(saved.get("summary")));
            return;
        }

        // ---------- [1] 리뷰 가져오기 ----------
        if (!USE_LOCAL) {
            // 수집은 Apify로만 (크롬 수집기는 쿠팡이 자동화 브라우저를 막아서 사용 중단, 2026-11-14)
            String collected = collectFromApify();
            if (collected == null) return;
            // 쿠팡/프록시가 응답을 안 하면 실행은 "성공"인데 상품 요약 1줄만 온다 → 저장하지 않음
            if (!collected.contains("\"reviewId\"")) {
                System.out.println("리뷰를 하나도 못 받았습니다. 쿠팡 응답 지연일 수 있으니 잠시 후 다시 실행하세요.");
                System.out.println("(Apify 콘솔 Runs > Log 에서 원인 확인 가능)");
                return;
            }
            Files.writeString(Path.of(COLLECT_FILE), collected, StandardCharsets.UTF_8); // 다음엔 로컬로 재사용
        }

        // 저장된 파일들을 합친다.
        // 각 파일에는 "상품 요약" 1개 + 리뷰들이 섞여 있다. reviewId 유무로 구분.
        Map<String, Object> summary = null;
        List<Map<String, Object>> rawReviews = new ArrayList<>();
        for (String f : LOCAL_FILES) {
            if (!Files.exists(Path.of(f))) continue;
            int before = rawReviews.size();
            for (Object o : asList(MiniJson.parse(Files.readString(Path.of(f), StandardCharsets.UTF_8)))) {
                Map<String, Object> m = asMap(o);
                if (m.get("reviewId") == null) { if (summary == null) summary = m; }
                else rawReviews.add(m);
            }
            System.out.println("[1] " + f + ": 리뷰 " + (rawReviews.size() - before) + "개");
        }
        System.out.println("    합계: " + rawReviews.size() + "개");

        // ---------- [2] 정리 ----------
        List<Map<String, Object>> reviews = clean(rawReviews);
        System.out.println("[2] 분석할 리뷰: " + reviews.size() + "개"
                + " (별점만 있는 리뷰 제외, 체험단·무료 제공 리뷰 " + sponsoredCount + "개 제외)");
        if (reviews.isEmpty()) { System.out.println("분석할 리뷰가 없습니다."); return; }

        // ---------- [3] 표본 추출 ----------
        List<Map<String, Object>> sample = stratifiedSample(reviews, summary, SAMPLE_SIZE);
        System.out.println("[3] 표본: " + sample.size() + "개 " + countByRating(sample));

        // ---------- [4] Gemini 분류 ----------
        String geminiKey = System.getenv("GEMINI_API_KEY");
        if (geminiKey == null || geminiKey.isBlank()) {
            System.out.println("환경변수 GEMINI_API_KEY 가 비어 있어서 여기서 멈춥니다.");
            return;
        }
        // reviewId → 분류 결과
        Map<String, Map<String, Object>> analyzed = new LinkedHashMap<>();
        // 저장된 [4] 결과 재사용 (같은 리뷰 ID면 같은 분류 결과 → 재현성 + 호출 절약)
        if (REUSE_CLASSIFY && Files.exists(Path.of(OUTPUT_FILE))) {
            Map<String, Object> saved = asMap(MiniJson.parse(Files.readString(Path.of(OUTPUT_FILE), StandardCharsets.UTF_8)));
            for (Object o : asList(saved.get("reviews"))) {
                Map<String, Object> r = asMap(o);
                Map<String, Object> a = new LinkedHashMap<>();
                for (String k : List.of("sentiment", "pros", "cons", "complaint_type", "severity", "evidence"))
                    a.put(k, r.get(k));
                analyzed.put(String.valueOf(r.get("reviewId")), a);
            }
            // 이전 결과 백업 (덮어쓰기 전에)
            Files.copy(Path.of(OUTPUT_FILE), Path.of(OUTPUT_FILE.replace(".json", "_prev.json")),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.out.println("[4] 저장된 리뷰별 분류 재사용: " + analyzed.size() + "개 (Gemini 호출 안 함)");
        }
        int batches = analyzed.isEmpty() ? (sample.size() + BATCH_SIZE - 1) / BATCH_SIZE : 0;
        for (int b = 0; b < batches; b++) {
            List<Map<String, Object>> batch =
                    sample.subList(b * BATCH_SIZE, Math.min((b + 1) * BATCH_SIZE, sample.size()));
            System.out.println("[4] Gemini 분류 " + (b + 1) + "/" + batches + " (" + batch.size() + "개)");
            for (Object o : classify(batch, geminiKey)) {
                Map<String, Object> r = asMap(o);
                analyzed.put(String.valueOf(r.get("review_id")), r);
            }
            if (b < batches - 1) Thread.sleep(5000);  // 무료 한도(분당 요청 수) 보호
        }

        // ---------- [5] 집계 + 결과 합치기 ----------
        Map<String, Integer> sentimentCnt = new LinkedHashMap<>();
        Map<String, Integer> complaintCnt = new LinkedHashMap<>();
        for (String t : COMPLAINT_TYPES) complaintCnt.put(t, 0);
        // 별점별로도 따로 센다 (가중 평균용). 예: sentByStar.get(1) = {부정=30, 중립=2}
        Map<Integer, Map<String, Integer>> sentByStar = new TreeMap<>();
        Map<Integer, Map<String, Integer>> compByStar = new TreeMap<>();
        Map<Integer, Integer> nByStar = new TreeMap<>();
        List<Object> outReviews = new ArrayList<>();
        int evidenceMiss = 0;

        for (Map<String, Object> rv : sample) {
            Map<String, Object> ai = analyzed.get(rv.get("reviewId"));
            if (ai == null) continue;                       // AI가 빠뜨린 리뷰는 건너뜀
            Map<String, Object> row = new LinkedHashMap<>(rv);
            row.put("sentiment", ai.get("sentiment"));
            row.put("pros", ai.get("pros"));
            row.put("cons", ai.get("cons"));
            row.put("complaint_type", ai.get("complaint_type"));
            row.put("severity", ai.get("severity"));
            row.put("evidence", ai.get("evidence"));

            // 근거 문장이 실제로 원문에 있는지 확인 (AI가 지어낸 문장 걸러내기)
            // 띄어쓰기·문장부호 차이는 봐주고 비교한다
            String ev = norm(String.valueOf(ai.get("evidence")));
            boolean found = norm(String.valueOf(rv.get("content"))).contains(ev)
                         || norm(String.valueOf(rv.get("title"))).contains(ev);
            row.put("evidence_found", found);
            if (!found) evidenceMiss++;

            String sent = String.valueOf(ai.get("sentiment"));
            String comp = String.valueOf(ai.get("complaint_type"));
            int star = (Integer) rv.get("rating");
            sentimentCnt.merge(sent, 1, Integer::sum);
            complaintCnt.merge(comp, 1, Integer::sum);
            sentByStar.computeIfAbsent(star, k -> new LinkedHashMap<>()).merge(sent, 1, Integer::sum);
            compByStar.computeIfAbsent(star, k -> new LinkedHashMap<>()).merge(comp, 1, Integer::sum);
            nByStar.merge(star, 1, Integer::sum);
            outReviews.add(row);
        }

        int n = outReviews.size();
        Map<Integer, Integer> totalByStar = ratingCounts(summary);
        Map<String, Double> sentimentPct = weightedPercent(sentByStar, nByStar, totalByStar);
        Map<String, Double> complaintPct = weightedPercent(compByStar, nByStar, totalByStar);

        System.out.println("\n[5] 집계 (분석 " + n + "개 / 누락 " + (sample.size() - n) + "개)");
        System.out.println("    분석한 별점 분포: " + nByStar);
        System.out.println("    (단순 개수) 감정: " + withPercent(sentimentCnt, n));
        System.out.println("    (단순 개수) 불만: " + withPercent(complaintCnt, n));
        System.out.println("    (실제 별점 비율로 보정) 감정: " + sentimentPct);
        System.out.println("    (실제 별점 비율로 보정) 불만: " + complaintPct);
        System.out.println("    원문에서 못 찾은 근거 문장: " + evidenceMiss + "개");

        // ---------- [6] 분석 범위 (대시보드의 "분석 범위·한계" 칸) ----------
        Map<String, Object> coverage = buildCoverage(summary, reviews, n);
        printCoverage(coverage);

        // ---------- [7] 상품 요약: 장단점 묶기 → 리뷰마다 해당 묶음 표시 → Java가 직접 셈 ----------
        Map<String, Object> productSummary = summarizeProduct(outReviews, geminiKey);
        printSummary(productSummary);

        // ---------- [8] 저장 (원본 merged_minix.json 은 건드리지 않고 별도 파일로) ----------
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("analyzedAt", java.time.LocalDateTime.now().withNano(0).toString());
        meta.put("model", GEMINI_MODEL);
        meta.put("sourceFiles", List.of(LOCAL_FILES));
        meta.put("productId", summary != null ? summary.get("productId") : null);

        Map<String, Object> reference = new LinkedHashMap<>();
        reference.put("note", "참고용: 표본의 별점 비율을 상품 전체 별점 분포로 보정한 추정치. "
                + "수집 방식 편향(사진 리뷰 등)은 보정되지 않으므로 대시보드 주요 지표로 쓰지 않음");
        reference.put("sentimentPercent", sentimentPct);
        reference.put("complaintPercent", complaintPct);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("meta", meta);
        result.put("coverage", coverage);
        result.put("summary", productSummary);     // ★ 대시보드 본문
        result.put("reference", reference);
        result.put("reviews", outReviews);         // 근거 리뷰 원문 (reviewId로 연결)

        Path out = Path.of(OUTPUT_FILE);
        Files.writeString(out, MiniJson.stringify(result), StandardCharsets.UTF_8);
        System.out.println("\n[8] 저장: " + out.toAbsolutePath());
        Files.deleteIfExists(Path.of(PROGRESS_FILE));      // 끝났으니 중간 저장 파일 정리
    }

    // =====================================================================
    // [1] Apify 비동기 수집: 실행 시작 → 상태 확인 반복 → 끝나면 결과 받기
    // (실행+대기를 한 번에 하는 방식은 5분 제한이 있어서 많이 모으면 시간 초과가 남)
    // =====================================================================
    private static String collectFromApify() throws Exception {
        String token = System.getenv("APIFY_TOKEN");
        if (token == null || token.isBlank()) {
            System.out.println("환경변수 APIFY_TOKEN 이 비어 있습니다.");
            return null;
        }

        String runId;
        String datasetId;
        if (!RESUME_RUN_ID.isBlank()) {
            // 1-0. 기존 실행 이어받기: 실행 정보를 조회해서 datasetId를 얻는다
            String info = send(HttpRequest.newBuilder()
                    .uri(URI.create("https://api.apify.com/v2/actor-runs/" + RESUME_RUN_ID))
                    .header("Authorization", "Bearer " + token).GET().build());
            if (info == null) return null;
            runId = RESUME_RUN_ID;
            datasetId = (String) asMap(asMap(MiniJson.parse(info)).get("data")).get("defaultDatasetId");
            System.out.println("[1] 기존 Apify 실행 이어받기 (runId=" + runId + ")");
        } else {
        // 1-1. 실행 시작 (바로 응답이 옴. 수집은 Apify 서버에서 계속 진행)
        // 새 액터 입력값 (콘솔 JSON 보기로 확인). 정렬 기본값 = 최신순
        String input = "{"
            + "\"productUrls\":[\"" + PRODUCT_URL + "\"],"
            + "\"maxReviewsPerProduct\":" + MAX_REVIEWS + ","
            + "\"photosVideosOnly\":false"
            + "}";
        String startRes = send(HttpRequest.newBuilder()
                .uri(URI.create("https://api.apify.com/v2/acts/" + APIFY_ACTOR + "/runs"))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(input)).build());
        if (startRes == null) return null;

        Map<String, Object> run = asMap(asMap(MiniJson.parse(startRes)).get("data"));
        runId = (String) run.get("id");
        datasetId = (String) run.get("defaultDatasetId");
        System.out.println("[1] Apify 실행 시작 (runId=" + runId + ")");
        }

        // 1-2. 10초마다 상태 확인. 넥사크로 화면의 진행률 폴링과 같은 구조.
        long start = System.currentTimeMillis();
        String status = "";
        while (true) {
            Thread.sleep(10_000);
            String st = send(HttpRequest.newBuilder()
                    .uri(URI.create("https://api.apify.com/v2/actor-runs/" + runId))
                    .header("Authorization", "Bearer " + token).GET().build());
            if (st == null) return null;
            status = (String) asMap(asMap(MiniJson.parse(st)).get("data")).get("status");
            long sec = (System.currentTimeMillis() - start) / 1000;
            System.out.println("    상태: " + status + " (" + sec + "초)");

            // READY/RUNNING 이면 계속 기다림, 나머지는 끝난 상태
            if (!status.equals("READY") && !status.equals("RUNNING")) break;
            if (sec > 70 * 60) {
                // Java만 기다리기를 멈춘다. Apify 쪽 실행은 계속 돈다 → RESUME_RUN_ID 로 이어받기
                System.out.println("70분이 넘어서 기다리기를 멈춥니다. RESUME_RUN_ID = \"" + runId + "\" 로 나중에 이어받으세요.");
                return null;
            }
        }
        if (!status.equals("SUCCEEDED")) {
            // TIMED-OUT(1시간 제한)·ABORTED 여도 그때까지 모은 리뷰는 남아 있으니 받아 본다
            System.out.println("수집이 정상 종료되지 않음: " + status + " → 그때까지 모은 리뷰만 받습니다.");
        }

        // 1-3. 결과(dataset) 받기
        return send(HttpRequest.newBuilder()
                .uri(URI.create("https://api.apify.com/v2/datasets/" + datasetId + "/items?format=json&clean=true"))
                .header("Authorization", "Bearer " + token).GET().build());
    }

    // =====================================================================
    // [2] 정리: 분석에 필요한 항목만 남긴다. 작성자 이름/이메일 등은 여기서 버려진다.
    // =====================================================================
    private static List<Map<String, Object>> clean(List<Map<String, Object>> raw) {
        List<Map<String, Object>> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();                 // 중복 리뷰 제거용
        for (Map<String, Object> r : raw) {
            String content = cleanText((String) r.get("content"));
            if (content.isEmpty()) content = cleanText((String) r.get("title"));   // 제목만 쓴 리뷰는 제목을 본문으로
            if (content.length() < 5) continue;              // 본문 없음/너무 짧음 → 제외
            String id = String.valueOf(r.get("reviewId"));
            if (!seen.add(id)) continue;

            // 체험단·무료 제공 리뷰 제외 (실제로 돈 내고 산 사람 리뷰만 본다)
            if (isSponsored(r, content + " " + cleanText((String) r.get("title")))) {
                sponsoredCount++;
                continue;
            }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reviewId", id);
            m.put("rating", ((Number) r.get("rating")).intValue());
            m.put("title", cleanText((String) r.get("title")));
            m.put("content", content);
            // 작성일: 이전 액터는 reviewedAt(문자열), 새 액터는 reviewAt(밀리초 숫자)
            Object at = r.get("reviewedAt");
            if (at == null && r.get("reviewAt") instanceof Number)
                at = java.time.Instant.ofEpochMilli(((Number) r.get("reviewAt")).longValue()).toString();
            m.put("reviewedAt", at);
            m.put("hasPhoto", r.get("hasPhoto"));             // 사진 리뷰 여부 (편향 표시용)
            m.put("sources", r.get("sources"));               // 어떤 수집 방식으로 들어왔는지
            list.add(m);
        }
        return list;
    }

    // 체험단·제공 리뷰로 판단된 개수 (출력용)
    private static int sponsoredCount = 0;

    // 체험단·협찬 리뷰에 의무적으로 들어가는 고지 문구
    //   예) "쿠팡체험단 이벤트로 상품을 무료 제공받아 작성한 리뷰입니다"
    private static final java.util.regex.Pattern SPONSORED = java.util.regex.Pattern.compile(
            "체험단|무료\\s*(로\\s*)?제공\\s*받|제공\\s*받아\\s*작성|협찬|원고료|소정의");

    /**
     * 체험단·무료 제공 리뷰인지 판단
     *   1) 수집 데이터의 표시값: isAdventurerReview(쿠팡 체험단), vine, incentive
     *   2) 본문/제목의 고지 문구
     */
    private static boolean isSponsored(Map<String, Object> r, String text) {
        if (Boolean.TRUE.equals(r.get("isAdventurerReview"))) return true;
        if (Boolean.TRUE.equals(r.get("vine"))) return true;
        // incentive: 값이 없으면 null, 아니면 false 이거나 혜택 정보(객체)가 들어온다 → false 는 일반 리뷰
        Object inc = r.get("incentive");
        if (inc instanceof Boolean ? (Boolean) inc : inc != null) return true;
        return SPONSORED.matcher(text).find();
    }

    /** null → "", HTML 문자(&middot; 등) 풀기, 공백 정리 */
    private static String cleanText(String s) {
        if (s == null) return "";
        s = s.replace("&middot;", "·").replace("&nbsp;", " ")
             .replace("&lt;", "<").replace("&gt;", ">")
             .replace("&quot;", "\"").replace("&#39;", "'")
             .replace("&amp;", "&");                         // &amp; 는 마지막에
        s = s.replaceAll("[ \\t]+", " ");                    // 연속 공백 → 한 칸
        s = s.replaceAll("\\n{3,}", "\n\n");                 // 빈 줄 여러 개 → 하나
        return s.trim();
    }

    // =====================================================================
    // [3] 별점 비율 표본 추출
    //   예) 전체가 5점 91%, 4점 6% ... 이면 표본도 그 비율대로 뽑는다.
    //   어떤 별점의 리뷰가 모자라면 남는 자리는 다른 리뷰로 채운다.
    // =====================================================================
    private static List<Map<String, Object>> stratifiedSample(
            List<Map<String, Object>> reviews, Map<String, Object> summary, int size) {

        if (reviews.size() <= size) return new ArrayList<>(reviews);   // 적으면 전부 사용

        Map<Integer, Integer> total = ratingCounts(summary);
        int totalSum = total.values().stream().mapToInt(Integer::intValue).sum();

        // 별점별로 나누고 섞기 (seed 고정 → 다시 돌려도 같은 표본)
        Map<Integer, List<Map<String, Object>>> byStar = new TreeMap<>();
        for (Map<String, Object> r : reviews)
            byStar.computeIfAbsent((Integer) r.get("rating"), k -> new ArrayList<>()).add(r);
        Random rnd = new Random(42);
        byStar.values().forEach(l -> Collections.shuffle(l, rnd));

        List<Map<String, Object>> picked = new ArrayList<>();
        List<Map<String, Object>> leftover = new ArrayList<>();
        for (int star = 5; star >= 1; star--) {
            List<Map<String, Object>> pool = byStar.getOrDefault(star, List.of());
            int quota = totalSum == 0 ? 0
                      : (int) Math.round((double) size * total.getOrDefault(star, 0) / totalSum);
            int take = Math.min(quota, pool.size());
            picked.addAll(pool.subList(0, take));
            leftover.addAll(pool.subList(take, pool.size()));
        }
        // 반올림·부족분 보정: 남은 자리를 채우거나 넘친 만큼 자르기
        Collections.shuffle(leftover, rnd);
        for (int k = 0; picked.size() < size && k < leftover.size(); k++) picked.add(leftover.get(k));
        return picked.size() > size ? picked.subList(0, size) : picked;
    }

    /** 상품 요약의 별점별 전체 개수 {5=4704, 4=323, ...} */
    private static Map<Integer, Integer> ratingCounts(Map<String, Object> summary) {
        Map<Integer, Integer> m = new TreeMap<>(Comparator.reverseOrder());
        if (summary == null) return m;
        Map<String, Object> rs = asMap(summary.get("ratingSummary"));
        for (Object o : asList(rs.get("ratingSummaries"))) {
            Map<String, Object> s = asMap(o);
            m.put(((Number) s.get("rating")).intValue(), ((Number) s.get("count")).intValue());
        }
        return m;
    }

    // =====================================================================
    // [4] Gemini 분류 (1단계 GeminiTest와 같은 방식, 제목도 같이 보냄)
    // =====================================================================
    private static List<Object> classify(List<Map<String, Object>> batch, String key) throws Exception {
        StringBuilder prompt = new StringBuilder();
        prompt.append("너는 쇼핑몰 상품 리뷰 분석기다. 아래 리뷰 각각을 분석해라.\n")
              .append("- sentiment: 긍정/부정/중립 중 하나\n")
              .append("- pros: 리뷰에서 언급한 장점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- cons: 리뷰에서 언급한 단점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- complaint_type: cons 중 가장 주된 것의 유형 하나\n")
              .append("    소음/크기/냄새/가격(구매 가격)/유지비(필터·전기세·소모품)/성능(처리 시간·분쇄 결과)\n")
              .append("    /관리(세척·눌어붙음)/내구성/배송/사용법/기타\n")
              .append("    cons가 빈 배열이면 반드시 '없음', cons가 있으면 '없음'을 고르지 마라\n")
              .append("- severity: 단점의 심각도\n")
              .append("    치명 = 고장·불량·작동 안 함·안전 문제·환불/반품·설명과 다름 (사지 말아야 할 이유가 되는 것)\n")
              .append("    아쉬움 = 가격·크기·세척 번거로움·처리 시간처럼 감수할 수 있는 불편\n")
              .append("    없음 = cons가 빈 배열\n")
              .append("- evidence: 장점이나 단점이 드러난 문장 하나를 리뷰 원문에서 한 글자도 바꾸지 말고 그대로 복사\n")
              .append("    (단점이 있으면 단점 문장을 우선. 인사말·도입부·총평 문장은 고르지 마라)\n")
              .append("리뷰에 없는 내용은 지어내지 마라. 모든 리뷰에 대해 빠짐없이 답해라.\n\n");
        for (Map<String, Object> r : batch) {
            prompt.append("[review_id=").append(r.get("reviewId"))
                  .append(", 별점=").append(r.get("rating")).append("]\n");
            if (!((String) r.get("title")).isEmpty()) prompt.append("제목: ").append(r.get("title")).append("\n");
            prompt.append(r.get("content")).append("\n\n");
        }

        // 요청 본문: Map으로 만들고 MiniJson으로 변환 (문자열 이어붙이기보다 실수가 적음)
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "OBJECT");
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("review_id", Map.of("type", "STRING"));
        props.put("sentiment", Map.of("type", "STRING", "enum", List.of("긍정", "부정", "중립")));
        props.put("pros", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        props.put("cons", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        props.put("complaint_type", Map.of("type", "STRING", "enum", List.of(COMPLAINT_TYPES)));
        props.put("severity", Map.of("type", "STRING", "enum", List.of("치명", "아쉬움", "없음")));
        props.put("evidence", Map.of("type", "STRING"));
        item.put("properties", props);
        item.put("required", new ArrayList<>(props.keySet()));

        return asList(callGemini(prompt.toString(), Map.of("type", "ARRAY", "items", item), key));
    }

    // =====================================================================
    // Gemini 공통 호출: 프롬프트 + 응답 스키마 → 파싱된 JSON
    //   429(한도 초과), 500/503(구글 서버 혼잡)이면 쉬었다가 다시 시도 (최대 6번)
    // =====================================================================
    private static Object callGemini(String prompt, Map<String, Object> schema, String key) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))));
        body.put("generationConfig", Map.of(
                "responseMimeType", "application/json",
                "responseSchema", schema));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/"
                        + GEMINI_MODEL + ":generateContent"))
                .timeout(Duration.ofSeconds(180))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(MiniJson.stringify(body)))
                .build();

        final int MAX_TRY = 10;                         // 구글 서버 혼잡(503)이 길게 갈 때가 있어서 넉넉히
        for (int attempt = 1; attempt <= MAX_TRY; attempt++) {
            HttpResponse<String> res;
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (java.net.http.HttpTimeoutException e) {
                // 구글 서버가 붐벼서 3분 안에 답을 못 준 경우 → 503과 똑같이 다시 시도
                if (attempt == MAX_TRY) throw e;
                System.out.println("    응답 시간 초과, 15초 후 재시도 " + attempt + "/" + (MAX_TRY - 1));
                Thread.sleep(15_000);
                continue;
            }
            if (res.statusCode() == 200) {
                // candidates[0].content.parts 중 실제 답(text) 부분을 찾는다
                Map<String, Object> cand = asMap(asList(asMap(MiniJson.parse(res.body())).get("candidates")).get(0));
                for (Object p : asList(asMap(cand.get("content")).get("parts"))) {
                    Map<String, Object> part = asMap(p);
                    if (part.get("text") != null && !Boolean.TRUE.equals(part.get("thought")))
                        return MiniJson.parse((String) part.get("text"));
                }
                throw new IllegalStateException("응답에 text가 없음: " + res.body());
            }
            int code = res.statusCode();
            if ((code == 429 || code == 500 || code == 503) && attempt < MAX_TRY) {
                int wait = Math.min(15 * attempt, 90);      // 15초, 30초, 45초 ... 최대 90초
                System.out.println("    일시 오류(" + code + "), " + wait + "초 후 재시도 " + attempt + "/" + (MAX_TRY - 1));
                Thread.sleep(wait * 1000L);
                continue;
            }
            throw new IllegalStateException("Gemini 실패 HTTP " + res.statusCode() + "\n" + res.body());
        }
        throw new IllegalStateException("Gemini 재시도 횟수 초과");
    }

    // =====================================================================
    // [6] 분석 범위: 몇 개를, 어떤 기준으로, 어느 기간에서 분석했는지
    //   - 모든 비율은 "분석한 유효 리뷰" 기준. 전체 구매자 비율이 아님을 화면에 함께 표시한다.
    //   - 별점별 사진 리뷰 비율을 보여 줘서 수집 방식의 편향(5점 사진 리뷰 쏠림)을 드러낸다.
    // =====================================================================
    private static Map<String, Object> buildCoverage(Map<String, Object> summary,
                                                     List<Map<String, Object>> reviews, int analyzed) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("analyzedReviews", analyzed);
        c.put("label", "유효 리뷰 " + analyzed + "개 · 확장 분석");

        // DatasetMerger가 남긴 제외 기록 (중복, 글 없음, 체험단)
        if (summary != null && summary.get("excluded") instanceof Map) {
            Map<String, Object> ex = new LinkedHashMap<>();                // 숫자는 정수로 (JSON에서 읽으면 소수로 옴)
            asMap(summary.get("excluded")).forEach((k, v) -> ex.put(k, ((Number) v).intValue()));
            c.put("excluded", ex);   // duplicates(중복), noText(글 없음), sponsored(체험단·제공 고지)
        }
        if (summary != null) c.put("mergedFrom", summary.get("mergedFrom"));

        Map<Integer, Integer> total = ratingCounts(summary);
        List<Object> byStar = new ArrayList<>();
        for (int star = 5; star >= 1; star--) {
            int s = star;
            List<Map<String, Object>> list = reviews.stream().filter(r -> (Integer) r.get("rating") == s).toList();
            List<String> dates = list.stream().map(r -> (String) r.get("reviewedAt"))
                    .filter(Objects::nonNull).sorted().toList();
            long photo = list.stream().filter(r -> Boolean.TRUE.equals(r.get("hasPhoto"))).count();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rating", s);
            m.put("analyzed", list.size());
            m.put("productTotal", total.getOrDefault(s, 0));
            m.put("from", dates.isEmpty() ? null : dates.get(0).substring(0, 10));
            m.put("to", dates.isEmpty() ? null : dates.get(dates.size() - 1).substring(0, 10));
            m.put("photoReviews", photo);
            m.put("photoPercent", list.isEmpty() ? 0 : Math.round(photo * 1000.0 / list.size()) / 10.0);
            byStar.add(m);
        }
        c.put("byStar", byStar);

        List<String> limits = new ArrayList<>();
        limits.add("비율은 분석한 유효 리뷰 " + analyzed + "개 중 언급 비율이며, 전체 구매자의 비율이 아닙니다.");
        limits.add("무작위 표본이 아닙니다. 최신순·도움순·별점별 수집을 합친 데이터입니다.");
        limits.add("5점 리뷰는 사진 리뷰 위주로 수집되어(별점 필터가 사진 리뷰를 먼저 반환) 긴 리뷰 쪽으로 치우쳐 있습니다.");
        limits.add("체험단·무료 제공 고지 문구가 있는 리뷰는 제외했습니다. 문구가 없는 리뷰가 실구매자임을 보장하지는 않습니다.");
        c.put("limitations", limits);
        return c;
    }

    private static void printCoverage(Map<String, Object> c) {
        System.out.println("\n================ 분석 범위 ================");
        System.out.println(c.get("label"));
        if (c.get("excluded") != null) System.out.println("제외: " + c.get("excluded"));
        for (Object o : asList(c.get("byStar"))) {
            Map<String, Object> m = asMap(o);
            System.out.println("  " + m.get("rating") + "점: " + m.get("analyzed") + "개 / 전체 " + m.get("productTotal")
                    + " | " + m.get("from") + " ~ " + m.get("to") + " | 사진 리뷰 " + m.get("photoPercent") + "%");
        }
        for (Object l : asList(c.get("limitations"))) System.out.println("  ※ " + l);
    }

    // =====================================================================
    // [7] 상품 요약 (4단계, 2026-11-15 v3)
    //   ① Gemini: 장단점 "묶음 이름"만 정한다. 한 묶음 = 한 가지 문제 ("소음 및 냄새"처럼 섞지 않음)
    //   ② Gemini: 리뷰 원문 전체를 다시 보내서, 리뷰마다
    //        - 해당하는 단점/장점 묶음 + 그 근거 문장(원문 그대로 복사)
    //        - 치명 여부 + 근거 문장
    //      을 받는다.
    //   ③ Java : 근거 문장이 그 리뷰 원문에 실제로 있을 때만 묶음에 넣는다.
    //            (근거를 못 대거나 지어낸 문장이면 그 표시는 버림 → 숫자에서도 빠짐)
    //            그 다음 묶음별 리뷰 수, 비율(유효 리뷰 기준), 별점별 수를 직접 센다.
    //   ④ Gemini: Java가 센 숫자만 주고 판정 문장을 쓰게 한다. (숫자를 AI가 만들지 않음)
    // =====================================================================
    private static Map<String, Object> summarizeProduct(List<Object> rows, String key) throws Exception {
        int n = rows.size();
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        int positive = 0;
        StringBuilder list = new StringBuilder();
        for (Object o : rows) {
            Map<String, Object> r = asMap(o);
            byId.put(String.valueOf(r.get("reviewId")), r);
            if ("긍정".equals(r.get("sentiment"))) positive++;
            // 원문 앞부분만 자르면 뒤쪽 단점(예: 냄새)이 안 보여서, [4]에서 뽑은 장단점 전체를 준다
            list.append("[별점=").append(r.get("rating")).append(" | 장점=").append(r.get("pros"))
                .append(" | 단점=").append(r.get("cons")).append("]\n");
        }

        // ---------- ① 묶음 이름 정하기 ----------
        // 단점 유형별 리뷰 수 (Java가 셈) → 많이 나온 문제가 묶음에서 빠지지 않게 같이 준다
        Map<String, Integer> typeCnt = new LinkedHashMap<>();
        for (Object o : rows) {
            String t = String.valueOf(asMap(o).get("complaint_type"));
            if (!"없음".equals(t)) typeCnt.merge(t, 1, Integer::sum);
        }
        String prompt1 = "아래는 한 상품의 실제 구매자 리뷰 " + n + "개에서 뽑은 장점·단점이다 (리뷰 한 줄씩).\n"
            + "참고: 리뷰별 주된 단점 유형 개수 = " + typeCnt + "\n\n"
            + "- cons_labels: 반복되는 단점 묶음 이름, 많이 나온 순서로 최대 10개 (3개 이상 리뷰에서 나온 주제는 모두)\n"
            + "- pros_labels: 반복되는 장점 묶음 이름, 많이 나온 순서로 최대 5개\n"
            + "규칙:\n"
            + "  · 한 묶음에는 한 가지 문제만 담아라. '및', '/', '과' 로 두 가지를 합치지 마라.\n"
            + "    (나쁜 예: '소음 및 냄새 발생' → 좋은 예: '건조 중 냄새', '작동 소음')\n"
            + "  · 10개 이상 리뷰에서 나온 단점은 빠뜨리지 마라. 장점에 같은 주제가 있어도 단점으로 따로 만들어라.\n"
            + "    (예: 장점 '냄새 적음' 이 있어도, 냄새가 난다는 리뷰가 많으면 단점 '건조 중 냄새' 도 만든다)\n"
            + "  · 서로 다른 문제는 나눠라: '제품 고장'(작동 오류·누수·분쇄 안 됨) 과 'AS 응대'(연락·접수·처리 지연),\n"
            + "    '구매 가격' 과 '소모품 비용'(필터·내솥).\n"
            + "  · 이름은 구매자가 읽고 바로 알 수 있는 짧은 말 (10자 안팎)\n\n"
            + list;
        Map<String, Object> schema1 = new LinkedHashMap<>();
        schema1.put("type", "OBJECT");
        Map<String, Object> p1 = new LinkedHashMap<>();
        p1.put("cons_labels", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        p1.put("pros_labels", Map.of("type", "ARRAY", "items", Map.of("type", "STRING")));
        schema1.put("properties", p1);
        schema1.put("required", List.of("cons_labels", "pros_labels"));

        // 중간 저장 파일: 묶음 이름 + 지금까지 받은 [7-2] 답.
        // 도중에 503 등으로 멈춰도 다시 실행하면 이어서 한다 (이미 받은 배치는 다시 안 보냄).
        Path progress = Path.of(PROGRESS_FILE);
        Map<String, Object> prog;
        Map<String, Object> old = Files.exists(progress)
                ? asMap(MiniJson.parse(Files.readString(progress, StandardCharsets.UTF_8))) : null;
        // 질문 형식이 바뀐 이전 버전의 중간 파일은 섞이면 안 되므로 버린다
        if (old != null && !PROGRESS_VERSION.equals(old.get("version"))) {
            System.out.println("\n[7-1] 이전 형식의 중간 저장 파일은 무시하고 새로 시작");
            old = null;
        }
        if (old != null) {
            prog = old;
            System.out.println("\n[7-1] 중간 저장 파일에서 이어서 진행 (" + PROGRESS_FILE + ", 받은 답 "
                    + asList(prog.get("answers")).size() + "개)");
        } else {
            System.out.println("\n[7-1] Gemini: 장단점 묶음 정하기");
            Map<String, Object> ai = asMap(callGemini(prompt1, schema1, key));
            prog = new LinkedHashMap<>();
            prog.put("consLabels", topLabels(ai.get("cons_labels"), 10));
            prog.put("prosLabels", topLabels(ai.get("pros_labels"), 5));
            prog.put("answers", new ArrayList<>());
            prog.put("version", PROGRESS_VERSION);
            Files.writeString(progress, MiniJson.stringify(prog), StandardCharsets.UTF_8);
        }
        List<String> consLabels = topLabels(prog.get("consLabels"), 10);
        List<String> prosLabels = topLabels(prog.get("prosLabels"), 5);
        List<Object> answers = asList(prog.get("answers"));
        System.out.println("    단점 묶음: " + consLabels);
        System.out.println("    장점 묶음: " + prosLabels);

        // ---------- ② 리뷰마다 묶음 + 근거 문장 표시 ----------
        // 묶음 → (리뷰 ID → 근거 문장). 근거가 검증된 것만 들어간다.
        Map<String, Map<String, String>> consHits = new LinkedHashMap<>();
        Map<String, Map<String, String>> prosHits = new LinkedHashMap<>();
        consLabels.forEach(l -> consHits.put(l, new LinkedHashMap<>()));
        prosLabels.forEach(l -> prosHits.put(l, new LinkedHashMap<>()));
        List<Object> critical = new ArrayList<>();          // 제품 결함으로 1년 안에 (또는 기간 불명) 정상 사용 불가
        List<Object> durability = new ArrayList<>();        // 1년 이상 쓴 뒤 고장 (반복 여부 표시) → 따로 집계
        List<Object> excludedFailures = new ArrayList<>();  // 사용자 과실·사고 → 제품 문제에서 제외
        int rejected = 0;                                  // 근거가 원문에 없어서 버린 표시 수

        // 이미 답을 받은 리뷰는 빼고 남은 것만 보낸다
        Set<String> done = new HashSet<>();
        for (Object o : answers) done.add(String.valueOf(asMap(o).get("review_id")));
        List<String> ids = new ArrayList<>();
        for (String id : byId.keySet()) if (!done.contains(id)) ids.add(id);
        int batches = (ids.size() + LABEL_BATCH - 1) / LABEL_BATCH;
        for (int b = 0; b < batches; b++) {
            List<String> part = ids.subList(b * LABEL_BATCH, Math.min((b + 1) * LABEL_BATCH, ids.size()));
            System.out.println("[7-2] Gemini: 리뷰별 묶음·근거 표시 " + (b + 1) + "/" + batches);
            StringBuilder sb = new StringBuilder();
            sb.append("아래 각 리뷰를 읽고 답하라. 모든 리뷰에 대해 빠짐없이 답하라.\n")
              .append("단점 묶음: ").append(consLabels).append("\n")
              .append("장점 묶음: ").append(prosLabels).append("\n\n")
              .append("- cons: 이 리뷰 작성자가 '직접 겪은' 단점에 해당하는 묶음과 그 근거 문장\n")
              .append("- pros: 이 리뷰 작성자가 직접 느낀 장점에 해당하는 묶음과 그 근거 문장\n")
              .append("    quote 는 리뷰 원문에서 한 글자도 바꾸지 않고 복사한 짧은 구절 (80자 이내)\n")
              .append("    반대 뜻이면 표시하지 마라. 예) '세척이 너무 쉬움' 은 '세척 번거로움' 이 아니다.\n")
              .append("    '냄새가 안 나요' 는 냄새 단점이 아니라 장점이다.\n")
              .append("    다른 사람 이야기, 구매 전 걱정, 남에게 주는 조언은 표시하지 마라.\n")
              .append("    해당 없으면 빈 배열.\n")
              .append("- failure: 제품을 정상적으로 쓸 수 없게 된 일에 대한 '사실'만 적어라 (판정은 하지 마라)\n")
              .append("    has_failure: 고장·작동 멈춤·오류코드·누수·분쇄/건조가 아예 안 됨·파손·불량 도착을 작성자가 직접 겪었으면 true\n")
              .append("        소음·냄새·세척 불편·느림처럼 쓰면서 감수하는 불편은 false\n")
              .append("        흠집·스크래치·코팅 벗겨짐처럼 겉이 상했어도 계속 쓸 수 있으면 false (내구성 단점 묶음으로 표시)\n")
              .append("    failure_quote: 그 일을 말한 구절 (원문 그대로, 없으면 빈 문자열)\n")
              .append("    failure_type: 작동 오류 / 누수 / 분쇄·건조 불가 / 파손 / 불량 도착 / 기타\n")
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
                sb.append(cut(String.valueOf(r.get("content")), 1500)).append("\n\n");   // 긴 리뷰 뒤쪽 단점도 보이게
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("type", "OBJECT");
            Map<String, Object> ip = new LinkedHashMap<>();
            ip.put("review_id", Map.of("type", "STRING"));
            ip.put("cons", Map.of("type", "ARRAY", "items", labelQuote(consLabels)));
            ip.put("pros", Map.of("type", "ARRAY", "items", labelQuote(prosLabels)));
            Map<String, Object> fp = new LinkedHashMap<>();
            fp.put("has_failure", Map.of("type", "BOOLEAN"));
            fp.put("failure_quote", Map.of("type", "STRING"));
            fp.put("failure_type", Map.of("type", "STRING", "enum", List.of(FAILURE_TYPES)));
            fp.put("cause", Map.of("type", "STRING", "enum", List.of("제품 결함", "사용자 과실·사고", "알 수 없음")));
            fp.put("cause_quote", Map.of("type", "STRING"));
            fp.put("period", Map.of("type", "STRING", "enum", List.of("1개월 이내", "1~12개월", "1년 이상", "알 수 없음")));
            fp.put("period_quote", Map.of("type", "STRING"));
            fp.put("repeated", Map.of("type", "BOOLEAN"));
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("type", "OBJECT");
            failure.put("properties", fp);
            failure.put("required", new ArrayList<>(fp.keySet()));
            ip.put("failure", failure);
            item.put("properties", ip);
            item.put("required", List.of("review_id", "cons", "pros", "failure"));

            answers.addAll(asList(callGemini(sb.toString(), Map.of("type", "ARRAY", "items", item), key)));
            Files.writeString(progress, MiniJson.stringify(prog), StandardCharsets.UTF_8);   // 배치마다 중간 저장
            if (b < batches - 1) Thread.sleep(3000);
        }

        // 받은 답 전체를 검증하면서 집계 (같은 리뷰 답이 두 번 있으면 처음 것만)
        Set<String> seen = new HashSet<>();
        {
            for (Object o : answers) {
                Map<String, Object> m = asMap(o);
                if (!seen.add(String.valueOf(m.get("review_id")))) continue;
                String id = String.valueOf(m.get("review_id"));
                Map<String, Object> row = byId.get(id);
                if (row == null) continue;                                   // 없는 ID는 버림

                // 묶음 표시: 근거 문장이 원문에 있을 때만 인정
                List<Object> c = new ArrayList<>(), p = new ArrayList<>();
                rejected += addVerified(m.get("cons"), consHits, row, id, c);
                rejected += addVerified(m.get("pros"), prosHits, row, id, p);
                row.put("consLabels", c);       // 리뷰 쪽에도 [{label, quote}] 기록 → 클릭 시 하이라이트용
                row.put("prosLabels", p);

                // 고장 사실 → Java 규칙으로 치명 / 내구성 / 제외 판정 (AI는 사실만, 판정은 코드)
                Map<String, Object> f = decideFailure(m.get("failure"), row);
                if (f != null && "근거 없음".equals(f.get("decision"))) { rejected++; f = null; }
                if (f != null) {
                    f.put("reviewId", id);
                    f.put("rating", row.get("rating"));
                    f.put("labels", c.stream().map(x -> asMap(x).get("label")).toList());
                    row.put("failureDecision", f.get("decision"));
                    if ("치명".equals(f.get("decision"))) critical.add(f);
                    else if ("내구성".equals(f.get("decision"))) durability.add(f);
                    else excludedFailures.add(f);
                }
            }
        }
        critical.sort(Comparator.comparingInt(x -> (Integer) asMap(x).get("rating")));   // 낮은 별점부터
        System.out.println("    근거가 원문에 없어서 버린 표시: " + rejected + "개");

        // 단점이 있는데([4] 기준) 어느 단점 묶음에도 안 들어간 리뷰 = 묶음 누락 여부를 보는 지표
        List<Object> unlabeled = new ArrayList<>();
        for (Map<String, Object> r : byId.values()) {
            List<Object> c4 = r.get("cons") == null ? List.of() : asList(r.get("cons"));
            List<Object> cl = r.get("consLabels") == null ? List.of() : asList(r.get("consLabels"));
            if (!c4.isEmpty() && cl.isEmpty())
                unlabeled.add(Map.of("reviewId", r.get("reviewId"), "rating", r.get("rating"), "cons", c4));
        }
        System.out.println("    단점이 있는데 어느 묶음에도 안 들어간 리뷰: " + unlabeled.size() + "개");

        // ---------- ③ Java가 센다 ----------
        Set<String> quotedIds = new HashSet<>();             // 묶음끼리 같은 리뷰만 반복 인용하지 않게
        List<Object> consTop = buildGroups(consHits, byId, n, true, quotedIds);
        List<Object> prosTop = buildGroups(prosHits, byId, n, false, quotedIds);

        // ---------- ④ 판정 문장: Java가 센 숫자만 넘긴다 ----------
        StringBuilder facts = new StringBuilder();
        facts.append("유효 리뷰 ").append(n).append("개 중 긍정 ").append(positive).append("개, ")
             .append("제품 결함으로 사용할 수 없게 된 경험(치명) ").append(critical.size()).append("개, ")
             .append("1년 이상 사용 후 고장 ").append(durability.size()).append("개\n");
        for (Object o : consTop) { Map<String, Object> g = asMap(o);
            facts.append("단점 '").append(g.get("label")).append("': ").append(g.get("mentions")).append("개 리뷰에서 언급, 별점별 ").append(g.get("byStar")).append("\n"); }
        for (Object o : prosTop) { Map<String, Object> g = asMap(o);
            facts.append("장점 '").append(g.get("label")).append("': ").append(g.get("mentions")).append("개 리뷰에서 언급\n"); }
        String prompt4 = "아래 숫자는 리뷰를 직접 세어 확정한 값이다.\n" + facts
            + "\n구매를 고민하는 사람에게 3문장 이내로 판정을 써라.\n"
            + "  · 숫자는 위에 있는 것만 쓰고, 반드시 '유효 리뷰 " + n + "개 중 n개' 처럼 기준을 붙여라.\n"
            + "  · '전체 구매자의 몇 %', '대부분의 사용자' 같은 표현은 쓰지 마라.\n"
            + "  · 장점 1~2개, 가장 많이 나온 단점 1~2개, 치명 경험이 있다는 사실을 함께 말하라.";
        System.out.println("[7-4] Gemini: 판정 문장");
        Map<String, Object> v = asMap(callGemini(prompt4,
                Map.of("type", "OBJECT", "properties", Map.of("verdict", Map.of("type", "STRING")),
                       "required", List.of("verdict")), key));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("analyzedCount", n);
        out.put("positiveCount", positive);
        out.put("verdict", v.get("verdict"));
        out.put("criticalCount", critical.size());
        out.put("critical", critical);
        out.put("criticalRule", CRITICAL_RULE);
        out.put("durability", durability);
        out.put("excludedFailures", excludedFailures);
        // 고장 유형별 수 (치명 + 내구성 합산, 사용자 과실 제외) → 같은 고장이 반복되는지 보기
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Object o : critical) byType.merge(String.valueOf(asMap(o).get("failureType")), 1, Integer::sum);
        for (Object o : durability) byType.merge(String.valueOf(asMap(o).get("failureType")), 1, Integer::sum);
        out.put("failureByType", byType);
        out.put("consTop", consTop);
        out.put("prosTop", prosTop);
        out.put("rejectedMarks", rejected);
        out.put("unlabeledCons", unlabeled);
        return out;
    }

    // =====================================================================
    // [9] 화면용 결과 (분석 결과 화면 목업과 1:1)
    //   headline  : AI 한 줄 판단 = strength(확실한 장점) / tradeoff(감수할 점) / warning(주의할 점)
    //   satisfied : 만족한 리뷰 수 / 유효 리뷰 수
    //   failures  : 고장 리뷰 수, 유형 한 줄, 기간 한 줄, 대표 리뷰 2개, 리뷰 ID 전체
    //   cons/pros : 묶음 이름, 리뷰 수, 대표 리뷰 1개, 리뷰 ID 전체 (누르면 원문 팝업)
    //   footer    : 분석 범위 한 줄
    // =====================================================================
    private static Map<String, Object> buildScreen(Map<String, Object> saved, String key) throws Exception {
        Map<String, Object> s = asMap(saved.get("summary"));
        Map<String, Object> cov = asMap(saved.get("coverage"));
        int n = ((Number) s.get("analyzedCount")).intValue();
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Object o : asList(saved.get("reviews"))) byId.put(String.valueOf(asMap(o).get("reviewId")), asMap(o));

        List<Object> allCons = asList(s.get("consTop")), prosG = asList(s.get("prosTop"));
        List<Object> consG = new ArrayList<>(allCons.subList(0, Math.min(SCREEN_CONS, allCons.size())));
        prosG = new ArrayList<>(prosG.subList(0, Math.min(SCREEN_PROS, prosG.size())));

        // ⓪ 화면 장점과 정면으로 부딪히는 단점은 순위 밖이어도 넣는다 (예: 장점 '냄새 차단' ↔ 단점 '건조 중 냄새')
        //    구매자에게는 "대부분 좋다는데 반대 경험도 있다"가 중요한 정보라서. 리뷰 5개 이상인 것만.
        Map<String, String> conflict = new LinkedHashMap<>();      // 단점 → 부딪히는 장점
        List<String> prosLabels = prosG.stream().map(o -> String.valueOf(asMap(o).get("label"))).toList();
        List<String> consLabels = allCons.stream().map(o -> String.valueOf(asMap(o).get("label"))).toList();
        String p0 = "장점 목록: " + prosLabels + "\n단점 목록: " + consLabels + "\n"
            + "같은 성질을 서로 반대로 말하는 (장점, 단점) 쌍만 골라라. 예) '냄새 차단' ↔ '건조 중 냄새', '저소음' ↔ '작동 소음'.\n"
            + "주제가 다르면 고르지 마라. 없으면 빈 배열.";
        Map<String, Object> pair = new LinkedHashMap<>();
        pair.put("type", "OBJECT");
        pair.put("properties", Map.of("pro", enumOrString(prosLabels), "con", enumOrString(consLabels)));
        pair.put("required", List.of("pro", "con"));
        System.out.println("[9-0] Gemini: 장점과 부딪히는 단점 찾기");
        for (Object o : asList(callGemini(p0, Map.of("type", "ARRAY", "items", pair), key)))
            conflict.put(String.valueOf(asMap(o).get("con")), String.valueOf(asMap(o).get("pro")));
        for (Object o : allCons) {
            Map<String, Object> g = asMap(o);
            String l = String.valueOf(g.get("label"));
            if (conflict.containsKey(l) && !consG.contains(o) && num(g.get("mentions")) >= 5) consG.add(o);
        }

        // ① 묶음마다 대표 문장 후보 최대 6개 (단점은 낮은 별점부터, 장점은 높은 별점부터, 짧은 문장 우선)
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Object o : consG) groups.add(candidates(asMap(o), byId, "consLabels", true));
        for (Object o : prosG) groups.add(candidates(asMap(o), byId, "prosLabels", false));

        // ② Gemini: 후보 문장이 정말 그 주제를 말하는지 확인 (호출 1번)
        StringBuilder sb = new StringBuilder("각 주제마다 후보 문장들이 있다. 문장이 그 주제를 '직접' 말하면 번호를 고르고,\n"
            + "다른 주제이거나 반대 뜻이거나 가정·남의 이야기면 고르지 마라.\n"
            + "(예: 주제 '긴 처리 시간'에 '죽처럼 되더라구요'는 X, '세척 번거로움'에 '사용법이 복잡해요'는 X)\n\n");
        for (int g = 0; g < groups.size(); g++) {
            Map<String, Object> gr = groups.get(g);
            sb.append("[주제 ").append(g).append("] ").append(gr.get("kind")).append(" '").append(gr.get("label")).append("'\n");
            List<Object> cs = asList(gr.get("cands"));
            for (int c = 0; c < cs.size(); c++) sb.append("  ").append(c).append(") ").append(asMap(cs.get(c)).get("text")).append("\n");
        }
        Map<String, Object> it = new LinkedHashMap<>();
        it.put("type", "OBJECT");
        it.put("properties", Map.of("topic", Map.of("type", "INTEGER"),
                "valid", Map.of("type", "ARRAY", "items", Map.of("type", "INTEGER"))));
        it.put("required", List.of("topic", "valid"));
        System.out.println("[9-1] Gemini: 화면 대표 문장 주제 확인");
        Map<Integer, List<Integer>> valid = new HashMap<>();
        for (Object o : asList(callGemini(sb.toString(), Map.of("type", "ARRAY", "items", it), key))) {
            Map<String, Object> m = asMap(o);
            List<Integer> v = new ArrayList<>();
            for (Object x : asList(m.get("valid"))) v.add(((Number) x).intValue());
            valid.put(((Number) m.get("topic")).intValue(), v);
        }

        // ③ 확인된 후보 중 첫 번째를 고른다. 다른 묶음에서 이미 쓴 리뷰는 피한다.
        Set<String> used = new HashSet<>();
        List<Object> cons = new ArrayList<>(), pros = new ArrayList<>();
        int rejectedQuotes = 0;
        for (int g = 0; g < groups.size(); g++) {
            Map<String, Object> gr = groups.get(g);
            List<Object> cs = asList(gr.get("cands"));
            List<Integer> ok = valid.getOrDefault(g, List.of());
            rejectedQuotes += cs.size() - ok.size();
            Map<String, Object> pick = null;
            for (int pass = 0; pass < 2 && pick == null; pass++)
                for (int c : ok) {
                    if (c < 0 || c >= cs.size()) continue;
                    Map<String, Object> cand = asMap(cs.get(c));
                    if (pass == 0 && used.contains(cand.get("reviewId"))) continue;
                    pick = cand; break;
                }
            if (pick != null) used.add(String.valueOf(pick.get("reviewId")));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("label", gr.get("label"));
            row.put("mentions", num(gr.get("mentions")));
            row.put("quote", pick);                       // null 이면 화면에서 문장 없이 표시
            if ("단점".equals(gr.get("kind")) && conflict.containsKey(String.valueOf(gr.get("label"))))
                row.put("conflictsWith", conflict.get(String.valueOf(gr.get("label"))));   // 화면: "'냄새 차단'과 반대 경험"
            row.put("reviewIds", gr.get("reviewIds"));
            ("단점".equals(gr.get("kind")) ? cons : pros).add(row);
        }

        // ④ 고장: 유형 한 줄 + 기간 한 줄 + 대표 2개 (1점, 기간이 적힌 것, 짧은 것, 유형이 다른 것 우선)
        List<Object> crit = asList(s.get("critical"));
        Map<String, Integer> byType = new LinkedHashMap<>();
        for (Object o : crit) byType.merge(String.valueOf(asMap(o).get("failureType")), 1, Integer::sum);
        StringBuilder typeLine = new StringBuilder();
        byType.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue())
              .forEach(e -> typeLine.append(typeLine.length() > 0 ? " · " : "").append(e.getKey()).append(" ").append(e.getValue()));
        long known = crit.stream().filter(o -> !"알 수 없음".equals(asMap(o).get("period"))).count();
        List<Object> sorted = new ArrayList<>(crit);
        sorted.sort(Comparator.comparingInt((Object o) -> num(asMap(o).get("rating")))
                .thenComparing(o -> "알 수 없음".equals(asMap(o).get("period")) ? 1 : 0)
                .thenComparingInt(o -> String.valueOf(asMap(o).get("failureQuote")).length()));
        List<Object> fq = new ArrayList<>();
        Set<Object> types = new HashSet<>();
        for (Object o : sorted) {
            Map<String, Object> c = asMap(o);
            if (fq.size() >= 2) break;
            if (types.contains(c.get("failureType")) || String.valueOf(c.get("failureQuote")).length() > 45) continue;
            types.add(c.get("failureType"));
            fq.add(Map.of("reviewId", c.get("reviewId"), "rating", num(c.get("rating")), "text", c.get("failureQuote")));
        }
        Map<String, Object> failures = new LinkedHashMap<>();
        failures.put("count", crit.size());   // 정수
        failures.put("typeLine", typeLine.toString());
        failures.put("periodLine", known > 0 ? "기간이 적힌 " + known + "개는 모두 구매 후 1년 안에 발생" : "");
        failures.put("quotes", fq);
        failures.put("reviewIds", crit.stream().map(o -> asMap(o).get("reviewId")).toList());

        // ⑤ AI 한 줄 판단: 숫자는 넘기되, 문장에는 숫자를 쓰지 않게 (숫자는 화면 다른 칸이 보여 줌)
        StringBuilder facts = new StringBuilder("유효 리뷰 " + n + "개 분석 결과 (숫자 = 그 내용을 말한 리뷰 수)\n");
        for (Object o : prosG) facts.append("장점 ").append(asMap(o).get("label")).append(": ").append(num(asMap(o).get("mentions"))).append("\n");
        for (Object o : consG) facts.append("단점 ").append(asMap(o).get("label")).append(": ").append(num(asMap(o).get("mentions"))).append("\n");
        facts.append("고장으로 못 쓰게 된 경험: ").append(crit.size()).append("\n");
        String prompt = facts + "\n구매를 고민하는 사람에게 줄 한 줄 판단을 3조각으로 써라. 숫자는 쓰지 마라. 존댓말 '~해요' 체.\n"
            + "- strength: 확실한 장점 (예: '조용하고 냄새 적은 건 확실해요') 20자 안팎\n"
            + "- tradeoff: 감수해야 할 점 (예: '대신 가격·용량·처리 시간은 감수해야 하고') 25자 안팎\n"
            + "- warning : 주의할 점. 고장 경험이 있으면 반드시 언급 (예: '고장 경험담이 적지 않아요') 20자 안팎\n"
            + "위 목록에 없는 장단점은 지어내지 마라.";
        System.out.println("[9-2] Gemini: AI 한 줄 판단");
        Map<String, Object> hl = asMap(callGemini(prompt, Map.of("type", "OBJECT",
                "properties", Map.of("strength", Map.of("type", "STRING"), "tradeoff", Map.of("type", "STRING"),
                                     "warning", Map.of("type", "STRING")),
                "required", List.of("strength", "tradeoff", "warning")), key));

        // ⑥ 맨 아래 한 줄
        Map<String, Object> ex = asMap(cov.get("excluded"));
        String footer = "분석 범위: 유효 리뷰 " + n + "개 (체험단 " + num(ex.get("sponsored")) + "개·별점만 있는 리뷰 제외) · "
                + "숫자는 \"이 내용을 말한 리뷰 수\"이고 전체 구매자 비율이 아니에요 · 5점 리뷰는 사진 리뷰 위주로 수집됨";

        Map<String, Object> screen = new LinkedHashMap<>();
        screen.put("productName", "미닉스 더 플렌더 PRO 음식물 처리기");
        screen.put("headline", hl);
        screen.put("satisfied", Map.of("count", num(s.get("positiveCount")), "total", n));
        screen.put("failures", failures);
        screen.put("cons", cons);
        screen.put("pros", pros);
        screen.put("footer", footer);
        screen.put("rejectedQuotes", rejectedQuotes);   // 주제와 안 맞아 뺀 후보 수 (검증용)
        return screen;
    }

    /** 저장 파일에서 읽은 숫자(Double)·새로 만든 숫자(Integer) 모두 정수로 */
    private static int num(Object o) { return ((Number) o).intValue(); }

    /** 묶음 하나의 대표 문장 후보 (최대 6개) */
    private static Map<String, Object> candidates(Map<String, Object> g, Map<String, Map<String, Object>> byId,
                                                  String field, boolean cons) {
        String label = String.valueOf(g.get("label"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object id : asList(g.get("reviewIds"))) {
            Map<String, Object> r = byId.get(String.valueOf(id));
            if (r == null || r.get(field) == null) continue;
            for (Object m : asList(r.get(field))) {
                Map<String, Object> mk = asMap(m);
                String q = String.valueOf(mk.get("quote")).trim();
                if (!label.equals(mk.get("label")) || q.length() < 10 || q.length() > 70) continue;
                list.add(Map.of("reviewId", String.valueOf(id), "rating", num(r.get("rating")), "text", q));
            }
        }
        list.sort(Comparator.comparingInt((Map<String, Object> m) -> (cons ? 1 : -1) * num(m.get("rating")))
                .thenComparingInt(m -> Math.abs(String.valueOf(m.get("text")).length() - 28)));  // 너무 짧지도 길지도 않게
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", cons ? "단점" : "장점");
        out.put("label", label);
        out.put("mentions", num(g.get("mentions")));
        out.put("reviewIds", g.get("reviewIds"));
        out.put("cands", new ArrayList<>(list.subList(0, Math.min(6, list.size()))));
        return out;
    }

    /** 콘솔에 화면 미리보기 (목업과 같은 순서) */
    private static void printScreen(Map<String, Object> sc) {
        Map<String, Object> h = asMap(sc.get("headline"));
        Map<String, Object> st = asMap(sc.get("satisfied"));
        Map<String, Object> f = asMap(sc.get("failures"));
        System.out.println("\n================ 분석 결과 화면 ================");
        System.out.println(sc.get("productName"));
        System.out.println("[AI 한 줄 판단] " + h.get("strength") + " " + h.get("tradeoff") + " " + h.get("warning"));
        System.out.println("[만족한 리뷰] " + st.get("count") + " / " + st.get("total") + "개");
        System.out.println("\n[사기 전에 꼭 알아야 할 것] " + f.get("count") + "개 리뷰가 고장을 겪었어요");
        System.out.println("  " + f.get("typeLine"));
        System.out.println("  " + f.get("periodLine"));
        for (Object q : asList(f.get("quotes"))) System.out.println("  \"" + asMap(q).get("text") + "\" " + asMap(q).get("rating") + "★");
        String[][] parts = {{"cons", "자주 나온 아쉬운 점"}, {"pros", "좋다는 평가"}};
        for (String[] p : parts) {
            System.out.println("\n[" + p[1] + "]");
            for (Object o : asList(sc.get(p[0]))) {
                Map<String, Object> g = asMap(o);
                Object q = g.get("quote");
                System.out.println("  " + g.get("label") + " — " + g.get("mentions") + "개 리뷰"
                        + (g.get("conflictsWith") != null ? "   ※ '" + g.get("conflictsWith") + "'과 반대 경험" : ""));
                System.out.println("     " + (q == null ? "(주제가 맞는 문장 없음)" : "\"" + asMap(q).get("text") + "\" " + asMap(q).get("rating") + "★"));
            }
        }
        System.out.println("\n" + sc.get("footer"));
        System.out.println("(주제와 안 맞아 뺀 후보 문장: " + sc.get("rejectedQuotes") + "개)");
        System.out.println("================================================");
    }

    private static final String[] FAILURE_TYPES = {"작동 오류", "누수", "분쇄·건조 불가", "파손", "불량 도착", "기타"};
    private static final String CRITICAL_RULE =
        "AI는 고장 사실(유형·원인·기간·반복)과 근거 구절만 뽑고, 판정은 코드 규칙으로 한다. "
      + "① 근거 구절이 원문에 없으면 고장으로 보지 않음 "
      + "② 원인이 사용자 과실·사고이고 그 근거 구절이 원문에 있으면 '제외' "
      + "③ 사용 기간이 1년 이상이고 그 근거 구절이 원문에 있으면 '내구성'(반복 여부와 함께 따로 집계) "
      + "④ 나머지(1년 이내 또는 기간 불명)는 '치명'. 근거가 확인 안 된 원인·기간은 '알 수 없음'으로 보고 치명 쪽에 남긴다(누락 방지).";

    /**
     * AI가 뽑은 고장 "사실"을 코드 규칙으로 판정한다. 고장이 없으면 null.
     * 결과: decision(치명/내구성/제외), reason(적용 규칙), failureType, failureQuote, cause, causeQuote,
     *       period, periodQuote, repeated
     */
    private static Map<String, Object> decideFailure(Object failureObj, Map<String, Object> row) {
        if (failureObj == null) return null;
        Map<String, Object> f = asMap(failureObj);
        if (!Boolean.TRUE.equals(f.get("has_failure"))) return null;

        Map<String, Object> d = new LinkedHashMap<>();
        String fq = String.valueOf(f.get("failure_quote"));
        if (!inOriginal(row, fq)) {                     // ① 근거 없는 고장 주장은 버림
            d.put("decision", "근거 없음");             // 호출한 쪽에서 버린 개수에 더하고 건너뜀
            return d;
        }
        String cause = String.valueOf(f.get("cause"));
        String cq = String.valueOf(f.get("cause_quote"));
        String period = String.valueOf(f.get("period"));
        String pq = String.valueOf(f.get("period_quote"));
        // 근거가 확인 안 되는 원인·기간은 "알 수 없음"으로 되돌린다
        if ("사용자 과실·사고".equals(cause) && !inOriginal(row, cq)) { cause = "알 수 없음"; cq = ""; }
        if (!"알 수 없음".equals(period) && !inOriginal(row, pq)) { period = "알 수 없음"; pq = ""; }
        boolean repeated = Boolean.TRUE.equals(f.get("repeated"));

        String decision, reason;
        if ("사용자 과실·사고".equals(cause)) {
            decision = "제외"; reason = "② 사용자 과실·사고 (근거: \"" + cq + "\")";
        } else if ("1년 이상".equals(period)) {
            decision = "내구성"; reason = "③ 1년 이상 사용 후 고장" + (repeated ? ", 반복 고장" : "") + " (근거: \"" + pq + "\")";
        } else {
            decision = "치명";
            reason = "④ 제품 고장, 사용 기간 " + period + (repeated ? ", 반복 고장" : "");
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

    /** ② 응답의 [{label, quote}] 중 원문에 있는 것만 묶음에 넣는다. 버린 개수를 돌려준다. */
    private static int addVerified(Object marks, Map<String, Map<String, String>> hits,
                                   Map<String, Object> row, String id, List<Object> kept) {
        int bad = 0;
        if (marks == null) return 0;
        for (Object o : asList(marks)) {
            Map<String, Object> mk = asMap(o);
            String label = String.valueOf(mk.get("label"));
            String quote = String.valueOf(mk.get("quote"));
            if (!hits.containsKey(label)) continue;
            if (!inOriginal(row, quote)) { bad++; continue; }       // 지어냈거나 바꿔 쓴 문장 → 버림
            if (hits.get(label).containsKey(id)) continue;           // 같은 리뷰 중복 표시
            hits.get(label).put(id, quote);
            kept.add(Map.of("label", label, "quote", quote));
        }
        return bad;
    }

    /** 문장이 그 리뷰의 제목이나 본문에 실제로 있는지 (띄어쓰기·문장부호 차이는 무시) */
    private static boolean inOriginal(Map<String, Object> row, String text) {
        String t = norm(text == null ? "" : text);
        if (t.length() < 2) return false;
        return norm(String.valueOf(row.get("content"))).contains(t)
            || norm(String.valueOf(row.get("title"))).contains(t);
    }

    /** {label(enum), quote} 스키마 */
    private static Map<String, Object> labelQuote(List<String> labels) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "OBJECT");
        m.put("properties", Map.of("label", enumOrString(labels), "quote", Map.of("type", "STRING")));
        m.put("required", List.of("label", "quote"));
        return m;
    }

    /**
     * 묶음별 결과: 언급 리뷰 수, 비율(유효 리뷰 기준), 별점별 수, 리뷰 ID 전체,
     * 대표 인용문 3개(별점이 서로 다른 리뷰에서 고름. 단점은 낮은 별점부터, 장점은 높은 별점부터)
     */
    private static List<Object> buildGroups(Map<String, Map<String, String>> hits,
                                            Map<String, Map<String, Object>> byId, int n, boolean cons,
                                            Set<String> quotedIds) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> e : hits.entrySet()) {
            Map<String, String> members = e.getValue();          // 리뷰 ID → 검증된 근거 문장
            if (members.isEmpty()) continue;

            Map<Integer, Integer> byStar = new TreeMap<>(Comparator.reverseOrder());   // 5점부터 표시
            for (String id : members.keySet()) byStar.merge((Integer) byId.get(id).get("rating"), 1, Integer::sum);

            // 대표 인용문: 별점 순으로 정렬한 뒤, 서로 다른 별점에서 하나씩 먼저 고른다
            List<String> order = new ArrayList<>(members.keySet());
            order.sort(Comparator.comparingInt(id -> (cons ? 1 : -1) * (Integer) byId.get(id).get("rating")));
            List<Object> quotes = new ArrayList<>();
            // pass 0: 별점도 다르고 다른 묶음에서 안 쓴 리뷰 / pass 1: 별점만 다르게 / pass 2: 아무거나
            Set<Object> usedStars = new HashSet<>();
            for (int pass = 0; pass < 3 && quotes.size() < 3; pass++)
                for (String id : order) {
                    if (quotes.size() >= 3) break;
                    Object star = byId.get(id).get("rating");
                    boolean already = quotes.stream().anyMatch(q -> asMap(q).get("reviewId").equals(id));
                    if (already) continue;
                    if (pass < 2 && usedStars.contains(star)) continue;
                    if (pass == 0 && quotedIds.contains(id)) continue;
                    usedStars.add(star);
                    quotedIds.add(id);
                    quotes.add(Map.of("reviewId", id, "rating", star, "text", members.get(id)));
                }

            Map<String, Object> m = new LinkedHashMap<>();
            m.put("label", e.getKey());
            m.put("mentions", members.size());
            m.put("mentionRate", Math.round(members.size() * 1000.0 / n) / 10.0);   // 유효 리뷰 중 %
            m.put("rateBasis", "유효 리뷰 " + n + "개 중");
            m.put("byStar", byStar);
            m.put("reviewIds", new ArrayList<>(members.keySet()));
            m.put("quotes", quotes);
            result.add(m);
        }
        result.sort((a, b) -> (Integer) b.get("mentions") - (Integer) a.get("mentions"));
        return new ArrayList<>(result);
    }

    /** AI에게 줄 리뷰 한 줄 요약 */
    private static String shortLine(Map<String, Object> r, int max) {
        return "[id=" + r.get("reviewId") + " | 별점=" + r.get("rating") + " | 장점=" + r.get("pros")
                + " | 단점=" + r.get("cons") + " | 심각도=" + r.get("severity") + "] "
                + cut(String.valueOf(r.get("content")).replaceAll("\\s+", " "), max);
    }

    private static String cut(String s, int max) { return s.length() > max ? s.substring(0, max) + "…" : s; }

    private static List<String> topLabels(Object o, int max) {
        List<String> l = new ArrayList<>();
        for (Object x : asList(o)) { String s = String.valueOf(x).trim(); if (!s.isEmpty() && !l.contains(s)) l.add(s); }
        return l.size() > max ? new ArrayList<>(l.subList(0, max)) : l;
    }

    private static Map<String, Object> enumOrString(List<String> labels) {
        return labels.isEmpty() ? Map.of("type", "STRING") : Map.of("type", "STRING", "enum", labels);
    }

    /** 콘솔에 "대시보드 미리보기" 출력 */
    private static void printSummary(Map<String, Object> s) {
        int n = ((Number) s.get("analyzedCount")).intValue();
        System.out.println("\n================ 대시보드 미리보기 ================");
        System.out.println("판정: " + s.get("verdict"));
        System.out.println("유효 리뷰 " + n + "개 중 긍정 " + s.get("positiveCount") + "개");
        // 고장 판정 3칸: 치명 / 내구성(1년 이상) / 제외(사용자 과실). 항목마다 유형·근거·적용 규칙을 보여 준다.
        String[][] fparts = {{"critical", "제품 결함으로 사용할 수 없게 된 경험(치명)"},
                             {"durability", "1년 이상 사용 후 고장(내구성, 따로 집계)"},
                             {"excludedFailures", "제외: 사용자 과실·사고"}};
        for (String[] fp : fparts) {
            List<Object> items = s.get(fp[0]) == null ? List.of() : asList(s.get(fp[0]));
            System.out.println("\n" + fp[1] + ": " + items.size() + "개 리뷰");
            for (Object o : items) {
                Map<String, Object> c = asMap(o);
                System.out.println("  - [" + c.get("rating") + "점 #" + c.get("reviewId") + "] <" + c.get("failureType")
                        + "> \"" + c.get("failureQuote") + "\"");
                System.out.println("      판정 근거: " + c.get("reason") + " | 묶음 " + c.get("labels"));
            }
        }
        if (s.get("failureByType") != null)
            System.out.println("\n고장 유형별 (치명+내구성): " + s.get("failureByType"));
        String[][] parts = {{"consTop", "반복되는 단점"}, {"prosTop", "구매자가 평가한 장점"}};
        for (String[] part : parts) {
            System.out.println("\n" + part[1] + " (언급 리뷰 수 · 유효 리뷰 " + n + "개 기준)");
            int rank = 1;
            for (Object o : asList(s.get(part[0]))) {
                Map<String, Object> g = asMap(o);
                System.out.println("  " + rank++ + ". " + g.get("label") + " — " + g.get("mentions") + "개 ("
                        + g.get("mentionRate") + "%)  별점별 " + g.get("byStar"));
                for (Object q : asList(g.get("quotes"))) {
                    Map<String, Object> qq = asMap(q);
                    System.out.println("       [" + qq.get("rating") + "점 #" + qq.get("reviewId") + "] \"" + qq.get("text") + "\"");
                }
            }
        }
        if (s.get("unlabeledCons") != null) {
            List<Object> u = asList(s.get("unlabeledCons"));
            System.out.println("\n단점이 있는데 어느 묶음에도 안 들어간 리뷰: " + u.size() + "개 (앞 10개)");
            for (Object o : u.subList(0, Math.min(10, u.size()))) {
                Map<String, Object> m = asMap(o);
                System.out.println("  - [" + m.get("rating") + "점 #" + m.get("reviewId") + "] " + m.get("cons"));
            }
        }
        if (s.get("rejectedMarks") != null)
            System.out.println("\n(근거 문장이 원문에 없어서 집계에서 뺀 표시: " + s.get("rejectedMarks") + "개)");
        System.out.println("===================================================");
    }
    // =====================================================================
    // [5] 별점 비율 보정
    //   1~3점을 일부러 많이 모았기 때문에, 그냥 세면 불만 비율이 실제보다 크게 나온다.
    //   그래서 "별점별 비율"을 따로 구한 뒤, 상품 전체의 실제 별점 비율로 가중 평균한다.
    //
    //   예) 5점이 실제 91%, 1점이 1.5%
    //       5점 리뷰 중 크기 불만 8%, 1점 리뷰 중 크기 불만 40% 라면
    //       크기 불만 ≈ 0.91×8% + 0.015×40% + ...
    //   (표본이 하나도 없는 별점은 계산에서 빼고, 남은 별점끼리 비율을 다시 맞춘다)
    // =====================================================================
    private static Map<String, Double> weightedPercent(Map<Integer, Map<String, Integer>> byStar,
                                                       Map<Integer, Integer> nByStar,
                                                       Map<Integer, Integer> totalByStar) {
        // 분석된 별점들의 실제 리뷰 수 합계
        double totalW = 0;
        for (int star : nByStar.keySet()) totalW += totalByStar.getOrDefault(star, 0);

        Map<String, Double> pct = new LinkedHashMap<>();
        for (int star : nByStar.keySet()) {
            double w = totalW == 0 ? 0 : totalByStar.getOrDefault(star, 0) / totalW;  // 이 별점의 실제 비중
            int n = nByStar.get(star);
            for (Map.Entry<String, Integer> e : byStar.get(star).entrySet())
                pct.merge(e.getKey(), w * e.getValue() / n * 100, Double::sum);
        }
        // 소수 첫째 자리까지만, 큰 순서로 정렬
        Map<String, Double> sorted = new LinkedHashMap<>();
        pct.entrySet().stream()
           .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
           .forEach(e -> sorted.put(e.getKey(), Math.round(e.getValue() * 10) / 10.0));
        return sorted;
    }

    /** 비교용: 공백과 문장부호를 모두 지운다 */
    private static String norm(String s) {
        return s.replaceAll("[\\s\\p{Punct}·~…!?。、]", "");
    }

    // ===================== 작은 보조 함수들 =====================

    /** GET/POST 요청 → 성공이면 본문, 실패면 내용 출력 후 null */
    private static String send(HttpRequest req) throws Exception {
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() / 100 == 2) return res.body();
        System.out.println("실패 HTTP " + res.statusCode() + "\n" + res.body());
        return null;
    }

    private static String countByRating(List<Map<String, Object>> list) {
        Map<Integer, Integer> m = new TreeMap<>(Comparator.reverseOrder());
        for (Map<String, Object> r : list) m.merge((Integer) r.get("rating"), 1, Integer::sum);
        StringBuilder sb = new StringBuilder("(");
        m.forEach((k, v) -> sb.append(k).append("점 ").append(v).append("개, "));
        return sb.length() > 1 ? sb.substring(0, sb.length() - 2) + ")" : "()";
    }

    private static String withPercent(Map<String, Integer> m, int n) {
        StringBuilder sb = new StringBuilder();
        m.forEach((k, v) -> {
            if (v > 0) sb.append(k).append(" ").append(v).append("개(")
                         .append(Math.round(v * 100.0 / n)).append("%)  ");
        });
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) { return (List<Object>) o; }
}
