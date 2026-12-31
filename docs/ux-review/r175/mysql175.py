"""Run only the disposable MySQL knowledge lookup suite. Windows, Python 3.10 + psutil, JDK 17, Maven cache."""
from pathlib import Path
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


def run(tmp):
    data = tmp / "data"
    if data.exists() or any(tmp.iterdir()):
        raise RuntimeError("empty disposable directory required")
    base = [str(BIN / "mysqld.exe"), "--no-defaults", f"--basedir={BIN.parent}",
            f"--datadir={data}", f"--tmpdir={tmp}", f"--secure-file-priv={tmp}",
            "--innodb-buffer-pool-size=64M", f"--log-error={tmp / 'server.log'}"]
    env = {k: os.environ[k] for k in ("SystemRoot", "SystemDrive", "WINDIR", "COMSPEC", "PATHEXT",
           "OS", "PROCESSOR_ARCHITECTURE", "JAVA_HOME", "PATH", "TEMP", "TMP", "USERPROFILE", "HOME") if k in os.environ}
    work = ROOT / "target" / "r175"
    for d in ("home", "tmp", "repository"):
        (work / d).mkdir(parents=True, exist_ok=True)
    (work / "settings.xml").write_text("<settings/>", encoding="ascii")
    (work / "hosts").write_text("127.0.0.1 localhost\n::1 localhost\n", encoding="ascii")
    import sys
    env.update(HOME=str(work/'home'),USERPROFILE=str(work/'home'),TEMP=str(work/'tmp'),TMP=str(work/'tmp'),
               SPRING_CONFIG_LOCATION="optional:classpath:/", SERVER_ADDRESS=HOST, SERVER_PORT="0",
               BDP_PYTHON_EXE=sys.executable, BDP_PYTHON_EXECUTABLE=sys.executable, PYTHONNOUSERSITE="1",
               JAVA_TOOL_OPTIONS=f"-XX:ActiveProcessorCount=2 -Xmx640m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Dfile.encoding=UTF-8 -Duser.home={work}/home -Djdk.net.hosts.file={work}/hosts -Djava.io.tmpdir={work}/tmp")
    subprocess.run([*base, "--initialize-insecure"], env=env, check=True, timeout=120, **QUIET)
    pwd, stop = secrets.token_hex(24), secrets.token_hex(24)
    init, pid = tmp / "init.sql", tmp / "db.pid"
    sql = [f"ALTER USER 'root'@'localhost' IDENTIFIED BY '{secrets.token_hex(24)}';",
           f"CREATE USER 'qa175'@'{HOST}' IDENTIFIED BY '{pwd}' REQUIRE SSL;",
           f"CREATE USER 'stop175'@'{HOST}' IDENTIFIED BY '{stop}' REQUIRE SSL;",
           f"GRANT SHUTDOWN ON *.* TO 'stop175'@'{HOST}';"]
    for i in range(1):
        sql.extend([f"CREATE DATABASE qa175x{i};",
                    f"GRANT CREATE, ALTER, INDEX, REFERENCES, DROP, SELECT, INSERT, UPDATE, DELETE ON qa175x{i}.* TO 'qa175'@'{HOST}';"])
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
        print(f"R175 mysqld pid={proc.pid} listen={HOST}:{port} mysqlx=OFF", flush=True)
        if not owned():
            raise RuntimeError("lost isolated server")
        result = subprocess.run(["mvn.cmd", "-o", "-B", "-ntp", "-gs", str(work/'settings.xml'), "-s", str(work/'settings.xml'),
                                 f"-Dmaven.repo.local={work}/repository", "-Dmaven.repo.local.tail=<TOOL_ROOT>/maven/repo",
                                 "-Dmaven.repo.local.tail.ignoreAvailability=true", "-pl", "platform-server", "-am",
                                 "-Dtest=Knowledge175MysqlIT", "-DargLine=-XX:ActiveProcessorCount=2 -Xmx720m", "-Dsurefire.failIfNoSpecifiedTests=false", "test"],
                                cwd=ROOT, env=dict(env, R175_PORT=str(port), R175_PID=str(proc.pid),
                                                   R175_DIR=str(tmp), R175_PASSWORD=pwd))
        return result.returncode
    finally:
        try:
            if owned():
                subprocess.run([str(BIN / "mysqladmin.exe"), "--no-defaults", "--no-login-paths",
                                "--protocol=TCP", "--host=" + HOST, f"--port={port}", "--user=stop175",
                                "--ssl-mode=VERIFY_CA", f"--ssl-ca={data / 'ca.pem'}", "shutdown"],
                               check=True, timeout=35, env=dict(env, MYSQL_PWD=stop), **QUIET)
                proc.wait(timeout=30)
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=20)
            print(f"R175 mysqld exit={proc.returncode} released={port}", flush=True)
            if proc.returncode:
                raise RuntimeError("temporary server did not exit cleanly")


if __name__ == "__main__":
    proc = psutil.Process()
    proc.cpu_affinity(proc.cpu_affinity()[-2:])
    parent = ROOT / "target"
    parent.mkdir(exist_ok=True)
    if parent.resolve().parent != ROOT:
        raise RuntimeError("unexpected target directory")
    with tempfile.TemporaryDirectory(dir=parent, prefix="qa175-") as folder:
        rc=run(Path(folder))
    print("R175 temporary directory removed:", not Path(folder).exists())
    raise SystemExit(rc)
