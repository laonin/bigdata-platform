#!/usr/bin/env python3
"""
Unit & Integration Tests for BDP Offline Backfill Runner and HTTPS/mTLS Worker Server
(offline-backfill-runner/test_worker_server.py)
"""
from __future__ import annotations

import hashlib
import http.client
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import textwrap
import threading
import time
import unittest
from unittest import mock
import uuid
from pathlib import Path
from typing import Any, Dict, Optional, Tuple

RUNNER_DIR = Path(__file__).resolve().parent
if str(RUNNER_DIR) not in sys.path:
    sys.path.insert(0, str(RUNNER_DIR))

import backfill_runner  # noqa: E402
import worker_server  # noqa: E402


SAMPLE_VALID_SCRIPT = textwrap.dedent(
    """\
    from typing import Any, Dict, List

    CONFIG_HEADER: Dict[str, Any] = {
        "feature_code": "user_lifetime_pay_amt",
        "source_database": "bdp_dw",
        "source_table": "dwd_pay_event",
        "target_storage": "DORIS",
        "target_table": "ads_bdp_feature_result",
        "dimensions": ["user_id"],
    }

    def build_baseline_sql(cutoff_ts: int, dimensions: List[str] | None = None) -> str:
        return f"SELECT 'user_lifetime_pay_amt', user_id, SUM(amount) FROM bdp_dw.dwd_pay_event WHERE event_time <= {int(cutoff_ts)} GROUP BY user_id"

    def execute_and_write_target(doris_cursor: Any, cutoff_ts: int, dry_run: bool = False) -> Dict[str, Any]:
        sql = build_baseline_sql(cutoff_ts)
        if dry_run or doris_cursor is None:
            return {
                "status": "READY",
                "feature_code": CONFIG_HEADER["feature_code"],
                "cutoff_ts": int(cutoff_ts),
                "rows_written": 0,
                "dry_run": True,
                "sql": sql,
            }
        doris_cursor.execute(sql)
        return {
            "status": "READY",
            "feature_code": CONFIG_HEADER["feature_code"],
            "cutoff_ts": int(cutoff_ts),
            "rows_written": len(doris_cursor.fetchall()),
            "dry_run": False,
            "sql": sql,
        }
    """
)


SLOW_TIMEOUT_SCRIPT = textwrap.dedent(
    """\
    import time
    from typing import Any, Dict, List

    def build_baseline_sql(cutoff_ts: int, dimensions: List[str] | None = None) -> str:
        return f"SELECT 1 WHERE {int(cutoff_ts)} > 0"

    def execute_and_write_target(doris_cursor: Any, cutoff_ts: int, dry_run: bool = False) -> Dict[str, Any]:
        time.sleep(30)
        return {"status": "READY", "cutoff_ts": int(cutoff_ts), "rows_written": 0, "dry_run": True}
    """
)


def find_openssl_binary() -> Optional[str]:
    git_exe = shutil.which("git")
    git_root = Path(git_exe).resolve().parent.parent if git_exe else None
    candidates = [
        os.environ.get("OPENSSL_BIN", ""),
        shutil.which("openssl"),
        str(git_root / "usr" / "bin" / "openssl.exe") if git_root else "",
        str(git_root / "mingw64" / "bin" / "openssl.exe") if git_root else "",
        r"C:\Program Files\Git\usr\bin\openssl.exe",
        r"C:\Program Files\Git\mingw64\bin\openssl.exe",
    ]
    for cand in candidates:
        if cand and Path(cand).is_file():
            try:
                subprocess.run([cand, "version"], capture_output=True, timeout=5, check=True)
                return cand
            except (OSError, subprocess.SubprocessError):
                continue
    return None


