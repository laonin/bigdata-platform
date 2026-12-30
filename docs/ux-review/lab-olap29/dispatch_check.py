"""Dispatcher-only cases, called inside the single-use namespace in check.py."""
import json
import os
import secrets
import sys
import time
from contextlib import closing
from pathlib import Path

import pymysql
import offline_sql as sql
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskExecutionException
from offline_process import build_registry
from worker_server import WindowsJob, terminate_process_tree


def terminal(worker, key, expected):
    deadline = time.monotonic() + 40
    while time.monotonic() < deadline:
        result = worker.handle(dict(action="status", dispatchId=key))
        if result["status"] not in ("RUNNING", "CANCEL_REQUESTED"):
            logs = [item["message"] for item in result["logs"]]
            print(key, result["status"], result["errorCode"], result["affectedRows"], logs)
            assert result["status"] == expected
            assert not list(worker.root.glob("attempt-*"))
            return result
        time.sleep(.05)
    raise TimeoutError(key)


def rejected_probe(worker, request, expected):
    try:
        worker.handle(dict(request, action="probe"))
    except TaskExecutionException as exc:
        print("probe rejected", exc.code, exc.http)
        assert (exc.code, exc.http) == (expected, 403)
    else:
        raise AssertionError(f"Expected {expected} at probe")


def rejected_job(worker, job, expected):
    assert worker.handle(job)["status"] == "RUNNING"
    failed = terminal(worker, job["dispatchId"], "FAILED")
    assert (failed["errorCode"], failed["affectedRows"]) == (expected, 0)
    assert [item["message"] for item in failed["logs"]] == [expected]


def readback(src, expected):
    with closing(sql.connect(src, 15)) as db, closing(db.cursor()) as cur:
        # Independent lab observation. StarRocks direct SELECT is a fixture check only.
        if src["type"] == "DORIS_SQL":
            sql.verify_connection(cur, src, {})
        cur.execute("SELECT id,n FROM events29 ORDER BY id")
        rows = list(cur.fetchall())
        print("fresh TLS readback", rows)
        assert rows == expected


def sessions(cur):
    cur.execute("SHOW PROCESSLIST")
    names = [col[0].lower() for col in cur.description]
    return [dict(zip(names, row)) for row in cur.fetchall()]


def confirm_cancel(session, key):
    """Require both the successful kill and the target query's cancellation in this FE."""
    audit = Path("fe/log/fe.audit.log")
    kill_ok = query_cancelled = False
    # SHOW PROCESSLIST can omit leading zeroes in the two hexadecimal halves.
    def query_id(value):
        return tuple(part.lstrip("0").lower() for part in value.split("-"))

    seen = set()
    for _ in range(125):
        if audit.exists():
            with audit.open(encoding="utf-8") as log:
                for line in log:
                    if "KILL QUERY " not in line and f"pause29_{key}" not in line:
                        continue
                    fields = dict(part.split("=", 1) for part in line.strip().split("|") if "=" in part)
                    if fields.get("Stmt") == f"KILL QUERY {session['id']}":
                        kill_ok |= fields.get("State") == "OK"
                    if query_id(fields.get("QueryId", "")) == query_id(session["queryid"]):
                        query_cancelled |= (fields.get("State") == "ERR"
                                            and "cancel query by user" in fields.get("ErrorMessage", ""))
                    seen.add((fields.get("QueryId"), fields.get("State"), fields.get("ErrorCode")))
        if kill_ok and query_cancelled:
            print(key, "FE audit confirmed KILL QUERY and target cancellation")
            return
        time.sleep(.1)
    raise AssertionError((key, kill_ok, query_cancelled, seen))


