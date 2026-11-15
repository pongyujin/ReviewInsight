import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Review Insight - 미닉스 데이터 합치기 + 유효 리뷰 확정
 *
 * 여러 번, 여러 방식으로 모은 쿠팡 리뷰를 하나로 합치고 다음을 정리한다.
 *   1) 중복 제거      : 같은 reviewId는 하나로. 대신 "어느 방식으로 수집됐는지(sources)"는 모두 기록
 *   2) 제외          : 글 없음(별점만), 체험단·무료 제공 고지 문구
 *   3) 보고          : 출처별 개수, 별점별 유효 개수, 별점별 수집 기간, 사진 리뷰 비율
 *   4) 저장          : merged_minix.json (PipelineTest가 바로 읽는 형식)
 *
 * 수집 방식이 달라서 항목 이름이 제각각이라 normalize()에서 통일한다.
 *   parsebird(최신순/도움순) : reviewId, reviewedAt(문자열), attachments, isAdventurerReview ...
 *   zen-studio / 크롬 수집   : reviewId, reviewAt(밀리초)
 *   omkar(Apify)             : review_id, created_at, image_count, is_incentivized
 *
 * 필요: 환경변수 APIFY_TOKEN (Apify에 남아 있는 수집분을 내려받기 위해. 7일 뒤 삭제되니 그 전에 실행)
 * 같은 폴더에 MiniJson.java 필요. 개인 정보(작성자 이름·이메일)는 저장하지 않는다.
 */
public class DatasetMerger {

    // ---------- 1. 맥의 프로젝트 폴더에 있는 파일들 (없으면 건너뜀) ----------
    private static final String[][] LOCAL_FILES = {
        {"reviews_newest.json",  "parsebird 최신순 500 (11/12)"},
        {"reviews_best.json",    "parsebird 도움순 100 (11/12)"},
        {"reviews.json",         "parsebird 최신순 20 (11/10)"},
        {"reviews_zen.json",     "zen-studio 최신순 20 (11/13)"},
        {"reviews_browser.json", "크롬 수집 최신순 30 (11/14)"},
    };

    // ---------- 2. Apify에 남아 있는 omkar 수집분 (데이터셋 ID, 설명) ----------
    private static final String[][] APIFY_DATASETS = {
        {"Ndes0DHWSY5mJ5pTq", "omkar 최신순 100"},
        {"qtR4zlhtcLdRODt60", "omkar 1점"}, {"FoGUAWa9Ed0DEMP0Z", "omkar 1점"}, {"t4h6vIptCcLNCcRKT", "omkar 1점"},
        {"5MpStE7OTMtnHwaRQ", "omkar 2점"}, {"YuF7bbZt3HNBE1bYH", "omkar 2점"},
        {"uZG2pAAS62Wl3Xjeg", "omkar 3점"}, {"8yAfxgLI9fahfMI3r", "omkar 3점"},
        {"V03wah9RXZ4QXqzdU", "omkar 4점"}, {"AsWOsR1rdAGMoeC3h", "omkar 4점"},
        {"Yz55nG7ZT3Rcq2isd", "omkar 5점"}, {"xAt3YJAif2Y8A5kwC", "omkar 5점"},
    };

    // 체험단·협찬 고지 문구
    private static final Pattern SPONSORED = Pattern.compile(
            "체험단|무료\\s*(로\\s*)?제공\\s*받|제공\\s*받아\\s*작성|협찬|원고료|소정의");

    private static final HttpClient http = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();   // reviewId → 정리된 리뷰
        Map<String, Integer> rawBySource = new LinkedHashMap<>();         // 출처별 받은 개수
        Map<Integer, Integer> productStars = null;                        // 상품 전체 별점 분포
        int rawTotal = 0;

        // ---------- 맥 파일 읽기 ----------
        for (String[] f : LOCAL_FILES) {
            Path p = Path.of(f[0]);
            if (!Files.exists(p)) { System.out.println("(없음) " + f[0]); continue; }
            List<Object> items = asList(MiniJson.parse(Files.readString(p, StandardCharsets.UTF_8)));
            int n = 0;
            for (Object o : items) {
                Map<String, Object> m = asMap(o);
                if (m.get("reviewId") == null) {                      // 상품 요약 줄
                    Map<Integer, Integer> s = starsFromSummary(m);
                    if (!s.isEmpty()) productStars = s;              // 나중에 읽은 파일(더 최근)이 우선
                    continue;
                }
                add(merged, normalize(m), f[1]);
                n++;
            }
            rawBySource.merge(f[1], n, Integer::sum);
            rawTotal += n;
        }

