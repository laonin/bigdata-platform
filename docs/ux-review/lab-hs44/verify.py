"""Local mTLS Worker -> TLS Spark Thrift lifecycle check. Start via run.sh only."""
from collections import Counter
import sqlite3
from importlib.metadata import version
import json
import os
import secrets
import socket
import ssl
import subprocess as sp
import sys
import time
import uuid
from contextlib import closing, contextmanager
from pathlib import Path

home, base, runner = Path.home(), Path.cwd(), Path(os.environ["RUNNER"])
sys.path.insert(0, str(runner))
import offline_sql as sql
from worker_server import BackfillWorkerRequestHandler


ref = dict(environmentId=44, datasourceId=1, database="hs44", physicalClusterId=str(uuid.uuid4()))
src = dict(ref, type=sql.HIVE, user="hs44", auth="CUSTOM", password=secrets.token_hex(32),
           host="localhost", port=19344, caFile=str(Path("keys/hs2-ca.crt").resolve()))
secret = secrets.token_hex(32)
client = ssl.create_default_context(cafile="keys/worker-ca.crt")
client.minimum_version = ssl.TLSVersion.TLSv1_2
client.load_cert_chain("keys/client.crt", "keys/client.key")



@contextmanager
def service(name, command, port, *, pipe=None, **kwargs):
    with open("keys/"+name+".log", "wb") as log:
        p = sp.Popen(command, stdin=sp.PIPE if pipe else sp.DEVNULL,
                     stdout=log, stderr=sp.STDOUT, **kwargs)
        try:
            if pipe:
                p.stdin.write(pipe)
                p.stdin.close()
            for _ in range(300):
                if p.poll() is not None:
                    raise RuntimeError(name+" exited during startup")
                if sp.check_output(["ss","-H","-ltn","sport = :"+str(port)]):
                    break
                time.sleep(.3)
            else:
                raise TimeoutError(name+" did not listen")
            with socket.create_connection(("127.0.0.1",port),timeout=10) as raw:
                ctx = client if name=="worker" else ssl.create_default_context(cafile=src["caFile"])
                with ctx.wrap_socket(raw,server_hostname="localhost") as channel:
                    print(name, port, channel.version(), channel.cipher()[0], "verified")
            yield p
        finally:
            if p.poll() is None:
                p.terminate()
                try:
                    p.wait(timeout=15)
                except sp.TimeoutExpired:
                    p.kill()
                    p.wait()
                    raise
            print(name, "stopped", p.returncode)


def spark():
    store = secrets.token_hex(32)
    sp.run(["openssl","pkcs12","-export","-passout","stdin","-inkey","keys/hs2.key",
            "-in","keys/hs2.crt","-certfile","keys/hs2-ca.crt","-out","keys/hs2.p12"],
           input=(store+"\n").encode(), check=True)
    props = {
        "hive.server2.thrift.bind.host":"127.0.0.1", "hive.server2.thrift.port":src["port"],
        "hive.server2.thrift.min.worker.threads":2, "hive.server2.thrift.max.worker.threads":5,
        "hive.server2.authentication":"CUSTOM", "hive.server2.custom.authentication.class":"LabListener",
        "hive.server2.use.SSL":"true", "hive.server2.keystore.path":base/"keys/hs2.p12",
        "hive.metastore.warehouse.dir":(base/"data/warehouse").as_uri(),
        "javax.jdo.option.ConnectionURL":f"jdbc:derby:;databaseName={base}/data/metastore;create=true",
        "hive.exec.scratchdir":base/"scratch/hive", "hive.exec.local.scratchdir":base/"scratch/local",
        "hive.downloaded.resources.dir":base/"scratch/resources",
        "hive.server2.logging.operation.log.location":base/"scratch/operations",
    }
    Path("conf/hive-site.xml").write_text("<configuration>"+ "".join(
        f"<property><name>{k}</name><value>{v}</value></property>" for k,v in props.items())
        +"</configuration>")
    packages = ("java.lang java.lang.invoke java.lang.reflect java.io java.net java.nio java.util "
                "java.util.concurrent java.util.concurrent.atomic sun.nio.ch sun.nio.cs sun.security.action "
                "sun.util.calendar").split()
    cmd = ["java", "-XX:ActiveProcessorCount=1","-Xms128m","-Xmx800m","-XX:MaxDirectMemorySize=192m",
           "-XX:MaxMetaspaceSize=320m","-XX:ReservedCodeCacheSize=96m",
           *[f"--add-opens=java.base/{pkg}=ALL-UNNAMED" for pkg in packages],
           f"-Duser.home={home}",f"-Djava.io.tmpdir={base}/scratch",f"-Djdk.net.hosts.file={base}/conf/hosts",
           f"-Dderby.system.home={base}/data", "-Dspark.master=local[1]", "-Dspark.ui.enabled=false",
           "-Dspark.driver.host=127.0.0.1","-Dspark.driver.bindAddress=127.0.0.1",
           f"-Dspark.sql.warehouse.dir=file:{base}/data/warehouse", f"-Dspark.local.dir={base}/scratch",
           "-Dspark.sql.shuffle.partitions=1", "-Dspark.extraListeners=LabListener",
           "-cp",f"conf:{home}/jars/*","LabListener"]
    return service("spark",cmd,src["port"],pipe=(store+"\n"+src["password"]+"\n").encode())


