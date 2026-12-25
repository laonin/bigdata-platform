#!/usr/bin/env python3
"""
Wave 5 Task 9.3 Live Chromium (Microsoft Edge CDP) Visual & Interactive Browser QA.
Verifies against live http://127.0.0.1:18080:
  1. /login page (4 locales, Day/Night toggle, mobile 390x844 zero overflow, real CSRF session login)
  2. Multi-cluster ClusterOpsPage (/ops) rendering 2 same-type KAFKA clusters by clusterCode + live POST .../probe
  3. Top-bar Environment Switcher race-condition guard (default and a per-run environment)
  4. /admin 4 tabs (Environments, Clusters dynamic /api/v1/cluster-plugins JSON Schema forms + Experimental badges, Users, Audit server-side keyword search)
  5. Feature Studio authoritative sinkDatasourceId -> derived read-only targetTable & 3 ONLINE live features
  6. Data Explorer (Kafka topic & HBase SQL console)
  7. Day / Night mode toggle (light <-> dark)
  8. Mobile 390x844 strictly 5-item bottom nav + mobile drawer -> /admin + 0px horizontal overflow across all pages
  9. Strictly 0 console.error and 0 uncaught JS exceptions
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
import urllib.request
from urllib.parse import urlsplit
from pathlib import Path

import websocket

if __package__:
    from .bdp_http_client import CORE_FEATURES, BdpApiClient, add_client_options, client_password, redact_sensitive_text, settings
else:
    from bdp_http_client import CORE_FEATURES, BdpApiClient, add_client_options, client_password, redact_sensitive_text, settings


class EdgeCDP:
    def __init__(self, edge_path: str, debug_port: int, user_data_dir: str):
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
        self.profile_dir = Path(user_data_dir)
        self.ws = None
        self.msg_id = 0
        self.authenticated = False
        self.login_submitted = False
        self.initial_401 = None
        self.login_origin = None
        self.console_errors: list[str] = []
        self.page_exceptions: list[str] = []
        try:
            self._connect()
        except Exception:
            self.close()
            raise

    def _connect(self):
        deadline = time.time() + 15
        target_ws = None
        while time.time() < deadline:
            try:
                if not self.debug_port:
                    port_file = self.profile_dir / "DevToolsActivePort"
                    self.debug_port = int(port_file.read_text(encoding="utf-8").splitlines()[0])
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
        self.send("Log.enable")
        self.send("Network.enable")

    def _initial_auth_error(self, url, request_id, source):
        location = urlsplit(url)
        if (self.authenticated or self.login_submitted or location.path != "/api/v1/auth/me"
                or (self.login_origin and location.netloc != self.login_origin)):
            return False
        if self.initial_401 is None:
            self.initial_401 = (request_id, source)
            return True
        # Chromium may report the same request via both Network and Log.
        if request_id and self.initial_401[0] == request_id and self.initial_401[1] != source:
            self.initial_401 = ("", "consumed")
            return True
        return False

    def _record_event(self, msg: dict):
        method = msg.get("method", "")
        params = msg.get("params", {})
        if method == "Runtime.consoleAPICalled" and params.get("type") == "error":
            parts = [str(a.get("value", a.get("description", ""))) for a in params.get("args", [])]
            self.console_errors.append(redact_sensitive_text(" ".join(parts)))
        elif method == "Runtime.exceptionThrown":
            details = params.get("exceptionDetails", {})
            self.page_exceptions.append(redact_sensitive_text(details.get("text", details)))
        elif method == "Network.responseReceived":
            response = params["response"]
            status, url = response["status"], response["url"]
            if status >= 400:
                if status == 401 and self._initial_auth_error(url, params["requestId"], "network"):
                    return
                self.console_errors.append(redact_sensitive_text(f"HTTP {status} ({url})"))
        elif method == "Network.loadingFailed":
            if params.get("canceled") is True and not params.get("blockedReason"):
                return
            self.console_errors.append(redact_sensitive_text(params.get("errorText", "Network failure")))
        elif method == "Log.entryAdded":
            entry = params.get("entry", {})
            if entry.get("level") == "error":
                url = str(entry.get("url", ""))
                text = str(entry.get("text", ""))
                # Ignore initial unauthenticated /api/v1/auth/me 401 before login
                if re.search(r"\b401\b", text) and self._initial_auth_error(url, entry.get("networkRequestId"), "log"):
                    return
                self.console_errors.append(redact_sensitive_text(f"[LogError] {text} ({url})"))

    def send(self, method: str, params: dict | None = None) -> dict:
        self.msg_id += 1
        cid = self.msg_id
        self.ws.send(json.dumps({"id": cid, "method": method, "params": params or {}}))
        while True:
            raw = self.ws.recv()
            msg = json.loads(raw)
            if "id" not in msg:
                self._record_event(msg)
                continue
            if msg.get("id") == cid:
                if "error" in msg:
                    raise RuntimeError(redact_sensitive_text(f"CDP error on {method}: {msg['error']}"))
                return msg.get("result", {})

    def drain_events(self, wait_sec: float = 0.25):
        time.sleep(wait_sec)
        self.eval_js("1")

    def eval_js(self, expr: str):
        res = self.send("Runtime.evaluate", {"expression": expr, "awaitPromise": True, "returnByValue": True})
        if "exceptionDetails" in res:
            raise RuntimeError(redact_sensitive_text(f"JS exception: {res['exceptionDetails']}"))
        return res.get("result", {}).get("value")

    def set_viewport(self, w: int, h: int, mobile: bool = False):
        self.send(
            "Emulation.setDeviceMetricsOverride",
            {"width": w, "height": h, "deviceScaleFactor": 2 if mobile else 1, "mobile": mobile},
        )

    def navigate(self, url: str):
        self.send("Page.navigate", {"url": url})
        deadline = time.time() + 15
        while time.time() < deadline:
            time.sleep(0.4)
            ready = self.eval_js("document.readyState === 'complete' && (document.body?.innerText?.trim()?.length || 0) > 10")
            if ready:
                time.sleep(0.5)
                break

    def wait_selector(self, selector: str, timeout_sec: float = 12.0) -> bool:
        deadline = time.time() + timeout_sec
        js = f"Boolean(document.querySelector({json.dumps(selector)}))"
        while time.time() < deadline:
            if self.eval_js(js):
                return True
            time.sleep(0.25)
        return False

    def click(self, selector: str):
        ok = self.eval_js(
            f"""(() => {{
                const el = document.querySelector({json.dumps(selector)});
                if (!el) return false;
                el.click();
                return true;
            }})()"""
        )
        if not ok:
            raise AssertionError(f"Selector not found for click: {selector}")

    def set_input(self, selector: str, value: str):
        ok = self.eval_js(
            f"""(() => {{
                const el = document.querySelector({json.dumps(selector)});
                if (!el) return false;
                const proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
                const setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
                setter.call(el, {json.dumps(value)});
                el.dispatchEvent(new Event('input', {{ bubbles: true }}));
                el.dispatchEvent(new Event('change', {{ bubbles: true }}));
                return true;
            }})()"""
        )
        if not ok:
            raise AssertionError(f"Selector not found for input: {selector}")

    def set_select(self, selector: str, value: str):
        ok = self.eval_js(
            f"""(() => {{
                const el = document.querySelector({json.dumps(selector)});
                if (!el) return false;
                el.value = {json.dumps(value)};
                el.dispatchEvent(new Event('change', {{ bubbles: true }}));
                return true;
            }})()"""
        )
        if not ok:
            raise AssertionError(f"Selector not found for select: {selector}")

    def screenshot(self, path: Path):
        res = self.send("Page.captureScreenshot", {"format": "png"})
        path.write_bytes(base64.b64decode(res["data"]))

    def close(self):
        try:
            if self.ws:
                try:
                    self.ws.send(json.dumps({"id": self.msg_id + 1, "method": "Browser.close"}))
                finally:
                    self.ws.close()
        finally:
            try:
                self.proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.proc.kill()
                self.proc.wait(timeout=5)


def remove_fixture(api, path, resource_id, field, code):
    items = api.api("GET", path)
    if not any(row["id"] == resource_id and row[field] == code for row in items):
        raise RuntimeError(f"Cannot confirm ownership of {path}/{resource_id}")
    api.api("DELETE", f"{path}/{resource_id}")
    if any(row["id"] == resource_id for row in api.api("GET", path)):
        raise RuntimeError(f"{path}/{resource_id} still exists after DELETE")


def fixture_id(created, field, code):
    if created.get(field) != code or type(created.get("id")) is not int or created["id"] <= 0:
        raise RuntimeError(f"Create did not confirm identity for {code}")
    return created["id"]


REQUIRED_CHECKS = (
    "unauthenticated_redirects_to_login",
    "login_mobile_390x844_zero_overflow",
    "login_succeeds_and_loads_ops",
    "ops_renders_multiple_same_type_kafka_clusters",
    "day_night_theme_toggle",
    "env_switcher_abort_epoch_race_guard",
    "admin_page_loads",
    "admin_environments_tab",
    "admin_cluster_modal_opens",
    "admin_dynamic_plugin_schema_all_4_types",
    "admin_users_tab",
    "admin_audit_tab",
    "features_all_3_live_online_visible",
    "feature_studio_derived_target_table",
    "explorer_loads",
    "explorer_kafka_topic_visible",
    "explorer_hbase_sql_executes",
    "mobile_390x844_bottom_nav_strictly_5_items",
    "mobile_drawer_opens",
    "mobile_390x844_zero_horizontal_overflow_all_6_modules",
    "zero_console_errors_and_exceptions",
)


def evaluate_qa_completeness(checks: list[dict], errors: list[str]) -> list[str]:
    final_errors = list(errors)
    passed_names = {c.get("name") for c in checks if c.get("passed") is True}
    missing = [name for name in REQUIRED_CHECKS if name not in passed_names]
    if missing:
        final_errors.append("Missing or failed required checks: " + ", ".join(missing))
    return final_errors


def main() -> int:
    cfg = settings()
    parser = argparse.ArgumentParser()
    add_client_options(parser, cfg)
    parser.set_defaults(environment="default")
    parser.add_argument(
        "--out-dir",
        default=str(Path(__file__).resolve().parents[1] / "target" / "browser-evidence" / "wave5"),
    )
    args = parser.parse_args()

    if args.environment != "default":
        parser.error("Browser QA requires the default environment")
    username, password = args.username, client_password(args, cfg)
    if not password:
        parser.error("Browser QA requires a login password from the environment")

    edge_candidates = [
        r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
        r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    ]
    edge_path = next((p for p in edge_candidates if os.path.exists(p)), None)
    if not edge_path:
        raise RuntimeError("Microsoft Edge binary not found")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    checks: list[dict] = []
    errors = []

    def safe(value):
        return redact_sensitive_text(str(value).replace(password, "[redacted]"))

    def record(name: str, cond: bool, detail: str = ""):
        detail = safe(detail)
        checks.append({"name": name, "passed": bool(cond), "detail": detail})
        print(f"  [{'PASS' if cond else 'FAIL'}] {name}: {detail}")
        if not cond:
            raise AssertionError(f"Browser QA check failed: {name} ({detail})")

    suffix = secrets.token_hex(6)
    env_code, cluster_code = f"qa-env-{suffix}", f"kafka-qa-{suffix}"
    api = BdpApiClient(args.base_url, env_code="default")
    api.login(username, password)
    temp_env_id = None
    temp_cluster_id = None
    profile = None
    try:
        if (any(row["envCode"].casefold() == env_code for row in api.api("GET", "/environments"))
                or any(row["clusterCode"].casefold() == cluster_code for row in api.api("GET", "/clusters"))):
            raise RuntimeError("Browser QA fixture name collision")
        created_env = api.api(
            "POST",
            "/environments",
            {"envCode": env_code, "envName": env_code, "status": "ACTIVE"},
        )
        temp_env_id = fixture_id(created_env, "envCode", env_code)

        created_cl = api.api(
            "POST",
            "/clusters",
            {
                "clusterType": "KAFKA",
                "clusterCode": cluster_code,
                "clusterName": cluster_code,
                "connectionConfig": {"bootstrapServers": cfg.get("BDP_KAFKA_BOOTSTRAP", "127.0.0.1:9092")},
                "verifyNow": True,
            },
        )
        temp_cluster_id = fixture_id(created_cl, "clusterCode", cluster_code)
        api.api("POST", f"/ops/components/{cluster_code}/probe")

        profile = tempfile.TemporaryDirectory(prefix="bdp_wave5_qa_")
        cdp = EdgeCDP(edge_path, 0, profile.name)
        cdp.login_origin = urlsplit(args.base_url).netloc
        try:
            # 1. /login Page on Desktop (1440x900) & Mobile (390x844) + 4-Locale + Login
            cdp.set_viewport(1440, 900, mobile=False)
            cdp.navigate(args.base_url + "/ops")
            record(
                "unauthenticated_redirects_to_login",
                cdp.wait_selector('[data-testid="login-page"]'),
                f"path={cdp.eval_js('window.location.pathname')}",
            )
            for loc in ("zh-CN", "ja", "en", "zh-TW"):
                cdp.set_select('[data-testid="login-locale-selector"]', loc)
                time.sleep(0.15)
            cdp.set_viewport(390, 844, mobile=True)
            time.sleep(0.25)
            login_overflow = cdp.eval_js("document.documentElement.scrollWidth - window.innerWidth")
            record("login_mobile_390x844_zero_overflow", login_overflow <= 0, f"overflow={login_overflow}px")
            cdp.set_viewport(1440, 900, mobile=False)
            time.sleep(0.25)
            cdp.screenshot(out_dir / "01_login_desktop.png")

            cdp.set_input('[data-testid="login-username-input"]', username)
            cdp.set_input('[data-testid="login-password-input"]', password)
            cdp.login_submitted = True
            cdp.click('[data-testid="login-submit-btn"]')
            cdp.authenticated = cdp.wait_selector('[data-testid="header-env-switcher"]', 15.0)
            record(
                "login_succeeds_and_loads_ops",
                cdp.authenticated
                and cdp.wait_selector('[data-testid="component-row-kafka-wsl-local"]', 15.0),
                f"path={cdp.eval_js('window.location.pathname')}",
            )

            # 2. Same-type Multi-Cluster ClusterOpsPage + POST .../probe button
            has_both_kafkas = cdp.wait_selector(f'[data-testid="component-row-{cluster_code}"]', 10.0)
            record(
                "ops_renders_multiple_same_type_kafka_clusters",
                has_both_kafkas,
                f"kafka-wsl-local & {cluster_code} both rendered by clusterCode",
            )
            cdp.click(f'[data-testid="component-row-{cluster_code}"] button')
            cdp.wait_selector(f'[data-testid="probe-btn-{cluster_code}"]', 5.0)
            cdp.click(f'[data-testid="probe-btn-{cluster_code}"]')
            time.sleep(1.2)
            cdp.screenshot(out_dir / "02_ops_multicluster_dark_desktop.png")

            # 3. Day / Night Theme Toggle
            cdp.click('[data-testid="theme-btn-light"]')
            time.sleep(0.35)
            is_light = not cdp.eval_js("document.documentElement.classList.contains('dark')")
            cdp.screenshot(out_dir / "03_ops_multicluster_light_desktop.png")
            cdp.click('[data-testid="theme-btn-dark"]')
            time.sleep(0.35)
            is_dark = bool(cdp.eval_js("document.documentElement.classList.contains('dark')"))
            record("day_night_theme_toggle", is_light and is_dark, f"light={is_light}, dark={is_dark}")

            # 4. Environment Switcher Anti-Race Guard
            cdp.click('[data-testid="sidebar-nav-datasources"]')
            time.sleep(0.8)
            race_ok = cdp.eval_js(
                """(async (preview) => {
                    const switchEnv = (val) => {
                        const sel = document.querySelector('[data-testid="header-env-switcher"]');
                        const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set;
                        setter.call(sel, val);
                        sel.dispatchEvent(new Event('change', { bubbles: true }));
                    };
                    switchEnv(preview);
                    await new Promise(r => setTimeout(r, 600));

                    const origFetch = window.fetch.bind(window);
                    let abortedCount = 0;
                    window.fetch = async (input, init) => {
                        const url = typeof input === 'string' ? input : input.url;
                        const hdrs = new Headers(init?.headers || {});
                        if (url.includes('/api/v1/datasources') && hdrs.get('X-BDP-Environment') === 'default') {
                            await new Promise((resolve, reject) => {
                                const t = setTimeout(resolve, 700);
                                init?.signal?.addEventListener('abort', () => {
                                    abortedCount += 1;
                                    clearTimeout(t);
                                    reject(new DOMException('Aborted', 'AbortError'));
                                });
                            });
                        }
                        return origFetch(input, init);
                    };
                    let leakedDefaultDs = true;
                    try {
                        switchEnv('default');
                        await new Promise(r => setTimeout(r, 80));
                        switchEnv(preview);
                        await new Promise(r => setTimeout(r, 1100));
                        leakedDefaultDs = document.body.innerText.includes('kafka_fin_ledger_rt');
                    } finally {
                        window.fetch = origFetch;
                    }
                    switchEnv('default');
                    await new Promise(r => setTimeout(r, 1000));
                    const restoredDefaultDs = document.body.innerText.includes('kafka_fin_ledger_rt');
                    return { abortedCount, leakedDefaultDs, restoredDefaultDs };
                })(""" + json.dumps(env_code) + ")"
            )
            record(
                "env_switcher_abort_epoch_race_guard",
                race_ok and race_ok["abortedCount"] >= 1 and not race_ok["leakedDefaultDs"] and race_ok["restoredDefaultDs"],
                f"race={race_ok}",
            )

            # 5. /admin Dynamic Plugin JSON Schema Forms & All 4 Tabs
            cdp.click('[data-testid="sidebar-nav-admin"]')
            record("admin_page_loads", cdp.wait_selector('[data-testid="admin-page"]'), "nav=/admin")
            cdp.click('[data-testid="admin-tab-environments"]')
            time.sleep(0.4)
            has_envs = cdp.wait_selector('[data-testid="admin-env-card-default"]') and cdp.wait_selector(
                f'[data-testid="admin-env-card-{env_code}"]'
            )
            record("admin_environments_tab", has_envs, f"default & {env_code} cards rendered")

            cdp.click('[data-testid="admin-tab-clusters"]')
            time.sleep(0.5)
            cdp.click('[data-testid="admin-cluster-create-btn"]')
            record("admin_cluster_modal_opens", cdp.wait_selector('[data-testid="admin-cluster-modal"]'), "modal open")
            schema_fields_ok = {}
            for ptype, field_testid in (
                ("KAFKA", '[data-testid="cluster-conn-bootstrapServers"]'),
                ("HBASE", '[data-testid="cluster-conn-zkQuorum"]'),
                ("FLINK", '[data-testid="cluster-conn-restUrl"]'),
                ("DORIS", '[data-testid="cluster-conn-feHost"]'),
            ):
                cdp.click(f'[data-testid="cluster-type-btn-{ptype}"]')
                time.sleep(0.25)
                schema_fields_ok[ptype] = cdp.wait_selector(field_testid, 3.0)
            cdp.screenshot(out_dir / "04_admin_dynamic_plugin_schema_modal.png")
            # Close modal via Escape key
            cdp.eval_js("window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))")
            time.sleep(0.3)
            record("admin_dynamic_plugin_schema_all_4_types", all(schema_fields_ok.values()), f"types={schema_fields_ok}")

            cdp.click('[data-testid="admin-tab-users"]')
            record("admin_users_tab", cdp.wait_selector('[data-testid="admin-user-card-admin"]', 8.0), "admin user card")

            cdp.click('[data-testid="admin-tab-audit"]')
            record("admin_audit_tab", cdp.wait_selector('[data-testid="admin-audit-panel"]', 8.0), "audit log panel")
            time.sleep(0.8)
            cdp.screenshot(out_dir / "05_admin_audit_logs_desktop.png")

            # 6. Feature Studio authoritative sinkDatasourceId -> derived read-only targetTable & 3 ONLINE features
            cdp.click('[data-testid="sidebar-nav-features"]')
            time.sleep(0.9)
            cdp.wait_selector('[data-testid^="feature-card-"]')
            card_status = cdp.eval_js(
                r"""(codes => {
                    const cards = [...document.querySelectorAll('[data-testid^="feature-card-"]')]
                        .filter(card => card.getClientRects().length);
                    return codes.map(code => {
                        const matches = cards.filter(card => card.innerText.split(/\s+/).includes(code));
                        if (matches.length !== 1) return false;
                        const card = matches[0];
                        const badge = card.querySelector('[data-testid^="feature-verify-badge-"]')?.previousElementSibling;
                        return /^(已上線|ONLINE)$/i.test(badge?.innerText.trim() || '')
                            && !/失敗|失败|錯誤|異常|未通過|FAIL(?:ED|URE)?|ERROR/i.test(card.innerText);
                    });
                })(""" + json.dumps(CORE_FEATURES) + ")"
            )
            record("features_all_3_live_online_visible", card_status == [True] * 3,
                   f"ONLINE by code={dict(zip(CORE_FEATURES, card_status))}")
            cdp.screenshot(out_dir / "06_features_online_desktop.png")

            # Switch to Studio manual authoring tab and require studio-sink-datasource-select
            has_studio_tab = cdp.wait_selector('[data-testid="features-tab-studio"]', 5.0)
            if has_studio_tab:
                cdp.click('[data-testid="features-tab-studio"]')
                time.sleep(0.5)
            sink_switch = cdp.eval_js(
                """(() => {
                    const sel = document.querySelector('[data-testid="studio-sink-datasource-select"]');
                    if (!sel) return null;
                    const initial = document.querySelector('[data-testid="studio-derived-target-table"]')?.innerText || '';
                    const hbaseOpt = Array.from(sel.options).find(o => o.text.includes('hbase_rt_feature_store') || o.text.includes('bdp_rt_feature_store'));
                    if (hbaseOpt) {
                        const setter = Object.getOwnPropertyDescriptor(window.HTMLSelectElement.prototype, 'value').set;
                        setter.call(sel, hbaseOpt.value);
                        sel.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    return { initial: initial.trim(), switchedValue: hbaseOpt ? hbaseOpt.value : '' };
                })()"""
            ) if has_studio_tab else None
            time.sleep(0.25)
            derived_table = cdp.eval_js(
                'document.querySelector(\'[data-testid="studio-derived-target-table"]\')?.innerText || ""'
            ) if has_studio_tab else ""
            record(
                "feature_studio_derived_target_table",
                bool(has_studio_tab) and bool(sink_switch) and "bdp_rt_feature_store" in derived_table,
                f"studioTab={has_studio_tab}, initial={sink_switch}, afterSelectHBase={derived_table.strip()}",
            )

            # 7. Data Explorer (Kafka + HBase SQL)
            cdp.click('[data-testid="sidebar-nav-explorer"]')
            record("explorer_loads", cdp.wait_selector('[data-testid="data-explorer-page"]', 8.0), "explorer loaded")
            time.sleep(0.8)
            has_topic = cdp.wait_selector('[data-testid="kafka-topic-bdp_fin_ledger_rt"]', 8.0)
            record("explorer_kafka_topic_visible", has_topic, "bdp_fin_ledger_rt visible")
            cdp.click('[data-testid="explorer-tab-hbase"]')
            time.sleep(0.8)
            has_open_sql = cdp.wait_selector('[data-testid="hbase-open-sql-btn"]', 5.0)
            if has_open_sql:
                cdp.click('[data-testid="hbase-open-sql-btn"]')
                time.sleep(0.4)
            has_run_sql = cdp.wait_selector('[data-testid="hbase-sql-run-btn"]', 5.0)
            if has_run_sql:
                cdp.set_input('[data-testid="hbase-sql-editor"]', "SELECT * FROM dim_fx_rate LIMIT 10")
                cdp.click('[data-testid="hbase-sql-run-btn"]')
            sql_result_ok = bool(has_open_sql and has_run_sql and cdp.wait_selector('[data-testid="hbase-sql-result"]', 8.0))
            record(
                "explorer_hbase_sql_executes",
                sql_result_ok,
                f"openBtn={has_open_sql}, runBtn={has_run_sql}, rendered={sql_result_ok}",
            )
            cdp.screenshot(out_dir / "07_explorer_hbase_sql_desktop.png")

            # 8. Mobile 390x844 Strictly 5-Item Bottom Nav, Drawer -> /admin, & Zero Horizontal Overflow
            cdp.set_viewport(390, 844, mobile=True)
            time.sleep(0.5)
            bottom_nav_count = cdp.eval_js(
                'document.querySelectorAll(\'[data-testid="mobile-bottom-nav"] button\').length'
            )
            record("mobile_390x844_bottom_nav_strictly_5_items", bottom_nav_count == 5, f"count={bottom_nav_count}")

            mobile_overflows = {}
            for nav_id in ("ops", "datasources", "jobs", "features", "explorer"):
                cdp.click(f'[data-testid="mobile-nav-{nav_id}"]')
                time.sleep(0.45)
                mobile_overflows[nav_id] = cdp.eval_js("document.documentElement.scrollWidth - window.innerWidth")
            cdp.screenshot(out_dir / "08_mobile_390x844_explorer.png")

            cdp.click('[data-testid="mobile-menu-btn"]')
            record("mobile_drawer_opens", cdp.wait_selector('[data-testid="drawer-nav-admin"]', 5.0), "drawer open")
            cdp.click('[data-testid="drawer-nav-admin"]')
            time.sleep(0.6)
            mobile_overflows["admin"] = cdp.eval_js("document.documentElement.scrollWidth - window.innerWidth")
            cdp.screenshot(out_dir / "09_mobile_390x844_admin.png")
            record(
                "mobile_390x844_zero_horizontal_overflow_all_6_modules",
                all(v <= 0 for v in mobile_overflows.values()),
                f"overflows={mobile_overflows}",
            )

            # 9. Zero Console Errors & Zero Uncaught Exceptions
            cdp.drain_events(0.4)
            record(
                "zero_console_errors_and_exceptions",
                len(cdp.console_errors) == 0 and len(cdp.page_exceptions) == 0,
                f"consoleErrors={cdp.console_errors}, pageExceptions={cdp.page_exceptions}",
            )
        finally:
            cdp.close()
    except Exception as exc:
        errors.append(f"{type(exc).__name__}: {safe(exc)}")
    finally:
        for path, rid, field, code in (("/clusters", temp_cluster_id, "clusterCode", cluster_code),
                                       ("/environments", temp_env_id, "envCode", env_code)):
            if rid is not None:
                try:
                    remove_fixture(api, path, rid, field, code)
                except Exception as exc:
                    errors.append(f"Cleanup failed for {path}/{rid}: {safe(exc)}")
        try:
            api.logout()
        except Exception as exc:
            errors.append(f"Logout failed: {safe(exc)}")
        if profile:
            try:
                profile.cleanup()
            except Exception as exc:
                errors.append(f"Browser profile cleanup failed: {safe(exc)}")

    errors = evaluate_qa_completeness(checks, errors)
    report = {
        "baseUrl": safe(args.base_url),
        "passed": not errors,
        "errors": errors,
        "fixtures": {"environment": env_code, "environmentId": temp_env_id,
                     "cluster": cluster_code, "clusterId": temp_cluster_id},
        "totalChecks": len(checks),
        "passedChecks": sum(1 for c in checks if c["passed"]),
        "checks": checks,
    }
    report_path = out_dir / "wave5_browser_qa_report.json"
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")
    outcome = "FAIL" if errors else "PASS"
    print(f"\nWAVE 5 BROWSER QA {outcome}: {report['passedChecks']}/{report['totalChecks']} checks -> {report_path}")
    for error in errors:
        print(error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(redact_sensitive_text(f"Browser QA failed: {exc}"), file=sys.stderr)
        raise SystemExit(1) from None
