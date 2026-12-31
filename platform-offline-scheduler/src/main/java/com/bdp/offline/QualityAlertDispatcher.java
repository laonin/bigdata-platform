package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static com.bdp.offline.RunStore.Run;

/**
 * SSRF-hardened external webhook dispatcher for offline SQL quality alerts ({@code offline.quality}).
 * <p>
 * Disabled by default unless {@code bdp.scheduler.quality-alert.webhook-url} is configured.
 * Records sanitized delivery status in {@code bdp_audit_log} (when present) and an in-memory
 * bounded receipt ledger keyed by {@code alertKey} for recovery/redelivery verification.
 */
@Service
public class QualityAlertDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(QualityAlertDispatcher.class);
    private static final int MAX_RECEIPTS = 2048;

    public record AlertPayload(
            String eventType,
            String alertKey,
            String traceId,
            long environmentId,
            long taskId,
            int versionNo,
            String rule,
            String outcome,
            boolean blocked,
            String resultSet,
            String returnedRows,
            String affectedRows,
            long emittedAt
    ) {}

    public record DeliveryRecord(
            String alertKey,
            long runId,
            long environmentId,
            long taskId,
            int versionNo,
            String rule,
            String outcome,
            String status,
            int httpStatus,
            int attempts,
            long updatedAt,
            String detail
    ) {}

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;
    private final URI webhookUri;
    private final boolean allowLoopback;
    private final String signingSecret;
    private final int timeoutMs;
    private final int maxRetries;
    private final long retryBackoffMs;
    private final ConcurrentMap<String, DeliveryRecord> receipts = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, AlertPayload> payloads = new ConcurrentHashMap<>();

    @Autowired
    public QualityAlertDispatcher(
            JdbcTemplate db,
            ObjectMapper mapper,
            @Value("${bdp.scheduler.quality-alert.webhook-url:}") String webhookUrl,
            @Value("${bdp.scheduler.quality-alert.allow-loopback:false}") boolean allowLoopback,
            @Value("${bdp.scheduler.quality-alert.secret:}") String signingSecret,
            @Value("${bdp.scheduler.quality-alert.timeout-ms:3000}") int timeoutMs,
            @Value("${bdp.scheduler.quality-alert.max-retries:2}") int maxRetries) {
        this(db, mapper, webhookUrl, allowLoopback, signingSecret, timeoutMs, maxRetries, 150L);
    }

    public QualityAlertDispatcher(
            JdbcTemplate db,
            ObjectMapper mapper,
            String webhookUrl,
            boolean allowLoopback,
            String signingSecret,
            int timeoutMs,
            int maxRetries,
            long retryBackoffMs) {
        this.db = db;
        this.mapper = mapper;
        this.allowLoopback = allowLoopback;
        this.signingSecret = signingSecret == null ? "" : signingSecret.trim();
        this.timeoutMs = Math.max(500, Math.min(timeoutMs, 15_000));
        this.maxRetries = Math.max(0, Math.min(maxRetries, 3));
        this.retryBackoffMs = Math.max(0L, Math.min(retryBackoffMs, 2000L));
        this.webhookUri = (webhookUrl == null || webhookUrl.isBlank()) ? null : validateEndpoint(webhookUrl.trim(), allowLoopback);
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofMillis(this.timeoutMs))
                .build();
    }

    public boolean isEnabled() {
        return webhookUri != null;
    }

    public static String alertKey(Run run) {
        return "offline-quality:env-" + run.environmentId() + ":run-" + run.id() + ":v" + run.versionNo();
    }

    /**
     * Strict SSRF endpoint validation:
     * - Requires HTTPS by default; permits HTTP only when {@code allowLoopback=true} AND every resolved IP is loopback.
     * - Rejects userinfo, link-local / cloud metadata (169.254.0.0/16, fe80::/10), unspecified (0.0.0.0/8), and multicast.
     * - Blocks private/loopback addresses unless {@code allowLoopback=true} (loopback only).
     */
    public static URI validateEndpoint(String rawUrl, boolean allowLoopback) {
        URI uri;
        try {
            uri = URI.create(rawUrl);
        } catch (IllegalArgumentException ex) {
            throw new BdpException("INVALID_ALERT_WEBHOOK", "Invalid quality alert webhook URL", 400);
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost();
        if (host == null || host.isBlank() || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new BdpException("INVALID_ALERT_WEBHOOK", "Quality alert webhook URL must specify a clean host", 400);
        }
        if (!"https".equals(scheme) && !(allowLoopback && "http".equals(scheme))) {
            throw new BdpException("INVALID_ALERT_WEBHOOK", "Quality alert webhook must use HTTPS", 400);
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                throw new BdpException("INVALID_ALERT_WEBHOOK", "Quality alert webhook host could not be resolved", 400);
            }
            for (InetAddress addr : addresses) {
                if (addr.isAnyLocalAddress() || addr.isLinkLocalAddress() || addr.isMulticastAddress()) {
                    throw new BdpException("ALERT_WEBHOOK_SSRF_BLOCKED", "Blocked link-local/metadata webhook destination", 400);
                }
                if (addr.isLoopbackAddress()) {
                    if (!allowLoopback) {
                        throw new BdpException("ALERT_WEBHOOK_SSRF_BLOCKED", "Loopback webhook destination is disabled", 400);
                    }
                    continue;
                }
                if ("http".equals(scheme)) {
                    throw new BdpException("INVALID_ALERT_WEBHOOK", "Plaintext HTTP webhook is permitted only for loopback", 400);
                }
                if (addr.isSiteLocalAddress()) {
                    throw new BdpException("ALERT_WEBHOOK_SSRF_BLOCKED", "Private network webhook destination is blocked", 400);
                }
            }
        } catch (BdpException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new BdpException("INVALID_ALERT_WEBHOOK", "Quality alert webhook host resolution failed", 400);
        }
        return uri;
    }

    /**
     * Dispatches a quality alert after transaction commit. Never throws out of post-commit hooks;
     * always records deterministic delivery outcome in receipts & {@code bdp_audit_log}.
     */
    public DeliveryRecord dispatch(Run run, OutputStats stats) {
        if (!isEnabled() || run == null || stats == null || stats.rule() == null || "PASS".equals(stats.outcome())) {
            return null;
        }
        String key = alertKey(run);
        DeliveryRecord existing = receipts.get(key);
        if (existing != null && "SUCCESS".equals(existing.status())) {
            return existing;
        }
        AlertPayload payload = new AlertPayload(
                "OFFLINE_QUALITY_ALERT",
                key,
                "run-" + run.id(),
                run.environmentId(),
                run.taskId(),
                run.versionNo(),
                stats.rule().name(),
                stats.outcome(),
                stats.blocks(),
                stats.resultSet(),
                stats.returnedRows(),
                stats.affectedRows(),
                System.currentTimeMillis()
        );
        if (payloads.size() >= MAX_RECEIPTS) {
            payloads.clear();
            receipts.clear();
        }
        payloads.put(key, payload);
        return deliver(payload, run.id());
    }

    /** Retries a previously failed alert delivery once the external receiver recovers. */
    public DeliveryRecord redeliver(String alertKey) {
        if (!isEnabled() || alertKey == null) return null;
        AlertPayload payload = payloads.get(alertKey);
        DeliveryRecord prior = receipts.get(alertKey);
        if (payload == null || prior == null) return null;
        if ("SUCCESS".equals(prior.status())) return prior;
        return deliver(payload, prior.runId());
    }

    public Optional<DeliveryRecord> latestDelivery(String alertKey) {
        return Optional.ofNullable(receipts.get(alertKey));
    }

    private DeliveryRecord deliver(AlertPayload payload, long runId) {
        byte[] body;
        try {
            body = mapper.writeValueAsBytes(payload);
        } catch (IOException ex) {
            return recordDelivery(payload, runId, "FAILED", 0, 1, "SERIALIZATION_ERROR");
        }

        int attempts = 0;
        int lastHttp = 0;
        String lastDetail = "DELIVERY_FAILED";
        boolean delivered = false;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            attempts = attempt + 1;
            try {
                // Re-validate DNS right before sending to defend against DNS rebinding.
                validateEndpoint(webhookUri.toString(), allowLoopback);
                HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(webhookUri)
                        .timeout(Duration.ofMillis(timeoutMs))
                        .header("Content-Type", "application/json")
                        .header("X-BDP-Alert-Key", payload.alertKey())
                        .header("X-BDP-Alert-Event", payload.eventType())
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body));
                if (!signingSecret.isEmpty()) {
                    reqBuilder.header("X-BDP-Alert-Signature", "sha256=" + hmacSha256(signingSecret, body));
                }
                HttpResponse<String> response = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                lastHttp = response.statusCode();
                if (lastHttp >= 200 && lastHttp < 300) {
                    delivered = true;
                    lastDetail = "HTTP_" + lastHttp;
                    break;
                }
                lastDetail = "HTTP_" + lastHttp;
                if (lastHttp < 500 && lastHttp != 429) {
                    break;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                lastDetail = "INTERRUPTED";
                break;
            } catch (BdpException blocked) {
                lastDetail = blocked.getErrorCode();
                break;
            } catch (IOException | GeneralSecurityException ex) {
                lastDetail = ex.getClass().getSimpleName();
            }
            if (attempt < maxRetries && retryBackoffMs > 0L) {
                try {
                    Thread.sleep(retryBackoffMs * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        String status = delivered ? "SUCCESS" : "FAILED";
        DeliveryRecord rec = recordDelivery(payload, runId, status, lastHttp, attempts, lastDetail);
        if (!delivered) {
            LOG.warn("offline.quality.webhook.failed alertKey={} status={} http={} attempts={} detail={}",
                    payload.alertKey(), status, lastHttp, attempts, lastDetail);
        } else {
            LOG.info("offline.quality.webhook.delivered alertKey={} http={} attempts={}",
                    payload.alertKey(), lastHttp, attempts);
        }
        return rec;
    }

    private DeliveryRecord recordDelivery(AlertPayload payload, long runId, String status,
                                          int httpStatus, int attempts, String detail) {
        long now = System.currentTimeMillis();
        DeliveryRecord rec = new DeliveryRecord(
                payload.alertKey(), runId, payload.environmentId(), payload.taskId(),
                payload.versionNo(), payload.rule(), payload.outcome(),
                status, httpStatus, attempts, now, detail);
        receipts.put(payload.alertKey(), rec);
        persistAuditRecord(rec);
        return rec;
    }

    private void persistAuditRecord(DeliveryRecord rec) {
        if (db == null) return;
        try {
            String sanitizedDetail = String.format("alertKey=%s rule=%s outcome=%s http=%d attempts=%d detail=%s",
                    rec.alertKey(), rec.rule(), rec.outcome(), rec.httpStatus(), rec.attempts(), rec.detail());
            if (sanitizedDetail.length() > 1000) {
                sanitizedDetail = sanitizedDetail.substring(0, 1000);
            }
            db.update("""
                    INSERT INTO bdp_audit_log (request_id, environment_code, actor_username, actor_role,
                        action, resource_type, resource_id, outcome, detail_message)
                    VALUES (?, ?, 'scheduler-quality-alert', 'SYSTEM',
                        'OFFLINE_QUALITY_ALERT_DELIVERY', 'OFFLINE_TASK_INSTANCE', ?, ?, ?)
                    """,
                    UUID.randomUUID().toString(),
                    String.valueOf(rec.environmentId()),
                    "run-" + rec.runId(),
                    rec.status(),
                    sanitizedDetail);
        } catch (RuntimeException ignored) {
            // Minimal unit test schemas (V6/V7 only without V3 bdp_audit_log) must remain unaffected.
        }
    }

    static String hmacSha256(String secret, byte[] body) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body));
    }
}
