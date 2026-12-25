package com.bdp.flink.control;

import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.flink.security.PemTlsHelper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * HTTP/HTTPS client for Flink workload-internal control-plane APIs authenticated via
 * {@code Authorization: Bearer <attemptToken>}.
 * <ul>
 *   <li>{@code GET /api/v1/internal/flink/attempts/{attemptId}/bootstrap-spec}</li>
 *   <li>{@code GET /api/v1/internal/flink/attempts/{attemptId}/metadata-snapshot}</li>
 *   <li>{@code POST /api/v1/internal/flink/acks}</li>
 * </ul>
 */
public class ControlPlaneWorkloadClient {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final String baseUrl;
    private final long defaultAttemptId;
    private final Supplier<String> tokenSupplier;
    private final Duration timeout;
    private final HttpClient httpClient;

    public ControlPlaneWorkloadClient(ControlPlaneClientConfig config) {
        this(
                Objects.requireNonNull(config, "config is required").getControlPlaneUrl(),
                config.getAttemptId(),
                config::resolveAttemptToken,
                config.resolveCaCertPath(),
                Duration.ofMillis(config.getHttpTimeoutMs())
        );
    }

    public ControlPlaneWorkloadClient(String controlPlaneUrl,
                                      long defaultAttemptId,
                                      Supplier<String> tokenSupplier,
                                      Path caCertFile,
                                      Duration timeout) {
        if (controlPlaneUrl == null || controlPlaneUrl.isBlank()) {
            throw new IllegalArgumentException("controlPlaneUrl must not be blank");
        }
        String trimmed = controlPlaneUrl.trim();
        this.baseUrl = trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        this.defaultAttemptId = defaultAttemptId;
        this.tokenSupplier = Objects.requireNonNull(tokenSupplier, "tokenSupplier is required");
        this.timeout = timeout == null ? Duration.ofSeconds(5) : timeout;

        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .followRedirects(HttpClient.Redirect.NEVER);
        if (caCertFile != null) {
            SSLContext sslContext = PemTlsHelper.buildSslContextFromPemFile(caCertFile);
            builder.sslContext(sslContext);
        }
        this.httpClient = builder.build();
    }

    public FlinkBootstrapSpecDto fetchBootstrapSpec() {
        return fetchBootstrapSpec(this.defaultAttemptId);
    }

    public FlinkBootstrapSpecDto fetchBootstrapSpec(long attemptId) {
        String url = baseUrl + "/api/v1/internal/flink/attempts/" + attemptId + "/bootstrap-spec";
        HttpRequest request = authenticatedGet(url);
        String body = executeAndValidate(request, attemptId);
        FlinkBootstrapSpecDto bootstrap = unwrapPayload(body, FlinkBootstrapSpecDto.class);
        if (bootstrap.getAttemptId() != attemptId) throw new IllegalStateException("ATTEMPT_MISMATCH");
        CutoverPlan.validate(bootstrap);
        if (bootstrap.getCutoverTs() != null) {
            // Inspect the authenticated wire field even with older platform-common DTOs.
            JsonNode watermark = unwrapPayload(body, JsonNode.class).path("offlineWatermarkMs");
            if (!watermark.isIntegralNumber() || !watermark.canConvertToLong()
                    || watermark.longValue() < bootstrap.getCutoverTs()) {
                throw new IllegalStateException("OFFLINE_WATERMARK_UNVERIFIED");
            }
        }
        return bootstrap;
    }

    public FlinkMetadataSnapshotDto fetchMetadataSnapshot() {
        return fetchMetadataSnapshot(this.defaultAttemptId);
    }

    public FlinkMetadataSnapshotDto fetchMetadataSnapshot(long attemptId) {
        String url = baseUrl + "/api/v1/internal/flink/attempts/" + attemptId + "/metadata-snapshot";
        HttpRequest request = authenticatedGet(url);
        String body = executeAndValidate(request, attemptId);
        return unwrapPayload(body, FlinkMetadataSnapshotDto.class);
    }

