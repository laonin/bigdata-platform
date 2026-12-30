"""Provision one isolated Doris lab. Only the Java bean sends offline requests."""
import http.client
import json
import os
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager

import offline_sql as sql
import pymysql
import sqlparse


def rows(cur, statement):
    cur.execute(statement)
    columns = [f[0].lower() for f in cur.description]
    return [dict(zip(columns, row)) for row in cur.fetchall()]


def processes(cur):
    return [p for p in rows(cur, "SHOW PROCESSLIST") if "task36" in str(p["user"])]


def readback(source):
    with closing(sql.connect(source, 15)) as db, closing(db.cursor()) as cur:
        sql.verify_connection(cur, source, {})
        cur.execute("SELECT id, n FROM events36 ORDER BY id")
        data = list(cur.fetchall())
        print("scoped fresh", db._sock.version(), "readback", data)
        assert data == [(1, 14), (2, 22)]


def observe(cur):
    for _ in range(90):
        active = [r for r in processes(cur) if "pause36" in str(r["info"]).lower()
                  and str(r["command"]).lower() == "query"]
        if active:
            session, = active
            print("FE active", session["id"], session["queryid"])
            return session
        time.sleep(.05)
    raise AssertionError("FE did not observe the pause")


def query_id(value):
    return tuple(part.lstrip("0").lower() for part in value.split("-"))


def confirm_cancel(session):
    audit = Path("fe/log/fe.audit.log")
    killed, elapsed = False, None
    for _ in range(150):
        if audit.exists():
            with audit.open(encoding="utf-8") as log:
                for line in log:
                    if "KILL QUERY " not in line and "pause36" not in line:
                        continue
                    fields = dict(x.split("=", 1) for x in line.strip().split("|") if "=" in x)
                    if fields.get("Stmt") == f"KILL QUERY {session['id']}":
                        killed |= fields.get("State") == "OK"
                    if (query_id(fields.get("QueryId", "")) == query_id(session["queryid"])
                            and fields.get("State") == "ERR" and fields.get("ErrorCode") == "1105"
                            and "cancel query by user" in fields.get("ErrorMessage", "")):
                        elapsed = int(fields["Time(ms)"])
        if killed and elapsed is not None:
            print("FE audit KILL QUERY OK, target 1105 cancelled by user, elapsed ms", elapsed)
            return
        time.sleep(.1)
    raise AssertionError("Missing FE cancellation evidence")


def driver_observation(source, admin):
    """Independent lab query. Observe PyMySQL's actual interrupt and the real helper's events."""
    with closing(sql.connect(source, 20)) as db, closing(db.cursor()) as cur, ThreadPoolExecutor(1) as pool:
        sql.verify_connection(cur, source, {})
        own_id = db.thread_id()
        stmt = "SELECT SLEEP(8) AS driver39 FROM events36 LIMIT 1"
        future = pool.submit(cur.execute, stmt)
        for _ in range(90):
            active = [p for p in processes(admin) if int(p["id"]) == own_id
                      and "driver39" in str(p["info"]).lower() and str(p["command"]).lower() == "query"]
            if active:
                break
            time.sleep(.05)
        else:
            raise AssertionError("Did not observe the diagnostic query")
        issued, acknowledged = threading.Event(), threading.Event()
        sql._cancel_query(threading.Event(), lambda: True, source, own_id, {}, issued, acknowledged)
        try:
            future.result(timeout=10)
        except pymysql.MySQLError as exc:
            code, detail = exc.args[:2]
            print("driver39 id", own_id, "issued", issued.is_set(), "ack", acknowledged.is_set(),
                  "code", code, "recognized", sql._engine_interrupted(source["type"], exc))
            assert issued.is_set() and acknowledged.is_set() and code == 1105
            if "cancel query by user" in str(detail).lower():
                print("driver39 interrupt", str(detail)[:200])
        else:
            raise AssertionError("No driver interruption")


def wait_for_worker(proc):
    context = ssl.create_default_context(cafile="keys/worker-ca.crt")
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain("keys/client.crt", "keys/client.key")
    for _ in range(80):
        assert proc.poll() is None, "worker exited at startup"
        with closing(http.client.HTTPSConnection("127.0.0.1", 34636, context=context, timeout=5)) as conn:
            try:
                conn.connect()
            except ConnectionRefusedError:
                time.sleep(.15)
                continue
            print("Worker health mTLS", conn.sock.version(), conn.sock.cipher()[0])
            conn.request("GET", "/healthz")
            response = conn.getresponse()
            print("Worker Server header", response.getheader("Server", "").strip())
            data = json.load(response)
            assert response.status == 200 and data["status"] == "UP"
            assert data["tls"] is True and data["mtls"] is True
            print("GET /healthz 200 tls=true mtls=true")
            return
    raise TimeoutError("worker startup")


