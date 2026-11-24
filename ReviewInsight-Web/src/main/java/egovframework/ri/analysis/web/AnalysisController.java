package egovframework.ri.analysis.web;

import java.util.List;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.analysis.service.AnalysisService;
import egovframework.ri.analysis.service.impl.AskService;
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

    @Resource(name = "askService")
    private AskService askService;

    @Resource(name = "analysisJobController")
    private AnalysisJobController login;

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

    /**
     * AI에게 물어보기: productId, question → ds_Ask(1행), ds_AskQuote(근거 구절)
     * 로그인한 회원만 (하루 질문 수를 회원별로 센다)
     */
    @RequestMapping("/analysis/ask.do")
    public void ask(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = login.loginUser(request, req);
            AskService.Result r = askService.ask(userId, req.param("productId"), req.param("question"));
            out.dataset("ds_Ask", List.of("QUESTION", "ANSWER", "ENOUGH_YN", "LEFT_TXT", "BASIS_TXT"), List.of(), List.of(r.ask));
            out.dataset("ds_AskQuote", List.of("NO", "KIND", "KIND_TXT", "LABEL", "RATING", "REVIEWED_AT", "QUOTE"),
                    List.of("NO", "RATING"), r.quotes);
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("질문을 처리하지 못했어요.");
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
