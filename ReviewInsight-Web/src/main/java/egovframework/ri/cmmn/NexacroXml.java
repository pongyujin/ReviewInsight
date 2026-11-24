package egovframework.ri.cmmn;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletResponse;

/**
 * 넥사크로가 알아듣는 XML 형식으로 응답을 만든다 (X-API 라이브러리 없이 직접 작성).
 *
 *   <Root xmlns="http://www.nexacroplatform.com/platform/dataset">
 *     <Parameters>
 *       <Parameter id="ErrorCode" type="int">0</Parameter>      ← 0 이면 성공, 음수면 실패
 *       <Parameter id="ErrorMsg" type="string">SUCC</Parameter>
 *     </Parameters>
 *     <Dataset id="ds_Screen">
 *       <ColumnInfo><Column id="PRODUCT_NM" type="string" size="4000"/>...</ColumnInfo>
 *       <Rows><Row><Col id="PRODUCT_NM">미닉스...</Col></Row></Rows>
 *     </Dataset>
 *   </Root>
 *
 * 넥사크로 transaction 의 "ds_Screen=ds_Screen" 에서 오른쪽 이름이 여기 Dataset id 와 같아야 한다.
 */
public class NexacroXml {

    private final Map<String, Object> params = new LinkedHashMap<>();
    private final StringBuilder datasets = new StringBuilder();

    public NexacroXml() {
        params.put("ErrorCode", 0);
        params.put("ErrorMsg", "SUCC");
    }

    /** 실패 응답: 넥사크로 콜백의 errorCode < 0 으로 들어간다 */
    public NexacroXml error(String msg) {
        params.put("ErrorCode", -1);
        params.put("ErrorMsg", msg);
        return this;
    }

    /** 성공 응답에 메시지를 싣는다: 넥사크로 콜백의 errorMsg 로 들어간다 (errorCode 는 0) */
    public NexacroXml ok(String msg) {
        params.put("ErrorMsg", msg);
        return this;
    }

    /**
     * Dataset 하나 추가. 컬럼은 첫 행의 키 순서대로 만들고,
     * 값이 정수면 int, 나머지는 string 으로 선언한다.
     */
    public NexacroXml dataset(String id, List<Map<String, Object>> rows) {
        return dataset(id, rows.isEmpty() ? new ArrayList<>() : new ArrayList<>(rows.get(0).keySet()), List.of(), rows);
    }

    /**
     * 결과가 0건이어도 컬럼 정보는 보내야 넥사크로 Grid 바인딩이 안 깨진다.
     * @param cols    컬럼 이름 (순서대로)
     * @param intCols 정수 컬럼 이름
     */
    public NexacroXml dataset(String id, List<String> cols, List<String> intCols, List<Map<String, Object>> rows) {
        datasets.append("<Dataset id=\"").append(esc(id)).append("\"><ColumnInfo>");
        for (String c : cols) {
            boolean isInt = intCols.contains(c) || (!rows.isEmpty() && rows.get(0).get(c) instanceof Integer);
            datasets.append("<Column id=\"").append(esc(c)).append("\" type=\"")
                    .append(isInt ? "int\" size=\"10\"/>" : "string\" size=\"4000\"/>");
        }
        datasets.append("</ColumnInfo><Rows>");
        for (Map<String, Object> r : rows) {
            datasets.append("<Row>");
            for (String c : cols) {
                Object v = r.get(c);
                datasets.append("<Col id=\"").append(esc(c)).append("\">")
                        .append(v == null ? "" : esc(String.valueOf(v))).append("</Col>");
            }
            datasets.append("</Row>");
        }
        datasets.append("</Rows></Dataset>");
        return this;
    }

    /** 응답 보내기 */
    public void write(HttpServletResponse response) throws IOException {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            .append("<Root xmlns=\"http://www.nexacroplatform.com/platform/dataset\"><Parameters>");
        for (Map.Entry<String, Object> e : params.entrySet()) {
            boolean isInt = e.getValue() instanceof Integer;
            sb.append("<Parameter id=\"").append(e.getKey()).append("\" type=\"").append(isInt ? "int" : "string")
              .append("\">").append(esc(String.valueOf(e.getValue()))).append("</Parameter>");
        }
        sb.append("</Parameters>").append(datasets).append("</Root>");

        response.setContentType("text/xml; charset=UTF-8");
        response.getOutputStream().write(sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** XML 특수문자 바꾸기 + XML 에 넣을 수 없는 제어문자 제거 */
    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (char ch : s.toCharArray()) {
            switch (ch) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                default:
                    if (ch >= 0x20 || ch == '\n' || ch == '\r' || ch == '\t') b.append(ch);
            }
        }
        return b.toString();
    }
}
