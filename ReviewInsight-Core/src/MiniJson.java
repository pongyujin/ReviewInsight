import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 테스트용 초간단 JSON 변환기 (외부 라이브러리 없이 돌리기 위한 용도)
 *
 *   parse(문자열)  → Map / List / String / Double / Boolean / null 로 바꿔 준다.
 *   stringify(객체) → 다시 JSON 문자열로 바꿔 준다.
 *
 * eGov 프로젝트로 옮기면 이 클래스는 버리고 Jackson(ObjectMapper)을 쓴다.
 */
public class MiniJson {

    private final String s;   // 파싱할 원본 문자열
    private int i = 0;        // 현재 읽는 위치

    private MiniJson(String s) { this.s = s; }

    // ===================== 읽기 (JSON → 자바 객체) =====================

    public static Object parse(String json) {
        MiniJson p = new MiniJson(json);
        Object v = p.value();
        p.skipWs();
        if (p.i != p.s.length()) throw new IllegalArgumentException("JSON 뒤에 쓰레기 값이 있음: 위치 " + p.i);
        return v;
    }

    /** 현재 위치의 값 하나를 읽는다. 첫 글자를 보고 종류를 판단. */
    private Object value() {
        skipWs();
        char c = s.charAt(i);
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == '"') return string();
        if (s.startsWith("true", i))  { i += 4; return Boolean.TRUE; }
        if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
        if (s.startsWith("null", i))  { i += 4; return null; }
        return number();
    }

    private Map<String, Object> object() {
        Map<String, Object> map = new LinkedHashMap<>();   // 순서 유지
        i++;                                              // '{'
        skipWs();
        if (s.charAt(i) == '}') { i++; return map; }
        while (true) {
            skipWs();
            String key = string();
            skipWs(); i++;                                // ':'
            map.put(key, value());
            skipWs();
            if (s.charAt(i++) == '}') return map;         // ',' 이면 계속
        }
    }

    private List<Object> array() {
        List<Object> list = new ArrayList<>();
        i++;                                              // '['
        skipWs();
        if (s.charAt(i) == ']') { i++; return list; }
        while (true) {
            list.add(value());
            skipWs();
            if (s.charAt(i++) == ']') return list;        // ',' 이면 계속
        }
    }

    private String string() {
        StringBuilder sb = new StringBuilder();
        i++;                                              // 여는 따옴표
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') return sb.toString();
            if (c != '\\') { sb.append(c); continue; }
            char n = s.charAt(i++);                       // 이스케이프 처리
            switch (n) {
                case 'n': sb.append('\n'); break;
                case 't': sb.append('\t'); break;
                case 'r': sb.append('\r'); break;
                case 'b': sb.append('\b'); break;
                case 'f': sb.append('\f'); break;
                case 'u': sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                default:  sb.append(n);                   // \" \\ \/
            }
        }
    }

    private Double number() {
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        return Double.parseDouble(s.substring(start, i));
    }

    private void skipWs() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    // ===================== 쓰기 (자바 객체 → JSON) =====================

    public static String stringify(Object o) {
        StringBuilder sb = new StringBuilder();
        write(sb, o);
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static void write(StringBuilder sb, Object o) {
        if (o == null) { sb.append("null"); return; }
        if (o instanceof String) { quote(sb, (String) o); return; }
        if (o instanceof Boolean) { sb.append(o); return; }
        if (o instanceof Number) {
            double d = ((Number) o).doubleValue();
            // 정수면 소수점 없이 (5.0 → 5)
            if (d == Math.rint(d) && !Double.isInfinite(d)) sb.append((long) d); else sb.append(d);
            return;
        }
        if (o instanceof Map) {
            sb.append('{');
            boolean first = true;
            // 키가 숫자인 Map(예: 별점 {5=4704})도 있으니 키는 항상 문자열로 바꿔서 쓴다
            for (Map.Entry<Object, Object> e : ((Map<Object, Object>) o).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                quote(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue());
            }
            sb.append('}');
            return;
        }
        if (o instanceof List) {
            sb.append('[');
            boolean first = true;
            for (Object v : (List<Object>) o) {
                if (!first) sb.append(',');
                first = false;
                write(sb, v);
            }
            sb.append(']');
            return;
        }
        quote(sb, o.toString());
    }

    private static void quote(StringBuilder sb, String str) {
        sb.append('"');
        for (char c : str.toCharArray()) {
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
        sb.append('"');
    }
}
