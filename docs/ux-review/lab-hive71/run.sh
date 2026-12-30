#!/bin/bash
# Use from this worktree's root. fetch is the only step that can download packages.
set -euo pipefail
umask 077
ulimit -c 0
[[ $UID != 0 && $(id -un) == qilin && $PWD == */bdp-r71-hive ]]
[[ $# == 1 && ( $1 == fetch || $1 == run ) ]]
export ROOT=/home/qilin/bigdata/lab-hive71
export L="$PWD/docs/ux-review/lab-hive71" W="$PWD/offline-backfill-runner"
[[ -f $W/worker_server.py && -f $L/packages.lock ]]
taskset -pc 12,13 $$ >/dev/null
renice 14 -p $$ >/dev/null
if [[ ! -e $ROOT ]]; then mkdir -m 700 "$ROOT"; fi
[[ $(realpath "$ROOT") == "$ROOT" && -O $ROOT && $(stat -c %a "$ROOT") == 700 ]]
cd "$ROOT"
export HOME
HOME=$(mktemp -d "$ROOT/run.XXXXXXXX")
cleanup() {
    cd "$ROOT"
    [[ $HOME == "$ROOT"/run.???????? && $(realpath "$HOME") == "$HOME" ]] || exit 1
    rm -r --one-file-system -- "$HOME"
    test ! -e "$HOME"
    echo "Removed private run directory"
}
trap cleanup EXIT
while read -r hash name url; do
    [[ $name =~ ^[a-zA-Z0-9_.+-]+$ && $url == https://* && ! -L $name ]]
    case ${#hash} in
        64) digest=sha256sum ;;
        128) digest=sha512sum ;;
        *) exit 1 ;;
    esac
    if [[ ! -f $name && $1 == fetch ]]; then
        echo "Downloading $name"
        curl -q --proto '=https' --proto-redir '=https' -fsSL --retry 2 --max-time 900 \
            --speed-limit 5000 --speed-time 40 -o "$HOME/$name" "$url"
        echo "$hash  $HOME/$name" | "$digest" -c --quiet -
        mv -n -- "$HOME/$name" "$name"
    fi
    echo "$hash  $name" | "$digest" -c -
done < "$L/packages.lock"
if [[ $1 == fetch ]]; then exit 0; fi

cd "$HOME"
mkdir keys tmp state classes warehouse
sha256sum "$W"/{backfill_runner,worker_server,offline_dispatch,offline_executor,offline_process,offline_sql}.py > inputs
timeout -k 6 360 unshare --map-current-user --keep-caps -nmpf --mount-proc --kill-child bash "$L/isolated.sh"
sha256sum -c --quiet inputs
echo "Worker input hashes unchanged"
