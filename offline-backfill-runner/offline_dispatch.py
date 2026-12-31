"""既有 mTLS Worker 的非同步派發、重啟去重、日誌與取消。"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import re
import sqlite3
import subprocess
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from dataclasses import asdict
from pathlib import Path
from typing import BinaryIO

from offline_executor import (
    TaskExecutionContext,
    TaskExecutionException,
    TaskExecutionLog,
    TaskExecutionRequest,
    TaskExecutionResult,
    TaskTypeExecutor,
    TaskTypeExecutorRegistry,
    dispatch_id,
    sql_stats,
)
from offline_executor import TaskExecutionStatus as Status

LOGGER = logging.getLogger("bdp.offline")
LOG_PIECES = 128
LOG_CHARS = 1024
PAGE_SIZE = 32
RETENTION_SECONDS = 7 * 86400
_MAX_CURSOR = 2 ** 63 - 1
_SENSITIVE = re.compile(
    r"(?i)(password|passwd|pwd|secret|token|authorization|credential|api[-_]?key|"
    r"private key|://\S+@|bearer\s+|eyJ[\w-]{8,}\.[\w-]{8,}\.)"
)


def _exclusive_lock(file: BinaryIO) -> None:
    """同一路徑只允許一個 Worker，防止第二個進程將仍在執行的嘗試標成失聯。"""
    if os.name == "nt":
        import msvcrt

        msvcrt.locking(file.fileno(), msvcrt.LK_NBLCK, 1)
    else:
        import fcntl

        fcntl.flock(file, fcntl.LOCK_EX | fcntl.LOCK_NB)


class OfflineDispatcher:
    """短交易序列化狀態，外部 I/O 不佔資料庫鎖。派發碼永久保留，日誌限量且到期清理。"""

    def __init__(self, root: Path, worker_id: str, capacity: int,
                 registry: TaskTypeExecutorRegistry, secret: str) -> None:
        if not root.is_absolute() or not re.fullmatch(r"[\w.-]{1,128}", worker_id):
            raise ValueError("Invalid offline worker configuration")
        if not 1 <= capacity <= 32:
            raise ValueError("Invalid worker capacity")
        root.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.root = root
        self.worker_id = worker_id
        self.capacity = capacity
        self._secret = secret
        self._registry = registry
        self._lock = threading.RLock()
        self._slots = threading.BoundedSemaphore(capacity)
        self._active: dict[str, tuple[threading.Event, TaskTypeExecutor]] = {}
        self._pool = ThreadPoolExecutor(capacity, thread_name_prefix="offline")
        self._closed = False
        self._unhealthy = False
        self._file = (root / "worker.lock").open("a+b")
        try:
            _exclusive_lock(self._file)
            self._db = sqlite3.connect(root / "dispatch.sqlite", check_same_thread=False)
            with self._db:
                self._db.execute("""CREATE TABLE IF NOT EXISTS attempt(
                    id TEXT PRIMARY KEY, digest TEXT NOT NULL, status TEXT NOT NULL,
                    affected INTEGER DEFAULT 0, error TEXT, finished INTEGER, stats TEXT)""")
                # The exclusive worker lock serializes upgrades. Older releases
                # read and write named columns, leaving this nullable field alone.
                if not any(c[1] == "stats" for c in self._db.execute("PRAGMA table_info(attempt)")):
                    self._db.execute("ALTER TABLE attempt ADD COLUMN stats TEXT")
                self._db.execute("""CREATE TABLE IF NOT EXISTS log(
                    id TEXT, seq INTEGER, message TEXT, PRIMARY KEY(id,seq))""")
                self._db.execute("CREATE INDEX IF NOT EXISTS expiry ON attempt(finished)")
                # 進程死亡後，外部 SQL 可能已提交。保留 tombstone，要求資料負責人核對。
                self._db.execute("""UPDATE attempt SET status='LOST',error='WORKER_RESTART',
                    finished=? WHERE status IN ('RUNNING','CANCEL_REQUESTED')""", (int(time.time()),))
                self._expire()
        except (OSError, sqlite3.Error):
            if hasattr(self, "_db"):
                self._db.close()
            self._file.close()
            raise

    def _expire(self) -> None:
        """每輪只回收小批日誌，保留原摘要供重播校驗。finished 為 UTC 秒。"""
        # 已到期的紀錄將清理時間歸零，避免每次從最舊的派發碼開始全表掃描。
        expired = self._db.execute(
            "SELECT id FROM attempt WHERE finished>0 AND finished<? ORDER BY finished LIMIT 32",
            (int(time.time()) - RETENTION_SECONDS,)).fetchall()
        self._db.executemany("DELETE FROM log WHERE id=?", expired)
        self._db.executemany("UPDATE attempt SET finished=0 WHERE id=?", expired)

    def close(self) -> None:
        """關閉派發入口，先通知所有嘗試停止，再等待執行緒回收各自的進程樹。"""
        with self._lock:
            if self._closed:
                return
            self._closed = True
            for event, executor in self._active.values():
                event.set()
                executor.cancel()
        self._pool.shutdown(wait=True)
        self._db.close()
        self._file.close()

    def handle(self, body: dict) -> dict:
        """接收已完成 mTLS、HMAC 與 nonce 驗證的 JSON。回覆不包含腳本或來源設定。"""
        # 受理前先比對綁定節點。故障切換或重新解析 DNS 後，另一節點的本機去重庫
        # 無法辨識先前的派發，不能等到執行後再由 Master 發現身份不符。
        if body.get("workerId", self.worker_id) != self.worker_id:
            raise TaskExecutionException("WORKER_CHANGED", 409)
        action = body.get("action")
        after = body.get("after", 0)
        if type(after) is not int or not 0 <= after <= _MAX_CURSOR:
            raise TaskExecutionException("INVALID_LOG_CURSOR")
        if action not in ("submit", "cancel", "status", "heartbeat", "probe"):
            raise TaskExecutionException("INVALID_ACTION")
        if action == "probe":
            # 探針也受容量限制；持有名額至驅動與進程都釋放，不建立業務實例。
            request = TaskExecutionRequest.parse(body)
            executor = self._registry.create(request)
            with self._lock:
                self._reserve()
                future = self._pool.submit(self._run, request, executor, threading.Event())
            result = future.result()
            if result.status != Status.SUCCESS:
                raise TaskExecutionException(result.error_code or "PROBE_FAILED", 403)
            return {"status": "SUCCESS"}
        with self._lock:
            if self._closed:
                raise TaskExecutionException("WORKER_STOPPING", 503)
            if self._unhealthy and action != "cancel":
                raise TaskExecutionException("STATE_UNAVAILABLE", 503)
            snapshot = {"workerId": self.worker_id, "capacity": self.capacity,
                        "heartbeat": time.time_ns() // 1_000_000}
            if action == "heartbeat":
                return snapshot
            key = dispatch_id(body)
            if action == "submit":
                self._submit(body, key)
            elif action == "cancel" and key in self._active:
                with self._db:
                    self._db.execute("UPDATE attempt SET status='CANCEL_REQUESTED' "
                                     "WHERE id=? AND status='RUNNING'", (key,))
                event, executor = self._active[key]
                event.set()
                executor.cancel()
            row = self._db.execute(
                "SELECT status,affected,error,stats FROM attempt WHERE id=?", (key,)).fetchone()
            if row is None:
                raise TaskExecutionException("DISPATCH_NOT_FOUND", 404)
            logs = self._db.execute("SELECT seq,message FROM log WHERE id=? AND seq>? "
                                    "ORDER BY seq LIMIT ?", (key, after, PAGE_SIZE + 1)).fetchall()
            if row[0] == Status.SUCCESS.value and (stats := sql_stats(row[3])):
                snapshot["stats"] = stats
            return dict(snapshot, dispatchId=key, status=row[0], affectedRows=row[1],
                        errorCode=row[2], hasMore=len(logs) > PAGE_SIZE,
                        logs=[asdict(TaskExecutionLog(*entry)) for entry in logs[:PAGE_SIZE]])

    def _reserve(self) -> None:
        if self._closed:
            raise TaskExecutionException("WORKER_STOPPING", 503)
        if self._unhealthy:
            raise TaskExecutionException("STATE_UNAVAILABLE", 503)
        if not self._slots.acquire(blocking=False):
            raise TaskExecutionException("WORKER_BUSY", 429)

    def _submit(self, body: dict, key: str) -> None:
        """先持久化受理紀錄再下發。相同派發碼只可查詢相同請求，避免重播雙寫。"""
        request = TaskExecutionRequest.parse(body)
        canonical = json.dumps(asdict(request), sort_keys=True, separators=(",", ":"))
        digest = hashlib.sha256(canonical.encode()).hexdigest()
        existing = self._db.execute("SELECT digest FROM attempt WHERE id=?", (key,)).fetchone()
        if existing:
            if existing[0] != digest:
                raise TaskExecutionException("DISPATCH_CONFLICT", 409)
            return
        executor = self._registry.create(request)
        self._reserve()
        event = threading.Event()
        try:
            with self._db:
                self._expire()
                self._db.execute("INSERT INTO attempt(id,digest,status) VALUES(?,?,'RUNNING')",
                                 (key, digest))
            self._active[key] = (event, executor)
            self._pool.submit(self._run, request, executor, event)
        except (sqlite3.Error, RuntimeError):
            self._slots.release()
            self._active.pop(key, None)
            raise

    def _run(self, request: TaskExecutionRequest, executor: TaskTypeExecutor,
             event: threading.Event) -> TaskExecutionResult:
        seq = 0
        inside_key = False

        def append(message: str) -> None:
            """先遮蔽跨片段機密再記序號，探針及超額輸出不入庫。"""
            nonlocal seq, inside_key
            if request.probe or seq >= LOG_PIECES:
                return
            seq += 1
            # 完整行先遮罩再切片。超長及敏感行直接捨棄內容，避免分段洩漏。
            if seq == LOG_PIECES:
                message = "[LOG_LIMIT]"
            elif inside_key or "-----BEGIN " in message:
                inside_key = "-----END " not in message
                message = "[REDACTED]"
            elif len(message) > LOG_CHARS or _SENSITIVE.search(message):
                message = "[REDACTED]"
            else:
                message = message.replace(self._secret, "***")
            with self._lock, self._db:
                self._db.execute("INSERT INTO log VALUES(?,?,?)", (request.dispatch_id, seq, message))

        result = TaskExecutionResult(Status.LOST, error_code="EXECUTOR_FAILURE")
        try:
            with tempfile.TemporaryDirectory(prefix="attempt-", dir=self.root) as name:
                context = TaskExecutionContext(request, Path(name),
                                               time.monotonic() + request.timeout_seconds,
                                               event, append)
                try:
                    executor.prepare(context)
                    interrupted = context.interrupted()
                    result = (TaskExecutionResult(interrupted) if interrupted
                              else executor.execute(context))
                finally:
                    executor.cleanup()
        except TaskExecutionException as exc:
            result = TaskExecutionResult(Status.FAILED, error_code=exc.code)
        except (OSError, RuntimeError, ValueError, LookupError, sqlite3.Error, subprocess.SubprocessError) as exc:
            # SPI 邊界禁止第三方驅動例外原文進入控制面。清理失敗不允許回報成功。
            LOGGER.error("Worker execution failure: %s", type(exc).__name__)
            result = TaskExecutionResult(Status.LOST, error_code="EXECUTOR_FAILURE")
        finally:
            with self._lock:
                self._slots.release()
                if not request.probe:
                    self._active.pop(request.dispatch_id, None)
                    try:
                        with self._db:
                            stats = result.stats if result.status == Status.SUCCESS and sql_stats(result.stats) else None
                            self._db.execute("UPDATE attempt SET status=?,affected=?,error=?,"
                                             "finished=?,stats=? WHERE id=?",
                                             (result.status.value, result.affected_rows,
                                              result.error_code, int(time.time()), stats, request.dispatch_id))
                    except sqlite3.Error as exc:
                        # 若外部動作已結束而終態未持久化，禁止以舊 RUNNING 回覆心跳。
                        # 讓 Master 明確標示失聯，修復資料庫並重啟後再查核。
                        self._unhealthy = True
                        LOGGER.error("Worker state unavailable: %s", type(exc).__name__)
        return result
