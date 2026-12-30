#!/bin/bash
# Run in Ubuntu-24.04 from the repo root with the clean environment in standalone.md.
set -euo pipefail
umask 077
test "$(id -un)" = qilin
export RUNNER="$PWD/offline-backfill-runner"
test -f "$RUNNER/offline_sql.py"
export HOME=/home/qilin/bdp-lab-hs29
mkdir "$HOME"  # Fail before registering cleanup if the directory already exists.
trap 'cd /home/qilin && test "$(realpath bdp-lab-hs29)" = /home/qilin/bdp-lab-hs29 && rm -r --one-file-system -- /home/qilin/bdp-lab-hs29' EXIT
cd "$HOME"
mkdir tmp tmp/local conf logs data
export TMPDIR="$HOME/tmp"
python3 -m venv --without-pip venv
PIP_CONFIG_FILE=/dev/null pip3 --python "$PWD/venv/bin/python" --disable-pip-version-check install \
  --index-url https://pypi.org/simple --no-cache-dir -q -r "$RUNNER/requirements-offline.txt"
sha256sum "$RUNNER/offline_sql.py"

# Official Apache tarball and Ubuntu JDK. Extract locally, without installing packages.
file=apache-hive-4.2.1-bin.tar.gz
base=https://downloads.apache.org/hive/hive-4.2.1
curl -fsS --max-time 20 "$base/$file.sha256" -o "$file.sha256"
test "$(awk 'NR == 1 {print $1}' "$file.sha256")" = 525c2d8b8ba28b808df361a8277d2af655a257d063ea2c9799790009b843a245
curl -fsS --max-time 420 --max-filesize 500000000 "$base/$file" -o "$file" -w '%{http_code} %{size_download} %{speed_download}\n'
echo "525c2d8b8ba28b808df361a8277d2af655a257d063ea2c9799790009b843a245  $file" | sha256sum -c -
mkdir hive
tar -xzf "$file" --strip-components=1 -C hive
for kind in jre; do
  info=$(apt-cache show "openjdk-21-$kind-headless" | sed -n '1,/^$/p')
  path=$(awk '/^Filename:/{print $2}' <<< "$info")
  hash=$(awk '/^SHA256:/{print $2}' <<< "$info")
  echo "$path"
  curl -fsS --max-filesize 100000000 --max-time 120 "https://archive.ubuntu.com/ubuntu/$path" -o "$kind.deb"
  echo "$hash  $kind.deb" | sha256sum -c -
  dpkg-deb -x "$kind.deb" jdk-root
done
ln -s jdk-root/usr/lib/jvm/java-21-openjdk-amd64 jdk
find jdk-root/usr/lib/jvm -type l -lname '/etc/java-21-openjdk/*' -print0 | while IFS= read -r -d '' link; do
  ln -sfn "$PWD/jdk-root$(readlink "$link")" "$link"
done
jdk/bin/java -version
curl -fsS --max-filesize 4000000 --max-time 60 https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.40.0/ecj-3.40.0.jar -o ecj.jar
echo '05cc22a24e7982970f63a405fc6c820bc80b806f27f3c5a6236fc475f8f7152b  ecj.jar' | sha256sum -c -

