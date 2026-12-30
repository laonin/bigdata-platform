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
import time
from contextlib import closing, contextmanager

import offline_sql as sql
import pymysql
import sqlparse


def rows(cur, statement):
    cur.execute(statement)
    columns = [f[0].lower() for f in cur.description]
    return [dict(zip(columns, row)) for row in cur.fetchall()]


def processes(cur):
    return [p for p in rows(cur, "SHOW PROCESSLIST") if "task41" in str(p["user"])]


def readback(source, stage):
    with closing(sql.connect(source, 15)) as db, closing(db.cursor()) as cur:
        sql.verify_connection(cur, source, {})
        cur.execute("SELECT id, n FROM events41 ORDER BY id, n")
        data = list(cur.fetchall())
        print("scoped fresh", db._sock.version(), stage, data)
        assert data[:2] == [(1, 14), (2, 27)]
        assert all(row == (3, 99) for row in data[2:])
        if stage == "success":
            assert len(data) == 2
        elif stage == "partial-first":
            assert len(data) == 3
        else:
            assert len(data) == 3
        return len(data)


def wait_for_worker(proc):
    context = ssl.create_default_context(cafile="keys/worker-ca.crt")
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    context.load_cert_chain("keys/client.crt", "keys/client.key")
    for _ in range(80):
        assert proc.poll() is None, "worker exited at startup"
        with closing(http.client.HTTPSConnection("127.0.0.1", 34641, context=context, timeout=5)) as conn:
            try:
                conn.connect()
            except ConnectionRefusedError:
                time.sleep(.15)
                continue
            print("Worker health mTLS", conn.sock.version(), conn.sock.cipher()[0])
            conn.request("GET", "/healthz")
            response = conn.getresponse()
            print("Worker Server", response.getheader("Server", "").strip())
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
    env.update(BDP_OFFLINE_STATE_DIR=str(Path("state").resolve()), BDP_OFFLINE_WORKER_ID="doris41",
               BDP_OFFLINE_CAPACITY="1", BDP_OFFLINE_SOURCES_FILE=str(mapping),
               BDP_WORKER_SHARED_SECRET=secret)
    cmd = [sys.executable, "-I", "-B", "-u", str(Path(sql.__file__).with_name("worker_server.py")),
           "--require-tls", "--host", "127.0.0.1", "--port", "34641",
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
    assert len(hits) >= 6 and all('" 200 ' in line for line in hits)
    assert secret not in logs and source["password"] not in logs


def gateway(source, cluster, admin):
    secret = secrets.token_hex(32)
    cmd = ["java", "-Xms20m", "-Xmx160m", "-XX:MaxDirectMemorySize=32m", "-XX:+UseSerialGC",
           "-XX:ReservedCodeCacheSize=48m", "-cp", os.environ["CP41"], "com.bdp.offline.Gateway41"]
    with worker(source, secret):
        with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                              text=True, bufsize=1) as client:
            print(cluster, secret, sep="\n", file=client.stdin, flush=True)
            seen = {}
            for line in client.stdout:
                message = line.strip()
                if message.startswith("READBACK "):
                    stage = message.split()[1]
                    seen[stage] = readback(source, stage)
                    print("verified", file=client.stdin, flush=True)
                else:
                    print("Java", message)
            assert client.wait(timeout=10) == 0
            assert list(seen) == ["success", "partial-first", "partial-final",
                                  "zero-final", "control-final"]
            assert seen["control-final"] == seen["partial-final"]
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


def main():
    if (os.getppid() != 1 or os.getuid() == 0 or sys.flags.optimize or os.getenv("LAB41") != "1"
            or not os.path.ismount("keys") or not os.path.ismount("fe/conf")
            or subprocess.check_output(["ip", "route", "show", "default"])):
        raise SystemExit("Use run.sh in its own namespace")
    print("Python", sys.version.split()[0], "PyMySQL", pymysql.VERSION_STRING, "sqlparse", sqlparse.__version__)
    assert pymysql.VERSION_STRING == "1.1.1" and sqlparse.__version__ == "0.5.5"
    for _ in range(150):
        try:
            with socket.create_connection(("127.0.0.1", 34100), timeout=1):
                break
        except ConnectionRefusedError:
            time.sleep(.5)
    else:
        raise TimeoutError("FE readiness")
    owner = dict(type="DORIS_SQL", host="127.0.0.1", port=34100, user="root", password="",
                 database="", caFile=str(Path("keys/fe-ca.crt").resolve()))
    with closing(sql.connect(owner, 20)) as db, closing(db.cursor()) as cur:
        sock = db._sock
        assert isinstance(sock, ssl.SSLSocket) and sock.context.check_hostname
        assert sock.context.verify_mode == ssl.CERT_REQUIRED
        print("SQL", sock.version(), sock.cipher()[0])
        fe, = rows(cur, "SHOW FRONTENDS")
        assert int(fe["queryport"]) == 34100 and str(fe["alive"]).lower() == "true"
        cluster = str(fe["clusterid"])
        print("FE", fe["version"], cluster, fe["queryport"])
        Path("launch-be").touch()
        cur.execute('ALTER SYSTEM ADD BACKEND "10.241.0.1:34111"')
        for _ in range(60):
            be, = rows(cur, "SHOW BACKENDS")
            if str(be["alive"]).lower() == "true":
                break
            time.sleep(1)
        else:
            raise TimeoutError("BE readiness")
        print("BE", be["version"], be["heartbeatport"])
        assert int(be["heartbeatport"]) == 34111
        cur.execute("CREATE DATABASE olap41")
        cur.execute("USE olap41")
        cur.execute("""CREATE TABLE events41 (id INT NOT NULL, n INT NOT NULL)
                    DUPLICATE KEY(id) DISTRIBUTED BY HASH(id) BUCKETS 1
                    PROPERTIES ("replication_num"="1")""")
        source = dict(owner, user="task41", password=secrets.token_hex(20), database="olap41",
                      environmentId=41, datasourceId=1, physicalClusterId="doris-cluster-" + cluster)
        cur.execute("CREATE USER 'task41'@'%%' IDENTIFIED BY %s", (source["password"],))
        try:
            cur.execute("GRANT SELECT_PRIV, LOAD_PRIV ON olap41.* TO 'task41'@'%'")
            gateway(source, cluster, cur)
        finally:
            cur.execute("DROP USER 'task41'@'%'")
            cur.execute("DROP DATABASE olap41")
            assert "olap41" not in [r["database"] for r in rows(cur, "SHOW DATABASES")]
            print("task41 dropped and olap41 absent")


if __name__ == "__main__":
    main()
