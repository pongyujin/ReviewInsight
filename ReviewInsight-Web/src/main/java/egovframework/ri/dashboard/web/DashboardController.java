package egovframework.ri.dashboard.web;

import java.util.List;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import egovframework.ri.analysis.web.AnalysisJobController;
import egovframework.ri.cmmn.NexacroRequest;
import egovframework.ri.cmmn.NexacroXml;
import egovframework.ri.dashboard.service.DashboardService;
import egovframework.ri.dashboard.service.impl.DashboardServiceImpl;

/**
 * 대시보드 (frm_Dashboard)
 *   /dashboard/selectDashboard.do → ds_Stat, ds_Recent, ds_Activity, ds_Watch
 */
@Controller
public class DashboardController {

    @Resource(name = "dashboardService")
    private DashboardService dashboardService;

    @Resource(name = "analysisJobController")
    private AnalysisJobController login;      // 로그인 회원 확인 방법을 같이 쓴다

    @RequestMapping("/dashboard/selectDashboard.do")
    public void select(HttpServletRequest request, HttpServletResponse response) throws Exception {
        NexacroXml out = new NexacroXml();
        try {
            String userId = login.loginUser(request, NexacroRequest.parse(request));
            out.dataset("ds_Stat", List.of("LABEL", "VALUE", "NOTE"), List.of(), dashboardService.selectStats(userId));
            out.dataset("ds_Recent", DashboardServiceImpl.RECENT_COLS, DashboardServiceImpl.RECENT_INT_COLS,
                    dashboardService.selectRecent());
            out.dataset("ds_Activity", List.of("MSG", "TIME_TXT", "PRODUCT_ID", "STATUS_CD"), List.of(), dashboardService.selectActivity(userId));
            out.dataset("ds_Watch", List.of("CHK", "PRODUCT_ID", "PRODUCT_NM", "POS_RATE", "MAIN_ISSUE", "ADD_DT"), List.of(), dashboardService.selectWatch(userId));
        } catch (IllegalStateException e) {
            out.error(e.getMessage());
        } catch (Exception e) {
            e.printStackTrace();
            out.error("대시보드를 불러오지 못했어요.");
        }
        out.write(response);
    }
}
