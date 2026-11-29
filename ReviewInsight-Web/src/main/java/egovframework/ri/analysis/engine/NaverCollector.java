package egovframework.ri.analysis.engine;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 네이버 쇼핑 리뷰 수집 (Apify 액터 zen-studio/naver-product-detail-scraper).
 *   - 상품 정보(이름, 별점별 전체 리뷰 수) + 리뷰를 같은 실행에서 받는다.
 *   - 리뷰는 액터가 별도 데이터셋("reviews")에 넣으므로, 실행의 key-value store 에 있는
 *     저장소 이름표(__STORAGE_ALIASES_MAPPING)로 그 데이터셋 ID를 찾는다.
 *   - 작성자 아이디(userId·reviewerId) 등 개인정보는 받자마자 버린다.
 * 토큰은 환경변수 APIFY_TOKEN 에서만 읽는다.
 */
public class NaverCollector {

    public static final String ACTOR = "zen-studio~naver-product-detail-scraper";
    /** 실행 1번 비용 상한 (USD). 리뷰 1개 약 $0.001 */
    private static final double MAX_CHARGE_USD = 0.6;

    /** 지원하는 주소: 스마트스토어 · 브랜드스토어 상품, 가격비교(카탈로그) 상품 */
    private static final Pattern STORE = Pattern.compile("^https?://(?:m\\.)?(?:smartstore|brand)\\.naver\\.com/[^/?#]+/products/(\\d+)");
    private static final Pattern CATALOG = Pattern.compile("^https?://(?:m\\.)?search\\.shopping\\.naver\\.com/catalog/(\\d+)");
    /** 대표 사진: 네이버 이미지 서버(https, *.pstatic.net) 주소만 받는다. 파일은 저장하지 않는다 */
    private static final Pattern NAVER_IMAGE = Pattern.compile("^https://[a-z0-9.-]+\\.pstatic\\.net/[^\\s\"'<>]{1,450}$");

    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();

    public NaverCollector() {
        token = egovframework.ri.cmmn.ApiKeys.get("APIFY_TOKEN");
        if (token == null || token.isBlank())
            throw new IllegalStateException("서버 환경변수 APIFY_TOKEN 이 없어요.");
    }

    /** URL 에서 상품번호. 네이버 상품 주소가 아니면 null */
    public static String productId(String url) {
        if (url == null) return null;
        Matcher m = STORE.matcher(url.trim());
        if (m.find()) return m.group(1);
        m = CATALOG.matcher(url.trim());
        return m.find() ? m.group(1) : null;
    }

    /** 수집 결과 */
    public static class Result {
        public String productName = "";
        public String imageUrl;                                             // 대표 사진 주소. 검증 통과 못 하면 null
        public Map<Integer, Integer> totalByStar = new LinkedHashMap<>();   // 상품 전체 별점별 리뷰 수
        public List<Map<String, Object>> reviews = new ArrayList<>();      // PipelineTest.clean() 이 받는 모양
        public int fetched;                                                 // 받은 리뷰 수 (중복 포함)
    }

