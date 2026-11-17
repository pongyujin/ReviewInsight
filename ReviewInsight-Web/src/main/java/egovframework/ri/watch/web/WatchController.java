package egovframework.ri.watch.web;

import java.util.List;
import java.util.Map;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.analysis.web.AnalysisJobController;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;
import egovframework.ri.watch.service.WatchService;

/**
 * 비교 목록 (frm_WatchList) · 결과 화면의 "비교 목록에 담기"
 *   /watch/selectWatchList.do              → ds_Watch
 *   /watch/addWatch.do     (ds_WatchIn)    → 담기
 *   /watch/deleteWatch.do  (ds_DelIn)      → 빼기
 *   /watch/compare.do      (ds_CmpIn)      → ds_CmpProduct, ds_CmpRow, ds_CmpInfo
 */
@Controller
public class WatchController {

    private static final List<String> WATCH_COLS = List.of("CHK", "PRODUCT_ID", "PRODUCT_NM", "POS_RATE", "MAIN_ISSUE", "ADD_DT");

    @Resource(name = "watchService")
    private WatchService watchService;

    @Resource(name = "analysisJobController")
    private AnalysisJobController login;

    @RequestMapping("/watch/selectWatchList.do")
    public void select(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            String userId = login.loginUser(request, NexacroRequest.parse(request));
            out.dataset("ds_Watch", WATCH_COLS, List.of(), watchService.selectList(userId));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("비교 목록을 불러오지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/watch/addWatch.do")
    public void add(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = login.loginUser(request, req);
            boolean added = watchService.add(userId, firstValue(req, "ds_WatchIn", "PRODUCT_ID"));
            out.dataset("ds_Result", List.of("MSG"), List.of(),
                    List.of(Map.of("MSG", added ? "비교 목록에 담았어요." : "이미 비교 목록에 있는 상품이에요.")));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("비교 목록에 담지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/watch/deleteWatch.do")
    public void delete(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            String userId = login.loginUser(request, req);
            watchService.delete(userId, firstValue(req, "ds_DelIn", "PRODUCT_ID"));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("비교 목록에서 빼지 못했어요.");
        }
        out.write(response);
    }

    @RequestMapping("/watch/compare.do")
    public void compare(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            NexacroRequest req = NexacroRequest.parse(request);
            login.loginUser(request, req);
            Map<String, List<Map<String, Object>>> r = watchService.compare(
                    firstValue(req, "ds_CmpIn", "PRODUCT_ID_A"), firstValue(req, "ds_CmpIn", "PRODUCT_ID_B"));
            out.dataset("ds_CmpProduct", List.of("PRODUCT_ID", "PRODUCT_NM", "META_TXT", "POS_RATE", "AVG_STAR", "PROS", "CONS"),
                    List.of(), r.get("ds_CmpProduct"));
            out.dataset("ds_CmpRow", List.of("ITEM", "VAL_A", "VAL_B", "WIN", "WIN_TXT"), List.of(), r.get("ds_CmpRow"));
            out.dataset("ds_CmpInfo", List.of("SUMMARY"), List.of(), r.get("ds_CmpInfo"));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("비교하지 못했어요.");
        }
        out.write(response);
    }

    private static String firstValue(NexacroRequest req, String ds, String col) {
        List<Map<String, String>> rows = req.rows(ds);
        String v = rows == null || rows.isEmpty() ? null : rows.get(0).get(col);
        if (v == null || v.isBlank()) throw new IllegalStateException("상품 정보가 없어요.");
        return v.trim();
    }
}
