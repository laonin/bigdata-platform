"""Cross-check Worker decisions, child lifecycle and real HS2/Spark events."""
import sqlite3
from contextlib import closing
from pathlib import Path
from datetime import datetime, timezone


def utc(ns):
    return datetime.fromtimestamp(ns/1e9,timezone.utc).isoformat(timespec="milliseconds")


def analyze(root):
    raw = [x.split() for x in (root/"trace45").read_text().splitlines()]
    trace = sorted((int(m),int(t),p,k,l,i) for m,t,p,k,l,i in raw)
    events = [x.split() for x in (root/"events").read_text().splitlines()]
    uri = (root/"state/dispatch.sqlite").as_uri()+"?mode=ro&immutable=1"
    with closing(sqlite3.connect(uri,uri=True)) as db:
        attempts = list(db.execute("SELECT id,error FROM attempt WHERE status in ('TIMEOUT','KILLED') ORDER BY rowid"))
        assert len(attempts)>=2
        for key,error in attempts:
            messages = [r[0] for r in db.execute("SELECT message FROM log WHERE id=? ORDER BY seq",(key,))]
            one(trace,events,key,error,messages)


def one(trace,events,key,error,messages):
    info = next(r[-1] for r in trace if r[3]==key and r[4]=="spawn")
    pid,deadline = info.split(",")
    rows = [r for r in trace if r[2]==pid or r[3]==key]
    def point(label):
        return next(r for r in rows if r[4]==label)
    start,wall = point("grace_start")[:2]
    print("TRACE",key,"pid",pid,"t0",utc(wall),"wait minus deadline ms",round((start-int(deadline))/1e6,2))
    ticks = [(round((m-start)/1e6,2),label,info) for m,t,p,k,label,info in rows
             if m>=start-5_000_000_000 and label!="Cursor.poll_start"]
    for m,t,*_ in rows:
        assert abs((t-wall)-(m-start))<30_000_000, "clock skew"
    jobs = [r for r in events if r[1]=="job" and int(r[0])*1e6<wall and
            any(e[1]=="end" and e[2]==r[2] and e[3]=="cancelled" and
                int(e[0])*1e6>=wall-10_000_000 for e in events)]
    assert len(jobs)==1
    job = jobs[0]
    for t,label,ident,*detail in events:
        if ((label in ("cancelOp","closeOp","operation") and ident==job[3])
            or (label in ("job","end") and ident==job[2])
            or (label=="done" and detail[0] in job[4].split(",") and detail[1]=="TaskKilled")):
            ticks.append((round((int(t)*1_000_000-wall)/1e6,2),"spark_"+label,ident))
    for delta,label,detail in sorted(ticks):
        print(f"{delta:9.2f} {label:27} {detail}")
    labels = {r[4] for r in rows}
    flags = point("decision")[-1]
    assert "child_start" in labels and "joined" in labels
    assert point("joined")[-1]=="ok" and "pipe=0" in flags
    if "QUERY_CANCELLED" in messages:
        assert "canceled_state" in labels and "pipe_QUERY_CANCELLED" in labels
    if "grace_expired" in labels:
        wait_ms = (point("grace_expired")[0]-start)/1e6
        assert wait_ms>=3000 and "uncertain=1" in flags and error=="SQL_CANCEL_UNCONFIRMED"
        print("supervisor grace expired",round(wait_ms,2),"ms")
    if error in ("TIMEOUT","KILLED"):
        assert "SQL_CANCEL_CONFIRMED" in messages and "grace_expired" not in labels
        assert flags=="query=1,uncertain=0,pipe=0"
    print("EVIDENCE",key,error,flags,messages)


if __name__=="__main__":
    analyze(Path.cwd())
