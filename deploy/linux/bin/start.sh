#!/bin/sh
# ==============================================================================
# BDP Linux Distribution Start Script (deploy/linux/bin/start.sh)
# Supports starting isolated components: server | worker | all
# Enforces strict environment isolation so BDP_MASTER_KEY never leaks to worker.
# ==============================================================================
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
BDP_HOME=$(CDPATH= cd -- "$SCRIPT_DIR/.." && pwd)
RUN_DIR="${BDP_RUN_DIR:-$BDP_HOME/run}"
LOG_DIR="${BDP_LOG_DIR:-$BDP_HOME/logs}"

mkdir -p "$RUN_DIR" "$LOG_DIR" "$BDP_HOME/work"

TARGET="${1:-all}"

is_pid_running() {
    pid_file="$1"
    if [ -f "$pid_file" ]; then
        pid=$(cat "$pid_file" 2>/dev/null || true)
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            return 0
        fi
    fi
    return 1
}

start_server() {
    server_pid_file="$RUN_DIR/bdp-server.pid"
    if is_pid_running "$server_pid_file"; then
        echo "[INFO] bdp-server is already running (PID $(cat "$server_pid_file"))."
        return 0
    fi

    server_env="$BDP_HOME/conf/bdp-platform.env"
    if [ ! -f "$server_env" ]; then
        echo "[ERROR] Missing server config: $server_env (copy from bdp-platform.env.example)." >&2
        exit 1
    fi

    server_jar=$(find "$BDP_HOME/lib" -maxdepth 1 -type f -name 'platform-server*.jar' | head -n 1)
    if [ -z "$server_jar" ]; then
        echo "[ERROR] platform-server JAR not found in $BDP_HOME/lib" >&2
        exit 1
    fi

    (
        set -a
        # shellcheck disable=SC1090
        . "$server_env"
        set +a
        export BDP_HOME
        JAVA_BIN="${JAVA_HOME:+$JAVA_HOME/bin/}java"
        JAVA_OPTS="${JAVA_OPTS:--Xms512m -Xmx2048m -Dfile.encoding=UTF-8}"
        # shellcheck disable=SC2086
        nohup "$JAVA_BIN" $JAVA_OPTS -jar "$server_jar" >>"$LOG_DIR/bdp-server.out" 2>&1 &
        echo $! >"$server_pid_file"
    )
    echo "[OK] Started bdp-server (PID $(cat "$server_pid_file"))."
}

start_worker() {
    worker_pid_file="$RUN_DIR/bdp-worker.pid"
    if is_pid_running "$worker_pid_file"; then
        echo "[INFO] bdp-backfill-worker is already running (PID $(cat "$worker_pid_file"))."
        return 0
    fi

    worker_env="$BDP_HOME/conf/bdp-worker.env"
    if [ ! -f "$worker_env" ]; then
        echo "[ERROR] Missing worker config: $worker_env (copy from bdp-worker.env.example)." >&2
        exit 1
    fi

    worker_script="$BDP_HOME/runner/worker_server.py"
    if [ ! -f "$worker_script" ]; then
        echo "[ERROR] worker_server.py not found at $worker_script" >&2
        exit 1
    fi

    (
        # Explicitly scrub control-plane secrets from parent shell before loading worker env
        unset BDP_MASTER_KEY BDP_MYSQL_PASSWORD BDP_MYSQL_ROOT_PASSWORD BDP_ADMIN_PASSWORD
        set -a
        # shellcheck disable=SC1090
        . "$worker_env"
        set +a

        if [ -n "${BDP_MASTER_KEY:-}" ] || [ -n "${BDP_MYSQL_PASSWORD:-}" ]; then
            echo "[ERROR] Security violation: BDP_MASTER_KEY or BDP_MYSQL_PASSWORD must NEVER be set in bdp-worker.env!" >&2
            exit 1
        fi

        PYTHON_BIN="${BDP_PYTHON_EXE:-python3}"
        BIND_HOST="${BDP_WORKER_BIND_HOST:-127.0.0.1}"
        BIND_PORT="${BDP_WORKER_PORT:-8443}"

        set -- "$PYTHON_BIN" "$worker_script" \
            --require-tls \
            --host "$BIND_HOST" \
            --port "$BIND_PORT" \
            --tls-cert "${BDP_WORKER_TLS_CERT:?BDP_WORKER_TLS_CERT is required}" \
            --tls-key "${BDP_WORKER_TLS_KEY:?BDP_WORKER_TLS_KEY is required}"

        if [ -n "${BDP_WORKER_TLS_CLIENT_CA:-}" ]; then
            set -- "$@" --tls-client-ca "$BDP_WORKER_TLS_CLIENT_CA"
        fi

        nohup "$@" >>"$LOG_DIR/bdp-worker.out" 2>&1 &
        echo $! >"$worker_pid_file"
    )
    echo "[OK] Started bdp-backfill-worker (PID $(cat "$worker_pid_file"))."
}

case "$TARGET" in
    server)
        start_server
        ;;
    worker)
        start_worker
        ;;
    all)
        start_worker
        start_server
        ;;
    *)
        echo "Usage: $0 [server|worker|all]" >&2
        exit 1
        ;;
esac
