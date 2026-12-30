"""One finite, loopback-only scheduler qualification. No existing SQL target is accepted."""

import http.client
import json
import os
import secrets
import ssl
import subprocess
import sys
import tempfile
import time
from contextlib import contextmanager
from decimal import Decimal
from pathlib import Path

import pymysql

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
RUNNER = REPO / "offline-backfill-runner"
sys.path.insert(0, str(RUNNER))
import worker_server
from test_worker_server import generate_ephemeral_pki, reserve_unused_tcp_port

DB = "lab64"
LOOP = "127.0.0.1"
SOURCE = 640064
WORKER_ID = "qa64-metrics"
SQL = json.loads((HERE / "metrics.json").read_text(encoding="utf-8"))
EXPECTED = {
    "peak": [("A", "48.00000000"), ("B", "23.00000000")],
    "flow": [("app", "-71.00000000"), ("web", "841.30000000")],
    "quality": [(9, 1, 1, 2)],
}


def dump(path, data):
    tmp = path.with_suffix(".partial")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(path)


def meta_reference():
    # One read-only query on the local control connection for the Worker's anti-collision guard.
    live = Path(os.environ["LOCALAPPDATA"]) / "BDP/workspace-18080"
    original = Path(
        json.loads((live / "paths.json").read_text(encoding="utf-8-sig"))["Original"]
    ).resolve()
    cfg = {}
    for line in (original / ".env").read_text(encoding="utf-8-sig").splitlines():
        k, _, v = line.strip().partition("=")
        if k in (
            "BDP_MYSQL_HOST",
            "BDP_MYSQL_PORT",
            "BDP_MYSQL_USER",
            "BDP_MYSQL_PASSWORD",
        ):
            cfg[k[10:]] = v.strip().strip('"').strip("'")
    assert cfg["HOST"] in ("localhost", LOOP)
    with (
        pymysql.connect(
            host=LOOP,
            port=int(cfg["PORT"]),
            user=cfg["USER"],
            password=cfg["PASSWORD"],
            database="bdp_workspace_v6_18080",
            connect_timeout=4,
            read_timeout=6,
        ) as con,
        con.cursor() as cur,
    ):
        cur.execute("START TRANSACTION READ ONLY")
        cur.execute(
            "SELECT @@server_uuid,DATABASE(),SUBSTRING_INDEX(CURRENT_USER(),'@',1)"
        )
        uuid, db, user = cur.fetchone()
        assert db == "bdp_workspace_v6_18080" and uuid and user
        cur.execute("SELECT COUNT(*) FROM bdp_datasource WHERE id=%s", (SOURCE,))
        assert not cur.fetchone()[0]
        cur.execute(
            "SELECT COUNT(*) FROM bdp_offline_task WHERE state NOT IN ('DRAFT','PAUSED')"
        )
        assert cur.fetchone()[0] == 0, "Unexpected active tasks"
        cur.execute("SELECT COUNT(*) FROM bdp_offline_task_instance")
        assert cur.fetchone()[0] == 0, "Unexpected jobs"
        con.rollback()
        return {"UUID": uuid, "USER": user, "DATABASE": db}


def create_fixture(con):
    with con.cursor() as c:
        c.execute("USE lab64")
        c.execute(
            "CREATE TABLE ledger(tx_id INT,user_id VARCHAR(20),channel VARCHAR(20),currency VARCHAR(8),amount DECIMAL(18,4),biz_type VARCHAR(12))"
        )
        c.execute(
            "CREATE TABLE fx(currency VARCHAR(8) PRIMARY KEY,usd_rate DECIMAL(18,8))"
        )
        c.execute(
            "INSERT INTO fx VALUES ('USD',1),('USDT',1),('JPY',0.007),('EUR',1.2)"
        )
        c.execute("""INSERT INTO ledger VALUES
          (1,'A','web','JPY',1200,'WITHDRAW'),(2,'A','app','EUR',40,'WITHDRAW'),
          (3,'A','web','USD',44,'WITHDRAW'),(4,'A','web','USD',900,'DEPOSIT'),
          (5,'B','app','USDT',23,'WITHDRAW'),(6,'B','web','JPY',900,'WITHDRAW'),
          (7,'B','app','USD',0,'WITHDRAW'),(7,'A','app','USD',-3,'WITHDRAW'),
          (9,NULL,'web','USD',100,'WITHDRAW')""")
        c.execute(
            "CREATE TABLE peak(tick_id BIGINT,user_id VARCHAR(20),peak_usd DECIMAL(28,8),PRIMARY KEY(tick_id,user_id))"
        )
        c.execute(
            "CREATE TABLE flow(tick_id BIGINT,channel VARCHAR(20),net_usd DECIMAL(28,8),PRIMARY KEY(tick_id,channel))"
        )
        c.execute(
            "CREATE TABLE quality(tick_id BIGINT PRIMARY KEY,total_rows INT,duplicates INT,missing_user INT,bad_amount INT)"
        )
        c.execute("SELECT @@server_uuid")
        return c.fetchone()[0]


