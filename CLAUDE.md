# Review Insight — Claude Code 작업 안내

웹프로젝트실습 1인 프로젝트 (정유진 22500588). **발표·완료 보고서 마감 2026-11-30.**
답변은 한국어로, 짧고 표·코드 블록 위주로. "ㅎㅎ", "ㅋㅋ", "~" 같은 표현은 쓰지 않는다.
사용자는 한 단계씩 확인하며 진행하는 걸 좋아한다. 한 번에 하나씩 시키고 결과를 확인한 뒤 다음으로 간다.

## 1. 무엇을 만드는가

네이버 쇼핑 상품 URL → 실제 구매 리뷰 수집(Apify) → Gemini 분석 → 한 화면에서 "살까 말까" 판단.

- 핵심 기능: AI가 찾은 장점·단점을 누르면 근거가 된 실제 리뷰 구절을 보여 준다.
- 숫자는 %가 아니라 "말한 리뷰 수 / 유효 리뷰 수" (예: `67 / 78개`).
- 결과물: 프로젝트 파일 제출 + 직접 시연 발표. 서버 배포는 하지 않는다.

## 2. 기술 스택

| 구분 | 내용 |
|---|---|
| 화면 | Nexacro N (프로젝트 `ReviewInsight`, 폼은 `Base::`) |
| 서버 | eGovFrame / Spring 5.3, Tomcat 9, Java 17, Maven |
| DB | MariaDB + MyBatis (DB 이름 `review_insight`) |
| AI | Gemini API, 모델 `gemini-3.5-flash-lite` |
| 리뷰 수집 | Apify 액터 `zen-studio~naver-product-detail-scraper` (1회 상한 `maxTotalChargeUsd=0.6`) |
| 코드 관리 | GitHub 비공개 저장소 `pongyujin/reviewinsight`, GitHub Desktop |

## 3. 저장소 구조

```
ReviewInsight/          넥사크로 프로젝트 (Base/*.xfdl, Application_Desktop.xadl)
ReviewInsight-Web/      서버 (src/main/java/egovframework/ri/...)
ReviewInsight-Core/     초기 실험용. 지금은 Web으로 옮겨짐
db/                     schema.sql, migrate_02/03.sql, seed.sql, gen_seed.py
HANDOVER.md             옛 인수인계 (이 파일이 더 최신)
```

서버 패키지 `egovframework.ri`:

| 패키지 | 역할 |
|---|---|
| `cmmn` | `NexacroRequest`/`NexacroXml`(넥사크로 XML 입출력, X-API 없이 직접 작성), `CorsFilter` |
| `member` | 로그인, 회원가입, 로그아웃 (BCrypt) |
| `account` | 내 계정 사용량, 비밀번호 변경 (`/member/changePw.do`도 여기서 처리) |
| `analysis.engine` | `NaverCollector`(Apify), `ReviewAnalyzer`, `GeminiClient`, `Json` |
| `analysis.job` | 백그라운드 분석 작업, 진행률, 저장 |
| `analysis.web` | `AnalysisJobController`(요청·진행), `AnalysisController`(결과) |
| `dashboard` | 대시보드 숫자 카드, 최근 상품, 최근 활동, 비교 목록 요약 |
| `watch` | 비교 목록 담기·빼기, 두 상품 비교 |

서버 응답 규칙: `NexacroXml.error(msg)`를 부르면 `ErrorCode=-1` → 화면 콜백의 `errorCode < 0`. 예외를 잡고 `error()`를 안 부르면 화면은 성공으로 본다.

## 4. 화면

| 화면 | 기능 | 서버 |
|---|---|---|
| `frm_Login` / `frm_Signup` | 로그인, 가입 | `member/*.do` |
| `frm_LeftMenu` | 메뉴. 관리자 메뉴는 ADMIN만. `fn_syncMenu(formName)`으로 선택 표시 맞춤 | - |
| `frm_Dashboard` | 숫자 카드 4개, 최근 분석 상품, URL 입력 후 "다음 ›", 최근 활동, 비교 목록 | `dashboard/selectDashboard.do` |
| `frm_NewAnalysis` | URL·리뷰 수(100/200/300) 선택, 진행 5단계, 남은 시간, 내 요청 목록 | `analysis/requestAnalysis.do`, `selectStatus.do` |
| `frm_AnalysisResult` | 한 줄 판단, 고장, 아쉬운 점, 좋은 점, 근거 팝업, 원문 보기, 비교 목록 담기 | `analysis/*.do`, `watch/addWatch.do` |
| `frm_WatchList` | 비교 목록, 빼기, 2개 비교 | `watch/*.do` |
| `frm_MyAccount` | 회원 정보, 사용량, 비밀번호 변경, 로그아웃 | `member/selectMyAccount.do`, `changePw.do`, `logout.do` |
| `frm_Dialog` | 디자인된 알림·확인 팝업 | - |
| `frm_AdminMember`, `frm_AdminCollect` | 관리자 화면. 디자인만 있고 서버 연결 없음 | - |

