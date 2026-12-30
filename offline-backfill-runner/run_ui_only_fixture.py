"""Loopback console for manual and browser UI checks. No worker, external engine or submission."""
import os
import secrets
import subprocess
import socket
import sys
import time
import urllib.request
from pathlib import Path

from ui_only_mysql import assert_closed, assert_quiet, ui_database


def check_ready(app, port, ui):
    for _ in range(160):
        if app.poll() is not None:
            raise RuntimeError("UI process failed to start")
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/ops", timeout=2) as res:
                if res.read().strip() == (ui / "index.html").read_bytes().strip():
                    return
        except OSError:
            pass
        time.sleep(.5)
    raise TimeoutError("UI did not serve the current build")


def serve(bundle, port, config):
    ui = bundle / "ui"
    with Path(config["BDP_BACKFILL_WORKER_CA_CERT_PATH"]).with_name("console.log").open("w") as log:
        app = subprocess.Popen(["java", "-XX:ActiveProcessorCount=2", "-Xmx800m",
            "-jar", str(bundle / "platform.jar"), "--server.address=127.0.0.1",
            "--bdp.ops.background-probe.enabled=false", "--bdp.cluster.seed.enabled=false",
            "--bdp.scheduler.enabled=false", "--bdp.scheduler.shell.enabled=false",
            "--spring.web.resources.static-locations=" + ui.as_uri() + "/",
            "--bdp.platform.public-url=http://127.0.0.1:" + str(port)], env=config,
            stdout=log, stderr=subprocess.STDOUT)
    try:
        check_ready(app, port, ui)
    except BaseException:
        if app.poll() is None:
            app.terminate()
        app.wait(20)
        raise
    return app


def main():
    marker = Path.cwd() / "target/qa"
    port = 56472
    assert_closed(port)
    info = Path(os.environ["UI_REVIEW_NOTE"])
    if info.exists():
        raise FileExistsError("Use a new private temporary note")
    stop, reload = marker / "stop", marker / "reload"
    if stop.exists() or reload.exists():
        raise RuntimeError("Conflicting QA signal")
    # The service requires a worker URL. Reserve a private non-listening loopback
    # socket so no worker can be contacted or accept dispatch in UI-only mode.
    with ui_database() as (conn, db), socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        config = {k: v for k, v in os.environ.items() if not k.startswith(
            ("BDP_", "SPRING_", "MYSQL", "PYTHON", "UI_", "QA_"))}
        account = "ui_" + secrets.token_hex(5)
        password = "Ui1!" + secrets.token_urlsafe(24)
        config.update(db, BDP_ADMIN_USERNAME=account,
                      BDP_BACKFILL_WORKER_SHARED_SECRET=secrets.token_urlsafe(32),
                      BDP_BACKFILL_WORKER_URL=f"https://127.0.0.1:{reserved.getsockname()[1]}", BDP_ADMIN_PASSWORD=password,
                      BDP_SERVER_PORT=str(port), BDP_SECURITY_ENABLED="true",
                      BDP_SECURITY_DEV_MODE="true", BDP_SECURITY_MASTER_KEY=secrets.token_hex(16),
                      BDP_PYTHON_EXE=sys.executable)
        seeded = False
        try:
            while True:
                bundle = (marker / (marker / "bundle").read_text().strip()).resolve(strict=True)
                if bundle.parent != marker or not bundle.name.startswith("bundle-"):
                    raise ValueError("Unrecognized test bundle")
                app = serve(bundle, port, config)
                try:
                    if not seeded:
                        with conn.cursor() as c:
                            c.execute("USE uimeta")
                            conn.begin()
                            for sql in Path(__file__).with_name("ui_only_fixture.sql").read_text(encoding="utf8").split(";"):
                                if sql.strip():
                                    c.execute(sql)
                            conn.commit()
                            c.execute("SELECT id FROM bdp_datasource WHERE id IN (5,85,92,521) ORDER BY id")
                            if c.fetchall() != ((5,), (85,), (92,), (521,)):
                                raise AssertionError("Missing fixture coordinates")
                        seeded = True
                        with info.open("x", encoding="utf8") as note:
                            note.write(f"http://127.0.0.1:{port}/features\n{account}\n{password}\n")
                        info.chmod(0o600)
                    assert_quiet(conn)
                    (marker / "port").write_text(str(port))
                    print(f"UI ready 127.0.0.1:{port} pid={app.pid}", flush=True)
                    while not stop.exists() and not reload.exists():
                        if app.poll() is not None:
                            raise RuntimeError("QA stopped unexpectedly")
                        time.sleep(.25)
                finally:
                    if app.poll() is None:
                        app.terminate()
                    app.wait(20)
                    assert_closed(port)
                if stop.exists():
                    stop.unlink()
                    break
                reload.unlink()
        finally:
            if seeded:
                info.unlink(missing_ok=True)
            (marker / "port").unlink(missing_ok=True)
    if info.exists():
        raise AssertionError("Review note still exists")
    print("UI port closed and temporary review note removed.", flush=True)


if __name__ == "__main__":
    main()
