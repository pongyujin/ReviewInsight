import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Review Insight - 1단계: Gemini 리뷰 분류 테스트 (DB 없이 단독 실행)
 *
 * 하는 일
 *   1) 테스트 CSV에 있던 실제 쿠팡 리뷰 3개를 한 번의 요청으로 Gemini에 보낸다.
 *   2) responseSchema로 "이 모양의 JSON만 돌려줘"라고 고정해 둔다.
 *   3) 돌아온 분류 결과(JSON)를 콘솔에 출력한다.
 *
 * 실행 전 준비
 *   - Google AI Studio에서 발급한 API 키를 환경변수 GEMINI_API_KEY 에 넣는다.
 *     (키를 코드에 직접 쓰지 않는다. 제출 파일에 키가 섞여 들어가는 걸 막기 위해서다.)
 *   - Java 11 이상 (java.net.http.HttpClient 사용, 외부 라이브러리 없음)
 *
 * 나중에 eGov 프로젝트로 옮길 때는 JSON 처리를 Jackson으로 바꾸고,
 * 이 클래스의 내용은 Service 계층(예: GeminiService)으로 들어간다.
 */
public class GeminiTest {

    // 사용할 모델. AI Studio의 모델 목록에서 무료로 쓸 수 있는 Flash-Lite 계열 이름으로 바꿔도 된다.
    private static final String MODEL = "gemini-3.5-flash-lite";

    // generateContent REST 주소. {model} 자리에 모델 이름이 들어간다.
    private static final String ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/" + MODEL + ":generateContent";

    // 불만 유형 고정 목록. AI가 이 중에서만 고르게 해야 SQL GROUP BY로 비율을 셀 수 있다.
    // "없음"은 불만이 없는 리뷰용.
    private static final String[] COMPLAINT_TYPES =
            {"소음", "크기", "냄새", "가격", "내구성", "배송", "사용법", "기타", "없음"};

    public static void main(String[] args) throws Exception {

        // ---------- 1. API 키 읽기 ----------
        String apiKey = System.getenv("GEMINI_API_KEY");
        if (apiKey == null || apiKey.isBlank()) {
            System.out.println("환경변수 GEMINI_API_KEY 가 비어 있습니다. 키를 먼저 설정하세요.");
            return;
        }

        // ---------- 2. 테스트용 리뷰 (CSV의 실제 텍스트 리뷰 3개) ----------
        // [리뷰ID, 별점, 본문]
        String[][] reviews = {
            {"1053344851", "5", "저렴하게 잘 구매했습니다. 사용하기 편하고 냄새도 안나서 너무 좋아요~전기세도 걱정 안해도  되서 너무 좋아요 감사합니다."},
            {"1052732288", "5", "여름마다 음식물쓰레기를 냉동실에 넣어두고 버텼는데, 아기 태어나고 오신 산후도우미님이 위생에 정말 안 좋다고 하셔서 큰맘 먹고 구매했어요.\n\n생각보다 크기는 좀 있는 편인데, 프로 버전이라 통이 넉넉해서 며칠 모아서 돌려도 여유가 있어요.\n\n처리는 확실해요. 바싹 말려줘서 벌레 꼬일 일이 없고, 소리가 꽤 날 줄 알았는데 돌아가는 소리도 거의 안 나요. 통에 손잡이가 있어서 비울 때도 편하고요.\n\n완전 만족하면서 쓰고 있습니다."},
            {"1052173702", "5", "식기세척 후 음식물 찌꺼기를 넣으면 소음 없이 깔끔하게 갈려 나가서 설거지가 한결 편해졌어요. 크기도 싱크대에 딱 맞아서 설치에 무리가 없었습니다."}
        };

        // ---------- 3. 프롬프트 만들기 ----------
        // 리뷰를 번호와 함께 한 덩어리 텍스트로 묶는다. (실제 서비스에선 50개씩 묶어서 보냄)
        StringBuilder prompt = new StringBuilder();
        prompt.append("너는 쇼핑몰 상품 리뷰 분석기다. 아래 리뷰 각각을 분석해라.\n")
              .append("- sentiment: 긍정/부정/중립 중 하나\n")
              .append("- pros: 리뷰에서 언급한 장점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- cons: 리뷰에서 언급한 단점 (짧은 명사구, 없으면 빈 배열)\n")
              .append("- complaint_type: 가장 주된 불만 유형 하나. 불만이 없으면 '없음'\n")
              .append("- evidence: 판단 근거가 된 문장을 리뷰 원문에서 그대로 한 문장 발췌\n")
              .append("리뷰에 없는 내용은 지어내지 마라.\n\n");
        for (String[] r : reviews) {
            prompt.append("[review_id=").append(r[0]).append(", 별점=").append(r[1]).append("]\n")
                  .append(r[2]).append("\n\n");
        }

        // ---------- 4. 요청 본문(JSON) 만들기 ----------
        // responseMimeType + responseSchema 로 출력 형식을 고정한다.
        // 결과는 "리뷰 객체들의 배열" 모양이 된다.
        String body = "{"
            + "\"contents\":[{\"parts\":[{\"text\":" + jsonString(prompt.toString()) + "}]}],"
            + "\"generationConfig\":{"
            +   "\"responseMimeType\":\"application/json\","
            +   "\"responseSchema\":{"
            +     "\"type\":\"ARRAY\","
            +     "\"items\":{"
            +       "\"type\":\"OBJECT\","
            +       "\"properties\":{"
            +         "\"review_id\":{\"type\":\"STRING\"},"
            +         "\"sentiment\":{\"type\":\"STRING\",\"enum\":[\"긍정\",\"부정\",\"중립\"]},"
            +         "\"pros\":{\"type\":\"ARRAY\",\"items\":{\"type\":\"STRING\"}},"
            +         "\"cons\":{\"type\":\"ARRAY\",\"items\":{\"type\":\"STRING\"}},"
            +         "\"complaint_type\":{\"type\":\"STRING\",\"enum\":" + jsonArray(COMPLAINT_TYPES) + "},"
            +         "\"evidence\":{\"type\":\"STRING\"}"
            +       "},"
            +       "\"required\":[\"review_id\",\"sentiment\",\"pros\",\"cons\",\"complaint_type\",\"evidence\"]"
            +     "}"
            +   "}"
            + "}"
            + "}";

        // ---------- 5. HTTP 호출 ----------
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(ENDPOINT))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("x-goog-api-key", apiKey)          // 키는 헤더로만 보낸다 (URL에 안 붙임)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        System.out.println("Gemini 호출 중... (모델: " + MODEL + ")");
        long start = System.currentTimeMillis();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        long ms = System.currentTimeMillis() - start;

