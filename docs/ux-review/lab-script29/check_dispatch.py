"""Local mTLS Worker smoke test using real OCI processes and throwaway metadata."""
import http.client
import json
import os
import secrets
import ssl
import subprocess
import sys
import tempfile
import threading
import time
from contextlib import ExitStack, contextmanager
from pathlib import Path

from verify_worker import ENGINE, PROBE, worker_server
from offline_dispatch import OfflineDispatcher
from offline_process import build_registry
from test_worker_server import generate_ephemeral_pki


@contextmanager
def worker_client(capacity=1):
    if os.getuid()==0 or not ENGINE or not os.getenv("BDP_OFFLINE_SCRIPT_IMAGE"):
        raise RuntimeError("Run as an unprivileged test user with a pinned image")
    os.environ["BDP_OFFLINE_PODMAN"] = ENGINE
    os.environ["BDP_SCHEDULER_SHELL_ENABLED"] = "true"  # this synthetic worker only
    with ExitStack() as cleanup:
        root = Path(cleanup.enter_context(tempfile.TemporaryDirectory(prefix="bdp-mtls-")))
        certs = generate_ephemeral_pki(root)
        tls, mutual = worker_server.create_server_ssl_context(
            str(certs["server_cert"]), str(certs["server_key"]), str(certs["ca_cert"]))
        assert mutual
        secret = secrets.token_hex()
        config = worker_server.WorkerConfig(secret, Path(worker_server.__file__), mtls_enabled=mutual)
        registry = build_registry(sys.executable, worker_server.WindowsJob, worker_server.terminate_process_tree)
        dispatcher = OfflineDispatcher(root, "qa-29", capacity, registry, secret)
        cleanup.callback(dispatcher.close)
        server = worker_server.BackfillWorkerHTTPServer(("127.0.0.1", 0), config, tls)
        cleanup.callback(server.server_close)
        server.enable_offline(dispatcher)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        client = ssl.create_default_context(cafile=str(certs["ca_cert"]))
        client.load_cert_chain(str(certs["client_cert"]), str(certs["client_key"]))

        def post(**payload):
            content = json.dumps(payload).encode()
            ts = str(int(time.time()))
            nonce = secrets.token_hex(16)
            signature = worker_server.compute_worker_hmac(secret, ts, nonce, content)
            conn = http.client.HTTPSConnection("127.0.0.1", server.server_port, context=client, timeout=10)
            try:
                conn.request("POST", "/api/v1/worker/offline", content, headers={
                    "X-BDP-Worker-Timestamp": ts, "X-BDP-Worker-Nonce": nonce,
                    "X-BDP-Worker-Signature": signature,
                })
                response = conn.getresponse()
                data = json.loads(response.read())
                if response.status != 200:
                    raise RuntimeError((response.status, data.get("errorCode")))
                return data
            finally:
                conn.close()

        yield post


def main():
    with worker_client() as post:
        assert post(action="heartbeat")["workerId"] == "qa-29"
        print("Heartbeat over mTLS OK", flush=True)
        for key, kind, script, limit, expect in (
            ("python","PYTHON",PROBE,25,"SUCCESS"),
            ("shell","SHELL","echo QA_$((21*2))",25,"SUCCESS"),
            ("fail","PYTHON","raise SystemExit(4)",25,"FAILED"),
            ("deadline","SHELL","sleep 15",3,"TIMEOUT"),
            ("stop","PYTHON","import time; print('READY'); time.sleep(30)",25,"KILLED"),
        ):
            request = dict(action="submit", dispatchId=key, type=kind, script=script,
                           timeoutSeconds=limit, shellAuthorized=kind=="SHELL")
            started = time.monotonic()
            post(**request)
            stopped = False
            while True:
                row = post(action="status",dispatchId=key)
                logs = [line["message"] for line in row.get("logs",[])]
                if row["status"] not in ("RUNNING","CANCEL_REQUESTED"):
                    break
                if time.monotonic() - started >= limit + 25:
                    raise TimeoutError(key)
                if key == "stop" and not stopped and "READY" in logs:
                    post(action="cancel",dispatchId=key)
                    stopped = True
                time.sleep(.2)
            print(key, row["status"], round(time.monotonic()-started, 2), flush=True)
            assert row["status"] == expect
            if key=="python":
                stats=json.loads(next(s[3:] for s in logs if s.startswith("QA_")))
                assert stats["net"]==["lo"] and stats["uid"]==stats["gid"]==65532
                assert stats["root_ro"] and stats["cwd"]=="/work"
                assert stats["memory.max"]=="536870912" and stats["memory.swap.max"]=="0"
                assert stats["pids.max"]=="32" and stats["cpu.max"].split()[0]==stats["cpu.max"].split()[1]
                print(stats,flush=True)
            if key=="shell":
                assert "QA_42" in logs
            assert post(**request)["status"] == expect
        assert stopped
        remaining = subprocess.check_output([ENGINE, "ps", "-aq", "--filter", "name=bdp-offline-"],text=True)
        assert not remaining.strip(), "Requires a dedicated QA Podman user with no other dispatches"
        print("OK 5 cases, repeated IDs retained their terminal states, zero remaining containers")

if __name__ == "__main__":
    main()
