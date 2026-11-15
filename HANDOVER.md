# Review Insight 진행 메모 (2026-11-16 새벽 기준)

새 대화를 시작할 때 이 파일을 먼저 보여 주면 이어서 작업할 수 있다.

## 프로젝트
- 웹프로젝트실습 1인 프로젝트 (정유진 22500588)
- 목표: 상품 리뷰를 AI가 읽고 "사도 되나"를 한눈에 보여 주는 화면
- 기술: Nexacro / Java·eGovFrame(Spring 5.3)·Tomcat 9 / MariaDB / Gemini API
- 쇼핑몰: **앞으로 네이버 쇼핑만 사용** (2026-11-16 결정)
  - 단, 지금 결과 화면의 시연 데이터는 이전에 모은 **쿠팡 미닉스 더 플렌더 PRO (상품번호 8658187977) 유효 리뷰 364개**
  - 네이버 수집: Apify zen-studio 네이버 쇼핑 수집기, 상품당 50개·약 10초 확인됨 (무료 한도 50개로 추정)

## 저장소·폴더
- GitHub 비공개 저장소: github.com/pongyujin/ReviewInsight
- 외장 SSD `school`(exFAT 파티션)이 저장소 원본. 집 Parallels 윈도우는 `C:\work`에 클론
- 집 Parallels에서는 SSD를 `\\Mac\school` 공유 경로로만 쓸 수 있고, 맥이 `._` 파일을 만들어 빌드가 깨짐 → 집에서는 반드시 `C:\work` 클론으로 작업
- 학교 PC는 SSD를 USB로 직접 연결 (eGovFrameDev, MariaDB, DBeaver 설치되어 있음)
- 수집 원본 리뷰(`reviews*.json`)는 작성자 개인정보가 있어서 `.gitignore`로 제외

```
ReviewInsight-Core/   분석 엔진 (콘솔 Java). PipelineTest, DatasetMerger, analysis_minix.json
ReviewInsight-Web/    eGov 웹 서버 (Maven war). Controller → Service → ServiceImpl
ReviewInsight/        넥사크로 프로젝트 (svcUrl = http://localhost:8080/ReviewInsight-Web/)
db/schema.sql         MariaDB 테이블 8개
tools/                Tomcat 9.0.124 (git 제외)
```

## 완료
1. 리뷰 정제: 중복·글 없음·체험단(82개) 제외 → 유효 364개
2. AI 분석 (PipelineTest)
   - 장단점 묶음 + 리뷰마다 근거 구절, 원문에 없는 구절은 버림
   - 숫자는 코드가 셈, "유효 리뷰 n개 중" 기준 (전체 구매자 비율 아님)
   - 장점과 반대되는 단점(냄새 차단 ↔ 건조 중 냄새)은 순위 밖이어도 표시
   - 고장: AI는 사실(유형·원인·기간·반복)만, 판정은 코드 규칙 (치명 / 내구성 / 제외)
   - 결과는 analysis_minix.json 의 `screen` 칸에 저장, 다시 실행해도 Gemini 안 부름
3. 넥사크로 결과 화면 frm_AnalysisResult: 한 줄 판단 + 3칸(고장 / 아쉬운 점 / 좋은 점) + 원문 팝업
4. 서버 연결: `/analysis/selectScreen.do`, `/analysis/selectEvidence.do` (현재 JSON 파일 읽음) → 집에서 동작 확인

## 다음 할 일
1. 집 윈도우에 MariaDB 11.4 + DBeaver 설치 → `db/schema.sql` 실행 (진행 중)
2. 로그인·회원가입 (USERS)
3. 분석 결과를 JSON 대신 DB에서 조회 (AnalysisServiceImpl만 교체, MyBatis)
4. 새 상품 분석: 네이버 상품 URL → 수집 → AI 분석 → DB 저장
5. 대시보드, 비교 목록, 내 계정, 관리자 2개 화면

## 지켜야 할 것
- API 키는 환경변수(GEMINI_API_KEY, APIFY_TOKEN)로만. 코드·제출 파일에 넣지 않음
- 리뷰 작성자 개인정보 저장 금지
- 사이트 차단을 우회하는 수집기는 만들지 않음
- 답변: 한국어, 간결하게, 한 단계씩, 코드엔 주석 충분히
