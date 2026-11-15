package egovframework.ri.analysis.service;

import java.util.List;
import java.util.Map;

/**
 * 분석 결과 조회 서비스.
 * 지금은 ReviewInsight-Core 가 만든 analysis_minix.json 을 읽고,
 * 다음 단계에서 MariaDB 조회로 바꾼다 (이 인터페이스는 그대로 두고 구현만 교체).
 */
public interface AnalysisService {

    /** 분석 결과 화면 한 장 분량 (ds_Screen 1행) */
    Map<String, Object> selectScreen(String productId) throws Exception;

    /** 아쉬운 점·좋은 점 목록 (ds_Item) */
    List<Map<String, Object>> selectItems(String productId) throws Exception;

    /**
     * 항목을 눌렀을 때의 원문 리뷰 (ds_Evid)
     * @param itemKey "CON:묶음이름" / "PRO:묶음이름" / "FAIL"
     */
    List<Map<String, Object>> selectEvidence(String productId, String itemKey) throws Exception;
}
