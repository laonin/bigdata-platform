#!/usr/bin/env python3
"""
Isolated End-to-End Verification for production-ai-history-knowledge
Runs ONLY against isolated loopback test ports (default 127.0.0.1:18280 & 18281, H2 sandbox).
NEVER touches production DB, 18080/18181/18480/18481/18580/18581, or Flink.
All confirm actions in browser verification are intercepted and mocked (0 real confirms).
"""
import argparse
import base64
import http.cookiejar
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

try:
    import websocket  # websocket-client
except ImportError:
    websocket = None


def build_opener():
    cj = http.cookiejar.CookieJar()
    return urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj)), cj


def api_req(opener, base_url, method, path, body=None, headers=None, timeout=120):
    data = json.dumps(body).encode("utf-8") if body is not None else None
    req_headers = {"Accept": "application/json"}
    if data is not None:
        req_headers["Content-Type"] = "application/json"
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(f"{base_url}{path}", data=data, headers=req_headers, method=method)
    try:
        with opener.open(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            parsed = json.loads(raw) if raw else {}
            if isinstance(parsed, dict) and "data" in parsed and "code" in parsed:
                return resp.status, parsed["data"]
            return resp.status, parsed
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw)
        except Exception:
            parsed = {"raw": raw}
        return e.code, parsed


