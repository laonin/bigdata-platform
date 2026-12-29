"""選配隔離 MySQL 整合驗證。只接受 mysqld 可執行檔，不接受任何既有資料庫 URL。"""

import json
import os
import secrets
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

import worker_server
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskExecutionException
from offline_process import build_registry
from test_worker_server import generate_ephemeral_pki, reserve_unused_tcp_port

MYSQLD = os.environ.get("BDP_TEST_MYSQLD")


@unittest.skipUnless(MYSQLD, "Set BDP_TEST_MYSQLD for a disposable MySQL server")
class DedicatedMySQLTest(unittest.TestCase):
    def test_probe_execute_and_reject_drift(self) -> None:
        from unittest.mock import patch

        import pymysql

        with tempfile.TemporaryDirectory(prefix="worker-mysql-") as tmp:
            root = Path(tmp)
            ca = generate_ephemeral_pki(root)
            data = root / "data"
            binary = Path(MYSQLD).resolve(strict=True)
            base = [str(binary), "--no-defaults", "--basedir=" + str(binary.parent.parent),
                    "--datadir=" + str(data), "--innodb-buffer-pool-size=64M",
                    "--log-error=" + str(root / "mysql.log")]
            subprocess.run([*base, "--initialize-insecure"], check=True, timeout=120,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            port = reserve_unused_tcp_port()
            admin, task = secrets.token_hex(16), secrets.token_hex(16)
            init = root / "init.sql"
            # 合成識別只取固定長度的十六進位亂數。設定必須在接受連線前完成。
            init.write_text(
                "ALTER USER 'root'@'localhost' IDENTIFIED BY '" + admin + "';\n"
                "CREATE DATABASE warehouse;\n"
                "CREATE TABLE warehouse.events (id INT PRIMARY KEY);\n"
                "CREATE USER 'synthetic'@'127.0.0.1' IDENTIFIED BY '" + task + "';\n"
                "GRANT SELECT, INSERT ON warehouse.* TO 'synthetic'@'127.0.0.1';\n",
                encoding="utf-8")
            if os.name != "nt":
                init.chmod(0o600)
            pid = root / "self.pid"
            server = subprocess.Popen([
                *base, *(["--no-monitor"] if os.name == "nt" else []),
                "--bind-address=127.0.0.1", "--port=" + str(port),
                "--mysqlx=OFF", "--skip-log-bin", "--pid-file=" + str(pid),
                "--init-file=" + str(init), "--socket=" + str(root / "local.sock"),
                "--ssl-ca=" + str(ca["ca_cert"]), "--ssl-cert=" + str(ca["server_cert"]),
                "--ssl-key=" + str(ca["server_key"]), "--require-secure-transport=ON"],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            connection = None
            try:
                for _ in range(300):
                    if server.poll() is not None:
                        self.fail("Disposable MySQL failed to start")
                    if pid.is_file() and pid.read_text().strip() == str(server.pid):
                        try:
                            connection = pymysql.connect(
                                host="127.0.0.1", port=port, user="root", password=admin,
                                ssl_ca=str(ca["ca_cert"]), ssl_verify_cert=True, ssl_verify_identity=True,
                                connect_timeout=1, autocommit=True)
                            break
                        except pymysql.err.OperationalError:
                            time.sleep(0.1)
                    time.sleep(0.1)
                self.assertIsNotNone(connection)
                with connection.cursor() as cur:
                    cur.execute("SELECT @@server_uuid")
                    physical = cur.fetchone()[0]
                reference = {"physicalClusterId": physical, "datasourceId": 22, "environmentId": 1,
                             "database": "warehouse"}
                file = root / "source.json"
                file.write_text(json.dumps([dict(
                    reference, type="MYSQL_SQL", user="synthetic", password=task, port=port,
                    host="127.0.0.1", caFile=str(ca["ca_cert"]))]), encoding="utf-8")
                file.chmod(0o600)
                with patch.dict(os.environ, BDP_OFFLINE_SOURCES_FILE=str(file),
                                BDP_OFFLINE_METADATA_UUID="00000000-0000-0000-0000-000000000007",
                                BDP_OFFLINE_METADATA_USER="syntheticcontrol",
                                BDP_OFFLINE_METADATA_DATABASE="management"):
                    self.check_worker(root, reference)
                with connection.cursor() as cur:
                    cur.execute("SELECT id FROM warehouse.events")
                    self.assertEqual(((1,),), cur.fetchall())
            finally:
                if connection is not None:
                    with connection.cursor() as cur:
                        cur.execute("SHUTDOWN")
                    connection.close()
                try:
                    server.wait(10)
                except subprocess.TimeoutExpired:
                    # 唯一回收對象是上面直接建立並保留句柄的測試子進程。
                    server.terminate()
                    server.wait(10)

    def check_worker(self, root: Path, reference: dict) -> None:
        """探針不寫入，執行兩次相同請求只寫一筆，控制面身份碰撞時立即拒絕。"""
        from unittest.mock import patch
        registry = build_registry(sys.executable, worker_server.WindowsJob,
                                  worker_server.terminate_process_tree)
        worker = OfflineDispatcher(root / "worker", "test", 1, registry, secrets.token_hex())
        probe = {"action": "probe", "type": "MYSQL_SQL", "datasource": reference}
        try:
            self.assertEqual({"status": "SUCCESS"}, worker.handle(probe))
            job = dict(probe, action="submit", dispatchId="mysql", timeoutSeconds=10,
                       script="INSERT INTO events VALUES (1); SELECT id FROM events;")
            worker.handle(job)
            worker.handle(job)
            for _ in range(150):
                response = worker.handle({"action": "status", "dispatchId": "mysql"})
                if response["status"] != "RUNNING":
                    break
                time.sleep(0.1)
            self.assertEqual("SUCCESS", response["status"], response)
            self.assertEqual(1, response["affectedRows"])
            self.assertEqual("SUCCESS", worker.handle(job)["status"])
            # 只在此例建立的迴環測試服務執行 SLEEP，確認手動取消與逾時路徑有別。
            for key, expected in (("stop", "KILLED"), ("slow", "TIMEOUT")):
                worker.handle(dict(job, dispatchId=key, timeoutSeconds=2, script="SELECT SLEEP(10)"))
                if key == "stop":
                    time.sleep(0.6)
                    worker.handle({"action": "cancel", "dispatchId": key})
                for _ in range(90):
                    state = worker.handle({"action": "status", "dispatchId": key})
                    if state["status"] not in ("RUNNING", "CANCEL_REQUESTED"):
                        break
                    time.sleep(0.1)
                self.assertEqual(expected, state["status"], state)
            with (
                patch.dict(os.environ, BDP_OFFLINE_METADATA_UUID=reference["physicalClusterId"]),
                self.assertRaisesRegex(TaskExecutionException, "CONTROL_PLANE_DB_FORBIDDEN"),
            ):
                worker.handle(probe)
        finally:
            worker.close()
