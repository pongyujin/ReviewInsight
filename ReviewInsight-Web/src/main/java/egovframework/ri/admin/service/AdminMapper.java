package egovframework.ri.admin.service;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/** 관리자 · 회원 관리 SQL (mapper/admin/AdminMapper.xml) */
@Repository("adminMapper")
public interface AdminMapper {
    String selectRole(String userId);
    Map<String, Object> selectMemberStat();
    List<Map<String, Object>> selectMembers(@Param("keyword") String keyword);
    int updateRole(@Param("userId") String userId, @Param("roleCd") String roleCd);
    int updateUseYn(@Param("userId") String userId, @Param("useYn") String useYn);
    int updateLimitReset(String userId);

    // 수집 현황
    Map<String, Object> selectCollectStat();
    Map<String, Object> selectTodayUse();
    List<Map<String, Object>> selectJobs(@Param("filter") String filter);
    Map<String, Object> selectJobForRetry(long analysisSeq);
}
