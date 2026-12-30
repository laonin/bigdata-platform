"""Native HS2 + a single private project Worker. Invoke via run.sh."""
from collections import Counter
from contextlib import closing, contextmanager
from datetime import datetime
from decimal import Decimal
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import socket
import sqlite3
import ssl
import subprocess as sp
import sys
import time
import uuid
from xml.etree import ElementTree as ET

base, runner = Path.cwd(), Path(os.environ["W"])
assert __debug__ and base == Path.home() and base.parent == Path(os.environ["ROOT"])
assert os.getppid() == 1 and os.getuid() != 0
sys.path.insert(0, str(runner))
import offline_sql as sql
from worker_server import compute_worker_hmac

ref = dict(environmentId=71, datasourceId=1, database="lab71", physicalClusterId=str(uuid.uuid4()))
src = dict(ref, type=sql.HIVE, user="lab71", auth="CUSTOM", password=secrets.token_hex(32),
           host="127.0.0.1", port=19371, caFile=str(base/"keys/hs2-ca.crt"))
secret = secrets.token_hex(32)
client = ssl.create_default_context(cafile="keys/worker-ca.crt")
client.minimum_version = ssl.TLSVersion.TLSv1_2
client.load_cert_chain("keys/client.crt", "keys/client.key")
java = ["java", "-XX:ActiveProcessorCount=2", "-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Xms128m", "-Xmx1152m",
        "-XX:MaxDirectMemorySize=192m", "-XX:MaxMetaspaceSize=384m", "-XX:ReservedCodeCacheSize=96m",
        "-Djava.net.preferIPv4Stack=true", f"-Duser.home={base}", "-Djava.io.tmpdir=/tmp",
        f"-Djdk.net.hosts.file={base}/keys/hosts", f"-Dderby.system.home={base}",
        *["--add-opens=java.base/"+p+"=ALL-UNNAMED" for p in
          "java.nio java.net java.lang java.util java.util.concurrent java.util.concurrent.atomic "
          "java.util.regex java.lang.reflect java.io sun.nio.ch".split()],
        "-cp", os.environ["CP"]]


def config():
    key = secrets.token_hex(32)
    Path("keys/account").write_text(src["password"])
    sp.run(["openssl", "pkcs12", "-export", "-passout", "stdin", "-inkey", "keys/hs2.key",
            "-in", "keys/hs2.crt", "-certfile", "keys/hs2-ca.crt", "-out", "keys/hs2.p12"],
           input=(key+"\n").encode(), check=True)
    props = {
        "hive.server2.thrift.bind.host": src["host"], "hive.server2.thrift.port": src["port"],
        "hive.server2.webui.port": 0, "hive.server2.max.start.attempts": 1,
        "hive.server2.thrift.min.worker.threads": 2, "hive.server2.thrift.max.worker.threads": 6,
        "hive.server2.authentication": "CUSTOM", "hive.server2.custom.authentication.class": "Account71",
        "hive.server2.use.SSL": "true", "hive.server2.keystore.path": base/"keys/hs2.p12",
        "hive.server2.keystore.type": "PKCS12", "hive.server2.keystore.password": key,
        "hive.server2.long.polling.timeout": "200ms", "hive.server2.enable.doAs": "false",
        "hive.server2.tez.initialize.default.sessions": "false",
        "hive.scheduled.queries.executor.enabled": "false",
        "hive.metastore.warehouse.dir": (base/"warehouse").as_uri(),
        "javax.jdo.option.ConnectionURL": f"jdbc:derby:;databaseName={base}/metastore;create=true",
        "hive.exec.scratchdir": "/tmp/hive", "hive.exec.local.scratchdir": "/tmp/local",
        "hive.downloaded.resources.dir": "/tmp/resources",
        "hive.server2.logging.operation.log.location": "/tmp/operations",
        "hive.log4j.file": base/"keys/hive-log4j2.properties", "hive.async.log.enabled": "false",
        "hive.execution.engine": "mr", "hive.exec.submitviachild": "false",
        "hive.query.results.cache.enabled": "false", "hive.stats.autogather": "false",
        "mapreduce.framework.name": "local", "fs.defaultFS": "file:///",
        "mapreduce.local.map.tasks.maximum": 1, "mapreduce.local.reduce.tasks.maximum": 1,
        "mapreduce.task.io.sort.mb": 32, "hadoop.tmp.dir": "/tmp/hadoop",
    }
    root = ET.Element("configuration")
    for k, v in props.items():
        prop = ET.SubElement(root, "property")
        ET.SubElement(prop, "name").text = k
        ET.SubElement(prop, "value").text = str(v)
    ET.ElementTree(root).write("keys/hive-site.xml")
    Path("keys/hive-log4j2.properties").write_text("""status=error
name=lab71
appender.console.type=Console
appender.console.name=console
appender.console.layout.type=PatternLayout
appender.console.layout.pattern=%d{HH:mm:ss.SSS} %p %c{1} %m%n
rootLogger.level=info
rootLogger.appenderRef.console.ref=console
""")
    with open("keys/schema.log", "wb") as log:
        sp.run(java+["org.apache.hive.beeline.schematool.HiveSchemaTool", "-dbType", "derby",
                     "-initSchema"], stdout=log, stderr=sp.STDOUT, check=True, timeout=65)
    assert Path("metastore/service.properties").is_file()
    print("Private Derby schema initialized")


