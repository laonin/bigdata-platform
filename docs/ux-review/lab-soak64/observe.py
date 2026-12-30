"""Passive observer. Store only counts, clock readings and synthetic outputs."""

import json
import os
import sys
import time
from pathlib import Path
from urllib.request import ProxyHandler, build_opener

import pymysql

ROOT = Path(os.environ["LOCALAPPDATA"]) / "BDP"
HOME = ROOT / "metrics64"
DEPLOY = ROOT / "workspace-18080"


def read(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def connection():
    cfg = {}
    project = Path(read(DEPLOY / "paths.json")["Original"])
    for line in (project / ".env").read_text(encoding="utf-8-sig").splitlines():
        k, _, v = line.strip().partition("=")
        if k in (
            "BDP_MYSQL_HOST",
            "BDP_MYSQL_PORT",
            "BDP_MYSQL_USER",
            "BDP_MYSQL_PASSWORD",
        ):
            cfg[k[10:]] = v.strip().strip('"').strip("'")
    assert cfg["HOST"] in ("localhost", "127.0.0.1")
    return pymysql.connect(
        host="127.0.0.1",
        port=int(cfg["PORT"]),
        user=cfg["USER"],
        password=cfg["PASSWORD"],
        database="bdp_workspace_v6_18080",
        connect_timeout=4,
        read_timeout=6,
    )


def snapshot(start):
    now = int(time.time())
    state = read(DEPLOY / "state.json")
    result = read(HOME / "results.json")
    boundary = start + 14400
    report = {
        "epoch": now,
        "release": Path(state["Dir"]).name,
        "pid": state["Id"],
        "sampleAge": now - result["now"],
    }
    problems = []
    try:
        with build_opener(ProxyHandler({})).open(
            "http://127.0.0.1:18080/actuator/health", timeout=4
        ) as page:
            report["health"] = json.loads(page.read())["status"]
    except OSError:
        report["health"] = "UNREACHABLE"
    if report["health"] != "UP" or report["sampleAge"] > 45:
        problems.append("platform or output observer")
    with connection() as conn, conn.cursor() as cur:
        cur.execute("START TRANSACTION READ ONLY")
        cur.execute(
            "select id,revision,state,sha2(cast(draft as char),256) from bdp_offline_task where id in (1,2,3) order by id"
        )
        baseline = read(HOME / "baseline.json")
        report["draftsUnchanged"] = [list(r) for r in cur.fetchall()] == baseline
        if not report["draftsUnchanged"]:
            problems.append("baseline changed, check ownership")
        cur.execute(
            "select heartbeat,capacity from bdp_scheduler_worker where worker_id='qa64-metrics'"
        )
        beat = cur.fetchone()
        report["beatAge"] = now - int(beat[0]) // 1000 if beat else None
        if report["beatAge"] is None or not -2 <= report["beatAge"] <= 30:
            problems.append("worker heartbeat")
        cur.execute(
            "select id,code,state,published_no,next_fire from bdp_offline_task where environment_id=1 and json_extract(draft,'$.datasourceId')=640064 order by id"
        )
        tasks = cur.fetchall()
        report["tasks"] = []
        for tid, code, state, ver, nxt in tasks:
            table = code.split(".")[-1]
            if table not in result["results"]:
                problems.append("unknown synthetic task " + str(tid))
                continue
            out = result["results"][table]
            cur.execute(
                """select i.id,i.biz_time,i.state,i.attempt_no,i.version_no,i.created_at,
                count(a.dispatch_id),max(a.finished_at),min(a.started_at),count(distinct a.dispatch_id)
                from bdp_offline_task_instance i left join bdp_offline_task_attempt a on i.id=a.instance_id
                where i.task_id=%s and i.slot='CRON' group by i.id,i.biz_time,i.state,i.attempt_no,i.version_no,i.created_at order by i.biz_time""",
                (tid,),
            )
            rows = cur.fetchall()
            slots = [r[1] // 1000 for r in rows]
            ok = [r for r in rows if r[2] == "SUCCESS"]
            if len(slots) != len(set(slots)) or any(
                t < start or t >= boundary or (t - start) % 300 for t in slots
            ):
                problems.append(table + " wrong slot")
            fails = [
                r[0]
                for r in rows
                if r[3] > 1
                or r[4] != 1
                or r[6] > 1
                or r[9] != r[6]
                or r[2] in ("KILLED", "LOST", "FAILED", "TIMEOUT")
            ]
            if fails:
                problems.append(table + " failed or retried")
            # Allow one minute for ticks, worker reconciliation and the 10-second result observer.
            due = set(range(start, min(boundary, now - 59), 300))
            if due - {r[1] // 1000 for r in ok}:
                problems.append(table + " unfinished")
            expected = {t // 300 for t in due}
            actual = {int(t) for t in out["ticks"] if start <= int(t) * 300 < boundary}
            if expected - actual or out["invalid"]:
                problems.append(table + " output")
            report["tasks"].append(
                {
                    "id": tid,
                    "table": table,
                    "state": state,
                    "version": ver,
                    "next": nxt,
                    "cron": len(rows),
                    "ok": len(ok),
                    "attempts": sum(r[6] for r in rows),
                    "invalid": fails,
                    "output": len(actual),
                    "maxStartMs": max([int(r[8]) - r[1] for r in ok if r[8]] or [0]),
                    "maxFinishMs": max([int(r[7]) - r[1] for r in ok if r[7]] or [0]),
                }
            )
        if now >= start and len(tasks) != 3:
            problems.append("task count")
        conn.rollback()
    report["issues"] = problems
    return report


def monitor():
    start = read(HOME / "window.json")["first"]
    with (HOME / "samples.jsonl").open("x", encoding="utf-8") as sink:
        for seq in range(241):
            when = start + seq * 60
            time.sleep(max(0, when - time.time()))
            try:
                row = snapshot(start)
            except (OSError, ValueError, KeyError, TypeError, pymysql.MySQLError) as ex:
                row = {"epoch": int(time.time()), "issues": [type(ex).__name__]}
            if row["epoch"] - when > 15:
                row["issues"].append("sampling gap")
            sink.write(json.dumps(dict(row, seq=seq), separators=(",", ":")) + "\n")
            sink.flush()


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit(2)
    if sys.argv[1:] == ["monitor"]:
        monitor()
    elif sys.argv[1:] == ["inspect"]:
        print(json.dumps(snapshot(read(HOME / "window.json")["first"])))
    else:
        raise SystemExit("choose monitor or inspect")
