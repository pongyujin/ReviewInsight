import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/**
 * Review Insight - 2단계: Apify로 쿠팡 리뷰 수집 테스트 (DB 없이 단독 실행)
 *
 * 하는 일
 *   1) Apify의 parsebird/coupang-review-scraper 액터를 Java에서 실행한다.
 *   2) 실행이 끝날 때까지 기다렸다가 수집된 리뷰(JSON 배열)를 바로 받는다.
 *   3) 받은 결과를 reviews.json 파일로 저장하고, 앞부분을 콘솔에 보여 준다.
 *
 * 실행 전 준비
 *   - Apify 콘솔 > Settings > API & Integrations 에서 Personal API token 을 복사해
 *     환경변수 APIFY_TOKEN 에 넣는다. (Gemini 때처럼 Run Configurations > Environment)
 *   - 실행할 때마다 Apify 크레딧이 조금씩 빠지므로, 테스트에선 리뷰 개수를 작게 둔다.
 *
 * 사용하는 Apify API
 *   POST https://api.apify.com/v2/acts/{액터ID}/run-sync-get-dataset-items
 *   - "실행 + 끝날 때까지 대기 + 결과 반환"을 한 번에 해 주는 주소
 *   - 액터ID는 "만든사람~액터이름" 형식 (슬래시 대신 물결표)
 *   - 최대 대기 시간은 약 5분. 리뷰를 많이 모을 땐 비동기 방식으로 바꿔야 한다(나중 단계).
 */
public class ApifyTest {

    private static final String ACTOR_ID = "parsebird~coupang-review-scraper";
    private static final String ENDPOINT =
            "https://api.apify.com/v2/acts/" + ACTOR_ID + "/run-sync-get-dataset-items";

    // 수집할 상품: 지난번 콘솔에서 테스트했던 음식물처리기 상품
    private static final String PRODUCT_URL = "https://www.coupang.com/vp/products/8658187977";

    // 테스트용 수집 개수 (크레딧 절약). 실제 서비스에선 표본 400개 기준으로 늘린다.
    private static final int MAX_REVIEWS = 20;

    public static void main(String[] args) throws Exception {

        // ---------- 1. 토큰 읽기 ----------
        String token = System.getenv("APIFY_TOKEN");
        if (token == null || token.isBlank()) {
            System.out.println("환경변수 APIFY_TOKEN 이 비어 있습니다. 토큰을 먼저 설정하세요.");
            return;
        }

        // ---------- 2. 액터 입력값 ----------
        // 콘솔 Input 탭의 JSON과 같은 모양. 항목 이름이 하나라도 다르면 액터가 무시한다.
        String input = "{"
            + "\"productUrls\":[\"" + PRODUCT_URL + "\"],"
            + "\"maxReviewsPerProduct\":" + MAX_REVIEWS + ","
            + "\"sort\":\"newest\","                    // 최신순
            + "\"starRatings\":[],"                     // 빈 배열 = 모든 별점
            + "\"keyword\":\"\","
            + "\"photosVideosOnly\":false,"
            + "\"sameOptionOnly\":false,"
            + "\"proxy\":{\"useApifyProxy\":true,\"apifyProxyGroups\":[\"UNBLOCKER\"]}"  // 쿠팡 차단 우회용
            + "}";

        // ---------- 3. HTTP 호출 ----------
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(ENDPOINT))
                .timeout(Duration.ofMinutes(5))         // 액터가 도는 동안 기다려야 해서 길게
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("Authorization", "Bearer " + token)   // 토큰은 헤더로만 보낸다
                .POST(HttpRequest.BodyPublishers.ofString(input))
                .build();

        System.out.println("Apify 액터 실행 중... 1~2분 걸릴 수 있어요.");
        long start = System.currentTimeMillis();
        HttpResponse<String> response = client.send(
                request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        long sec = (System.currentTimeMillis() - start) / 1000;

        // ---------- 4. 결과 확인 ----------
        // 성공하면 201 (실행이 새로 만들어졌다는 뜻)
        if (response.statusCode() != 200 && response.statusCode() != 201) {
            // 401: 토큰 문제, 402: 크레딧 부족, 408: 5분 넘게 걸림
            System.out.println("실패 HTTP " + response.statusCode());
            System.out.println(response.body());
            return;
        }

        String body = response.body();

        // 결과를 프로젝트 폴더에 파일로 저장 (Eclipse에서 프로젝트 Refresh 하면 보임)
        // 원본에는 작성자 정보가 섞여 있을 수 있으니 이 파일은 제출하지 않는다.
        Path out = Path.of("reviews.json");
        Files.writeString(out, body, StandardCharsets.UTF_8);

        // 대략적인 개수 확인: 리뷰마다 "reviewId" 항목이 하나씩 있다
        int count = body.split("\"reviewId\"", -1).length - 1;

        System.out.println("완료 (" + sec + "초)");
        System.out.println("받은 리뷰 수(대략): " + count);
        System.out.println("저장 위치: " + out.toAbsolutePath());
        System.out.println("\n----- 앞부분 미리보기 -----");
        System.out.println(body.substring(0, Math.min(1500, body.length())));
    }
}
