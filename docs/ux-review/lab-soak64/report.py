"""Independent, read-only slot reconciliation for the single R64 trial."""

import collections
import json
import math
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from observe import HOME, connection, read

FIRST = 1798635600
END = FIRST + 4 * 3600
TASKS = {4: "peak", 5: "flow", 6: "quality"}
SLOTS = set(range(FIRST, END, 300))


def reconcile(rows, output, due):
    times = [r[0] for r in rows]
    started = []
    finished = []
    faults = []
    for slot, status, version, num, attempt, worker, start, finish, dispatch in rows:
        if (
            slot % 1000
            or slot // 1000 not in SLOTS
            or version != 1
            or num != 1
            or attempt != 1
            or worker != "qa64-metrics"
            or not dispatch
            or status != "SUCCESS"
            or start is None
            or finish is None
            or not slot <= start <= finish < slot + 60000
        ):
            faults.append(slot)
        else:
            started.append(start - slot)
            finished.append(finish - slot)
    seen = {v // 1000 for v in times}
    actual = {tick * 300 for tick in output["ticks"]}
    return {
        "slots": len(seen),
        "success": sum(r[1] == "SUCCESS" for r in rows),
        "attempts": sum(bool(r[-1]) for r in rows),
        "outputs": len(actual),
        "missing": sorted(due - seen),
        "missingOutputs": sorted(due - actual),
        "unexpectedOutputs": sorted(actual - SLOTS),
        "duplicates": len(times) - len(set(times)),
        "invalidOutputs": output["invalid"],
        "badOrSlow": sorted(set(faults)),
        "maxStartMs": max(started, default=None),
        "maxFinishMs": max(finished, default=None),
        "p95FinishMs": sorted(finished)[math.ceil(len(finished) * 0.95) - 1]
        if finished
        else None,
    }


def validate_samples(samples, now):
    seqs = [s["seq"] for s in samples]
    expected = set(range(min(241, max(0, (now - FIRST - 15) // 60 + 1))))
    errors = collections.Counter()
    if seqs != list(range(len(seqs))) or len(seqs) > 241:
        errors["sample order"] += 1
    if expected - set(seqs):
        errors["missing sample"] += len(expected - set(seqs))
    for s in samples:
        errors.update(s["issues"])
        if (s.get("release"), s.get("pid")) != ("r64-177674c68d", 36448):
            errors["release"] += 1
        if not 0 <= s["epoch"] - (FIRST + 60 * s["seq"]) <= 15:
            errors["sample time"] += 1
        if s.get("health") != "UP" or s.get("draftsUnchanged") is not True:
            errors["health or drafts"] += 1
        if {
            t["id"]: t["table"]
            for t in s.get("tasks", [])
            if t["state"] == "ACTIVE" and t["version"] == 1
        } != TASKS:
            errors["task identity"] += 1
    return dict(errors)


def report():
    if read(HOME / "window.json") != {"first": FIRST}:
        raise ValueError("Unexpected observation interval")
    now = int(time.time())
    due = {v for v in SLOTS if v + 60 <= now}
    output = read(HOME / "results.json")
    samples = [
        json.loads(line)
        for line in (HOME / "samples.jsonl").read_text().splitlines()
        if line
    ]
    results = {
        "samples": len(samples),
        "sampleIssues": validate_samples(samples, now),
        "duePerTask": len(due),
    }
    metrics = read(Path(__file__).with_name("metrics.json"))
    by_table = {m["table"]: m["sql"] for m in metrics}
    dispatches = []
    with connection() as conn, conn.cursor() as cur:
        cur.execute("START TRANSACTION READ ONLY")
        cur.execute(
            "select id,revision,state,sha2(cast(draft as char),256) from bdp_offline_task where id in (1,2,3) order by id"
        )
        results["draftsUnchanged"] = [list(r) for r in cur.fetchall()] == read(
            HOME / "baseline.json"
        )
        cur.execute("""select t.id,t.code,t.published_no,v.snapshot from bdp_offline_task t
                    join bdp_offline_task_version v on v.task_id=t.id and v.version_no=1
                    where t.environment_id=1 and t.id in (4,5,6) order by t.id""")
        found = {}
        for tid, code, version, raw in cur.fetchall():
            draft = json.loads(raw)
            table = TASKS[tid]
            if (
                code == "qa64." + table
                and version == 1
                and draft["script"].strip() == by_table[table]
                and draft["datasourceId"] == 640064
                and draft["zone"] == "UTC"
                and draft["cron"] == "0 */5 13-16 30 12 *"
                and draft["maxRetries"] == 0
                and draft["maxParallel"] == 1
                and not draft["edges"]
            ):
                found[tid] = table
        results["versionsMatch"] = found == TASKS
        for tid, table in TASKS.items():
            cur.execute(
                """select i.biz_time,i.state,i.version_no,i.attempt_no,
                a.attempt_no,a.worker_id,a.started_at,a.finished_at,a.dispatch_id
                from bdp_offline_task_instance i left join bdp_offline_task_attempt a on a.instance_id=i.id
                where i.task_id=%s and i.slot='CRON' and i.biz_time >= %s and i.biz_time < %s
                order by i.biz_time,a.attempt_no""",
                (tid, FIRST * 1000, END * 1000),
            )
            rows = cur.fetchall()
            dispatches.extend(r[-1] for r in rows if r[-1])
            results[table] = reconcile(rows, output["results"][table], due)
        cur.execute(
            "select count(*) from bdp_offline_task_instance where task_id in (4,5,6) and (trial=1 or slot<>'CRON' or biz_time<%s or biz_time>=%s)",
            (FIRST * 1000, END * 1000),
        )
        results["outsidePlan"] = cur.fetchone()[0]
        conn.rollback()
    results["uniqueDispatches"] = len(set(dispatches))
    clean = (
        results["draftsUnchanged"]
        and results["versionsMatch"]
        and not results["outsidePlan"]
        and not results["sampleIssues"]
        and len(set(dispatches)) == len(dispatches)
        and all(
            not any(
                results[t][key]
                for key in (
                    "missing",
                    "missingOutputs",
                    "unexpectedOutputs",
                    "duplicates",
                    "invalidOutputs",
                    "badOrSlow",
                )
            )
            for t in TASKS.values()
        )
    )
    if now < END + 15:
        results["verdict"] = "IN_PROGRESS"
    else:
        results["verdict"] = (
            "PASS"
            if (
                clean
                and len(samples) == 241
                and results["uniqueDispatches"] == 144
                and all(
                    results[t]["success"] == results[t]["outputs"] == 48
                    for t in TASKS.values()
                )
            )
            else "REVIEW"
        )
    return results


if __name__ == "__main__":
    print(json.dumps(report(), ensure_ascii=False, indent=2))