        // ---------- 6. 결과 확인 ----------
        if (response.statusCode() != 200) {
            // 400: 요청 형식/모델 이름 문제, 403: 키 문제, 429: 무료 한도 초과
            System.out.println("실패 HTTP " + response.statusCode());
            System.out.println(response.body());
            return;
        }

        // 응답 구조: candidates[0].content.parts[0].text 안에 우리가 원한 JSON이 "문자열"로 들어 있다.
        String resultJson = extractFirstText(response.body());
        System.out.println("완료 (" + ms + "ms)\n");
        System.out.println(resultJson);
    }

    // ===================== 아래는 테스트용 보조 함수 =====================
    // 외부 라이브러리 없이 돌리려고 만든 최소한의 JSON 처리. eGov로 옮기면 Jackson으로 대체한다.

    /** 자바 문자열을 JSON 문자열 리터럴("...")로 바꾼다. 따옴표·줄바꿈 등을 이스케이프. */
    static String jsonString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n");  break;
                case '\r': sb.append("\\r");  break;
                case '\t': sb.append("\\t");  break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.append("\"").toString();
    }

    /** 문자열 배열을 JSON 배열(["a","b"])로 바꾼다. */
    static String jsonArray(String[] arr) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(jsonString(arr[i]));
        }
        return sb.append("]").toString();
    }

    /**
     * 응답 JSON에서 처음 나오는 "text" 값을 꺼내 이스케이프를 풀어서 돌려준다.
     * (응답 구조가 단순한 이번 테스트에서만 쓰는 방식)
     */
    static String extractFirstText(String json) {
        int key = json.indexOf("\"text\"");
        if (key < 0) return json;                        // 못 찾으면 원본 그대로
        int i = json.indexOf('"', json.indexOf(':', key) + 1) + 1;  // 값의 시작 따옴표 다음
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') break;                         // 값의 끝
            if (c != '\\') { sb.append(c); continue; }
            char n = json.charAt(i++);                   // 이스케이프 문자 처리
            switch (n) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'u': sb.append((char) Integer.parseInt(json.substring(i, i + 4), 16)); i += 4; break;
                default:  sb.append(n);                  // \" \\ \/ 등
            }
        }
        return sb.toString();
    }
}
