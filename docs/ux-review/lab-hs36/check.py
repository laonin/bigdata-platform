"""Local mTLS Worker -> TLS Spark Thrift lifecycle check. Start via run.sh only."""
import http.client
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
from worker_server import compute_worker_hmac

ref = dict(environmentId=36, datasourceId=1, database="hs36", physicalClusterId=str(uuid.uuid4()))
src = dict(ref, type=sql.HIVE, user="hs36", auth="CUSTOM", password=secrets.token_hex(32),
           host="localhost", port=19336, caFile=str(Path("tls/ca.pem").resolve()))
secret = secrets.token_hex(32)
client = ssl.create_default_context(cafile=src["caFile"])
client.minimum_version = ssl.TLSVersion.TLSv1_2
client.load_cert_chain("tls/client.pem", "tls/client.key")
clock = time.monotonic


@contextmanager
def service(name, command, port, *, pipe=None, **kwargs):
    with open("tls/"+name+".log", "wb") as log:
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
                with client.wrap_socket(raw,server_hostname="localhost") as channel:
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
    sp.run(["openssl","pkcs12","-export","-passout","stdin","-inkey","tls/hs2.key",
            "-in","tls/hs2.pem","-certfile","tls/ca.pem","-out","tls/hs2.p12"],
           input=(store+"\n").encode(), check=True)
    props = {
        "hive.server2.thrift.bind.host":"127.0.0.1", "hive.server2.thrift.port":src["port"],
        "hive.server2.thrift.min.worker.threads":2, "hive.server2.thrift.max.worker.threads":5,
        "hive.server2.authentication":"CUSTOM", "hive.server2.custom.authentication.class":"LabListener",
        "hive.server2.use.SSL":"true", "hive.server2.keystore.path":base/"tls/hs2.p12",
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
    with os.fdopen(os.memfd_create("hs36"), "w") as mapping:
        fd = mapping.fileno()
        os.fchmod(fd,0o600)
        json.dump([src], mapping)
        mapping.flush()
        env = dict(os.environ, BDP_WORKER_SHARED_SECRET=secret, BDP_OFFLINE_WORKER_ID="hs36",
                   BDP_OFFLINE_STATE_DIR=str(base/"state"), BDP_OFFLINE_CAPACITY="1",
                   BDP_OFFLINE_SOURCES_FILE=f"/proc/self/fd/{fd}")
        cmd = [sys.executable,"-I","-B",str(runner/"worker_server.py"),"--host","127.0.0.1",
               "--port","18436","--require-tls","--tls-cert","tls/worker.pem","--tls-key","tls/worker.key",
               "--tls-client-ca","tls/ca.pem"]
        with service("worker",cmd,18436,env=env,pass_fds=(fd,)) as p:
            yield p


def api(action, **fields):
    body = json.dumps(dict(action=action,workerId="hs36",**fields)).encode()
    ts, nonce = str(int(time.time())), secrets.token_hex(16)
    headers = {"X-BDP-Worker-Timestamp":ts, "X-BDP-Worker-Nonce":nonce,
               "X-BDP-Worker-Signature":compute_worker_hmac(secret,ts,nonce,body),
               "Content-Type":"application/json"}
    with closing(http.client.HTTPSConnection("localhost",18436,context=client,timeout=20)) as conn:
        conn.request("POST","/api/v1/worker/offline",body,headers)
        res = conn.getresponse()
        if action == "probe":
            print("Worker HTTP Server", res.getheader("Server", "").strip())
        result = json.loads(res.read())
        assert res.status == 200, (action,res.status,result.get("errorCode"))
        return result


def read(query, source=src):
    with closing(sql.connect(source,60)) as conn, closing(conn.cursor()) as cur:
        sql.verify_connection(cur,source,{})
        cur.execute(query)
        if query.startswith("SELECT"):
            return cur.fetchall()


def events():
    return [line.split() for line in Path("events").read_text().splitlines(keepends=True) if line.endswith("\n")]


def snapshot(w):
    ev = events()
    active = {}
    for _,kind,key,*rest in ev:
        if kind in ("task","job","session","operation"):
            active[kind,key] = 1
        match = {"done":"task","end":"job","disconnect":"session","closeOp":"operation"}
        if kind in match:
            active.pop((match[kind],key),None)
    children = set()
    for f in Path(f"/proc/{w.pid}/task").glob("*/children"):
        try:
            children.update(f.read_text().split())
        except FileNotFoundError:
            pass
    sessions = sp.check_output(["ss","-Htn","state","established","sport = :19336"]).splitlines()
    leftovers = [f.name for f in Path("data/warehouse").rglob("*")
                 if f.name.startswith(("_temporary",".spark-staging",".hive-staging"))]
    return dict(jobs=sum(k=="job" for k,_ in active),tasks=sum(k=="task" for k,_ in active),
                hs2_sessions=sum(k=="session" for k,_ in active),
                hs2_operations=sum(k=="operation" for k,_ in active),
                children=len(children),tcp=len(sessions),
                attempts=len(list(Path("state").glob("attempt-*"))),staging=len(leftovers))


def quiet(w, label):
    start = clock()
    before = snapshot(w)
    deadline = clock()+8
    after = before
    while any(after.values()) and clock()<deadline:
        time.sleep(.2)
        after = snapshot(w)
    print(label, "residuals",before, "settled",after if before!=after else "unchanged",round(clock()-start,3),"s")
    return not any(after.values())


def heavy_start(ev):
    stages = {x[2] for x in ev if x[1]=="stage" and x[3]=="8"}
    return next((int(x[0]) for x in ev if x[1]=="task" and x[3] in stages),None)


def run(key, script, timeout=60, interrupt=""):
    request = dict(type=sql.HIVE, datasource=ref, dispatchId=key, timeoutSeconds=timeout,script=script)
    start, first = clock(), len(events())
    status = api("submit",**request)
    print(key, "submit",status["status"],"timeout",timeout)
    fired = False
    request_at = None
    while status["status"] in ("RUNNING","CANCEL_REQUESTED"):
        if clock()-start > timeout+15:
            raise TimeoutError(key)
        time.sleep(.12)
        status = api("status",dispatchId=key)
        stamp = heavy_start(events()[first:])
        if interrupt and stamp and not fired and status["status"]=="RUNNING" and time.time()*1000-stamp>400:
            print(key,"RUNNING with Spark task",round(clock()-start,2),"s")
            fired = True
            if interrupt=="cancel":
                request_at = time.time_ns()//1_000_000
                status = api("cancel",dispatchId=key)
                print(key,"cancel ack",status["status"])
    observed = time.time_ns()//1_000_000
    elapsed = round(clock()-start,3)
    log = [e["message"] for e in status["logs"]]
    print(key,"terminal",status["status"],status["errorCode"],elapsed,"s",log)
    return request,status,first,fired,observed,request_at

def verify_stop(ev, observed, request_at, confirmed):
    start = heavy_start(ev)
    stage = next(x[2] for x in ev if x[1]=="stage" and x[3]=="8")
    job_event = next(x for x in ev if x[1]=="job" and len(x)>4 and stage in x[4].split(","))
    job, operation = job_event[2:4]
    assert any(x[1:3]==["operation",operation] for x in ev)
    assert any(x[1:3]==["closeOp",operation] for x in ev)
    cancelled = [int(x[0]) for x in ev if x[1:3]==["cancelOp",operation]]
    ends = [x for x in ev if x[1]=="end" and x[2]==job]
    killed = [int(x[0]) for x in ev if x[1]=="done" and x[3]==stage and x[4]=="TaskKilled"]
    print("HS2 event counts", {kind:sum(x[1]==kind for x in ev) for kind in
          ("session","disconnect","operation","cancelOp","closeOp")})
    print("Spark job",job,"stage",stage,"state",[x[3] for x in ends],"TaskKilled",len(killed))
    print("matching HS2 OperationCanceled (ms from first task)",[t-start for t in cancelled])
    finished = [(int(x[0]),x[4]) for x in ev if x[1]=="done" and x[3]==stage]
    assert finished, "No task finished in the target stage"
    last, reason = max(finished)
    print("worker terminal -> Spark job end / last task end (ms)",
          int(ends[0][0])-observed if ends else "-", last-observed, reason)
    assert len(ends)==1 and ends[0][3]=="cancelled"
    if confirmed:
        assert cancelled, "Worker reported QUERY_CANCELLED without matching HS2 event"
    end = int(ends[0][0])
    print("relative to 1st task (ms): cancel POST",request_at-start if request_at else "-",
          "job cancelled",end-start,"task killed",max(killed)-start if killed else "-",
          "worker terminal first seen",observed-start)
    if request_at:
        assert start < request_at < end
    assert not any(x[1]=="end" and x[3]=="JobSucceeded$" and int(x[0])>end for x in ev)


def classification(messages, terminal):
    # An explicit uncertainty overrides even a late child acknowledgement.
    if "SQL_CANCEL_UNCONFIRMED" in messages:
        assert "SQL_CANCEL_CONFIRMED" not in messages, "Conflicting supervisor markers"
        return "SQL_CANCEL_UNCONFIRMED"
    assert messages.count("SQL_CANCEL_CONFIRMED")==1, "Missing or repeated supervisor acknowledgement"
    assert messages.count("QUERY_CANCELLED")==1, "Missing or repeated driver acknowledgement"
    assert messages.index("QUERY_CANCELLED") < messages.index("SQL_CANCEL_CONFIRMED")
    return terminal


def rows(case):
    # New authenticated HS2 sessions. No Worker status or affected count is used.
    facts = read(f"SELECT n,total FROM facts WHERE case_id='{case}'")
    phases = sorted(x[0] for x in read(f"SELECT phase FROM audit WHERE case_id='{case}'"))
    print(case,"facts",facts,"audit",phases)
    return facts,phases


def exercise(w,req):
    observations = {}
    for case,expected in (("cancel","KILLED"),("timeout","TIMEOUT")):
        script = f"""
        INSERT INTO audit VALUES ('{case}','before');
        INSERT INTO facts SELECT '{case}',count(*),sum(length(sha2(cast(id AS STRING),256)))
            FROM range(0,12000000,1,8);
        INSERT INTO audit VALUES ('{case}','after');"""
        job, result, first, fired, observed, sent = run(case,script,5 if case=="timeout" else 60,case)
        settled = quiet(w,case)
        assert fired, "No in-flight Spark task observed. This run is inconclusive."
        messages = [entry["message"] for entry in result["logs"]]
        code = classification(messages, expected)
        assert result["status"]==expected and result["errorCode"]==code, (case,code)
        observations[case] = (expected,code,messages)
        assert settled, "Check for work surviving the terminal state"
        verify_stop(events()[first:],observed,sent,code==expected)
        assert rows(case)==([],["before"])
        checkpoint = len(events())
        repeat = api("submit",**job)
        time.sleep(.6)
        assert repeat["status"]==expected and repeat["errorCode"]==code and repeat["logs"]==result["logs"]
        assert len(events())==checkpoint
        print(case,"same ID",expected,code,"new Spark events 0")
        assert api("probe",**req)=={"status":"SUCCESS"}
        # Explicit new attempt, same three SQL statements. Observe any repeated prefix.
        new_job, retry, *_ = run(case+"-retry",script,90)
        assert retry["status"]=="SUCCESS" and len(retry["logs"])==3
        assert api("submit",**new_job)["status"]=="SUCCESS"
        assert quiet(w,case+"-retry")
        assert rows(case)==([(12000000,768000000)],["after","before","before"])
        original = api("status",dispatchId=case)
        assert (original["status"],original["errorCode"],original["logs"])==(expected,code,result["logs"])
        print(case,"after new ID, original status, code and logs unchanged")
    time.sleep(3)
    assert sorted(read("SELECT * FROM facts"))==[("cancel",12000000,768000000),("timeout",12000000,768000000)]
    assert quiet(w,"final")
    print("HS2 total events", {kind:sum(x[1]==kind for x in events()) for kind in
          ("session","disconnect","operation","cancelOp","closeOp")})
    assert not any(snapshot(w).values()), "Remaining resources at final check"
    print("Verified two partial commits and duplicate prefixes on explicit whole-script retry")
    return observations

def check(w):
    req = dict(type=sql.HIVE,datasource=ref)
    print("mTLS probe",api("probe",**req))
    setup = """CREATE TABLE audit (case_id STRING, phase STRING) USING PARQUET;
               CREATE TABLE facts (case_id STRING, n BIGINT, total BIGINT) USING PARQUET;
               INSERT INTO audit VALUES ('control','warm');
               SELECT count(*) FROM audit;"""
    assert run("setup",setup)[1]["status"]=="SUCCESS"
    assert read("SELECT * FROM audit")==[("control","warm")]
    assert quiet(w,"setup")
    return exercise(w,req)


def verify_archive(root, observations):
    import sqlite3
    from collections import Counter

    events = [line.split() for line in (root/"events").read_text().splitlines()]
    for start, end in (("session","disconnect"), ("operation","closeOp"), ("job","end"), ("task","done")):
        opened = Counter(e[2] for e in events if e[1]==start)
        closed = Counter(e[2] for e in events if e[1]==end)
        assert opened and opened==closed, f"Missing or unmatched {start} events"
        print(start, "paired by ID", sum(opened.values()))
    # Only the stopped, disposable lab Worker database is opened here.
    uri = (root/"state/dispatch.sqlite").as_uri()+"?mode=ro&immutable=1"
    with closing(sqlite3.connect(uri,uri=True)) as db:
        states = dict(db.execute("SELECT id,status FROM attempt"))
        print("stored outcomes", states)
        assert states=={"setup":"SUCCESS","cancel":"KILLED","timeout":"TIMEOUT",
                        "cancel-retry":"SUCCESS","timeout-retry":"SUCCESS"}
        for key in ("cancel","timeout"):
            messages = [x[0] for x in db.execute("SELECT message FROM log WHERE id=? ORDER BY seq",(key,))]
            code = db.execute("SELECT error FROM attempt WHERE id=?",(key,)).fetchone()[0]
            print("SQLite",key,states[key],code,messages)
            assert code==classification(messages,states[key])
            assert (states[key],code,messages)==observations[key], "Stopped Worker disagrees with HTTP response"
    assert not list((root/"state").glob("attempt-*"))


def main():
    Path("events").touch()
    with spark() as server:
        read("CREATE DATABASE hs36",dict(src,database="default"))
        with worker() as w:
            observations = check(w)
        print("spark", next(line for line in Path(f"/proc/{server.pid}/status").read_text().splitlines()
                             if line.startswith("VmHWM")))
    verify_archive(base,observations)
    assert not sp.check_output(["ss","-Hltn"])
    print("No lab listeners or attempt directories")


if __name__=="__main__":
    main()