        // ---------- Apify 데이터셋 내려받기 ----------
        String token = System.getenv("APIFY_TOKEN");
        if (token == null || token.isBlank()) {
            System.out.println("APIFY_TOKEN 이 없어서 Apify 수집분은 건너뜁니다.");
        } else {
            for (String[] d : APIFY_DATASETS) {
                String body = get("https://api.apify.com/v2/datasets/" + d[0]
                        + "/items?format=json&clean=true"
                        + "&fields=type,review_id,rating,title,content,created_at,image_count,is_incentivized,"
                        + "stars_1,stars_2,stars_3,stars_4,stars_5", token);
                if (body == null) { System.out.println("(내려받기 실패) " + d[0]); continue; }
                int n = 0;
                for (Object o : asList(MiniJson.parse(body))) {
                    Map<String, Object> m = asMap(o);
                    if (!"review".equals(m.get("type"))) continue;
                    if (m.get("stars_5") != null) productStars = starsFromOmkar(m);   // 11/14 기준 최신 분포
                    add(merged, normalize(m), d[1]);
                    n++;
                }
                rawBySource.merge(d[1], n, Integer::sum);
                rawTotal += n;
            }
        }

        // ---------- 제외 기준 적용 ----------
        int noText = 0, sponsored = 0;
        List<Map<String, Object>> valid = new ArrayList<>();
        for (Map<String, Object> r : merged.values()) {
            String content = (String) r.get("content");
            String title = (String) r.get("title");
            boolean hasText = content.length() >= 5 || title.length() >= 5;
            if (!hasText) { noText++; continue; }
            if (Boolean.TRUE.equals(r.get("_flagSponsored"))
                    || SPONSORED.matcher(content + " " + title).find()) { sponsored++; continue; }
            r.remove("_flagSponsored");
            valid.add(r);
        }

        // ---------- 보고 ----------
        System.out.println("\n========== 미닉스 데이터 정리 결과 ==========");
        System.out.println("[출처별 받은 개수]");
        rawBySource.forEach((k, v) -> System.out.println("  " + k + ": " + v));
        System.out.println("  합계(중복 포함): " + rawTotal);
        System.out.println("\n[정리]");
        System.out.println("  중복 제거 후: " + merged.size() + "개 (중복 " + (rawTotal - merged.size()) + "개)");
        System.out.println("  - 글 없음(별점만) 제외: " + noText);
        System.out.println("  - 체험단·제공 고지 제외: " + sponsored);
        System.out.println("  = 유효 리뷰: " + valid.size() + "개");

        System.out.println("\n[별점별 유효 리뷰 / 상품 전체]");
        for (int star = 5; star >= 1; star--) {
            int s = star;
            List<Map<String, Object>> list = valid.stream().filter(r -> (Integer) r.get("rating") == s).toList();
            String from = list.stream().map(r -> (String) r.get("reviewedAt")).filter(Objects::nonNull).min(String::compareTo).orElse("-");
            String to = list.stream().map(r -> (String) r.get("reviewedAt")).filter(Objects::nonNull).max(String::compareTo).orElse("-");
            long photo = list.stream().filter(r -> Boolean.TRUE.equals(r.get("hasPhoto"))).count();
            System.out.printf("  %d점: 유효 %d개 / 전체 %s개 | 기간 %s ~ %s | 사진 리뷰 %d개(%d%%)%n",
                    s, list.size(), productStars == null ? "?" : productStars.getOrDefault(s, 0),
                    cut(from), cut(to), photo, list.isEmpty() ? 0 : Math.round(photo * 100.0 / list.size()));
        }

        // 어떤 수집 방식으로 들어왔는지 (한 리뷰가 여러 방식에 걸칠 수 있음)
        Map<String, Integer> bySource = new LinkedHashMap<>();
        for (Map<String, Object> r : valid)
            for (Object s : asList(r.get("sources"))) bySource.merge(String.valueOf(s), 1, Integer::sum);
        System.out.println("\n[유효 리뷰의 수집 출처 (겹침 포함)]");
        bySource.forEach((k, v) -> System.out.println("  " + k + ": " + v));

        // ---------- 저장: PipelineTest 형식 [요약, 리뷰...] ----------
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("productId", "8658187977");
        summary.put("mergedFrom", new ArrayList<>(rawBySource.keySet()));
        summary.put("excluded", Map.of("noText", noText, "sponsored", sponsored, "duplicates", rawTotal - merged.size()));
        List<Object> ratingSummaries = new ArrayList<>();
        if (productStars != null)
            productStars.forEach((k, v) -> ratingSummaries.add(Map.of("rating", k, "count", v)));
        summary.put("ratingSummary", Map.of("ratingSummaries", ratingSummaries));

