"""受信任 SQL 子進程。只透過匿名管線接收單一資料源，禁止將結果列或驅動訊息寫入日誌。"""

from __future__ import annotations

import json
import os
import re
import ssl
import sys
import threading
import time
import uuid
from collections.abc import Callable
from contextlib import closing
from pathlib import Path
from typing import Any

MYSQL = "MYSQL_SQL"
HIVE = "HIVE_SQL"
ANALYTIC_PREFIX = {"DORIS_SQL": "doris-cluster-", "STARROCKS_SQL": "starrocks-cluster-"}
FORBIDDEN = "CONTROL_PLANE_DB_FORBIDDEN"
SERVER_ERROR = "SQL_EXECUTION_FAILED"
ERROR_CODES = frozenset({
    FORBIDDEN, SERVER_ERROR, "QUERY_CANCELLED", "CLUSTER_MISMATCH", "UNSAFE_SQL",
    "TLS_REQUIRED", "SQL_DRIVER_UNAVAILABLE", "SQL_CANCEL_UNCONFIRMED",
    "HS2_CONNECTION_FAILED", "CLUSTER_IDENTITY_UNAVAILABLE",
})


class SqlRejected(Exception):
    """僅使用預定義代碼描述拒絕，例外鏈及原始 SQL 不跨進程傳輸。"""


def validate_scope(source: dict, metadata: dict) -> None:
    """管理設定與實際連線缺一不可。拒絕同實體上的其他庫及控制面帳號。"""
    try:
        remote = uuid.UUID(source["physicalClusterId"])
        control = uuid.UUID(metadata["uuid"])
        invalid = (not remote.int or not control.int or remote == control
                   or not metadata["user"].strip() or not metadata["database"].strip()
                   or source["database"].casefold() == metadata["database"].casefold()
                   or source["user"].casefold() in ("root", metadata["user"].casefold()))
    except (ValueError, KeyError, TypeError, AttributeError) as exc:
        raise SqlRejected(FORBIDDEN) from exc
    if invalid:
        raise SqlRejected(FORBIDDEN)


def _verify_mysql(cursor: Any, source: dict, metadata: dict) -> None:
    validate_scope(source, metadata)
    cursor.execute("SELECT @@server_uuid, DATABASE(), CURRENT_USER(), CURRENT_ROLE()")
    server_id, database, account, roles = cursor.fetchone()
    if (str(server_id).casefold() != source["physicalClusterId"].casefold()
            or database != source["database"]
            or str(account).split("@", 1)[0] != source["user"] or roles != "NONE"):
        raise SqlRejected(FORBIDDEN)
    # SHOW GRANTS 無法證明角色繼承及萬用字元的精確範圍。只准許單一庫的直接 DML。
    cursor.execute("SHOW GRANTS FOR CURRENT_USER")
    expected = database.replace("_", "\\_")
    local = False
    for (grant,) in cursor.fetchall():
        match = re.fullmatch(r"GRANT (.+?) ON (\*\.\*|" + r"\x60([^\x60]+)\x60\.\*) "
                             r"TO \x60[^\x60]+\x60@\x60[^\x60]+\x60", grant)
        if not match:
            raise SqlRejected(FORBIDDEN)
        if match[1] == "USAGE" and match[2] == "*.*":
            continue
        privileges = {p.strip() for p in match[1].split(",")}
        if match[3] != expected or not privileges <= {"SELECT", "INSERT", "UPDATE", "DELETE"}:
            raise SqlRejected(FORBIDDEN)
        local = True
    if not local:
        raise SqlRejected(FORBIDDEN)


def verify_connection(cursor: Any, source: dict, metadata: dict) -> None:
    """在即將執行任務的同一條連線複驗目標，防止預檢後 DNS 或連線目標漂移。"""
    kind = source["type"]
    if kind == MYSQL:
        _verify_mysql(cursor, source, metadata)
    elif kind == HIVE:
        # HS2 無可攜式叢集 UUID，使用受信任來源對映、TLS 服務名稱及目前庫共同驗證。
        cursor.execute("SELECT current_database()")
        if cursor.fetchone()[0] != source["database"]:
            raise SqlRejected("CLUSTER_MISMATCH")
    else:
        try:
            cursor.execute("SHOW FRONTENDS")
        except _connection_errors() as exc:
            # 普通讀取權限不代表可核對物理集群；不能以 SELECT 成功替代此步驟。
            if kind == "STARROCKS_SQL" and exc.args and exc.args[0] == 5203:
                raise SqlRejected("CLUSTER_IDENTITY_UNAVAILABLE") from None
            raise
        fields = [item[0].lower() for item in cursor.description]
        if "clusterid" not in fields:
            raise SqlRejected("CLUSTER_MISMATCH")
        ids = {ANALYTIC_PREFIX[kind] + str(row[fields.index("clusterid")]) for row in cursor.fetchall()}
        if ids != {source["physicalClusterId"]}:
            raise SqlRejected("CLUSTER_MISMATCH")