@contextmanager
def worker():
    # The protected source mapping lives only in an anonymous, owner-only Linux fd.
    with os.fdopen(os.memfd_create("hs44"), "w") as mapping:
        fd = mapping.fileno()
        os.fchmod(fd,0o600)
        json.dump([src], mapping)
        mapping.flush()
        env = dict(os.environ, BDP_WORKER_SHARED_SECRET=secret, BDP_OFFLINE_WORKER_ID="hs44",
                   BDP_OFFLINE_STATE_DIR=str(base/"state"), BDP_OFFLINE_CAPACITY="1",
                   BDP_OFFLINE_SOURCES_FILE=f"/proc/self/fd/{fd}")
        cmd = [sys.executable,"-I","-B",str(runner/"worker_server.py"),"--host","127.0.0.1",
               "--port","18444","--require-tls","--tls-cert","keys/worker.crt","--tls-key","keys/worker.key",
               "--tls-client-ca","keys/worker-ca.crt"]
        with service("worker",cmd,18444,env=env,pass_fds=(fd,)) as p:
            yield p


def read(query, source=src):
    with closing(sql.connect(source,60)) as conn, closing(conn.cursor()) as cur:
        sql.verify_connection(cur,source,{})
        cur.execute(query)
        if query.startswith("SELECT"):
            return cur.fetchall()


def events():
    return [line.split() for line in Path("events").read_text().splitlines(keepends=True) if line.endswith("\n")]


def exercise():
    expected = [(1,14),(2,27),(3,99),(4,77)]
    sizes = {"success":2, "partial":3, "control":3, "timed":4, "slow":4}
    ledger, checks = {}, []
    cmd = ["java","-XX:ActiveProcessorCount=1","-Xms32m","-Xmx220m","-XX:+UseSerialGC",
           "-XX:MaxMetaspaceSize=160m","-XX:ReservedCodeCacheSize=64m",
           f"-Duser.home={home}",f"-Djava.io.tmpdir={base}/tmp","-cp",os.environ["CP44"],
           "com.bdp.offline.Gateway44"]
    with sp.Popen(cmd, stdin=sp.PIPE, stdout=sp.PIPE, text=True) as p:
        try:
            p.stdin.write(ref["physicalClusterId"]+"\n"+secret+"\n")
            p.stdin.flush()
            for line in p.stdout:
                print(line, end="")
                if line.startswith("LEDGER "):
                    item = json.loads(line[7:])
                    key = item["dispatch"]
                    assert key not in ledger
                    ledger[key] = item
                if line.startswith("READBACK "):
                    marker = line.split()[1]
                    rows = read("SELECT id,n FROM events44 ORDER BY id")
                    print("TLS rows", marker, rows)
                    assert rows == expected[:sizes[marker.split("-")[0]]]
                    checks.append(marker)
                    p.stdin.write("verified\n")
                    p.stdin.flush()
            assert p.wait(timeout=10)==0, "gateway harness failed"
        finally:
            if p.poll() is None:
                p.kill()
    assert checks == [name+"-"+phase for name in sizes for phase in ("first-terminal","final")]
    pairs = [(x["name"], x["no"]) for x in ledger.values()]
    assert pairs[:5] == [
        ("success",1),("partial",1),("control",1),("control",2),("timed",1)]
    assert pairs[5:] in ([("slow",1)], [("slow",1),("slow",2)])
    for item in list(ledger.values())[5:]:
        if item["reason"]=="TIMEOUT":
            assert item["logs"]==["QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"]
        else:
            assert item["reason"]=="SQL_CANCEL_UNCONFIRMED" and "SQL_CANCEL_UNCONFIRMED" in item["logs"]
    return ledger