    public void postFeatureLoadAck(FeatureLoadAckRequestDto ack) {
        Objects.requireNonNull(ack, "ack must not be null");
        long effectiveAttemptId = ack.getAttemptId() != null ? ack.getAttemptId() : this.defaultAttemptId;
        String url = baseUrl + "/api/v1/internal/flink/acks";
        final String jsonBody;
        try {
            jsonBody = MAPPER.writeValueAsString(ack);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize FeatureLoadAckRequestDto");
        }

        String token = requireBearerToken();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(timeout)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();

        String reply = executeAndValidate(request, effectiveAttemptId);
        try {
            JsonNode receipt = MAPPER.readTree(reply);
            if (receipt != null && "OK".equals(receipt.path("code").asText())) {
                JsonNode data = receipt.path("data");
                if (data.isBoolean() && data.booleanValue()) return;
                // Feature Center may return the updated feature instead of a boolean receipt.
                JsonNode id = data.has("featureId") ? data.path("featureId") : data.path("id");
                if (id.isIntegralNumber() && Objects.equals(ack.getFeatureId(), id.longValue())) return;
            }
        } catch (IOException ignored) {
            // Never propagate a response body or parser exception into logs or state.
        }
        throw new ControlPlaneTransientException(null, "ACK receipt invalid");
    }

    private HttpRequest authenticatedGet(String url) {
        String token = requireBearerToken();
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(timeout)
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET()
                .build();
    }

    private String requireBearerToken() {
        String token = tokenSupplier.get();
        if (token == null || token.isBlank()) {
            throw new IllegalStateException("Resolved attemptToken is blank");
        }
        if (token.chars().anyMatch(c -> c < 33 || c > 126)) {
            throw new IllegalStateException("Invalid attempt token encoding");
        }
        return token;
    }

    private String executeAndValidate(HttpRequest request, long attemptId) {
        final HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new ControlPlaneTransientException(
                    null,
                    "Interrupted contacting control plane for attemptId=" + attemptId,
                    ie
            );
        } catch (IOException ioe) {
            throw new ControlPlaneTransientException(
                    null,
                    "Control plane I/O failure for attemptId=" + attemptId
            );
        }

        int status = response.statusCode();
        if (status == 401 || status == 403) {
            AttemptUnauthorizedException rejection = new AttemptUnauthorizedException(
                    status,
                    attemptId,
                    "Attempt token rejected with HTTP " + status + " for attemptId=" + attemptId
            );
            TransientRuntimeCredentialManager.getInstance().revoke(attemptId, rejection);
            throw rejection;
        }
        if (status >= 500 || status == 408 || status == 429) {
            throw new ControlPlaneTransientException(
                    status,
                    "Control plane returned transient HTTP " + status + " for attemptId=" + attemptId
            );
        }
        if (status < 200 || status >= 300) {
            throw new IllegalStateException(
                    "Control plane returned unexpected HTTP " + status + " for attemptId=" + attemptId
            );
        }
        return response.body();
    }

    static <T> T unwrapPayload(String rawJson, Class<T> targetClass) {
        if (rawJson == null || rawJson.isBlank()) {
            throw new ControlPlaneTransientException(null, "Control plane returned empty JSON body");
        }
        try {
            JsonNode root = MAPPER.readTree(rawJson);
            if (root == null || root.isNull()) {
                throw new ControlPlaneTransientException(null, "Control plane returned null JSON root");
            }
            if (root.has("code") && !"OK".equals(root.path("code").asText())) {
                throw new ControlPlaneTransientException(null, "Control plane rejected request");
            }
            if (root.has("data") && root.get("data").isNull()) {
                throw new ControlPlaneTransientException(null, "Missing control plane payload");
            }
            if (root.isObject() && root.has("data") && !root.get("data").isNull()) {
                return MAPPER.treeToValue(root.get("data"), targetClass);
            }
            return MAPPER.treeToValue(root, targetClass);
        } catch (ControlPlaneTransientException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(
                    "Failed parsing control-plane JSON response as " + targetClass.getSimpleName());
        }
    }
}