def run_backend_live_ollama_checks(api_base):
    results = []

    def check(name, cond, detail=""):
        results.append({"name": name, "passed": bool(cond), "detail": detail})
        status_str = "PASS" if cond else "FAIL"
        print(f"  [{status_str}] {name}: {detail}")

    opener_a, cj_a = build_opener()
    opener_b, cj_b = build_opener()
    opener_anon, _ = build_opener()

    # 1. Status check
    code, st = api_req(opener_a, api_base, "GET", "/api/v1/ai/status")
    check("ai_status_ready",
          code == 200 and st.get("reachable") and st.get("modelAvailable")
          and st.get("modelName") == "qwen3.5:4b"
          and st.get("skillVersion") == "bdp-feature-dev@1.1.0"
          and st.get("maxTurnsPerSession") == 0,
          f"code={code}, model={st.get('modelName')}, skill={st.get('skillVersion')}, maxTurns={st.get('maxTurnsPerSession')}")

    # 2. Empty ops check (H2 sandbox has seed=false)
    code, comps = api_req(opener_a, api_base, "GET", "/api/v1/ops/components")
    check("sandbox_ops_components_empty", code == 200 and isinstance(comps, list) and len(comps) == 0,
          f"code={code}, len={len(comps) if isinstance(comps, list) else -1}")

    # 3. Knowledge base API & idempotent rebuild
    code, kb_list = api_req(opener_a, api_base, "GET", "/api/v1/knowledge/features")
    check("kb_list_endpoint_ok", code == 200 and isinstance(kb_list, list), f"code={code}, count={len(kb_list) if isinstance(kb_list, list) else -1}")
    code, kb_rb = api_req(opener_a, api_base, "POST", "/api/v1/knowledge/features/rebuild", {})
    check("kb_rebuild_endpoint_ok", code == 200 and "upsertedCount" in kb_rb, f"code={code}, resp={kb_rb}")

    # 4. Real Ollama Multi-Turn with Owner A cookie
    code, sess_a = api_req(opener_a, api_base, "POST", "/api/v1/ai/sessions", {"locale": "zh-TW"})
    sid_a = sess_a.get("sessionId")
    owner_cookie_present = any(c.name == "BDP_AI_OWNER" for c in cj_a)
    check("owner_a_session_and_cookie", code == 200 and bool(sid_a) and owner_cookie_present,
          f"sessionId={sid_a}, hasCookie={owner_cookie_present}")

    # Turn 1: 7d withdrawal by user
    code, t1 = api_req(opener_a, api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                       {"message": "近7天按用戶出金金額", "locale": "zh-TW"})
    check("ollama_turn1_7d_withdraw",
          code == 200 and t1.get("status") == "READY_FOR_DRAFT" and t1.get("draft") is not None,
          f"status={t1.get('status')}, latency={t1.get('latencyMs')}ms")

    # Turn 2: add USD FX + channel
    code, t2 = api_req(opener_a, api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                       {"message": "換算USD關聯既有匯率表、增加渠道分組", "locale": "zh-TW"})
    t2_dims = (t2.get("structuredIntent") or {}).get("dimensions") or []
    t2_fx = (t2.get("structuredIntent") or {}).get("useFxConversion")
    check("ollama_turn2_usd_channel",
          code == 200 and t2.get("status") == "READY_FOR_DRAFT"
          and "user_id" in t2_dims and "channel" in t2_dims and t2_fx is True,
          f"status={t2.get('status')}, dims={t2_dims}, fx={t2_fx}, latency={t2.get('latencyMs')}ms")

    # Turn 3: change to 30d preserving dimensions & USD
    code, t3 = api_req(opener_a, api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                       {"message": "改30天保留維度", "locale": "zh-TW"})
    t3_intent = t3.get("structuredIntent") or {}
    t3_dims = t3_intent.get("dimensions") or []
    t3_draft = t3.get("draft") or {}
    check("ollama_turn3_30d_preserve",
          code == 200 and t3.get("status") == "READY_FOR_DRAFT"
          and t3_intent.get("windowValue") == 30
          and "user_id" in t3_dims and "channel" in t3_dims
          and t3_intent.get("useFxConversion") is True,
          f"status={t3.get('status')}, win={t3_intent.get('windowValue')}, dims={t3_dims}, fx={t3_intent.get('useFxConversion')}")

    # Turn 4: Knowledge base question (must answer KNOWLEDGE_ANSWER with draft=None, no hallucination)
    code, t4 = api_req(opener_a, api_base, "POST", f"/api/v1/ai/sessions/{sid_a}/turns",
                       {"message": "目前有哪些已上線特徵？", "locale": "zh-TW"})
    check("kb_question_no_hallucination",
          code == 200 and t4.get("status") == "KNOWLEDGE_ANSWER" and t4.get("draft") is None,
          f"status={t4.get('status')}, reply={str(t4.get('assistantReply'))[:80]}")

    # 5. Persisted draft pre-flight validation
    if t3_draft.get("groovyScript"):
        code, val = api_req(opener_a, api_base, "POST", "/api/v1/features/validate",
                            {"groovyScript": t3_draft["groovyScript"], "pythonScript": t3_draft.get("pythonScript", "")})
        check("persisted_draft_ast_preflight", code == 200 and val.get("valid") is True,
              f"code={code}, valid={val.get('valid')}")

    # 6. Non-destructive new conversation + session list persistence
    code, sess_a2 = api_req(opener_a, api_base, "POST", "/api/v1/ai/sessions", {"locale": "zh-TW"})
    sid_a2 = sess_a2.get("sessionId")
    code, list_a = api_req(opener_a, api_base, "GET", "/api/v1/ai/sessions")
    ids_a = [s.get("sessionId") for s in list_a] if isinstance(list_a, list) else []
    check("non_destructive_new_session_preserves_history",
          code == 200 and sid_a in ids_a and sid_a2 in ids_a,
          f"count={len(ids_a)}, hasOld={sid_a in ids_a}, hasNew={sid_a2 in ids_a}")

    code, reload_a = api_req(opener_a, api_base, "GET", f"/api/v1/ai/sessions/{sid_a}")
    check("session_reload_returns_all_4_turns",
          code == 200 and len(reload_a.get("turns", [])) == 4,
          f"turns={len(reload_a.get('turns', []))}")

    # 7. Cross-owner isolation (Owner B & forged forwarded headers -> 403)
    api_req(opener_b, api_base, "POST", "/api/v1/ai/sessions", {"locale": "en"})
    code_b_read, _ = api_req(opener_b, api_base, "GET", f"/api/v1/ai/sessions/{sid_a}")
    code_b_list, list_b = api_req(opener_b, api_base, "GET", "/api/v1/ai/sessions")
    ids_b = [s.get("sessionId") for s in list_b] if isinstance(list_b, list) else []
    code_forged, _ = api_req(opener_anon, api_base, "GET", f"/api/v1/ai/sessions/{sid_a}",
                             headers={"X-Forwarded-User": "admin", "Tailscale-User-Login": "victim@example.com"})
    check("owner_cookie_isolation_403",
          code_b_read == 403 and sid_a not in ids_b and code_forged == 403,
          f"ownerBRead={code_b_read}, leakedInB={sid_a in ids_b}, forgedHeader={code_forged}")

    return results


