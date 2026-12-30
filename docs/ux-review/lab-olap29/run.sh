#!/usr/bin/env bash
# Ubuntu 24.04, Java 17. See README.md for the two pinned Python dependencies.
set -euo pipefail
umask 077
ulimit -c 0
case "${1:-}" in
  doris) dist="$HOME/bigdata/apache-doris-4.2.0-bin-x64"; base=32900 ;;
  starrocks) dist="$HOME/starrocks/StarRocks-4.1.2-ubuntu-amd64"; base=33900 ;;
  *) echo 'Expected doris or starrocks' >&2; exit 2 ;;
esac
here=$(cd "$(dirname "$0")" && pwd -P)
lab="$HOME/bdp-lab-olap29"
[[ $UID != 0 && ! -L $lab ]]
case "${2:-cli}" in
  cli) [[ -d $lab/pins ]]; python=python3 ;;
  dispatch|fx) python="$lab/venv/bin/python"; [[ -x $python ]] ;;
  *) echo 'Expected cli, dispatch or fx' >&2; exit 2 ;;
esac
run=$(mktemp -d "$lab/$1.XXXXXXXX")
trap 'cd "$lab" && [[ $(realpath "$run") == "$lab"/"$1".???????? ]] && rm -r --one-file-system -- "$run" && test ! -e "$run" && echo "private OLAP run removed"' EXIT
cd "$run"
if [[ ${2:-cli} == fx ]]; then
  bash "$here/../lab-lookup52/run.sh" --export > fx-export.txt
  [[ $(grep -c '^FX56 ' fx-export.txt) == 6 ]]
fi
mkdir -p tmp {fe,be}/{conf,log,lib,bin,plugins} fe/{meta,webroot} be/{storage,www}
cp "$dist"/fe/bin/start_fe.sh fe/bin/
cp "$dist"/be/bin/start_be.sh be/bin/
if [[ $1 == starrocks ]]; then
  cp "$dist"/fe/bin/common.sh fe/bin/
  cp "$dist"/fe/conf/udf_security.policy fe/conf/
  cp "$dist"/be/bin/{common.sh,start_backend.sh} be/bin/
fi

# Network setup and read-only mounts belong exclusively to these namespaces.
env -i PATH=/usr/bin:/bin HOME="$run" TMPDIR="$run/tmp" JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
  PYTHONDONTWRITEBYTECODE=1 PYTHONPATH="$here/../../../offline-backfill-runner" \
  mode="${2:-cli}" python="$python" \
  engine="$1" base="$base" dist="$dist" here="$here" \
  nice -n 15 taskset -c 2,3 timeout -k 5 180 \
  unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash -eu <<'NS'
mount --bind "$PWD/tmp" /tmp
for path in fe/lib fe/webroot be/lib be/www; do
  mount -o bind,ro "$dist/$path" "$path"
done
ip link set lo up
ip link add lab0 type dummy
ip link set lab0 up
ip addr add 10.229.0.1/24 dev lab0
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu <<'LAB'
[[ $$ == 1 && $UID != 0 && -z "$(ip route show default)" ]]
grep -q '^CapEff:.*0000000000000000$' /proc/self/status
ulimit -Sn 65536
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:-UsePerfData -Duser.home=$PWD -Djava.io.tmpdir=$PWD/tmp"
openssl rand -hex 22 > pass
openssl req -x509 -newkey rsa:2048 -nodes -keyout ca.key -out ca.crt -subj /CN=olap29-ca -days 2 2>/dev/null
openssl req -newkey rsa:2048 -nodes -keyout fe.key -out fe.csr -subj /CN=olap29 -addext 'subjectAltName=IP:127.0.0.1,IP:10.229.0.1' 2>/dev/null
openssl x509 -req -in fe.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days 1 -copy_extensions copy -out fe.crt
openssl pkcs12 -export -name fe -inkey fe.key -in fe.crt -certfile ca.crt -out server.p12 -passout file:pass
keytool -importcert -alias olap29 -file ca.crt -keystore trust.p12 -storetype PKCS12 -storepass:file pass -noprompt
openssl verify -verify_ip 127.0.0.1 -CAfile ca.crt fe.crt
pass=$(cat pass)
opts="-Xms128m -Xmx768m -Xss768k -XX:MaxDirectMemorySize=160m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
cat >fe/conf/fe.conf <<EOF
meta_dir = $PWD/fe/meta
priority_networks = 10.229.0.0/24
query_port = $base
edit_log_port = $((base+1))
http_port = $((base+2))
rpc_port = $((base+3))
https_port = $((base+4))
EOF
cat >be/conf/be.conf <<EOF
priority_networks = 10.229.0.0/24
be_port = $((base+10))
heartbeat_service_port = $((base+11))
brpc_port = $((base+12))
webserver_port = $((base+13))
storage_root_path = $PWD/be/storage
num_cores = 2
EOF
if [[ $engine == doris ]]; then
  cat >>fe/conf/fe.conf <<EOF
JAVA_OPTS_FOR_JDK_17="$opts"
enable_ssl = true
ssl_trust_store_type = PKCS12
mysql_ssl_default_ca_certificate = $PWD/trust.p12
mysql_ssl_default_server_certificate = $PWD/server.p12
mysql_ssl_default_ca_certificate_password = $pass
mysql_ssl_default_server_certificate_password = $pass
arrow_flight_sql_port = $((base+5))
EOF
  # Only skips vendor host resource preflight. No kernel or TLS setting changes.
  cat >>be/conf/be.conf <<EOF
SKIP_CHECK_ULIMIT=true
mem_limit = 1856M
JAVA_OPTS_FOR_JDK_17="-Xmx192m -Xms32m -XX:+UseSerialGC"
arrow_flight_sql_port = $((base+15))
EOF
else
  cat >>fe/conf/fe.conf <<EOF
JAVA_OPTS="$opts -Djava.security.policy=$PWD/fe/conf/udf_security.policy --add-opens=java.base/java.lang=ALL-UNNAMED --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/java.util=ALL-UNNAMED"
ssl_keystore_location = $PWD/server.p12
ssl_keystore_password = $pass
ssl_key_password = $pass
ssl_truststore_location = $PWD/trust.p12
ssl_truststore_password = $pass
ssl_force_secure_transport = true
arrow_flight_port = $((base+5))
cloud_native_meta_port = $((base+6))
EOF
  cat >>be/conf/be.conf <<EOF
JAVA_OPTS="-Xmx192m -Xms32m -XX:+UseSerialGC"
mem_limit = 1568M
starlet_port = $((base+14))
arrow_flight_port = $((base+15))
EOF
fi
# PID 1 exiting tears down the private process tree, including on a failed check.
(cd fe && exec bash bin/start_fe.sh) >fe-start.log 2>&1 &
if [[ $mode == cli ]]; then export PYTHONPATH="$HOME/../pins:$PYTHONPATH"; fi
"$python" -B -u "$here/check.py" &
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
wait "$client"
LAB
NS
