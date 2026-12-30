#!/bin/bash
# Run in Ubuntu-24.04 from the repo root with the clean environment in README.md.
set -euo pipefail
umask 077
test "$(id -un)" = qilin
export RUNNER="$PWD/offline-backfill-runner"
test -f "$RUNNER/offline_sql.py"
export HOME=/home/qilin/bdp-lab-hs29
mkdir "$HOME"  # Fail before registering cleanup if the directory already exists.
trap 'cd /home/qilin && test "$(realpath bdp-lab-hs29)" = /home/qilin/bdp-lab-hs29 && rm -r --one-file-system -- /home/qilin/bdp-lab-hs29' EXIT
cd "$HOME"
mkdir tmp tmp/local conf jars logs data
export TMPDIR="$HOME/tmp"
python3 -m venv --without-pip venv
PIP_CONFIG_FILE=/dev/null pip3 --python "$PWD/venv/bin/python" --disable-pip-version-check install \
  --index-url https://pypi.org/simple --no-cache-dir -q -r "$RUNNER/requirements-offline.txt"
cp /mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars/*.jar jars/
sha256sum "$RUNNER"/{offline_sql,offline_process,offline_dispatch}.py > runner.sha256
cat runner.sha256
sha256sum jars/spark-hive-thriftserver*.jar

# Private mounts and loopback. Drop even namespace-local capabilities before Java.
unshare --map-current-user --keep-caps -nm bash -ec '
  ip link set lo up
  mount --bind "$PWD/tmp" /tmp
  exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu
' <<'LAB'
test "$(ip -o link | wc -l)" -eq 1
ip -br a
id -u
grep CapEff /proc/self/status
mkdir -p tls
openssl rand -hex 32 >tls/pass
openssl rand -hex 32 >tls/store
for name in ca other; do
  openssl req -x509 -newkey rsa:2048 -sha256 -days 1 -nodes -subj "/CN=hs29-$name" -addext basicConstraints=critical,CA:TRUE -keyout tls/$name.key -out tls/$name.pem 2>/dev/null
done
openssl req -newkey rsa:2048 -nodes -subj /CN=localhost -keyout tls/server.key -out tls/server.csr 2>/dev/null
printf 'subjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\nbasicConstraints=critical,CA:FALSE\n' >tls/ext
openssl x509 -req -in tls/server.csr -CA tls/ca.pem -CAkey tls/ca.key -CAcreateserial -days 1 -sha256 -extfile tls/ext -out tls/server.pem
openssl pkcs12 -export -passout file:tls/store -inkey tls/server.key -in tls/server.pem -certfile tls/ca.pem -out tls/server.p12
cat >LabAuth.java <<'JAVA'
import java.nio.file.*;
import java.security.MessageDigest;
import static java.nio.charset.StandardCharsets.UTF_8;
import javax.security.sasl.AuthenticationException;
public class LabAuth implements org.apache.hive.service.auth.PasswdAuthenticationProvider {
    public void Authenticate(String u, String p) throws AuthenticationException {
        try {
            if ("hs29".equals(u) && MessageDigest.isEqual(p.getBytes(UTF_8),
                Files.readString(Path.of("tls/pass")).strip().getBytes(UTF_8))) return;
        } catch (java.io.IOException e) { throw new AuthenticationException("Lab unavailable"); }
        throw new AuthenticationException("Lab authentication failed");
    }
}
JAVA
javac -J-XX:ActiveProcessorCount=2 -J-Xmx192m -proc:none -cp 'jars/*' -d conf LabAuth.java
echo "127.0.0.1 localhost $(hostname)" >conf/hosts
cat >conf/log4j.properties <<'LOG'
log4j.rootCategory=WARN, console
log4j.appender.console=org.apache.log4j.ConsoleAppender
log4j.appender.console.layout=org.apache.log4j.PatternLayout
log4j.appender.console.layout.ConversionPattern=%p %c{1}: %m%n
log4j.logger.org.apache.hive.service.cli.thrift.ThriftBinaryCLIService=INFO
LOG
python3 - <<'PY'
from pathlib import Path
base = Path.cwd()
props = {
 'hive.server2.thrift.bind.host':'127.0.0.1',
 'hive.server2.thrift.port':19229,
 'hive.server2.thrift.min.worker.threads':2,
 'hive.server2.thrift.max.worker.threads':6,
 'hive.server2.authentication':'CUSTOM',
 'hive.server2.custom.authentication.class':'LabAuth',
 'hive.server2.use.SSL':'true',
 'hive.server2.keystore.path':base/'tls/server.p12',
 'hive.server2.keystore.password':Path('tls/store').read_text().strip(),
 'hive.metastore.warehouse.dir':(base/'data/warehouse').as_uri(),
 'javax.jdo.option.ConnectionURL':f'jdbc:derby:;databaseName={base}/data/metastore;create=true',
 'hive.exec.scratchdir':str(base/'tmp/hive'),
 'hive.exec.local.scratchdir':str(base/'tmp/local'),
 'hive.downloaded.resources.dir':str(base/'tmp/resources'),
 'hive.server2.logging.operation.log.location':str(base/'logs/operation'),
}
Path('conf/hive-site.xml').write_text('<configuration>\n'+''.join(
    f'<property><name>{k}</name><value>{v}</value></property>\n' for k,v in props.items())+'</configuration>\n')
PY

export SPARK_LOCAL_IP=127.0.0.1 SPARK_LOCAL_HOSTNAME=localhost
opens=()
for pkg in java.lang java.lang.invoke java.lang.reflect java.io java.net java.nio java.util java.util.concurrent java.util.concurrent.atomic sun.nio.ch sun.nio.cs sun.security.action sun.util.calendar; do
    opens+=("--add-opens=java.base/$pkg=ALL-UNNAMED")
done
java -XX:ActiveProcessorCount=2 -Xms256m -Xmx1100m -XX:MaxDirectMemorySize=256m -XX:MaxMetaspaceSize=384m -XX:ReservedCodeCacheSize=128m \
  "${opens[@]}" -Duser.home="$PWD" -Djava.io.tmpdir="$PWD/tmp" -Djdk.net.hosts.file="$PWD/conf/hosts" -Dderby.system.home="$PWD/data" \
  -Dspark.master='local[1]' -Dspark.driver.host=127.0.0.1 -Dspark.driver.bindAddress=127.0.0.1 -Dspark.ui.enabled=false \
  -Dspark.sql.warehouse.dir="file:$PWD/data/warehouse" -Dspark.local.dir="$PWD/tmp" -Dspark.sql.shuffle.partitions=1 \
  -cp 'conf:jars/*' org.apache.spark.sql.hive.thriftserver.HiveThriftServer2 >logs/server.log 2>&1 &
pid=$!
trap 'kill -TERM "$pid" 2>/dev/null || true; wait "$pid" || true' EXIT
for i in {1..120}; do
    kill -0 "$pid" || exit 1
    if ss -H -ltn 'sport = :19229' | grep -q 127.0.0.1; then break; fi
    sleep 1
done
ss -ltn
openssl s_client -brief -connect 127.0.0.1:19229 -servername localhost -verify_hostname localhost -verify_return_error -CAfile tls/ca.pem </dev/null

venv/bin/python -B -u - <<'PY'
import json, os, secrets, socket, ssl, subprocess, sys, time, uuid
from contextlib import closing
from pathlib import Path

runner = Path(os.environ["RUNNER"])
sys.path.insert(0, str(runner))
import offline_sql as sql
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskExecutionException
from offline_process import build_registry
from worker_server import WindowsJob, terminate_process_tree

src = dict(type=sql.HIVE, host="localhost", port=19229, database="hs29_lab",
           user="hs29", auth="CUSTOM", password=Path("tls/pass").read_text().strip(),
           caFile=str(Path("tls/ca.pem").resolve()), physicalClusterId=str(uuid.uuid4()))

def verify_tls_failure(target, case):
    # Establish the specific certificate failure independently of the runner's shared code.
    ctx = ssl.create_default_context(cafile=target["caFile"])
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    with socket.create_connection(("127.0.0.1", target["port"]), timeout=5) as sock:
        try:
            with ctx.wrap_socket(sock, server_hostname=target["host"]):
                raise AssertionError(f"{case}: unexpected TLS success")
        except ssl.SSLCertVerificationError as err:
            print(case, "TLS verification", err.verify_code, err.verify_message)
            # OpenSSL chain trust errors vs X509_V_ERR_IP_ADDRESS_MISMATCH.
            expected = {19, 20, 21} if case == "wrong_ca" else {64}
            assert err.verify_code in expected, case

def child(target, case, script=""):
    payload = dict(source=target, metadata={}, timeout=60, parent=os.getpid(),
                   probe=not script, script=script)
    p = subprocess.run([sys.executable, "-I", "-u", "-X", "utf8", str(runner/"offline_sql.py")],
                       input=json.dumps(payload), text=True, capture_output=True, timeout=90)
    print(case, "child exit", p.returncode, "stderr bytes", len(p.stderr))
    assert "Traceback" not in p.stderr and "AttributeError" not in p.stderr, case
    if script:
        assert p.returncode == 0 and p.stdout.splitlines()[-1].startswith("rows ")
    else:
        assert p.returncode == 1 and p.stdout.splitlines() == ["HS2_CONNECTION_FAILED"], case
        print(case, "child stdout", p.stdout.strip())

child(dict(src, database="default"), "create_db", "CREATE DATABASE hs29_lab")
records = [dict(target, environmentId=29, datasourceId=i) for i, target in enumerate(
    (src, dict(src, caFile=str(Path("tls/other.pem").resolve())), dict(src, host="127.0.0.1")), 1)]
path = Path("tls/sources.json").resolve()
path.write_text(json.dumps(records))
assert path.stat().st_mode & 0o077 == 0
os.environ["BDP_OFFLINE_SOURCES_FILE"] = str(path)
registry = build_registry(sys.executable, WindowsJob, terminate_process_tree)
with closing(OfflineDispatcher(Path("worker").resolve(), "hs29", 1, registry, secrets.token_hex(32))) as d:
    for record in records:
        ref = {k: record[k] for k in ("environmentId","datasourceId","database","physicalClusterId")}
        req = dict(type=sql.HIVE, datasource=ref)
        if ref["datasourceId"] != 1:
            case = {2: "wrong_ca", 3: "ip_mismatch"}[ref["datasourceId"]]
            verify_tls_failure(record, case)
            child(record, case)
            try:
                d.handle(dict(req, action="probe"))
            except TaskExecutionException as err:
                print(case, "dispatcher", err.code, err.http)
                assert err.http == 403 and err.code == "HS2_CONNECTION_FAILED", case
            else:
                raise AssertionError("Unexpected TLS probe success")
            continue
        valid_probe = dict(req, action="probe")
        assert d.handle(valid_probe) == {"status": "SUCCESS"}
        print("valid probe SUCCESS")
        job = dict(req, action="submit", dispatchId="hs29-events", timeoutSeconds=60, script="""
            CREATE TABLE events (id INT, label STRING) STORED AS PARQUET;
            INSERT INTO events VALUES (7, 'first;ok'), (11, 'second');
            SELECT count(*), sum(id) FROM events;
        """)
        result = d.handle(job)
        deadline = time.monotonic() + 80
        while result["status"] == "RUNNING" and time.monotonic() < deadline:
            time.sleep(.2)
            result = d.handle(dict(action="status", dispatchId=job["dispatchId"]))
        print("dispatch", result["status"], result["affectedRows"], result["logs"])
        assert result["status"] == "SUCCESS" and len(result["logs"]) == 3
        assert d.handle(job)["status"] == "SUCCESS"
        print("same dispatch ID replay SUCCESS")
    assert d.handle(valid_probe) == {"status": "SUCCESS"}
    print("valid probe after TLS failures SUCCESS")

with closing(sql.connect(src, 60)) as conn, closing(conn.cursor()) as cur:
    sql.verify_connection(cur, src, {})
    cur.execute("SELECT id, label FROM events ORDER BY id")
    rows = cur.fetchall()
    cur.execute("SELECT current_database(), count(*), sum(id) FROM events")
    totals = cur.fetchall()
    print("fresh session", rows, totals)
    assert rows == [(7, "first;ok"), (11, "second")] and totals == [("hs29_lab", 2, 18)]
PY
grep -E 'VmHWM|Cpus_allowed_list' "/proc/$pid/status"
sha256sum -c runner.sha256
LAB
