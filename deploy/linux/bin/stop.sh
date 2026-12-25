#!/bin/sh
# ==============================================================================
# BDP Linux Distribution Stop Script (deploy/linux/bin/stop.sh)
# Usage: stop.sh [server|worker|all]
# ==============================================================================
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BDP_HOME=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
RUN_DIR="${BDP_RUN_DIR:-$BDP_HOME/run}"
TARGET="${1:-all}"

stop_component() {
    comp_name="$1"
    pid_file="$2"

    if [ ! -f "$pid_file" ]; then
        echo "[INFO] $comp_name is not running (no PID file)."
        return 0
    fi

    pid=$(cat "$pid_file" 2>/dev/null || true)
    if [ -z "$pid" ] || ! kill -0 "$pid" 2>/dev/null; then
        rm -f "$pid_file"
        echo "[INFO] $comp_name is already stopped (cleaned stale PID file)."
        return 0
    fi

    echo "[INFO] Stopping $comp_name (PID $pid)..."
    kill -TERM "$pid" 2>/dev/null || true

    waited=0
    while kill -0 "$pid" 2>/dev/null && [ "$waited" -lt 20 ]; do
        sleep 1
        waited=$((waited + 1))
    done

    if kill -0 "$pid" 2>/dev/null; then
        echo "[WARN] $comp_name did not exit within 20s; sending SIGKILL to PID $pid."
        kill -KILL "$pid" 2>/dev/null || true
    fi

    rm -f "$pid_file"
    echo "[OK] Stopped $comp_name."
}

case "$TARGET" in
    server)
        stop_component "bdp-server" "$RUN_DIR/bdp-server.pid"
        ;;
    worker)
        stop_component "bdp-backfill-worker" "$RUN_DIR/bdp-worker.pid"
        ;;
    all)
        stop_component "bdp-server" "$RUN_DIR/bdp-server.pid"
        stop_component "bdp-backfill-worker" "$RUN_DIR/bdp-worker.pid"
        ;;
    *)
        echo "Usage: $0 [server|worker|all]" >&2
        exit 1
        ;;
esac
