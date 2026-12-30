"""Real API and scheduling rehearsal, using two new disposable MySQL servers."""

import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.request import HTTPCookieProcessor, ProxyHandler, build_opener

sys.path.insert(0, str(Path(__file__).resolve().parent))
import worker as w

sys.path.insert(0, str(w.REPO / "scripts"))
import bdp_http_client as cli
from run_ui_only_fixture import check_ready

API = "/offline-tasks"


def exercise(c, control, mart):
    def call(verb, url, payload=None):
        return c.api(verb, API + url, payload, timeout=25)

    assert call("GET", "") == []
    src = call("GET", "/sources")
    assert any(r["id"] == w.SOURCE and r["availability"] == "MAPPED" for r in src), src
    print("Source mapped", w.SOURCE)
    now = time.time()
    assert now % 300 < 267, "Cannot start rehearsal across boundaries"
    fire = int(now) + 20
    slot = datetime.fromtimestamp(fire, timezone.utc)  # noqa: UP017 - Python 3.10 on the Worker
    cron = f"{slot.second} {slot.minute} {slot.hour} * * *"
    tasks = []
    for m in w.SQL:
        d = {
            "type": "MYSQL_SQL",
            "owner": "QA",
            "folderId": 0,
            "datasourceId": w.SOURCE,
            "name": m["title"],
            "script": m["sql"],
            "cron": cron,
            "zone": "UTC",
            "priority": 0,
            "timeoutSeconds": 40,
            "maxRetries": 0,
            "retrySeconds": 30,
            "exponential": False,
            "maxParallel": 1,
            "idempotent": False,
            "params": {},
            "edges": [],
            "confirmed": False,
            "description": "Synthetic check",
            "tags": "qa64",
        }
        preview = call("POST", "/preview", {"bizTime": int(now * 1000), "draft": d})
        assert preview["script"] == m["sql"]
        graph = call("POST", "/lineage", {"id": 0, "draft": d})
        print(
            "Lineage",
            m["table"],
            graph["confidence"],
            len(graph["inputs"]),
            len(graph["outputs"]),
            graph["warnings"],
            graph["multiple"],
            graph["unresolved"],
        )
        assert (
            graph["confidence"] == "AST"
            and len(graph["outputs"]) == 1
            and not graph["warnings"]
            and not graph["multiple"]
        )
        task = call(
            "POST", "", {"code": "qa64." + m["table"], "revision": 0, "draft": d}
        )
        tid = task["id"]
        pub = call("POST", f"/{tid}/publish?revision=" + str(task["revision"]))
        assert pub["state"] == "ACTIVE" and pub["nextFire"] == fire * 1000
        tasks.append(pub)
    with control.cursor() as cur:
        for _ in range(95):
            cur.execute(
                "SELECT task_id,slot,biz_time,state,attempt_no FROM bdp_offline_task_instance ORDER BY task_id"
            )
            rows = cur.fetchall()
            if len(rows) == 3 and all(r[3] == "SUCCESS" for r in rows):
                break
            time.sleep(1)
        print("Real cron records", rows)
        if not all(r[3] == "SUCCESS" for r in rows):
            cur.execute(
                "SELECT task_id,state,left(reason,120) FROM bdp_offline_task_instance"
            )
            print(cur.fetchall())
        assert len(rows) == 3 and all(
            r[1:] == ("CRON", fire * 1000, "SUCCESS", 1) for r in rows
        )
        cur.execute(
            "SELECT count(*),count(distinct dispatch_id) FROM bdp_offline_task_attempt"
        )
        assert cur.fetchone() == (3, 3)
    for t in tasks:
        call("POST", "/" + str(t["id"]) + "/pause?revision=" + str(t["revision"]))
    assert all(
        t["state"] == "PAUSED" and t["nextFire"] is None for t in call("GET", "")
    )
    values = w.outputs(mart)
    print("Outputs", values)
    assert all(v["count"] == 1 and not v["invalid"] for v in values.values())
    print("Rehearsal OK, three published versions paused")


