#!/bin/bash
set -euo pipefail
umask 077
ulimit -c 0
[[ $HOME == /home/qilin/bdp-lab-hs44 && $(id -un) == qilin && $PWD == "$HOME" ]]
export COLUMNS=120 LINES=40
export M=/mnt/d/service/maven/repo JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:/usr/bin:/bin" PYTHONDONTWRITEBYTECODE=1 LAB44=1
# Pause if another JVM has just started. Inspect aggregate age only.
for attempt in {1..60}; do
    if ! ps -C java -o etimes= 2>/dev/null | awk '$1 < 60 {young=1} END {exit !young}'; then break; fi
    if (( attempt == 60 )); then echo "Recent JVM startup, stopping"; exit 1; fi
    sleep 3
done

cd "$(mktemp -d "$HOME/run.XXXXXXXX")"
mkdir tmp data scratch conf keys classes
export TMPDIR="$PWD/tmp"
timeout -k 5 300 unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash -eu <<'NS'
mount --bind "$PWD/tmp" /tmp
mount -t tmpfs -o nodev,nosuid,noexec,mode=700,size=20m tmpfs "$PWD/keys"
ip link set lo up
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu <<'LAB'
[[ $$ == 1 && $UID != 0 && -z "$(ip route show default)" && $(ip -o link | wc -l) == 1 ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ip -br a
id -u
grep Cpus_allowed_list /proc/self/status
date -u
java -version
sha256sum "$HOME"/jars/spark-hive-thriftserver*.jar
cp44="$PWD/classes"
for a in context beans core jcl aop expression jdbc tx; do
  cp44="$cp44:$M/org/springframework/spring-$a/6.1.14/spring-$a-6.1.14.jar"
done
for a in annotations core databind; do
  cp44="$cp44:$M/com/fasterxml/jackson/core/jackson-$a/2.17.2/jackson-$a-2.17.2.jar"
done
for a in observation commons; do
  cp44="$cp44:$M/io/micrometer/micrometer-$a/1.13.6/micrometer-$a-1.13.6.jar"
done
for jar in \
  org/springframework/boot/spring-boot/3.3.5/spring-boot-3.3.5.jar \
  org/springframework/boot/spring-boot-autoconfigure/3.3.5/spring-boot-autoconfigure-3.3.5.jar \
  org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar \
  org/slf4j/slf4j-simple/2.0.16/slf4j-simple-2.0.16.jar \
  com/github/jsqlparser/jsqlparser/4.9/jsqlparser-4.9.jar \
  com/h2database/h2/2.2.224/h2-2.2.224.jar; do
  [[ -f $M/$jar ]] || { echo "missing $jar"; exit 1; }
  cp44="$cp44:$M/$jar"
done
export CP44="$cp44"
sources=(
  "$R"/platform-server/src/main/java/com/bdp/server/config/OfflineWorkerConfiguration.java
  "$R"/platform-offline-scheduler/src/main/java/com/bdp/offline/{WorkerGateway,Tasks,OfflineAccess,TaskStore,TaskGraph,TaskService,SourceCatalog,SchedulerMaster,SlotPlanner,RunStore,RunTelemetry,DispatchLedger,BatchService,BaseTableProbe,TableReadiness}.java
  "$R"/platform-offline-scheduler/src/main/java/com/bdp/offline/{engine,lineage}/*.java
  "$R"/platform-common/src/main/java/com/bdp/common/exception/BdpException.java
  "$R"/platform-cluster/src/main/java/com/bdp/cluster/connectivity/PemSslContextHelper.java
  "$R"/platform-feature-center/src/main/java/com/bdp/feature/service/{IsolatedWorkerBackfillExecutor,BackfillExecutor,FeatureActorContext,ScriptAuthorization,ScriptDigestHelper}.java
)
export V6="$R/platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"
tracked=("$V6" "${sources[@]}" "$RUNNER"/{worker_server,offline_dispatch,offline_process,offline_executor,offline_sql,backfill_runner}.py "$here"/{Gateway44.java,LabListener.java,run.sh,isolated.sh,verify.py})
sha256sum "${tracked[@]}" > hashes
awk -F/ '/(SchedulerMaster|DispatchLedger|worker_server|offline_sql|OfflineWorkerConfiguration|IsolatedWorkerBackfillExecutor)\./ {print substr($0,1,64),$NF}' hashes
javac -J-XX:ActiveProcessorCount=1 -J-Xmx192m -J-XX:+UseSerialGC --release 17 -encoding UTF-8 -proc:none \
  -cp "$cp44" -d classes "${sources[@]}" "$here/Gateway44.java"
sha256sum -c --quiet hashes
sha256sum hashes
echo "compiled ${#sources[@]} production sources and Gateway44"


export SPARK_LOCAL_IP=127.0.0.1 SPARK_LOCAL_HOSTNAME=localhost
echo "127.0.0.1 localhost $(hostname)" >conf/hosts
cat >conf/log4j.properties <<'LOG'
log4j.rootCategory=WARN, console
log4j.appender.console=org.apache.log4j.ConsoleAppender
log4j.appender.console.layout=org.apache.log4j.PatternLayout
log4j.appender.console.layout.ConversionPattern=%d{HH:mm:ss.SSS} %p %c{1}: %m%n
log4j.logger.org.apache.spark.sql.hive.thriftserver.SparkExecuteStatementOperation=INFO
log4j.logger.org.apache.spark.scheduler.DAGScheduler=INFO
LOG
javac -J-XX:ActiveProcessorCount=1 -J-Xmx160m -proc:none -cp "$HOME/jars/*" -d conf "$here/LabListener.java"

cd keys
for ca in hs2-ca worker-ca; do
  openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$ca-44" \
    -addext basicConstraints=critical,CA:TRUE -keyout "$ca.key" -out "$ca.crt" 2>/dev/null
done
for peer in hs2 worker client; do
  ca=worker-ca
  if [[ $peer == hs2 ]]; then ca=hs2-ca; fi
  if [[ $peer == client ]]; then
    echo 'extendedKeyUsage=clientAuth' > ext
  else
    printf 'extendedKeyUsage=serverAuth\nsubjectAltName=IP:127.0.0.1,DNS:localhost\n' > ext
  fi
  echo 'basicConstraints=critical,CA:FALSE' >> ext
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$peer-44" \
    -keyout "$peer.key" -out "$peer.csr" 2>/dev/null
  openssl x509 -req -days 1 -in "$peer.csr" -CA "$ca.crt" -CAkey "$ca.key" \
    -CAcreateserial -extfile ext -out "$peer.crt"
done
openssl verify -verify_ip 127.0.0.1 -purpose sslserver -CAfile worker-ca.crt worker.crt
openssl verify -purpose sslclient -CAfile worker-ca.crt client.crt
openssl verify -verify_ip 127.0.0.1 -purpose sslserver -CAfile hs2-ca.crt hs2.crt
cd ..
"$HOME/venv/bin/python" -B -u "$here/verify.py" &
client=$!
peak=0
while kill -0 "$client" 2>/dev/null; do
  rss=$(ps -e -o rss= | awk '{s+=$1} END{print s}')
  if (( rss > peak )); then peak=$rss; fi
  if (( peak > 2800000 )); then echo "RSS exceeded limit"; exit 2; fi
  sleep .5
done
rc=0
wait "$client" || rc=$?
echo "sampled namespace peak KiB=$peak, verifier exit=$rc"
sha256sum -c --quiet hashes
echo "source hashes unchanged"
date -u
exit "$rc"
LAB
NS
