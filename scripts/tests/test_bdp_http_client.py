import argparse
import hashlib
import io
import json
import os
import tempfile
import threading
import unittest
import zipfile
from contextlib import ExitStack, redirect_stderr, redirect_stdout
from pathlib import Path
from http.cookies import SimpleCookie
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from subprocess import CompletedProcess
from unittest.mock import patch

from scripts import e2e_live_acceptance, live_readonly_verify, ui_wave5_browser_qa
from scripts.bdp_http_client import CORE_FEATURES, BdpApiClient, add_client_options, client_password, redact_sensitive_text


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def reply(self, status, data=None, cookies=(), code="OK", message="ok"):
        self.send_response(status)
        for cookie in cookies:
            self.send_header("Set-Cookie", cookie + "; Path=/")
        self.send_header("Content-Type", "application/json")
        self.send_header("X-Test", "test")
        self.end_headers()
        self.wfile.write(json.dumps(dict(code=code, message=message, data=data)).encode())

    def handle_api(self):
        path = self.path.removeprefix("/api/v1")
        headers = self.headers
        env = headers.get("X-BDP-Environment")
        token = headers.get("X-XSRF-TOKEN")
        cookies = SimpleCookie(headers.get("Cookie", ""))
        session = cookies["SESSION"].value if "SESSION" in cookies else ""
        logged_in = session == "active"
        expected = "rotated" if logged_in else "initial"
        self.server.calls.append((self.command, path, env, token))
        body = json.loads(self.rfile.read(int(headers.get("Content-Length", 0))) or b"null")
        if not env:
            return self.reply(400, code="ENV_REQUIRED")
        if path == "/auth/me":
            if env == "disabled":
                return self.reply(200, {"authEnabled": False, "username": "dev-admin"})
            if not logged_in:
                return self.reply(401, code="UNAUTHORIZED")
            return self.reply(200, {"username": "alice", "authEnabled": True})
        if path == "/auth/csrf":
            return self.reply(200, cookies=["XSRF-TOKEN=initial"])
        if self.command != "GET" and env != "disabled":
            if token != expected or "XSRF-TOKEN" not in cookies or cookies["XSRF-TOKEN"].value != expected:
                return self.reply(403, code="FORBIDDEN", message="Invalid CSRF")
        if path == "/auth/login":
            if body != {"username": "alice", "password": "test-only"}:
                return self.reply(401, code="BAD_LOGIN", message="Denied " + body["password"])
            if env == "unrotated":
                return self.reply(200, {"username": "alice", "authEnabled": True})
            return self.reply(200, {"username": "alice", "authEnabled": True},
                              ["SESSION=active; HttpOnly", "XSRF-TOKEN=rotated"])
        if not logged_in and env != "disabled":
            return self.reply(401, code="UNAUTHORIZED")
        if path == "/auth/logout":
            return self.reply(200, cookies=["SESSION=; Max-Age=0", "XSRF-TOKEN=after-logout"])
        if path == "/error":
            return self.reply(409, code="CONFLICT", message="Conflict " + body["secretConfig"]["key"])
        if path == "/ops/components":
            return self.reply(200, [dict(componentType=kind, instanceCode=kind.lower(), status="UP")
                                    for kind in ("KAFKA", "HBASE", "FLINK", "DORIS")])
        if path == "/features":
            items = []
            for entry in self.server.features:
                code, status = entry[0], entry[1]
                stage = entry[2] if len(entry) > 2 else ("ONLINE" if status == 1 else "PENDING_LOAD")
                items.append(dict(id=9, status=status, lifecycleStage=stage, dimensions=["user_id"],
                                  featureCode=code, windowType="LIFETIME", metricType="SUM"))
            return self.reply(200, items)
        if path == "/features/9/query-value" and body == {"dimensions": {"user_id": "U1001"}}:
            return self.reply(200, {"found": True, "totalVal": 15})
        return self.reply(200, {"environment": env, "extra": headers.get("X-Extra"), "body": body})

    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = handle_api


class ClientTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        cls.server = server
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        cls.addClassCleanup(server.server_close)
        cls.addClassCleanup(thread.join)
        cls.addClassCleanup(server.shutdown)
        cls.url = f"http://127.0.0.1:{server.server_port}"

    def setUp(self):
        self.server.calls = []
        self.server.features = [("demo", 1)]
        self.client = BdpApiClient(self.url, "default")

    def test_login_rotation_environment_and_logout(self):
        client = self.client
        self.assertEqual(client.login("alice", "test-only")["username"], "alice")
        self.assertEqual(self.server.calls, [
            ("GET", "/auth/me", "default", None), ("GET", "/auth/csrf", "default", None),
            ("POST", "/auth/login", "default", "initial")])
        self.assertEqual(client.csrf_token, "rotated")
        for verb in ("GET", "POST", "PUT", "PATCH", "DELETE"):
            status, response, headers = client.request(verb, "/api/v1/echo", env_code="stage",
                                                       expected_status={200, 201}, extra_headers={"X-Extra": "ok"})
            self.assertEqual((status, headers["X-Test"]), (200, "test"))
            self.assertEqual(response["data"], {"environment": "stage", "extra": "ok", "body": None})
            self.assertEqual(self.server.calls[-1], (verb, "/echo", "stage", "rotated"))
        client.logout()
        self.assertEqual(self.server.calls[-1], ("POST", "/auth/logout", "default", "rotated"))
        self.assertEqual(client.csrf_token, "after-logout")
        client.request("GET", "/api/v1/auth/me", expected_status=401)

    def test_missing_and_expired_token(self):
        self.client.login("alice", "test-only")
        for options in ({"include_csrf": False}, {"extra_headers": {"X-XSRF-TOKEN": "initial"}}):
            status, payload, _ = self.client.request("POST", "/api/v1/echo", **options)
            self.assertEqual((status, payload["code"]), (403, "FORBIDDEN"))
        self.assertEqual(self.client.api("POST", "/echo", {"value": 1})["body"], {"value": 1})
        with self.assertRaisesRegex(RuntimeError, "HTTP 403.*FORBIDDEN.*Invalid CSRF"):
            self.client.request("POST", "/api/v1/echo", include_csrf=False, expected_status=(200, 201))

    def test_session_isolation(self):
        self.client.login("alice", "test-only")
        BdpApiClient(self.url).request("GET", "/api/v1/auth/me", expected_status=401)
        self.client.request("GET", "/api/v1/auth/me", expected_status=200)

    def test_errors_never_echo_credentials(self):
        with self.assertRaisesRegex(RuntimeError, "HTTP 401.*BAD_LOGIN.*Denied") as err:
            self.client.login("alice", "invalid-example")
        self.assertNotIn("invalid-example", str(err.exception))
        self.client.login("alice", "test-only")
        with self.assertRaisesRegex(RuntimeError, "409.*CONFLICT.*Conflict") as err:
            self.client.api("POST", "/error", {"secretConfig": {"key": "hidden-value"}})
        self.assertNotIn("hidden-value", str(err.exception))

    def test_security_disabled(self):
        client = BdpApiClient(self.url, "disabled")
        self.assertFalse(client.login("ignored", None)["authEnabled"])
        client.api("POST", "/echo")
        client.logout()
        self.assertEqual([call[1] for call in self.server.calls], ["/auth/me", "/echo"])

    def test_login_requires_rotation(self):
        with self.assertRaisesRegex(RuntimeError, "rotation"):
            BdpApiClient(self.url, "unrotated").login("alice", "test-only")

    def test_no_plaintext_password_option_or_abbreviation(self):
        parser = argparse.ArgumentParser()
        add_client_options(parser, {})
        self.assertNotIn("--password", parser._option_string_actions)
        for bad_argv in (
            ["--password", "SYNTHETIC_CLI_MARKER_1"],
            ["--password=SYNTHETIC_CLI_MARKER_2"],
            ["-p", "SYNTHETIC_CLI_MARKER_3"],
            ["-pSYNTHETIC_CLI_MARKER_4"],
            ["--password", "--SYNTHETIC-CLI-MARKER-5"],
            ["-p", "--SYNTHETIC-CLI-MARKER-6"],
            ["--password=--SYNTHETIC-CLI-MARKER-7"],
        ):
            err_buf = io.StringIO()
            out_buf = io.StringIO()
            with self.assertRaises(SystemExit), redirect_stderr(err_buf), redirect_stdout(out_buf):
                parser.parse_args(bad_argv)
            combined = err_buf.getvalue() + out_buf.getvalue()
            self.assertNotIn("SYNTHETIC_CLI_MARKER", combined)
            self.assertNotIn("SYNTHETIC-CLI-MARKER", combined)
        with patch.dict(os.environ, {"TEST_LOGIN": "test-only"}):
            args = parser.parse_args(["--password-env", "TEST_LOGIN"])
            self.assertEqual(client_password(args, {}), "test-only")
            self.assertNotIn("test-only", repr(args))
        self.assertIsNone(client_password(parser.parse_args([]), {"BDP_SECURITY_DEV_MODE": "true"}))

    def test_redact_sensitive_text(self):
        for sample in ('{"password": "hidden value"}', "Secret=hidden", "?access_token=hidden",
                       "bdp_att_hidden", "v1:hidden", "Authorization: Bearer hidden",
                       "Bearer hidden", "SESSION=hidden", "JSESSIONID=hidden", '{"session": "hidden"}',
                       "Cookie: a=b; SESSION=hidden", "X-XSRF-TOKEN: hidden", "v1%3Ahidden"):
            with self.subTest(sample=sample):
                self.assertNotIn("hidden", redact_sensitive_text(sample))
        self.assertEqual(redact_sensitive_text("HTTP 401"), "HTTP 401")

    def test_missing_and_incomplete_migration_evidence(self):
        with tempfile.TemporaryDirectory() as directory, redirect_stdout(io.StringIO()):
            root = Path(directory)
            path = root / "migration.json"
            backup = root / "dump.sql"
            backup.write_bytes(b"pinned-dump-fixture")
            dump_sha = hashlib.sha256(backup.read_bytes()).hexdigest()
            jar = root / "server.jar"
            v3_bytes = b"-- V3 migration SQL"
            with zipfile.ZipFile(jar, "w") as zf:
                zf.writestr("BOOT-INF/classes/db/migration/V3__environments_clusters_security_rbac.sql", v3_bytes)
            jar_sha = hashlib.sha256(jar.read_bytes()).hexdigest()
            v3_sha = hashlib.sha256(v3_bytes).hexdigest()

            verify = lambda p: e2e_live_acceptance.verify_migration_report(
                p, backup_path=backup, server_jar_path=jar
            )
            with patch.object(e2e_live_acceptance, "PINNED_PRE_V3_DUMP_SHA256", dump_sha):
                with self.assertRaisesRegex(AssertionError, "PARTIAL"):
                    verify(path)
                # Minimal 6-field report must be rejected
                path.write_text(json.dumps(dict(
                    passed=True, preAckCount=12, postAckCount=12, unmappedAckCount=0,
                    multiJobIdSubtaskGroups=6, hibernateValidatePassed=True
                )))
                with self.assertRaisesRegex(AssertionError, "PARTIAL"):
                    verify(path)

                report = dict(
                    passed=True, phase="complete", hibernateValidatePassed=True, databaseDropped=True,
                    startedAt="2026-12-25T00:00:00+00:00", finishedAt="2026-12-25T00:01:00+00:00",
                    backup="dump.sql", backupSha256=dump_sha,
                    serverJar="server.jar", serverJarSha256=jar_sha, v3Sha256=v3_sha,
                    schema="bdp_v3_drill_" + "a" * 24,
                    connectorJ="8.4.0", hibernate="6.5.3.Final", mysqlVersion="9.7.1",
                    preAckCount=12, postAckCount=12, preDistinctJobIds=2, legacyAttemptCount=2,
                    multiJobIdSubtaskGroups=6, postMultiJobIdSubtaskGroups=6,
                    ddlAuto="validate", baselineVersion=2, startupErrorCount=0, serverStopped=True,
                    hibernateInitialized=True, applicationStarted=True, serverPid=1234, serverPort=18081,
                    health="UP", serverExitCode=0,
                    flywayHistory=[
                        {"version": "2", "success": 1, "checksum": "NULL"},
                        {"version": "3", "success": 1, "checksum": "-1155210479"},
                    ],
                    ackIdentityPreserved=True, nullAttemptCount=0, unmappedAckCount=0,
                    catchupCompletedValidated=True,
                )
                for field, value in (
                    ("passed", 1),
                    ("phase", "restore"),
                    ("ackIdentityPreserved", False),
                    ("preDistinctJobIds", 1),
                    ("legacyAttemptCount", 1),
                    ("nullAttemptCount", 1),
                    ("unmappedAckCount", 1),
                    ("unmappedAckCount", False),
                    ("preAckCount", 0),
                    ("postAckCount", 11),
                    ("multiJobIdSubtaskGroups", 0),
                    ("postMultiJobIdSubtaskGroups", 5),
                    ("hibernateValidatePassed", False),
                    ("databaseDropped", False),
                    ("serverJarSha256", "0" * 64),
                    ("v3Sha256", "0" * 64),
                    ("backupSha256", "0" * 64),
                    ("mysqlVersion", "H2-2.2"),
                    ("mysqlVersion", "9.7."),
                    ("flywayHistory", [{"version": "3", "success": 1, "checksum": "-1155210479"},
                                       {"version": "2", "success": 1, "checksum": "NULL"}]),
                    ("flywayHistory", [{"version": "2", "success": 1, "checksum": "NULL"},
                                       {"version": "3", "success": 1, "checksum": "-1155210479"},
                                       {"version": "3", "success": 0, "checksum": "-1155210479"}]),
                    ("flywayHistory", [{"version": 2, "success": 1, "checksum": "NULL"},
                                       {"version": 3, "success": 1, "checksum": "-1155210479"}]),
                    ("flywayHistory", [{"version": "2", "success": True, "checksum": "NULL"},
                                       {"version": "3", "success": True, "checksum": "-1155210479"}]),
                ):
                    path.write_text(json.dumps({**report, field: value}))
                    with self.subTest(field=field, value=value), self.assertRaisesRegex(AssertionError, "PARTIAL"):
                        verify(path)
                # 12 ACKs cannot mathematically form 7 multi-JobID groups or 13 distinct JobIDs
                for bad_counts in (
                    {"multiJobIdSubtaskGroups": 7, "postMultiJobIdSubtaskGroups": 7},
                    {"preDistinctJobIds": 13, "legacyAttemptCount": 13},
                    {"preDistinctJobIds": 3, "legacyAttemptCount": 3},
                ):
                    path.write_text(json.dumps({**report, **bad_counts}))
                    with self.subTest(bad_counts=bad_counts), self.assertRaisesRegex(AssertionError, "PARTIAL"):
                        verify(path)
                path.write_text(json.dumps(report))
                verify(path)

            # Acceptance.migration() must unconditionally verify migration report even when live DB multi_groups > 0
            args = argparse.Namespace(username="admin", base_url="http://127.0.0.1:18080",
                                      environment="default", migration_report=root / "missing-report.json")
            cfg = {
                "BDP_DORIS_DB": "bdp_demo",
                "BDP_HBASE_FEATURE_TABLE": "bdp_rt_feature_store",
                "BDP_HBASE_FX_TABLE": "dim_fx_rate",
                "BDP_KAFKA_TOPIC": "bdp_fin_ledger_rt",
            }
            for live_groups in ("0", "1", "5", "6"):
                with ExitStack() as stack:
                    acc = e2e_live_acceptance.Acceptance(args, cfg, stack)
                    responses = iter([
                        [("3",)],
                        [("READY",)],
                        [("NO",), ("feature_id",), ("feature_version",), ("attempt_id",), ("subtask_index",)],
                        [("0",)],
                        [
                            ("0b0f0fe417ea8f4ef104c0adfc58dbc6", "1", "6", "LEGACY_MIGRATED", "LEGACY_MIGRATED", "1"),
                            ("c1b6024381285f3b0dc4089f37af263c", "2", "6", "LEGACY_MIGRATED", "LEGACY_MIGRATED", "1"),
                        ],
                        [(live_groups,)],
                    ])
                    acc.mysql = lambda _sql, _it=responses: next(_it)
                    with self.subTest(live_groups=live_groups), redirect_stdout(io.StringIO()), \
                            self.assertRaisesRegex(AssertionError, "PARTIAL"):
                        acc.migration()

    def test_worker_dispatch_task_id_and_executor_correlation_gate(self):
        args = argparse.Namespace(username="admin", base_url=self.url, environment="default")
        cfg = {
            "BDP_DORIS_DB": "bdp_demo",
            "BDP_HBASE_FEATURE_TABLE": "bdp_rt_feature_store",
            "BDP_HBASE_FX_TABLE": "dim_fx_rate",
            "BDP_KAFKA_TOPIC": "bdp_fin_ledger_rt",
        }
        with ExitStack() as stack:
            acc = e2e_live_acceptance.Acceptance(args, cfg, stack)
            acc.t0 = 1798156957452
            acc.job_id = 8
            acc.sink_id = 53
            acc.fx_id = 54
            acc.store = "bdp_rt_feature_store"
            acc.draft_body = lambda spec, _: {}
            task_id = "bf-11111111-2222-3333-4444-555555555555"
            spec = e2e_live_acceptance.FEATURES[0]

            def make_api(backfill_task_id, backfill_executor):
                def fake_api(method, path, body=None, **kw):
                    if method == "POST" and path == "/features/draft":
                        return {
                            "draftId": "d-1", "stage": "DRAFT_REVIEW", "revision": 3,
                            "validationResult": {"valid": True}, "sinkDatasourceId": 53,
                            "coreLogicSummary": {"targetTable": "bdp_rt_feature_store"},
                        }
                    if method == "GET" and path == "/features":
                        return []
                    if method == "POST" and path == "/features/draft/d-1/confirm":
                        self.assertEqual(3, body["expectedRevision"])
                        return {
                            "id": 101, "featureCode": spec[0], "metricType": spec[1],
                            "windowType": spec[2], "dimensions": spec[3], "jobId": 8,
                            "sinkDatasourceId": 53, "targetTable": "bdp_rt_feature_store",
                            "lookupDatasourceIds": [54], "cutoffTs": acc.t0, "version": 1,
                            "templateDigest": "abc123digest", "backfillStatus": "READY",
                            "baselineValid": True, "backfillTaskId": backfill_task_id,
                            "backfillExecutor": backfill_executor, "status": 0,
                            "errorMessage": "REDEPLOY_REQUIRED", "lifecycleStage": "PENDING_LOAD",
                        }
                    raise AssertionError(f"Unexpected {method} {path}")
                return fake_api

            for worker_tid, feat_tid, feat_exec, should_pass in (
                ("task-unspecified", task_id, "ISOLATED_WORKER", False),
                ("different-request", task_id, "ISOLATED_WORKER", False),
                (task_id, task_id, "LOCAL_DEV_SUBPROCESS", False),
                (task_id, "task-unspecified", "ISOLATED_WORKER", False),
                (task_id, task_id, "ISOLATED_WORKER", True),
            ):
                acc.api = make_api(feat_tid, feat_exec)
                states = iter([
                    {"mtls": True, "dispatchedSuccessCount": 2, "lastCompletedDispatch": None},
                    {
                        "mtls": True, "dispatchedSuccessCount": 3,
                        "lastCompletedDispatch": {
                            "taskId": worker_tid, "featureCode": spec[0], "featureVersion": 1,
                            "cutoffTs": acc.t0, "dryRun": False, "templateDigest": "abc123digest",
                        },
                    },
                ])
                with patch.object(e2e_live_acceptance, "worker_health", side_effect=lambda _: next(states)), \
                        redirect_stdout(io.StringIO()):
                    if should_pass:
                        self.assertEqual(acc.publish(spec), 101)
                    else:
                        with self.assertRaisesRegex(AssertionError, "PARTIAL"):
                            acc.publish(spec)

    def test_browser_qa_completeness_requires_all_21_checks(self):
        self.assertEqual(len(ui_wave5_browser_qa.REQUIRED_CHECKS), 21)
        complete = [{"name": name, "passed": True} for name in ui_wave5_browser_qa.REQUIRED_CHECKS]
        self.assertEqual(ui_wave5_browser_qa.evaluate_qa_completeness(complete, []), [])
        for omitted in ("feature_studio_derived_target_table", "explorer_hbase_sql_executes"):
            partial = [c for c in complete if c["name"] != omitted]
            errs = ui_wave5_browser_qa.evaluate_qa_completeness(partial, [])
            self.assertTrue(any(omitted in e for e in errs))

        dummy_cdp = object.__new__(ui_wave5_browser_qa.EdgeCDP)
        dummy_cdp.console_errors = []
        dummy_cdp.page_exceptions = []
        dummy_cdp._record_event({"method": "Network.loadingFailed",
                                 "params": {"canceled": True, "errorText": "net::ERR_ABORTED"}})
        self.assertEqual(dummy_cdp.console_errors, [])
        dummy_cdp._record_event({"method": "Network.loadingFailed",
                                 "params": {"canceled": True, "blockedReason": "cors", "errorText": "net::ERR_FAILED"}})
        self.assertEqual(len(dummy_cdp.console_errors), 1)
        dummy_cdp._record_event({"method": "Network.loadingFailed",
                                 "params": {"canceled": False, "errorText": "net::ERR_CONNECTION_REFUSED"}})
        self.assertEqual(len(dummy_cdp.console_errors), 2)

    def readonly(self, *options):
        cfg = dict(BDP_BASE_URL=self.url, BDP_ENV="readonly", BDP_VERIFY_USERNAME="alice",
                   BDP_VERIFY_PASSWORD="test-only", BDP_DORIS_PASSWORD="db-test-value")
        with patch.object(live_readonly_verify, "settings", return_value=cfg), redirect_stdout(io.StringIO()):
            return live_readonly_verify.main(["--tolerance", "0", *options])

    @patch("scripts.live_readonly_verify.sql_rows", return_value=[("user_id=U1001", "15")])
    def test_readonly_one_of_three_online_fails(self, rows):
        self.server.features = list(zip(CORE_FEATURES, (1, 0, 2)))
        self.assertEqual(self.readonly(), 1)
        self.server.features = [(CORE_FEATURES[0], 1)]
        self.assertEqual(self.readonly(), 1)
        self.assertEqual(self.readonly("--expected-features", ""), 0)

    @patch("scripts.live_readonly_verify.sql_rows", return_value=[("user_id=U1001", "15")])
    def test_readonly_three_of_three_online_passes(self, rows):
        self.server.features = [(code, 1, "ONLINE") for code in CORE_FEATURES]
        self.assertEqual(self.readonly(), 0)
        self.assertEqual(rows.call_count, 3)
        for non_online_stage in ("WARMING_UP", "REPLAYING", "PENDING_LOAD"):
            self.server.features = [
                (CORE_FEATURES[0], 1, "ONLINE"),
                (CORE_FEATURES[1], 1, non_online_stage),
                (CORE_FEATURES[2], 1, "ONLINE"),
            ]
            with self.subTest(stage=non_online_stage):
                self.assertEqual(self.readonly(), 1)
        self.server.features = [(code, 1, "ONLINE") for code in CORE_FEATURES]
        self.server.features.append(("unexpected-failure", 2, "FAILED"))
        self.assertEqual(self.readonly(), 1)
        self.server.features.pop()
        rows.return_value = []
        self.assertEqual(self.readonly(), 1)
        rows.return_value = [("user_id=U1001", "16")]
        self.assertEqual(self.readonly(), 1)

    @patch("scripts.bdp_http_client.subprocess.run")
    def test_readonly_contract(self, run):
        run.return_value = CompletedProcess([], 0, "user_id=U1001\t15.00000000\n", "")
        self.assertEqual(self.readonly("--expected-features", "demo"), 0)
        self.assertEqual(self.server.calls[3:], [
            ("GET", "/ops/components", "readonly", "rotated"),
            ("GET", "/features", "readonly", "rotated"),
            ("POST", "/features/9/query-value", "readonly", "rotated"),
            ("POST", "/auth/logout", "readonly", "rotated")])
        run.assert_called_once()
        cmd = run.call_args.args[0]
        options = run.call_args.kwargs
        self.assertEqual(options["env"]["MYSQL_PWD"], "db-test-value")
        self.assertNotIn("db-test-value", " ".join(cmd))
        self.assertFalse(any(arg.startswith(("-p", "--password")) for arg in cmd))
        self.assertTrue(options["input"].startswith("SELECT "))
        self.assertNotIn(";", options["input"])

    @patch("scripts.bdp_http_client.subprocess.run")
    def test_readonly_logs_out_on_sql_failure(self, run):
        run.return_value = CompletedProcess([], 1, "", "ERROR 1234 db-test-value")
        with self.assertRaisesRegex(RuntimeError, "Doris.*1234") as err:
            self.readonly()
        self.assertNotIn("db-test-value", str(err.exception))
        self.assertEqual(self.server.calls[-1], ("POST", "/auth/logout", "readonly", "rotated"))


if __name__ == "__main__":
    unittest.main()