@contextmanager
def service(name, cmd, port, ctx, **kwargs):
    with open("keys/"+name+".log", "wb") as log:
        p = sp.Popen(cmd, stdin=sp.DEVNULL, stdout=log, stderr=sp.STDOUT, **kwargs)
        try:
            for _ in range(300):
                if p.poll() is not None:
                    raise RuntimeError(name+" exited at startup")
                addr = sp.check_output(["ss", "-H", "-ltn", "sport = :"+str(port)]).split()
                if addr:
                    assert addr[3].decode() == "127.0.0.1:"+str(port)
                    break
                time.sleep(.2)
            else:
                raise TimeoutError(name+" failed to listen")
            with socket.create_connection((src["host"], port), timeout=12) as raw:
                with ctx.wrap_socket(raw, server_hostname=src["host"]) as tls:
                    print(name, addr[3].decode(), tls.version(), tls.cipher()[0])
            yield p
        finally:
            if p.poll() is None:
                p.terminate()
                try:
                    p.wait(timeout=18)
                except sp.TimeoutExpired:
                    p.kill()
                    p.wait()
                    raise
            print(name, "stopped", p.returncode)
            assert p.returncode == (143 if name == "hive" else 0)


def read(query, source=src):
    with closing(sql.connect(source, 35)) as conn, closing(conn.cursor()) as cur:
        sql.verify_connection(cur, source, {})
        cur.execute(query)
        if query.startswith("SELECT"):
            if query == "SELECT * FROM samples":
                types = [col[1].removesuffix("_TYPE") for col in cur.description]
                assert types == "INT BIGINT DECIMAL BOOLEAN STRING DATE TIMESTAMP DOUBLE".split(), types
            return cur.fetchall()


@contextmanager
def worker():
    with os.fdopen(os.memfd_create("lab71"), "w") as mapping:
        fd = mapping.fileno()
        os.fchmod(fd, 0o600)
        json.dump([src], mapping)
        mapping.flush()
        env = dict(os.environ, BDP_WORKER_SHARED_SECRET=secret, BDP_OFFLINE_WORKER_ID="lab71",
                   BDP_OFFLINE_STATE_DIR=str(base/"state"), BDP_OFFLINE_CAPACITY="1",
                   BDP_OFFLINE_SOURCES_FILE=f"/proc/self/fd/{fd}")
        cmd = [sys.executable, "-I", "-B", str(runner/"worker_server.py"), "--host", src["host"],
               "--port", "18471", "--require-tls", "--tls-cert", "keys/worker.crt",
               "--tls-key", "keys/worker.key", "--tls-client-ca", "keys/worker-ca.crt"]
        with service("worker", cmd, 18471, client, env=env, pass_fds=(fd,)):
            yield


def api(action, **fields):
    body = json.dumps(dict(action=action, workerId="lab71", **fields)).encode()
    ts, nonce = str(int(time.time())), secrets.token_hex(16)
    headers = {"X-BDP-Worker-Timestamp": ts, "X-BDP-Worker-Nonce": nonce,
               "X-BDP-Worker-Signature": compute_worker_hmac(secret, ts, nonce, body),
               "Content-Type": "application/json"}
    with closing(http.client.HTTPSConnection(src["host"], 18471, context=client, timeout=20)) as c:
        c.request("POST", "/api/v1/worker/offline", body, headers)
        r = c.getresponse()
        result = json.loads(r.read())
        assert r.status == 200, (action, r.status, result.get("errorCode"))
        return result


ledger = {}
history = {}


def attempt(key, query, status="SUCCESS", code=None, timeout=40, hive=None):
    start = time.monotonic()
    result = api("submit", type=sql.HIVE, datasource=ref, dispatchId=key,
                 timeoutSeconds=timeout, script=query)
    while result["status"] in ("RUNNING", "CANCEL_REQUESTED"):
        elapsed = time.monotonic()-start
        assert elapsed < timeout+10
        if key == "cancel" and elapsed >= 3 and result["status"] == "RUNNING" and active(hive):
            result = api("cancel", dispatchId=key)
        else:
            time.sleep(.15)
            result = api("status", dispatchId=key)
    msgs = [row["message"] for row in result["logs"]]
    record = (result["status"], result["affectedRows"], result["errorCode"])
    ledger[key] = record
    history[key] = msgs
    print("Worker", key, round(time.monotonic()-start, 2), record, msgs)
    assert record[0] == status
    if status in ("TIMEOUT", "KILLED"):
        assert record[2] == status
    else:
        assert record[2] == code
    assert not result["hasMore"] and result["dispatchId"] == key
    return msgs