def statements(script: str, source: dict, metadata: dict) -> list[str]:
    """在子進程分割語句，DB 驅動不開啟任意多語句協定。MySQL 採受限 DML 子集。"""
    import sqlparse
    from sqlparse import tokens

    queries = sqlparse.split(script, strip_semicolon=True)
    if not queries or len(queries) > 256:
        raise SqlRejected("UNSAFE_SQL")
    if source["type"] != MYSQL:
        return queries

    validate_scope(source, metadata)
    forbidden_names = {metadata["database"].casefold(), "mysql", "sys",
                       "performance_schema", "information_schema"}
    for query in queries:
        # 版本註解可能在伺服器端變成 SQL；拒絕此類隱式執行及會變更連線範圍的指令。
        if "/*!" in query or "/*M!" in query or "\x00" in query:
            raise SqlRejected("UNSAFE_SQL")
        parsed = sqlparse.parse(query)
        if len(parsed) != 1 or parsed[0].get_type() not in {"SELECT", "INSERT", "UPDATE", "DELETE"}:
            raise SqlRejected("UNSAFE_SQL")
        for token in parsed[0].flatten():
            if token.ttype in tokens.Comment or token.ttype in tokens.Literal.String.Single:
                continue
            name = token.value.strip(chr(96) + '"').casefold()
            if name in forbidden_names:
                raise SqlRejected(FORBIDDEN)
            if name in {"load_file", "outfile", "dumpfile", "procedure"}:
                raise SqlRejected("UNSAFE_SQL")
    return queries


def connect(source: dict, timeout: int) -> Any:
    """校驗服務端 CA 與主機名稱。Hive 使用 Thrift TLS 加 SASL，認證不降級。"""
    tls = ssl.create_default_context(cafile=source["caFile"])
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    if source["type"] == HIVE:
        from pyhive import hive
        from thrift.transport.TSSLSocket import TSSLSocket
        from thrift_sasl import TSaslClientTransport

        class SafeTlsSocket(TSSLSocket):
            """PyHive 在 open 失敗時仍會 close，避免空句柄掩蓋原始握手錯誤。"""

            def close(self) -> None:
                if self.handle is not None:
                    super().close()

        transport = SafeTlsSocket(source["host"], source["port"], ssl_context=tls,
                                  server_hostname=source["host"])
        transport.setTimeout(timeout * 1000)
        auth = source["auth"]
        mechanism = "GSSAPI" if auth == "KERBEROS" else "PLAIN"
        sasl = TSaslClientTransport(
            lambda: hive.get_installed_sasl(
                source["host"], mechanism, source.get("service", "hive"),
                source["user"], source.get("password")),
            mechanism, transport)
        try:
            return hive.Connection(username=source["user"], database=source["database"],
                                   thrift_transport=sasl)
        except _connection_errors():
            raise SqlRejected("HS2_CONNECTION_FAILED") from None

    import pymysql
    from pymysql.constants import CLIENT

    class TlsConnection(pymysql.connections.Connection):
        """PyMySQL 在服務端未宣告 SSL 時可回退明文，必須在傳送認證之前拒絕。"""

        def _request_authentication(self) -> None:
            if not self.ssl or not self.server_capabilities & CLIENT.SSL:
                raise SqlRejected("TLS_REQUIRED")
            super()._request_authentication()

    return TlsConnection(host=source["host"], port=source["port"], user=source["user"],
                         password=source["password"], database=source["database"],
                         ssl=tls, connect_timeout=min(timeout, 10), read_timeout=timeout,
                         write_timeout=timeout, local_infile=False, autocommit=False,
                         cursorclass=pymysql.cursors.SSCursor)


