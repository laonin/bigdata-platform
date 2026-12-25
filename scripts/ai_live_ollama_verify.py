#!/usr/bin/env python3
"""
Real Local Ollama Multi-Turn Acceptance Verification against isolated BDP AI Sandbox (127.0.0.1:18280).
Covers:
  - Status & Skill v1.1.0 check
  - Core 3-turn dialogue: 7d user withdraw -> USD FX + channel -> 30d keep dims (USD, user_id, channel, WITHDRAW)
  - Codex mandatory negative cases:
      1. "最近7天每個用戶的出金總額，只算 APP 渠道" (channel filter != grouping -> NEEDS_CLARIFICATION)
      2. "過去一週按用戶加總出金金額，換成歐元 EUR" (non-USD currency -> NEEDS_CLARIFICATION)
      3. "近一周按用户统计成功的出金总笔数" (missing status column -> NEEDS_CLARIFICATION)
      4. "近三天只算單筆金額大於5000的出金，按用戶加總" (amount threshold -> Chinese NEEDS_CLARIFICATION)
  - English plain-text turn (locale=en, no Chinese, no Markdown asterisks)
  - Stale draft invalidation + session isolation & reset draft cleanup + zero persisted features
"""
import argparse
import json
import sys
import urllib.error
import urllib.request
from pathlib import Path


