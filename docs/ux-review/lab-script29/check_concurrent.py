"""Exercise two real slots on an otherwise idle, dedicated rootless Podman test account."""
from concurrent.futures import ThreadPoolExecutor
import os
import subprocess
import time

from check_dispatch import ENGINE, worker_client


def ensure_idle():
    names = subprocess.check_output(
        [ENGINE, "ps", "-aq", "--filter", "name=bdp-offline-"], text=True)
    assert not names.strip(), "dedicated empty QA account required"


def status_until(post, key, until, timeout=65):
    start = time.monotonic()
    while time.monotonic() - start < timeout:
        row = post(action="status", dispatchId=key)
        if until(row):
            return row
        if row["status"] not in ("RUNNING", "CANCEL_REQUESTED"):
            raise AssertionError((key, row["status"], row.get("errorCode")))
        time.sleep(.25)
    raise TimeoutError(key)


def dispatch(key, script, timeout=40):
    return dict(action="submit", dispatchId=key, type="PYTHON", script=script,
                timeoutSeconds=timeout)


def run():
    assert os.getuid() != 0 and ENGINE and __debug__
    assert subprocess.check_output(
        [ENGINE, "info", "--format", "{{.Host.Security.Rootless}}"], text=True).strip() == "true"
    ensure_idle()
    with worker_client(capacity=2) as post, ThreadPoolExecutor(max_workers=2) as pool:
        assert post(action="heartbeat")["capacity"] == 2
        slow = dispatch("pause-36", "import time; print('PAUSED'); time.sleep(30)")
        peer = dispatch("peer-36", "import time; print('PEER'); time.sleep(5); print('DONE')")
        retry = dispatch("retry-36", "print('RETRY')")
        for reply in pool.map(lambda task: post(**task), [slow, peer]):
            assert reply["status"] == "RUNNING"
        try:
            post(**retry)
        except RuntimeError as exc:
            assert exc.args == ((429, "WORKER_BUSY"),), exc.args
        else:
            raise AssertionError("accepted third job while full")
        assert post(**slow)["status"] == "RUNNING"
        print("Saturated: HTTP 429 WORKER_BUSY, active ID still RUNNING", flush=True)
        status_until(post, "pause-36", lambda r: any(x["message"] == "PAUSED" for x in r["logs"]))
        before = time.monotonic()
        assert post(action="cancel", dispatchId="pause-36")["status"] == "CANCEL_REQUESTED"
        status_until(post, "pause-36", lambda r: r["status"] == "KILLED")
        print("Cancelled after READY in", round(time.monotonic() - before, 2), "s", flush=True)
        assert post(**retry)["status"] == "RUNNING"
        for req, expected in [(peer, ["PEER", "DONE"]), (retry, ["RETRY"])]:
            row = status_until(post, req["dispatchId"], lambda r: r["status"] == "SUCCESS")
            assert [x["message"] for x in row["logs"]] == expected
            assert post(**req)["status"] == "SUCCESS"
        assert post(**slow)["status"] == "KILLED"
        ensure_idle()
        print("Peer and retry passed. No duplicate logs or leftover containers", flush=True)
        for i in range(3):
            batch = [
                (dispatch("good-36-" + str(i), "print(36)"), "SUCCESS"),
                (dispatch("fail-36-" + str(i), "raise SystemExit(4)"), "FAILED"),
            ]
            def submit_and_check(pair):
                task, want = pair
                started = time.monotonic()
                post(**task)
                status_until(post, task["dispatchId"], lambda r: r["status"] == want)
                assert post(**task)["status"] == want
                return want, round(time.monotonic() - started, 2)
            print("Concurrent pair", i + 1, list(pool.map(submit_and_check, batch)), flush=True)
            ensure_idle()
    ensure_idle()
    print("9 unique scripts, zero LOST, zero remaining containers", flush=True)


if __name__ == "__main__":
    run()
