# -*- coding: utf-8 -*-
"""
분석 결과 검증 스크립트 (Gemini 호출 없음, 저장된 JSON만 읽음)

사용법:  python3 compare_analysis.py analysis_minix_v3.json analysis_minix.json
  첫 번째 = 이전 결과(비교 기준), 두 번째 = 새 결과

검증 항목
  [A] 냄새 불만: 장점 '냄새 차단'과 별개로 냄새 단점 묶음이 생겼는지,
      [4]에서 '냄새'를 단점으로 뽑은 리뷰가 그 묶음에 들어갔는지 (빠졌으면 왜 빠졌는지 보이게)
  [B] 치명 판정: 모든 치명 항목에 고장 유형·근거 구절·적용 규칙이 있는지, 근거 구절이 원문에 있는지,
      이전 결과와 비교해 들어오고 나간 리뷰
  [C] 인용문: 원문과 일치하는지, 같은 리뷰가 여러 묶음에 인용됐는지
  [D] 오분류 의심: 단점 묶음 근거 구절에 긍정 표현이 들어 있는 경우 (사람이 눈으로 확인할 목록)
"""
import json, re, sys, collections

def norm(s):
    # Java의 norm()과 같은 규칙: 공백·문장부호 제거 후 비교
    return re.sub(r"[\s!-/:-@\[-`{-~·~…!?。、]", "", s or "")

def in_original(r, text):
    t = norm(text)
    return len(t) >= 2 and (t in norm(r.get("content")) or t in norm(r.get("title")))

def load(path):
    d = json.load(open(path, encoding="utf-8"))
    return d, {str(r["reviewId"]): r for r in d["reviews"]}

old, OLD = load(sys.argv[1])
new, NEW = load(sys.argv[2])
S = new["summary"]
ODOR = re.compile(r"냄새|악취|냄세|구린|시큼|암모니아")

print("=" * 60)
print("[A] 냄새 불만")
odor_groups = [g for g in S["consTop"] if ODOR.search(g["label"])]
print("  단점 묶음 중 냄새 관련:", [(g["label"], g["mentions"]) for g in odor_groups] or "없음 → 실패")
members = set()
for g in odor_groups:
    members |= set(map(str, g["reviewIds"]))
# 기준 집합: [4] 분류에서 단점(cons)에 냄새가 들어간 리뷰 (주된 유형만 센 17개와 달리 부가 단점까지 포함)
ref = {i for i, r in NEW.items() if any(ODOR.search(str(c)) for c in (r.get("cons") or []))}
main = {i for i, r in NEW.items() if r.get("complaint_type") == "냄새"}
print(f"  기준: [4] 단점에 냄새 {len(ref)}개 (그중 주된 유형=냄새 {len(main)}개, 부가 단점 {len(ref - main)}개)")
print(f"  묶음에 포함: {len(ref & members)}개 / 기준인데 빠짐: {len(ref - members)}개 / 기준 밖인데 포함: {len(members - ref)}개")
for i in sorted(ref - members, key=lambda x: NEW[x]["rating"]):
    r = NEW[i]
    print(f"   - 빠짐 [{r['rating']}점 #{i}] [4]단점={r.get('cons')} | 새 묶음={[m['label'] for m in r.get('consLabels', [])]}")
for i in sorted(members - ref, key=lambda x: NEW[x]["rating"]):
    r = NEW[i]
    q = [m["quote"] for m in r.get("consLabels", []) if ODOR.search(m["label"])]
    print(f"   + 추가 [{r['rating']}점 #{i}] 근거={q}")

print("=" * 60)
print("[B] 고장 판정 (치명 / 내구성 / 제외)")
for key, name in [("critical", "치명"), ("durability", "내구성"), ("excludedFailures", "제외")]:
    items = S.get(key, [])
    bad = [c for c in items if not c.get("failureType") or not c.get("reason")
           or not in_original(NEW[str(c["reviewId"])], c.get("failureQuote"))]
    print(f"  {name}: {len(items)}개 | 유형·근거·규칙 빠지거나 근거가 원문에 없음: {len(bad)}개")
    for c in bad:
        print("     ! ", c)
print("  고장 유형별:", S.get("failureByType"))
old_crit = {str(c["reviewId"]) for c in old["summary"].get("critical", [])}
new_crit = {str(c["reviewId"]) for c in S.get("critical", [])}
dec = {str(c["reviewId"]): c for k in ("critical", "durability", "excludedFailures") for c in S.get(k, [])}
print(f"  이전 치명 {len(old_crit)}개 → 새 치명 {len(new_crit)}개")
for i in sorted(old_crit - new_crit):
    c = dec.get(i)
    print(f"   - 치명에서 빠짐 [{NEW[i]['rating']}점 #{i}] → " + (f"{c['decision']}: {c['reason']}" if c else "고장 아님으로 판단"))
for i in sorted(new_crit - old_crit):
    print(f"   + 새로 치명 [{NEW[i]['rating']}점 #{i}] {dec[i]['reason']} \"{dec[i]['failureQuote']}\"")

print("=" * 60)
print("[C] 인용문")
quoted = collections.defaultdict(list)
for part in ("consTop", "prosTop"):
    for g in S[part]:
        for q in g["quotes"]:
            ok = in_original(NEW[str(q["reviewId"])], q["text"])
            quoted[str(q["reviewId"])].append(g["label"])
            if not ok:
                print(f"  ! 원문 불일치 [{g['label']}] #{q['reviewId']} \"{q['text']}\"")
total = sum(len(v) for v in quoted.values())
dups = {k: v for k, v in quoted.items() if len(v) > 1}
print(f"  인용문 {total}개, 서로 다른 리뷰 {len(quoted)}개, 여러 묶음에 인용된 리뷰 {len(dups)}개")
for k, v in dups.items():
    print(f"   - #{k} → {v}")

print("=" * 60)
print("[D] 오분류 의심 (단점 근거에 긍정 표현) — 눈으로 확인")
POS = re.compile(r"쉬[워운움]|안\s?나|없[어고음었다]|괜찮|좋[아았은]|만족|편[해하리]")
for g in S["consTop"]:
    for i in map(str, g["reviewIds"]):
        for m in NEW[i].get("consLabels", []):
            if m["label"] == g["label"] and POS.search(m["quote"]):
                print(f"  ? [{g['label']}] {NEW[i]['rating']}점 #{i} \"{m['quote']}\"")

print("=" * 60)
print("[E] 묶음 개수 비교 (이전 → 새)")
for part in ("consTop", "prosTop"):
    print(" ", part, "이전:", [(g["label"], g["mentions"]) for g in old["summary"][part]])
    print(" ", part, "새  :", [(g["label"], g["mentions"]) for g in S[part]])

print("=" * 60)
print("[F] 단점이 있는데 어느 묶음에도 안 들어간 리뷰 (묶음 누락 지표)")
u = S.get("unlabeledCons")
if u is None:
    u = [r for r in NEW.values() if r.get("cons") and not r.get("consLabels")]
    u = [{"reviewId": r["reviewId"], "rating": r["rating"], "cons": r["cons"]} for r in u]
print(f"  {len(u)}개")
for m in sorted(u, key=lambda x: x["rating"])[:25]:
    print(f"   - [{m['rating']}점 #{m['reviewId']}] {m['cons']}")
