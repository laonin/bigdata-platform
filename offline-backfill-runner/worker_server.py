#!/usr/bin/env python3
"""
BDP Isolated Offline Backfill Worker Server (offline-backfill-runner/worker_server.py)

Standalone HTTPS/mTLS task execution worker for ISOLATED_WORKER backfill mode:
- Enforces TLS 1.2+ by default (refuses plaintext HTTP startup unless BOTH
  --allow-insecure-dev-http is passed AND BDP_SECURITY_DEV_MODE=true).
- Enforces mTLS (ssl.CERT_REQUIRED) whenever --tls-client-ca is configured.
- Authenticates single-use signed task dispatch requests via HMAC-SHA256
  (X-BDP-Worker-Timestamp +/- 300s, X-BDP-Worker-Nonce TTL replay cache,
  X-BDP-Worker-Signature constant-time verification).
- Enforces templateDigest match when allowCustomScript is false (HTTP 403
  CUSTOM_SCRIPT_REQUIRES_ADMIN) and AST safety checks on all scripts.
- Executes backfill_runner.py inside an isolated temp directory, isolated
  process group, strictly whitelisted environment variables (never leaking
  BDP_WORKER_SHARED_SECRET or control-plane secrets), and hard process-tree
  termination on timeout.
"""
from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import logging
import os
import re
import signal
import ssl
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any, Dict, FrozenSet, List, Optional, Tuple

WORKER_DIR = Path(__file__).resolve().parent
if str(WORKER_DIR) not in sys.path:
    sys.path.insert(0, str(WORKER_DIR))

from offline_dispatch import OfflineDispatcher  # noqa: E402
from offline_executor import TaskExecutionException  # noqa: E402
from backfill_runner import redact_secret, verify_script_safety  # noqa: E402


LOGGER = logging.getLogger("bdp.worker_server")

TIMESTAMP_MAX_SKEW_SECONDS = 300
NONCE_TTL_SECONDS = 660
MAX_NONCE_CACHE_SIZE = 32768
DEFAULT_MAX_BODY_BYTES = 2 * 1024 * 1024
DEFAULT_TIMEOUT_SECONDS = 60
MAX_TIMEOUT_SECONDS = 600

# Strictly whitelisted child process environment keys.
# BDP_WORKER_SHARED_SECRET and any control-plane secrets are NEVER included.
WHITELISTED_PARENT_ENV_KEYS: Tuple[str, ...] = (
    "PATH",
    "SYSTEMROOT",
    "HOME",
    "LANG",
    "BDP_MYSQL_CLI",
)
ALLOWED_CHILD_ENV_KEYS: FrozenSet[str] = frozenset(
    {
        "PATH",
        "SYSTEMROOT",
        "TEMP",
        "TMP",
        "HOME",
        "LANG",
        "PYTHONIOENCODING",
        "BDP_MYSQL_CLI",
        "BDP_DORIS_PASSWORD",
    }
)


def normalize_script_for_digest(script: str) -> str:
    return script.replace("\r\n", "\n").replace("\r", "\n").strip()


def compute_canonical_template_digest(script: str) -> str:
    return hashlib.sha256(normalize_script_for_digest(script).encode("utf-8")).hexdigest().lower()


def compute_worker_hmac(shared_secret: str, timestamp: str, nonce: str, raw_body: bytes) -> str:
    prefix = f"{timestamp}.{nonce}.".encode("utf-8")
    return hmac.new(shared_secret.encode("utf-8"), prefix + raw_body, hashlib.sha256).hexdigest()


class NonceReplayGuard:
    """Thread-safe in-memory TTL nonce cache rejecting replayed single-use task tokens."""

    def __init__(self, ttl_seconds: int = NONCE_TTL_SECONDS, max_entries: int = MAX_NONCE_CACHE_SIZE) -> None:
        self._ttl_seconds = ttl_seconds
        self._max_entries = max_entries
        self._lock = threading.Lock()
        self._seen: Dict[str, float] = {}

    def check_and_record(self, nonce: str, now_monotonic: Optional[float] = None) -> bool:
        now = time.monotonic() if now_monotonic is None else now_monotonic
        with self._lock:
            expired_keys = [k for k, exp in self._seen.items() if exp <= now]
            for k in expired_keys:
                del self._seen[k]

            if nonce in self._seen:
                return False

            if len(self._seen) >= self._max_entries:
                # 未過期的 nonce 不可被新請求擠掉，否則舊簽章仍在時效內即可重播。
                return False

            self._seen[nonce] = now + self._ttl_seconds
            return True