def _hive_query(cursor: Any, sql: str, cancelled: Callable[[], bool]) -> int:
    from TCLIService.ttypes import TOperationState as State

    cursor.execute(sql, async_=True)
    while True:
        if cancelled():
            cursor.cancel()
            # CancelOperation acknowledges a request, not the remote operation's state.
            if cursor.poll().operationState == State.CANCELED_STATE:
                raise SqlRejected("QUERY_CANCELLED")
            raise SqlRejected("SQL_CANCEL_UNCONFIRMED")
        state = cursor.poll().operationState
        if state == State.FINISHED_STATE:
            return max(cursor.rowcount or 0, 0)
        if state not in (State.INITIALIZED_STATE, State.RUNNING_STATE, State.PENDING_STATE):
            raise SqlRejected(SERVER_ERROR)
        time.sleep(0.1)


def _connection_errors() -> tuple[type[Exception], ...]:
    """SQL 子進程的驅動錯誤邊界。未安裝選配 Hive 套件不影響 MySQL 的錯誤分類。"""
    errors = (OSError, ValueError, RuntimeError, LookupError, TypeError, SqlRejected)
    try:
        from pymysql import Error as MySqlError

        errors += (MySqlError,)
    except ImportError:
        pass
    try:
        from pyhive.exc import Error as HiveError
        from thrift.Thrift import TException

        errors += (HiveError, TException)
    except ImportError:
        return errors
    return errors


def _engine_interrupted(kind: str, exc: Exception) -> bool:
    """Only the target driver's interrupt response, never a generic server error."""
    from pymysql import MySQLError

    if not isinstance(exc, MySQLError) or len(exc.args) < 2:
        return False
    code, detail = exc.args[:2]
    if not isinstance(detail, str):
        return False
    if kind == MYSQL:
        return code == 1317
    if kind != "DORIS_SQL" or code != 1105:
        return False
    # Doris may append a numeric client address. Validate it without logging it.
    import ipaddress

    match = re.search(
        r"(?:^|\[CANCELLED\]\s*|detailMessage\s*=\s*)cancel query by user"
        r"(?: from (?P<host>[0-9.]{7,15}|\[[0-9a-f:]{2,39}\]):(?P<port>[0-9]{1,5}))?[.!]?\s*\Z",
        detail, re.IGNORECASE)
    if not match:
        return False
    if match["host"] is None:
        return True
    try:
        ipaddress.ip_address(match["host"].strip("[]"))
        return 0 < int(match["port"]) <= 65535
    except ValueError:
        return False


def _cancel_query(stopped: threading.Event, cancelled: Callable[[], bool], source: dict,
                  connection_id: int, metadata: dict, issued: threading.Event,
                  acknowledged: threading.Event) -> None:
    """僅取消同一帳號、同一實體上的本次查詢。若無法確認，外層仍會清理本地進程。"""
    while not stopped.wait(0.05):
        if cancelled():
            try:
                with closing(connect(source, 2)) as connection, closing(connection.cursor()) as cursor:
                    verify_connection(cursor, source, metadata)
                    if not stopped.is_set():
                        issued.set()
                        cursor.execute("KILL QUERY %s", (connection_id,))
                        acknowledged.set()
            except _connection_errors():
                # 此執行緒不得將含連線資訊的 traceback 寫至 stderr。
                print("SQL_CANCEL_UNCONFIRMED", flush=True)
            return


def _drain_rows(cursor: Any, cancelled: Callable[[], bool]) -> int | None:
    """SSCursor 回報的 rowcount 可能是未知值。只計已讀批次，不取樣、不另送查詢。"""
    total = 0
    while True:
        batch = cursor.fetchmany(512)
        if not batch:
            # PyMySQL EOF returns an empty sequence. A missing response isn't EOF.
            return total if isinstance(batch, (list, tuple)) and total < 2**63 else None
        if cancelled():
            raise SqlRejected("SQL_CANCEL_UNCONFIRMED")
        total += len(batch)
        del batch  # Drop references before the next fetch.