# The standalone binary distribution expects Hadoop on its classpath.
mkdir -p deps
jar_from_central() {
  local path="$1/$3/$2-$3.jar"
  curl -fsS --max-time 100 --max-filesize 60000000 "https://repo.maven.apache.org/maven2/$path" -o "deps/${path##*/}"
}
jar_from_central org/apache/hadoop/hadoop-client-api hadoop-client-api 3.4.1
jar_from_central org/apache/hadoop/hadoop-client-runtime hadoop-client-runtime 3.4.1
jar_from_central org/slf4j/slf4j-api slf4j-api 1.7.30
jar_from_central commons-logging/commons-logging commons-logging 1.2
jar_from_central org/apache/derby/derbytools derbytools 10.17.1.0
jar_from_central org/apache/hadoop/hadoop-hdfs hadoop-hdfs 3.4.1
sha256sum -c <<'HASHES'
daddea1ea0be0f56978ab3006b8ac92834afeefbd9b7e4e6316fca57df0fa636  deps/commons-logging-1.2.jar
c1e24e47d944a7c4c6fa88ad1a0989d7cf37e4108dc2fbde8cb07e758087996e  deps/derbytools-10.17.1.0.jar
a964d4daa054c9615bbafb4553efbb140fa7fb9ac6f358a24393f183a5703438  deps/hadoop-client-api-3.4.1.jar
f6a800a159f918670db533606d33560d6c13b7e13f14eda493280ae33b9eeb2f  deps/hadoop-client-runtime-3.4.1.jar
91d1bcdb554dcf95d2daa12c7c0ef706c64692c21e9edcf2059d4683bedb0cc6  deps/hadoop-hdfs-3.4.1.jar
cdba07964d1bb40a0761485c6b1e8c2f8fd9eb1d19c53928ac0d7f9510105c57  deps/slf4j-api-1.7.30.jar
HASHES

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
    public void authenticate(String u, String p) throws AuthenticationException {
        try {
            if ("hs29".equals(u) && MessageDigest.isEqual(p.getBytes(UTF_8),
                Files.readString(Path.of("tls/pass")).strip().getBytes(UTF_8))) return;
        } catch (java.io.IOException e) { throw new AuthenticationException("Lab unavailable"); }
        throw new AuthenticationException("Lab authentication failed");
    }
}
JAVA
jdk/bin/java -XX:ActiveProcessorCount=2 -Xmx192m -jar ecj.jar -21 -proc:none -cp 'hive/lib/hive-service-4.2.1.jar' -d conf LabAuth.java
echo "127.0.0.1 localhost $(hostname)" >conf/hosts
cat >conf/log4j2.properties <<'LOG'
rootLogger.level = warn
rootLogger.appenderRef.console.ref = console
appender.console.type = Console
appender.console.name = console
appender.console.layout.type = PatternLayout
appender.console.layout.pattern = %p %c{1}: %m%n
LOG
python3 - <<'PY'
import secrets
from pathlib import Path
base = Path.cwd()
props = {
 'hive.execution.engine':'mr',
 'hive.server2.tez.initialize.default.sessions':'false',
 'hive.server2.max.start.attempts':1,
 'hive.server2.sleep.interval.between.start.attempts':'1s',
 'hive.server2.webui.port':0,
 'hive.server2.keystore.type':'PKCS12',
 'hive.query.results.cache.enabled':'false',
 'hive.exec.mode.local.auto':'true',
 'mapreduce.framework.name':'local',
 'mapreduce.jobtracker.address':'local',
 'fs.defaultFS':'file:///',
 'hadoop.tmp.dir':str(base/'tmp/hadoop'),
 'javax.jdo.option.ConnectionUserName':'APP',
 'javax.jdo.option.ConnectionPassword':secrets.token_hex(32),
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

export HIVE_HOME="$PWD/hive" JAVA_HOME="$PWD/jdk" HIVE_CONF_DIR="$PWD/conf"
export PATH="$JAVA_HOME/bin:/usr/bin:/bin"
opens=()
for pkg in java.lang java.lang.invoke java.lang.reflect java.io java.net java.nio java.util java.util.concurrent java.util.concurrent.atomic sun.nio.ch sun.nio.cs sun.security.action sun.util.calendar java.math java.time; do
    opens+=("--add-opens=java.base/$pkg=ALL-UNNAMED")
done
jvm=(java -XX:ActiveProcessorCount=2 -Xms128m -Xmx940m -XX:MaxDirectMemorySize=192m -XX:MaxMetaspaceSize=320m -XX:ReservedCodeCacheSize=96m
  "${opens[@]}" -Duser.home="$PWD" -Djava.io.tmpdir="$PWD/tmp" -Djdk.net.hosts.file="$PWD/conf/hosts" -Dderby.system.home="$PWD/data"
  -Dhive.log.dir="$PWD/logs" -Dlog4j.configurationFile="$PWD/conf/log4j2.properties" -cp "$PWD/conf:$PWD/hive/lib/*:$PWD/deps/*")
"${jvm[@]}" org.apache.hive.beeline.schematool.HiveSchemaTool -dbType derby -initSchema >logs/schema.log 2>&1
grep "Initialization script completed" logs/schema.log
"${jvm[@]}" org.apache.hive.service.server.HiveServer2 >logs/server.log 2>&1 &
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
import json, os, secrets, subprocess, sys, time, uuid
from contextlib import closing
from pathlib import Path

runner = Path(os.environ["RUNNER"])
sys.path.insert(0, str(runner))
import offline_sql as sql
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskExecutionException
from offline_process import build_registry
from worker_server import WindowsJob, terminate_process_tree

src = dict(type=sql.HIVE, host="localhost", port=19229, database="hs29_native",
           user="hs29", auth="CUSTOM", password=Path("tls/pass").read_text().strip(),
           caFile=str(Path("tls/ca.pem").resolve()), physicalClusterId=str(uuid.uuid4()))

def child(target, script=""):
    payload = dict(source=target, metadata={}, timeout=60, parent=os.getpid(),
                   probe=not script, script=script)
    p = subprocess.run([sys.executable, "-I", "-u", "-X", "utf8", str(runner/"offline_sql.py")],
                       input=json.dumps(payload), text=True, capture_output=True, timeout=90)
    print("child", p.returncode, "stderr bytes", len(p.stderr),
          "close AttributeError", "AttributeError: 'NoneType' object has no attribute 'settimeout'" in p.stderr)
    if script:
        assert p.returncode == 0 and p.stdout.splitlines()[-1].startswith("rows ")
    else:
        assert p.returncode == 1 and p.stdout.strip() == "HS2_CONNECTION_FAILED"

child(dict(src, database="default"), "CREATE DATABASE hs29_native")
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
            child(record)
            try:
                d.handle(dict(req, action="probe"))
            except TaskExecutionException as err:
                print("rejected probe", ref["datasourceId"], err.code, err.http)
                assert err.http == 403 and err.code == "HS2_CONNECTION_FAILED"
            else:
                raise AssertionError("Unexpected TLS probe success")
            continue
        assert d.handle(dict(req, action="probe")) == {"status": "SUCCESS"}
        job = dict(req, action="submit", dispatchId="hs29-events", timeoutSeconds=60, script="""
            CREATE TABLE events (id INT, label STRING) STORED AS TEXTFILE;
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

with closing(sql.connect(src, 60)) as conn, closing(conn.cursor()) as cur:
    sql.verify_connection(cur, src, {})
    cur.execute("SELECT version(), current_database()")
    version, database = cur.fetchone()
    print("server", version, database)
    assert version.startswith("4.2.1 ") and database == "hs29_native"
    cur.execute("SELECT id, label FROM events WHERE id > 6")
    rows = sorted(cur.fetchall())
    cur.execute("SELECT count(*), sum(id) FROM events")
    totals = cur.fetchall()
    print("fresh session", rows, totals)
    assert rows == [(7, "first;ok"), (11, "second")] and totals == [(2, 18)]
PY
grep -m1 'SSL Server Socket Enabled Protocols' logs/hive.log
grep -m1 'mapred.LocalJobRunner: Finishing task' logs/hive.log
grep -E 'VmHWM|Cpus_allowed_list' "/proc/$pid/status"
LAB