def outputs(con):
    results = {}
    with con.cursor() as c:
        for table, expected in EXPECTED.items():
            c.execute("SELECT * FROM lab64." + table + " ORDER BY 1,2")
            groups = {}
            for tick, *values in c.fetchall():
                groups.setdefault(tick, []).append(
                    tuple(str(v) if isinstance(v, Decimal) else v for v in values)
                )
            results[table] = {
                "count": len(groups),
                "invalid": [t for t, rows in groups.items() if rows != expected],
                "ticks": list(groups),
                "last": groups[max(groups)] if groups else [],
            }
    return results


def stop_child(proc):
    if proc.poll() is None:
        proc.terminate()
    proc.wait(15)


@contextmanager
def database(tmp, meta):
    binary = Path(os.environ["BDP_TEST_MYSQLD"]).resolve(strict=True)
    pki_dir = tmp / "dbtls"
    pki_dir.mkdir()
    cert = generate_ephemeral_pki(pki_dir)
    port = reserve_unused_tcp_port()
    root_pwd = secrets.token_hex(32)
    pwd = secrets.token_hex(24)
    args = [
        str(binary),
        "--no-defaults",
        "--basedir=" + str(binary.parent.parent),
        "--datadir=" + str(tmp / "data"),
        "--innodb-buffer-pool-size=64M",
        "--log-error=" + str(tmp / "mysqld.log"),
    ]
    quiet = {
        "stdout": subprocess.DEVNULL,
        "stderr": subprocess.DEVNULL,
        "creationflags": getattr(subprocess, "CREATE_NO_WINDOW", 0),
    }
    subprocess.run([*args, "--initialize-insecure"], timeout=120, check=True, **quiet)
    init = tmp / "init.sql"
    init.write_text(
        f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{root_pwd}';\nCREATE DATABASE lab64;\nCREATE USER 'metrics64'@'127.0.0.1' IDENTIFIED BY '{pwd}';\nGRANT SELECT,INSERT ON lab64.* TO 'metrics64'@'127.0.0.1';\n",
        encoding="ascii",
    )
    pid = tmp / "db.pid"
    proc = subprocess.Popen(
        [
            *args,
            "--no-monitor",
            "--bind-address=" + LOOP,
            "--port=" + str(port),
            "--mysqlx=OFF",
            "--skip-log-bin",
            "--pid-file=" + str(pid),
            "--init-file=" + str(init),
            "--require-secure-transport=ON",
            "--ssl-ca=" + str(cert["ca_cert"]),
            "--ssl-cert=" + str(cert["server_cert"]),
            "--ssl-key=" + str(cert["server_key"]),
        ],
        **quiet,
    )
    con = None
    try:
        for _ in range(180):
            if proc.poll() is not None:
                raise RuntimeError("Test database startup failed")
            if pid.is_file() and pid.read_text().strip() == str(proc.pid):
                try:
                    con = pymysql.connect(
                        host=LOOP,
                        port=port,
                        user="root",
                        password=root_pwd,
                        ssl_ca=str(cert["ca_cert"]),
                        ssl_verify_identity=True,
                        ssl_verify_cert=True,
                        connect_timeout=2,
                        read_timeout=5,
                        autocommit=True,
                    )
                    break
                except pymysql.err.OperationalError:
                    pass
            time.sleep(0.2)
        if con is None:
            raise RuntimeError("Local test database not ready")
        init.unlink()
        physical = create_fixture(con)
        assert physical != meta["UUID"] and meta["USER"] != "metrics64"
        ref = {
            "physicalClusterId": physical,
            "environmentId": 1,
            "datasourceId": SOURCE,
            "database": DB,
        }
        src = tmp / "source.json"
        dump(
            src,
            [
                dict(
                    ref,
                    type="MYSQL_SQL",
                    host=LOOP,
                    port=port,
                    user="metrics64",
                    password=pwd,
                    caFile=str(cert["ca_cert"]),
                )
            ],
        )
        yield con, src, ref, port, proc.pid
    finally:
        if con:
            try:
                with con.cursor() as c:
                    c.execute("SHUTDOWN")
                proc.wait(20)
            finally:
                con.close()
        stop_child(proc)