def build_whitelisted_child_env(
    work_dir: Path,
    doris_password: str = "",
    parent_env: Optional[Dict[str, str]] = None,
) -> Dict[str, str]:
    src = os.environ if parent_env is None else parent_env
    child_env: Dict[str, str] = {}
    for key in WHITELISTED_PARENT_ENV_KEYS:
        val = src.get(key)
        if val is not None and val != "":
            child_env[key] = val

    child_env["TEMP"] = str(work_dir)
    child_env["TMP"] = str(work_dir)
    child_env["PYTHONIOENCODING"] = "utf-8"
    if doris_password:
        child_env["BDP_DORIS_PASSWORD"] = doris_password

    # Defensive assertion: never leak any non-whitelisted environment variable.
    extra_keys = set(child_env.keys()) - ALLOWED_CHILD_ENV_KEYS
    if extra_keys:
        raise RuntimeError(f"Internal security invariant violated: unexpected child env keys {sorted(extra_keys)}")
    return child_env


class WindowsJob:
    """Keep a handle to descendants even after the runner has exited."""

    def __init__(self, proc: subprocess.Popen[str]) -> None:
        import ctypes
        from ctypes import wintypes

        self.api = ctypes.WinDLL("kernel32", use_last_error=True)
        self.api.CreateJobObjectW.restype = wintypes.HANDLE
        self.handle = wintypes.HANDLE(self.api.CreateJobObjectW(None, None))
        if not self.handle:
            raise ctypes.WinError(ctypes.get_last_error())
        if not self.api.AssignProcessToJobObject(self.handle, wintypes.HANDLE(int(proc._handle))):
            error = ctypes.get_last_error()
            self.close()
            raise ctypes.WinError(error)

    def stop(self) -> None:
        if not self.api.TerminateJobObject(self.handle, 1):
            raise OSError("Unable to terminate worker job")

    def active(self) -> bool:
        import ctypes

        class Accounting(ctypes.Structure):
            _fields_ = [("times", ctypes.c_longlong * 4), ("page_faults", ctypes.c_ulong),
                        ("total", ctypes.c_ulong), ("running", ctypes.c_ulong), ("ended", ctypes.c_ulong)]

        info = Accounting()
        if not self.api.QueryInformationJobObject(self.handle, 1, ctypes.byref(info), ctypes.sizeof(info), None):
            raise OSError("Unable to confirm worker job termination")
        return info.running != 0

    def close(self) -> None:
        self.api.CloseHandle(self.handle)


def start_runner(cmd: List[str], kwargs: Dict[str, Any]) -> Tuple[subprocess.Popen[str], Optional[WindowsJob]]:
    if os.name != "nt":
        return subprocess.Popen(cmd, start_new_session=True, **kwargs), None

    # The wrapper cannot launch user code until assignment to the Job Object succeeds.
    gate = ("import runpy,sys; sys.argv.pop(0); "
            "sys.stdin.buffer.read(1)==b'1' or sys.exit(1); "
            "runpy.run_path(sys.argv[0], run_name='__main__')")
    proc = subprocess.Popen([cmd[0], "-c", gate, *cmd[1:]], **dict(kwargs, stdin=subprocess.PIPE))
    job = None
    try:
        job = WindowsJob(proc)
        proc.stdin.write("1")
        proc.stdin.close()
        proc.stdin = None
        return proc, job
    except Exception:
        proc.kill()
        proc.wait()
        if job:
            job.close()
        raise


def _group_active(pgid: int) -> bool:
    try:
        os.killpg(pgid, 0)
    except ProcessLookupError:
        return False
    if not sys.platform.startswith("linux"):
        return True
    # Orphan zombies may wait on the container's PID 1. They cannot execute or hold pipes.
    zombies_only = False
    for stat in Path("/proc").glob("[0-9]*/stat"):
        try:
            fields = stat.read_bytes().rsplit(b") ", 1)[1].split()
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
        if int(fields[2]) != pgid:
            continue
        if fields[0] not in (b"Z", b"X"):
            return True
        zombies_only = True
    # If /proc is unavailable or the group disappeared during the scan, retry killpg(0).
    return not zombies_only


