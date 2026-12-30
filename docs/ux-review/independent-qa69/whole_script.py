"""Verify two submissions of an identical saved script on a disposable QA bundle."""

import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "lab-soak64"))
import rehearsal


def verify(c, control, mart):
    def api(method, path, body=None):
        return c.api(method, "/offline-tasks" + path, body, timeout=65)

    assert api("GET", "") == []
    with control.cursor() as cur:
        cur.execute("SELECT DATABASE()")
        assert cur.fetchone() == ("uimeta",)
    with mart.cursor() as cur:
        cur.execute("CREATE TABLE lab64.review_69(amount INT NOT NULL)")
    sql = "INSERT INTO lab64.review_69(amount) VALUES (69)"
    draft = {
        "type": "MYSQL_SQL",
        "owner": "QA",
        "folderId": 0,
        "datasourceId": 640064,
        "name": "Synthetic repeated submit",
        "script": sql,
        "cron": "0 0 0 * * *",
        "zone": "UTC",
        "priority": 0,
        "timeoutSeconds": 40,
        "maxRetries": 0,
        "retrySeconds": 30,
        "exponential": False,
        "maxParallel": 1,
        "idempotent": False,
        "params": {},
        "description": "Synthetic only",
        "tags": "qa69",
        "edges": [],
        "confirmed": False,
    }
    task = api("POST", "", {"code": "qa69.synthetic", "revision": 0, "draft": draft})
    tid, revision = task["id"], task["revision"]
    path = f"/{tid}/testrun?revision={revision}"
    if len(sys.argv) == 3:
        path += "&requestId=" + str(uuid.uuid4())
    # First response is visible only to the observer. Re-open the same saved script.
    first = api("POST", path)
    second = api("POST", path)
    print("Full script IDs", first, second, flush=True)
    for _ in range(65):
        rows = api("GET", "/instances")
        if rows and all(row["state"] in ["SUCCESS", "FAILED"] for row in rows):
            break
        time.sleep(1)
    with mart.cursor() as cur:
        cur.execute("SELECT COUNT(*), SUM(amount) FROM lab64.review_69")
        n, amount = cur.fetchone()
    with control.cursor() as cur:
        cur.execute("SELECT COUNT(*) FROM bdp_offline_task_attempt")
        attempts = cur.fetchone()[0]
        cur.execute("SELECT COUNT(*) FROM bdp_offline_task_version")
        versions = cur.fetchone()[0]
    print(
        "States",
        [(row["id"], row["state"]) for row in rows],
        "attempts",
        attempts,
        "versions",
        versions,
        "rows",
        n,
        "sum",
        amount,
        flush=True,
    )
    assert versions == 0 and api("GET", "")[0]["revision"] == revision
    assert rows and all(row["state"] == "SUCCESS" for row in rows)
    assert len(rows) == attempts == n == len({first, second}) and amount == n * 69
    if len(sys.argv) == 3:
        assert first == second and n == 1, "same logical request wrote twice"


if __name__ == "__main__":
    if (
        not __debug__
        or len(sys.argv) not in (2, 3)
        or sys.argv[2:] not in ([], ["--same-id"])
    ):
        raise SystemExit("Supply an isolated QA bundle name, optionally --same-id")
    rehearsal.main(bundle_name=sys.argv[1], acceptance=verify)
