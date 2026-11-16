# -*- coding: utf-8 -*-
"""
analysis_minix.json (PipelineTest 결과) → db/seed.sql

  python db/gen_seed.py  [json경로]  [출력경로]
  기본: ReviewInsight-Core/analysis_minix.json → db/seed.sql

seed.sql 은 DBeaver 에서 Alt+X 로 실행하면 데모 상품(미닉스) 분석 결과를 DB 에 넣는다.
여러 번 실행해도 같은 결과가 되도록, 이 상품의 기존 데이터를 지우고 다시 넣는다.
리뷰 작성자 이름 등 개인정보는 JSON 에도 없고 여기서도 쓰지 않는다.
리뷰 원문도 넣지 않는다 (별점·작성일·근거 구절만). JSON 원본은 git 에 올리지 않는다.
"""
import json, os, sys
from datetime import datetime, timezone, timedelta

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, '..', 'ReviewInsight-Core', 'analysis_minix.json')
OUT = sys.argv[2] if len(sys.argv) > 2 else os.path.join(HERE, 'seed.sql')
PRODUCT_URL = 'https://www.coupang.com/vp/products/{}'   # 데모 데이터는 쿠팡 상품 (이후 수집은 네이버)
KST = timezone(timedelta(hours=9))
PUNCT = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~·~…!?。、"

def q(v):
    """SQL 문자열 값"""
    if v is None:
        return 'NULL'
    if isinstance(v, (int, float)):
        return str(v)
    return "'" + str(v).replace('\\', '\\\\').replace("'", "''") + "'"

def kst(iso):
    if not iso:
        return None
    t = datetime.fromisoformat(iso.replace('Z', '+00:00'))
    if t.tzinfo:
        t = t.astimezone(KST).replace(tzinfo=None)
    return t.strftime('%Y-%m-%d %H:%M:%S')

def keep(ch):
    return not ch.isspace() and ch not in PUNCT

def exact_span(content, quote):
    """근거 구절은 공백·문장부호를 빼고 검증했으므로, 원문에서 실제 글자 그대로를 찾아 돌려준다"""
    if not quote or quote in content:
        return quote or ''
    pos, nc = [], []
    for i, ch in enumerate(content):
        if keep(ch):
            nc.append(ch); pos.append(i)
    nq = ''.join(ch for ch in quote if keep(ch))
    at = ''.join(nc).find(nq) if nq else -1
    if at < 0:
        return quote
    return content[pos[at]:pos[at + len(nq) - 1] + 1]

def rv(mid):
    return "(SELECT REVIEW_SEQ FROM REVIEWS WHERE PRODUCT_SEQ=@p AND MALL_REVIEW_ID=%s)" % q(mid)

d = json.load(open(SRC, encoding='utf-8'))
meta, cov, sc, sm = d['meta'], d['coverage'], d['screen'], d['summary']
pid = meta['productId']
reviews = {r['reviewId']: r for r in d['reviews']}
star = {b['rating']: b['productTotal'] for b in cov['byStar']}
ex = cov['excluded']
L = []
w = L.append

