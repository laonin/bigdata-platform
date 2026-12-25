package com.bdp.flink.control;

import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;

/**
 * Secret-free serializable configuration for contacting the BDP internal workload control plane.
 * <p>
 * Security invariant: {@code attemptToken} is NEVER stored in a field of this class or serialized
 * into Flink's JobGraph, {@code BroadcastState}, or checkpoints/savepoints. Instead, the token is
 * resolved strictly at runtime on the TaskManager/Client from {@code --attempt-token-file}
 * ({@code BDP_ATTEMPT_TOKEN_FILE}) or the {@code BDP_ATTEMPT_TOKEN} environment variable.
 */
public class ControlPlaneClientConfig implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final int DEFAULT_MAX_METADATA_STALE_SECONDS = 300;
    public static final long DEFAULT_HTTP_TIMEOUT_MS = 5_000L;

    private final String controlPlaneUrl;
    private final long attemptId;
    private final String attemptTokenFile;
    private final String caCertFile;
    private final int maxMetadataStaleSeconds;
    private final long httpTimeoutMs;

    public ControlPlaneClientConfig(String controlPlaneUrl,
                                    long attemptId,
                                    String attemptTokenFile,
                                    String caCertFile,
                                    int maxMetadataStaleSeconds,
                                    long httpTimeoutMs) {
        if (controlPlaneUrl == null || controlPlaneUrl.isBlank()) {
            throw new IllegalArgumentException("controlPlaneUrl must not be blank");
        }
        if (attemptId <= 0L) {
            throw new IllegalArgumentException("attemptId must be > 0, got: " + attemptId);
        }
        String trimmedUrl = controlPlaneUrl.trim();
        this.controlPlaneUrl = trimmedUrl.endsWith("/")
                ? trimmedUrl.substring(0, trimmedUrl.length() - 1)
                : trimmedUrl;
        this.attemptId = attemptId;
        this.attemptTokenFile = normalizeOptional(attemptTokenFile);
        this.caCertFile = normalizeOptional(caCertFile);
        this.maxMetadataStaleSeconds = maxMetadataStaleSeconds <= 0
                ? DEFAULT_MAX_METADATA_STALE_SECONDS
                : maxMetadataStaleSeconds;
        this.httpTimeoutMs = Math.max(500L, httpTimeoutMs <= 0 ? DEFAULT_HTTP_TIMEOUT_MS : httpTimeoutMs);
    }

    public ControlPlaneClientConfig withMaxMetadataStaleSeconds(int updatedMaxStaleSeconds) {
        return new ControlPlaneClientConfig(
                controlPlaneUrl,
                attemptId,
                attemptTokenFile,
                caCertFile,
                updatedMaxStaleSeconds,
                httpTimeoutMs
        );
    }

    /**
     * Resolves the {@code attemptToken} strictly from {@code --attempt-token-file},
     * {@code BDP_ATTEMPT_TOKEN_FILE}, or {@code BDP_ATTEMPT_TOKEN}.
     * Explicitly rejects raw {@code --attempt-token} CLI arguments.
     */
    public static void rejectRawCliAttemptToken(Map<String, String> cliArgs) {
        if (cliArgs != null && cliArgs.containsKey("attempt-token")) {
            throw new IllegalArgumentException(
                    "Raw --attempt-token CLI flag is forbidden for security; provide --attempt-token-file or BDP_ATTEMPT_TOKEN environment variable");
        }
    }

    public static String resolveAttemptToken(String configuredTokenFile, Map<String, String> envMap) {
        Map<String, String> env = envMap == null ? System.getenv() : envMap;
        String tokenFilePath = normalizeOptional(configuredTokenFile);
        if (tokenFilePath == null) {
            tokenFilePath = normalizeOptional(env.get("BDP_ATTEMPT_TOKEN_FILE"));
        }
        if (tokenFilePath != null) {
            try {
                String content = Files.readString(Path.of(tokenFilePath), StandardCharsets.UTF_8).trim();
                if (content.isEmpty()) {
                    throw new IllegalStateException("Attempt token file is empty: " + tokenFilePath);
                }
                return content;
            } catch (IOException ex) {
                throw new IllegalStateException("Unable to read attempt token file: " + tokenFilePath, ex);
            }
        }

        String envToken = normalizeOptional(env.get("BDP_ATTEMPT_TOKEN"));
        if (envToken != null) {
            return envToken;
        }
        throw new IllegalStateException(
                "Missing attemptToken: neither --attempt-token-file (BDP_ATTEMPT_TOKEN_FILE) nor BDP_ATTEMPT_TOKEN is set");
    }

    public String resolveAttemptToken() {
        return resolveAttemptToken(this.attemptTokenFile, System.getenv());
    }

    public Path resolveCaCertPath() {
        String path = this.caCertFile;
        if (path == null) {
            path = normalizeOptional(System.getenv("BDP_PLATFORM_CA_CERT_FILE"));
        }
        return path == null ? null : Path.of(path);
    }

    public ControlPlaneWorkloadClient createClient() {
        return new ControlPlaneWorkloadClient(this);
    }

    public String getControlPlaneUrl() {
        return controlPlaneUrl;
    }

    public long getAttemptId() {
        return attemptId;
    }

    public String getAttemptTokenFile() {
        return attemptTokenFile;
    }

    public String getCaCertFile() {
        return caCertFile;
    }

    public int getMaxMetadataStaleSeconds() {
        return maxMetadataStaleSeconds;
    }

    public long getHttpTimeoutMs() {
        return httpTimeoutMs;
    }

    private static String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Override
    public String toString() {
        return "ControlPlaneClientConfig{" +
                "controlPlaneUrl='" + controlPlaneUrl + '\'' +
                ", attemptId=" + attemptId +
                ", attemptTokenFile='" + (attemptTokenFile == null ? "<env>" : attemptTokenFile) + '\'' +
                ", caCertFile='" + caCertFile + '\'' +
                ", maxMetadataStaleSeconds=" + maxMetadataStaleSeconds +
                ", httpTimeoutMs=" + httpTimeoutMs +
                '}';
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ControlPlaneClientConfig that)) return false;
        return attemptId == that.attemptId
                && maxMetadataStaleSeconds == that.maxMetadataStaleSeconds
                && httpTimeoutMs == that.httpTimeoutMs
                && Objects.equals(controlPlaneUrl, that.controlPlaneUrl)
                && Objects.equals(attemptTokenFile, that.attemptTokenFile)
                && Objects.equals(caCertFile, that.caCertFile);
    }

    @Override
    public int hashCode() {
        return Objects.hash(controlPlaneUrl, attemptId, attemptTokenFile, caCertFile, maxMetadataStaleSeconds, httpTimeoutMs);
    }
}
