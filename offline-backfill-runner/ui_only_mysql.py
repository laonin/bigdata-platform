"""Disposable loopback metadata store for UI-only QA. No Worker or dispatch path.

Use ui_database() around the lifetime of an isolated platform process. Close that
process before leaving the context. This helper accepts no existing database URL.
"""
import os
import secrets
import socket
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path

from test_worker_server import generate_ephemeral_pki, reserve_unused_tcp_port


def assert_quiet(connection):
    """Check business rows and platform submissions independently of UI metadata."""
    tables = ("warehouse.events", "uimeta.bdp_compute_job",
              "uimeta.bdp_job_submission_attempt", "uimeta.bdp_offline_task_instance",
              "uimeta.bdp_feature_meta")
    with connection.cursor() as cursor:
        for table in tables:
            cursor.execute("SELECT COUNT(*) FROM " + table)
            count = cursor.fetchone()[0]
            print(table, count, flush=True)
            if count != 0:
                raise AssertionError(f"UI-only fixture unexpectedly wrote {table}")


def assert_closed(port):
    with socket.socket() as sock:
        sock.settimeout(1)
        if sock.connect_ex(("127.0.0.1", port)) == 0:
            raise AssertionError(f"QA listener {port} is still open")


@contextmanager
def ui_database():
    import pymysql

    binary = Path(os.environ["BDP_TEST_MYSQLD"]).resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="bdp-ui-mysql-") as temporary:
        root = Path(temporary)
        pki = generate_ephemeral_pki(root)
        port = reserve_unused_tcp_port()
        args = [str(binary), "--no-defaults", "--basedir=" + str(binary.parent.parent),
                "--datadir=" + str(root / "data"), "--innodb-buffer-pool-size=64M",
                "--log-error=" + str(root / "mysql.log")]
        subprocess.run([*args, "--initialize-insecure"], check=True, timeout=120,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        admin, app, trust = (secrets.token_hex(20) for _ in range(3))
        trust_file = root / "trust.p12"
        subprocess.run(["keytool", "-importcert", "-noprompt", "-alias", "qa",
                        "-keystore", str(trust_file), "-storetype", "PKCS12",
                        "-storepass:env", "UI_STORE_PASSWORD", "-file", str(pki["ca_cert"])],
                       env=dict(os.environ, UI_STORE_PASSWORD=trust),
                       check=True, capture_output=True, timeout=30)
        init = root / "init.sql"
        init.write_text(
            f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{admin}';\n"
            "CREATE DATABASE warehouse;\n"
            "CREATE TABLE warehouse.events (id INT PRIMARY KEY);\n"
            "CREATE DATABASE uimeta CHARACTER SET utf8mb4;\n"
            f"CREATE USER 'ui_fixture'@'127.0.0.1' IDENTIFIED BY '{app}' REQUIRE SSL;\n"
            "GRANT ALL ON uimeta.* TO 'ui_fixture'@'127.0.0.1';\n",
            encoding="utf8")
        init.chmod(0o600)
        pid = root / "mysql.pid"
        server = subprocess.Popen([
            *args, *(["--no-monitor"] if os.name == "nt" else []),
            "--bind-address=127.0.0.1", f"--port={port}", "--mysqlx=OFF", "--skip-log-bin",
            "--pid-file=" + str(pid), "--init-file=" + str(init),
            "--socket=" + str(root / "local.sock"), "--require-secure-transport=ON",
            "--ssl-ca=" + str(pki["ca_cert"]), "--ssl-cert=" + str(pki["server_cert"]),
            "--ssl-key=" + str(pki["server_key"])], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        connection = None
        try:
            for _ in range(300):
                if server.poll() is not None:
                    raise RuntimeError("Disposable UI database failed to start")
                if pid.is_file() and pid.read_text().strip() == str(server.pid):
                    try:
                        connection = pymysql.connect(host="127.0.0.1", port=port, user="root",
                            password=admin, ssl_ca=str(pki["ca_cert"]), ssl_verify_cert=True,
                            ssl_verify_identity=True, connect_timeout=2, autocommit=True)
                        break
                    except pymysql.err.OperationalError:
                        pass
                time.sleep(.1)
            if connection is None:
                raise RuntimeError("UI fixture TLS connection unavailable")
            init.unlink()
            # No warehouse privileges. Keep the short-lived connection settings in memory.
            url = (f"jdbc:mysql://127.0.0.1:{port}/uimeta?sslMode=VERIFY_IDENTITY"
                   f"&trustCertificateKeyStoreUrl={trust_file.as_uri()}"
                   f"&trustCertificateKeyStorePassword={trust}&trustCertificateKeyStoreType=PKCS12"
                   "&serverTimezone=UTC&characterEncoding=UTF-8")
            print(f"UI database 127.0.0.1:{port} pid={server.pid}", flush=True)
            try:
                yield connection, {"SPRING_DATASOURCE_URL": url,
                                   "BDP_BACKFILL_WORKER_CA_CERT_PATH": str(pki["ca_cert"]),
                                   "BDP_BACKFILL_WORKER_CLIENT_CERT_PATH": str(pki["client_cert"]),
                                   "BDP_BACKFILL_WORKER_CLIENT_KEY_PATH": str(pki["client_key"]), "BDP_MYSQL_USER": "ui_fixture",
                                   "BDP_MYSQL_PASSWORD": app, "BDP_MYSQL_DB": "uimeta",
                                   "BDP_MYSQL_HOST": "127.0.0.1", "BDP_MYSQL_PORT": str(port)}
            finally:
                assert_quiet(connection)
        finally:
            try:
                if connection is not None:
                    try:
                        with connection.cursor() as cursor:
                            cursor.execute("SHUTDOWN")
                    finally:
                        connection.close()
            finally:
                try:
                    server.wait(20)
                except subprocess.TimeoutExpired:
                    server.terminate()
                    server.wait(15)
                    raise
    assert_closed(port)
    if server.returncode or root.exists():
        raise AssertionError("UI database or temporary TLS files not cleaned up")
    print("UI database exited cleanly. Port closed and temporary TLS directory removed.", flush=True)
