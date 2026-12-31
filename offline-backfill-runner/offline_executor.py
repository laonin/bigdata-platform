"""離線任務執行器契約。每次派發獨佔執行器，避免多執行緒共用游標及憑證。"""

from __future__ import annotations

import re
import threading
import time
from collections.abc import Callable, Mapping
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Protocol


class TaskExecutionException(Exception):
    """僅傳固定錯誤碼。底層例外可能含密碼、SQL 或本機路徑，不可對外轉送。"""

    def __init__(self, code: str, http: int = 400) -> None:
        super().__init__(code)
        self.code = code
        self.http = http


class TaskExecutionStatus(str, Enum):
    """RUNNING 可進入取消中或終態。重啟無從確認結果時標為 LOST，禁止盲目重放。"""

    RUNNING = "RUNNING"
    CANCEL_REQUESTED = "CANCEL_REQUESTED"
    SUCCESS = "SUCCESS"
    FAILED = "FAILED"
    TIMEOUT = "TIMEOUT"
    KILLED = "KILLED"
    LOST = "LOST"


@dataclass(frozen=True)
class TaskExecutionRequest:
    """已驗證的派發，來源只含邏輯及實體座標，不接受呼叫方提供連線憑證。"""

    dispatch_id: str
    task_type: str
    timeout_seconds: int
    script: str = field(repr=False)
    datasource: Mapping[str, str | int] = field(default_factory=dict)
    shell_authorized: bool = False
    probe: bool = False

    @classmethod
    def parse(cls, body: dict) -> TaskExecutionRequest:
        """拒絕寬鬆型別轉換，避免將 JSON 字串 false 當成授權。"""
        probe = body.get("action") == "probe"
        task_type = body.get("type")
        timeout = 10 if probe else body.get("timeoutSeconds")
        script = "" if probe else body.get("script")
        source = body.get("datasource")
        if source is None:
            source = {}
        if not isinstance(task_type, str) or not isinstance(source, dict):
            raise TaskExecutionException("INVALID_TASK")
        if type(timeout) is not int or not 1 <= timeout <= 86400:
            raise TaskExecutionException("INVALID_TIMEOUT")
        if not probe and (not isinstance(script, str) or not script.strip() or "\0" in script):
            raise TaskExecutionException("INVALID_SCRIPT")
        if set(source) - {"environmentId", "datasourceId", "physicalClusterId", "database"}:
            raise TaskExecutionException("INVALID_DATASOURCE")
        return cls("probe" if probe else dispatch_id(body), task_type, timeout, script,
                   source, body.get("shellAuthorized") is True, probe)


def dispatch_id(body: dict) -> str:
    """派發碼是重試去重鍵，不作路徑或外部命令參數。"""
    key = body.get("dispatchId")
    if not isinstance(key, str) or not re.fullmatch(r"[A-Za-z0-9_-]{1,64}", key):
        raise TaskExecutionException("INVALID_DISPATCH_ID")
    return key


def sql_stats(record: str | None) -> dict[str, str | int] | None:
    """僅解碼已知版本的單一計數。匿名管線及 SQLite 共用格式，舊資料不回推。"""
    if not isinstance(record, str):
        return None
    if record == "v1 UNKNOWN":
        return {"version": 1, "resultSet": "UNKNOWN"}
    match = re.fullmatch(r"v1 (PRESENT|NONE)(?: (0|[1-9][0-9]{0,18}))?", record)
    if not match:
        return None
    kind, count = match.groups()
    result = {"version": 1, "resultSet": kind}
    if count is not None:
        if int(count) >= 2**63:
            return None
        result["returnedRows" if kind == "PRESENT" else "affectedRows"] = int(count)
    return result


@dataclass(frozen=True)
class TaskExecutionResult:
    """完成嘗試的摘要，錯誤時不聲稱任何外部寫入已回滾。"""

    status: TaskExecutionStatus
    affected_rows: int = 0
    error_code: str | None = None
    stats: str | None = None


@dataclass(frozen=True)
class TaskExecutionLog:
    """從 1 遞增的單一派發日誌片段。"""

    seq: int
    message: str


@dataclass(frozen=True)
class TaskExecutionContext:
    """執行緒內的短生命週期資源。時間上限使用單調時鐘，與伺服器校時無關。"""

    request: TaskExecutionRequest
    directory: Path
    deadline: float
    cancelled: threading.Event
    log: Callable[[str], None]

    def interrupted(self) -> TaskExecutionStatus | None:
        """優先保留明確的人工停止原因，禁止將人工終止判斷為可重試逾時。"""
        if self.cancelled.is_set():
            return TaskExecutionStatus.KILLED
        if time.monotonic() >= self.deadline:
            return TaskExecutionStatus.TIMEOUT
        return None


class TaskTypeExecutor(Protocol):
    """每次派發由工廠建立新實例。validate 不配置資源，prepare 起必定呼叫 cleanup。

    execute 應定期檢查 context.interrupted，cancel 允許從另一執行緒重入，
    只能通知這次派發。實際進程樹關閉由持有資源的執行緒完成。
    """

    type: str
    capabilities: frozenset[str]

    def validate(self, request: TaskExecutionRequest) -> None:
        """同步驗證派發，拒絕時不得建立外部作業。"""
        ...

    def prepare(self, context: TaskExecutionContext) -> None:
        """配置獨立目錄內的短期資源。"""
        ...

    def execute(self, context: TaskExecutionContext) -> TaskExecutionResult:
        """執行一次並回傳實際狀態。"""
        ...

    def cancel(self) -> None:
        """通知正在執行的派發停止。"""
        ...

    def cleanup(self) -> None:
        """釋放本次嘗試資源，無法確認成功須拋出例外。"""
        ...


class TaskTypeExecutorRegistry:
    """啟動時註冊工廠，開始服務後只讀。保留未註冊任務類型的拒絕行為。"""

    def __init__(self) -> None:
        self._factories: dict[str, Callable[[], TaskTypeExecutor]] = {}

    def register(self, factory: Callable[[], TaskTypeExecutor]) -> None:
        """拒絕覆蓋既有類型，避免以同名外掛繞過執行安全策略。"""
        name = factory().type
        if not re.fullmatch(r"[A-Z][A-Z_0-9]*", name) or name in self._factories:
            raise ValueError("Invalid or duplicate executor type")
        self._factories[name] = factory

    def create(self, request: TaskExecutionRequest) -> TaskTypeExecutor:
        """每次皆重新建立並驗證，探針只可交由明確支援此能力的執行器。"""
        factory = self._factories.get(request.task_type)
        if factory is None:
            raise TaskExecutionException("UNSUPPORTED_TASK_TYPE")
        executor = factory()
        if request.probe and "probe" not in executor.capabilities:
            raise TaskExecutionException("PROBE_UNSUPPORTED")
        executor.validate(request)
        return executor
