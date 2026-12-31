"""離線執行器。SQL 只在受信任的子進程執行，任意腳本必須置於獨立 OCI 容器。"""

from __future__ import annotations

import json
import os
import re
import sqlite3
import subprocess
import threading
import uuid
from collections.abc import Callable
from dataclasses import dataclass
from functools import partial
from pathlib import Path
from typing import Any, BinaryIO, Protocol

import offline_sql
from offline_executor import (
    TaskExecutionContext,
    TaskExecutionException,
    TaskExecutionRequest,
    TaskExecutionResult,
    TaskTypeExecutorRegistry,
    sql_stats,
)
from offline_executor import TaskExecutionStatus as Status

MAX_LINE_BYTES = 4096
SQL_TYPES = ("DORIS_SQL", "STARROCKS_SQL", "HIVE_SQL", "MYSQL_SQL")
CANCEL_GRACE_SECONDS = 3


@dataclass(frozen=True)
class ProcessRuntime:
    """沿用回補服務的 Windows Job 與 Linux 進程組清理，兩者都只擁有本次嘗試。"""

    python: str
    windows_job: Callable
    terminate: Callable


def child_env(directory: Path) -> dict[str, str]:
    """執行環境從空集合建立，避免從 Worker 繼承控制面、資料庫及 TLS 憑證。"""
    env = {k: os.environ[k] for k in ("SYSTEMROOT", "PATH", "LANG") if k in os.environ}
    env.update({k: str(directory) for k in ("TEMP", "TMP", "TMPDIR", "HOME")})
    return env


class WindowsJobHandle(Protocol):
    """既有 Worker 進程管理器提供的原生 Job 句柄。"""

    api: Any
    handle: Any


def _limit_windows_job(job: WindowsJobHandle, timeout_seconds: int) -> None:
    """在輸入閘門前綁定整棵進程樹的限制。Worker 異常退出時關閉最後句柄即可終止後代。"""
    import ctypes
    from ctypes import wintypes

    class Basic(ctypes.Structure):
        """對應 Windows 作業物件的基本限制，欄位順序與指標寬度須符合系統 ABI。"""
        _fields_ = [
            ("per_process_time", ctypes.c_int64), ("job_time", ctypes.c_int64),
            ("flags", wintypes.DWORD), ("min_ws", ctypes.c_size_t),
            ("max_ws", ctypes.c_size_t), ("processes", wintypes.DWORD),
            ("affinity", ctypes.c_size_t), ("priority", wintypes.DWORD),
            ("scheduling", wintypes.DWORD),
        ]

    class Extended(ctypes.Structure):
        """保留原生 I/O 計數區及記憶體欄位位置，供系統讀取整個結構。"""
        _fields_ = [
            ("limits", Basic), ("io", ctypes.c_uint64 * 6),
            ("process_memory", ctypes.c_size_t), ("job_memory", ctypes.c_size_t),
            ("peak_process_memory", ctypes.c_size_t), ("peak_job_memory", ctypes.c_size_t),
        ]

    # Windows SDK JOBOBJECT_EXTENDED_LIMIT_INFORMATION 的時間單位為 100ns。
    job_time, active_limit, job_memory, kill_on_close = 0x4, 0x8, 0x200, 0x2000
    info = Extended()
    info.limits.flags = job_time | active_limit | job_memory | kill_on_close
    info.limits.job_time = (timeout_seconds + CANCEL_GRACE_SECONDS) * 10_000_000
    info.limits.processes = 32
    info.job_memory = 512 * 1024 * 1024
    extended_limit_class = 9
    if not job.api.SetInformationJobObject(job.handle, extended_limit_class,
                                           ctypes.byref(info), ctypes.sizeof(info)):
        raise ctypes.WinError(ctypes.get_last_error())


