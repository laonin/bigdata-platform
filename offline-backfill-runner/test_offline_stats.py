"""Synthetic SQL packets, isolated process pipes and disposable dispatch state."""

from __future__ import annotations

import io
import json
import sqlite3
import sys
import tempfile
import time
import unittest
from contextlib import closing, redirect_stdout
from pathlib import Path
from unittest.mock import MagicMock, patch

import offline_sql
import worker_server
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskTypeExecutorRegistry
from offline_process import ProcessRuntime, SqlExecutor


class RowStatsTest(unittest.TestCase):
    def setUp(self):
        self.cursor = MagicMock()
        self.cursor._result.has_next = 0
        self.cursor.description = None
        self.cursor.execute.return_value = 0
        self.conn = MagicMock()
        self.conn.cursor.return_value = self.cursor

    def child(self, *queries, kind="MYSQL_SQL"):
        # Exercise the real SQL runner and its stdout protocol, replacing the
        # splitter and the network driver only. No SQL reaches a database.
        payload = {"source": {"type": kind}, "metadata": {}, "timeout": 3,
                   "script": ";".join(queries), "probe": False, "parent": 1}
        stream = io.StringIO()
        with (patch.object(offline_sql, "statements", return_value=queries),
              patch.object(offline_sql, "connect", return_value=self.conn),
              patch.object(offline_sql, "verify_connection"),
              patch.object(offline_sql, "_cancel_query"),
              patch.object(offline_sql, "_hive_query", return_value=0),
              patch.object(offline_sql, "_limit_linux_child"),
              patch("sys.stdin", io.StringIO(json.dumps(payload))), redirect_stdout(stream)):
            code = offline_sql.main()
        return stream.getvalue(), code

    def test_stream_counts_without_persisting_data_or_trusting_execute(self):
        self.cursor.description = [("test_field",)]
        self.cursor.execute.return_value = 2**64 - 1  # SSCursor unknown
        for n in (0, 2, 512, 1025):
            with self.subTest(n=n):
                self.cursor.fetchmany.side_effect = [
                    [("private-test-value",)] * min(512, n - offset)
                    for offset in range(0, n, 512)] + [()]
                text, code = self.child("SELECT test_field FROM synthetic")
                self.assertEqual(0, code)
                self.assertNotIn("private-test-value", text)
                self.assertIn(f"stats v1 PRESENT {n}\n", text)
                self.assertIn("statement 1 affected 0\n", text)
                self.assertIn("rows 0\n", text)
                self.cursor.fetchmany.assert_called_with(512)

    def test_pymysql_sscursor_uses_actual_eof_and_ok_packets(self):
        from pymysql.connections import MySQLResult
        from pymysql.cursors import SSCursor
        from pymysql.protocol import MysqlPacket

        for n in (0, 2):
            with self.subTest(returned=n):
                result = MySQLResult(self.conn)
                result.description = [("synthetic",)]
                result.converters = [(None, None)]
                result.affected_rows = 2**64 - 1
                result.unbuffered_active = True
                self.conn._result = result
                self.conn._read_packet.side_effect = [
                    *[MysqlPacket(b"\x03abc", "utf8") for _ in range(n)],
                    MysqlPacket(b"\xfe\x00\x00\x00\x00", "utf8")]
                self.conn.cursor.return_value = SSCursor(self.conn)
                text, code = self.child("SELECT a FROM synthetic")
                self.assertEqual(0, code)
                self.assertEqual(0, result.has_next)
                self.assertIn(f"stats v1 PRESENT {n}\n", text)
                self.assertNotIn("abc", text)
            with self.subTest(affected=n):
                result = MySQLResult(self.conn)
                result._read_ok_packet(MysqlPacket(bytes([0, n, 0, 0, 0, 0, 0]), "utf8"))
                self.conn._result = result
                self.conn.cursor.return_value = SSCursor(self.conn)
                text, code = self.child("INSERT INTO synthetic SELECT a FROM another")
                self.assertEqual(0, code)
                self.assertIn(f"stats v1 NONE {n}\n", text)
                self.assertIn(f"rows {n}\n", text)

    def test_dml_does_not_turn_missing_or_bad_metrics_into_known_zero(self):
        for count in (0, 1, 2**63 - 1, -1, None, True, 1.5, 2**63):
            with self.subTest(count=count):
                self.cursor.execute.return_value = count
                text, code = self.child("UPDATE synthetic SET a=2")
                self.assertEqual(0, code)
                expected = f" {count}" if type(count) is int and 0 <= count < 2**63 else ""
                self.assertIn(f"stats v1 NONE{expected}\n", text)
        self.cursor.execute.return_value = 0
        self.assertIn("stats v1 NONE\n", self.child("CREATE TABLE demo(a int)", kind="DORIS_SQL")[0])
        self.assertIn("stats v1 NONE 0\n", self.child("DELETE FROM synthetic WHERE a=1")[0])
        self.assertIn("stats v1 NONE\n", self.child("/* UPDATE */ CREATE TABLE demo(a int)", kind="DORIS_SQL")[0])

    def test_multiple_statements_and_hive_remain_unknown(self):
        self.cursor.execute.return_value = 2
        text, code = self.child("INSERT INTO synthetic VALUES (1)", "UPDATE synthetic SET a=2")
        self.assertEqual(0, code)
        self.assertIn("statement 1 affected 2\nstatement 2 affected 4\n", text)
        self.assertIn("rows 4\n", text)
        self.assertIn("stats v1 UNKNOWN\n", text)
        self.assertIn("stats v1 UNKNOWN\n", self.child("SELECT 1", kind="HIVE_SQL")[0])

    def test_no_complete_evidence_for_partial_or_unknown_packets(self):
        self.cursor.description = [("synthetic",)]
        for more in (8, None):
            self.cursor._result.has_next = more
            self.cursor.fetchmany.side_effect = [[(1,)], ()]
            self.assertIn("stats v1 UNKNOWN\n", self.child("SELECT 1")[0])
        self.cursor._result.has_next = 0
        self.cursor.fetchmany.side_effect = [[(1,)], None]
        self.assertIn("stats v1 UNKNOWN\n", self.child("SELECT 1")[0])
        self.cursor.fetchmany.side_effect = [[(1,)], OSError("synthetic failure")]
        text, code = self.child("SELECT 1")
        self.assertEqual(1, code)
        self.assertNotIn("stats ", text)
        self.assertNotIn("synthetic failure", text)

    def test_commit_failure_keeps_completion_evidence_only(self):
        self.cursor.execute.return_value = 1
        self.conn.commit.side_effect = OSError("private")
        text, code = self.child("INSERT INTO synthetic VALUES (1)")
        self.assertEqual(1, code)
        self.assertIn("statement 1 affected 1\n", text)
        self.assertNotIn("stats ", text)

    def test_later_statement_failure_does_not_replace_partial_replay_marker(self):
        self.cursor.execute.side_effect = [0, OSError("private")]
        text, code = self.child("UPDATE synthetic SET a=1", "DELETE FROM synthetic")
        self.assertEqual(1, code)
        self.assertEqual("statement 1 affected 0\nSQL_EXECUTION_FAILED\n", text)

    def test_worker_upgrade_status_replay_and_legacy_readback(self):
        self.cursor.description = [("synthetic",)]
        self.cursor.fetchmany.side_effect = [[("private",), ("private",)], ()]
        text, code = self.child("SELECT test_field FROM synthetic")
        self.assertEqual(0, code)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            path = root / "dispatch.sqlite"
            with closing(sqlite3.connect(path)) as db, db:
                db.execute("""CREATE TABLE attempt(id TEXT PRIMARY KEY, digest TEXT NOT NULL,
                    status TEXT NOT NULL, affected INTEGER DEFAULT 0, error TEXT, finished INTEGER)""")
                db.execute("INSERT INTO attempt(id,digest,status) VALUES('legacy','old','SUCCESS')")
            job = dict(action="submit", type="MYSQL_SQL", script="synthetic",
                       timeoutSeconds=8, dispatchId="fixture")
            registry = self.registry(text)
            with closing(OfflineDispatcher(root, "fixture", 1, registry, "placeholder")) as worker:
                self.assertNotIn("stats", worker.handle(dict(action="status", dispatchId="legacy")))
                self.assertNotIn("stats", worker.handle(job))
                result = self.terminal(worker)
                self.assertEqual("SUCCESS", result["status"])
                self.assertEqual({"version": 1, "resultSet": "PRESENT", "returnedRows": 2}, result["stats"])
                self.assertEqual(0, result["affectedRows"])
                self.assertEqual([{"seq": 1, "message": "statement 1 affected 0"}], result["logs"])
            # Same SQL used by the previous release, including named inserts.
            with closing(sqlite3.connect(path)) as db, db:
                self.assertEqual(("SUCCESS", 0, None), db.execute(
                    "SELECT status,affected,error FROM attempt WHERE id='fixture'").fetchone())
                db.execute("INSERT INTO attempt(id,digest,status) VALUES('older','old','RUNNING')")
                db.execute("UPDATE attempt SET status='SUCCESS',affected=1 WHERE id='older'")
                db.execute("UPDATE attempt SET finished=1 WHERE id='fixture'")
                self.assertNotIn("private", "\n".join(db.iterdump()))
            with closing(OfflineDispatcher(root, "fixture", 1, registry, "placeholder")) as worker:
                replay = worker.handle(job)
                self.assertEqual(result["stats"], replay["stats"])
                self.assertEqual([], replay["logs"])
                self.assertNotIn("stats", worker.handle(dict(action="status", dispatchId="older")))

    @staticmethod
    def registry(text, exit_code=0):
        runtime = ProcessRuntime(sys.executable, worker_server.WindowsJob, worker_server.terminate_process_tree)

        class SyntheticSql(SqlExecutor):
            def validate(self, request):
                pass  # This test-only child echoes a fixed protocol, no driver or real source.

            def prepare(self, context):
                self._command = [sys.executable, "-I", "-c",
                                 "import sys;sys.stdout.buffer.write(sys.stdin.buffer.read());"
                                 f"sys.exit({exit_code})"]
                self._input = text.encode()

        registry = TaskTypeExecutorRegistry()
        registry.register(lambda: SyntheticSql("MYSQL_SQL", runtime))
        return registry

    @staticmethod
    def terminal(worker):
        until = time.monotonic() + 10
        while time.monotonic() < until:
            result = worker.handle(dict(action="status", dispatchId="fixture"))
            if result["status"] != "RUNNING":
                return result
            time.sleep(0.01)
        raise AssertionError("fixture did not finish")

    def test_payload_only_on_success_and_never_derived_from_legacy_rows(self):
        for lines, code, expected in (
            ("rows 0", 0, None),
            ("stats v1 PRESENT 0\nrows 0", 0, {"version": 1, "resultSet": "PRESENT", "returnedRows": 0}),
            ("stats v1 NONE 0\nrows 0", 0, {"version": 1, "resultSet": "NONE", "affectedRows": 0}),
            ("stats v1 NONE 9223372036854775807\nrows 9223372036854775807", 0,
             {"version": 1, "resultSet": "NONE", "affectedRows": 2**63 - 1}),
            ("stats v1 NONE\nrows 0", 0, {"version": 1, "resultSet": "NONE"}),
            ("stats v1 UNKNOWN\nrows 0", 0, {"version": 1, "resultSet": "UNKNOWN"}),
            ("stats v1 NONE 1\nrows 1", 1, None),
            ("stats v2 NONE 0\nrows 0", 0, None),
            ("stats v1 NONE 9223372036854775808\nrows 0", 0, None),
            ("stats v1 UNKNOWN 0\nrows 0", 0, None),
            ("stats v1 PRESENT -1\nrows 0", 0, None),
            ("stats v1 NONE 1\nstats v1 NONE 0\nrows 0", 0, None),
        ):
            with self.subTest(lines=lines), tempfile.TemporaryDirectory() as temp, closing(
                    OfflineDispatcher(Path(temp), "fixture", 1, self.registry(lines, code), "placeholder")) as worker:
                worker.handle(dict(action="submit", type="MYSQL_SQL", dispatchId="fixture",
                                   timeoutSeconds=8, script="synthetic"))
                result = self.terminal(worker)
                self.assertEqual("SUCCESS" if code == 0 else "FAILED", result["status"])
                self.assertEqual(expected, result.get("stats"))
                if expected and "affectedRows" in expected:
                    self.assertEqual(expected["affectedRows"], result["affectedRows"])
                self.assertEqual([], result["logs"])
