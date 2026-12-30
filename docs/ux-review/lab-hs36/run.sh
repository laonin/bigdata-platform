#!/bin/bash
# Run from the repository root in Ubuntu-24.04. All runtime data is disposable.
set -euo pipefail
umask 077
test "$(id -un)" = qilin
export RUNNER="$PWD/offline-backfill-runner" LAB="$PWD/docs/ux-review/lab-hs36"
test -f "$RUNNER/worker_server.py"
export HOME=/home/qilin/bdp-lab-hs36
mkdir "$HOME"
trap 'cd /home/qilin && test "$(realpath bdp-lab-hs36)" = /home/qilin/bdp-lab-hs36 && rm -r --one-file-system -- /home/qilin/bdp-lab-hs36' EXIT
cd "$HOME"
mkdir tmp jars volatile
export TMPDIR="$PWD/tmp"
python3 -m venv --without-pip venv
PIP_CONFIG_FILE=/dev/null pip3 --python "$PWD/venv/bin/python" --disable-pip-version-check install --index-url https://pypi.org/simple --no-cache-dir -q -r "$RUNNER/requirements-offline.txt"
cp /mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars/*.jar jars/
# Pause if another JVM has just started. Inspect aggregate age only.
for attempt in {1..60}; do
    if ! ps -C java -o etimes= 2>/dev/null | awk '$1 < 60 {young=1} END {exit !young}'; then break; fi
    if (( attempt == 60 )); then echo "Recent JVM startup, stopping"; exit 1; fi
    sleep 3
done
sha256sum "$RUNNER"/{worker_server,offline_sql,offline_process,offline_executor,offline_dispatch}.py > runner.sha256
cat runner.sha256
sha256sum jars/spark-hive-thriftserver*.jar
unshare --map-current-user --keep-caps -nm bash -ec '
  ip link set lo up
  mount --bind "$PWD/tmp" /tmp
  mount -t tmpfs -o size=12M,mode=700,nosuid,nodev tmpfs "$PWD/volatile"
  exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu
' <<'LAB_NS'
test "$(ip -o link | wc -l)" -eq 1
ip -br a
id -u
grep CapEff /proc/self/status
export SPARK_LOCAL_IP=127.0.0.1 SPARK_LOCAL_HOSTNAME=localhost
cd "$(mktemp -d "$HOME/trial-XXXXXX")"
mkdir conf data scratch
export TMPDIR="$PWD/scratch"
ln -s "$HOME/volatile" tls
echo "127.0.0.1 localhost $(hostname)" >conf/hosts
cat >conf/log4j.properties <<'LOG'
log4j.rootCategory=WARN, console
log4j.appender.console=org.apache.log4j.ConsoleAppender
log4j.appender.console.layout=org.apache.log4j.PatternLayout
log4j.appender.console.layout.ConversionPattern=%d{HH:mm:ss.SSS} %p %c{1}: %m%n
log4j.logger.org.apache.spark.sql.hive.thriftserver.SparkExecuteStatementOperation=INFO
log4j.logger.org.apache.spark.scheduler.DAGScheduler=INFO
LOG
javac -J-XX:ActiveProcessorCount=1 -J-Xmx160m -proc:none -cp "$HOME/jars/*" -d conf "$LAB/LabListener.java"
# Private keys and certificates exist only on a namespace-local tmpfs.
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -sha256 -subj /CN=hs36-ca -addext basicConstraints=critical,CA:TRUE -keyout tls/ca.key -out tls/ca.pem 2>/dev/null
for name in worker hs2 client; do
    openssl req -newkey rsa:2048 -nodes -subj "/CN=$name" -keyout "tls/$name.key" -out "tls/$name.csr" 2>/dev/null
    if test "$name" = client; then
        echo extendedKeyUsage=clientAuth >tls/ext
    else
        printf 'extendedKeyUsage=serverAuth\nsubjectAltName=DNS:localhost\n' >tls/ext
    fi
    openssl x509 -req -in "tls/$name.csr" -CA tls/ca.pem -CAkey tls/ca.key -CAcreateserial -days 1 -sha256 -extfile tls/ext -out "tls/$name.pem"
done
"$HOME/venv/bin/python" -B -u "$LAB/check.py"
sha256sum -c "$HOME/runner.sha256"
LAB_NS