def _trusted_source(request: TaskExecutionRequest) -> dict:
    """管理員在 Worker 配置受保護檔案。請求只能引用既有座標，不能自行指定連線位址。"""
    ref = request.datasource
    if any(type(ref.get(k)) is not int or ref[k] <= 0 for k in ("datasourceId", "environmentId")):
        raise TaskExecutionException("INVALID_SOURCE_REFERENCE")
    if not all(isinstance(ref.get(k), str) and ref[k].strip() for k in ("database", "physicalClusterId")):
        raise TaskExecutionException("INVALID_SOURCE_REFERENCE")
    path = Path(os.getenv("BDP_OFFLINE_SOURCES_FILE", ""))
    try:
        if (not path.is_absolute() or not path.is_file()
                or (os.name != "nt" and path.stat().st_mode & 0o077)):
            raise TaskExecutionException("SOURCE_CONFIGURATION_REQUIRED", 503)
        records = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(records, list) or not all(isinstance(r, dict) for r in records):
            raise TaskExecutionException("SOURCE_CONFIGURATION_INVALID", 503)
    except (ValueError, OSError) as exc:
        raise TaskExecutionException("SOURCE_CONFIGURATION_INVALID", 503) from exc
    matches = [r for r in records if r.get("environmentId") == ref["environmentId"]
               and r.get("datasourceId") == ref["datasourceId"]]
    if (len(matches) != 1 or matches[0].get("type") != request.task_type
            or any(matches[0].get(k) != v for k, v in ref.items())):
        raise TaskExecutionException("SOURCE_MISMATCH", 403)
    return matches[0]


class ProcessExecutor:
    """標準執行流程。等待、排空日誌及撤銷互不阻塞，只在執行緒內釋放句柄。"""

    def __init__(self, kind: str, runtime: ProcessRuntime) -> None:
        self.type = kind
        self.runtime = runtime
        self._stop = threading.Event()
        self._rows = 0
        self._stats: str | None = None
        self._error = "PROCESS_FAILED"
        self._source: dict = {}
        self._command: list[str] = []
        self._input = b""
        self._env: dict[str, str] = {}

    def _interruption_result(self, context: TaskExecutionContext, status: Status,
                             pipe_failed: bool) -> TaskExecutionResult:
        return TaskExecutionResult(status, error_code=status.value)

    def cancel(self) -> None:
        """通知執行緒，避免 HTTP 執行緒與正常退出競爭回收同一進程。"""
        self._stop.set()

    def cleanup(self) -> None:
        """釋放短期設定引用。任何情形都不將派發內容寫入狀態庫。"""
        self._source = {}
        self._input = b""
        self._env = {}

    def _line(self, context: TaskExecutionContext, line: str) -> None:
        context.log(line)

    def _drain(self, context: TaskExecutionContext, pipe: BinaryIO) -> None:
        while line := pipe.readline(MAX_LINE_BYTES):
            if len(line) == MAX_LINE_BYTES:
                # 不保留超長行尾段，否則密碼值可能被分到下一個未標記片段。
                while line and not line.endswith(b"\n"):
                    line = pipe.readline(MAX_LINE_BYTES)
                context.log("[LINE_LIMIT]")
                continue
            self._line(context, line.decode("utf-8", "replace").rstrip())

    def _interrupt(self, context: TaskExecutionContext, proc: subprocess.Popen) -> None:
        """任意腳本不接受額外控制指令，直接進入進程樹回收。"""
        self._stop.set()

    def execute(self, context: TaskExecutionContext) -> TaskExecutionResult:
        """以匿名管線交付，不把密碼放在 argv。Windows 在寫入腳本前先綁定 Job。"""
        self._env = self._env or child_env(context.directory)
        proc = subprocess.Popen(
            self._command, cwd=context.directory, env=self._env, stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL if self.type in SQL_TYPES
            else subprocess.STDOUT, start_new_session=os.name != "nt",
            creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0)
        job = None
        if os.name == "nt":
            try:
                job = self.runtime.windows_job(proc)
                _limit_windows_job(job, context.request.timeout_seconds)
            except OSError:
                if job is not None:
                    job.close()
                proc.kill()
                proc.wait()
                proc.stdin.close()
                proc.stdout.close()
                raise
        errors: list[str] = []

        def feed() -> None:
            """另以執行緒送入有限輸入，避免子進程先寫滿輸出管線造成互鎖。"""
            try:
                with proc.stdin:
                    proc.stdin.write(self._input)
            except OSError:
                errors.append("PIPE_WRITE_FAILED")

        def drain() -> None:
            """持續讀取子進程輸出，讓監督執行緒可獨立處理取消與超時。"""
            try:
                with proc.stdout:
                    self._drain(context, proc.stdout)
            except (OSError, ValueError, RuntimeError, sqlite3.Error):
                # 跨執行緒只傳固定錯誤碼。排空失敗應主動終止，避免子進程卡住寫入。
                errors.append("PIPE_READ_FAILED")
                self._stop.set()

        reader = threading.Thread(target=drain, daemon=True)
        writer = threading.Thread(target=feed, daemon=True)
        interrupted = None
        try:
            reader.start()
            writer.start()
            while proc.poll() is None:
                interrupted = context.interrupted()
                if interrupted or self._stop.wait(0.05):
                    interrupted = interrupted or context.interrupted() or Status.KILLED
                    self._interrupt(context, proc)
                    break
        finally:
            # 即使主進程已退出，後代仍可能持有管線。先處理整棵樹，再等待讀寫執行緒。
            self.runtime.terminate(proc, proc.pid, job)
            writer.join(timeout=2)
            reader.join(timeout=2)
            if writer.is_alive() or reader.is_alive():
                raise TimeoutError("PIPE_CLEANUP_FAILED")

        if interrupted is not None:
            return self._interruption_result(context, interrupted, bool(errors))
        if errors:
            return TaskExecutionResult(Status.LOST, error_code=errors[0])
        if proc.returncode:
            return TaskExecutionResult(Status.FAILED, error_code=self._error)
        return TaskExecutionResult(Status.SUCCESS, self._rows, stats=self._stats)


