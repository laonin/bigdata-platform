"""只供 Java 整合測試。臨時 TLS 憑證、回環動態埠及無外部資料源的合成工作。"""

import os
import sys
import threading
from pathlib import Path

import worker_server
from offline_dispatch import OfflineDispatcher
from offline_executor import TaskTypeExecutorRegistry
from test_offline_executor import EchoExecutor
from test_worker_server import generate_ephemeral_pki


def main() -> None:
    """測試 JVM 釋放標準輸入時停止服務。金鑰不經命令列或標準輸出。"""
    root = Path(sys.argv[1])
    certs = generate_ephemeral_pki(root)
    tls, mtls = worker_server.create_server_ssl_context(
        str(certs["server_cert"]), str(certs["server_key"]), str(certs["ca_cert"]))
    secret = os.environ["BDP_BRIDGE_TEST_SECRET"]
    config = worker_server.WorkerConfig(secret, Path(worker_server.__file__), mtls_enabled=mtls)
    registry = TaskTypeExecutorRegistry()
    registry.register(EchoExecutor)
    with worker_server.BackfillWorkerHTTPServer(("127.0.0.1", 0), config, tls) as server:
        server.enable_offline(OfflineDispatcher(root, "bridge-test", 1, registry, secret))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        (root / "ready.tmp").write_text(str(server.server_port), encoding="ascii")
        (root / "ready.tmp").replace(root / "port")
        try:
            sys.stdin.read(1)
        finally:
            server.shutdown()


if __name__ == "__main__":
    main()
