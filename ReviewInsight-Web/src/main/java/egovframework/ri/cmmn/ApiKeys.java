package egovframework.ri.cmmn;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 외부 API 키 읽기.
 *  1) Tomcat 환경 변수 (개발 PC: 이클립스 Tomcat 실행 설정 → Environment)
 *  2) 없으면 classpath 의 egovframework/api-keys.properties (제출본: 파일만 넣으면 바로 실행)
 * api-keys.properties 는 git 에 올리지 않는다 (.gitignore). 예시는 api-keys.properties.example.
 */
public final class ApiKeys {

    private static final Properties FILE = new Properties();
    static {
        try (InputStream in = ApiKeys.class.getClassLoader().getResourceAsStream("egovframework/api-keys.properties")) {
            if (in != null) FILE.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (Exception ignore) {
            // 파일이 없거나 못 읽으면 환경 변수만 쓴다
        }
    }

    private ApiKeys() {}

    /** 키 값. 없으면 null */
    public static String get(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) v = FILE.getProperty(name);
        return v == null || v.isBlank() ? null : v.trim();
    }
}