    /**
     * @param sorts  "RECENT", "RANKING" 중 (각각 따로 실행해서 합친다)
     * @param perSort 정렬마다 받을 리뷰 수
     * @param onRun  실행 하나가 끝날 때마다 (진행률 표시용)
     */
    public Result collect(String url, List<String> sorts, int perSort, Runnable onRun) throws Exception {
        Result out = new Result();
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (String sort : sorts) {
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("productUrls", List.of(url.trim()));
            input.put("includeDetailContent", false);
            input.put("includeReviewStats", true);
            input.put("includeReviews", true);
            input.put("maxReviewsPerProduct", perSort);
            input.put("reviewSort", sort);

            Map<String, Object> run = startAndWait(input);
            String status = String.valueOf(run.get("status"));
            if (!"SUCCEEDED".equals(status) && !"TIMED-OUT".equals(status))
                throw new IllegalStateException("리뷰 수집이 실패했어요 (Apify " + status + ")");
            // 액터 무료 실행 횟수(25번)를 다 쓰면 실행은 "성공"인데 리뷰 없이 안내 문구만 남긴다
            String sm = str(run.get("statusMessage"));
            if (sm.contains("Free plan") || sm.contains("Upgrade your plan"))
                throw new IllegalStateException("리뷰 수집 서비스(Apify) 액터의 무료 실행 횟수를 다 써서 새 상품을 수집할 수 없어요. "
                        + "이미 분석한 상품은 결과를 볼 수 있어요.");

            // 상품 정보 (기본 데이터셋 첫 행)
            List<Object> prod = Json.list(Json.parse(get("/datasets/" + run.get("defaultDatasetId") + "/items?clean=true&limit=1"
                    + "&fields=productName,catalogName,reviewCountByScore,representativeImageUrl,images,catalogImages")));
            if (!prod.isEmpty()) {
                Map<String, Object> p = Json.map(prod.get(0));
                String nm = String.valueOf(p.getOrDefault("productName", ""));
                if ((nm.isEmpty() || "null".equals(nm)) && p.get("catalogName") != null) nm = String.valueOf(p.get("catalogName"));
                if (out.productName.isEmpty() && !"null".equals(nm)) out.productName = nm;
                if (out.totalByStar.isEmpty() && p.get("reviewCountByScore") instanceof Map)
                    Json.map(p.get("reviewCountByScore")).forEach((k, v) -> out.totalByStar.put(Integer.parseInt(k), Json.num(v)));
                if (out.imageUrl == null) {
                    // 대표 사진 → 상품 사진 첫 장 → 카탈로그 사진 첫 장 순으로
                    String raw = str(p.get("representativeImageUrl"));
                    if (raw.isEmpty() || "null".equals(raw)) raw = firstImage(p.get("images"));
                    if (raw.isEmpty() || "null".equals(raw)) raw = firstImage(p.get("catalogImages"));
                    out.imageUrl = imageUrl(raw);
                    System.out.println("[NaverCollector] 사진 주소 받음=[" + (raw.length() > 200 ? raw.substring(0, 200) + "…" : raw)
                            + "] → " + (out.imageUrl != null ? "저장" : "버림"));
                }
            }

            // 리뷰 데이터셋 찾기
            // 액터가 리뷰를 하나도 못 받으면 리뷰 데이터셋 목록(__STORAGE_ALIASES_MAPPING)을 만들지 않아 404 가 온다.
            // 그때는 이 정렬은 리뷰 0개로 보고 넘어간다 (둘 다 0개면 runJob 이 "리뷰를 하나도 받지 못했어요"로 끝냄)
            String reviewsDs = null;
            String aliasJson;
            try {
                aliasJson = get("/key-value-stores/" + run.get("defaultKeyValueStoreId") + "/records/__STORAGE_ALIASES_MAPPING");
            } catch (IllegalStateException e) {
                if (!String.valueOf(e.getMessage()).contains("HTTP 404")) throw e;
                System.out.println("[NaverCollector] " + label(sort) + ": 리뷰 데이터셋 없음 (액터가 리뷰를 못 받음) run=" + run.get("id"));
                aliasJson = "{}";
            }
            Object alias = Json.map(Json.parse(aliasJson)).entrySet().stream()
                    .filter(e -> e.getKey().startsWith("Dataset,reviews")).map(Map.Entry::getValue).findFirst().orElse(null);
            if (alias != null) reviewsDs = String.valueOf(alias);
            if (reviewsDs == null) { if (onRun != null) onRun.run(); continue; }

            String fields = "mallReviewId,reviewId,reviewRating,starScore,reviewText,content,reviewDate,registerDate,hasImages";
            for (int offset = 0; ; offset += 500) {
                List<Object> page = Json.list(Json.parse(get("/datasets/" + reviewsDs + "/items?clean=true&limit=500&offset=" + offset
                        + "&fields=" + fields)));
                for (Object o : page) {
                    Map<String, Object> r = Json.map(o);
                    out.fetched++;
                    String id = str(r.get("mallReviewId"));
                    if (id.isEmpty()) id = str(r.get("reviewId"));
                    if (id.isEmpty()) continue;
                    Map<String, Object> m = byId.get(id);
                    if (m != null) {                                      // 다른 정렬에서도 나온 리뷰: 출처만 추가
                        Json.list(m.get("sources")).add("네이버 " + label(sort));
                        continue;
                    }
                    m = new LinkedHashMap<>();
                    m.put("reviewId", id);
                    m.put("rating", Json.num(r.get("reviewRating") != null ? r.get("reviewRating") : r.get("starScore")));
                    m.put("title", "");                                   // 네이버 title 은 본문 앞부분이라 쓰지 않음
                    String text = str(r.get("reviewText"));
                    if (text.isEmpty()) text = str(r.get("content"));
                    m.put("content", text.replaceAll("(?i)<br\\s*/?>", "\n"));
                    String d = str(r.get("reviewDate"));
                    if (d.isEmpty()) d = str(r.get("registerDate"));
                    m.put("reviewedAt", d.isEmpty() ? null : (d.length() == 10 ? d + "T00:00:00" : d));
                    m.put("hasPhoto", Boolean.TRUE.equals(r.get("hasImages")));
                    List<Object> src = new ArrayList<>();
                    src.add("네이버 " + label(sort));
                    m.put("sources", src);
                    byId.put(id, m);
                }
                if (page.size() < 500) break;
            }
            if (onRun != null) onRun.run();
        }
        out.reviews.addAll(byId.values());
        return out;
    }