def generate_ephemeral_pki(cert_dir: Path) -> Dict[str, Path]:
    """Generate ephemeral CA, server cert (SAN IP:127.0.0.1, DNS:localhost), and client cert for TLS/mTLS tests."""
    openssl_bin = find_openssl_binary()
    if not openssl_bin:
        raise RuntimeError("Working OpenSSL required for ephemeral test certificates")

    ca_key = cert_dir / "ca.key"
    ca_cert = cert_dir / "ca.crt"
    server_key = cert_dir / "server.key"
    server_csr = cert_dir / "server.csr"
    server_cert = cert_dir / "server.crt"
    server_ext = cert_dir / "server_ext.cnf"
    client_key = cert_dir / "client.key"
    client_csr = cert_dir / "client.csr"
    client_cert = cert_dir / "client.crt"
    client_ext = cert_dir / "client_ext.cnf"

    server_ext.write_text(
        "basicConstraints=CA:FALSE\n"
        "keyUsage=digitalSignature,keyEncipherment\n"
        "extendedKeyUsage=serverAuth\n"
        "subjectAltName=IP:127.0.0.1,DNS:localhost\n",
        encoding="utf-8",
    )
    client_ext.write_text(
        "basicConstraints=CA:FALSE\n"
        "keyUsage=digitalSignature,keyEncipherment\n"
        "extendedKeyUsage=clientAuth\n",
        encoding="utf-8",
    )

    cmds = [
        [
            openssl_bin,
            "req",
            "-x509",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-keyout",
            str(ca_key),
            "-out",
            str(ca_cert),
            "-days",
            "1",
            "-subj",
            "/CN=BDP-Test-Root-CA",
        ],
        [
            openssl_bin,
            "req",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-keyout",
            str(server_key),
            "-out",
            str(server_csr),
            "-subj",
            "/CN=127.0.0.1",
        ],
        [
            openssl_bin,
            "x509",
            "-req",
            "-in",
            str(server_csr),
            "-CA",
            str(ca_cert),
            "-CAkey",
            str(ca_key),
            "-CAcreateserial",
            "-out",
            str(server_cert),
            "-days",
            "1",
            "-extfile",
            str(server_ext),
        ],
        [
            openssl_bin,
            "req",
            "-newkey",
            "rsa:2048",
            "-nodes",
            "-keyout",
            str(client_key),
            "-out",
            str(client_csr),
            "-subj",
            "/CN=bdp-control-plane-client",
        ],
        [
            openssl_bin,
            "x509",
            "-req",
            "-in",
            str(client_csr),
            "-CA",
            str(ca_cert),
            "-CAkey",
            str(ca_key),
            "-CAcreateserial",
            "-out",
            str(client_cert),
            "-days",
            "1",
            "-extfile",
            str(client_ext),
        ],
    ]
    for cmd in cmds:
        subprocess.run(cmd, check=True, capture_output=True, timeout=15)

    return {
        "ca_cert": ca_cert,
        "server_cert": server_cert,
        "server_key": server_key,
        "client_cert": client_cert,
        "client_key": client_key,
    }


def reserve_unused_tcp_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