w('-- =====================================================================')
w('-- Review Insight 데모 데이터 (자동 생성: db/gen_seed.py — 직접 고치지 말 것)')
w('-- 원본: analysis_minix.json · 상품 %s · 분석 %s' % (pid, meta['analyzedAt']))
w('-- 실행: DBeaver 에서 schema.sql 다음에 Alt+X. 여러 번 실행해도 됨')
w('-- =====================================================================')
w('SET NAMES utf8mb4;')
w('USE review_insight;')
w('')
w('-- schema.sql 이 예전 버전이어도 돌아가게: 결과 화면의 고장 대표 문장 2개 칸')
w('ALTER TABLE ANALYSIS_RESULTS')
w('  ADD COLUMN IF NOT EXISTS FAIL_Q1_REVIEW_SEQ BIGINT COMMENT \'고장 대표 리뷰 1\',')
w('  ADD COLUMN IF NOT EXISTS FAIL_Q1_TXT VARCHAR(500) COMMENT \'고장 대표 문장 1\',')
w('  ADD COLUMN IF NOT EXISTS FAIL_Q2_REVIEW_SEQ BIGINT COMMENT \'고장 대표 리뷰 2\',')
w('  ADD COLUMN IF NOT EXISTS FAIL_Q2_TXT VARCHAR(500) COMMENT \'고장 대표 문장 2\';')
w('')
w('START TRANSACTION;')
w('')
w('-- 데모 데이터의 주인 (로그인 불가 계정)')
w("INSERT IGNORE INTO USERS (USER_ID, USER_PW, USER_NM, USER_ROLE, USE_YN) VALUES ('system', '!', '시스템', 'ADMIN', 'N');")
w('')
w('-- 이 상품의 예전 데이터 지우기 (자식 테이블부터)')
w('SET @p = (SELECT PRODUCT_SEQ FROM PRODUCTS WHERE MALL_PRODUCT_ID=%s);' % q(pid))
w('DELETE e FROM ANALYSIS_EVIDENCE e JOIN ANALYSIS_ITEMS i ON i.ITEM_SEQ=e.ITEM_SEQ JOIN ANALYSIS_HISTORY h ON h.ANALYSIS_SEQ=i.ANALYSIS_SEQ WHERE h.PRODUCT_SEQ=@p;')
w('DELETE i FROM ANALYSIS_ITEMS i JOIN ANALYSIS_HISTORY h ON h.ANALYSIS_SEQ=i.ANALYSIS_SEQ WHERE h.PRODUCT_SEQ=@p;')
w('DELETE r FROM ANALYSIS_RESULTS r JOIN ANALYSIS_HISTORY h ON h.ANALYSIS_SEQ=r.ANALYSIS_SEQ WHERE h.PRODUCT_SEQ=@p;')
w('DELETE FROM WATCHLIST WHERE PRODUCT_SEQ=@p;')
w('DELETE FROM ANALYSIS_HISTORY WHERE PRODUCT_SEQ=@p;')
w('DELETE FROM REVIEWS WHERE PRODUCT_SEQ=@p;')
w('DELETE FROM PRODUCTS WHERE PRODUCT_SEQ=@p;')
w('')
w('-- 상품')
w('INSERT INTO PRODUCTS (MALL_PRODUCT_ID, PRODUCT_NM, PRODUCT_URL, TOTAL_STAR5, TOTAL_STAR4, TOTAL_STAR3, TOTAL_STAR2, TOTAL_STAR1, REG_USER_ID)')
w('VALUES (%s, %s, %s, %s, %s, %s, %s, %s, \'system\');' % (
    q(pid), q(sc['productName']), q(PRODUCT_URL.format(pid)),
    q(star.get(5)), q(star.get(4)), q(star.get(3)), q(star.get(2)), q(star.get(1))))
w('SET @p = LAST_INSERT_ID();')
w('')
w('-- 리뷰 원문 (유효 리뷰 %d개)' % len(d['reviews']))
rows = []
for r in d['reviews']:
    # 원문(TITLE·CONTENT)은 저장하지 않는다. 근거 구절만 ANALYSIS_EVIDENCE 에 남긴다.
    rows.append('(@p, %s, %s, %s, %s, %s, %s, NULL, %s)' % (
        q(r['reviewId']), q(r['rating']), 'NULL', 'NULL',
        q(kst(r.get('reviewedAt'))), q('Y' if r.get('hasPhoto') else 'N'),
        q(', '.join(r.get('sources') or [])[:200])))
for i in range(0, len(rows), 50):
    w('INSERT INTO REVIEWS (PRODUCT_SEQ, MALL_REVIEW_ID, RATING, TITLE, CONTENT, REVIEWED_AT, HAS_PHOTO_YN, EXCLUDE_CD, COLLECT_SOURCE) VALUES')
    w(',\n'.join(rows[i:i + 50]) + ';')
w('')
done = meta['analyzedAt'].replace('T', ' ')[:19]
w('-- 분석 1회')
w('INSERT INTO ANALYSIS_HISTORY (PRODUCT_SEQ, USER_ID, ANALYSIS_TYPE, STATUS_CD, COLLECTED_CNT, VALID_CNT, EXCL_NO_TEXT_CNT, EXCL_SPONSOR_CNT, AI_MODEL, REQ_DT, DONE_DT)')
w("VALUES (@p, 'system', 'DEEP', 'DONE', %d, %d, %d, %d, %s, %s, %s);" % (
    cov['analyzedReviews'] + ex['sponsored'] + ex['noText'], cov['analyzedReviews'],
    ex['noText'], ex['sponsored'], q(meta['model']), q(done), q(done)))
w('SET @a = LAST_INSERT_ID();')
w('')
f = sc['failures']; fq = f.get('quotes') or []
def fqv(n):
    if len(fq) > n:
        return rv(fq[n]['reviewId']), q(fq[n]['text'])
    return 'NULL', 'NULL'