    private static String label(String sort) { return "RECENT".equals(sort) ? "최신순" : "랭킹순"; }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    /** [{imageUrl: "..."}, ...] 의 첫 imageUrl. 없으면 "" */
    private static String firstImage(Object list) {
        if (!(list instanceof List) || ((List<?>) list).isEmpty()) return "";
        Object first = ((List<?>) list).get(0);
        return first instanceof Map ? str(((Map<?, ?>) first).get("imageUrl")) : "";
    }

    /** 외부(Apify)에서 받은 사진 주소 검증. 네이버 이미지 서버 https 주소가 아니면 null */
    static String imageUrl(String u) {
        if (u == null) return null;
        if (u.startsWith("http://") && u.contains(".pstatic.net/")) u = "https://" + u.substring(7);
        return NAVER_IMAGE.matcher(u).matches() ? u : null;
    }

    /** 실행 시작 → 끝날 때까지 10초마다 확인 (최대 20분) */
    private Map<String, Object> startAndWait(Map<String, Object> input) throws Exception {
        String res = send(HttpRequest.newBuilder()
                .uri(URI.create("https://api.apify.com/v2/acts/" + ACTOR + "/runs?maxTotalChargeUsd=" + MAX_CHARGE_USD))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(input))).build());
        Map<String, Object> run = Json.map(Json.map(Json.parse(res)).get("data"));
        String runId = String.valueOf(run.get("id"));
        long start = System.currentTimeMillis();
        while (true) {
            String st = String.valueOf(run.get("status"));
            if (!"READY".equals(st) && !"RUNNING".equals(st)) return run;
            if (System.currentTimeMillis() - start > 20 * 60_000L)
                throw new IllegalStateException("리뷰 수집이 20분 넘게 끝나지 않았어요.");
            Thread.sleep(10_000);
            run = Json.map(Json.map(Json.parse(get("/actor-runs/" + URLEncoder.encode(runId, StandardCharsets.UTF_8)))).get("data"));
        }
    }

    private String get(String path) throws Exception {
        return send(HttpRequest.newBuilder().uri(URI.create("https://api.apify.com/v2" + path))
                .header("Authorization", "Bearer " + token).GET().build());
    }

    private String send(HttpRequest req) throws Exception {
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() / 100 == 2) return res.body();
        String b = res.body();
        throw new IllegalStateException("Apify 요청 실패 HTTP " + res.statusCode() + ": " + (b.length() > 300 ? b.substring(0, 300) : b));
    }
}
