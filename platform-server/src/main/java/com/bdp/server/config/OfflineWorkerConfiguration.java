package com.bdp.server.config;

import com.bdp.common.exception.BdpException;
import com.bdp.feature.service.IsolatedWorkerBackfillExecutor;
import com.bdp.offline.WorkerGateway;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.util.Map;
import java.util.Set;

/** 離線工作通道只接受有 mTLS 的 Worker，即使既有回補採開發模式也不得回退。 */
@Configuration(proxyBeanMethods = false)
public class OfflineWorkerConfiguration {
    private static final String IDENTITY_UNAVAILABLE = "CLUSTER_IDENTITY_UNAVAILABLE";
    private static final ObjectReader ERROR_READER = new ObjectMapper().reader()
            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    private static final String PREFIX = "bdp.backfill.worker.";
    private static final Set<String> STATES = Set.of("RUNNING", "CANCEL_REQUESTED",
            "SUCCESS", "KILLED", "FAILED", "TIMEOUT", "LOST");
    private static final Set<String> RETRYABLE_READ_ACTIONS = Set.of("probe", "heartbeat");
    private static final int MAX_TRANSIENT_RETRIES = 2;
    private static final long INITIAL_BACKOFF_MS = 150L;
    private static final long MAX_RETRY_BUDGET_MS = 2500L;

    @FunctionalInterface
    interface OfflineTransport {
        HttpResponse<String> sendOffline(Map<String, Object> payload)
                throws IOException, GeneralSecurityException, InterruptedException;
    }

    /**
     * 建立執行緒安全且只允許固定離線路徑的通道。缺少設定時舊功能仍可啟動，
     * 實際呼叫離線 API 則拒絕。請求超時只管派發與查詢，不限制腳本本身的執行期限。
     *
     * @param env 既有回補通道設定
     * @param mapper 平臺 JSON 序列化器
     * @return 不會轉送原始例外或請求內容的 Worker 介面
     */
    @Bean
    public WorkerGateway offlineWorkerGateway(Environment env, ObjectMapper mapper) {
        String certificate = env.getProperty(PREFIX + "client-cert-path", "");
        String key = env.getProperty(PREFIX + "client-key-path", "");
        if (certificate.isBlank() || key.isBlank()) return unavailable();
        try {
            var client = new IsolatedWorkerBackfillExecutor(mapper,
                    env.getProperty(PREFIX + "url", ""), env.getProperty(PREFIX + "shared-secret", ""),
                    env.getProperty(PREFIX + "ca-cert-path", ""), env.getProperty(PREFIX + "ca-cert-pem", ""),
                    certificate, key, 10);
            return payload -> call(client, mapper, payload);
        } catch (IllegalStateException invalidConfiguration) {
            return unavailable();
        }
    }

    private static WorkerGateway unavailable() {
        return payload -> {
            throw new BdpException("WORKER_NOT_CONFIGURED", "離線執行需要有效的雙向 TLS 與簽章設定", 503);
        };
    }

    private static JsonNode call(IsolatedWorkerBackfillExecutor client, ObjectMapper mapper,
                                 Map<String, Object> payload) {
        return callWithRetry(client::sendOffline, mapper, payload, INITIAL_BACKOFF_MS, MAX_RETRY_BUDGET_MS);
    }

