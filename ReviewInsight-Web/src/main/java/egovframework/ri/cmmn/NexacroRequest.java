package egovframework.ri.cmmn;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * 넥사크로가 보낸 요청 읽기 (X-API 없이 직접).
 *
 * transaction("svc", url, "ds_LoginIn=ds_LoginIn", ..., "userId=abc", ...) 을 호출하면
 * 요청 본문에 이런 XML 이 온다.
 *
 *   <Root xmlns="http://www.nexacroplatform.com/platform/dataset">
 *     <Parameters><Parameter id="userId">abc</Parameter></Parameters>
 *     <Dataset id="ds_LoginIn">
 *       <ColumnInfo>...</ColumnInfo>
 *       <Rows><Row type="insert"><Col id="USER_ID">abc</Col>...</Row></Rows>
 *     </Dataset>
 *   </Root>
 *
 * 요청 본문은 한 번만 읽을 수 있어서, 컨트롤러에서 처음에 한 번 parse() 하고 꺼내 쓴다.
 */
public class NexacroRequest {

    private final Map<String, String> params = new LinkedHashMap<>();
    private final Map<String, List<Map<String, String>>> datasets = new LinkedHashMap<>();

    public static NexacroRequest parse(HttpServletRequest request) {
        NexacroRequest r = new NexacroRequest();
        // 주소(쿼리)에 붙어 온 값
        request.getParameterMap().forEach((k, v) -> r.params.put(k, v.length > 0 ? v[0] : ""));
        try (InputStream in = request.getInputStream()) {
            byte[] body = in.readAllBytes();
            if (body.length == 0) return r;
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(true);                                                    // 넥사크로 XML 은 네임스페이스가 있음
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);   // XXE 공격 방지
            Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(body));

            NodeList ps = doc.getElementsByTagNameNS("*", "Parameter");
            for (int i = 0; i < ps.getLength(); i++) {
                Element p = (Element) ps.item(i);
                r.params.put(p.getAttribute("id"), p.getTextContent());
            }
            NodeList dss = doc.getElementsByTagNameNS("*", "Dataset");
            for (int i = 0; i < dss.getLength(); i++) {
                Element ds = (Element) dss.item(i);
                List<Map<String, String>> rows = new ArrayList<>();
                NodeList rowList = ds.getElementsByTagNameNS("*", "Row");
                for (int j = 0; j < rowList.getLength(); j++) {
                    Element row = (Element) rowList.item(j);
                    if ("delete".equals(row.getAttribute("type"))) continue;   // 삭제된 행은 건너뜀
                    Map<String, String> m = new LinkedHashMap<>();
                    for (Node c = row.getFirstChild(); c != null; c = c.getNextSibling()) {
                        if (c instanceof Element && "Col".equals(c.getLocalName()))
                            m.put(((Element) c).getAttribute("id"), c.getTextContent());
                    }
                    rows.add(m);
                }
                r.datasets.put(ds.getAttribute("id"), rows);
            }
        } catch (Exception ignore) {
            // 본문이 없거나 XML 이 아니면 쿼리 값만 쓴다
        }
        return r;
    }

    /** 인자 하나 (없으면 빈 문자열) */
    public String param(String id) {
        String v = params.get(id);
        return v == null ? "" : v;
    }

    /** Dataset 의 첫 행 (없으면 빈 Map) */
    public Map<String, String> firstRow(String datasetId) {
        List<Map<String, String>> rows = datasets.get(datasetId);
        return rows == null || rows.isEmpty() ? new LinkedHashMap<>() : rows.get(0);
    }

    public List<Map<String, String>> rows(String datasetId) {
        List<Map<String, String>> rows = datasets.get(datasetId);
        return rows == null ? new ArrayList<>() : rows;
    }
}