- 프레임: `mainframe.HFrameSet00 → LeftFrame(Base::frm_LeftMenu) / WorkFrame`.
- 전역 변수: `gv_userId`, `gv_userNm`, `gv_roleCd`, `gv_productId`, `gv_newUrl`, `gv_cmpIds`.
- 화면 이동은 `fn_goForm(name)`, 메뉴 표시까지 맞추려면 `fn_goMenu(name)` (= `fn_goForm` + `LeftFrame.form.fn_syncMenu`).
- 알림은 `this.alert`를 덮어써서 `frm_Dialog`를 띄운다. 확인 창은 `this.fn_confirm(id, msg, okText, fnOk)`.
- 로그인 확인: 세션 먼저, 없으면 화면이 보낸 `userId`를 USERS에서 확인 (런타임 쿠키 문제 때문. 실서비스면 바꿔야 함).
- `frm_AnalysisResult.xfdl`은 예전에 생성기(`nx/gen_xfdl.py`)로 만들었지만 **그 생성기는 저장소에 없다.** 고칠 때는 xfdl을 직접, 조심해서 고친다.

## 5. 실행 순서 (학교 PC: 저장소 `C:\work\ReviewInsight`, 이클립스 워크스페이스 `C:\ws-review`)

1. Pull.
2. DBeaver에서 `db/` 실행: `schema.sql`(처음만) → `migrate_02.sql` → `migrate_03.sql` → `migrate_04.sql` → `seed.sql`.
3. 이클립스 Tomcat → Open launch configuration → Environment에 `GEMINI_API_KEY`, `APIFY_TOKEN`.
4. 이클립스 F5, Tomcat Restart. (서버 코드를 바꾸면 Restart 필요)
5. 넥사크로 Generate → Application, 그다음 **Launch**. (Quick View는 프레임이 없어서 화면 이동 안 됨. 화면만 바꿨으면 Generate + Launch만)

## 6. 작업할 때 꼭 지킬 것

### 넥사크로 파일
- **xfdl/xadl을 고치기 전에 사용자에게 넥사크로 스튜디오를 끄라고 말한다.** 열린 탭을 저장하면 옛 내용으로 다시 덮인다.
- xfdl은 XML이다. 고친 뒤 XML이 깨지지 않았는지 확인한다.
- 고쳤는데 화면이 그대로면 순서대로 의심한다:
  1. `.xadl`의 formurl이 엉뚱한 파일을 가리키는지 (`FrameBase::` 같은 템플릿 경로)
  2. 크롬 캐시 → F12 → Network → Disable cache 켜고 Ctrl+Shift+R
  3. 출력 캐시 → 스튜디오 끄고 `Documents\TOBESOFT\Nexacro N\outputs\ReviewInsight` 삭제 후 다시 Generate

### 보안
- API 키는 Tomcat 환경 변수에만. 코드, 커밋, 화면, 답변에 넣지 않는다.
- **`C:\ws-review\.metadata` 아래는 열지 않는다** (실행 설정에 API 키가 있음).
- DB 비밀번호는 git에 안 올라가는 `db-local.properties`에만.
- 비밀번호는 BCrypt 해시로만 저장.
- 리뷰 원문 JSON은 git에 넣지 않는다. 옛 커밋에 원문이 있으니 저장소는 비공개 유지.
- 사이트 봇 차단을 우회하는 수집기(스텔스, 캡차 우회, IP 바꾸기)는 만들지 않는다.
- 공용 PC: 끝나면 Tomcat Environment 키 삭제, GitHub Desktop 로그아웃, Claude Code `/logout`.

### git
- 커밋·푸시는 사용자가 요청할 때만 한다. 기본은 사용자가 GitHub Desktop으로 직접 한다.

## 7. 확정된 결정 (바꾸지 말 것)

| 결정 | 이유 |
|---|---|
| 네이버 쇼핑만 지원 | 쿠팡 수집이 느리고 자주 막힘 |
| 리뷰 원문 저장 안 함. `REVIEWS.CONTENT/TITLE`은 항상 NULL. 120자 이내 근거 구절과 링크만 | 교수님의 "크롤링·저장 불법 소지" 지적 대응 |
| 작성자 ID·이름은 수집 단계에서 버림 | 개인정보보호 |
| 체험단 리뷰, 글 없는 리뷰 제외 | 실사용자 판단만 |
| 신뢰도 점수 대신 분석 범위 표시 | 근거 불분명한 숫자 피하기 |
| 고장 판정은 AI가 아니라 코드가 | 과장·오판 방지 |
| 화면에는 리뷰 2개 이상(유효 150개 이상이면 3개 이상)이 말한 묶음만 | 1건은 우연일 수 있음 |
| 한 줄 판단의 고장 표현은 비율로 코드가 정함 (0% 언급 안 함 / 5% 미만 "드물지만" / 10% 미만 "가끔" / 그 이상 "적지 않아요") | 4/98을 "적지 않다"고 쓰던 문제 |
| 두 상품 비교는 비율로, 차이 3%p 안이면 "비슷함" | 리뷰 수가 다름 |
| Gemini 요청 4개씩 동시 | 순차 + 3초 대기가 너무 느렸음 |
| "비교 목록" 메뉴 하나로 통일 | "상품 비교"와 같은 기능 |
| 대시보드에서 바로 분석하지 않고 새 상품 분석 화면으로 | 리뷰 수를 고르게 하려고 |
| 같은 상품 7일 안 재요청은 결과 재사용, 회원당 하루 10회 | 비용 |