    /**
     * Bounded, safe retry for read-only preflight/health actions ({@code probe}, {@code heartbeat})
     * when a stale pooled HTTP/1.1 connection or transient worker 503 occurs.
     * Never retries mutating actions, never retries 4xx denials, and never masks a genuinely offline worker.
     */
    static JsonNode callWithRetry(OfflineTransport transport, ObjectMapper mapper,
                                  Map<String, Object> payload, long initialBackoffMs, long maxBudgetMs) {
        String action = payload == null ? "" : String.valueOf(payload.getOrDefault("action", ""));
        int maxRetries = RETRYABLE_READ_ACTIONS.contains(action) ? MAX_TRANSIENT_RETRIES : 0;
        long deadlineNanos = System.nanoTime() + Math.max(0L, maxBudgetMs) * 1_000_000L;

        for (int attempt = 0; ; attempt++) {
            try {
                HttpResponse<String> response = transport.sendOffline(payload);
                int status = response.statusCode();
                if (status != 200) {
                    boolean transientHttp = status == 503 || status == 502 || status == 504;
                    if (transientHttp && attempt < maxRetries && System.nanoTime() < deadlineNanos) {
                        sleepBackoff(initialBackoffMs, attempt, deadlineNanos);
                        continue;
                    }
                    throw rejection(status, response.body(), payload);
                }
                JsonNode result = mapper.readTree(response.body());
                if (!valid(result, payload)) {
                    throw new BdpException("WORKER_PROTOCOL", "回應與派發不符", 502);
                }
                return result;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new BdpException("WORKER_INTERRUPTED", "執行節點請求中斷", 503);
            } catch (IOException failed) {
                if (attempt < maxRetries && System.nanoTime() < deadlineNanos) {
                    try {
                        sleepBackoff(initialBackoffMs, attempt, deadlineNanos);
                        continue;
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new BdpException("WORKER_INTERRUPTED", "執行節點請求中斷", 503);
                    }
                }
                throw new BdpException("WORKER_UNAVAILABLE", "無法確認執行節點回應", 503);
            } catch (GeneralSecurityException failed) {
                throw new BdpException("WORKER_UNAVAILABLE", "無法確認執行節點回應", 503);
            }
        }
    }

    private static void sleepBackoff(long initialBackoffMs, int attempt, long deadlineNanos) throws InterruptedException {
        if (initialBackoffMs <= 0L) return;
        long remainingMs = Math.max(0L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
        long delayMs = Math.min(initialBackoffMs * (1L << Math.min(attempt, 3)), remainingMs);
        if (delayMs > 0L) {
            Thread.sleep(delayMs);
        }
    }

    /** 僅在雙向 TLS 通道收到拒絕後辨識固定代碼，不傳遞回應、解析例外或驅動訊息。 */
    static BdpException rejection(int status, String body, Map<String, Object> payload) {
        if (status == 403 && "probe".equals(payload.get("action"))
                && "STARROCKS_SQL".equals(payload.get("type")) && body != null) {
            try {
                JsonNode error = ERROR_READER.readTree(body);
                if (error != null && error.isObject() && "FAILED".equals(error.path("status").textValue())
                        && IDENTITY_UNAVAILABLE.equals(error.path("errorCode").textValue())) {
                    return new BdpException(IDENTITY_UNAVAILABLE, "無法核對 StarRocks 實體叢集身分，請核對受信任的來源設定", 403);
                }
            } catch (IOException invalidResponse) {
                // 維持一般拒絕，不記錄原文。
            }
        }
        return switch (status) {
            case 404 -> new BdpException("DISPATCH_NOT_FOUND", "找不到指定派發紀錄", 404);
            case 409 -> new BdpException("DISPATCH_CONFLICT", "派發碼與原請求不一致", 409);
            case 429 -> new BdpException("WORKER_BUSY", "執行節點已達容量上限", 429);
            case 400, 401, 403 -> new BdpException("WORKER_FORBIDDEN", "執行節點拒絕操作或來源", 403);
            default -> new BdpException("WORKER_UNAVAILABLE", "執行節點無法提供服務", 503);
        };
    }

    private static boolean valid(JsonNode result, Map<String, Object> payload) {
        if (result == null || !result.isObject()) return false;
        if ("probe".equals(payload.get("action"))) return "SUCCESS".equals(result.path("status").asText());
        if (result.path("workerId").asText("").isBlank() || result.path("heartbeat").asLong() <= 0
                || result.path("capacity").asInt() <= 0) return false;
        if ("heartbeat".equals(payload.get("action"))) return true;
        return result.path("dispatchId").asText().equals(payload.get("dispatchId"))
                && STATES.contains(result.path("status").asText()) && result.path("logs").isArray()
                && result.path("logs").size() <= 32 && result.path("hasMore").isBoolean();
    }
}