def verify_archive(ledger):
    uri = (base/"state/dispatch.sqlite").as_uri()+"?mode=ro&immutable=1"
    with closing(sqlite3.connect(uri,uri=True)) as db:
        attempts = list(db.execute("SELECT id,status,affected,error FROM attempt"))
        assert len(attempts)==len(ledger)
        for key,status,affected,error in attempts:
            item = ledger[key]
            messages = [x[0] for x in db.execute("SELECT message FROM log WHERE id=? ORDER BY seq",(key,))]
            print("Worker",key,status,affected,error,messages)
            expected = item["state"]
            if expected=="RETRY_WAIT":
                expected = "TIMEOUT" if item["name"]=="slow" else "FAILED"
            assert status==expected
            assert affected==0 and messages==item["logs"]
            if status!="SUCCESS":
                assert error == item["reason"].removeprefix("SQL_PARTIAL_EXECUTION:")
    assert not list((base/"state").glob("attempt-*"))


def verify_spark(ledger):
    ev = events()
    for start,end in (("session","disconnect"),("operation","closeOp"),("job","end"),("task","done")):
        opened = Counter(e[2] for e in ev if e[1]==start)
        closed = Counter(e[2] for e in ev if e[1]==end)
        print(start, "opened/closed", sum(opened.values()),sum(closed.values()))
        assert opened and opened==closed, f"Unmatched {start} IDs"
    stages = {e[2] for e in ev if e[1]=="stage" and e[3]=="8"}
    jobs = [e for e in ev if e[1]=="job" and stages.intersection(e[4].split(","))]
    ends = [e for e in ev if e[1]=="end" and e[3]=="cancelled"]
    tasks = [e for e in ev if e[1]=="done" and e[3] in stages]
    print("8-way jobs",jobs,"cancelled",ends,"tasks",tasks)
    cancels = {e[2] for e in ev if e[1]=="cancelOp"}
    print("HS2 cancelOp",sorted(cancels))
    assert len(jobs)==len(ends)==len(ledger)-4
    assert {e[2] for e in jobs} == {e[2] for e in ends}
    assert {e[3] for e in jobs} == cancels
    assert stages == {e[3] for e in tasks}
    assert not list((base/"data/warehouse").rglob("_temporary"))
    assert not list((base/"data/warehouse").rglob(".hive-staging*"))


def check_stopped():
    assert not sp.check_output(["ss","-Hltn"])
    print("No lab listeners or attempt directories")


def main():
    assert os.environ["LAB44"]=="1" and __debug__
    print(sys.version, "PyHive", version("PyHive"), "thrift", version("thrift"))
    print("Worker",BackfillWorkerRequestHandler.server_version)
    Path("events").touch()
    with spark() as server:
        read("CREATE DATABASE hs44",dict(src,database="default"))
        with worker():
            ledger = exercise()
        # Demand matching IDs while Spark is still serving.
        verify_spark(ledger)
        print("spark", next(line for line in Path(f"/proc/{server.pid}/status").read_text().splitlines()
                             if line.startswith("VmHWM")))
    verify_archive(ledger)
    check_stopped()


if __name__=="__main__":
    main()
