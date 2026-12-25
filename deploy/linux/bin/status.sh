#!/bin/sh
# ==============================================================================
# BDP Linux Distribution Status Script (deploy/linux/bin/status.sh)
# Usage: status.sh [server|worker|all]
# ==============================================================================
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BDP_HOME=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
RUN_DIR="${BDP_RUN_DIR:-$BDP_HOME/run}"
TARGET="${1:-all}"

check_component() {
    comp_name="$1"
    pid_file="$2"

    if [ -f "$pid_file" ]; then
        pid=$(cat "$pid_file" 2>/dev/null || true)
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            echo "[RUNNING] $comp_name (PID $pid)"
            return 0
        fi
        echo "[STOPPED] $comp_name (stale PID file: $pid_file)"
        return 1
    fi

    echo "[STOPPED] $comp_name"
    return 1
}

rc=0
case "$TARGET" in
    server)
        check_component "bdp-server" "$RUN_DIR/bdp-server.pid" || rc=1
        ;;
    worker)
        check_component "bdp-backfill-worker" "$RUN_DIR/bdp-worker.pid" || rc=1
        ;;
    all)
        check_component "bdp-server" "$RUN_DIR/bdp-server.pid" || rc=1
        check_component "bdp-backfill-worker" "$RUN_DIR/bdp-worker.pid" || rc=1
        ;;
    *)
        echo "Usage: $0 [server|worker|all]" >&2
        exit 2
        ;;
esac

exit "$rc"