## 8. 진행 상황 (2026-11-23 저녁 기준)

### 실행 확인 완료
- 로그인, 회원가입, 전체 분석 흐름(URL → 수집 → 분석 → 저장 → 결과), 근거 팝업, 원문 보기
- 대시보드 DB 연결, 비교 목록(담기·빼기·두 상품 비교·AI 요약), 분석 문구 개선
- 11/23: `frm_Dialog` 디자인 팝업, 메뉴 통합·스크롤바 제거, 내 계정(정보·사용량·비밀번호 변경·로그아웃), 틀린 비밀번호 로그인 차단
- 11/23: 대시보드 "다음 ›" URL 검사와 이동, 최근 활동 클릭

### 11/23 오후 (학교 PC) — 실행 확인 완료
- 대시보드·비교 목록 체크박스: 1개/3개 경고, 2개 비교, 해제 (넥사크로 런처 기준. 크롬은 캐시 때문에 옛 화면이 떠서 미확인)
- `frm_WatchList`: 2개가 아니면 비교 버튼을 끄던 코드 삭제 → 누르면 "지금 n개" 팝업. 비교 후 버튼 다시 켬
- 대시보드 "최근 분석된 상품": 표 → 카드 4장 (사진 1:1, 만족 막대, 아쉬움 막대, 누르면 결과, 빈 자리 "+ 새 상품 분석"). "전체 보기" 삭제
- 상품 사진: **파일은 저장 안 하고 주소만** `PRODUCTS.IMAGE_URL` (`db/migrate_04.sql`). `NaverCollector`가 `representativeImageUrl` → `images` → `catalogImages` 순으로 찾고 `https://*.pstatic.net/`만 통과. 기존 상품은 다시 수집해야 사진이 생김
- "다시 분석": 결과 화면 → 확인 팝업 → 주소 채운 새 상품 분석 화면. 재사용 규칙 변경: **7일 안이라도 지난번보다 많은 리뷰 수면 새로 분석**, 같거나 적으면 재사용 (`selectRecentDone`에 `REQ_SAMPLE_CNT >= 요청 수`)

### 11/23 고쳤지만 확인 못 함
- 반응형: `environment.xml`의 `autozoom="true"`는 효과 없어서 되돌림. 대신 `frm_LeftMenu`에 0.3초 타이머로 `WorkFrame.form.zoom(작업 화면 너비 / 1228 * 100)` 적용 (로그인·회원가입 제외). 동작 여부 미확인. 안 되면 크롬 배율(B)로
- 사용자는 스튜디오를 자주 껐다 켜는 걸 매우 불편해함 → 화면 수정은 모아서 한 번에, xfdl은 "탭만 저장 없이 닫기"로 되는지 시험

### 아직 실행 확인 안 함
- AI 분석 병렬화와 남은 시간 표시 ("AI 분석 진행 n / m묶음")

### 남은 작업 (우선순위 순)
1. 반응형 배율 스크립트 확인, 크롬 실행 점검(캐시)
2. 집 PC: `migrate_04.sql` 실행 필요
3. 관리자 화면 서버 연결: 회원 관리, 수집 현황
4. 보고서 "법적 고려사항" 절: 원문 미보관·짧은 인용과 출처 링크·개인정보 제외로 위험 감소. 남은 위험은 부정경쟁방지법(데이터·성과물 도용)과 네이버 약관. 실서비스는 공식 허락이나 공식 API 필요. 참고 판례: 사람인-잡코리아(DB권), 야놀자-여기어때, 네이버 부동산 크롤링 항소심
5. 발표 준비, 완료 보고서 (11/30)
6. 시간이 남으면: 반응형(화면 너비 1228px 고정, A: 배치 늘리기 / B: 크롬 배율), 크롬 HTML5 실행 점검, CSV 업로드(지금 "준비 중")
7. 마지막에 HANDOVER.md 정리

## 9. 알려진 문제와 주의

- 대시보드와 새 상품 분석은 창이 좁으면 오른쪽이 잘림 (고정 너비).
- 로그인 `userId` 대체 확인은 실서비스용으로 안전하지 않음.
- 회원가입, 로그인, 관리자 화면은 아직 기본 alert 창.
- Gemini 429/503이 이어지면 요청당 최대 10번 재시도해서 분석이 길어질 수 있음.
- **크롬으로 실행할 때:**
  - 크롬이 옛 화면 JS를 캐시로 쓸 수 있다. 시연 전 F12 → Network → Disable cache, Ctrl+Shift+R.
  - 크롬 자동 완성이 비밀번호 칸(내 계정의 현재 비밀번호 포함)을 채울 수 있다. 테스트·시연 때는 칸을 비우고 직접 입력.
- 템플릿이 만든 `FrameBase::frm_LeftMenu`가 남아 있을 수 있다. 쓰는 건 `Base::frm_LeftMenu`뿐이다.
