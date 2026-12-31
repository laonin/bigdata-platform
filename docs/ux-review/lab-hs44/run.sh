#!/bin/bash
# From the worktree root, as the unprivileged lab account.
set -euo pipefail
umask 077
ulimit -c 0
test "$(id -u)" -ne 0
export R="$PWD" here="$PWD/docs/ux-review/lab-hs44" RUNNER="$PWD/offline-backfill-runner"
test -f "$RUNNER/worker_server.py"
export HOME=/home/bdp/bdp-lab-hs44
mkdir "$HOME"
trap 'cd /home/bdp && test "$(realpath bdp-lab-hs44)" = /home/bdp/bdp-lab-hs44 && rm -r --one-file-system -- /home/bdp/bdp-lab-hs44' EXIT
cd "$HOME"
mkdir tmp jars
export TMPDIR="$HOME/tmp"
python3 -m venv --without-pip venv
PIP_CONFIG_FILE=/dev/null pip3 --python "$PWD/venv/bin/python" --disable-pip-version-check install --index-url https://pypi.org/simple --no-cache-dir -q -r "$RUNNER/requirements-offline.txt"
cp /opt/tools/spark-3.2.4-bin-hadoop3.2/jars/*.jar jars/
bash "$here/isolated.sh"
