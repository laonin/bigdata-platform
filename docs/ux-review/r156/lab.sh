#!/bin/bash
set -euo pipefail
umask 077
ulimit -c 0
[[ $UID != 0 && -f platform-data-explorer/pom.xml && -d target ]]
R=$PWD
E=$(cd "$(dirname "$0")" && pwd -P)
W=$(mktemp -d "$R/target/e-lab.XXXXXXXX")
trap 'rmdir "$W" && echo "private mountpoint removed"' EXIT
export R E W
export M=/mnt/d/service/maven/repo H=/home/qilin/bigdata/hbase-3.0.1
export COLUMNS=120 LINES=40
nice -n 15 taskset -c 2,3 timeout -k 5 260 unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash -eu <<'NS'
ip link set lo up
mount -t tmpfs -o size=700m,mode=700,nodev,nosuid,uid=$(id -u) tmpfs "$W"
cd "$W"
mkdir tmp lab classes server conf deps keys lib
mount --bind "$W/tmp" /tmp
export HOME="$W" TMPDIR="$W/tmp" here="$W/lab" mode=all
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash -eu <<'INNER'
[[ $$ == 1 && $UID != 0 && $(ip -o link|wc -l) == 1 && -z $(ip route show default) && -z $(ss -Hltn) ]]
export JAVA_TOOL_OPTIONS="-XX:ActiveProcessorCount=2 -XX:-UsePerfData -XX:+UseSerialGC -Duser.home=$PWD -Djava.io.tmpdir=$PWD/tmp -Djava.net.preferIPv4Stack=true"
python3 -I -B "$E/prepare.py"
exec bash "$PWD/execute.sh"
INNER
NS
