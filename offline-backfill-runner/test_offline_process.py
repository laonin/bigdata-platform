"""隔離生命週期。Windows 以合成資料驗證 Job，Linux 使用進程組。"""

from __future__ import annotations

import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest.mock import patch

import worker_server
from offline_executor import (
    TaskExecutionContext,
    TaskExecutionException,
    TaskExecutionRequest,
)
from offline_process import ProcessExecutor, ProcessRuntime, ScriptExecutor, child_env


class SyntheticExecutor(ProcessExecutor):
    """只在此測試注入的受信任命令。生產註冊表絕不允許本機腳本降級。"""

    def prepare(self, context: TaskExecutionContext) -> None:
        self._command = [sys.executable, "-I", "-u", "-X", "utf8", "-"]
        self._input = context.request.script.encode()


class ProcessTest(unittest.TestCase):
    def setUp(self) -> None:
        self.runtime = ProcessRuntime(sys.executable, worker_server.WindowsJob,
                                      worker_server.terminate_process_tree)
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.logs: list[str] = []
        self.secret = secrets.token_hex()
        self.event = threading.Event()

    def run_process(self, script: str, timeout: int = 8) -> str:
        executor = SyntheticExecutor("PYTHON", self.runtime)
        request = TaskExecutionRequest("example", "PYTHON", timeout, script)
        with tempfile.TemporaryDirectory(dir=self.root) as directory:
            context = TaskExecutionContext(request, Path(directory), time.monotonic() + timeout,
                                           self.event, self.logs.append)
            try:
                executor.prepare(context)
                return executor.execute(context).status.value
            finally:
                executor.cleanup()

    def test_whitelist_independent_directory_and_cleanup(self) -> None:
        with patch.dict(os.environ, BDP_WORKER_SHARED_SECRET=self.secret):
            self.assertNotIn(self.secret, child_env(self.root).values())
            for _ in range(2):
                self.assertEqual("SUCCESS", self.run_process(
                    "import os\nprint(os.getcwd())\nprint(os.getenv('BDP_WORKER_SHARED_SECRET'))"))
        self.assertEqual(["None", "None"], self.logs[1::2])
        self.assertNotEqual(self.logs[0], self.logs[2])
        self.assertFalse(any(self.root.iterdir()))

    def test_failure_and_unterminated_long_line(self) -> None:
        self.assertEqual("FAILED", self.run_process(
            "print('x'*12000)\nraise ValueError('synthetic')"))
        self.assertEqual("[LINE_LIMIT]", self.logs[0])
        self.assertTrue(any("ValueError" in line for line in self.logs))

    def test_timeout_kills_child_tree(self) -> None:
        # 子進程持有 stdout。若只終止父進程，讀取執行緒不會收到 EOF，測試將失敗。
        script = ("import sys,subprocess,time\n"
                  "subprocess.Popen([sys.executable, '-c','import time;time.sleep(30)'])\n"
                  "print('child ready')\n"
                  "time.sleep(30)")
        self.assertEqual("TIMEOUT", self.run_process(script, 2))
        self.assertIn("child ready", self.logs)

    def test_cancel(self) -> None:
        timer = threading.Timer(0.5, self.event.set)
        timer.start()
        try:
            self.assertEqual("KILLED", self.run_process("import time\ntime.sleep(30)"))
        finally:
            timer.cancel()

    def test_shell_requires_switch_permission_and_sandbox(self) -> None:
        with patch.dict(os.environ, clear=True):
            authorized = TaskExecutionRequest("id", "SHELL", 1, "echo fixture", shell_authorized=True)
            denied = TaskExecutionRequest("id", "SHELL", 1, "echo fixture")
            with self.assertRaisesRegex(TaskExecutionException, "SHELL_DISABLED"):
                ScriptExecutor("SHELL", self.runtime).validate(authorized)
            os.environ["BDP_SCHEDULER_SHELL_ENABLED"] = "true"
            with self.assertRaisesRegex(TaskExecutionException, "SHELL_DISABLED"):
                ScriptExecutor("SHELL", self.runtime).validate(denied)
            with self.assertRaisesRegex(TaskExecutionException, "ISOLATION_REQUIRED"):
                ScriptExecutor("SHELL", self.runtime).validate(authorized)

    def test_container_limits_and_shell_command(self) -> None:
        request = TaskExecutionRequest("id", "SHELL", 1, "echo fixture", shell_authorized=True)
        with patch.dict(os.environ, BDP_SCHEDULER_SHELL_ENABLED="true",
                        BDP_OFFLINE_PODMAN=sys.executable,
                        BDP_OFFLINE_SCRIPT_IMAGE="synthetic@sha256:" + "a" * 64):
            executor = ScriptExecutor("SHELL", self.runtime)
            executor.validate(request)
            context = TaskExecutionContext(request, self.root, time.monotonic() + 1,
                                           self.event, self.logs.append)
            executor.prepare(context)
            for argument in ("--cpus=1", "--memory=512m", "--network=none", "--cap-drop=ALL",
                             "--entrypoint=/bin/sh", "--read-only", "--pids-limit=32"):
                self.assertIn(argument, executor._command)
            self.assertNotIn(request.script, executor._command)
            with patch("subprocess.run") as remove:
                remove.return_value.returncode = 1
                executor.cleanup()
                rm, exists = remove.call_args_list
                self.assertIn(executor._container, rm.args[0])
                self.assertTrue(rm.kwargs["check"])
                grace = int(rm.args[0][rm.args[0].index("--time")+1])
                self.assertGreater(rm.kwargs["timeout"], grace)
                self.assertEqual(exists.args[0][1:], ["container", "exists", executor._container])

    def test_synthetic_shell_only(self) -> None:
        shell = shutil.which("sh")
        if not shell:
            self.skipTest("POSIX shell not installed")
        request = TaskExecutionRequest("id", "SHELL", 4, "echo fixture\n", shell_authorized=True)
        context = TaskExecutionContext(request, self.root, time.monotonic() + 4,
                                       self.event, self.logs.append)
        executor = ProcessExecutor("SHELL", self.runtime)
        executor._command = [shell, "-s"]
        executor._input = request.script.encode()
        try:
            self.assertEqual("SUCCESS", executor.execute(context).status.value)
            self.assertEqual(["fixture"], self.logs)
        finally:
            executor.cleanup()


    def test_container_cleanup_verifies_even_after_timeout(self) -> None:
        timeout = subprocess.TimeoutExpired("engine", 12)
        for code in (0, 1, 125):
            check = subprocess.CompletedProcess([], code)
            executor = ScriptExecutor("PYTHON", self.runtime)
            executor._container = "synthetic"
            executor._input = b"temporary"
            with self.subTest(code=code), patch("subprocess.run", side_effect=[timeout, check] * 2) as run:
                if code == 1:
                    executor.cleanup()
                    self.assertEqual(run.call_count, 2)
                else:
                    with self.assertRaisesRegex(RuntimeError, "CLEANUP_UNCONFIRMED"):
                        executor.cleanup()
                    self.assertEqual(run.call_count, 4)
                self.assertEqual(executor._input, b"")

    def test_missing_container_limits_stop_before_stdin(self) -> None:
        import io
        from offline_process import PYTHON_GATE, LIMITS_MISSING
        good = {"cpu.max": "100000 100000", "memory.max": "536870912",
                "memory.swap.max": "0", "pids.max": "32"}
        for changed in [None, {}, *({key: "max"} for key in good), {"cpu.max": "200000 100000"}]:
            def read(path, **kwargs):
                if changed is None:
                    raise FileNotFoundError
                return io.StringIO({**good, **changed}[path.split("/")[-1]])
            with self.subTest(changed=changed), patch("builtins.open", read), patch("os.execv") as start, \
                    patch("builtins.print") as report:
                if changed == {}:
                    exec(PYTHON_GATE, {})
                    start.assert_called_once()
                else:
                    with self.assertRaises(SystemExit):
                        exec(PYTHON_GATE, {})
                    start.assert_not_called()
                    report.assert_called_once_with(LIMITS_MISSING, flush=True)