class BackfillRunnerSecurityTests(unittest.TestCase):
    def test_no_hardcoded_windows_mysql_path(self) -> None:
        runner_source = (RUNNER_DIR / "backfill_runner.py").read_text(encoding="utf-8")
        self.assertNotIn("mysql-9.7.1-winx64", runner_source)
        self.assertNotIn("C:\\mysql", runner_source)

    def test_non_dry_run_connection_failure_returns_failed_not_fake_dry_run(self) -> None:
        closed_port = reserve_unused_tcp_port()
        with tempfile.TemporaryDirectory() as tmp_dir:
            script_path = Path(tmp_dir) / "sample_backfill.py"
            script_path.write_text(SAMPLE_VALID_SCRIPT, encoding="utf-8")

            env = os.environ.copy()
            env["BDP_DORIS_PASSWORD"] = "TopSecretDorisPass!99"
            # Point BDP_MYSQL_CLI to a nonexistent path and strip PATH if mysql exists? Even with or without mysql CLI,
            # connecting to closed_port MUST fail and NEVER fall back to dry_run=True!
            proc = subprocess.run(
                [
                    sys.executable,
                    str(RUNNER_DIR / "backfill_runner.py"),
                    "--script-file",
                    str(script_path),
                    "--cutoff-ts",
                    "1735000000000",
                    "--doris-host",
                    "127.0.0.1",
                    "--doris-port",
                    str(closed_port),
                    "--doris-user",
                    "root",
                ],
                capture_output=True,
                text=True,
                encoding="utf-8",
                env=env,
                timeout=20,
            )

            self.assertEqual(proc.returncode, 1, f"Expected exit code 1, got {proc.returncode}: {proc.stdout}")
            self.assertNotIn("TopSecretDorisPass!99", proc.stdout + proc.stderr)
            payload = json.loads(proc.stdout.strip().splitlines()[-1])
            self.assertEqual(payload["status"], "FAILED")
            self.assertIn("Unable to connect to Doris FE", payload["error"])
            self.assertNotEqual(payload.get("dry_run"), True)

    def test_doris_tls_ssl_context_and_mysql_cli_flags(self) -> None:
        self.assertIsNone(backfill_runner._build_doris_ssl_context(tls=False, ca_cert=""))
        ctx = backfill_runner._build_doris_ssl_context(tls=True, ca_cert="")
        self.assertIsNotNone(ctx)
        assert ctx is not None
        self.assertEqual(ctx.minimum_version, ssl.TLSVersion.TLSv1_2)
        self.assertEqual(ctx.verify_mode, ssl.CERT_REQUIRED)

        with self.assertRaises(FileNotFoundError):
            backfill_runner._build_doris_ssl_context(tls=True, ca_cert="/nonexistent/ca.pem")

        with tempfile.TemporaryDirectory() as tmp_dir:
            fake_cli = Path(tmp_dir) / ("fake_mysql.cmd" if os.name == "nt" else "fake_mysql.sh")
            args_dump = Path(tmp_dir) / "cli_args.json"
            probe_py = Path(tmp_dir) / "dump_args.py"
            probe_py.write_text(
                "import json, os, sys\n"
                f"open({str(args_dump)!r}, 'w', encoding='utf-8').write("
                "json.dumps({'argv': sys.argv[1:], 'mysql_pwd': os.environ.get('MYSQL_PWD')}))\n"
                "print('1')\n",
                encoding="utf-8",
            )
            if os.name == "nt":
                fake_cli.write_text(f'@"{sys.executable}" "{probe_py}" %*\r\n', encoding="utf-8")
            else:
                fake_cli.write_text(f'#!/bin/sh\nexec "{sys.executable}" "{probe_py}" "$@"\n', encoding="utf-8")
                os.chmod(fake_cli, 0o755)

            old_cli = os.environ.get("BDP_MYSQL_CLI")
            os.environ["BDP_MYSQL_CLI"] = str(fake_cli)
            try:
                self.assertEqual(backfill_runner.find_mysql_cli(), str(fake_cli))
                cursor = backfill_runner.MysqlCliCursor(
                    mysql_bin=str(fake_cli),
                    host="10.20.30.10",
                    port=9030,
                    user="bdp_ro",
                    password="cli-secret-password",
                    tls=True,
                    ca_cert="/etc/bdp/doris-ca.crt",
                )
                cursor.execute("SELECT 1")
                recorded = json.loads(args_dump.read_text(encoding="utf-8"))
                self.assertIn("--ssl-mode=VERIFY_CA", recorded["argv"])
                self.assertIn("--ssl-ca=/etc/bdp/doris-ca.crt", recorded["argv"])
                self.assertNotIn("cli-secret-password", " ".join(recorded["argv"]))
                self.assertEqual(recorded["mysql_pwd"], "cli-secret-password")
            finally:
                if old_cli is None:
                    os.environ.pop("BDP_MYSQL_CLI", None)
                else:
                    os.environ["BDP_MYSQL_CLI"] = old_cli


class WorkerContractTests(unittest.TestCase):
    def test_golden_vectors(self):
        for v in json.loads((RUNNER_DIR / "digest_golden_vectors.json").read_text(encoding="utf-8")):
            with self.subTest(script=v["script"]):
                self.assertEqual(worker_server.normalize_script_for_digest(v["script"]), v["normalized"])
                self.assertEqual(worker_server.compute_canonical_template_digest(v["script"]), v["sha256"])

    def test_posix_cleanup_uses_saved_group_after_leader_exit_and_checks_liveness(self):
        leader = mock.Mock(returncode=0)
        with mock.patch.object(worker_server.signal, "SIGKILL", 9, create=True), \
             mock.patch.object(worker_server.os, "killpg", create=True) as kill, \
             mock.patch.object(worker_server, "_group_active", side_effect=[True, False]) as alive:
            worker_server.terminate_process_tree(leader, 734, None)
            kill.assert_called_once_with(734, 9)
            self.assertEqual(alive.call_args_list, [mock.call(734), mock.call(734)])
            leader.wait.assert_called_once_with(timeout=2)

    def test_cleanup_does_not_claim_success_while_group_is_live(self):
        with mock.patch.object(worker_server.signal, "SIGKILL", 9, create=True), \
             mock.patch.object(worker_server.os, "killpg", create=True), \
             mock.patch.object(worker_server, "_group_active", return_value=True), \
             mock.patch.object(worker_server.time, "monotonic", side_effect=[1, 4]):
            with self.assertRaises(TimeoutError):
                worker_server.terminate_process_tree(mock.Mock(returncode=0), 734, None)

    def test_group_survives_leader_exit_until_cleanup(self):
        with tempfile.TemporaryDirectory() as temp:
            runner = Path(temp) / "parent.py"
            runner.write_text("import subprocess,sys\n"
                              "subprocess.Popen([sys.executable,'-c','import time; time.sleep(30)'],"
                              "stdout=sys.stdout,stderr=sys.stderr)\n", encoding="utf-8")
            proc, job = worker_server.start_runner([sys.executable, str(runner)], dict(
                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True))
            try:
                self.assertEqual(proc.wait(timeout=5), 0)
                self.assertTrue(job.active() if job else worker_server._group_active(proc.pid))
                with self.assertRaises(subprocess.TimeoutExpired):
                    proc.communicate(timeout=0.2)
            finally:
                worker_server.terminate_process_tree(proc, proc.pid, job)
            self.assertEqual(proc.communicate(timeout=2), ("", ""))


