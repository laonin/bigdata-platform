"""執行器註冊、拒絕與隔離契約。"""

import threading
import unittest

from offline_executor import (
    TaskExecutionContext,
    TaskExecutionException,
    TaskExecutionRequest,
    TaskExecutionResult,
    TaskExecutionStatus,
    TaskTypeExecutorRegistry,
)


class EchoExecutor:
    """測試專用外掛。執行時只將合成訊息送到指定的日誌介面。"""

    type = "ECHO"
    capabilities = frozenset({"logs"})

    def __init__(self) -> None:
        self.stop = threading.Event()
        self.ready = False

    def validate(self, request: TaskExecutionRequest) -> None:
        if request.datasource:
            raise TaskExecutionException("SOURCE_FORBIDDEN")

    def prepare(self, context: TaskExecutionContext) -> None:
        self.ready = context.directory.is_dir()

    def execute(self, context: TaskExecutionContext) -> TaskExecutionResult:
        if not self.ready:
            raise RuntimeError("missing preparation")
        context.log(context.request.script)
        if context.request.script == "wait":
            self.stop.wait(4)
        return TaskExecutionResult(context.interrupted() or TaskExecutionStatus.SUCCESS)

    def cancel(self) -> None:
        self.stop.set()

    def cleanup(self) -> None:
        self.ready = False


class RegistryTest(unittest.TestCase):
    def setUp(self) -> None:
        self.registry = TaskTypeExecutorRegistry()
        self.registry.register(EchoExecutor)
        self.body = {"action": "submit", "dispatchId": "one", "type": "ECHO",
                     "timeoutSeconds": 1, "script": "synthetic"}

    def test_each_attempt_has_its_own_executor(self) -> None:
        request = TaskExecutionRequest.parse(self.body)
        first = self.registry.create(request)
        second = self.registry.create(request)
        self.assertIsNot(first, second)
        self.assertIn("logs", first.capabilities)
        first.cancel()
        self.assertTrue(first.stop.is_set())
        self.assertFalse(second.stop.is_set())

    def test_duplicate_and_unknown_rejected(self) -> None:
        with self.assertRaises(ValueError):
            self.registry.register(EchoExecutor)
        for name in ("SPARK_SUBMIT", "FLINK_BATCH"):
            with self.assertRaisesRegex(TaskExecutionException, "UNSUPPORTED_TASK_TYPE"):
                self.registry.create(TaskExecutionRequest.parse(dict(self.body, type=name)))

    def test_types_and_capabilities_are_checked(self) -> None:
        for change in ({"dispatchId": "../"}, {"timeoutSeconds": True},
                       {"datasource": {"host": "abc"}}, {"script": " "}):
            with self.assertRaises(TaskExecutionException):
                TaskExecutionRequest.parse(dict(self.body, **change))
        with self.assertRaisesRegex(TaskExecutionException, "PROBE_UNSUPPORTED"):
            self.registry.create(TaskExecutionRequest.parse(dict(self.body, action="probe")))
        self.assertFalse(TaskExecutionRequest.parse(dict(self.body, shellAuthorized="false")).shell_authorized)
