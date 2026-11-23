package egovframework.ri.analysis.job;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/** 새 상품 분석 요청·진행 상태·결과 저장 SQL (mapper/analysis/AnalysisJobMapper.xml) */
@Repository("analysisJobMapper")
public interface AnalysisJobMapper {

    // ---------- 상품 ----------
    Map<String, Object> selectProduct(String mallProductId);
    int insertProduct(Map<String, Object> p);            // p.productSeq 에 새 번호가 들어감
    int updateProduct(Map<String, Object> p);

    // ---------- 요청·진행 ----------
    int countTodayRequests(String userId);
    Long selectRecentDone(@Param("productSeq") long productSeq, @Param("days") int days, @Param("sampleSize") int sampleSize);
    int insertHistory(Map<String, Object> h);            // h.analysisSeq 에 새 번호
    int updateHistory(Map<String, Object> h);            // 값이 있는 칸만 바꿈
    int failUnfinished();                                // 서버가 다시 켜졌을 때 멈춘 요청 정리
    Map<String, Object> selectHistory(@Param("analysisSeq") long analysisSeq, @Param("userId") String userId);
    Map<String, Object> selectLatestHistory(String userId);
    List<Map<String, Object>> selectMyHistory(String userId);
    int countUser(String userId);

    // ---------- 결과 저장 ----------
    int upsertReviews(@Param("productSeq") long productSeq, @Param("list") List<Map<String, Object>> list);
    List<Map<String, Object>> selectReviewSeqs(long productSeq);
    int insertResult(Map<String, Object> r);
    int insertItem(Map<String, Object> i);               // i.itemSeq 에 새 번호
    int insertEvidence(@Param("itemSeq") long itemSeq, @Param("list") List<Map<String, Object>> list);
}