@contextmanager
def worker(source, secret):
    mapping = Path("keys/sources.json").resolve()
    with mapping.open("x", encoding="utf-8") as f:
        json.dump([source], f)
    assert mapping.stat().st_mode & 0o777 == 0o600
    env = {k: os.environ[k] for k in ("HOME", "LANG", "PATH", "TMPDIR")}
    env.update(BDP_OFFLINE_STATE_DIR=str(Path("state").resolve()), BDP_OFFLINE_WORKER_ID="doris36",
               BDP_OFFLINE_CAPACITY="1", BDP_OFFLINE_SOURCES_FILE=str(mapping),
               BDP_WORKER_SHARED_SECRET=secret)
    cmd = [sys.executable, "-I", "-B", "-u", str(Path(sql.__file__).with_name("worker_server.py")),
           "--require-tls", "--host", "127.0.0.1", "--port", "34636",
           "--tls-cert", "keys/worker.crt", "--tls-key", "keys/worker.key",
           "--tls-client-ca", "keys/worker-ca.crt"]
    with open("keys/worker.log", "w") as out:
        proc = subprocess.Popen(cmd, env=env, stdin=subprocess.DEVNULL, stdout=out, stderr=out)
        try:
            wait_for_worker(proc)
            yield
        finally:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=15)
            mapping.unlink()
            print("worker stopped", proc.returncode, "source removed")
    assert proc.returncode == 0
    logs = Path("keys/worker.log").read_text()
    hits = [line for line in logs.splitlines() if "POST /api/v1/worker/offline " in line]
    print("Worker offline POSTs", len(hits))
    assert len(hits) >= 10 and all('" 200 ' in line for line in hits)
    assert secret not in logs and source["password"] not in logs


def gateway(source, cluster, admin):
    secret = secrets.token_hex(32)
    cmd = ["java", "-Xms20m", "-Xmx96m", "-XX:MaxDirectMemorySize=32m", "-XX:+UseSerialGC",
           "-XX:ReservedCodeCacheSize=48m", "-cp", os.environ["CP36"], "Gateway36"]
    with worker(source, secret):
        with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              text=True, bufsize=1) as client:
            print(cluster, secret, sep="\n", file=client.stdin, flush=True)
            session = None
            verified = False
            verdict = None
            for line in client.stdout:
                message = line.strip()
                if message == "READBACK":
                    readback(source)
                    verified = True
                    print("verified", file=client.stdin, flush=True)
                elif message == "OBSERVE":
                    session = observe(admin)
                    print("active", file=client.stdin, flush=True)
                elif message in ("R39_PASS", "R39_FAIL"):
                    verdict = message
                    print("Java", message)
                else:
                    print("Java", message)
            assert client.wait(timeout=10) == 0 and verified and session
        confirm_cancel(session)
        readback(source)
        driver_observation(source, admin)
        readback(source)
        assert not list(Path("state").glob("attempt-*"))
        assert Path("state/dispatch.sqlite").is_file()
    for _ in range(30):
        if not processes(admin):
            break
        time.sleep(.1)
    assert not processes(admin)
    for path in Path("/proc").glob("[0-9]*/comm"):
        if int(path.parent.name) != os.getpid():
            try:
                assert not path.read_text().startswith("python")
            except FileNotFoundError:
                pass
    print("no task sessions, attempt directories or Python children")
    assert verdict == "R39_PASS", "R39 classification mismatch"


def main():
    if (os.getppid() != 1 or os.getuid() == 0 or sys.flags.optimize or os.getenv("LAB36") != "1"
            or not os.path.ismount("keys") or not os.path.ismount("fe/conf")
            or subprocess.check_output(["ip", "route", "show", "default"])):
        raise SystemExit("Use run.sh in its own namespace")
    print("Python", sys.version.split()[0], "PyMySQL", pymysql.VERSION_STRING, "sqlparse", sqlparse.__version__)
    assert pymysql.VERSION_STRING == "1.1.1" and sqlparse.__version__ == "0.5.5"
    for _ in range(150):
        try:
            with socket.create_connection(("127.0.0.1", 33600), timeout=1):
                break
        except ConnectionRefusedError:
            time.sleep(.5)
    else:
        raise TimeoutError("FE readiness")
    owner = dict(type="DORIS_SQL", host="127.0.0.1", port=33600, user="root", password="",
                 database="", caFile=str(Path("keys/fe-ca.crt").resolve()))
    with closing(sql.connect(owner, 20)) as db, closing(db.cursor()) as cur:
        sock = db._sock
        assert isinstance(sock, ssl.SSLSocket) and sock.context.check_hostname
        assert sock.context.verify_mode == ssl.CERT_REQUIRED
        print("SQL", sock.version(), sock.cipher()[0])
        fe, = rows(cur, "SHOW FRONTENDS")
        assert int(fe["queryport"]) == 33600 and str(fe["alive"]).lower() == "true"
        cluster = str(fe["clusterid"])
        print("FE", fe["version"], cluster, fe["queryport"])
        Path("launch-be").touch()
        cur.execute('ALTER SYSTEM ADD BACKEND "10.236.0.1:33611"')
        for _ in range(60):
            be, = rows(cur, "SHOW BACKENDS")
            if str(be["alive"]).lower() == "true":
                break
            time.sleep(1)
        else:
            raise TimeoutError("BE readiness")
        print("BE", be["version"], be["heartbeatport"])
        assert int(be["heartbeatport"]) == 33611
        cur.execute("CREATE DATABASE olap36")
        cur.execute("USE olap36")
        cur.execute("""CREATE TABLE events36 (id INT NOT NULL, n INT NOT NULL)
                    DUPLICATE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1
                    PROPERTIES ("replication_num"="1")""")
        source = dict(owner, user="task36", password=secrets.token_hex(20), database="olap36",
                      environmentId=36, datasourceId=1, physicalClusterId="doris-cluster-" + cluster)
        cur.execute("CREATE USER 'task36'@'%%' IDENTIFIED BY %s", (source["password"],))
        try:
            cur.execute("GRANT SELECT_PRIV, LOAD_PRIV ON olap36.* TO 'task36'@'%'")
            gateway(source, cluster, cur)
        finally:
            cur.execute("DROP USER 'task36'@'%'")
            cur.execute("DROP DATABASE olap36")
            assert "olap36" not in [r["database"] for r in rows(cur, "SHOW DATABASES")]
            print("task36 dropped and olap36 absent")


if __name__ == "__main__":
    main()
