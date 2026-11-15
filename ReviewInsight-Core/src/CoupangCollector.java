import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.options.WaitUntilState;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Review Insight - 쿠팡 리뷰 수집기 (크롬을 띄워서 가져오기)
 *
 * 왜 이렇게 하나?
 *   - Java가 쿠팡 리뷰 주소를 직접 부르면 403(차단)이 온다. (curl로 확인함)
 *   - 하지만 진짜 크롬으로 상품 페이지를 연 다음, 그 페이지 안에서 리뷰를 부르면
 *     쿠팡 화면이 쓰는 것과 같은 요청이라 차단되지 않는다. (510개 2.2초 확인)
 *   - 그래서 Java가 Playwright로 크롬을 열고 → 페이지 안에서 리뷰 주소를 부르고 → 결과만 받아온다.
 *
 * 무엇을 가져오나
 *   - 최신순 리뷰 NEWEST_PAGES 쪽 (한 쪽에 30개, 쿠팡이 허용하는 최대)
 *   - 1점·2점·3점 리뷰 각 LOW_PAGES 쪽 (큰 단점을 놓치지 않으려고 따로 모음)
 *   - 상품 전체 별점 분포 (요약 줄)
 *   작성자 이름·이메일 같은 개인 정보는 브라우저 안에서 미리 버리고 필요한 항목만 넘겨받는다.
 *
 * 결과 형식은 PipelineTest가 읽는 형식과 같다: [상품 요약, 리뷰, 리뷰, ...]
 *
 * 준비: Maven 의존성 com.microsoft.playwright:playwright (pom.xml 참고)
 *       설치된 크롬을 그대로 쓴다 (channel = "chrome").
 */
public class CoupangCollector {

    private static final int NEWEST_PAGES = 10;   // 최신순 10쪽 = 최대 300개
    private static final int LOW_PAGES = 1;       // 1·2·3점 각 1쪽 = 최대 90개

    // 쿠팡이 자동화 브라우저를 막을 수 있어서 창을 띄운다 (몇 초 떴다 닫힘). 막히지 않으면 true로 바꿔도 됨.
    private static final boolean HEADLESS = false;

    /** 단독 테스트용: 상품 URL로 수집해서 reviews_browser.json 저장 */
    public static void main(String[] args) throws Exception {
        String url = args.length > 0 ? args[0] : "https://www.coupang.com/vp/products/8658187977";
        long start = System.currentTimeMillis();
        String json = collect(url);
        long sec = (System.currentTimeMillis() - start) / 1000;

        Files.writeString(Path.of("reviews_browser.json"), json, StandardCharsets.UTF_8);
        int count = json.split("\"reviewId\"", -1).length - 1;
        System.out.println("수집 완료: 리뷰 " + count + "개, " + sec + "초 → reviews_browser.json");
    }

    /**
     * 상품 URL → 리뷰 JSON 문자열
     *   [ {상품 요약}, {리뷰}, {리뷰}, ... ]
     */
    public static String collect(String productUrl) {
        String productId = extractProductId(productUrl);

        try (Playwright pw = Playwright.create()) {
            Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions()
                    .setChannel("chrome")          // 맥에 설치된 크롬 사용 (따로 브라우저 다운로드 안 함)
                    .setHeadless(HEADLESS));
            Page page = browser.newPage();

            // 1. 상품 페이지 열기 (페이지 안에서 요청해야 쿠팡이 정상 요청으로 받아줌)
            page.navigate("https://www.coupang.com/vp/products/" + productId,
                    new Page.NavigateOptions()
                            .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                            .setTimeout(30_000));

            // 2. 페이지 안에서 리뷰 주소를 불러서 결과를 문자열(JSON)로 돌려받기
            Object result = page.evaluate(FETCH_SCRIPT,
                    Map.of("productId", productId, "newestPages", NEWEST_PAGES, "lowPages", LOW_PAGES));

            browser.close();
            return (String) result;
        }
    }

    /** URL에서 상품 번호만 꺼낸다. 예) .../vp/products/8658187977?itemId=... → 8658187977 */
    static String extractProductId(String url) {
        Matcher m = Pattern.compile("products/(\\d+)").matcher(url);
        if (m.find()) return m.group(1);
        if (url.matches("\\d+")) return url;          // 번호만 넣은 경우
        throw new IllegalArgumentException("쿠팡 상품 URL이 아닙니다: " + url);
    }

    /**
     * 브라우저(쿠팡 페이지) 안에서 실행되는 자바스크립트.
     *   - 쿠팡 화면이 리뷰를 불러올 때 쓰는 주소(/next-api/review)를 그대로 쓴다.
     *   - 한 번에 5쪽씩만 동시에 불러서 쿠팡 서버에 부담을 덜 준다.
     *   - 필요한 항목만 골라(pick) 개인 정보는 여기서 버린다.
     */
    private static final String FETCH_SCRIPT = """
        async ({ productId, newestPages, lowPages }) => {
          const base = `/next-api/review?productId=${productId}&size=30&sortBy=DATE_DESC&market=`;

          const get = async (page, ratings, withSummary) => {
            const res = await fetch(`${base}&page=${page}&ratings=${ratings}&ratingSummary=${withSummary}`,
                                    { credentials: 'include' });
            if (!res.ok) throw new Error('HTTP ' + res.status);
            return (await res.json()).rData;
          };

          // 분석에 필요한 항목만 남긴다 (작성자 이름·이메일 등은 버림)
          const pick = x => ({
            reviewId: String(x.reviewId), productId: String(x.productId), itemName: x.itemName,
            rating: x.rating, title: x.title, content: x.content, reviewAt: x.reviewAt,
            isAdventurerReview: x.isAdventurerReview, vine: x.vine, incentive: x.incentive
          });

          // 첫 쪽: 별점 분포(요약)도 같이 받는다
          const first = await get(1, '', true);
          let all = (first.paging.contents || []).map(pick);

          // 나머지 요청 목록: 최신순 2~N쪽 + 1·2·3점 각 lowPages쪽
          const jobs = [];
          for (let p = 2; p <= Math.min(newestPages, first.paging.totalPage); p++) jobs.push(['', p]);
          for (const star of ['1', '2', '3'])
            for (let p = 1; p <= lowPages; p++) jobs.push([star, p]);

          // 5개씩 묶어서 동시에 요청
          for (let i = 0; i < jobs.length; i += 5) {
            const chunk = jobs.slice(i, i + 5);
            const pages = await Promise.all(chunk.map(([star, p]) =>
              get(p, star, false).then(d => d.paging.contents || []).catch(() => [])));
            pages.forEach(list => { all = all.concat(list.map(pick)); });
          }

          // PipelineTest가 읽는 형식: 첫 항목 = 상품 요약 (reviewId 없음)
          const summary = {
            productId: String(productId),
            reviewTotalCount: first.reviewTotalCount,
            ratingSummary: first.ratingSummaryTotal
          };
          return JSON.stringify([summary, ...all]);
        }
        """;
}
