"""以臨時 PKI、記憶體外掛與獨立狀態目錄驗證派發協定。"""

from __future__ import annotations

import http.client
import json
import secrets
import ssl
import tempfile
import threading
import time
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import worker_server
from offline_dispatch import LOG_PIECES, OfflineDispatcher
from offline_executor import TaskExecutionException, TaskTypeExecutorRegistry
from test_offline_executor import EchoExecutor
from test_worker_server import generate_ephemeral_pki


class DispatchTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.registry = TaskTypeExecutorRegistry()
        self.registry.register(EchoExecutor)
        self.secret = secrets.token_hex()
        self.worker = self.start_worker()
        self.job = {"action": "submit", "dispatchId": "id", "type": "ECHO",
                    "timeoutSeconds": 10, "script": "wait"}

    def start_worker(self) -> OfflineDispatcher:
        instance = OfflineDispatcher(self.root, "synthetic", 1, self.registry, self.secret)
        self.addCleanup(instance.close)
        return instance

    def wait(self) -> dict:
        for _ in range(100):
            row = self.worker.handle({"action": "status", "dispatchId": "id"})
            if row["status"] not in ("RUNNING", "CANCEL_REQUESTED"):
                return row
            time.sleep(0.02)
        self.fail("executor did not finish")

    def test_nonce_cache_never_evicts_a_live_signature(self) -> None:
        guard = worker_server.NonceReplayGuard(ttl_seconds=5, max_entries=1)
        self.assertTrue(guard.check_and_record("old", 1))
        self.assertFalse(guard.check_and_record("new", 2))
        self.assertFalse(guard.check_and_record("old", 3))
        self.assertTrue(guard.check_and_record("new", 7))

    def test_log_expiry_keeps_dispatch_fingerprint(self) -> None:
        job = dict(self.job, script="synthetic")
        self.worker.handle(job)
        self.assertEqual("SUCCESS", self.wait()["status"])
        with self.worker._lock, self.worker._db:
            self.worker._db.execute("UPDATE attempt SET finished=1")
            self.worker._expire()
        replay = self.worker.handle(job)
        self.assertEqual("SUCCESS", replay["status"])
        self.assertEqual([], replay["logs"])

    def test_concurrent_replay_busy_cancel_and_restart(self) -> None:
        with ThreadPoolExecutor(2) as pool:
            for row in pool.map(self.worker.handle, [self.job] * 6):
                self.assertEqual("RUNNING", row["status"])
        with self.assertRaisesRegex(TaskExecutionException, "WORKER_BUSY"):
            self.worker.handle(dict(self.job, dispatchId="another"))
        with self.assertRaisesRegex(TaskExecutionException, "DISPATCH_CONFLICT"):
            self.worker.handle(dict(self.job, script="different"))
        self.worker.handle({"action": "cancel", "dispatchId": "id"})
        self.assertEqual("KILLED", self.wait()["status"])
        self.worker.close()
        self.worker = self.start_worker()
        self.assertEqual("KILLED", self.worker.handle(self.job)["status"])
        with self.assertRaisesRegex(TaskExecutionException, "DISPATCH_NOT_FOUND"):
            self.worker.handle({"action": "status", "dispatchId": "new"})

    def test_pinned_worker_before_submit(self) -> None:
        with self.assertRaisesRegex(TaskExecutionException, "WORKER_CHANGED"):
            self.worker.handle(dict(self.job, workerId="another"))
        with self.assertRaisesRegex(TaskExecutionException, "DISPATCH_NOT_FOUND"):
            self.worker.handle({"action": "status", "dispatchId": "id"})
        self.worker.handle(dict(self.job, workerId="synthetic", script="ok"))
        self.assertEqual("SUCCESS", self.wait()["status"])

    def test_orphan_is_never_replayed(self) -> None:
        self.worker.handle(self.job)
        self.worker.close()
        import sqlite3
        db = sqlite3.connect(self.root / "dispatch.sqlite")
        with db:
            db.execute("UPDATE attempt SET status='RUNNING' WHERE id='id'")
        db.close()
        self.worker = self.start_worker()
        self.assertEqual("LOST", self.worker.handle(self.job)["status"])

    def test_redaction_log_limits_and_paging(self) -> None:
        class ManyLogs(EchoExecutor):
            type = "MANY"

            def execute(self, context):
                context.log("value=" + context.request.script)
                context.log("Authorization: example")
                context.log("-----BEGIN SYNTHETIC-----")
                context.log("must-hide")
                context.log("-----END SYNTHETIC-----")
                for index in range(200):
                    context.log(str(index))
                return super().execute(context)

        self.registry.register(ManyLogs)
        self.worker.handle(dict(self.job, type="MANY", script=self.secret))
        page = self.wait()
        self.assertTrue(page["hasMore"])
        self.assertNotIn(self.secret, json.dumps(page))
        self.assertNotIn("example", json.dumps(page))
        self.assertNotIn("must-hide", json.dumps(page))
        rows = page["logs"]
        while page["hasMore"]:
            page = self.worker.handle({"action": "status", "dispatchId": "id", "after": rows[-1]["seq"]})
            rows += page["logs"]
        self.assertEqual(list(range(1, LOG_PIECES + 1)), [r["seq"] for r in rows])
        self.assertEqual("[LOG_LIMIT]", rows[-1]["message"])

    def test_mtls_hmac_nonce_and_protocol(self) -> None:
        certs = generate_ephemeral_pki(self.root)
        tls, mutual = worker_server.create_server_ssl_context(
            str(certs["server_cert"]), str(certs["server_key"]), str(certs["ca_cert"]))
        config = worker_server.WorkerConfig(self.secret, Path(worker_server.__file__),
                                            mtls_enabled=mutual)
        server = worker_server.BackfillWorkerHTTPServer(("127.0.0.1", 0), config, tls)
        self.addCleanup(server.server_close)
        server.enable_offline(self.worker)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.shutdown)
        client = ssl.create_default_context(cafile=str(certs["ca_cert"]))
        client.load_cert_chain(str(certs["client_cert"]), str(certs["client_key"]))

        def post(payload: dict, nonce: str) -> tuple[int, dict]:
            content = json.dumps(payload).encode()
            ts = str(int(time.time()))
            signature = worker_server.compute_worker_hmac(self.secret, ts, nonce, content)
            connection = http.client.HTTPSConnection("127.0.0.1", server.server_port,
                                                     context=client, timeout=5)
            try:
                connection.request("POST", "/api/v1/worker/offline", content, headers={
                    "X-BDP-Worker-Timestamp": ts, "X-BDP-Worker-Nonce": nonce,
                    "X-BDP-Worker-Signature": signature,
                })
                response = connection.getresponse()
                return response.status, json.loads(response.read())
            finally:
                connection.close()

        self.assertEqual("synthetic", post({"action": "heartbeat"}, "first")[1]["workerId"])
        code, result = post(self.job, "second")
        self.assertEqual(200, code)
        self.assertEqual("RUNNING", result["status"])
        self.assertEqual("REPLAY_DETECTED", post(self.job, "second")[1]["errorCode"])
        self.assertEqual("CANCEL_REQUESTED", post({"action": "cancel", "dispatchId": "id"},
                                                  "third")[1]["status"])
        self.assertEqual("KILLED", self.wait()["status"])
        self.assertEqual("KILLED", post({"action": "status", "dispatchId": "id"}, "fourth")[1]["status"])