h = sc['headline']
w('-- 결과 화면 한 장')
w('INSERT INTO ANALYSIS_RESULTS (ANALYSIS_SEQ, STRENGTH_TXT, TRADEOFF_TXT, WARNING_TXT, POSITIVE_CNT, FAIL_CNT, FAIL_TYPE_TXT, FAIL_PERIOD_TXT, LIMIT_TXT,')
w('                              FAIL_Q1_REVIEW_SEQ, FAIL_Q1_TXT, FAIL_Q2_REVIEW_SEQ, FAIL_Q2_TXT)')
w('VALUES (@a, %s, %s, %s, %d, %d, %s, %s, %s, %s, %s, %s, %s);' % (
    q(h['strength']), q(h['tradeoff']), q(h['warning']), sc['satisfied']['count'], f['count'],
    q(f['typeLine']), q(f['periodLine']), q(sc['footer'] + ' · 리뷰 원문은 보관 안 함'), *fqv(0), *fqv(1)))
w('')

def evidence(pairs):
    """pairs: [(리뷰id, 근거구절, 상세)] → ANALYSIS_EVIDENCE 한 문장"""
    vals = []
    for mid, quote, detail in pairs:
        content = (reviews.get(mid) or {}).get('content') or ''
        vals.append('(@i, %s, %s, %s)' % (rv(mid), q(exact_span(content, quote or '')[:120]), q(detail)))
    if vals:
        w('INSERT INTO ANALYSIS_EVIDENCE (ITEM_SEQ, REVIEW_SEQ, QUOTE_TXT, DETAIL_TXT) VALUES')
        w(',\n'.join(vals) + ';')

for kind, key, field in (('CON', 'cons', 'consLabels'), ('PRO', 'pros', 'prosLabels')):
    for n, g in enumerate(sc[key], 1):
        gq = g.get('quote') or {}
        w('-- %s %d. %s (%d)' % (kind, n, g['label'], g['mentions']))
        w('INSERT INTO ANALYSIS_ITEMS (ANALYSIS_SEQ, KIND_CD, LABEL, MENTION_CNT, SORT_NO, SHOW_YN, CONFLICT_LABEL, QUOTE_REVIEW_SEQ, QUOTE_TXT)')
        w("VALUES (@a, %s, %s, %d, %d, 'Y', %s, %s, %s);" % (
            q(kind), q(g['label']), g['mentions'], n, q(g.get('conflictsWith') or None),
            rv(gq['reviewId']) if gq.get('reviewId') else 'NULL', q(gq.get('text') or None)))
        w('SET @i = LAST_INSERT_ID();')
        pairs = []
        for mid in g['reviewIds']:
            r = reviews.get(mid)
            if not r:
                continue
            qt = next((m['quote'] for m in r.get(field) or [] if m['label'] == g['label']), '')
            pairs.append((mid, qt, None))
        evidence(pairs)
        w('')

w('-- FAIL. 제품 결함으로 사용 불가 (%d)' % f['count'])
w('INSERT INTO ANALYSIS_ITEMS (ANALYSIS_SEQ, KIND_CD, LABEL, MENTION_CNT, SORT_NO, SHOW_YN, QUOTE_REVIEW_SEQ, QUOTE_TXT)')
w("VALUES (@a, 'FAIL', '고장', %d, 1, 'Y', %s, %s);" % (f['count'], *fqv(0)))
w('SET @i = LAST_INSERT_ID();')
pairs = []
for c in sm['critical']:
    detail = ' · '.join(x for x in (c.get('failureType'), c.get('period'), (c.get('reason') or '')[:1]) if x)
    pairs.append((c['reviewId'], c.get('failureQuote'), detail[:300]))
evidence(pairs)
w('')
w('COMMIT;')
w('')
w('-- 확인: 리뷰 %d · 묶음 %d · 고장 %d 이 나와야 함' % (len(d['reviews']), len(sc['cons']) + len(sc['pros']), f['count']))
w("SELECT (SELECT COUNT(*) FROM REVIEWS WHERE PRODUCT_SEQ=@p) AS 리뷰, (SELECT COUNT(*) FROM ANALYSIS_ITEMS WHERE ANALYSIS_SEQ=@a AND KIND_CD<>'FAIL') AS 묶음,")
w("       (SELECT MENTION_CNT FROM ANALYSIS_ITEMS WHERE ANALYSIS_SEQ=@a AND KIND_CD='FAIL') AS 고장;")

with open(OUT, 'w', encoding='utf-8', newline='\n') as fp:
    fp.write('\n'.join(L) + '\n')
print('wrote', OUT, len(L), 'lines')