class SqlExecutor(ProcessExecutor):
    """四類資料源共用隔離生命週期，僅 SQL 驅動及實體校驗隨方言改變。"""

    def __init__(self, kind: str, runtime: ProcessRuntime) -> None:
        super().__init__(kind, runtime)
        self.capabilities = frozenset({"probe", "multi", "cancel", "timeout", kind})
        self._metadata: dict = {}
        self._unconfirmed = False
        self._stats_seen = False

    def _interruption_result(self, context: TaskExecutionContext, status: Status,
                             pipe_failed: bool) -> TaskExecutionResult:
        # Reader and writer have both stopped. Never turn a local terminal state
        # into proof that the remote query stopped or prior statements rolled back.
        if self._error == "QUERY_CANCELLED" and not self._unconfirmed and not pipe_failed:
            # Legacy QUERY_CANCELLED could be local only. This marker is emitted
            # by the supervisor after draining a verified engine response.
            context.log("SQL_CANCEL_CONFIRMED")
            return super()._interruption_result(context, status, pipe_failed)
        if not self._unconfirmed:
            context.log("SQL_CANCEL_UNCONFIRMED")
        return TaskExecutionResult(status, error_code="SQL_CANCEL_UNCONFIRMED")

    def validate(self, request: TaskExecutionRequest) -> None:
        """派發及探針使用相同的身份圍欄。MySQL 需另有獨立的控制面參考身份。"""
        source = _trusted_source(request)
        if (type(source.get("port")) is not int or not 1 <= source["port"] <= 65535
                or not re.fullmatch(r"[a-zA-Z_][\w]{0,63}", source["database"])
                or not all(isinstance(source.get(k), str) and source[k].strip()
                           for k in ("user", "host", "caFile"))
                or not Path(source["caFile"]).is_absolute()):
            raise TaskExecutionException("SOURCE_CONFIGURATION_INVALID", 503)
        if self.type == offline_sql.HIVE and source.get("auth") not in {"LDAP", "CUSTOM", "KERBEROS"}:
            raise TaskExecutionException("HIVE_AUTH_REQUIRED", 403)
        if self.type == offline_sql.HIVE and source["auth"] == "KERBEROS":
            if not isinstance(source.get("cache"), str) or not Path(source["cache"]).is_file():
                raise TaskExecutionException("HIVE_TICKET_REQUIRED", 403)
        elif not isinstance(source.get("password"), str) or not source["password"]:
            raise TaskExecutionException("SOURCE_CREDENTIAL_REQUIRED", 403)

        if self.type == offline_sql.MYSQL:
            self._metadata = {k: os.getenv("BDP_OFFLINE_METADATA_" + k.upper(), "")
                              for k in ("user", "database", "uuid")}
            try:
                offline_sql.validate_scope(source, self._metadata)
            except offline_sql.SqlRejected as exc:
                raise TaskExecutionException(offline_sql.FORBIDDEN, 403) from exc
        self._source = source

    def prepare(self, context: TaskExecutionContext) -> None:
        """管線僅載入所選來源。每個 Hive 嘗試使用獨立票據副本，隨目錄一同回收。"""
        request = context.request
        self._command = [self.runtime.python, "-I", "-u", "-X", "utf8",
                         str(Path(__file__).resolve().with_name("offline_sql.py"))]
        self._env = child_env(context.directory)
        if self.type == offline_sql.HIVE and self._source["auth"] == "KERBEROS":
            ticket = context.directory / "krb5cc"
            ticket.write_bytes(Path(self._source.pop("cache")).read_bytes())
            ticket.chmod(0o600)
            self._env["KRB5CCNAME"] = "FILE:" + str(ticket)
        self._input = json.dumps({"source": self._source, "metadata": self._metadata, "parent": os.getpid(),
                                  "timeout": request.timeout_seconds, "script": request.script,
                                  "probe": request.probe}).encode("utf-8")

    def _line(self, context: TaskExecutionContext, line: str) -> None:
        if line.startswith("stats "):
            record = line[6:]
            self._stats = record if not self._stats_seen and sql_stats(record) else None
            self._stats_seen = True
        elif re.fullmatch(r"rows [0-9]{1,19}", line) and int(line[5:]) < 2**63:
            self._rows = int(line.split()[1])
        elif line in offline_sql.ERROR_CODES:
            if line == "SQL_CANCEL_UNCONFIRMED":
                self._unconfirmed = True
            self._error = line
            context.log(line)
        elif re.fullmatch(r"statement [0-9]+ affected [0-9]+", line):
            context.log(line)

    def _interrupt(self, context: TaskExecutionContext, proc: subprocess.Popen) -> None:
        # 允許驅動先取消 Hive operation 或 MySQL query。若對端失聯仍須有硬性回收上限。
        (context.directory / "cancel").touch()
        try:
            proc.wait(timeout=CANCEL_GRACE_SECONDS)
        except subprocess.TimeoutExpired:
            self._unconfirmed = True
            context.log("SQL_CANCEL_UNCONFIRMED")