def run(home, live, rehearsal=None, meta=None):
    if live or meta is None:
        meta = meta_reference()
    # The hard stop also covers a forgotten or interrupted controller.
    preflight_until = time.time() + 5400
    with tempfile.TemporaryDirectory(prefix="runtime-", dir=home) as d:
        tmp = Path(d)
        with database(tmp, meta) as (con, source, ref, db_port, db_pid):
            cert = generate_ephemeral_pki(tmp)
            ctx = ssl.create_default_context(cafile=str(cert["ca_cert"]))
            ctx.load_cert_chain(cert["client_cert"], cert["client_key"])
            port = reserve_unused_tcp_port()
            secret = secrets.token_hex(32)
            env = {
                k: v
                for k, v in os.environ.items()
                if not k.startswith(
                    ("BDP_", "MYSQL", "PYTHON", "SPRING_", "JAVA_", "JDK_")
                )
            }
            env.update({"BDP_OFFLINE_METADATA_" + k: v for k, v in meta.items()})
            env.update(
                BDP_OFFLINE_WORKER_ID=WORKER_ID,
                BDP_WORKER_SHARED_SECRET=secret,
                BDP_WORKER_PORT=str(port),
                BDP_WORKER_BIND_HOST=LOOP,
                BDP_WORKER_TLS_CERT=str(cert["server_cert"]),
                BDP_WORKER_TLS_KEY=str(cert["server_key"]),
                BDP_WORKER_TLS_CLIENT_CA=str(cert["ca_cert"]),
                BDP_OFFLINE_STATE_DIR=str(tmp / "dispatch"),
                BDP_OFFLINE_SOURCES_FILE=str(source),
                BDP_OFFLINE_CAPACITY="2",
                BDP_PYTHON_EXE=sys.executable,
            )

            def call(payload):
                body = json.dumps(payload).encode()
                ts = str(int(time.time()))
                nonce = secrets.token_hex(16)
                sig = worker_server.compute_worker_hmac(secret, ts, nonce, body)
                client = http.client.HTTPSConnection(LOOP, port, context=ctx, timeout=8)
                try:
                    client.request(
                        "POST",
                        "/api/v1/worker/offline",
                        body=body,
                        headers={
                            "Content-Type": "application/json",
                            "X-BDP-Worker-Timestamp": ts,
                            "X-BDP-Worker-Nonce": nonce,
                            "X-BDP-Worker-Signature": sig,
                        },
                    )
                    res = client.getresponse()
                    data = json.loads(res.read())
                    if res.status != 200:
                        raise RuntimeError(
                            f"Worker {res.status} {data.get('errorCode')}"
                        )
                    return data
                finally:
                    client.close()

            with (tmp / "worker.log").open("w") as log:
                child = subprocess.Popen(
                    [
                        sys.executable,
                        "-B",
                        str(RUNNER / "worker_server.py"),
                        "--require-tls",
                    ],
                    cwd=RUNNER,
                    env=env,
                    stdout=log,
                    stderr=subprocess.STDOUT,
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                )
                try:
                    for _ in range(80):
                        if child.poll() is not None:
                            raise RuntimeError("Worker startup failed")
                        try:
                            beat = call({"action": "heartbeat"})
                            assert (
                                beat["workerId"] == WORKER_ID and beat["capacity"] == 2
                            )
                            break
                        except ConnectionRefusedError:
                            time.sleep(0.25)
                    else:
                        raise RuntimeError("Worker readiness")
                    probe = {"type": "MYSQL_SQL", "datasource": ref}
                    assert call(dict(probe, action="probe"))["status"] == "SUCCESS"
                    print(
                        "MySQL TLS and Worker mTLS heartbeat and source probe passed",
                        flush=True,
                    )
                    props = {
                        "bdp.scheduler.enabled": "true",
                        "bdp.scheduler.shell.enabled": "false",
                        "bdp.scheduler.capacity": "2",
                        "bdp.scheduler.sources[1][0].id": str(SOURCE),
                        "bdp.scheduler.sources[1][0].name": "QA64 Synthetic Metrics",
                        "bdp.scheduler.sources[1][0].type": "MYSQL_SQL",
                        "bdp.scheduler.sources[1][0].database": DB,
                        "bdp.scheduler.sources[1][0].physical-cluster-id": ref[
                            "physicalClusterId"
                        ],
                        "bdp.backfill.worker.url": "https://127.0.0.1:" + str(port),
                        "bdp.backfill.worker.shared-secret": secret,
                        "bdp.backfill.worker.ca-cert-path": cert["ca_cert"].as_posix(),
                        "bdp.backfill.worker.client-cert-path": cert[
                            "client_cert"
                        ].as_posix(),
                        "bdp.backfill.worker.client-key-path": cert[
                            "client_key"
                        ].as_posix(),
                    }
                    path = tmp / "scheduler.properties"
                    path.write_text(
                        "".join(k + "=" + v + "\n" for k, v in props.items()),
                        encoding="ascii",
                    )
                    status = {
                        "mode": "live" if live else "smoke",
                        "workerPid": child.pid,
                        "workerPort": port,
                        "dbPid": db_pid,
                        "dbPort": db_port,
                        "properties": path.as_posix(),
                        "id": SOURCE,
                        "pid": os.getpid(),
                    }
                    if not live and rehearsal:
                        rehearsal(path, con)
                        return
                    if not live:
                        for m in SQL:
                            did = "qa64-" + m["table"]
                            req = dict(
                                probe,
                                action="submit",
                                dispatchId=did,
                                script=m["sql"],
                                timeoutSeconds=30,
                            )
                            call(req)
                            call(req)
                            for _ in range(120):
                                out = call({"action": "status", "dispatchId": did})
                                if out["status"] != "RUNNING":
                                    break
                                time.sleep(0.2)
                            print(
                                m["table"],
                                out["status"],
                                out.get("errorCode"),
                                flush=True,
                            )
                            assert out["status"] == "SUCCESS"
                        result = outputs(con)
                        print(result)
                        assert all(
                            v["count"] == 1 and not v["invalid"]
                            for v in result.values()
                        )
                        return
                    dump(home / "ready.json", status)
                    deadline = None
                    while (
                        time.time() < (deadline or preflight_until)
                        and not (home / "close.request").exists()
                    ):
                        if child.poll() is not None:
                            raise RuntimeError("Worker ended")
                        if deadline is None and (home / "window.json").exists():
                            start = json.loads((home / "window.json").read_text())[
                                "first"
                            ]
                            assert (
                                time.time() - 300 <= start < preflight_until
                                and start % 300 == 0
                            )
                            deadline = start + 4 * 3600 + 90
                        record = {
                            "now": int(time.time()),
                            "end": deadline,
                            "results": outputs(con),
                        }
                        dump(home / "results.json", record)
                        with (home / "observations.jsonl").open(
                            "a", encoding="utf-8"
                        ) as journal:
                            journal.write(json.dumps(record) + "\n")
                        time.sleep(10)
                finally:
                    stop_child(child)
    dump(home / "closed.json", {"closed": int(time.time())})
    print("Closed owned services", flush=True)


if __name__ == "__main__":
    if not __debug__ or sys.argv[1:] not in (["smoke"], ["start"]):
        raise SystemExit("Choose smoke or start")
    parent = (Path(os.environ["LOCALAPPDATA"]) / "BDP").resolve(strict=True)
    if sys.argv[1] == "smoke":
        with tempfile.TemporaryDirectory(prefix="trial64-", dir=parent) as home:
            run(Path(home), False)
    else:
        home = parent / "metrics64"
        home.mkdir(mode=0o700)
        run(home, True)
