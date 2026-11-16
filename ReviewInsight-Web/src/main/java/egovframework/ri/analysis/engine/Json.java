package egovframework.ri.analysis.engine;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * JSON ↔ Map/List 변환 (Core 프로젝트의 MiniJson 대신 서버에 이미 있는 Jackson 사용).
 * 숫자: 정수는 Integer(큰 수는 Long), 소수는 Double 로 들어온다.
 */
public final class Json {
    private static final ObjectMapper OM = new ObjectMapper();
    private Json() {}

    public static Object parse(String s) {
        try { return OM.readValue(s, Object.class); }
        catch (Exception e) { throw new IllegalStateException("JSON 해석 실패: " + e.getMessage(), e); }
    }

    public static String stringify(Object o) {
        try { return OM.writeValueAsString(o); }
        catch (Exception e) { throw new IllegalStateException("JSON 변환 실패: " + e.getMessage(), e); }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object o) { return (Map<String, Object>) o; }

    @SuppressWarnings("unchecked")
    public static List<Object> list(Object o) { return (List<Object>) o; }

    /** 정수 (Integer·Long·Double 모두) */
    public static int num(Object o) { return o instanceof Number ? ((Number) o).intValue() : 0; }
}