# 在本次容器中先核對核心的實際上限，通過後才由同一進程載入標準輸入。
# OCI 配置、Podman 的結束碼或另一個容器的探測均無法證明本次配額生效。
LIMITS_MISSING = "ISOLATION_LIMITS_UNVERIFIED"
PYTHON_GATE = """
import os, sys
def read(name):
    with open('/sys/fs/cgroup/' + name, encoding='ascii') as field:
        return field.read().split()
try:
    quota, period = map(int, read('cpu.max'))
    ok = (0 < quota == period and read('memory.max') == ['536870912']
          and read('memory.swap.max') == ['0'] and read('pids.max') == ['32'])
except (OSError, ValueError):
    ok = False
if not ok:
    print('ISOLATION_LIMITS_UNVERIFIED', flush=True)
    sys.exit(125)
os.execv(sys.executable, [sys.executable, '-I', '-u', '-'])
"""
SHELL_GATE = """
deny() { echo ISOLATION_LIMITS_UNVERIFIED; exit 125; }
read -r quota period extra < /sys/fs/cgroup/cpu.max &&
    test -z "$extra" && test "$quota" -gt 0 && test "$quota" = "$period" &&
    read -r mem < /sys/fs/cgroup/memory.max && test "$mem" = 536870912 &&
    read -r swap < /sys/fs/cgroup/memory.swap.max && test "$swap" = 0 &&
    read -r pids < /sys/fs/cgroup/pids.max && test "$pids" = 32 || deny
exec /bin/sh -s
"""