def pause(worker, src, request, manual):
    key = "manual" if manual else "deadline"
    script = (f"SELECT SLEEP(8) AS pause29_{key} FROM events29 LIMIT 1; "
              "INSERT INTO events29 VALUES (3,13);")
    job = dict(request, action="submit", dispatchId=key, timeoutSeconds=25 if manual else 3,
               script=script)
    with closing(sql.connect(src, 15)) as db, closing(db.cursor()) as cur:
        sql.verify_connection(cur, src, {})
        assert worker.handle(job)["status"] == "RUNNING"
        stop = time.monotonic() + 5
        while time.monotonic() < stop:
            active = [r for r in sessions(cur) if f"pause29_{key}" in str(r["info"]).lower()
                      and str(r["command"]).lower() == "query"]
            if active:
                break
            if worker.handle(dict(action="status", dispatchId=key))["status"] != "RUNNING":
                break
            time.sleep(.05)
        if not active:
            terminal(worker, key, "KILLED" if manual else "TIMEOUT")
            raise AssertionError("Live query was not observed")
        session, = active
        started = time.monotonic()
        print(key, "FE observed", session["id"], session.get("queryid"))
        if manual:
            ack = worker.handle(dict(action="cancel", dispatchId=key))
            print("cancel", ack["status"])
            assert ack["status"] == "CANCEL_REQUESTED"
        result = terminal(worker, key, "KILLED" if manual else "TIMEOUT")
        assert result["errorCode"] == result["status"]
        while any(r["id"] == session["id"] for r in sessions(cur)):
            if time.monotonic() - started > 20:
                raise AssertionError("Query connection remained on FE")
            time.sleep(.1)
        print(key, "FE connection gone after", round(time.monotonic() - started, 2), "s")
        confirm_cancel(session, key)
        assert worker.handle(job)["status"] == result["status"]
    return job


