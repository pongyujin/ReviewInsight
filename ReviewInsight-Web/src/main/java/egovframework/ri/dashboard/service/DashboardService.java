package egovframework.ri.dashboard.service;

import java.util.List;
import java.util.Map;

/** 대시보드 조회 */
public interface DashboardService {
    List<Map<String, Object>> selectStats(String userId);
    List<Map<String, Object>> selectRecent();
    List<Map<String, Object>> selectActivity(String userId);
    List<Map<String, Object>> selectWatch(String userId);
}
