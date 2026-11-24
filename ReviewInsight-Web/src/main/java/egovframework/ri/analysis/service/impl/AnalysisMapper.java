package egovframework.ri.analysis.service.impl;

import java.util.List;
import java.util.Map;

import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/**
 * 분석 결과 SQL (실제 SQL 은 resources/egovframework/mapper/analysis/AnalysisMapper.xml)
 * 결과는 Map 으로 받는다. 키 이름 = SQL 의 AS 이름 = 넥사크로 Dataset 컬럼 이름.
 */
@Repository("analysisMapper")
public interface AnalysisMapper {

    /** 상품의 가장 최근 완료된 분석 번호 (productId 가 비면 전체 중 최근). 없으면 null */
    Long selectLatestAnalysisSeq(@Param("productId") String productId);

    /** 결과 화면 한 장 (ds_Screen 1행) */
    Map<String, Object> selectScreen(long analysisSeq);

    /** 아쉬운 점·좋은 점 (ds_Item) */
    List<Map<String, Object>> selectItems(long analysisSeq);

    /** 항목 하나의 근거 리뷰 (ds_Evid). kind = CON / PRO / FAIL, FAIL 이면 label 무시 */
    List<Map<String, Object>> selectEvidence(@Param("analysisSeq") long analysisSeq,
                                             @Param("kind") String kind,
                                             @Param("label") String label);

    // ------------------------------------------------ AI에게 물어보기
    /** 이 분석의 근거 구절 전부 (아쉬운 점·좋은 점·고장). AI 에게 번호를 붙여 넘긴다 */
    List<Map<String, Object>> selectAskEvidence(long analysisSeq);

    /** 오늘 이 회원이 한 질문 수 */
    int countTodayAsks(String userId);

    int insertAsk(Map<String, Object> row);
}
