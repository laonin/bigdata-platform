#!/usr/bin/env bash
# Run only as an ordinary WSL user with the R57 binary distribution. No existing FE/BE.
set -euo pipefail
umask 077
ulimit -c 0
here=$(cd "$(dirname "$0")" && pwd -P)
dist="$HOME/bigdata/apache-doris-4.2.0-bin-x64"
[[ $UID != 0 && -x "$dist/be/lib/doris_be" ]]
run=$(mktemp -d "$HOME"/r73-fx.XXXXXXXX)
trap 'cd / && [[ $(realpath "$run") == "$HOME"/r73-fx.???????? ]] && rm -r --one-file-system -- "$run" && echo "removed private lab"' EXIT
cd "$run"
mkdir -p tmp {fe,be}/{conf,log,lib,bin,plugins} fe/{meta,webroot} be/{storage,www}
cp "$dist"/fe/bin/start_fe.sh fe/bin/
cp "$dist"/be/bin/start_be.sh be/bin/
cp "$here"/../../../platform-feature-center/target/r73-*.json .
if [[ ${1:-} == --before ]]; then
  mkdir before
  cp "$here"/../../../target/red/r73-*.json before/
fi
cp "$here"/check.py .
env -i PATH=/usr/bin:/bin HOME="$run" TMPDIR="$run/tmp" JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 \
  dist="$dist" nice -n 15 taskset -c 2,3 timeout -k 5 180 \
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
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:-UsePerfData -Duser.home=$PWD -Djava.io.tmpdir=/tmp"
cat >fe/conf/fe.conf <<EOF
meta_dir = $PWD/fe/meta
priority_networks = 10.229.0.0/24
query_port = 32730
edit_log_port = 32731
http_port = 32732
rpc_port = 32733
arrow_flight_sql_port = 32735
JAVA_OPTS_FOR_JDK_17="-Xms128m -Xmx768m -Xss768k -XX:MaxDirectMemorySize=160m -XX:ReservedCodeCacheSize=96m -XX:+UseSerialGC"
EOF
cat >be/conf/be.conf <<EOF
priority_networks = 10.229.0.0/24
be_port = 32740
heartbeat_service_port = 32741
brpc_port = 32742
webserver_port = 32743
arrow_flight_sql_port = 32745
storage_root_path = $PWD/be/storage
num_cores = 2
SKIP_CHECK_ULIMIT=true
mem_limit = 1856M
JAVA_OPTS_FOR_JDK_17="-Xmx192m -Xms32m -XX:+UseSerialGC"
EOF
(cd fe && exec bash bin/start_fe.sh) >fe-start.log 2>&1 &
python3 -IBu check.py &
client=$!
while kill -0 "$client" 2>/dev/null; do
  rss=$(COLUMNS=120 LINES=30 ps -e -o rss= | awk '{a+=$1} END{print a}')
  if ((rss>2840000)); then echo "RSS guard $rss KiB"; exit 3; fi
  if [[ -f launch-be && ! -f launched ]]; then
    touch launched
    (cd be && exec bash bin/start_be.sh) >be-start.log 2>&1 &
  fi
  sleep 0.5
done
wait "$client"
LAB
NS