def exercise(hive):
    # TLS 1.3 can deliver the missing-certificate alert on the first read.
    no_cert = ssl.create_default_context(cafile="keys/worker-ca.crt")
    try:
        with socket.create_connection((src["host"], 18471), timeout=5) as sock:
            with no_cert.wrap_socket(sock, server_hostname=src["host"]) as tls:
                tls.sendall(b"HEAD / HTTP/1.0\r\n\r\n")
                tls.recv(1)
                raise AssertionError("No client certificate alert")
    except ssl.SSLError as exc:
        assert exc.reason == "TLSV13_ALERT_CERTIFICATE_REQUIRED", exc.reason
        print("Worker refused connection without client certificate")
    assert api("probe", type=sql.HIVE, datasource=ref)["status"] == "SUCCESS"
    print("probe SUCCESS")
    attempt("create", "CREATE EXTERNAL TABLE samples (id INT, n BIGINT, amount DECIMAL(12,2), "
            "ok BOOLEAN, label STRING, d DATE, ts TIMESTAMP, f DOUBLE) "
            "ROW FORMAT DELIMITED FIELDS TERMINATED BY '|' STORED AS TEXTFILE "
            f"LOCATION '{(base/'samples').as_uri()}'")
    typed = "SELECT * FROM samples"
    empty = typed+" WHERE id=99"
    limited = "SELECT id FROM samples ORDER BY id LIMIT 1"
    nulls = "SELECT id, label, amount FROM samples WHERE label IS NULL"
    expected = [(1, 9007199254740993, Decimal("10.25"), True, "合成甲", "2024-02-29",
                 datetime(2024, 2, 29, 13, 14, 15, 123456), 1.25),
                (2, None, None, False, None, None, None, -0.5)]
    for key, query, rows in [("typed", typed, expected), ("empty", empty, []),
                             ("nulls", nulls, [(2, None, None)]), ("limit", limited, [(1,)])]:
        attempt(key, query)
        actual = read(query)
        print("readback", key, actual)
        if key == "typed":
            actual.sort()
            assert tuple(map(type, actual[0])) == tuple(map(type, rows[0]))
        assert actual == rows
    attempt("missing", "SELECT * FROM absent71", "FAILED", "SQL_EXECUTION_FAILED")
    attempt("syntax", "SELECT FROM", "FAILED", "SQL_EXECUTION_FAILED")
    attempt("cap", "SELECT 1;"*257, "FAILED", "UNSAFE_SQL")
    attempt("insert", "CREATE EXTERNAL TABLE written (id INT) STORED AS TEXTFILE;"
            "INSERT INTO written VALUES (1),(2); SELECT sum(id) FROM written")
    written = read("SELECT sum(id) FROM written")
    assert written == [(3,)] and sorted(read("SELECT id FROM written")) == [(1,), (2,)]
    print("written", written)
    partial = attempt("partial", "INSERT INTO written VALUES (3); SELECT * FROM absent71; "
            "INSERT INTO written VALUES (4)", "FAILED", "SQL_EXECUTION_FAILED")
    assert partial == ["statement 1 affected 0", "SQL_EXECUTION_FAILED"]
    persisted = sorted(read("SELECT id FROM written"))
    print("after partial", persisted)
    assert persisted == [(1,), (2,), (3,)]
    attempt("source", "CREATE EXTERNAL TABLE manyrows (n STRING) STORED AS TEXTFILE "
            f"LOCATION '{(base/'manyrows').as_uri()}'")
    slow = "SELECT sum(length(sha2(concat(n,n,n,n),256))) FROM manyrows"
    for name, status in [("timeout", "TIMEOUT"), ("cancel", "KILLED")]:
        offset = Path("keys/hive.log").stat().st_size
        assert not active(hive)
        msgs = attempt(name, slow, status, timeout=6 if name == "timeout" else 30, hive=hive)
        assert msgs == ["QUERY_CANCELLED", "SQL_CANCEL_CONFIRMED"]
        drain(hive, name, offset)
    attempt("reuse", "SELECT id FROM samples WHERE id=1")
    assert sorted(read(typed)) == expected
    assert sorted(read("SELECT id FROM written")) == [(1,), (2,), (3,)]


