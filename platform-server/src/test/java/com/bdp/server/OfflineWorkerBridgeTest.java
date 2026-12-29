package com.bdp.server;

import com.bdp.common.exception.BdpException;
import com.bdp.server.config.OfflineWorkerConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 使用臨時 CA 與回環動態埠，直接驗證 Java 傳送位元組與 Python 驗章契約。 */
class OfflineWorkerBridgeTest {
    private static final String PREFIX = "bdp.backfill.worker.";
    private final OfflineWorkerConfiguration config = new OfflineWorkerConfiguration();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void incompleteConfigurationNeverRunsLocally() {
        var gateway = config.offlineWorkerGateway(new MockEnvironment(), mapper);
        var error = assertThrows(BdpException.class, () -> gateway.call(Map.of("action", "heartbeat")));
        assertEquals("WORKER_NOT_CONFIGURED", error.getErrorCode());
    }

    @Test
    void mutualTlsHmacDispatchLogsCancelAndRejection(@TempDir Path tmp) throws Exception {
        String secret = UUID.randomUUID().toString();
        Path root = Path.of("..").toAbsolutePath().normalize();
        Path fixture = root.resolve("offline-backfill-runner/bridge_fixture.py");
        String python = System.getenv("BDP_TEST_PYTHON");
        if (python == null) {
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            Path local = root.resolve(windows ? ".venv/Scripts/python.exe" : ".venv/bin/python");
            python = Files.isExecutable(local) ? local.toString() : windows ? "python" : "python3";
        }
        ProcessBuilder builder = new ProcessBuilder(python, "-B", fixture.toString(), tmp.toString());
        builder.environment().put("BDP_BRIDGE_TEST_SECRET", secret);
        builder.redirectError(ProcessBuilder.Redirect.INHERIT);
        Process server = builder.start();
        try {
            Path port = tmp.resolve("port");
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (server.isAlive() && !Files.exists(port) && System.nanoTime() < until) Thread.sleep(50);
            assertTrue(Files.isRegularFile(port), "臨時 Worker 啟動失敗，請檢查 Python 與 OpenSSL");
            var env = new MockEnvironment()
                    .withProperty(PREFIX + "url", "https://127.0.0.1:" + Files.readString(port))
                    .withProperty(PREFIX + "shared-secret", secret)
                    .withProperty(PREFIX + "ca-cert-path", tmp.resolve("ca.crt").toString())
                    .withProperty(PREFIX + "client-cert-path", tmp.resolve("client.crt").toString())
                    .withProperty(PREFIX + "client-key-path", tmp.resolve("client.key").toString());
            var gateway = config.offlineWorkerGateway(env, mapper);
            assertEquals("bridge-test", gateway.call(Map.of("action", "heartbeat")).path("workerId").asText());
            Map<String, Object> submit = Map.of("action", "submit", "type", "ECHO", "script", "wait",
                    "dispatchId", "controlled", "timeoutSeconds", 15);
            assertEquals("RUNNING", gateway.call(submit).path("status").asText());
            assertEquals("RUNNING", gateway.call(submit).path("status").asText());
            Map<String, Object> status = Map.of("action", "status", "dispatchId", "controlled", "after", 0);
            var reading = gateway.call(status);
            for (int i = 0; reading.path("logs").isEmpty() && i < 20; i++) {
                Thread.sleep(20);
                reading = gateway.call(status);
            }
            assertEquals("wait", reading.at("/logs/0/message").asText());
            gateway.call(Map.of("action", "cancel", "dispatchId", "controlled"));
            for (int i = 0; i < 20; i++) {
                reading = gateway.call(status);
                if (reading.path("status").asText().equals("KILLED")) break;
                Thread.sleep(20);
            }
            assertEquals("KILLED", reading.path("status").asText());
            var denied = config.offlineWorkerGateway(
                    env.withProperty(PREFIX + "shared-secret", UUID.randomUUID().toString()), mapper);
            var error = assertThrows(BdpException.class, () -> denied.call(status));
            assertEquals(403, error.getHttpStatus());
            assertFalse(error.getMessage().contains(secret));
        } finally {
            // 僅關閉此測試所建子進程的輸入，讓其排空並回收本身的派發。
            server.getOutputStream().close();
            if (!server.waitFor(10, TimeUnit.SECONDS)) {
                server.destroy();
                fail("測試 Worker 未正常關閉");
            }
        }
    }
}
