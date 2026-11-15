package egovframework.ri.member.service.impl;

import org.springframework.stereotype.Repository;

import egovframework.ri.member.service.MemberVO;

/**
 * USERS 테이블 SQL (실제 SQL 은 resources/egovframework/mapper/member/MemberMapper.xml)
 * MyBatis 가 이 인터페이스와 XML 의 namespace·id 를 짝지어 구현해 준다.
 */
@Repository("memberMapper")   // context-mybatis.xml 이 이 표시가 붙은 인터페이스를 찾아 등록
public interface MemberMapper {
    MemberVO selectMember(String userId);
    int countMember(String userId);
    int insertMember(MemberVO vo);
    int updateLastLogin(String userId);
}