def _stats(cursor: Any, query: str, count: Any, returned: int | None) -> str:
    # PyMySQL populates has_next on both OK and EOF. A procedure can produce
    # several result sets even when the script contains only one statement.
    if getattr(getattr(cursor, "_result", None), "has_next", None) != 0:
        return "UNKNOWN"
    if cursor.description:
        return f"PRESENT {returned}" if returned is not None else "UNKNOWN"
    if cursor.description is not None:
        return "UNKNOWN"
    # The zero on DDL/session OK packets is not a DML counter. Unrecognised
    # syntax (including executable comments) gets no inferred impact.
    if (type(count) is int and 0 <= count < 2**63 and
            re.match(r"\s*(?:INSERT|UPDATE|DELETE)\b", query, re.IGNORECASE | re.ASCII)):
        return f"NONE {count}"
    return "NONE"


def execute(payload: dict, cancelled: Callable[[], bool]) -> int:
    """先查核來源再執行。僅在每個語句成功後提交，失敗關閉連線，不假設 DDL 可回滾。"""
    source, metadata = payload["source"], payload["metadata"]
    queries = [] if payload["probe"] else statements(payload["script"], source, metadata)
    hive = source["type"] == HIVE
    affected = 0
    stats = "UNKNOWN"  # HS2, multiple statements and incomplete counters cannot prove a total.
    with closing(connect(source, payload["timeout"])) as connection, closing(connection.cursor()) as cursor:
        verify_connection(cursor, source, metadata)
        if not queries:
            return 0
        stopped = threading.Event()
        issued, acknowledged = threading.Event(), threading.Event()
        if not hive:
            threading.Thread(target=_cancel_query, daemon=True, args=(
                stopped, cancelled, source, connection.thread_id(), metadata, issued, acknowledged)).start()
        try:
            for index, sql in enumerate(queries, start=1):
                if cancelled():
                    raise SqlRejected("SQL_CANCEL_UNCONFIRMED")
                if hive:
                    affected += _hive_query(cursor, sql, cancelled)
                else:
                    try:
                        count = cursor.execute(sql)
                        returned = None
                        if cursor.description:
                            returned = _drain_rows(cursor, cancelled)
                        elif type(count) is int and count > 0:
                            affected += count
                        if len(queries) == 1:
                            stats = _stats(cursor, sql, count, returned)
                    except _connection_errors() as exc:
                        # The interrupted query may return just before the KILL acknowledgement.
                        # A late cancel cannot reclassify an independent failure.
                        if (issued.is_set() and cancelled() and _engine_interrupted(source["type"], exc)
                                and acknowledged.wait(0.5)):
                            raise SqlRejected("QUERY_CANCELLED") from None
                        raise
                print("statement", index, "affected", affected, flush=True)
            if cancelled():
                raise SqlRejected("SQL_CANCEL_UNCONFIRMED")
            if not hive:
                connection.commit()
            # Private child pipe, not a task log. Retain the original rows and
            # statement protocol for older parents and partial-replay checks.
            print("stats v1", stats)
            return affected
        finally:
            stopped.set()


def _limit_linux_child(parent: int, timeout: int) -> None:
    """在載入資料庫驅動前設定硬限制。父進程已退出或限制設定失敗時禁止連線。"""
    import ctypes
    import resource
    import signal

    # 避免在多執行緒 Worker 的 fork 與 exec 之間執行 preexec_fn。
    parent_death_signal = 1
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(parent_death_signal, signal.SIGKILL, 0, 0, 0) != 0 or os.getppid() != parent:
        raise SqlRejected("SQL_EXECUTION_FAILED")
    memory = 512 * 1024 * 1024
    resource.setrlimit(resource.RLIMIT_AS, (memory, memory))
    resource.setrlimit(resource.RLIMIT_CPU, (timeout + 3, timeout + 3))


def main() -> int:
    """子進程訊息採固定格式。驅動錯誤一律轉為分類，不輸出底層訊息或 SQL。"""
    try:
        payload = json.load(sys.stdin)
        if sys.platform.startswith("linux"):
            _limit_linux_child(payload["parent"], payload["timeout"])
        rows = execute(payload, Path("cancel").exists)
        print("rows", rows)
        return 0
    except SqlRejected as exc:
        print(str(exc))
    except ImportError:
        print("SQL_DRIVER_UNAVAILABLE")
    except _connection_errors():
        print(SERVER_ERROR)
    return 1


if __name__ == "__main__":
    sys.exit(main())