def terminate_process_tree(proc: subprocess.Popen[str], pgid: int, job: Optional[WindowsJob]) -> None:
    try:
        if job:
            job.stop()
        else:
            try:
                os.killpg(pgid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        proc.wait(timeout=2)
        deadline = time.monotonic() + 2
        while (job.active() if job else _group_active(pgid)):
            if time.monotonic() >= deadline:
                raise TimeoutError("Unable to confirm worker process group termination")
            time.sleep(0.02)
    finally:
        if job:
            job.close()


def create_server_ssl_context(
    tls_cert: str,
    tls_key: str,
    tls_client_ca: str = "",
) -> Tuple[ssl.SSLContext, bool]:
    cert_path = Path(tls_cert)
    key_path = Path(tls_key)
    if not cert_path.is_file():
        raise FileNotFoundError(f"TLS certificate file does not exist: {tls_cert}")
    if not key_path.is_file():
        raise FileNotFoundError(f"TLS private key file does not exist: {tls_key}")

    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.options |= getattr(ssl, "OP_NO_COMPRESSION", 0)
    ctx.load_cert_chain(certfile=str(cert_path), keyfile=str(key_path))

    mtls_enabled = False
    if tls_client_ca:
        ca_path = Path(tls_client_ca)
        if not ca_path.is_file():
            raise FileNotFoundError(f"TLS client CA certificate file does not exist: {tls_client_ca}")
        ctx.load_verify_locations(cafile=str(ca_path))
        ctx.verify_mode = ssl.CERT_REQUIRED
        mtls_enabled = True
    else:
        ctx.verify_mode = ssl.CERT_NONE

    return ctx, mtls_enabled


def validate_tls_startup_policy(
    tls_cert: str,
    tls_key: str,
    require_tls: bool,
    allow_insecure_dev_http: bool,
    env: Optional[Dict[str, str]] = None,
) -> bool:
    """
    Returns True when TLS is enabled, False only when insecure dev HTTP is explicitly
    unlocked by BOTH --allow-insecure-dev-http AND BDP_SECURITY_DEV_MODE=true (without --require-tls).
    Raises ValueError on any policy violation.
    """
    active_env = os.environ if env is None else env
    has_cert = bool(tls_cert and tls_cert.strip())
    has_key = bool(tls_key and tls_key.strip())

    if has_cert != has_key:
        raise ValueError("FATAL: Both --tls-cert and --tls-key must be provided together.")

    if has_cert and has_key:
        return True

    dev_mode = active_env.get("BDP_SECURITY_DEV_MODE", "").strip().lower() == "true"
    if not require_tls and allow_insecure_dev_http and dev_mode:
        return False

    raise ValueError(
        "FATAL: Plaintext HTTP startup is refused! Isolated backfill worker requires HTTPS/mTLS "
        "(--tls-cert and --tls-key). Plaintext HTTP is forbidden unless BOTH "
        "--allow-insecure-dev-http is passed AND BDP_SECURITY_DEV_MODE=true."
    )


class WorkerConfig:
    def __init__(
        self,
        shared_secret: str,
        runner_path: Path,
        python_executable: str = sys.executable,
        tls_enabled: bool = True,
        mtls_enabled: bool = False,
        default_timeout_seconds: int = DEFAULT_TIMEOUT_SECONDS,
        max_body_bytes: int = DEFAULT_MAX_BODY_BYTES,
        doris_ca_cert: str = "",
    ) -> None:
        if not shared_secret or not shared_secret.strip():
            raise ValueError("FATAL: BDP_WORKER_SHARED_SECRET environment variable must be non-empty.")
        if not runner_path.is_file():
            raise FileNotFoundError(f"FATAL: backfill_runner.py not found at {runner_path}")
        self.shared_secret = shared_secret
        self.runner_path = runner_path.resolve()
        self.python_executable = python_executable
        self.tls_enabled = tls_enabled
        self.mtls_enabled = mtls_enabled
        self.default_timeout_seconds = max(1, min(default_timeout_seconds, MAX_TIMEOUT_SECONDS))
        self.max_body_bytes = max_body_bytes
        self.doris_ca_cert = doris_ca_cert
        self._dispatch_lock = threading.Lock()
        self.dispatched_success_count: int = 0
        self.last_completed_dispatch: Optional[dict] = None

    def record_success(self, task_id: str, feature_code: str, feature_version: Optional[int],
                       cutoff_ts: int, template_digest: str, dry_run: bool) -> None:
        # Never retain the request, runner output, script or connection settings.
        with self._dispatch_lock:
            self.dispatched_success_count += 1
            self.last_completed_dispatch = {
                "taskId": task_id, "featureCode": feature_code, "featureVersion": feature_version,
                "cutoffTs": cutoff_ts, "templateDigest": template_digest, "dryRun": dry_run,
                "completedAtEpochMs": time.time_ns() // 1_000_000,
            }

    def dispatch_snapshot(self) -> dict:
        with self._dispatch_lock:
            return {"dispatchedSuccessCount": self.dispatched_success_count,
                    "lastCompletedDispatch": dict(self.last_completed_dispatch) if self.last_completed_dispatch else None}


class BackfillWorkerHTTPServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True

    def __init__(
        self,
        server_address: Tuple[str, int],
        config: WorkerConfig,
        ssl_context: Optional[ssl.SSLContext] = None,
    ) -> None:
        self.offline: Optional[OfflineDispatcher] = None
        self.worker_config = config
        self.replay_guard = NonceReplayGuard()
        super().__init__(server_address, BackfillWorkerRequestHandler)
        if ssl_context is not None:
            # Perform TLS handshake per worker thread instead of blocking the accept loop.
            self.socket = ssl_context.wrap_socket(self.socket, server_side=True, do_handshake_on_connect=False)

    def finish_request(self, request: Any, client_address: Any) -> None:
        if isinstance(request, ssl.SSLSocket):
            request.settimeout(15.0)
            request.do_handshake()
        super().finish_request(request, client_address)

    def enable_offline(self, dispatcher: OfflineDispatcher) -> None:
        """只能掛載到要求用戶端憑證的實際 TLS socket，開發 HTTP 不接受腳本。"""
        if not isinstance(self.socket, ssl.SSLSocket) or self.socket.context.verify_mode != ssl.CERT_REQUIRED:
            raise ValueError("Offline dispatch requires mutual TLS")
        if self.offline is not None:
            raise ValueError("Offline dispatcher already installed")
        self.offline = dispatcher

    def server_close(self) -> None:
        """停止接受新連線後，回收所有離線任務。"""
        super().server_close()
        if self.offline is not None:
            self.offline.close()

    def handle_error(self, request: Any, client_address: Any) -> None:
        exc = sys.exc_info()[1]
        if isinstance(exc, (ssl.SSLError, ConnectionError, TimeoutError, OSError)):
            LOGGER.warning("Rejected TLS/socket connection from %s: %s", client_address, type(exc).__name__)
            return
        super().handle_error(request, client_address)


def _as_strict_bool(value: Any, default: bool = False) -> bool:
    if value is None:
        return default
    if isinstance(value, bool):
        return value
    if isinstance(value, str):
        lowered = value.strip().lower()
        if lowered == "true":
            return True
        if lowered == "false":
            return False
    raise ValueError(f"Expected boolean field, got {type(value).__name__}")


def _sanitize_identifier(raw: str, fallback: str = "feature") -> str:
    cleaned = re.sub(r"[^A-Za-z0-9_.-]+", "_", (raw or "").strip())
    return cleaned[:48] or fallback


class BackfillWorkerRequestHandler(BaseHTTPRequestHandler):
    server_version = "BDPBackfillWorker/2.0"
    sys_version = ""

    @property
    def worker_server(self) -> BackfillWorkerHTTPServer:
        return self.server  # type: ignore[return-value]

    def log_message(self, fmt: str, *args: Any) -> None:
        LOGGER.info("%s - %s", self.client_address[0], fmt % args)

    def _send_json(self, status_code: int, payload: Dict[str, Any]) -> None:
        encoded = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(encoded)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(encoded)

    def do_GET(self) -> None:
        path = self.path.split("?", 1)[0]
        if path == "/healthz":
            cfg = self.worker_server.worker_config
            self._send_json(
                HTTPStatus.OK,
                {
                    "status": "UP",
                    "tls": cfg.tls_enabled,
                    "mtls": cfg.mtls_enabled,
                    **cfg.dispatch_snapshot(),
                },
            )
            return
        self._send_json(HTTPStatus.NOT_FOUND, {"status": "FAILED", "errorCode": "NOT_FOUND", "error": "Not found"})

    def do_POST(self) -> None:
        path = self.path.split("?", 1)[0]
        if path not in ("/api/v1/worker/backfill", "/api/v1/worker/offline"):
            self._send_json(HTTPStatus.NOT_FOUND, {"status": "FAILED", "errorCode": "NOT_FOUND", "error": "Not found"})
            return

        cfg = self.worker_server.worker_config
        content_len_raw = self.headers.get("Content-Length")
        if content_len_raw is None:
            self._send_json(
                HTTPStatus.LENGTH_REQUIRED,
                {"status": "FAILED", "errorCode": "LENGTH_REQUIRED", "error": "Content-Length header is required"},
            )
            return

        try:
            content_len = int(content_len_raw)
        except ValueError:
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {"status": "FAILED", "errorCode": "INVALID_CONTENT_LENGTH", "error": "Invalid Content-Length"},
            )
            return

        if content_len < 0 or content_len > cfg.max_body_bytes:
            self._send_json(
                HTTPStatus.REQUEST_ENTITY_TOO_LARGE,
                {"status": "FAILED", "errorCode": "PAYLOAD_TOO_LARGE", "error": "Request body exceeds max size"},
            )
            return

        raw_body = self.rfile.read(content_len)
        if not self._authenticate_request(raw_body):
            return

        try:
            body = json.loads(raw_body.decode("utf-8"))
            if not isinstance(body, dict):
                raise ValueError("JSON body must be an object")
        except (ValueError, RecursionError):
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {"status": "FAILED", "errorCode": "INVALID_JSON", "error": "Malformed JSON request"},
            )
            return

        # 既有簽章綁定原始 body。隔離兩種訊息形狀，禁止重用簽章變換操作。
        if path == "/api/v1/worker/offline":
            service = self.worker_server.offline
            if service is None:
                self._send_json(503, {"status": "FAILED", "errorCode": "OFFLINE_DISABLED"})
                return
            try:
                if "taskId" in body or "pythonScript" in body:
                    raise TaskExecutionException("INVALID_OFFLINE_PAYLOAD")
                result = service.handle(body)
            except TaskExecutionException as exc:
                self._send_json(exc.http, {"status": "FAILED", "errorCode": exc.code})
                return
            except sqlite3.Error:
                self._send_json(503, {"status": "FAILED", "errorCode": "STATE_UNAVAILABLE"})
                return
            self._send_json(HTTPStatus.OK, result)
            return
        if "action" in body:
            self._send_json(400, {"status": "FAILED", "errorCode": "INVALID_BACKFILL_PAYLOAD"})
            return
        self._handle_backfill_dispatch(body)

    def _authenticate_request(self, raw_body: bytes) -> bool:
        cfg = self.worker_server.worker_config
        ts_header = (self.headers.get("X-BDP-Worker-Timestamp") or "").strip()
        nonce_header = (self.headers.get("X-BDP-Worker-Nonce") or "").strip()
        sig_header = (self.headers.get("X-BDP-Worker-Signature") or "").strip()

        if not ts_header or not nonce_header or not sig_header:
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {
                    "status": "FAILED",
                    "errorCode": "MISSING_AUTH_HEADERS",
                    "error": "Missing X-BDP-Worker-Timestamp, X-BDP-Worker-Nonce, or X-BDP-Worker-Signature",
                },
            )
            return False

        if len(nonce_header) > 256 or any(ch.isspace() for ch in nonce_header):
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {"status": "FAILED", "errorCode": "INVALID_NONCE", "error": "Invalid X-BDP-Worker-Nonce format"},
            )
            return False

        try:
            if not re.fullmatch(r"[0-9]{1,15}", ts_header):
                raise ValueError("Invalid timestamp")
            ts_val = int(ts_header)
        except ValueError:
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {"status": "FAILED", "errorCode": "INVALID_TIMESTAMP", "error": "Invalid X-BDP-Worker-Timestamp"},
            )
            return False

        # Accept epoch seconds (standard) or epoch millis (>= 1e11) while verifying raw ts_header in HMAC.
        ts_seconds = ts_val / 1000.0 if ts_val >= 100_000_000_000 else float(ts_val)
        if abs(time.time() - ts_seconds) > TIMESTAMP_MAX_SKEW_SECONDS:
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {
                    "status": "FAILED",
                    "errorCode": "TIMESTAMP_SKEW_EXCEEDED",
                    "error": f"Request timestamp outside +/- {TIMESTAMP_MAX_SKEW_SECONDS}s skew window",
                },
            )
            return False

        candidate_sig = sig_header[7:] if sig_header.lower().startswith("sha256=") else sig_header
        expected_sig = compute_worker_hmac(cfg.shared_secret, ts_header, nonce_header, raw_body)
        if not re.fullmatch(r"[a-fA-F0-9]{64}", candidate_sig) or not hmac.compare_digest(
                candidate_sig.lower(), expected_sig.lower()):
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {"status": "FAILED", "errorCode": "INVALID_SIGNATURE", "error": "Worker HMAC signature mismatch"},
            )
            return False

        if not self.worker_server.replay_guard.check_and_record(nonce_header):
            self._send_json(
                HTTPStatus.UNAUTHORIZED,
                {"status": "FAILED", "errorCode": "REPLAY_DETECTED", "error": "Duplicate worker nonce rejected"},
            )
            return False

        return True

    def _handle_backfill_dispatch(self, body: Dict[str, Any]) -> None:
        cfg = self.worker_server.worker_config
        raw_task_id = body.get("taskId")
        if not isinstance(raw_task_id, str) or not re.fullmatch(
            r"bf-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", raw_task_id
        ):
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {
                    "status": "FAILED",
                    "errorCode": "INVALID_TASK_ID",
                    "error": "taskId is required and must match canonical bf-<lowercase-uuid>",
                },
            )
            return
        task_id = raw_task_id
        feature_code = str(body.get("featureCode") or body.get("feature_code") or "feature")
        python_script = body.get("pythonScript")
        if not isinstance(python_script, str) or not python_script.strip():
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {
                    "status": "FAILED",
                    "taskId": task_id,
                    "errorCode": "MISSING_SCRIPT",
                    "error": "pythonScript is required",
                },
            )
            return

        cutoff_raw = body.get("cutoffTs", body.get("cutoff_ts"))
        if cutoff_raw is None:
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {
                    "status": "FAILED",
                    "taskId": task_id,
                    "errorCode": "MISSING_CUTOFF_TS",
                    "error": "cutoffTs is required",
                },
            )
            return

        try:
            cutoff_ts = int(cutoff_raw)
            feature_version = body.get("featureVersion")
            if "featureVersion" in body and (type(feature_version) is not int or feature_version <= 0):
                raise ValueError("featureVersion must be a positive integer")
            allow_custom_script = _as_strict_bool(body.get("allowCustomScript"), default=False)
            dry_run = _as_strict_bool(body.get("dryRun", body.get("dry_run")), default=False)
            doris_tls = _as_strict_bool(body.get("dorisTls", body.get("doris_tls")), default=False)
            doris_port = int(body.get("dorisPort", body.get("doris_port", 9030)))
            timeout_raw = body.get("timeoutSeconds", cfg.default_timeout_seconds)
            timeout_seconds = max(1.0, min(float(timeout_raw), float(MAX_TIMEOUT_SECONDS)))
        except (TypeError, ValueError) as exc:
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {
                    "status": "FAILED",
                    "taskId": task_id,
                    "errorCode": "INVALID_PARAMETER",
                    "error": f"Invalid request parameter: {exc}",
                },
            )
            return

        doris_host = str(body.get("dorisHost") or body.get("doris_host") or "localhost").strip()
        doris_user = str(body.get("dorisUser") or body.get("doris_user") or "root").strip()
        doris_password = str(body.get("dorisPassword") or body.get("doris_password") or "")
        doris_ca_cert = str(body.get("dorisCaCert") or body.get("doris_ca_cert") or cfg.doris_ca_cert or "").strip()

        canonical_digest = compute_canonical_template_digest(python_script)

        if not allow_custom_script:
            raw_expected = (
                body.get("expectedTemplateDigest")
                if "expectedTemplateDigest" in body
                else body.get("templateDigest")
            )
            if not isinstance(raw_expected, str) or raw_expected != canonical_digest:
                self._send_json(
                    HTTPStatus.FORBIDDEN,
                    {
                        "status": "FAILED",
                        "taskId": task_id,
                        "errorCode": "CUSTOM_SCRIPT_REQUIRES_ADMIN",
                        "error": "Backfill script digest mismatches approved template; ADMIN privilege is required",
                        "actualTemplateDigest": canonical_digest,
                    },
                )
                return

        try:
            verify_script_safety(python_script)
        except (SyntaxError, ValueError) as exc:
            self._send_json(
                HTTPStatus.BAD_REQUEST,
                {
                    "status": "FAILED",
                    "taskId": task_id,
                    "errorCode": "UNSAFE_SCRIPT",
                    "error": f"Script failed AST safety check: {exc}",
                },
            )
            return

        self._execute_isolated_runner(
            task_id=task_id,
            feature_code=feature_code,
            python_script=python_script,
            cutoff_ts=cutoff_ts,
            feature_version=feature_version,
            doris_host=doris_host,
            doris_port=doris_port,
            doris_user=doris_user,
            doris_password=doris_password,
            doris_tls=doris_tls,
            doris_ca_cert=doris_ca_cert,
            dry_run=dry_run,
            timeout_seconds=timeout_seconds,
            template_digest=canonical_digest,
        )

    def _execute_isolated_runner(
        self,
        *,
        task_id: str,
        feature_code: str,
        python_script: str,
        cutoff_ts: int,
        feature_version: Optional[int],
        doris_host: str,
        doris_port: int,
        doris_user: str,
        doris_password: str,
        doris_tls: bool,
        doris_ca_cert: str,
        dry_run: bool,
        timeout_seconds: float,
        template_digest: str,
    ) -> None:
        cfg = self.worker_server.worker_config
        safe_prefix = f"bdp_task_{_sanitize_identifier(feature_code)}_"

        with tempfile.TemporaryDirectory(prefix=safe_prefix) as tmp_dir_str:
            work_dir = Path(tmp_dir_str)
            script_file = work_dir / "backfill_task.py"
            script_file.write_text(python_script, encoding="utf-8")
            if os.name != "nt":
                os.chmod(script_file, 0o600)

            child_env = build_whitelisted_child_env(
                work_dir=work_dir,
                doris_password=doris_password,
            )

            cmd: List[str] = [
                cfg.python_executable,
                str(cfg.runner_path),
                "--script-file",
                str(script_file),
                "--cutoff-ts",
                str(cutoff_ts),
                "--doris-host",
                doris_host,
                "--doris-port",
                str(doris_port),
                "--doris-user",
                doris_user,
            ]
            if feature_version is not None:
                cmd.extend(["--feature-version", str(feature_version)])
            if doris_tls:
                cmd.append("--doris-tls")
            if doris_ca_cert:
                cmd.extend(["--doris-ca-cert", doris_ca_cert])
            if dry_run:
                cmd.append("--dry-run")

            popen_kwargs: Dict[str, Any] = {
                "cwd": str(work_dir),
                "env": child_env,
                "stdin": subprocess.DEVNULL,
                "stdout": subprocess.PIPE,
                "stderr": subprocess.PIPE,
                "text": True,
                "encoding": "utf-8",
                "errors": "replace",
            }
            LOGGER.info(
                "Executing backfill taskId=%s featureCode=%s cutoffTs=%d tls=%s dryRun=%s digest=%s",
                task_id,
                feature_code,
                cutoff_ts,
                doris_tls,
                dry_run,
                template_digest,
            )

            proc, job = start_runner(cmd, popen_kwargs)
            # start_new_session makes the child PID its PGID, independent of leader lifetime.
            pgid = proc.pid
            timed_out = False
            try:
                stdout_text, stderr_text = proc.communicate(timeout=timeout_seconds)
            except subprocess.TimeoutExpired:
                timed_out = True
            finally:
                try:
                    terminate_process_tree(proc, pgid, job)
                    if timed_out:
                        proc.communicate(timeout=2)
                except (OSError, subprocess.TimeoutExpired):
                    self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {
                        "status": "FAILED", "taskId": task_id, "errorCode": "BACKFILL_CLEANUP_FAILED",
                        "error": "Could not verify process group termination",
                    })
                    return
            if timed_out:
                LOGGER.warning("Backfill taskId=%s timed out after %.1fs; process tree killed", task_id, timeout_seconds)
                self._send_json(
                    HTTPStatus.GATEWAY_TIMEOUT,
                    {
                        "status": "FAILED",
                        "taskId": task_id,
                        "errorCode": "BACKFILL_TIMEOUT",
                        "error": f"Backfill execution timed out after {timeout_seconds}s and was terminated",
                    },
                )
                return

            sanitized_stdout = redact_secret(
                redact_secret((stdout_text or "").strip(), doris_password),
                cfg.shared_secret,
            )
            sanitized_stderr = redact_secret(
                redact_secret((stderr_text or "").strip(), doris_password),
                cfg.shared_secret,
            )

            parsed_output: Optional[Dict[str, Any]] = None
            if sanitized_stdout:
                last_line = sanitized_stdout.splitlines()[-1].strip()
                try:
                    candidate = json.loads(last_line)
                    if isinstance(candidate, dict):
                        parsed_output = candidate
                except Exception:
                    parsed_output = None

            if proc.returncode == 0 and parsed_output is not None:
                status_val = str(parsed_output.get("status", "READY")).upper()
                response_payload = dict(parsed_output)
                response_payload["taskId"] = task_id
                response_payload["templateDigest"] = template_digest
                http_code = HTTPStatus.OK if status_val == "READY" else HTTPStatus.INTERNAL_SERVER_ERROR
                if http_code == HTTPStatus.OK:
                    cfg.record_success(task_id, feature_code, feature_version, cutoff_ts, template_digest, dry_run)
                self._send_json(http_code, response_payload)
                return

            error_detail = (
                str(parsed_output.get("error"))
                if parsed_output and parsed_output.get("error")
                else (sanitized_stderr or sanitized_stdout or f"Runner exited with code {proc.returncode}")
            )
            failure_payload: Dict[str, Any] = {
                "status": "FAILED",
                "taskId": task_id,
                "errorCode": "RUNNER_EXECUTION_FAILED",
                "exitCode": proc.returncode,
                "cutoff_ts": cutoff_ts,
                "error": error_detail,
            }
            if parsed_output and "sql" in parsed_output:
                failure_payload["sql"] = parsed_output["sql"]
            self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, failure_payload)


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="BDP Isolated HTTPS/mTLS Backfill Worker Server")
    parser.add_argument("--host", default=os.environ.get("BDP_WORKER_BIND_HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("BDP_WORKER_PORT", "8443")))
    parser.add_argument("--tls-cert", default=os.environ.get("BDP_WORKER_TLS_CERT", ""))
    parser.add_argument("--tls-key", default=os.environ.get("BDP_WORKER_TLS_KEY", ""))
    parser.add_argument("--tls-client-ca", default=os.environ.get("BDP_WORKER_TLS_CLIENT_CA", ""))
    parser.add_argument(
        "--require-tls",
        action="store_true",
        help="Explicitly require HTTPS/TLS (default policy unless insecure dev HTTP is unlocked)",
    )
    parser.add_argument(
        "--allow-insecure-dev-http",
        action="store_true",
        help="Allow plaintext HTTP ONLY when BDP_SECURITY_DEV_MODE=true (never in production)",
    )
    parser.add_argument(
        "--runner-path",
        default=os.environ.get("BDP_BACKFILL_RUNNER", str(WORKER_DIR / "backfill_runner.py")),
    )
    parser.add_argument(
        "--python-executable",
        default=os.environ.get("BDP_PYTHON_EXE", sys.executable),
    )
    parser.add_argument(
        "--default-timeout-seconds",
        type=int,
        default=int(os.environ.get("BDP_WORKER_TIMEOUT_SECONDS", str(DEFAULT_TIMEOUT_SECONDS))),
    )
    return parser


def main(argv: Optional[List[str]] = None) -> int:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s [%(levelname)s] %(name)s - %(message)s",
    )
    args = build_arg_parser().parse_args(argv)

    try:
        tls_enabled = validate_tls_startup_policy(
            tls_cert=args.tls_cert,
            tls_key=args.tls_key,
            require_tls=args.require_tls,
            allow_insecure_dev_http=args.allow_insecure_dev_http,
        )
    except ValueError as exc:
        sys.stderr.write(f"{exc}\n")
        sys.stderr.flush()
        return 2

    ssl_context: Optional[ssl.SSLContext] = None
    mtls_enabled = False
    if tls_enabled:
        try:
            ssl_context, mtls_enabled = create_server_ssl_context(
                tls_cert=args.tls_cert,
                tls_key=args.tls_key,
                tls_client_ca=args.tls_client_ca,
            )
        except Exception as exc:
            sys.stderr.write(f"FATAL: Failed to initialize TLS context: {exc}\n")
            sys.stderr.flush()
            return 2

    shared_secret = os.environ.get("BDP_WORKER_SHARED_SECRET", "")
    try:
        config = WorkerConfig(
            shared_secret=shared_secret,
            runner_path=Path(args.runner_path),
            python_executable=args.python_executable,
            tls_enabled=tls_enabled,
            mtls_enabled=mtls_enabled,
            default_timeout_seconds=args.default_timeout_seconds,
            doris_ca_cert=os.environ.get("BDP_DORIS_CA_CERT", ""),
        )
    except Exception as exc:
        sys.stderr.write(f"{exc}\n")
        sys.stderr.flush()
        return 2

    server = BackfillWorkerHTTPServer((args.host, args.port), config=config, ssl_context=ssl_context)
    # 未設定專屬持久目錄時沿用既有同步回補服務，不載入 SQL 方言依賴。
    if os.environ.get("BDP_OFFLINE_STATE_DIR"):
        from offline_process import build_registry
        try:
            if not mtls_enabled:
                raise ValueError("Offline dispatch requires mutual TLS")
            server.enable_offline(OfflineDispatcher(
                Path(os.environ["BDP_OFFLINE_STATE_DIR"]), os.getenv("BDP_OFFLINE_WORKER_ID", ""),
                int(os.getenv("BDP_OFFLINE_CAPACITY", "2")),
                build_registry(config.python_executable, WindowsJob, terminate_process_tree),
                shared_secret))
        except (OSError, ValueError, sqlite3.Error) as exc:
            LOGGER.error("Offline startup refused: %s", type(exc).__name__)
            server.server_close()
            return 2
    scheme = "https+mtls" if mtls_enabled else ("https" if tls_enabled else "http-insecure-dev")
    LOGGER.info("BDP Backfill Worker listening on %s://%s:%d", scheme, args.host, server.server_port)

    def _shutdown_handler(signum: int, _frame: Any) -> None:
        LOGGER.info("Received signal %d; shutting down worker server", signum)
        threading.Thread(target=server.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, _shutdown_handler)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _shutdown_handler)

    try:
        server.serve_forever()
    finally:
        server.server_close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