def main():
    config()
    Path("samples").mkdir()
    Path("samples/part").write_text("1|9007199254740993|10.25|true|合成甲|2024-02-29|"
                                    "2024-02-29 13:14:15.123456|1.25\n"
                                    "2|\\N|\\N|false|\\N|\\N|\\N|-0.5\n")
    Path("manyrows").mkdir()
    with open("manyrows/part", "wb") as out:
        for _ in range(50):
            out.write(b"synthetic71\n"*50000)
    with service("hive", java+["org.apache.hive.service.server.HiveServer2"], src["port"],
                 ssl.create_default_context(cafile=src["caFile"])) as hive:
        read("CREATE DATABASE lab71", dict(src, database="default"))
        identity = read("SELECT version(), current_database()")
        print("Native", identity)
        assert identity[0][0].startswith("4.2.1 ") and identity[0][1] == "lab71"
        try:
            with closing(sql.connect(dict(src, password=secrets.token_hex(32)), 10)):
                raise AssertionError("Accepted a wrong password")
        except sql.SqlRejected as exc:
            assert str(exc) == "HS2_CONNECTION_FAILED"
            print("Wrong password rejected")
        try:
            with socket.create_connection((src["host"], src["port"]), timeout=10) as sock:
                with client.wrap_socket(sock, server_hostname=src["host"]):
                    raise AssertionError("Accepted wrong CA")
        except ssl.SSLCertVerificationError:
            print("Wrong CA rejected")
        with worker():
            exercise(hive)
        with closing(sqlite3.connect("file:state/dispatch.sqlite?mode=ro", uri=True)) as db:
            assert {k: tuple(v) for k, *v in db.execute("SELECT id,status,affected,error FROM attempt")} == ledger
            for key, messages in history.items():
                stored = db.execute("SELECT message FROM log WHERE id=? ORDER BY seq", (key,))
                assert [m for m, in stored] == messages
            print("SQLite matched statuses, affected, errors, logs", len(ledger))
        evidence()


def active(hive):
    """Sample this private JVM only. Linux stat fields 14 and 15 are CPU ticks."""
    assert hive.poll() is None
    tasks = {}
    for path in Path(f"/proc/{hive.pid}/task").glob("*/stat"):
        try:
            line = path.read_text()
        except (FileNotFoundError, ProcessLookupError):
            continue
        if "(LocalJobRunner" in line:
            fields = line.rsplit(")", 1)[1].split()
            tasks[path.parent.name] = int(fields[11])+int(fields[12])
    return tasks


def drain(hive, name, offset):
    start = time.monotonic()
    first = active(hive)
    peak_ticks = 0
    print(name, "LocalJobRunner threads at terminal", first)
    while current := active(hive):
        assert time.monotonic()-start < 65, "local thread persisted"
        for tid in current.keys() & first.keys():
            peak_ticks = max(peak_ticks, current[tid]-first[tid])
        time.sleep(.25)
    print(name, "drain s", round(time.monotonic()-start, 2), "CPU s after terminal >=",
          round(peak_ticks/os.sysconf("SC_CLK_TCK"), 2))
    with open("keys/hive.log", "rb") as log:
        log.seek(offset)
        segment = log.read().decode(errors="replace")
    tasks = re.findall(r"LocalJobRunner Starting task: (attempt_local\d+_\d+_m_\d+_\d+)", segment)
    cancels = re.findall(r"SQLOperation Successfully cancelled the query: (\S+)", segment)
    assert len(tasks) == len(cancels) == 1, (tasks, len(cancels))
    operation = re.search(r"Removed queryId: "+re.escape(cancels[0])+r" .*?getHandleIdentifier\(\)=([a-f0-9-]+)", segment)
    assert operation and segment.index(tasks[0]) < segment.index("Successfully cancelled the query:")
    print(name, tasks[0], "operation", operation[1], "cancelled and removed",
          "map finish log", "Finishing task: "+tasks[0] in segment)


def evidence():
    text = Path("keys/hive.log").read_text(errors="replace")
    for label, begin, end, pattern in [
        ("session", "Session opened", "Session closed", r", SessionHandle \[([a-f0-9-]+)\]"),
        ("operation", "Adding operation", "Closing operation", r": OperationHandle .*?getHandleIdentifier\(\)=([a-f0-9-]+)")]:
        opened, closed = (Counter(re.findall(action+pattern, text)) for action in (begin, end))
        print(label, len(opened), len(closed), "unmatched", len(opened-closed), len(closed-opened))
        assert opened and opened == closed and max(opened.values()) == 1
    assert not list(Path("warehouse").rglob(".hive-staging*"))
    assert not list(Path("warehouse").rglob("_temporary"))


if __name__ == "__main__":
    main()