class WorkerPlaintextStartupPolicyTests(unittest.TestCase):
    def test_plaintext_startup_rejected_by_default(self) -> None:
        env = {
            "PATH": os.environ.get("PATH", ""),
            "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
            "BDP_SECURITY_DEV_MODE": "false",
            "BDP_WORKER_SHARED_SECRET": "unit-test-shared-secret",
        }
        proc = subprocess.run(
            [sys.executable, str(RUNNER_DIR / "worker_server.py"), "--port", "0"],
            capture_output=True,
            text=True,
            encoding="utf-8",
            env=env,
            timeout=10,
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("Plaintext HTTP startup is refused", proc.stderr)

    def test_plaintext_startup_rejected_even_with_flag_when_dev_mode_false(self) -> None:
        env = {
            "PATH": os.environ.get("PATH", ""),
            "SYSTEMROOT": os.environ.get("SYSTEMROOT", ""),
            "BDP_SECURITY_DEV_MODE": "false",
            "BDP_WORKER_SHARED_SECRET": "unit-test-shared-secret",
        }
        proc = subprocess.run(
            [
                sys.executable,
                str(RUNNER_DIR / "worker_server.py"),
                "--allow-insecure-dev-http",
                "--port",
                "0",
            ],
            capture_output=True,
            text=True,
            encoding="utf-8",
            env=env,
            timeout=10,
        )
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("Plaintext HTTP startup is refused", proc.stderr)

    def test_plaintext_startup_rejected_when_dev_mode_true_without_explicit_flag(self) -> None:
        with self.assertRaises(ValueError):
            worker_server.validate_tls_startup_policy(
                tls_cert="",
                tls_key="",
                require_tls=False,
                allow_insecure_dev_http=False,
                env={"BDP_SECURITY_DEV_MODE": "true"},
            )


class WorkerLiveHttpsAndMtlsTests(unittest.TestCase):
    SHARED_SECRET = "bdp-super-secret-hmac-key-2026"

    @classmethod
    def setUpClass(cls) -> None:
        cls._tmp_dir = tempfile.TemporaryDirectory(prefix="bdp_worker_pki_")
        cls.pki = generate_ephemeral_pki(Path(cls._tmp_dir.name))

        ssl_ctx, mtls_enabled = worker_server.create_server_ssl_context(
            tls_cert=str(cls.pki["server_cert"]),
            tls_key=str(cls.pki["server_key"]),
            tls_client_ca=str(cls.pki["ca_cert"]),
        )
        assert mtls_enabled is True

        cfg = worker_server.WorkerConfig(
            shared_secret=cls.SHARED_SECRET,
            runner_path=RUNNER_DIR / "backfill_runner.py",
            python_executable=sys.executable,
            tls_enabled=True,
            mtls_enabled=mtls_enabled,
            default_timeout_seconds=15,
        )
        cls.server = worker_server.BackfillWorkerHTTPServer(("127.0.0.1", 0), config=cfg, ssl_context=ssl_ctx)
        cls.port = cls.server.server_port
        cls.thread = threading.Thread(target=cls.server.serve_forever, daemon=True)
        cls.thread.start()

    @classmethod
    def tearDownClass(cls) -> None:
        if hasattr(cls, "server"):
            cls.server.shutdown()
            cls.server.server_close()
        if hasattr(cls, "_tmp_dir"):
            cls._tmp_dir.cleanup()

    def _client_ssl_context(self, include_client_cert: bool = True) -> ssl.SSLContext:
        ctx = ssl.create_default_context(ssl.Purpose.SERVER_AUTH, cafile=str(self.pki["ca_cert"]))
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        if include_client_cert:
            ctx.load_cert_chain(
                certfile=str(self.pki["client_cert"]),
                keyfile=str(self.pki["client_key"]),
            )
        return ctx

    def _request(
        self,
        method: str,
        path: str,
        body_obj: Optional[Dict[str, Any]] = None,
        headers: Optional[Dict[str, str]] = None,
        include_client_cert: bool = True,
    ) -> Tuple[int, Dict[str, Any]]:
        raw_body = b"" if body_obj is None else json.dumps(body_obj).encode("utf-8")
        req_headers = {"Content-Type": "application/json"} if body_obj is not None else {}
        if headers:
            req_headers.update(headers)

        conn = http.client.HTTPSConnection(
            "127.0.0.1",
            self.port,
            context=self._client_ssl_context(include_client_cert=include_client_cert),
            timeout=15,
        )
        try:
            conn.request(method, path, body=raw_body if body_obj is not None else None, headers=req_headers)
            resp = conn.getresponse()
            data = resp.read().decode("utf-8")
            return resp.status, json.loads(data) if data else {}
        finally:
            conn.close()

    def _sign_headers(
        self,
        body_obj: Dict[str, Any],
        *,
        secret: Optional[str] = None,
        timestamp: Optional[str] = None,
        nonce: Optional[str] = None,
    ) -> Dict[str, str]:
        raw_body = json.dumps(body_obj).encode("utf-8")
        ts = timestamp if timestamp is not None else str(int(time.time()))
        nc = nonce if nonce is not None else uuid.uuid4().hex
        sig = worker_server.compute_worker_hmac(secret or self.SHARED_SECRET, ts, nc, raw_body)
        return {
            "X-BDP-Worker-Timestamp": ts,
            "X-BDP-Worker-Nonce": nc,
            "X-BDP-Worker-Signature": sig,
        }

    def test_healthz_over_mtls_and_rejects_missing_client_cert(self) -> None:
        status, body = self._request("GET", "/healthz")
        self.assertEqual(status, 200)
        self.assertEqual({k: body[k] for k in ("status", "tls", "mtls")}, {"status": "UP", "tls": True, "mtls": True})

        with self.assertRaises((ssl.SSLError, ConnectionError, OSError)):
            self._request("GET", "/healthz", include_client_cert=False)

    def test_healthz_reports_only_completed_dispatch_metadata(self):
        _, before = self._request("GET", "/healthz")
        digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        tid = "bf-00000000-0000-4000-8000-000000000100"
        summary = dict(taskId=tid, featureCode="user_lifetime_pay_amt", featureVersion=3,
                       cutoffTs=1735000000000, templateDigest=digest, dryRun=True)
        payload = dict(summary, pythonScript=SAMPLE_VALID_SCRIPT, dorisPassword="synthetic-db-password")
        status, _ = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        self.assertEqual(status, 200)
        self.assertEqual(self._request("POST", "/api/v1/worker/backfill", payload)[0], 401)
        status, after = self._request("GET", "/healthz")
        self.assertEqual(status, 200)
        self.assertNotIn(payload["dorisPassword"], json.dumps(after))
        self.assertNotIn(self.SHARED_SECRET, json.dumps(after))
        self.assertEqual(after["dispatchedSuccessCount"], before["dispatchedSuccessCount"] + 1)
        self.assertGreater(after["lastCompletedDispatch"].pop("completedAtEpochMs"), 0)
        self.assertEqual(after["lastCompletedDispatch"], summary)

    def test_valid_hmac_signed_backfill_dispatch_succeeds(self) -> None:
        digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        tid = "bf-00000000-0000-4000-8000-000000000101"
        payload = {
            "taskId": tid,
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": SAMPLE_VALID_SCRIPT,
            "templateDigest": digest,
            "expectedTemplateDigest": digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dorisHost": "127.0.0.1",
            "dorisPort": 9030,
            "dorisUser": "root",
            "dorisPassword": "",
            "dorisTls": False,
            "dryRun": True,
            "timeoutSeconds": 10,
        }
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        self.assertEqual(status, 200, f"Unexpected response: {resp}")
        self.assertEqual(resp["status"], "READY")
        self.assertEqual(resp["taskId"], tid)
        self.assertTrue(resp["dry_run"])
        self.assertEqual(resp["templateDigest"], digest)

    def test_signed_custom_version_overrides_header_and_stamps_only_omissions(self):
        script = SAMPLE_VALID_SCRIPT + textwrap.dedent("""
            CONFIG_HEADER["feature_version"] = 1

            def execute_and_write_target(doris_cursor, cutoff_ts, dry_run):
                rows = [{"feature_version": CONFIG_HEADER["feature_version"]}, {},
                        {"feature_version": 1}] if cutoff_ts == 100 else []
                result = {"status": "READY", "dry_run": dry_run, "baseline_rows": rows,
                          "rows_written": len(rows), "observed": AUTHORITATIVE_FEATURE_VERSION,
                          "header": CONFIG_HEADER["feature_version"]}
                if cutoff_ts == 300:
                    result["feature_version"] = 1
                return result
        """)
        for version, cutoff in [(2, 100), (3, 200), (4, 300)]:
            payload = {"taskId": f"bf-00000000-0000-4000-8000-00000000010{version}", "featureCode": "user_lifetime_pay_amt",
                       "pythonScript": script, "allowCustomScript": True, "featureVersion": version,
                       "cutoffTs": cutoff, "dryRun": True}
            status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
            self.assertEqual(status, 200, resp)
            self.assertEqual(resp["observed"], version)
            self.assertEqual(resp["header"], version)
            self.assertEqual(resp["feature_version"], 1 if cutoff == 300 else version)
            self.assertEqual([r["feature_version"] for r in resp["baseline_rows"]],
                             [2, 2, 1] if cutoff == 100 else [])

    def test_signed_invalid_feature_versions_are_rejected(self):
        for version in [0, -1, True, "2", 1.5, None]:
            payload = {"taskId": "bf-00000000-0000-4000-8000-000000000110", "featureCode": "user_lifetime_pay_amt",
                       "pythonScript": SAMPLE_VALID_SCRIPT, "allowCustomScript": True,
                       "featureVersion": version, "cutoffTs": 100, "dryRun": True}
            status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
            self.assertEqual(status, 400, resp)
            self.assertEqual(resp["errorCode"], "INVALID_PARAMETER")

    def test_unstripped_digest_is_forbidden(self):
        raw = hashlib.sha256(SAMPLE_VALID_SCRIPT.encode()).hexdigest()
        canonical = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        self.assertNotEqual(raw, canonical)
        for invalid in [raw, canonical.upper(), "sha256:" + canonical]:
            payload = {"taskId": "bf-00000000-0000-4000-8000-000000000111", "pythonScript": SAMPLE_VALID_SCRIPT,
                       "cutoffTs": 123, "expectedTemplateDigest": invalid, "dryRun": True}
            status, response = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
            self.assertEqual(status, 403)
            self.assertEqual(response["actualTemplateDigest"], canonical)

    def test_invalid_signature_and_timestamp_skew_return_401(self) -> None:
        digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000112",
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": SAMPLE_VALID_SCRIPT,
            "expectedTemplateDigest": digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dryRun": True,
        }
        bad_headers = self._sign_headers(payload, secret="wrong-secret-key")
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, bad_headers)
        self.assertEqual(status, 401)
        self.assertEqual(resp["errorCode"], "INVALID_SIGNATURE")

        stale_ts = str(int(time.time()) - 600)
        skew_headers = self._sign_headers(payload, timestamp=stale_ts)
        status2, resp2 = self._request("POST", "/api/v1/worker/backfill", payload, skew_headers)
        self.assertEqual(status2, 401)
        self.assertEqual(resp2["errorCode"], "TIMESTAMP_SKEW_EXCEEDED")

    def test_replay_nonce_returns_401(self) -> None:
        digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000113",
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": SAMPLE_VALID_SCRIPT,
            "expectedTemplateDigest": digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dryRun": True,
        }
        fixed_headers = self._sign_headers(payload, nonce="nonce-single-use-001")
        status1, _ = self._request("POST", "/api/v1/worker/backfill", payload, fixed_headers)
        self.assertEqual(status1, 200)

        status2, resp2 = self._request("POST", "/api/v1/worker/backfill", payload, fixed_headers)
        self.assertEqual(status2, 401)
        self.assertEqual(resp2["errorCode"], "REPLAY_DETECTED")

    def test_modified_script_without_admin_returns_403_custom_script_requires_admin(self) -> None:
        original_digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        tampered_script = SAMPLE_VALID_SCRIPT + "\n# operator manual edit\n"
        tampered_digest = worker_server.compute_canonical_template_digest(tampered_script)
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000114",
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": tampered_script,
            "templateDigest": tampered_digest,
            "expectedTemplateDigest": original_digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dryRun": True,
        }
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        self.assertEqual(status, 403)
        self.assertEqual(resp["errorCode"], "CUSTOM_SCRIPT_REQUIRES_ADMIN")

    def test_unsafe_ast_rejected_even_when_allow_custom_script_true(self) -> None:
        unsafe_script = "import subprocess\n" + SAMPLE_VALID_SCRIPT
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000115",
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": unsafe_script,
            "allowCustomScript": True,
            "cutoffTs": 1735000000000,
            "dryRun": True,
        }
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        self.assertEqual(status, 400)
        self.assertEqual(resp["errorCode"], "UNSAFE_SCRIPT")

    def test_timeout_kills_process_tree_and_returns_504(self) -> None:
        digest = worker_server.compute_canonical_template_digest(SLOW_TIMEOUT_SCRIPT)
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000116",
            "featureCode": "slow_feature",
            "pythonScript": SLOW_TIMEOUT_SCRIPT,
            "expectedTemplateDigest": digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dryRun": True,
            "timeoutSeconds": 1,
        }
        started = time.monotonic()
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        elapsed = time.monotonic() - started

        self.assertEqual(status, 504)
        self.assertEqual(resp["errorCode"], "BACKFILL_TIMEOUT")
        self.assertLess(elapsed, 8.0, "Timed-out subprocess was not killed promptly")

    def test_non_dry_run_unreachable_doris_fails_via_worker(self) -> None:
        closed_port = reserve_unused_tcp_port()
        digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
        payload = {
            "taskId": "bf-00000000-0000-4000-8000-000000000117",
            "featureCode": "user_lifetime_pay_amt",
            "pythonScript": SAMPLE_VALID_SCRIPT,
            "expectedTemplateDigest": digest,
            "allowCustomScript": False,
            "cutoffTs": 1735000000000,
            "dorisHost": "127.0.0.1",
            "dorisPort": closed_port,
            "dorisUser": "root",
            "dorisPassword": "NeverLogThisPassword!42",
            "dorisTls": False,
            "dryRun": False,
            "timeoutSeconds": 10,
        }
        status, resp = self._request("POST", "/api/v1/worker/backfill", payload, self._sign_headers(payload))
        self.assertEqual(status, 500)
        self.assertEqual(resp["status"], "FAILED")
        self.assertIn("Unable to connect to Doris FE", resp["error"])
        self.assertNotIn("NeverLogThisPassword!42", json.dumps(resp))

    def test_child_environment_strict_whitelist_never_leaks_secrets(self) -> None:
        with tempfile.TemporaryDirectory() as tmp_dir:
            fake_parent_env = {
                "PATH": "/usr/bin:/bin",
                "SYSTEMROOT": r"C:\Windows",
                "HOME": "/home/bdp-worker",
                "LANG": "C.UTF-8",
                "BDP_MYSQL_CLI": "/usr/bin/mysql",
                "BDP_WORKER_SHARED_SECRET": "MUST-NEVER-LEAK-SHARED-SECRET",
                "BDP_MASTER_KEY": "MUST-NEVER-LEAK-MASTER-KEY",
                "BDP_MYSQL_PASSWORD": "MUST-NEVER-LEAK-CONTROL-DB-PASS",
                "AWS_SECRET_ACCESS_KEY": "MUST-NEVER-LEAK-CLOUD-CRED",
            }
            child_env = worker_server.build_whitelisted_child_env(
                work_dir=Path(tmp_dir),
                doris_password="doris-task-password",
                parent_env=fake_parent_env,
            )
            self.assertNotIn("BDP_WORKER_SHARED_SECRET", child_env)
            self.assertNotIn("BDP_MASTER_KEY", child_env)
            self.assertNotIn("BDP_MYSQL_PASSWORD", child_env)
            self.assertNotIn("AWS_SECRET_ACCESS_KEY", child_env)
            self.assertEqual(child_env["BDP_DORIS_PASSWORD"], "doris-task-password")
            self.assertTrue(set(child_env.keys()).issubset(worker_server.ALLOWED_CHILD_ENV_KEYS))

            # Also verify live subprocess execution through a custom runner probe that dumps os.environ keys
            probe_runner = Path(tmp_dir) / "env_probe_runner.py"
            probe_runner.write_text(
                textwrap.dedent(
                    """\
                    import json, os, sys
                    print(json.dumps({
                        "status": "READY",
                        "env_keys": sorted(os.environ.keys()),
                        "has_shared_secret": "BDP_WORKER_SHARED_SECRET" in os.environ,
                        "has_doris_password": os.environ.get("BDP_DORIS_PASSWORD") == "ephemeral-doris-pw",
                        "dry_run": True,
                        "rows_written": 0,
                    }))
                    sys.exit(0)
                    """
                ),
                encoding="utf-8",
            )

            old_secret = os.environ.get("BDP_WORKER_SHARED_SECRET")
            old_untrusted = os.environ.get("UNTRUSTED_SERVER_SECRET")
            os.environ["BDP_WORKER_SHARED_SECRET"] = self.SHARED_SECRET
            os.environ["UNTRUSTED_SERVER_SECRET"] = "LEAK_ME_NOT"
            try:
                probe_cfg = worker_server.WorkerConfig(
                    shared_secret=self.SHARED_SECRET,
                    runner_path=probe_runner,
                    python_executable=sys.executable,
                    tls_enabled=False,
                    mtls_enabled=False,
                )
                probe_srv = worker_server.BackfillWorkerHTTPServer(("127.0.0.1", 0), config=probe_cfg, ssl_context=None)
                t = threading.Thread(target=probe_srv.serve_forever, daemon=True)
                t.start()
                try:
                    digest = worker_server.compute_canonical_template_digest(SAMPLE_VALID_SCRIPT)
                    probe_tid = "bf-00000000-0000-4000-8000-000000000118"
                    payload = {
                        "taskId": probe_tid,
                        "featureCode": "env_probe",
                        "pythonScript": SAMPLE_VALID_SCRIPT,
                        "expectedTemplateDigest": digest,
                        "allowCustomScript": False,
                        "cutoffTs": 1735000000000,
                        "dorisPassword": "ephemeral-doris-pw",
                        "dryRun": True,
                    }
                    raw_body = json.dumps(payload).encode("utf-8")
                    headers = {"Content-Type": "application/json", **self._sign_headers(payload)}
                    conn = http.client.HTTPConnection("127.0.0.1", probe_srv.server_port, timeout=10)
                    conn.request("POST", "/api/v1/worker/backfill", body=raw_body, headers=headers)
                    resp = conn.getresponse()
                    body = json.loads(resp.read().decode("utf-8"))
                    conn.close()

                    self.assertEqual(resp.status, 200)
                    self.assertEqual(body["taskId"], probe_tid)
                    self.assertFalse(body["has_shared_secret"])
                    self.assertTrue(body["has_doris_password"])
                    self.assertNotIn("BDP_WORKER_SHARED_SECRET", body["env_keys"])
                    self.assertNotIn("UNTRUSTED_SERVER_SECRET", body["env_keys"])
                    self.assertEqual(probe_cfg.dispatched_success_count, 1)

                    for bad_tid in (None, "task-unspecified", "different-request",
                                    "BF-00000000-0000-4000-8000-000000000118",
                                    "invalid task id with spaces!"):
                        bad_payload = dict(payload)
                        if bad_tid is None:
                            bad_payload.pop("taskId", None)
                        else:
                            bad_payload["taskId"] = bad_tid
                        bad_raw = json.dumps(bad_payload).encode("utf-8")
                        bad_headers = {"Content-Type": "application/json", **self._sign_headers(bad_payload)}
                        conn2 = http.client.HTTPConnection("127.0.0.1", probe_srv.server_port, timeout=10)
                        conn2.request("POST", "/api/v1/worker/backfill", body=bad_raw, headers=bad_headers)
                        resp2 = conn2.getresponse()
                        body2 = json.loads(resp2.read().decode("utf-8"))
                        conn2.close()
                        self.assertEqual(resp2.status, 400, f"bad_tid={bad_tid} was not rejected")
                        self.assertEqual(body2["errorCode"], "INVALID_TASK_ID")
                    self.assertEqual(probe_cfg.dispatched_success_count, 1)
                finally:
                    probe_srv.shutdown()
                    probe_srv.server_close()
            finally:
                if old_secret is None:
                    os.environ.pop("BDP_WORKER_SHARED_SECRET", None)
                else:
                    os.environ["BDP_WORKER_SHARED_SECRET"] = old_secret
                if old_untrusted is None:
                    os.environ.pop("UNTRUSTED_SERVER_SECRET", None)
                else:
                    os.environ["UNTRUSTED_SERVER_SECRET"] = old_untrusted


if __name__ == "__main__":
    unittest.main(verbosity=2)
