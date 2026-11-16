package egovframework.ri.dashboard.service.impl;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Repository;

/** 대시보드 조회 SQL (mapper/dashboard/DashboardMapper.xml) */
@Repository("dashboardMapper")
public interface DashboardMapper {
    Map<String, Object> selectCounts(String userId);
    List<Map<String, Object>> selectRecentProducts();
    List<Map<String, Object>> selectMyActivity(String userId);
    List<Map<String, Object>> selectMyWatch(String userId);
}
