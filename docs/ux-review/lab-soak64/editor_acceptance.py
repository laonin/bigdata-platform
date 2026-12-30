"""Run an isolated script editor acceptance on a named QA bundle only."""

import sys
import time
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import rehearsal


def verify(c, control, mart):
    def call(method, url, body=None):
        return c.api(method, "/offline-tasks" + url, body, timeout=70)

    assert call("GET", "") == []
    with mart.cursor() as cur:
        cur.execute("CREATE TABLE lab64.review_sales(id INT PRIMARY KEY, amount INT)")
        cur.execute("GRANT UPDATE, DELETE ON lab64.* TO 'metrics64'@'127.0.0.1'")

    def data():
        with mart.cursor() as cur:
            cur.execute("SELECT id,amount FROM lab64.review_sales ORDER BY id")
            return list(cur.fetchall())

    draft = {
        "type": "MYSQL_SQL",
        "owner": "QA",
        "folderId": 0,
        "datasourceId": 640064,
        "name": "合成訂單測試",
        "script": "SELECT id, amount FROM lab64.review_sales",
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
        "tags": "qa65",
        "edges": [],
        "confirmed": False,
    }
    task = call("POST", "", {"code": "qa65.synthetic", "revision": 0, "draft": draft})
    tid = task["id"]
    uri = f"/{tid}/editor-runs"

    def payload(sql, **changes):
        body = {
            "revision": task["revision"],
            "engine": "MYSQL_SQL",
            "datasourceId": 640064,
            "script": sql,
            "requestId": str(uuid.uuid4()),
            "confirmWrite": True,
        }
        body.update(changes)
        return body

    def counts():
        with control.cursor() as cur:
            cur.execute(
                "select (select count(*) from bdp_offline_task_instance), (select count(*) from bdp_offline_task_attempt), (select count(*) from bdp_offline_task_version)"
            )
            return cur.fetchone()

    sql = "INSERT INTO lab64.review_sales (id,amount) VALUES (1,25)"
    for body in [
        payload(sql, confirmWrite=False),
        payload(sql, revision=999),
        payload(sql, datasourceId=640065),
        payload("DELETE FROM lab64.review_sales"),
        payload("UPDATE lab64.review_sales SET amount=5"),
        payload("SELECT 1; SELECT 2"),
        payload("CREATE TABLE lab64.unwanted (id INT)"),
    ]:
        status, reply, _ = c.request(
            "POST",
            "/api/v1/offline-tasks" + uri,
            body,
            expected_status=(400, 403, 409, 422),
            timeout=20,
        )
        print("Rejected", status, reply.get("code"))
    assert counts() == (0, 0, 0) and not data()
    changes = [
        (sql, [(1, 25)]),
        ("UPDATE lab64.review_sales SET amount=35 WHERE id=1", [(1, 35)]),
        ("DELETE FROM lab64.review_sales WHERE id=1", []),
    ]
    for seq, (statement, expected) in enumerate(changes, 1):
        body = payload(statement)
        rid = call("POST", uri, body)
        assert call("POST", uri, body) == rid
        with control.cursor() as cur:
            for _ in range(50):
                cur.execute(
                    "SELECT state,attempt_no FROM bdp_offline_task_instance WHERE id=%s",
                    (rid,),
                )
                row = cur.fetchone()
                if row[0] not in ("QUEUED", "DISPATCHED", "RUNNING", "READY"):
                    break
                time.sleep(1)
        print(statement.split()[0], rid, row, counts(), data())
        assert (
            row == ("SUCCESS", 1) and counts() == (seq, seq, 0) and data() == expected
        )
    saved = call("GET", "")[0]
    assert (
        saved["draft"]["script"] == draft["script"]
        and saved["revision"] == task["revision"]
        and saved["state"] == "DRAFT"
    )
    print("Draft unchanged, no published versions")
    # Populate historical metadata only, never dispatch 501 extra writes.
    assert counts() == (3, 3, 0)
    with control.cursor() as cur:
        cur.execute("SELECT DATABASE()")
        assert cur.fetchone() == ("uimeta",)
        cur.executemany(
            """INSERT INTO bdp_offline_task_instance
            (task_id, version_no, trial, slot, biz_time, priority,
             state, attempt_no, ready_at, created_at, updated_at)
            SELECT task_id, version_no, trial, %s, biz_time, priority,
                   'SUCCESS', 0, ready_at, created_at, updated_at
            FROM bdp_offline_task_instance WHERE id=%s AND task_id=%s""",
            [(f"QA_HISTORY_{i}", rid, tid) for i in range(501)],
        )
    control.commit()
    recent = call("GET", "/instances")
    assert len(recent) == 500 and all(row["id"] > rid for row in recent)
    older = call("GET", f"/instances?before={rid + 1}")
    assert older[0]["id"] == rid and older[0]["taskId"] == tid
    assert counts() == (504, 3, 0) and not data()
    print("Found the original submission behind 501 synthetic history records")


if __name__ == "__main__":
    if not __debug__ or len(sys.argv) != 2:
        raise SystemExit("Pass an isolated QA bundle directory name")
    rehearsal.main(bundle_name=sys.argv[1], acceptance=verify)