        List<Object> out = new ArrayList<>();
        out.add(summary);
        out.addAll(valid);
        Files.writeString(Path.of("merged_minix.json"), MiniJson.stringify(out), StandardCharsets.UTF_8);
        System.out.println("\n저장: merged_minix.json (유효 리뷰 " + valid.size() + "개)");
    }

    // =====================================================================

    /** 출처마다 다른 항목 이름을 하나로 통일. 작성자 정보는 여기서 버려진다. */
    private static Map<String, Object> normalize(Map<String, Object> m) {
        Map<String, Object> r = new LinkedHashMap<>();
        Object id = m.get("reviewId") != null ? m.get("reviewId") : m.get("review_id");
        // 숫자로 들어온 ID는 소수점 없이 문자열로 (예: 1.06E9 → "1060521750")
        r.put("reviewId", id instanceof Number ? String.valueOf(((Number) id).longValue()) : String.valueOf(id));
        r.put("rating", ((Number) m.get("rating")).intValue());
        r.put("title", clean((String) m.get("title")));
        r.put("content", clean((String) m.get("content")));

        // 작성일 → "2026-11-10T01:09:43Z" 형식으로 통일
        String at = null;
        if (m.get("reviewedAt") instanceof String) at = (String) m.get("reviewedAt");
        else if (m.get("reviewAt") instanceof Number)
            at = Instant.ofEpochMilli(((Number) m.get("reviewAt")).longValue()).toString();
        else if (m.get("created_at") instanceof String)
            at = OffsetDateTime.parse((String) m.get("created_at")).toInstant().toString();
        r.put("reviewedAt", at);

        // 사진 리뷰 여부 (출처마다 표시 방법이 다름. 모르면 null)
        Boolean photo = null;
        if (m.get("hasPhoto") instanceof Boolean) photo = (Boolean) m.get("hasPhoto");
        else if (m.get("image_count") instanceof Number) photo = ((Number) m.get("image_count")).intValue() > 0;
        else if (m.get("attachments") instanceof List) photo = !((List<?>) m.get("attachments")).isEmpty();
        r.put("hasPhoto", photo);

        // 체험단 표시값 (쿠팡 원본 항목. false 는 일반 리뷰)
        Object inc = m.get("incentive");
        boolean flag = Boolean.TRUE.equals(m.get("isAdventurerReview")) || Boolean.TRUE.equals(m.get("vine"))
                || Boolean.TRUE.equals(m.get("is_incentivized"))
                || (inc instanceof Boolean ? (Boolean) inc : inc != null);
        r.put("_flagSponsored", flag);
        r.put("sources", new ArrayList<>());
        return r;
    }

    /** 합치기: 이미 있는 리뷰면 출처만 추가하고, 비어 있던 정보(본문·사진 여부)는 채운다 */
    @SuppressWarnings("unchecked")
    private static void add(Map<String, Map<String, Object>> merged, Map<String, Object> r, String source) {
        Map<String, Object> old = merged.get(r.get("reviewId"));
        if (old == null) { old = r; merged.put((String) r.get("reviewId"), r); }
        else {
            if (((String) old.get("content")).isEmpty()) old.put("content", r.get("content"));
            if (((String) old.get("title")).isEmpty()) old.put("title", r.get("title"));
            if (old.get("hasPhoto") == null) old.put("hasPhoto", r.get("hasPhoto"));
            if (Boolean.TRUE.equals(r.get("_flagSponsored"))) old.put("_flagSponsored", true);
        }
        List<Object> src = (List<Object>) old.get("sources");
        if (!src.contains(source)) src.add(source);
    }

    private static Map<Integer, Integer> starsFromSummary(Map<String, Object> m) {
        Map<Integer, Integer> s = new TreeMap<>(Comparator.reverseOrder());
        Object rs = m.get("ratingSummary");
        if (!(rs instanceof Map)) return s;
        for (Object o : asList(asMap(rs).get("ratingSummaries"))) {
            Map<String, Object> x = asMap(o);
            s.put(((Number) x.get("rating")).intValue(), ((Number) x.get("count")).intValue());
        }
        return s;
    }

    private static Map<Integer, Integer> starsFromOmkar(Map<String, Object> m) {
        Map<Integer, Integer> s = new TreeMap<>(Comparator.reverseOrder());
        for (int i = 1; i <= 5; i++)
            if (m.get("stars_" + i) instanceof Number) s.put(i, ((Number) m.get("stars_" + i)).intValue());
        return s;
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace("&middot;", "·").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
                .replaceAll("[ \\t]+", " ").replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static String cut(String iso) { return iso == null || iso.length() < 10 ? "-" : iso.substring(0, 10); }

    private static String get(String url, String token) throws Exception {
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(url))
                .header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return res.statusCode() / 100 == 2 ? res.body() : null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) { return (Map<String, Object>) o; }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object o) { return o == null ? new ArrayList<>() : (List<Object>) o; }
}
