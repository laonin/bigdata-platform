"""SQL 方言、身分圍欄、語句切割、取消與資源回收契約。"""

from __future__ import annotations

import unittest
import uuid
from unittest.mock import MagicMock, patch

import offline_sql as sql
from offline_process import SQL_TYPES


class SqlContractTest(unittest.TestCase):
    def setUp(self) -> None:
        self._reset_source()

    def _reset_source(self) -> None:
        self.source = {"type": "MYSQL_SQL", "physicalClusterId": str(uuid.uuid4()),
                       "database": "warehouse", "user": "reader"}
        self.metadata = {"uuid": str(uuid.uuid4()), "database": "management", "user": "app"}
        self.server = (self.source["physicalClusterId"], "warehouse", "reader@%", "NONE")
        self.cursor = MagicMock()
        self.cursor.fetchone.return_value = self.server
        self.cursor.fetchall.return_value = [
            ("GRANT USAGE ON *.* TO #reader#@#%#".replace("#", chr(96)),),
            ("GRANT SELECT ON #warehouse#.* TO #reader#@#%#".replace("#", chr(96)),),
        ]

    def test_physical_schema_user_and_roles_all_required(self) -> None:
        sql.verify_connection(self.cursor, self.source, self.metadata)
        for i, wrong in enumerate((self.metadata["uuid"], "other", "anonymous@%", "role")):
            with self.subTest(i=i), self.assertRaisesRegex(sql.SqlRejected, sql.FORBIDDEN):
                identity = list(self.server)
                identity[i] = wrong
                self.cursor.fetchone.return_value = identity
                sql.verify_connection(self.cursor, self.source, self.metadata)
        for field in self.metadata:
            with self.subTest(field=field), self.assertRaisesRegex(sql.SqlRejected, sql.FORBIDDEN):
                sql.validate_scope(self.source, {**self.metadata, field: ""})

    def test_reject_broad_grants(self) -> None:
        for grant in ("ALL PRIVILEGES ON *.*", "SELECT ON #management#.*",
                      "FILE ON *.*", "SELECT ON #ware%#.*", "EXECUTE ON #warehouse#.*"):
            self.cursor.fetchall.return_value = [
                (("GRANT " + grant + " TO #reader#@#%#").replace("#", chr(96)),)]
            with self.subTest(grant=grant), self.assertRaisesRegex(sql.SqlRejected, sql.FORBIDDEN):
                sql.verify_connection(self.cursor, self.source, self.metadata)

    def test_cross_schema_and_dangerous_statements(self) -> None:
        for statement in ("SELECT * FROM management.users", "USE warehouse",
                          "SELECT 1; DELETE FROM MANAGEMENT.events", "SELECT 1 INTO OUTFILE 'x'",
                          "SELECT 1 /*!40000 INTO OUTFILE 'x' */", "CALL mystery()"):
            with self.subTest(statement=statement), self.assertRaises(sql.SqlRejected):
                sql.statements(statement, self.source, self.metadata)

    def test_all_dialects_real_split_and_contracts(self) -> None:
        script = "INSERT INTO events VALUES (';'); INSERT INTO events VALUES ('ok');"
        for kind in SQL_TYPES:
            with self.subTest(kind=kind), patch.object(sql, "connect") as connect:
                self._reset_source()
                conn = connect.return_value
                conn.cursor.return_value = self.cursor
                self.cursor.reset_mock()
                self.cursor.description = None
                self.cursor.execute.return_value = 2
                source = dict(self.source, type=kind)
                if kind in sql.ANALYTIC_PREFIX:
                    self.cursor.description = [("ClusterId",)]
                    self.cursor.fetchall.return_value = [(20,)]
                    source["physicalClusterId"] = sql.ANALYTIC_PREFIX[kind] + "20"

                    def statement(query: str) -> int:
                        self.cursor.description = [("ClusterId",)] if query == "SHOW FRONTENDS" else None
                        return 2

                    self.cursor.execute.side_effect = statement
                if kind == sql.HIVE:
                    self.cursor.fetchone.return_value = ["warehouse"]
                    self.cursor.poll.return_value.operationState = 2
                    self.cursor.rowcount = 2
                payload = {"source": source, "metadata": self.metadata, "timeout": 1,
                           "probe": False, "script": script}
                with patch("builtins.print"):
                    self.assertEqual(4, sql.execute(payload, lambda: False))
                self.assertEqual([("INSERT INTO events VALUES (';')",),
                                  ("INSERT INTO events VALUES ('ok')",)],
                                 [c.args for c in self.cursor.execute.call_args_list[-2:]])
                self.cursor.close.assert_called_once()
                conn.close.assert_called_once()

    def test_hive_operation_cancel(self) -> None:
        from TCLIService.ttypes import TOperationState as State
        self.cursor.poll.return_value.operationState = State.CANCELED_STATE
        with self.assertRaisesRegex(sql.SqlRejected, "QUERY_CANCELLED"):
            sql._hive_query(self.cursor, "SELECT 1", lambda: True)
        self.cursor.cancel.assert_called_once()

    def test_hive_cancel_ack_does_not_confirm_remote_stop(self):
        from TCLIService.ttypes import TOperationState as State
        for state in (State.RUNNING_STATE, State.FINISHED_STATE, State.ERROR_STATE):
            self.cursor.poll.return_value.operationState = state
            with self.assertRaisesRegex(sql.SqlRejected, "^SQL_CANCEL_UNCONFIRMED$"):
                sql._hive_query(self.cursor, "SELECT 1", lambda: True)

    def test_doris_cancel_requires_exact_message_and_valid_numeric_origin(self):
        from pymysql.err import OperationalError
        prefix = "errCode = 2, detailMessage = cancel query by user from "
        for origin in ("127.0.0.1:39876", "[::1]:65535"):
            self.assertTrue(sql._engine_interrupted("DORIS_SQL", OperationalError(1105, prefix+origin)))
        for origin in ("invalid:8080", "127.0.0.999:80", "127.0.0.1:65536", "127.0.0.1:0",
                       "127.0.0.1", "127.0.0.1:123 extra", "127.0.0.1:123; SELECT"):
            self.assertFalse(sql._engine_interrupted("DORIS_SQL", OperationalError(1105, prefix+origin)))
        self.assertFalse(sql._engine_interrupted("STARROCKS_SQL", OperationalError(1105, prefix+"127.0.0.1:4")))

    def test_only_correlated_kill_and_interrupted_driver_error_are_confirmed(self):
        import threading
        from pymysql.err import OperationalError
        interrupted = OperationalError(1105, "errCode = 2, detailMessage = [CANCELLED]cancel query by user")
        payload = dict(source={"type": "DORIS_SQL"}, metadata={}, timeout=4,
                       script="SELECT 1", probe=False)
        for issued, ack, requested, err, expected in (
                (True, True, True, interrupted, True),
                (False, True, True, interrupted, False),
                (True, False, True, interrupted, False),
                (True, True, False, interrupted, False),
                (True, True, True, OperationalError(1105, "schema mismatch"), False),
                (True, True, True, OperationalError(1105, "parse failed: cancel query by user"), False),
                (True, True, True, OperationalError(1317, "cancel query by user"), False),
                (True, True, True, RuntimeError(1105, "cancel query by user"), False)):
            with self.subTest(issued=issued, ack=ack, requested=requested, expected=expected):
                ready = threading.Event()
                def watch(*args):
                    if issued:
                        args[-2].set()
                    if ack:
                        args[-1].set()
                    ready.set()
                def fail(_):
                    self.assertTrue(ready.wait(1))
                    raise err
                conn = MagicMock()
                conn.cursor.return_value.execute.side_effect = fail
                with (
                    patch.object(sql, "_cancel_query", watch),
                    patch.object(sql, "connect", return_value=conn),
                    patch.object(sql, "verify_connection"),
                    patch.object(sql, "statements", return_value=["SELECT 1"]),
                ):
                    check = self.assertRaisesRegex(sql.SqlRejected, "^QUERY_CANCELLED$") if expected else self.assertRaises(type(err))
                    with check:
                        sql.execute(payload, MagicMock(side_effect=[False, requested]))
                conn.commit.assert_not_called()

    def test_sql_interruption_keeps_status_and_unconfirmed_evidence(self):
        from offline_process import SqlExecutor, Status
        for status in (Status.KILLED, Status.TIMEOUT):
            for lines, failed, confirmed in (
                    (["QUERY_CANCELLED"], False, True),
                    (["QUERY_CANCELLED"], True, False),
                    (["SQL_CANCEL_UNCONFIRMED", "QUERY_CANCELLED"], False, False),
                    (["SQL_EXECUTION_FAILED"], False, False), ([], False, False)):
                executor = SqlExecutor("DORIS_SQL", MagicMock())
                context = MagicMock()
                for line in lines:
                    executor._line(context, line)
                result = executor._interruption_result(context, status, failed)
                self.assertEqual(status, result.status)
                self.assertEqual(status.value if confirmed else "SQL_CANCEL_UNCONFIRMED", result.error_code)
                self.assertEqual(confirmed, "SQL_CANCEL_CONFIRMED" in [x.args[0] for x in context.log.call_args_list])
                if not confirmed:
                    self.assertIn("SQL_CANCEL_UNCONFIRMED", [x.args[0] for x in context.log.call_args_list])

    def test_no_connection_or_script_leak_on_driver_error(self) -> None:
        import io
        import json

        payload = {"source": self.source, "metadata": self.metadata, "timeout": 1,
                   "probe": False, "script": "SELECT 1"}
        with patch.object(sql, "_limit_linux_child"), \
                patch("sys.stdin", io.StringIO(json.dumps(dict(payload, parent=1)))), \
                patch.object(sql, "connect", side_effect=RuntimeError("never disclose")), \
                patch("builtins.print") as out:
            self.assertEqual(1, sql.main())
            out.assert_called_once_with(sql.SERVER_ERROR)


    def test_restricted_olap_identity_is_not_a_query_permission(self) -> None:
        self.cursor.execute.side_effect = RuntimeError(5203, "private text")
        with self.assertRaisesRegex(sql.SqlRejected, "^CLUSTER_IDENTITY_UNAVAILABLE$"):
            sql.verify_connection(self.cursor, {"type": "STARROCKS_SQL"}, {})
        self.cursor.execute.assert_called_once_with("SHOW FRONTENDS")

    def test_hs2_failed_handshake_close_has_no_handle(self) -> None:
        class Socket:
            handle = None

            def __init__(self, *args, **kwargs):
                pass

            def setTimeout(self, value):
                pass

            def close(self):
                raise AttributeError("invalid close")

        def connect(username, database, thrift_transport):
            try:
                raise OSError("private text")
            finally:
                thrift_transport.close()

        hive = MagicMock()
        hive.hive.Connection = connect
        modules = {"pyhive": hive, "thrift.transport.TSSLSocket": MagicMock(TSSLSocket=Socket),
                   "thrift_sasl": MagicMock(TSaslClientTransport=lambda factory, mechanism, sock: sock)}
        with patch.dict("sys.modules", modules), patch("ssl.create_default_context"), \
                self.assertRaisesRegex(sql.SqlRejected, "^HS2_CONNECTION_FAILED$"):
            sql.connect(dict(self.source, type=sql.HIVE, host="localhost", port=1, caFile="", auth="LDAP"), 1)
