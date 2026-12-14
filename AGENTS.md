# Review Insight — AI 코딩 도구 작업 안내 (Claude Code · Codex 공통)

웹프로젝트실습 1인 프로젝트 (정유진 22500588). **발표·완료 보고서 마감 2026-11-30.**
답변은 한국어로, 짧고 표·코드 블록 위주로. "ㅎㅎ", "ㅋㅋ", "~" 같은 표현은 쓰지 않는다.
사용자는 한 단계씩 확인하며 진행하는 걸 좋아한다. 한 번에 하나씩 시키고 결과를 확인한 뒤 다음으로 간다.

## 0. Claude Code와 Codex 같이 쓰기

- 이 파일이 공통 지침이다. `CLAUDE.md`는 `@AGENTS.md` 한 줄로 이 파일을 불러온다. **내용은 이 파일에만 쓴다.**
- 기본 역할: **Claude Code = 구현**, **Codex = 바뀐 내용(git diff) 검토**.
- 두 도구가 같은 시간에 같은 파일을 고치지 않는다.
- 한쪽 작업이 끝나면 사용자가 실행 확인 후 커밋하고, 그다음 다른 쪽에 넘긴다.
- 검토만 부탁받았으면 파일을 고치지 말고 문제 목록만 낸다.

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
| 코드 관리 | GitHub 공개 저장소 `pongyujin/reviewinsight`, GitHub Desktop |

## 3. 작업 장소

| 장소 | 저장소 | 비고 |
|---|---|---|
| 학교 PC | `C:\work` | 이클립스 워크스페이스 `C:\ws-review` |
| 집 | Parallels 윈도우 `C:\work` | 맥은 Pull만 한다. 실행·수정은 윈도우에서 |

- 맥 공유 폴더 경로(`\\Mac\...`)로 빌드하지 않는다. `._` 숨김 파일 때문에 깨진다.
- 집 Tomcat은 `C:\tools\apache-tomcat-9.0.124` (11/23 복사). 공유 폴더 드라이브 문자(W:/X:)는 맥 디스크 연결에 따라 바뀌므로 실행 파일은 C:에 둔다.
- 학교 DB와 집 DB는 따로다. 분석 결과는 각자 다시 만들어야 한다.

## 4. 저장소 구조

