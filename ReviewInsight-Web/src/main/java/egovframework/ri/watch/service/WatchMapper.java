package egovframework.ri.watch.service;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/** 비교 목록 SQL (mapper/watch/WatchMapper.xml) */
@Repository("watchMapper")
public interface WatchMapper {
    List<Map<String, Object>> selectWatchList(String userId);
    Long selectProductSeq(String mallProductId);
    int countWatch(String userId);
    int insertWatch(@Param("userId") String userId, @Param("productSeq") Long productSeq);
    int deleteWatch(@Param("userId") String userId, @Param("mallProductId") String mallProductId);
    Map<String, Object> selectCompareBase(String mallProductId);
    List<Map<String, Object>> selectItems(Long analysisSeq);
}