class ScriptExecutor(ProcessExecutor):
    """只透過固定 OCI 執行器隔離不受信任的程式。不存在本機直跑或開發模式降級。"""

    capabilities = frozenset({"cancel", "timeout", "isolated", "logs"})

    def __init__(self, kind: str, runtime: ProcessRuntime) -> None:
        super().__init__(kind, runtime)
        self._container: str | None = None
        self._engine = os.getenv("BDP_OFFLINE_PODMAN", "")
        self._image = os.getenv("BDP_OFFLINE_SCRIPT_IMAGE", "")

    def validate(self, request: TaskExecutionRequest) -> None:
        """固定映像摘要及執行器絕對路徑。Shell 必須同時具備管理開關與控制面簽署授權。"""
        if self.type == "SHELL" and (os.getenv("BDP_SCHEDULER_SHELL_ENABLED") != "true"
                                     or not request.shell_authorized):
            raise TaskExecutionException("SHELL_DISABLED", 403)
        if (not Path(self._engine).is_absolute() or not Path(self._engine).is_file()
                or not re.fullmatch(r"[a-zA-Z0-9][\w./:-]*@sha256:[a-f0-9]{64}", self._image)):
            raise TaskExecutionException("ISOLATION_REQUIRED", 403)
        if request.datasource:
            self._source = _trusted_source(request)
            network = self._source.get("network")
            secret = self._source.get("taskSecret")
            if (self.type != "PYTHON" or not isinstance(network, str)
                    or not re.fullmatch(r"bdp-task-[a-z0-9-]+", network)
                    or not isinstance(secret, str) or not re.fullmatch(r"bdp-task-[a-z0-9-]+", secret)):
                raise TaskExecutionException("INVALID_TASK_NETWORK", 403)

    def prepare(self, context: TaskExecutionContext) -> None:
        """容器無主機掛載、無環境傳遞。網路只允許由受保護來源對映的專用網路。"""
        self._container = "bdp-offline-" + uuid.uuid4().hex
        self._env = child_env(context.directory)
        # Rootless Podman 需要自己的設定目錄。此環境只提供給受信任 CLI，禁止傳入容器。
        for key in ("HOME", "XDG_RUNTIME_DIR", "USERPROFILE", "LOCALAPPDATA", "APPDATA"):
            if key in os.environ:
                self._env[key] = os.environ[key]
        args = [
            self._engine, "run", "--name", self._container, "--pull=never", "-i",
            "--http-proxy=false", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
            "--user=65532:65532", "--cgroupns=private", "--pids-limit=32", "--cpus=1", "--memory=512m",
            "--memory-swap=512m", "--tmpfs=/work:rw,nosuid,nodev,noexec,size=64m,mode=1777",
            "--workdir=/work", "--log-driver=none", "--network=" + self._source.get("network", "none"),
            "--timeout=" + str(context.request.timeout_seconds + 5),
        ]
        if self._source:
            args.extend(["--secret", self._source["taskSecret"] + ",target=source,uid=65532,mode=0400"])
        if self.type == "PYTHON":
            args.extend(["--entrypoint=/usr/local/bin/python3", self._image, "-I", "-S", "-c", PYTHON_GATE])
        else:
            args.extend(["--entrypoint=/bin/sh", self._image, "-c", SHELL_GATE])
        self._command = args
        self._input = context.request.script.encode("utf-8")

    def _line(self, context: TaskExecutionContext, line: str) -> None:
        if line == LIMITS_MISSING:
            self._error = LIMITS_MISSING
            return
        # 具備資料源憑證的腳本不可透過標準輸出傳回該憑證或業務資料。
        if not self._source:
            context.log(line)

    def cleanup(self) -> None:
        """Podman 的容器不一定屬於 CLI 進程樹。獨立移除本次唯一容器，失敗回報 LOST。"""
        try:
            if self._container:
                for _ in range(2):
                    try:
                        subprocess.run([self._engine, "rm", "--force", "--ignore", "--time", "1",
                                        self._container], env=self._env, stdin=subprocess.DEVNULL,
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                       timeout=12, check=True)
                    except subprocess.SubprocessError:
                        # CLI 超時未必代表容器仍在。獨立核對，不以命令成功推斷已清除。
                        pass
                    try:
                        result = subprocess.run([self._engine, "container", "exists", self._container],
                                                env=self._env, stdin=subprocess.DEVNULL,
                                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                                timeout=4, check=False)
                    except subprocess.TimeoutExpired:
                        continue
                    if result.returncode == 1:
                        return
                raise RuntimeError("CONTAINER_CLEANUP_UNCONFIRMED")
        finally:
            super().cleanup()


def build_registry(python: str, windows_job: Callable, terminate: Callable) -> TaskTypeExecutorRegistry:
    """啟動時註冊所有可用類型。擴充時新增工廠即可，調度主流程無須辨識特定方言。"""
    runtime = ProcessRuntime(python, windows_job, terminate)
    registry = TaskTypeExecutorRegistry()
    for kind in SQL_TYPES:
        registry.register(partial(SqlExecutor, kind, runtime))
    for kind in ("PYTHON", "SHELL"):
        registry.register(partial(ScriptExecutor, kind, runtime))
    return registry
