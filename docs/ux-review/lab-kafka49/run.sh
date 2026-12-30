#!/bin/bash
# Launch at the worktree root as the regular WSL account.
set -euo pipefail
umask 077
ulimit -c 0
[[ $(id -un) == qilin ]]
R="$PWD"
here="$R/docs/ux-review/lab-kafka49"
home=$(mktemp -d /home/qilin/bdp-lab-kafka49.XXXXXXXX)
echo "temporary root $home"
trap 'cd /home/qilin && [[ $(realpath "$home") == /home/qilin/bdp-lab-kafka49.???????? ]] && rm -r --one-file-system -- "$home" && echo "temporary root removed"' EXIT
cd "$home"
mkdir keys tmp classes lib
# Check only aggregate startup age. Avoid a simultaneous burst of JVM launches.
for n in {1..45}; do
  if ! ps -C java -o etimes= 2>/dev/null | awk '$1<35 {recent=1} END {exit !recent}'; then break; fi
  if (( n == 45 )); then echo 'recent JVM startup, deferred'; exit 1; fi
  sleep 2
done
env -i HOME="$home" PATH=/usr/lib/jvm/java-17-openjdk-amd64/bin:/usr/bin:/bin LANG=C.UTF-8 \
  TMPDIR="$home/tmp" R="$R" here="$here" LAB_K49=1 COLUMNS=120 LINES=40 \
  M=/mnt/d/service/maven/repo K=/home/qilin/bigdata/kafka_2.13-4.4.0/libs \
  F=/home/qilin/bigdata/flink-2.3.1/lib MODE="${1:-explorer}" \
  nice -n 12 taskset -c 13 timeout -k 5 260 unshare -Urnmpf --mount-proc --kill-child bash -eu <<'NS'
ip link set lo up
mount --bind "$PWD/tmp" /tmp
mount -t tmpfs -o nodev,nosuid,noexec,mode=700,size=8m tmpfs "$PWD/keys"
exec setpriv --no-new-privs --inh-caps=-all --ambient-caps=-all --bounding-set=-all bash "$here/test.sh"
NS
