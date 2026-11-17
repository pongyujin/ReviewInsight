package egovframework.ri.account.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Resource;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import egovframework.ri.analysis.job.AnalysisJobService;
import egovframework.ri.watch.service.WatchService;

/**
 * 내 계정 (frm_MyAccount)
 *   - 가입일, 사용량 카드 3개 (오늘 요청 · 이번 달 분석 · 비교 목록)
 *   - 비밀번호 변경: 현재 비밀번호를 BCrypt 로 확인한 뒤 새 해시로 바꾼다
 */
@Service("accountService")
public class AccountService {

    @Resource(name = "accountMapper")
    private AccountMapper mapper;

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    /** ds_MyInfo 한 행 */
    public Map<String, Object> myInfo(String userId) {
        Map<String, Object> r = mapper.selectMyAccount(userId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("JOIN_DT", r == null ? "-" : str(r.get("JOIN_DT")));
        return m;
    }

    /** ds_Usage: LABEL, VALUE_TXT, PCT, NOTE 3행 */
    public List<Map<String, Object>> usage(String userId) {
        Map<String, Object> r = mapper.selectMyAccount(userId);
        int today = num(r, "TODAY_CNT"), month = num(r, "MONTH_CNT"), reuse = num(r, "MONTH_REUSE_CNT"), watch = num(r, "WATCH_CNT");
        int limit = AnalysisJobService.DAILY_LIMIT, maxWatch = WatchService.MAX_WATCH;
        List<Map<String, Object>> out = new ArrayList<>();
        out.add(usageRow("오늘 분석 요청", today + " / " + limit + "회", pct(today, limit), "자정에 다시 " + limit + "회로 채워져요"));
        out.add(usageRow("이번 달 분석 요청", month + "회", month > 0 ? 100 : 0,
                reuse > 0 ? "최근 결과 재사용 " + reuse + "회 포함" : "재사용한 결과 없음"));
        out.add(usageRow("비교 목록", watch + " / " + maxWatch + "개", pct(watch, maxWatch), "최대 " + maxWatch + "개까지 담을 수 있어요"));
        return out;
    }

    public void changePw(String userId, String curPw, String newPw) {
        String hash = mapper.selectPwHash(userId);
        if (hash == null || !encoder.matches(curPw, hash)) throw new IllegalStateException("현재 비밀번호가 맞지 않아요.");
        if (!(newPw.length() >= 8 && newPw.length() <= 100 && newPw.matches(".*[A-Za-z].*") && newPw.matches(".*[0-9].*")))
            throw new IllegalStateException("새 비밀번호는 8자 이상, 영문과 숫자를 모두 넣어 주세요.");
        if (encoder.matches(newPw, hash)) throw new IllegalStateException("지금 쓰는 비밀번호와 다르게 정해 주세요.");
        mapper.updatePw(userId, encoder.encode(newPw));
    }

    private static Map<String, Object> usageRow(String label, String value, int pct, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("LABEL", label);
        m.put("VALUE_TXT", value);
        m.put("PCT", pct);
        m.put("NOTE", note);
        return m;
    }

    private static int pct(int a, int b) { return b <= 0 ? 0 : Math.min(100, Math.round(100f * a / b)); }
    private static int num(Map<String, Object> r, String k) {
        Object o = r == null ? null : r.get(k);
        return o instanceof Number ? ((Number) o).intValue() : 0;
    }
    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
