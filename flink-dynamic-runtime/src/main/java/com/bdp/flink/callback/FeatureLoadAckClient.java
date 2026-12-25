package com.bdp.flink.callback;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Serializable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Task 3.5: Idempotent HTTP callback client notifying the BDP Feature Platform at
 * `POST /api/v1/features/callback/load-ack` with exponential backoff retries.
 *
 * Payload matches Phase 2 `FeatureLoadAckRequest` 100% identically:
 *   { featureId, featureVersion, jobId, subtaskIndex, totalSubtasks, ackStatus, message }
 */
public class FeatureLoadAckClient implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(FeatureLoadAckClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String platformBaseUrl;
    private final int maxRetries;
    private final long initialBackoffMs;
    private final long timeoutMs;

    private transient HttpClient httpClient;

    public FeatureLoadAckClient(String platformBaseUrl) {
        this(platformBaseUrl, 4, 300L, 5000L);
    }

    public FeatureLoadAckClient(String platformBaseUrl, int maxRetries, long initialBackoffMs, long timeoutMs) {
        this.platformBaseUrl = platformBaseUrl == null ? "" : platformBaseUrl.trim();
        this.maxRetries = Math.max(1, maxRetries);
        this.initialBackoffMs = Math.max(50L, initialBackoffMs);
        this.timeoutMs = Math.max(500L, timeoutMs);
    }

    public boolean isEnabled() {
        return !platformBaseUrl.isBlank();
    }

    public boolean sendAck(long featureId,
                           int featureVersion,
                           String jobId,
                           int subtaskIndex,
                           int totalSubtasks,
                           String ackStatus,
                           String message) {
        if (!isEnabled()) {
            return true;
        }
        String base = platformBaseUrl.endsWith("/")
                ? platformBaseUrl.substring(0, platformBaseUrl.length() - 1)
                : platformBaseUrl;
        String endpoint = base + "/api/v1/features/callback/load-ack";

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("featureId", featureId);
        payload.put("featureVersion", featureVersion);
        payload.put("jobId", jobId);
        payload.put("subtaskIndex", subtaskIndex);
        payload.put("totalSubtasks", totalSubtasks);
        payload.put("ackStatus", ackStatus);
        payload.put("message", message);

        String jsonBody;
        try {
            jsonBody = MAPPER.writeValueAsString(payload);
        } catch (Exception ex) {
            LOG.error("Failed to serialize ACK payload for featureId={}: {}", featureId, ex.getMessage());
            return false;
        }

        HttpClient client = getClient();
        long backoff = initialBackoffMs;
        for (int attempt = 1; attempt <= maxRetries; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(endpoint))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofMillis(timeoutMs))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                        .build();
                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    LOG.info("ACK delivered to platform: featureId={}, v={}, jobId={}, subtask={}/{}, status={}",
                            featureId, featureVersion, jobId, subtaskIndex, totalSubtasks, ackStatus);
                    return true;
                }
                LOG.warn("ACK attempt {}/{} returned HTTP {}: {}", attempt, maxRetries, resp.statusCode(), resp.body());
            } catch (Exception ex) {
                LOG.warn("ACK attempt {}/{} failed for {}: {}", attempt, maxRetries, endpoint, ex.getMessage());
            }

            if (attempt < maxRetries) {
                try {
                    Thread.sleep(backoff);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                backoff = Math.min(backoff * 2L, 5000L);
            }
        }
        return false;
    }

    private HttpClient getClient() {
        if (httpClient == null) {
            httpClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(timeoutMs))
                    .build();
        }
        return httpClient;
    }
}
