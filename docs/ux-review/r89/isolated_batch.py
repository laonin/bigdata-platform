"""Run only the disposable MySQL batch suite. Windows, Python 3.10 + psutil, JDK 17, Maven cache."""
from pathlib import Path
import argparse
import os
import secrets
import socket
import subprocess
import tempfile
import time
import psutil

ROOT = Path(__file__).resolve().parents[3]
BIN = Path("C:/mysql-9.7.1-winx64/bin")
HOST = "127.0.0.1"
QUIET = dict(stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
             creationflags=subprocess.CREATE_NO_WINDOW)


def listeners(pid):
    return [(c.laddr.ip, c.laddr.port) for c in psutil.Process(pid).net_connections(kind="tcp")
            if c.status == psutil.CONN_LISTEN]


def run(tmp, suite="IsolatedBatchMysqlIT"):
    data = tmp / "data"
    if data.exists() or any(tmp.iterdir()):
        raise RuntimeError("empty disposable directory required")
    base = [str(BIN / "mysqld.exe"), "--no-defaults", f"--basedir={BIN.parent}",
            f"--datadir={data}", f"--tmpdir={tmp}", f"--secure-file-priv={tmp}",
            "--innodb-buffer-pool-size=64M", f"--log-error={tmp / 'server.log'}"]
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(("MYSQL", "BDP_", "SPRING_", "R89_"))}
    subprocess.run([*base, "--initialize-insecure"], env=env, check=True, timeout=120, **QUIET)
    pwd, stop = secrets.token_hex(24), secrets.token_hex(24)
    init, pid = tmp / "init.sql", tmp / "db.pid"
    sql = [f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{secrets.token_hex(24)}';",
           f"CREATE USER 'qa89'@'{HOST}' IDENTIFIED BY '{pwd}' REQUIRE SSL;",
           f"CREATE USER 'stop89'@'{HOST}' IDENTIFIED BY '{stop}' REQUIRE SSL;",
           f"GRANT SHUTDOWN ON *.* TO 'stop89'@'{HOST}';"]
    for i in range(24):
        sql.extend([f"CREATE DATABASE qa89x{i};",
                    f"GRANT CREATE, SELECT, INSERT, UPDATE, DELETE ON qa89x{i}.* TO 'qa89'@'{HOST}';"])
    init.write_text("\n".join(sql) + "\n", encoding="ascii")
    with socket.socket() as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        sock.bind((HOST, 0))
        port = sock.getsockname()[1]
        if port < 20000:
            raise RuntimeError("unexpected dynamic port range")
    proc = subprocess.Popen([*base, "--no-monitor", "--bind-address=" + HOST, f"--port={port}",
                             "--mysqlx=OFF", "--skip-log-bin", "--skip-name-resolve",
                             "--require-secure-transport=ON", f"--pid-file={pid}",
                             f"--init-file={init}"], env=env, **QUIET)

    def owned():
        return (proc.poll() is None and pid.is_file() and pid.read_text().strip() == str(proc.pid)
                and listeners(proc.pid) == [(HOST, port)])
    try:
        for _ in range(200):
            if owned() and "ready for connections" in (tmp / "server.log").read_text(errors="replace"):
                break
            if proc.poll() is not None:
                raise RuntimeError("isolated mysqld startup failed")
            time.sleep(0.2)
        else:
            raise RuntimeError("isolated mysqld readiness or ownership check failed")
        init.unlink()
        trust = tmp / "trust.p12"
        subprocess.run([str(Path(env["JAVA_HOME"]) / "bin/keytool.exe"), "-importcert", "-noprompt",
                        "-storetype", "PKCS12", "-keystore", str(trust), "-storepass", "publicca",
                        "-file", str(data / "ca.pem")], check=True, env=env, **QUIET)
        print(f"R89 mysqld pid={proc.pid} listen={HOST}:{port} mysqlx=OFF", flush=True)
        if not owned():
            raise RuntimeError("lost isolated server")
        result = subprocess.run(["mvn.cmd", "-o", "-pl", "platform-offline-scheduler", "-am",
                                 f"-Dtest={suite}", "-Dsurefire.failIfNoSpecifiedTests=false", "test"],
                                cwd=ROOT, env=dict(env, R89_PORT=str(port), R89_PID=str(proc.pid),
                                                   R89_DIR=str(tmp), R89_PASSWORD=pwd))
        result.check_returncode()
    finally:
        try:
            if owned():
                subprocess.run([str(BIN / "mysqladmin.exe"), "--no-defaults", "--no-login-paths",
                                "--protocol=TCP", "--host=" + HOST, f"--port={port}", "--user=stop89",
                                "--ssl-mode=VERIFY_CA", f"--ssl-ca={data / 'ca.pem'}", "shutdown"],
                               check=True, timeout=35, env=dict(env, MYSQL_PWD=stop), **QUIET)
                proc.wait(timeout=30)
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=20)
            print(f"R89 mysqld exit={proc.returncode} released={port}", flush=True)
            if proc.returncode:
                raise RuntimeError("temporary server did not exit cleanly")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--dependencies", action="store_true", help="Run only the frozen dependency suite")
    args = parser.parse_args()
    if args.dependencies:
        process = psutil.Process()
        process.cpu_affinity(process.cpu_affinity()[-2:])
    parent = ROOT / "target"
    parent.mkdir(exist_ok=True)
    if parent.resolve().parent != ROOT:
        raise RuntimeError("unexpected target directory")
    with tempfile.TemporaryDirectory(dir=parent, prefix="qa89-") as folder:
        run(Path(folder), "FrozenDependencyMysqlIT" if args.dependencies else "IsolatedBatchMysqlIT")
    print("R89 temporary directory removed:", not Path(folder).exists())
