#!/bin/bash
# From the worktree root, as the unprivileged lab account.
set -euo pipefail
umask 077
ulimit -c 0
test "$(id -un)" = qilin
export R="$PWD" here="$PWD/docs/ux-review/lab-hs45" RUNNER="$PWD/offline-backfill-runner"
test -f "$RUNNER/worker_server.py"
export HOME=/home/qilin/bdp-lab-hs45
mkdir "$HOME"
trap 'cd /home/qilin && test "$(realpath bdp-lab-hs45)" = /home/qilin/bdp-lab-hs45 && rm -r --one-file-system -- /home/qilin/bdp-lab-hs45' EXIT
cd "$HOME"
mkdir tmp jars
export TMPDIR="$HOME/tmp"
python3 -m venv --without-pip venv
PIP_CONFIG_FILE=/dev/null pip3 --python "$PWD/venv/bin/python" --disable-pip-version-check install --index-url https://pypi.org/simple --no-cache-dir -q -r "$RUNNER/requirements-offline.txt"
cp /mnt/d/service/spark-3.2.4-bin-hadoop3.2/jars/*.jar jars/
bash "$here/isolated.sh" "${1:-scheduler}"
