#!/usr/bin/env bash
# WSL Ubuntu 24.04. See README.md for the private Python environment.
set -euo pipefail
umask 077
ulimit -c 0
here=$(cd "$(dirname "$0")" && pwd -P)
R=$(cd "$here/../../.." && pwd -P)
lab=${OLAP_LAB:-/home/qilin/bdp-lab-olap41}
engine=${1:-doris}
case "$engine" in
  doris) dist=/home/qilin/bigdata/apache-doris-4.2.0-bin-x64 ;;
  starrocks) dist=/home/qilin/starrocks/StarRocks-4.1.2-ubuntu-amd64 ;;
  *) echo "Use doris or starrocks" >&2; exit 2 ;;
esac
[[ $lab == /home/qilin/bdp-lab-olap41 || $lab =~ ^/home/qilin/bdp-olap62\.[a-zA-Z0-9_-]+$ ]]
[[ $(id -un) == qilin && $(realpath "$lab") == "$lab" && -O $lab && -x $lab/venv/bin/python ]]
run=$(mktemp -d "$lab/run.XXXXXXXX")
trap 'cd "$lab" && [[ $(realpath "$run") == "$lab"/run.* ]] && rm -r --one-file-system -- "$run"' EXIT
cd "$run"
mkdir -p tmp classes keys {fe,be}/{conf,log,lib,bin,plugins} fe/{meta,webroot} be/{storage,www}
cp "$dist/fe/bin/start_fe.sh" fe/bin/
cp "$dist/be/bin/start_be.sh" be/bin/
if [[ $engine == starrocks ]]; then
  cp "$dist/fe/bin/common.sh" fe/bin/
  cp "$dist/be/bin/"{common.sh,start_backend.sh} be/bin/
fi
env -i PATH=/usr/bin:/bin LANG=C.UTF-8 HOME="$run" TMPDIR="$run/tmp" \
  JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 M=/mnt/d/service/maven/repo \
  PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$R/offline-backfill-runner" \
  R="$R" here="$here" engine="$engine" dist="$dist" python="$lab/venv/bin/python" \
  nice -n 15 taskset -c 2,3 timeout -k 5 225 \
  unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash -eu <<'NS'
mount --bind "$PWD/tmp" /tmp
for path in keys fe/conf; do
  mount -t tmpfs -o nodev,nosuid,noexec,mode=700,size=8m tmpfs "$path"
done
for path in fe/lib fe/webroot be/lib be/www; do
  mount -o bind,ro "$dist/$path" "$path"