def main(*, bundle_name=None, acceptance=None):
    assert __debug__
    root = w.REPO / "target/qa"
    name = bundle_name or (root / "bundle").read_text().strip()
    assert re.fullmatch("bundle-[a-f0-9]+", name)
    bundle = (root / name).resolve(strict=True)
    assert bundle.parent == root
    print("Rehearsing", bundle.name)
    with tempfile.TemporaryDirectory(prefix="preflight64-") as base:
        home = Path(base)
        dummy = {"UUID": "00000000-0000-0000-0000-000000000001", "USER": "rehearsal"}
        with w.database(home, dummy) as (control, _source, ref, port, _pid):
            meta = {
                "UUID": ref["physicalClusterId"],
                "USER": "ui64",
                "DATABASE": "uimeta",
            }
            password = secrets.token_hex(24)
            with control.cursor() as cur:
                cur.execute("CREATE DATABASE uimeta CHARACTER SET utf8mb4")
                cur.execute(
                    "CREATE USER 'ui64'@'127.0.0.1' IDENTIFIED BY %s", (password,)
                )
                cur.execute("GRANT ALL PRIVILEGES ON uimeta.* TO 'ui64'@'127.0.0.1'")
                cur.execute("USE uimeta")
            store = home / "trust.p12"
            trust = secrets.token_hex(20)
            subprocess.run(
                [
                    "keytool",
                    "-importcert",
                    "-noprompt",
                    "-alias",
                    "qa",
                    "-keystore",
                    str(store),
                    "-storetype",
                    "PKCS12",
                    "-storepass:env",
                    "TEST_PASS",
                    "-file",
                    str(home / "dbtls/ca.crt"),
                ],
                env=dict(os.environ, TEST_PASS=trust),
                check=True,
                capture_output=True,
                timeout=30,
            )

            def test(properties, mart):
                user = "qa64" + secrets.token_hex(4)
                pwd = secrets.token_urlsafe(22)
                p = w.reserve_unused_tcp_port()
                url = f"jdbc:mysql://127.0.0.1:{port}/uimeta?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl={store.as_uri()}&trustCertificateKeyStorePassword={trust}&trustCertificateKeyStoreType=PKCS12&serverTimezone=UTC&characterEncoding=UTF-8"
                env = {
                    k: v
                    for k, v in os.environ.items()
                    if not k.startswith(
                        (
                            "BDP_",
                            "SPRING_",
                            "MYSQL",
                            "PYTHON",
                            "JAVA_TOOL_OPTIONS",
                            "JDK_JAVA_OPTIONS",
                            "_JAVA_OPTIONS",
                        )
                    )
                }
                env.update(
                    BDP_ADMIN_USERNAME=user,
                    BDP_ADMIN_PASSWORD=pwd,
                    BDP_MYSQL_USER="ui64",
                    BDP_MYSQL_PASSWORD=password,
                    BDP_MYSQL_HOST="127.0.0.1",
                    BDP_MYSQL_PORT=str(port),
                    BDP_MYSQL_DB="uimeta",
                    SPRING_DATASOURCE_URL=url,
                    BDP_SECURITY_ENABLED="true",
                    BDP_SECURITY_DEV_MODE="true",
                    BDP_SECURITY_MASTER_KEY=secrets.token_hex(16),
                    BDP_SERVER_PORT=str(p),
                    BDP_PYTHON_EXE=sys.executable,
                )
                if acceptance:
                    env.update(
                        BDP_AI_PROVIDER="ollama",
                        BDP_AI_OLLAMA_BASE_URL="http://127.0.0.1:11434",
                        BDP_AI_OLLAMA_ALLOWED_HOSTS="127.0.0.1",
                        BDP_AI_OLLAMA_MODEL="qwen3.5:9b",
                    )
                ui = bundle / "ui"
                output = home / "platform.log"
                with output.open("wb") as log:
                    app = subprocess.Popen(
                        [
                            "java",
                            "-XX:ActiveProcessorCount=2",
                            "-Xmx750m",
                            "-jar",
                            str(bundle / "platform.jar"),
                            "--server.address=127.0.0.1",
                            "--bdp.cluster.seed.enabled=false",
                            "--bdp.ops.background-probe.enabled=false",
                            "--bdp.scheduler.shell.enabled=false",
                            "--spring.config.additional-location="
                            + properties.as_uri(),
                            "--spring.web.resources.static-locations="
                            + ui.as_uri()
                            + "/",
                            "--bdp.platform.public-url=http://127.0.0.1:" + str(p),
                        ],
                        env=env,
                        stdout=log,
                        stderr=subprocess.STDOUT,
                    )
                    try:
                        try:
                            check_ready(app, p, ui)
                        except Exception:
                            for line in output.read_text(errors="replace").splitlines():
                                if "Caused by:" in line or "Failed to bind" in line:
                                    print(line.split(": ")[:2][0][:160])
                            raise
                        c = cli.BdpApiClient("http://127.0.0.1:" + str(p), "default")
                        c.opener = build_opener(
                            ProxyHandler({}),
                            cli.NoRedirect(),
                            HTTPCookieProcessor(c.jar),
                        )
                        c.login(user, pwd)
                        try:
                            if acceptance:
                                acceptance(c, control, mart)
                            else:
                                exercise(c, control, mart)
                        finally:
                            c.logout()
                    finally:
                        w.stop_child(app)

            w.run(home, False, rehearsal=test, meta=meta)
    print("Removed both isolated instances", not home.exists())


if __name__ == "__main__":
    main()
