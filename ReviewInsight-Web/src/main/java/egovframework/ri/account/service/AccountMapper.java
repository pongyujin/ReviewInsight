package egovframework.ri.account.service;

import java.util.Map;

import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

/** 내 계정 SQL (mapper/account/AccountMapper.xml) */
@Repository("accountMapper")
public interface AccountMapper {
    Map<String, Object> selectMyAccount(String userId);
    String selectPwHash(String userId);
    int updatePw(@Param("userId") String userId, @Param("pwHash") String pwHash);
}