```
ReviewInsight/          넥사크로 프로젝트 (Base/*.xfdl, Application_Desktop.xadl)
ReviewInsight-Web/      서버 (src/main/java/egovframework/ri/...)
ReviewInsight-Core/     초기 실험용. 지금은 Web으로 옮겨짐
db/                     schema.sql, migrate_02/03/04.sql, seed.sql, gen_seed.py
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
| `admin` | 관리자 회원 관리(`AdminService`), 수집 현황(`AdminCollectService`). 모든 요청에서 ADMIN 다시 확인 |
| `watch` | 비교 목록 담기·빼기, 두 상품 비교 |

서버 응답 규칙: `NexacroXml.error(msg)`를 부르면 `ErrorCode=-1` → 화면 콜백의 `errorCode < 0`. 예외를 잡고 `error()`를 안 부르면 화면은 성공으로 본다.

## 5. 화면

| 화면 | 기능 | 서버 |
|---|---|---|
| `frm_Login` / `frm_Signup` | 로그인, 가입 | `member/*.do` |
| `frm_LeftMenu` | 메뉴. 관리자 메뉴는 ADMIN만. `fn_syncMenu(formName)`으로 선택 표시 맞춤 | - |
| `frm_Dashboard` | 숫자 카드 4개, 최근 분석 상품(카드 4장), URL 입력 후 "다음 ›", 최근 활동, 비교 목록 | `dashboard/selectDashboard.do` |
| `frm_NewAnalysis` | URL·리뷰 수(100/200/300) 선택, 진행 5단계, 남은 시간, 내 요청 목록 | `analysis/requestAnalysis.do`, `selectStatus.do` |
| `frm_AnalysisResult` | 한 줄 판단 + 숫자 3개, 아쉬운 점 vs 좋은 점 저울 막대, 의견 갈림, 고장, 최근 변화, AI에게 물어보기, 근거 팝업, 원문 보기, 비교 목록 담기, 다시 분석. 아래 칸은 스크립트로 그리고 세로 스크롤 | `analysis/*.do`(`ask.do` 포함), `watch/addWatch.do` |
| `frm_WatchList` | 비교 목록, 빼기, 2개 비교 | `watch/*.do` |
| `frm_MyAccount` | 회원 정보, 사용량, 비밀번호 변경, 로그아웃 | `member/selectMyAccount.do`, `changePw.do`, `logout.do` |
| `frm_Dialog` | 디자인된 알림·확인 팝업 | - |
| `frm_AdminMember` | 관리자: 숫자 카드, 회원 목록, 권한 저장, 오늘 한도 초기화, 이용 정지/풀기 | `admin/selectMembers.do`, `saveRoles.do`, `resetLimit.do`, `setUseYn.do` |
| `frm_AdminCollect` | 관리자: 숫자 카드, 오늘 사용량, 요청 목록(필터), 결과 보기, 실패 다시 시도 | `admin/selectCollect.do`, `retryJob.do` |

- 프레임: `mainframe.HFrameSet00 → LeftFrame(Base::frm_LeftMenu) / WorkFrame`.
- 전역 변수: `gv_userId`, `gv_userNm`, `gv_roleCd`, `gv_productId`, `gv_newUrl`, `gv_cmpIds`.
- 화면 이동은 `fn_goForm(name)`, 메뉴 표시까지 맞추려면 `fn_goMenu(name)` (= `fn_goForm` + `LeftFrame.form.fn_syncMenu`).
- 알림은 `this.alert`를 덮어써서 `frm_Dialog`를 띄운다. 확인 창은 `this.fn_confirm(id, msg, okText, fnOk)`.
- 로그인 확인: 세션 먼저, 없으면 화면이 보낸 `userId`를 USERS에서 확인 (런타임 쿠키 문제 때문. 실서비스면 바꿔야 함).
- `frm_AnalysisResult.xfdl`은 예전에 생성기(`nx/gen_xfdl.py`)로 만들었지만 **그 생성기는 저장소에 없다.** 고칠 때는 xfdl을 직접, 조심해서 고친다.

## 6. 실행 순서

1. Pull.
2. DBeaver에서 `db/` 실행: `schema.sql`(처음만) → `migrate_02.sql` → `migrate_03.sql` → `migrate_04.sql` → `migrate_05.sql` → `migrate_06.sql` → `migrate_07.sql` → `seed.sql`.
3. 이클립스 Tomcat → Open launch configuration → Environment에 `GEMINI_API_KEY`, `APIFY_TOKEN`.
4. 이클립스 F5, Tomcat Restart. (서버 코드를 바꾸면 Restart 필요. 11/24 학교에서 F5만으로 `target/classes`가 안 바뀐 적 있음 → Project → Clean 후 Restart)
5. 넥사크로 Generate → Application, 그다음 **Launch**. (Quick View는 프레임이 없어서 화면 이동 안 됨. 화면만 바꿨으면 Generate + Launch만)

## 7. 작업할 때 꼭 지킬 것

### 넥사크로 파일
- **xfdl/xadl을 고치기 전에 사용자에게 넥사크로 스튜디오를 끄라고 말한다.** 열린 탭을 저장하면 옛 내용으로 다시 덮인다.
- 사용자는 스튜디오를 자주 껐다 켜는 걸 매우 불편해한다. 화면 수정은 모아서 한 번에 한다. ("탭만 저장 없이 닫기"로 되는지 시험 중)
- xfdl은 XML이다. 고친 뒤 XML이 깨지지 않았는지 확인한다.
- 고쳤는데 화면이 그대로면 순서대로 의심한다:
  1. `.xadl`의 formurl이 엉뚱한 파일을 가리키는지 (`FrameBase::` 같은 템플릿 경로)
  2. 크롬 캐시 → F12 → Network → Disable cache 켜고 Ctrl+Shift+R
  3. 출력 캐시 → 스튜디오 끄고 `Documents\TOBESOFT\Nexacro N\outputs\ReviewInsight` 삭제 후 다시 Generate

### 보안
- API 키는 Tomcat 환경 변수에만. 코드, 커밋, 화면, 답변에 넣지 않는다.
- **이클립스 워크스페이스의 `.metadata` 아래(학교 `C:\ws-review\.metadata` 등)는 열지 않는다** (실행 설정에 API 키가 있음).
- DB 비밀번호는 git에 안 올라가는 `db-local.properties`에만. 이 파일도 열거나 출력하지 않는다.
- 비밀번호는 BCrypt 해시로만 저장.
- 리뷰 원문 JSON은 git에 넣지 않는다. (2026-12 공개 전환 때 옛 커밋의 원문 파일과 seed.sql 옛 버전의 리뷰 본문은 기록에서 지웠다.)
- 사이트 봇 차단을 우회하는 수집기(스텔스, 캡차 우회, IP 바꾸기)는 만들지 않는다.
- 공용 PC: 끝나면 Tomcat Environment 키 삭제, GitHub Desktop 로그아웃, Claude Code `/logout`.

### git
- 커밋·푸시는 사용자가 요청할 때만 한다. 기본은 사용자가 GitHub Desktop으로 직접 한다.

## 8. 확정된 결정 (바꾸지 말 것)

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
| 같은 상품 7일 안 재요청은 결과 재사용, 회원당 하루 10회. 단, 지난번보다 많은 리뷰 수를 요청하면 새로 분석 | 비용 |
| 상품 사진은 파일 저장 없이 주소만 (`PRODUCTS.IMAGE_URL`, `https://*.pstatic.net/`만) | 원문·자료 미보관 원칙 |
| 결과 화면에 별점 분포는 넣지 않음 (11/24 시안에서 뺌) | 사용자 결정 |
| 최근 변화: 표본을 작성일로 "최근 3개월 / 그 전"으로 나눠 숫자만 저장, 문구는 조회 때 코드가 정함 (고장 비율 먼저, 그다음 만족 비율, 3%p 안이면 "비슷해요", 양쪽 10개 미만이면 비교 안 함) | 리뷰별 만족 여부는 저장 안 함 |
| 관리자 "오늘 한도 초기화"는 기록을 지우지 않고 `USERS.LIMIT_RESET_DT` 이후 요청만 셈 | 기록 유지 |
| 관리자 "다시 시도"는 관리자 이름으로 새 요청 (관리자 한도·7일 재사용 규칙 적용) | 원래 회원 한도를 쓰지 않게 |
| CSV 등록은 하지 않음. 11/25 화면(새 상품 분석·수집 현황)에서도 뺌 | 원문 미보관 원칙, 시연 범위 |
| `system` 계정(seed, 로그인 불가)은 관리자 목록·숫자에서 뺌 | 시연 때 혼동 방지 |
| AI에게 물어보기: 저장된 근거 구절(120자)만 번호 붙여 Gemini 1회. 답이 쓴 번호를 코드가 검사해 실제 구절만 붙이고, 못 붙이면 "근거 없음". 회원당 하루 20회(실패 포함), 질문 200자, 재시도 3번 | 지어낸 근거 방지, 비용 |
| 로그아웃은 왼쪽 메뉴 맨 아래에도 둠 (내 계정 것도 유지) | 매번 내 계정에 가야 해서 불편 |

## 9. 진행 상황 (2026-11-24 오전 기준)

### 실행 확인 완료
- 로그인, 회원가입, 전체 분석 흐름(URL → 수집 → 분석 → 저장 → 결과), 근거 팝업, 원문 보기
- 대시보드 DB 연결, 비교 목록(담기·빼기·두 상품 비교·AI 요약), 분석 문구 개선
- 11/23: `frm_Dialog` 디자인 팝업, 메뉴 통합·스크롤바 제거, 내 계정(정보·사용량·비밀번호 변경·로그아웃), 틀린 비밀번호 로그인 차단
- 11/23: 대시보드 "다음 ›" URL 검사와 이동, 최근 활동 클릭
- 11/23 오후(학교 PC):
  - `Application_Desktop.xadl` LeftFrame formurl → `Base::frm_LeftMenu.xfdl`
  - 대시보드·비교 목록 체크박스: 1개/3개 경고, 2개 비교, 해제 (넥사크로 런처 기준. 크롬은 캐시 때문에 미확인)
  - `frm_WatchList`: 2개가 아니면 비교 버튼을 끄던 코드 삭제 → 누르면 "지금 n개" 팝업. 비교 후 버튼 다시 켬
  - 대시보드 "최근 분석된 상품": 표 → 카드 4장 (사진 1:1, 만족 막대, 아쉬움 막대, 누르면 결과, 빈 자리 "+ 새 상품 분석"). "전체 보기" 삭제
  - 상품 사진: `db/migrate_04.sql`로 `PRODUCTS.IMAGE_URL` 추가. `NaverCollector`가 `representativeImageUrl` → `images` → `catalogImages` 순으로 찾음. 기존 상품은 다시 수집해야 사진이 생김
  - "다시 분석": 결과 화면 → 확인 팝업 → 주소 채운 새 상품 분석 화면. `selectRecentDone`에 `REQ_SAMPLE_CNT >= 요청 수`

- 11/24 오전(학교 PC):
  - `migrate_05.sql`(최근 변화 숫자 6칸), `migrate_06.sql`(`USERS.LIMIT_RESET_DT`) 실행
  - 결과 화면 새 배치: 숫자 3개(만족·고장·전체 별점 평균), 저울 막대, 의견 갈림, 고장 비율 막대, 최근 변화. 근거 팝업 확인
  - 최근 변화는 11/24 이후 분석한 결과에만 있음 (예전 결과는 "다시 분석하면 보여요")
  - 관리자 회원 관리·수집 현황 서버 연결, 화면 연결, 링크형 버튼. `admin01`이 ADMIN
  - 학교 DB 관리자는 DBeaver에서 `UPDATE USERS SET USER_ROLE='ADMIN'`으로 지정 (집 DB도 따로 지정 필요)

- 11/24 낮(학교 PC): 관리자 권한 변경·한도 초기화·이용 정지/풀기 확인, 로그인·회원가입 디자인 알림, 왼쪽 메뉴 로그아웃, `migrate_07.sql` + "AI에게 물어보기" 실행 확인

- 11/25(집 PC):
  - 집 DB에 `migrate_05/06/07.sql` 실행 (안 돼 있어서 대시보드·내 계정·결과 화면이 실패했음)
  - 서버 요청 테스트 50여 개 통과 (로그인 없이·일반 회원 관리자 요청 차단, 입력 검사, 비교 목록 등). 집 DB에 테스트 계정 `qatest1125` 있음
  - `AnalysisController`: 결과·근거 조회 오류 때 SQL 전문 대신 안내 문구만 보냄
  - 넓은 창에서 7개 화면(1228 고정) 내용 가운데 정렬 확인 (아래 "반응형 배율" 참고)
  - Codex 검토 반영: 근거 팝업 덮개를 화면 전체 크기로, `NumberFormatException` 문구 고정
  - 집 PC(Parallels, 배율 200%)에서 넥사크로 글자가 흐림 → `nexacro.exe` 속성 → 호환성 → 높은 DPI 재정의 "시스템(고급)". PC마다 따로 설정

- 11/29(집 PC):
  - 제출용 DB 정리: 회원은 `admin01`(관리자)·`user01`·`user02`만, 비밀번호 모두 `demo1234`. `user02`는 오늘 한도 10/10 (결과 재사용 요청 10건)
  - **DB 백업 `db/review_insight_backup.sql`** (`db/backup_db.ps1`로 만들고 임시 DB 복원으로 행 수 검증). 복원하면 DB를 지우고 새로 만든다. 끝 줄이 `user02` 요청 시각을 복원 시각으로 옮김. Windows MariaDB라 테이블 이름이 소문자로 들어 있음
  - 학교 PC는 `schema.sql`·`migrate_*`·`seed.sql` 대신 이 백업 하나만 DBeaver(또는 `mariadb ... < 백업`)로 실행하면 같은 상태가 됨
  - Apify 첫 계정은 액터 무료 실행 25번을 다 씀(분석 1번 = 실행 2번) → 새 계정 토큰으로 교체. 소진되면 서버가 "무료 실행 횟수를 다 써서…" 안내
  - 고침: 근거 팝업 0건(묶음 이름 encodeURIComponent로 보내고 서버가 되돌림), 리뷰 0개 수집 404, 물어보기 답 뒤 스크롤, 좁은 창 가로 스크롤(1228 화면 7개 `scrollbartype="auto auto"`), 왼쪽 메뉴 로그아웃 바닥 고정, 대시보드 상품명 두 줄, 새 상품 분석 요청 목록 상태 칸·진행 조회 5번 재시도, 로그인 데모 계정 안내

### 안 됨 / 확인 못 함
- 관리자 수집 현황의 실패 요청 "다시 시도" (실패한 요청이 없어 확인 못 함)
- AI 분석 병렬화와 남은 시간 표시 ("AI 분석 진행 n / m묶음") 실행 확인 안 함

### 반응형 배율: 불가능 → 가운데 정렬로 대신함 (11/23 밤 시도, 11/25 결론)
- `environment.xml`의 `autozoom="true"`: 효과 없음.
- `frm_LeftMenu` 타이머로 `WorkFrame.form.zoom()` 호출: trace로 확인해 보니 **이 넥사크로 버전의 Form에는 `zoom` 함수가 없음(`undefined`)**. 코드 삭제함.
- 실제 문제는 깨짐이 아니라, 학교 큰 모니터에서 1228 고정 폼 오른쪽이 비어 보이는 것. 맥(작업 화면 약 1254)에서는 정상.
- 11/25: 설치된 `Nexacro N\SDK\24.0.0\nexacrolib`를 검색해 확인. PC용 Form/ChildFrame `zoom`·`autozoom`은 **아예 없음**. 배율 설정은 Screen의 `userzoom`·`zoomfactortype`(모바일 전용)뿐. 배율 방식은 다시 시도하지 않는다.
- 대신 가운데 정렬: 1228 화면 7개에 `fn_center()` + `onsize`. (창 너비 - 1228) / 2만큼 모든 컴포넌트 `left`를 옮기고, 옮긴 값은 `this.centerX`에 둔다. **스크립트로 새 컴포넌트를 만들 때는 x에 `this.centerX`를 더한다** (`frm_AnalysisResult.fn_addStatic`, `frm_WatchList.fn_drawChips`). 화면을 새로 만들거나 `set_left`를 쓸 때도 같은 규칙.
- 시연 때 글자를 키우고 싶으면 크롬 실행에서 Ctrl+.

### 남은 작업 (우선순위 순)
1. 크롬 실행 점검(캐시)
2. ~~집 PC: `migrate_04.sql` 실행~~ (11/23 완료. 집 MariaDB는 `--skip-ssl` 필요)
3. ~~관리자 화면 서버 연결: 회원 관리, 수집 현황~~ (11/24 완료, 버튼 동작 확인 남음)
4. 보고서 "법적 고려사항" 절: 원문 미보관·짧은 인용과 출처 링크·개인정보 제외로 위험 감소. 남은 위험은 부정경쟁방지법(데이터·성과물 도용)과 네이버 약관. 실서비스는 공식 허락이나 공식 API 필요. 참고 판례: 사람인-잡코리아(DB권), 야놀자-여기어때, 네이버 부동산 크롤링 항소심
5. 발표 준비, 완료 보고서 (11/30)
6. 시간이 남으면: 반응형 A안(배치를 창 너비에 맞게 늘리기), 크롬 HTML5 실행 점검
7. 마지막에 HANDOVER.md 정리

## 10. 알려진 문제와 주의

- 대시보드와 새 상품 분석은 창이 좁으면 오른쪽이 잘림 (고정 너비 1228).
- 로그인 `userId` 대체 확인은 실서비스용으로 안전하지 않음.
- 11/24부터 로그인·회원가입·관리자 화면도 `frm_Dialog` 알림을 쓴다. 알림 뒤에 화면을 바꿀 때는 `fn_alert(msg, fnOk)`로 확인을 누른 다음에 바꾼다.
- 넥사크로 Grid 셀 `buttoncontrol`은 테마 회색 버튼이라 모양을 못 바꿈 → 색 있는 굵은 글자 + "›" 로 쓴다.
- 스크립트로 그린 Static 위에 숨겨 둔 컴포넌트를 띄울 때는 `set_visible(true)` 다음에 `bringToFront()` (반대 순서면 뒤에 깔림).
- Gemini 429/503이 이어지면 요청당 최대 10번 재시도해서 분석이 길어질 수 있음.
- **크롬으로 실행할 때:**
  - 크롬이 옛 화면 JS를 캐시로 쓸 수 있다. 시연 전 F12 → Network → Disable cache, Ctrl+Shift+R.
  - 크롬 자동 완성이 비밀번호 칸(내 계정의 현재 비밀번호 포함)을 채울 수 있다. 테스트·시연 때는 칸을 비우고 직접 입력.
- 템플릿이 만든 `FrameBase::frm_LeftMenu`가 남아 있을 수 있다. 쓰는 건 `Base::frm_LeftMenu`뿐이다.