class EdgeCDP:
    def __init__(self, edge_path, debug_port, user_data_dir):
        self.proc = subprocess.Popen(
            [
                edge_path,
                "--headless=new",
                "--disable-gpu",
                "--no-first-run",
                "--no-default-browser-check",
                f"--remote-debugging-port={debug_port}",
                f"--user-data-dir={user_data_dir}",
                "about:blank",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        self.debug_port = debug_port
        self.ws = None
        self.msg_id = 0
        self._connect()

    def _connect(self):
        deadline = time.time() + 15
        target_ws = None
        while time.time() < deadline:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{self.debug_port}/json", timeout=2) as r:
                    tabs = json.loads(r.read().decode("utf-8"))
                    for t in tabs:
                        if t.get("type") == "page" and t.get("webSocketDebuggerUrl"):
                            target_ws = t["webSocketDebuggerUrl"]
                            break
                    if target_ws:
                        break
            except Exception:
                time.sleep(0.3)
        if not target_ws:
            raise RuntimeError("Edge CDP target not reachable")
        self.ws = websocket.create_connection(target_ws, timeout=30)
        self.send("Page.enable")
        self.send("Runtime.enable")
        self.send("Network.enable")

    def send(self, method, params=None):
        self.msg_id += 1
        cid = self.msg_id
        self.ws.send(json.dumps({"id": cid, "method": method, "params": params or {}}))
        while True:
            raw = self.ws.recv()
            msg = json.loads(raw)
            if msg.get("id") == cid:
                if "error" in msg:
                    raise RuntimeError(f"CDP error on {method}: {msg['error']}")
                return msg.get("result", {})

    def eval_js(self, expr):
        res = self.send("Runtime.evaluate", {"expression": expr, "awaitPromise": True, "returnByValue": True})
        if "exceptionDetails" in res:
            raise RuntimeError(f"JS exception: {res['exceptionDetails']}")
        return res.get("result", {}).get("value")

    def set_viewport(self, w, h, mobile=False):
        self.send("Emulation.setDeviceMetricsOverride", {
            "width": w, "height": h, "deviceScaleFactor": 2 if mobile else 1, "mobile": mobile
        })

    def navigate(self, url):
        self.send("Page.navigate", {"url": url})
        deadline = time.time() + 12
        while time.time() < deadline:
            time.sleep(0.5)
            txt = self.eval_js("document.body ? document.body.innerText.trim().length : 0")
            if txt and txt > 20:
                time.sleep(0.8)
                break

    def screenshot(self, path):
        res = self.send("Page.captureScreenshot", {"format": "png"})
        Path(path).write_bytes(base64.b64decode(res["data"]))

    def close(self):
        try:
            if self.ws:
                self.ws.close()
        except Exception:
            pass
        try:
            self.proc.terminate()
            self.proc.wait(timeout=5)
        except Exception:
            pass


def run_browser_checks(ui_base, out_dir):
    results = []

    def check(name, cond, detail=""):
        results.append({"name": name, "passed": bool(cond), "detail": detail})
        status_str = "PASS" if cond else "FAIL"
        print(f"  [{status_str}] {name}: {detail}")

    if websocket is None:
        check("websocket_client_available", False, "websocket-client not installed")
        return results

    edge_candidates = [
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    ]
    edge_path = next((p for p in edge_candidates if os.path.exists(p)), None)
    if not edge_path:
        check("edge_binary_found", False, "msedge.exe not found")
        return results

    out = Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    tmp_profile = tempfile.mkdtemp(prefix="bdp_edge_live_")
    cdp = EdgeCDP(edge_path, 19292, tmp_profile)
    try:
        # 1. Desktop 1440x900 — Empty Ops page must NOT show "0 / 4", must show "尚未設定組件實例" / "未設定"
        cdp.set_viewport(1440, 900, mobile=False)
        cdp.navigate(ui_base)
        time.sleep(1.2)
        ops_text = cdp.eval_js("document.body.innerText")
        check("empty_ops_not_showing_0_of_4",
              "0 / 4" not in ops_text and ("未設定" in ops_text or "尚未設定" in ops_text),
              f"hasUnconfigured={'未設定' in ops_text or '尚未設定' in ops_text}, has0of4={'0 / 4' in ops_text}")
        cdp.screenshot(out / "ops-empty-1440.png")

        # 2. Switch to Features -> AI Dialogue on mobile 390x844 and check above-the-fold input + 0 horizontal overflow
        cdp.set_viewport(390, 844, mobile=True)
        time.sleep(0.6)
        cdp.eval_js("""
          (() => {
            const btn = document.querySelector('[data-testid="mobile-nav-features"]')
              || document.querySelector('[data-testid="nav-features"]')
              || Array.from(document.querySelectorAll('nav button')).slice(-1)[0];
            if (btn) btn.click();
          })()
        """)
        time.sleep(0.8)
        cdp.eval_js("document.querySelector('[data-testid=\"features-tab-ai\"]')?.click()")
        time.sleep(1.2)
        geom = cdp.eval_js("""
          (() => {
            const inp = document.querySelector('[data-testid="ai-input"]');
            const send = document.querySelector('[data-testid="ai-send-btn"]');
            const nav = document.querySelector('nav.fixed');
            return {
              overflow: document.documentElement.scrollWidth - window.innerWidth,
              inpRect: inp ? inp.getBoundingClientRect().toJSON() : null,
              sendRect: send ? send.getBoundingClientRect().toJSON() : null,
              navTop: nav ? nav.getBoundingClientRect().top : 844,
            };
          })()
        """)
        above_fold = (
            geom and geom["inpRect"] and geom["sendRect"]
            and geom["inpRect"]["bottom"] <= geom["navTop"]
            and geom["sendRect"]["bottom"] <= geom["navTop"]
            and geom["overflow"] <= 1
        )
        check("mobile_390_ai_above_fold_and_no_overflow", above_fold, f"geom={geom}")
        cdp.screenshot(out / "ai-initial-390.png")

        # 3. Send a real Ollama turn in browser (via UI input + send button)
        cdp.eval_js("""
          (() => {
            const el = document.querySelector('[data-testid="ai-input"]');
            const setter = Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value').set;
            setter.call(el, '近7天按用戶出金金額');
            el.dispatchEvent(new Event('input', { bubbles: true }));
          })()
        """)
        time.sleep(0.2)
        cdp.eval_js("document.querySelector('[data-testid=\"ai-send-btn\"]')?.click()")
        # Wait for turn-1 to appear (real Ollama)
        turn_ok = False
        for _ in range(45):
            time.sleep(1.0)
            has_t1 = cdp.eval_js("Boolean(document.querySelector('[data-testid=\"ai-turn-1\"]') && document.querySelector('[data-testid=\"ai-draft-review-panel\"]'))")
            if has_t1:
                turn_ok = True
                break
        check("browser_real_ollama_turn_and_draft", turn_ok, f"turn1AndDraftRendered={turn_ok}")
        cdp.screenshot(out / "ai-turn1-390.png")

        # 4. Reload browser & verify automatic history + draft restore via cookie + MySQL/H2!
        cdp.navigate(ui_base)
        time.sleep(0.8)
        cdp.eval_js("""
          (() => {
            const btn = document.querySelector('[data-testid="mobile-nav-features"]')
              || document.querySelector('[data-testid="nav-features"]')
              || Array.from(document.querySelectorAll('nav button')).slice(-1)[0];
            if (btn) btn.click();
          })()
        """)
        time.sleep(0.6)
        cdp.eval_js("document.querySelector('[data-testid=\"features-tab-ai\"]')?.click()")
        time.sleep(1.4)
        restored = cdp.eval_js("""
          (() => ({
            hasTurn1: Boolean(document.querySelector('[data-testid="ai-turn-1"]')),
            hasDraft: Boolean(document.querySelector('[data-testid="ai-draft-review-panel"]')),
            text: document.querySelector('[data-testid="ai-turn-1"]')?.innerText || ''
          }))()
        """)
        check("browser_reload_auto_restores_history_and_draft",
              bool(restored and restored["hasTurn1"] and restored["hasDraft"]),
              f"restored={restored}")

        # 5. Click New Chat -> clears active thread, then open History Drawer -> y=0 full height & old session still exists!
        cdp.eval_js("document.querySelector('[data-testid=\"ai-new-chat-btn\"]')?.click()")
        time.sleep(0.8)
        after_new = cdp.eval_js("Boolean(document.querySelector('[data-testid=\"ai-turn-1\"]'))")
        cdp.eval_js("document.querySelector('[data-testid=\"ai-history-btn\"]')?.click()")
        time.sleep(0.6)
        drawer_info = cdp.eval_js("""
          (() => {
            const d = document.querySelector('[data-testid="ai-history-drawer"]');
            const items = Array.from(document.querySelectorAll('[data-testid^="ai-history-item-"]'));
            return {
              exists: Boolean(d),
              top: d ? d.getBoundingClientRect().top : -1,
              height: d ? d.getBoundingClientRect().height : 0,
              itemCount: items.length,
              titles: items.map(i => i.innerText.replace(/\\n/g, ' | '))
            };
          })()
        """)
        check("non_destructive_new_chat_and_history_drawer_390",
              not after_new and drawer_info["exists"] and drawer_info["top"] == 0 and drawer_info["itemCount"] >= 2,
              f"afterNewHasTurn1={after_new}, drawer={drawer_info}")
        cdp.screenshot(out / "ai-history-drawer-390.png")

        # Click the old session containing '近7天按用戶出金金額' to switch back & restore turns!
        cdp.eval_js("""
          (() => {
            const items = Array.from(document.querySelectorAll('[data-testid^="ai-history-item-"]'));
            const target = items.find(i => i.innerText.includes('近7天')) || items[items.length - 1];
            if (target) target.click();
          })()
        """)
        time.sleep(1.0)
        switched_back = cdp.eval_js("Boolean(document.querySelector('[data-testid=\"ai-turn-1\"]'))")
        check("history_switch_restores_previous_conversation", switched_back, f"switchedBack={switched_back}")

        # 6. Feature Knowledge Base tab on mobile 390x844 + 4-language switch
        cdp.eval_js("document.querySelector('[data-testid=\"features-tab-knowledge\"]')?.click()")
        time.sleep(0.8)
        kb_geom = cdp.eval_js("""
          (() => ({
            hasPanel: Boolean(document.querySelector('[data-testid="feature-knowledge-panel"]')),
            hasSearch: Boolean(document.querySelector('[data-testid="kb-search-input"]')),
            hasRebuild: Boolean(document.querySelector('[data-testid="kb-rebuild-btn"]')),
            overflow: document.documentElement.scrollWidth - window.innerWidth
          }))()
        """)
        check("kb_tab_mobile_390_no_overflow",
              kb_geom["hasPanel"] and kb_geom["hasSearch"] and kb_geom["hasRebuild"] and kb_geom["overflow"] <= 1,
              f"kb_geom={kb_geom}")
        cdp.screenshot(out / "kb-tab-390.png")

        # 7. Responsive overflow check across 320, 390, 430, 768, 1440
        overflows = {}
        for vw, vh, mob in [(320, 568, True), (390, 844, True), (430, 932, True), (768, 1024, False), (1440, 900, False)]:
            cdp.set_viewport(vw, vh, mobile=mob)
            time.sleep(0.3)
            overflows[f"{vw}x{vh}"] = cdp.eval_js("document.documentElement.scrollWidth - window.innerWidth")
        check("zero_horizontal_overflow_all_viewports",
              all(v <= 1 for v in overflows.values()),
              f"overflows={overflows}")

        # 8. Four-language switching (zh-TW, zh-CN, ja, en) on Desktop 1440x900
        cdp.set_viewport(1440, 900, mobile=False)
        time.sleep(0.3)
        locale_texts = {}
        for loc in ["zh-CN", "ja", "en", "zh-TW"]:
            cdp.eval_js(f"""
              (() => {{
                const sel = document.querySelector('[data-testid="locale-selector"]');
                if (sel) {{
                  sel.value = '{loc}';
                  sel.dispatchEvent(new Event('change', {{ bubbles: true }}));
                }}
              }})()
            """)
            time.sleep(0.35)
            locale_texts[loc] = cdp.eval_js("document.querySelector('[data-testid=\"features-tab-knowledge\"]')?.innerText || ''")
        check("four_locale_switch_kb_tab",
              locale_texts.get("zh-TW") == "特徵知識庫"
              and locale_texts.get("zh-CN") == "特征知识库"
              and locale_texts.get("ja") == "特徴量ナレッジ"
              and locale_texts.get("en") == "Knowledge Base",
              f"locales={locale_texts}")
        cdp.screenshot(out / "kb-tab-1440.png")

        # 9. Purely Mocked Confirm Flow (Intercept window.fetch so ZERO real POST /confirm hits backend!)
        cdp.eval_js("document.querySelector('[data-testid=\"features-tab-ai\"]')?.click()")
        time.sleep(0.6)
        mock_res = cdp.eval_js("""
          (async () => {
            window.__mockConfirmCalled = 0;
            const origFetch = window.fetch.bind(window);
            window.fetch = async (url, init) => {
              if (typeof url === 'string' && url.includes('/confirm')) {
                window.__mockConfirmCalled += 1;
                return new Response(JSON.stringify({
                  id: 9999,
                  featureCode: 'mock_verified_feat',
                  featureName: 'Mocked Feature',
                  version: 1,
                  status: 1,
                  backfillStatus: 'READY',
                  dimensions: ['user_id'],
                  metricType: 'SUM'
                }), { status: 200, headers: { 'Content-Type': 'application/json' } });
              }
              return origFetch(url, init);
            };
            const btn = document.querySelector('[data-testid="ai-confirm-btn"]');
            if (!btn) return { found: false, called: 0 };
            btn.click();
            await new Promise(r => setTimeout(r, 700));
            window.fetch = origFetch;
            return { found: true, called: window.__mockConfirmCalled };
          })()
        """)
        check("mocked_confirm_flow_zero_real_write",
              bool(mock_res and mock_res.get("found") and mock_res.get("called") == 1),
              f"mock={mock_res}")

    finally:
        cdp.close()

    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--api-base", default="http://127.0.0.1:18280")
    parser.add_argument("--ui-base", default="http://127.0.0.1:18281")
    parser.add_argument("--report-dir", default="platform-ui/verification-report-live")
    args = parser.parse_args()

    print("=== 1. Backend Live Ollama, Cookie Isolation, Persistence & KB Checks ===")
    backend_res = run_backend_live_ollama_checks(args.api_base)

    print("\n=== 2. Headless Edge CDP Browser Checks (dist-live) ===")
    browser_res = run_browser_checks(args.ui_base, args.report_dir)

    all_res = backend_res + browser_res
    passed = sum(1 for r in all_res if r["passed"])
    total = len(all_res)

    report = {
        "apiBase": args.api_base,
        "uiBase": args.ui_base,
        "passed": passed,
        "total": total,
        "backendChecks": backend_res,
        "browserChecks": browser_res,
    }
    Path(args.report_dir).mkdir(parents=True, exist_ok=True)
    report_path = Path(args.report_dir) / "verification_report.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"\nSUMMARY: {passed}/{total} PASSED — report saved to {report_path}")
    sys.exit(0 if passed == total else 1)


if __name__ == "__main__":
    main()