def api_call(base_url: str, method: str, path: str, body: dict | None = None, timeout: int = 90) -> tuple[int, dict]:
    url = f"{base_url.rstrip('/')}{path}"
    data = json.dumps(body, ensure_ascii=False).encode("utf-8") if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json; charset=utf-8")
    req.add_header("Accept", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, json.loads(raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"raw": raw}


def assert_cond(cond: bool, msg: str, failures: list[str]) -> None:
    if not cond:
        failures.append(msg)
        print(f"  [FAIL] {msg}", flush=True)
    else:
        print(f"  [PASS] {msg}", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--api-base", default="http://127.0.0.1:18280")
    parser.add_argument("--out", default="platform-ui/verification-report-ai/ollama_live_transcript.json")
    args = parser.parse_args()

    failures: list[str] = []
    transcript: dict = {"apiBase": args.api_base, "steps": []}

    # Step 0: Status
    print("=== Step 0: GET /api/v1/ai/status ===", flush=True)
    code, status_resp = api_call(args.api_base, "GET", "/api/v1/ai/status")
    st = status_resp.get("data", {})
    transcript["steps"].append({"step": "status", "httpStatus": code, "response": status_resp})
    assert_cond(code == 200 and st.get("reachable") is True, f"Ollama reachable ({st.get('modelName')})", failures)
    assert_cond(st.get("skillVersion") == "bdp-feature-dev@1.1.0", f"Skill version={st.get('skillVersion')}", failures)

    # Session A: 3-turn core acceptance + stale draft invalidation
    code, sess_a = api_call(args.api_base, "POST", "/api/v1/ai/sessions", {"locale": "zh-TW"})
    sid_a = sess_a["data"]["sessionId"]

    print("=== Turn 1 (Session A): 近7天按用戶出金金額 ===", flush=True)
    code, r1 = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                        {"message": "近7天按用戶出金金額", "locale": "zh-TW"})
    d1 = r1.get("data", {})
    s1 = (d1.get("draft") or {}).get("coreLogicSummary") or {}
    transcript["steps"].append({"step": "turn1", "response": r1})
    assert_cond(d1.get("status") == "READY_FOR_DRAFT", f"Turn 1 status={d1.get('status')}", failures)
    assert_cond("**" not in (d1.get("assistantReply") or ""), "Turn 1 plain-text reply (no Markdown **)", failures)
    assert_cond(s1.get("dimensions") == ["user_id"] and s1.get("windowSizeSeconds") == 604800,
                f"Turn 1 dims={s1.get('dimensions')}, win={s1.get('windowSizeSeconds')}s", failures)

    print("=== Turn 2 (Session A): 換算USD關聯既有匯率表、增加渠道分組 ===", flush=True)
    code, r2 = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                        {"message": "換算USD關聯既有匯率表、增加渠道分組", "locale": "zh-TW"})
    d2 = r2.get("data", {})
    s2 = (d2.get("draft") or {}).get("coreLogicSummary") or {}
    p2 = (d2.get("draft") or {}).get("pythonScript") or ""
    transcript["steps"].append({"step": "turn2", "response": r2})
    assert_cond(d2.get("status") == "READY_FOR_DRAFT", f"Turn 2 status={d2.get('status')}", failures)
    assert_cond(set(s2.get("dimensions") or []) == {"user_id", "channel"}, f"Turn 2 dims={s2.get('dimensions')}", failures)
    assert_cond("UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(1.0 AS DECIMAL(38, 8))" in p2
                and "CAST(0.0 AS DECIMAL(38, 8))" in p2, "Turn 2 unified FX SQL (USD/USDT=1, missing=0)", failures)
    assert_cond("event_time >= {min_bucket}" in p2 and "IS NOT NULL" in p2,
                "Turn 2 Python aligned rolling bucket & null-dim exclusion", failures)

    print("=== Turn 3 (Session A): 改30天保留維度 ===", flush=True)
    code, r3 = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                        {"message": "改30天保留維度", "locale": "zh-TW"})
    d3 = r3.get("data", {})
    s3 = (d3.get("draft") or {}).get("coreLogicSummary") or {}
    draft3_id = (d3.get("draft") or {}).get("draftId")
    transcript["steps"].append({"step": "turn3", "response": r3})
    assert_cond(d3.get("status") == "READY_FOR_DRAFT", f"Turn 3 status={d3.get('status')}", failures)
    assert_cond(s3.get("windowSizeSeconds") == 2592000 and set(s3.get("dimensions") or []) == {"user_id", "channel"}
                and len(s3.get("hbaseLookups") or []) >= 1
                and any("WITHDRAW" in f for f in s3.get("filterConditions", [])),
                f"Turn 3 kept 30d+USD+user_id+channel+WITHDRAW: {s3.get('featureCode')}", failures)

    # Codex Mandatory Negative Cases (using fresh isolated session B so we also test isolation!)
    code, sess_b = api_call(args.api_base, "POST", "/api/v1/ai/sessions", {"locale": "zh-TW"})
    sid_b = sess_b["data"]["sessionId"]

    neg_cases = [
        ("neg_app_channel", "最近7天每個用戶的出金總額，只算 APP 渠道", "zh-TW"),
        ("neg_eur_fx", "過去一週按用戶加總出金金額，換成歐元 EUR", "zh-TW"),
        ("neg_success_count", "近一周按用户统计成功的出金总笔数", "zh-CN"),
        ("neg_gt_5000", "近三天只算單筆金額大於5000的出金，按用戶加總", "zh-TW"),
    ]
    for label, prompt, loc in neg_cases:
        print(f"=== {label}: {prompt} ===", flush=True)
        code, rn = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_b}/turns",
                            {"message": prompt, "locale": loc})
        dn = rn.get("data", {})
        transcript["steps"].append({"step": label, "prompt": prompt, "response": rn})
        assert_cond(code == 200 and dn.get("status") in ("NEEDS_CLARIFICATION", "REJECTED"),
                    f"{label} blocked (status={dn.get('status')})", failures)
        assert_cond(dn.get("draft") is None, f"{label} produced NO draft", failures)
        assert_cond("**" not in (dn.get("assistantReply") or ""), f"{label} plain-text reply (no **)", failures)

    # Stale draft invalidation test on Session A
    print("=== Stale Draft Invalidation (Session A): 去掉所有失敗訂單，只要成功的出金 ===", flush=True)
    code, r4 = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                        {"message": "去掉所有失敗訂單，只要成功的出金", "locale": "zh-TW"})
    d4 = r4.get("data", {})
    transcript["steps"].append({"step": "turn4_stale_invalidation", "response": r4})
    assert_cond(d4.get("status") == "NEEDS_CLARIFICATION" and d4.get("draft") is None,
                f"Turn 4 invalidated draft (status={d4.get('status')})", failures)
    code_draft, _ = api_call(args.api_base, "GET", f"/api/v1/features/draft/{draft3_id}")
    assert_cond(code_draft == 404, f"Old unconfirmed draft {draft3_id} discarded (HTTP {code_draft})", failures)

    # English turn test (Session C)
    print("=== English Turn (Session C): 7 day withdrawal sum by user ===", flush=True)
    code, sess_c = api_call(args.api_base, "POST", "/api/v1/ai/sessions", {"locale": "en"})
    sid_c = sess_c["data"]["sessionId"]
    code, r_en = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_c}/turns",
                          {"message": "7 day withdrawal total by user", "locale": "en"})
    d_en = r_en.get("data", {})
    transcript["steps"].append({"step": "english_turn", "response": r_en})
    assert_cond(d_en.get("status") == "READY_FOR_DRAFT", f"English turn status={d_en.get('status')}", failures)
    reply_en = d_en.get("assistantReply") or ""
    assert_cond(reply_en.startswith("Draft compiled") and "**" not in reply_en,
                f"English reply is concise plain English: {reply_en[:90]}", failures)
    draft_en_id = (d_en.get("draft") or {}).get("draftId")

    # Reset Session C cleans up unconfirmed draft & doesn't affect Session B
    code, reset_c = api_call(args.api_base, "POST", f"/api/v1/ai/sessions/{sid_c}/reset")
    code_en_draft, _ = api_call(args.api_base, "GET", f"/api/v1/features/draft/{draft_en_id}")
    code_b, get_b = api_call(args.api_base, "GET", f"/api/v1/ai/sessions/{sid_b}")
    assert_cond(reset_c.get("data", {}).get("turnCount") == 0 and code_en_draft == 404,
                f"Reset C cleared turns and discarded draft {draft_en_id}", failures)
    assert_cond(get_b.get("data", {}).get("turnCount") == 4,
                f"Session B isolated from C reset (turns={get_b.get('data', {}).get('turnCount')})", failures)

    # Zero persisted features check
    code, feat_resp = api_call(args.api_base, "GET", "/api/v1/features")
    assert_cond(len(feat_resp.get("data") or []) == 0,
                f"Human confirmation gate intact (persisted features={len(feat_resp.get('data') or [])})", failures)

    transcript["passed"] = len(failures) == 0
    transcript["failures"] = failures
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(transcript, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\nSaved live transcript to {out_path} (passed={transcript['passed']}, failures={len(failures)})", flush=True)
    return 0 if not failures else 1


if __name__ == "__main__":
    sys.exit(main())