done
ip link set lo up
ip link add lab0 type dummy
ip link set lab0 up
ip addr add 10.241.0.1/24 dev lab0
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu <<'LAB'
[[ $$ == 1 && $UID != 0 && -z "$(ip route show default)" && $(ip -o link | wc -l) == 2 ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ip -br addr
grep -E '^(Uid|CapEff|Cpus_allowed_list):' /proc/self/status
ulimit -Sn 65536
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:-UsePerfData -Duser.home=$PWD -Djava.io.tmpdir=$PWD/tmp"
# Build only the scheduler and gateway source closure. Do not invoke Maven or write target/.
cp41="$PWD/classes"
for a in context beans core jcl aop expression jdbc tx; do
  cp41="$cp41:$M/org/springframework/spring-$a/6.1.14/spring-$a-6.1.14.jar"
done
for a in annotations core databind; do
  cp41="$cp41:$M/com/fasterxml/jackson/core/jackson-$a/2.17.2/jackson-$a-2.17.2.jar"
done
for a in observation commons; do
  cp41="$cp41:$M/io/micrometer/micrometer-$a/1.13.6/micrometer-$a-1.13.6.jar"
done
for jar in \
  org/springframework/boot/spring-boot/3.3.5/spring-boot-3.3.5.jar \
  org/springframework/boot/spring-boot-autoconfigure/3.3.5/spring-boot-autoconfigure-3.3.5.jar \
  org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar \
  org/slf4j/slf4j-simple/2.0.16/slf4j-simple-2.0.16.jar \
  com/github/jsqlparser/jsqlparser/4.9/jsqlparser-4.9.jar \
  com/h2database/h2/2.2.224/h2-2.2.224.jar; do
  [[ -f $M/$jar ]] || { echo "missing $jar"; exit 1; }
  cp41="$cp41:$M/$jar"
done
export CP41="$cp41"
sources=(
  "$R"/platform-server/src/main/java/com/bdp/server/config/OfflineWorkerConfiguration.java
  "$R"/platform-offline-scheduler/src/main/java/com/bdp/offline/{WorkerGateway,Tasks,OfflineAccess,TaskStore,TaskGraph,TaskService,SourceCatalog,SchedulerMaster,SlotPlanner,RunStore,RunTelemetry,DispatchLedger,BatchService,BaseTableProbe,TableReadiness}.java
  "$R"/platform-offline-scheduler/src/main/java/com/bdp/offline/{engine,lineage}/*.java
  "$R"/platform-common/src/main/java/com/bdp/common/exception/BdpException.java
  "$R"/platform-cluster/src/main/java/com/bdp/cluster/connectivity/PemSslContextHelper.java
  "$R"/platform-feature-center/src/main/java/com/bdp/feature/service/{IsolatedWorkerBackfillExecutor,BackfillExecutor,FeatureActorContext,ScriptAuthorization,ScriptDigestHelper}.java
)
export V6="$R/platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"
tracked=("$V6" "${sources[@]}" "$PYTHONPATH"/{worker_server,offline_dispatch,offline_process,offline_executor,offline_sql,backfill_runner}.py "$here"/{Gateway41.java,run.sh,verify.py})
sha256sum "${tracked[@]}" > hashes
awk -F/ '{print substr($0,1,64),$NF}' hashes
javac -J-Xmx192m -J-XX:+UseSerialGC --release 17 -encoding UTF-8 -proc:none \
  -cp "$cp41" -d classes "${sources[@]}" "$here/Gateway41.java"
sha256sum -c --quiet hashes
echo "compiled ${#sources[@]} production sources and Gateway41"

# Only private tmpfs files hold key material and the protected SQL source.
cd keys
for ca in fe-ca worker-ca; do
  openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$ca-41" \
    -addext basicConstraints=critical,CA:TRUE -keyout "$ca.key" -out "$ca.crt" 2>/dev/null
done
for peer in fe worker client; do
  ca=worker-ca
  if [[ $peer == fe ]]; then ca=fe-ca; fi
  if [[ $peer == client ]]; then
    echo 'extendedKeyUsage=clientAuth' > ext
  else
    printf 'extendedKeyUsage=serverAuth\nsubjectAltName=IP:127.0.0.1\n' > ext
  fi
  echo 'basicConstraints=critical,CA:FALSE' >> ext
  openssl req -newkey rsa:2048 -nodes -subj "/CN=$peer-41" \
    -keyout "$peer.key" -out "$peer.csr" 2>/dev/null
  openssl x509 -req -days 1 -in "$peer.csr" -CA "$ca.crt" -CAkey "$ca.key" \
    -CAcreateserial -extfile ext -out "$peer.crt"
done
openssl verify -verify_ip 127.0.0.1 -purpose sslserver -CAfile worker-ca.crt worker.crt
openssl verify -purpose sslclient -CAfile worker-ca.crt client.crt
openssl verify -verify_ip 127.0.0.1 -purpose sslserver -CAfile fe-ca.crt fe.crt
openssl rand -hex 24 > pass
openssl pkcs12 -export -name fe -inkey fe.key -in fe.crt -certfile fe-ca.crt \
  -out server.p12 -passout file:pass
keytool -importcert -alias lab41 -file fe-ca.crt -keystore trust.p12 \
  -storetype PKCS12 -storepass:file pass -noprompt
pass=$(cat pass)
cd ..
if [[ $engine == doris ]]; then
cat >fe/conf/fe.conf <<EOF
JAVA_OPTS_FOR_JDK_17="-Xms128m -Xmx768m -Xss768k -XX:MaxDirectMemorySize=160m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
meta_dir = $PWD/fe/meta
priority_networks = 10.241.0.0/24
query_port = 34100
edit_log_port = 34101
http_port = 34102
rpc_port = 34103
https_port = 34104
arrow_flight_sql_port = 34105
enable_ssl = true
ssl_trust_store_type = PKCS12
mysql_ssl_default_ca_certificate = $PWD/keys/trust.p12
mysql_ssl_default_server_certificate = $PWD/keys/server.p12
mysql_ssl_default_ca_certificate_password = $pass
mysql_ssl_default_server_certificate_password = $pass
EOF
unset pass
# Same resource-only preflight exception as the earlier isolated lab.
cat >be/conf/be.conf <<EOF
SKIP_CHECK_ULIMIT=true
priority_networks = 10.241.0.0/24
be_port = 34110
heartbeat_service_port = 34111
brpc_port = 34112
webserver_port = 34113
arrow_flight_sql_port = 34115
storage_root_path = $PWD/be/storage
num_cores = 2
mem_limit = 1856M
JAVA_OPTS_FOR_JDK_17="-Xmx192m -Xms32m -XX:+UseSerialGC"
EOF
else
cp "$dist/fe/conf/udf_security.policy" fe/conf/
cat >fe/conf/fe.conf <<EOF
JAVA_OPTS="-Xms128m -Xmx768m -Xss768k -XX:MaxDirectMemorySize=160m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError -Djava.security.policy=$PWD/fe/conf/udf_security.policy --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED"
meta_dir = $PWD/fe/meta
priority_networks = 10.241.0.0/24
query_port = 34100
edit_log_port = 34101
http_port = 34102
rpc_port = 34103
https_port = 34104
arrow_flight_port = 34105
cloud_native_meta_port = 34106
ssl_keystore_location = $PWD/keys/server.p12
ssl_keystore_password = $pass
ssl_key_password = $pass
ssl_truststore_location = $PWD/keys/trust.p12
ssl_truststore_password = $pass
ssl_force_secure_transport = true
EOF
unset pass
cat >be/conf/be.conf <<EOF
priority_networks = 10.241.0.0/24
be_port = 34110
heartbeat_service_port = 34111
brpc_port = 34112
webserver_port = 34113
storage_root_path = $PWD/be/storage
num_cores = 2
JAVA_OPTS="-Xmx192m -Xms32m -XX:+UseSerialGC"
mem_limit = 1568M
starlet_port = 34114
arrow_flight_port = 34115
EOF
fi

(cd fe && exec bash bin/start_fe.sh) >fe-start.log 2>&1 &
LAB41=1 "$python" -B -u "$here/verify.py" &
client=$!
peak=0
while kill -0 "$client" 2>/dev/null; do
  rss=$(ps -e -o rss= 2>/dev/null | awk '{a+=$1} END{print a}')
  if ((rss>peak)); then peak=$rss; fi
  if ((rss>2840000)); then echo "RSS guard $rss KiB"; exit 3; fi
  if [[ -f launch-be ]]; then
    mv launch-be launched
    (cd be && exec bash bin/start_be.sh) >be-start.log 2>&1 &
  fi
  sleep 0.5
done
echo "Peak sampled RSS $peak KiB"
rc=0
wait "$client" || rc=$?
sha256sum -c --quiet hashes
echo "source hashes unchanged"
exit "$rc"
LAB
NS
