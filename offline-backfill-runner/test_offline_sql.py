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
        with self.assertRaisesRegex(sql.SqlRejected, "QUERY_CANCELLED"):
            sql._hive_query(self.cursor, "SELECT 1", lambda: True)
        self.cursor.cancel.assert_called_once()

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