def exercise(admin, bootstrap, doris):
    # The lab owner provides the fixture and the genuine FE ID only.
    admin.execute("""CREATE TABLE events29 (id INT NOT NULL, n INT NOT NULL)
                  DUPLICATE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1
                  PROPERTIES ("replication_num"="1")""")
    password = secrets.token_hex(20)
    admin.execute("CREATE USER 'task29'@'%%' IDENTIFIED BY %s", (password,))
    if doris:
        admin.execute("GRANT SELECT_PRIV, LOAD_PRIV ON olap29.* TO 'task29'@'%'")
    else:
        admin.execute("INSERT INTO events29 VALUES (1,12),(2,17)")
        admin.execute("GRANT SELECT ON ALL TABLES IN DATABASE olap29 TO USER 'task29'@'%'")

    src = dict(bootstrap, user="task29", password=password, environmentId=29, datasourceId=1)
    ref = {k: src[k] for k in ("environmentId", "datasourceId", "database", "physicalClusterId")}
    request = dict(type=src["type"], datasource=ref)
    records = [src]
    if doris:
        # Match reference and protected record. Only the live FE comparison should fail.
        prefix = sql.ANALYTIC_PREFIX[src["type"]]
        actual = int(src["physicalClusterId"].removeprefix(prefix))
        stale_ref = dict(ref, datasourceId=2, physicalClusterId=prefix + str(1 if actual != 1 else 2))
        records.append(dict(src, **stale_ref))
        stale = dict(request, datasource=stale_ref)
    mapping = Path("sources.json").resolve()
    with mapping.open("x", encoding="utf-8") as f:
        json.dump(records, f)
    assert mapping.stat().st_mode & 0o777 == 0o600
    os.environ["BDP_OFFLINE_SOURCES_FILE"] = str(mapping)
    registry = build_registry(sys.executable, WindowsJob, terminate_process_tree)
    root = Path("worker").resolve()
    key = secrets.token_hex(32)
    rows = [(1, 12), (2, 17)]
    try:
        with closing(OfflineDispatcher(root, "olap29", 1, registry, key)) as worker:
            probe = dict(request, action="probe")
            if doris:
                assert worker.handle(probe) == {"status": "SUCCESS"}
                print("scoped probe SUCCESS")
                job = dict(request, action="submit", dispatchId="write29", timeoutSeconds=30,
                           script="INSERT INTO events29 VALUES (1,12),(2,17); SELECT SUM(n) FROM events29;")
                assert worker.handle(job)["status"] == "RUNNING"
                result = terminal(worker, "write29", "SUCCESS")
                assert result["affectedRows"] == 2 and len(result["logs"]) == 2
                assert worker.handle(job)["status"] == "SUCCESS"
                readback(src, rows)
                rejected_probe(worker, stale, "CLUSTER_MISMATCH")
                mismatch = dict(job, datasource=stale_ref, dispatchId="stale32",
                                script="INSERT INTO events29 VALUES (32,32)")
                rejected_job(worker, mismatch, "CLUSTER_MISMATCH")
                missing = dict(job, dispatchId="missing32", script="SELECT n FROM absent32")
                rejected_job(worker, missing, "SQL_EXECUTION_FAILED")
                readback(src, rows)
                pause(worker, src, request, True)
                readback(src, rows)
                timed = pause(worker, src, request, False)
                readback(src, rows)
                retry = dict(timed, dispatchId="retry29", timeoutSeconds=30)
                worker.handle(retry)
                assert terminal(worker, "retry29", "SUCCESS")["affectedRows"] == 1
                rows.append((3, 13))
            else:
                readback(src, rows)
                blocked = "CLUSTER_IDENTITY_UNAVAILABLE"
                rejected_probe(worker, request, blocked)
                job = dict(request, action="submit", dispatchId="read29", timeoutSeconds=20,
                           script="SELECT SUM(n) FROM events29")
                for dispatch in (job, dict(job, dispatchId="read29-retry")):
                    rejected_job(worker, dispatch, blocked)
                with closing(sql.connect(src, 15)) as db, closing(db.cursor()) as cur:
                    try:
                        cur.execute("SHOW FRONTENDS")
                    except pymysql.MySQLError as exc:
                        assert exc.args[0] == 5203 and "OPERATE OR NODE" in str(exc)
                        print("StarRocks identity check blocked (5203)")
                    else:
                        raise AssertionError("Expected StarRocks identity rejection")
                    try:
                        sql.verify_connection(cur, src, {})
                    except sql.SqlRejected as exc:
                        assert str(exc) == blocked
                        print("same-session verify_connection", str(exc))
                    else:
                        raise AssertionError("Expected classified identity rejection")
        with closing(OfflineDispatcher(root, "olap29", 1, registry, key)) as reopened:
            replay = reopened.handle(job)
            assert replay["status"] == ("SUCCESS" if doris else "FAILED")
            if doris:
                assert reopened.handle(retry)["status"] == "SUCCESS"
                assert reopened.handle(mismatch)["errorCode"] == "CLUSTER_MISMATCH"
                assert reopened.handle(missing)["errorCode"] == "SQL_EXECUTION_FAILED"
            else:
                assert replay["errorCode"] == blocked
                assert [item["message"] for item in replay["logs"]] == [blocked]
            print("replay after dispatcher reopen OK")
        readback(src, rows)
        assert not list(root.glob("attempt-*"))
        # The PID namespace contains only this lab. Check orphaned children too.
        for comm in Path("/proc").glob("[0-9]*/comm"):
            if int(comm.parent.name) != os.getpid():
                try:
                    assert not comm.read_text().startswith("python")
                except FileNotFoundError:
                    pass
        for _ in range(30):
            if not any("task29" in str(row["user"]) for row in sessions(admin)):
                break
            time.sleep(.1)
        else:
            raise AssertionError("Lab user still connected")
        print("no attempt directories, SQL children or task29 sessions")
    finally:
        del os.environ["BDP_OFFLINE_SOURCES_FILE"]
        mapping.unlink()
        admin.execute("DROP USER 'task29'@'%'")
        admin.execute("DROP DATABASE olap29")
        admin.execute("SHOW DATABASES")
        assert ("olap29",) not in list(admin.fetchall())
        print("mapping removed, user dropped, database absent")
