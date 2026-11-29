package egovframework.ri.analysis.engine;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gemini 호출 (PipelineTest.callGemini 와 같은 방식).
 * 프롬프트 + 응답 스키마 → 파싱된 JSON. 429·500·503·시간 초과는 쉬었다가 다시 시도.
 * API 키는 환경변수 GEMINI_API_KEY 에서만 읽는다 (코드·DB·화면에 두지 않음).
 */
public class GeminiClient {

    public static final String MODEL = "gemini-3.5-flash-lite";
    private final int MAX_TRY;

    private final String key;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    private final Runnable onCall;     // 호출 1번 끝날 때마다 (진행률 표시용)

    public GeminiClient(Runnable onCall) { this(onCall, 10); }

    /** maxTry: 화면이 답을 기다리는 호출(AI에게 물어보기)은 적게 잡아 오래 매달리지 않게 */
    public GeminiClient(Runnable onCall, int maxTry) {
        this.key = egovframework.ri.cmmn.ApiKeys.get("GEMINI_API_KEY");
        if (key == null || key.isBlank())
            throw new IllegalStateException("서버 환경변수 GEMINI_API_KEY 가 없어요.");
        this.onCall = onCall;
        this.MAX_TRY = Math.max(1, maxTry);
    }

    public Object call(String prompt, Map<String, Object> schema) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contents", List.of(Map.of("parts", List.of(Map.of("text", prompt)))));
        body.put("generationConfig", Map.of("responseMimeType", "application/json", "responseSchema", schema));

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://generativelanguage.googleapis.com/v1beta/models/" + MODEL + ":generateContent"))
                .timeout(Duration.ofSeconds(180))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body)))
                .build();

        for (int attempt = 1; attempt <= MAX_TRY; attempt++) {
            HttpResponse<String> res;
            try {
                res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (java.net.http.HttpTimeoutException e) {
                if (attempt == MAX_TRY) throw e;
                Thread.sleep(15_000);
                continue;
            }
            if (res.statusCode() == 200) {
                Map<String, Object> cand = Json.map(Json.list(Json.map(Json.parse(res.body())).get("candidates")).get(0));
                for (Object p : Json.list(Json.map(cand.get("content")).get("parts"))) {
                    Map<String, Object> part = Json.map(p);
                    if (part.get("text") != null && !Boolean.TRUE.equals(part.get("thought"))) {
                        if (onCall != null) onCall.run();
                        return Json.parse((String) part.get("text"));
                    }
                }
                throw new IllegalStateException("Gemini 응답에 text가 없어요.");
            }
            int code = res.statusCode();
            if ((code == 429 || code == 500 || code == 503) && attempt < MAX_TRY) {
                Thread.sleep(Math.min(15 * attempt, 90) * 1000L);
                continue;
            }
            // 응답 본문에 키가 들어가는 일은 없지만, 길이만 잘라서 남긴다
            String b = res.body();
            throw new IllegalStateException("Gemini 실패 HTTP " + code + ": " + (b.length() > 300 ? b.substring(0, 300) : b));
        }
        throw new IllegalStateException("Gemini 재시도 횟수 초과");
    }
}
