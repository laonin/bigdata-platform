"""Sequential direct mTLS Worker controls on a second, clean R44-style lab."""
from collections import Counter
from contextlib import closing
import http.client
import json
import os
from pathlib import Path
import secrets
import sys
import time

sys.path.insert(0,os.environ["prior"])
import verify as lab
from worker_server import compute_worker_hmac

secret,client = lab.secret,lab.client


def api(action, **fields):
    body = json.dumps(dict(action=action,workerId="hs44",**fields)).encode()
    ts, nonce = str(int(time.time())), secrets.token_hex(16)
    headers = {"X-BDP-Worker-Timestamp":ts, "X-BDP-Worker-Nonce":nonce,
               "X-BDP-Worker-Signature":compute_worker_hmac(secret,ts,nonce,body),
               "Content-Type":"application/json"}
    with closing(http.client.HTTPSConnection("localhost",18444,context=client,timeout=20)) as conn:
        conn.request("POST","/api/v1/worker/offline",body,headers)
        res = conn.getresponse()
        if action == "probe":
            print("Worker HTTP Server", res.getheader("Server", "").strip())
        result = json.loads(res.read())
        assert res.status == 200, (action,res.status,result.get("errorCode"))
        return result



def stamps(key):
    rows = [x.split() for x in Path("trace45").read_text().splitlines() if len(x.split())==6]
    pid = next((r[5].split(",")[0] for r in rows if r[3]==key and r[4]=="spawn"),None)
    return {r[4]:int(r[0])/1e9 for r in rows if r[2]==pid or r[3]==key}


def attempt(key, phase=None, timeout=5):
    sql = "SELECT sum(length(sha2(cast(id AS STRING),256))) FROM range(0,12000000,1,8)"
    if timeout==8:
        sql = sql.replace("12000000","24000000")
    first = len(lab.events())
    deadline = time.monotonic()+35
    result = api("submit", type=lab.sql.HIVE, datasource=lab.ref, dispatchId=key,
                 timeoutSeconds=timeout if phase is None else 25,script=sql)
    if phase is not None:
        # Normal user action timed relative to the first long status poll.
        while time.monotonic()<deadline:
            snap = stamps(key)
            if "normal_poll" in snap:
                target = snap["normal_poll"]+phase
                time.sleep(max(0,target-time.monotonic()))
                result = api("cancel",dispatchId=key)
                break
            time.sleep(.03)
    while result["status"] in ("RUNNING","CANCEL_REQUESTED"):
        assert time.monotonic()<deadline
        time.sleep(.12)
        result = api("status",dispatchId=key)
    msgs = [x["message"] for x in result["logs"]]
    print("CONTROL",key,phase,result["status"],result["errorCode"],msgs)
    assert result["status"]==("TIMEOUT" if phase is None else "KILLED")
    while time.monotonic()<deadline:
        ev = lab.events()[first:]
        if all(Counter(x[2] for x in ev if x[1]==a)==Counter(x[2] for x in ev if x[1]==b)
               for a,b in (("session","disconnect"),("operation","closeOp"),("job","end"),("task","done"))):
            break
        time.sleep(.1)
    else:
        raise RuntimeError("Spark resources still outstanding")
    assert any(x[1]=="end" and x[3]=="cancelled" for x in ev)
    snap = stamps(key)
    print("from poll (ms)", {k:round((v-snap["normal_poll"])*1000,2) for k,v in snap.items()
                             if k in ("grace_start","cancel_call","canceled_state","pipe_QUERY_CANCELLED",
                                      "grace_expired","reaped","decision")})
    return snap, msgs


def main():
    assert os.environ["LAB44"]=="1" and __debug__
    Path("events").touch()
    with lab.spark():
        lab.read("CREATE DATABASE hs44",dict(lab.src,database="default"))
        lab.read("SELECT sum(length(sha2(cast(id AS STRING),256))) FROM range(0,10000,1,1)")
        with lab.worker():
            if os.environ["mode"]=="timer":
                for i in range(6):
                    _,msgs = attempt("timer"+str(i),timeout=8)
                    if msgs==["QUERY_CANCELLED","SQL_CANCEL_UNCONFIRMED"] and i:
                        break
            else:
                attempt("timeout5")
                attempt("late",4.1)
                phase = 2.22
                for i in range(8):
                    snap,msgs = attempt("edge"+str(i),phase)
                    if msgs==["QUERY_CANCELLED","SQL_CANCEL_UNCONFIRMED"]:
                        print("R44 marker pair reproduced")
                        break
                    phase += .055 if "grace_expired" in snap else -.045
                    phase = min(2.65,max(2.12,phase))
        ev = lab.events()
        for a,b in (("session","disconnect"),("operation","closeOp"),("job","end"),("task","done")):
            opened = Counter(x[2] for x in ev if x[1]==a)
            assert opened and opened==Counter(x[2] for x in ev if x[1]==b)
            print(a,"matched",sum(opened.values()))
    assert not list(Path("state").glob("attempt-*"))
    lab.check_stopped()


if __name__=="__main__":
    main()
