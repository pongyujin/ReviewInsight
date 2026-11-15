package egovframework.ri.analysis.web;

import java.util.List;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.analysis.service.AnalysisService;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;

/**
 * 넥사크로 분석 결과 화면(frm_AnalysisResult)의 요청을 받는다.
 *
 *   /analysis/selectScreen.do   → ds_Screen(1행) + ds_Item(아쉬운 점·좋은 점)
 *   /analysis/selectEvidence.do → ds_Evid (누른 항목의 원문 리뷰)
 *
 * 응답은 넥사크로 XML 형식. 오류가 나면 ErrorCode=-1 과 메시지를 돌려줘서
 * 화면의 fn_callback 에서 alert 로 보이게 한다.
 */
@Controller
public class AnalysisController {

    @Resource(name = "analysisService")
    private AnalysisService analysisService;

    @RequestMapping("/analysis/selectScreen.do")
    public void selectScreen(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            String productId = NexacroRequest.parse(request).param("productId");
            out.dataset("ds_Screen", List.of(analysisService.selectScreen(productId)));
            out.dataset("ds_Item", analysisService.selectItems(productId));
        } catch (Exception e) {
            out.error("분석 결과를 불러오지 못했어요: " + e.getMessage());
        }
        out.write(response);
    }

    @RequestMapping("/analysis/selectEvidence.do")
    public void selectEvidence(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            out.dataset("ds_Evid",
                    List.of("ITEM_KEY", "RATING", "REVIEWED_AT", "CONTENT", "QUOTE", "DECO"), List.of("RATING"),
                    analysisService.selectEvidence(req.param("productId"), req.param("itemKey")));
        } catch (Exception e) {
            out.error("원문 리뷰를 불러오지 못했어요: " + e.getMessage());
        }
        out.write(response);
    }
}
