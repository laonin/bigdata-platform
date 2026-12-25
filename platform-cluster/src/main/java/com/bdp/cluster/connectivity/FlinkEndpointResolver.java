package com.bdp.cluster.connectivity;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.net.ssl.SSLContext;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves Apache Flink REST/CLI deployment endpoints and constructs authenticated,
 * TLS-capable {@link HttpClient} and {@link HttpRequest.Builder} instances.
 */
@Component
public class FlinkEndpointResolver {

    public static final String MODE_SESSION_REST = "SESSION_REST";
    public static final String MODE_YARN_APPLICATION = "YARN_APPLICATION";
    public static final String MODE_KUBERNETES_APPLICATION = "KUBERNETES_APPLICATION";

    public record ResolvedFlinkEndpoint(
            String clusterCode,
            String deploymentMode,
            boolean experimental,
            String restUrl,
            boolean tlsEnabled,
            boolean basicAuthConfigured,
            String flinkHome,
            String jarUri,
            String yarnQueue,
            String hadoopConfDir,
            String k8sClusterId,
            String k8sNamespace,
            String k8sServiceAccount,
            String k8sContainerImage,
            int configVersion
    ) {
    }

    private final boolean devMode;

    @Autowired
    public FlinkEndpointResolver(SecretCipher secretCipher) {
        this(secretCipher != null && secretCipher.isDevMode());
    }

    public FlinkEndpointResolver(boolean devMode) {
        this.devMode = devMode;
    }

    public boolean isDevMode() {
        return devMode;
    }

    public ResolvedFlinkEndpoint resolve(String clusterCode,
                                         int configVersion,
                                         Map<String, Object> connectionConfig,
                                         Map<String, Object> secretConfig) {
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;

        String rawMode = stringVal(conn, "deploymentMode");
        String mode = normalizeDeploymentMode(rawMode);
        boolean experimental = !MODE_SESSION_REST.equals(mode);

        String restUrl = normalizeRestUrl(stringVal(conn, "restUrl"));
        if (MODE_SESSION_REST.equals(mode) && (restUrl == null || restUrl.isBlank())) {
            throw new BdpException(
                    "FLINK_REST_URL_REQUIRED",
                    "connectionConfig.restUrl is required for SESSION_REST Flink cluster '" + clusterCode + "'",
                    400
            );
        }

        boolean tlsEnabled = boolVal(conn, "tlsEnabled", false);
        String truststorePem = stringVal(sec, "truststorePem");
        boolean clusterRequiresTls = tlsEnabled || (!devMode && truststorePem != null && !truststorePem.isBlank());

        if (restUrl != null && !restUrl.isBlank()) {
            URI parsed;
            try {
                parsed = URI.create(restUrl);
            } catch (IllegalArgumentException ex) {
                throw new BdpException("FLINK_INVALID_REST_URL", "Invalid Flink restUrl", 400);
            }
            if (parsed.getRawUserInfo() != null || parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
                throw new BdpException("FLINK_INVALID_REST_URL", "Flink restUrl must not include credentials or query parameters", 400);
            }
            String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                throw new BdpException("FLINK_INVALID_REST_URL", "Flink restUrl must use http or https scheme", 400);
            }
            if (clusterRequiresTls && !"https".equals(scheme)) {
                throw new BdpException(
                        "FLINK_TLS_HTTPS_REQUIRED",
                        "Flink cluster '" + clusterCode + "' requires TLS (HTTPS), but restUrl uses plaintext HTTP",
                        400
                );
            }
        }

        String basicUser = firstNonBlank(sec, Map.of(), "basicAuthUsername");
        boolean basicAuthConfigured = basicUser != null && !basicUser.isBlank();

        return new ResolvedFlinkEndpoint(
                clusterCode,
                mode,
                experimental,
                restUrl,
                clusterRequiresTls || (restUrl != null && restUrl.toLowerCase(Locale.ROOT).startsWith("https://")),
                basicAuthConfigured,
                stringVal(conn, "flinkHome"),
                stringVal(conn, "jarUri"),
                stringVal(conn, "yarnQueue"),
                stringVal(conn, "hadoopConfDir"),
                stringVal(conn, "k8sClusterId"),
                stringVal(conn, "k8sNamespace"),
                stringVal(conn, "k8sServiceAccount"),
                stringVal(conn, "k8sContainerImage"),
                configVersion
        );
    }

    /** Platform probes never receive the credentials intended for a job's Flink REST endpoint. */
    public URI platformProbeUri(ResolvedFlinkEndpoint endpoint, Map<String,Object> conn) {
        boolean yarn = MODE_YARN_APPLICATION.equals(endpoint.deploymentMode());
        String base = stringVal(conn, yarn ? "yarnResourceManagerUrl" : "k8sApiUrl");
        if (!endpoint.experimental() || base == null || base.isBlank()) return null;
        if (!yarn && (endpoint.k8sNamespace() == null
                || !endpoint.k8sNamespace().matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?")))
            throw new BdpException("INVALID_PLATFORM_ENDPOINT", "Invalid Kubernetes namespace", 400);
        try {
            URI uri = URI.create(base);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getRawQuery() != null || !uri.normalize().equals(uri)
                    || !("https".equalsIgnoreCase(uri.getScheme())
                    || (devMode && !endpoint.tlsEnabled() && "http".equalsIgnoreCase(uri.getScheme()))))
                throw new IllegalArgumentException();
            return URI.create(base.replaceFirst("/+$", "") + (yarn ? "/ws/v1/cluster/info"
                    : "/api/v1/namespaces/" + endpoint.k8sNamespace()));
        } catch (IllegalArgumentException invalid) {
            throw new BdpException("INVALID_PLATFORM_ENDPOINT", "Trusted platform HTTPS base URL required", 400);
        }
    }

    public HttpClient buildHttpClient(Map<String, Object> connectionConfig,
                                      Map<String, Object> secretConfig) {
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;

        int connectTimeoutMs = intVal(conn, "connectTimeoutMs", 5000);
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER);

        String truststorePem = firstNonBlank(sec, Map.of(), "truststorePem");
        if (truststorePem != null && !truststorePem.isBlank()) {
            SSLContext sslContext = PemSslContextHelper.buildSslContextFromPem(truststorePem);
            builder.sslContext(sslContext);
        }
        return builder.build();
    }

    public HttpRequest.Builder newRequestBuilder(ResolvedFlinkEndpoint endpoint,
                                                 Map<String, Object> secretConfig,
                                                 String relativePath) {
        if (endpoint == null || endpoint.restUrl() == null || endpoint.restUrl().isBlank()) {
            throw new BdpException("FLINK_REST_URL_REQUIRED", "No resolved Flink restUrl available for HTTP request", 400);
        }
        String suffix = (relativePath == null || relativePath.isBlank())
                ? "/"
                : (relativePath.startsWith("/") ? relativePath : "/" + relativePath);
        URI uri = URI.create(endpoint.restUrl() + suffix);

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json");

        if (secretConfig != null) {
            String user = stringVal(secretConfig, "basicAuthUsername");
            if (user != null && !user.isBlank()) {
                String pass = stringVal(secretConfig, "basicAuthPassword");
                String token = Base64.getEncoder().encodeToString(
                        (user.trim() + ":" + (pass == null ? "" : pass)).getBytes(StandardCharsets.UTF_8)
                );
                reqBuilder.header("Authorization", "Basic " + token);
            }
        }
        return reqBuilder;
    }

    private static String normalizeDeploymentMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return MODE_SESSION_REST;
        }
        String upper = rawMode.trim().toUpperCase(Locale.ROOT);
        if ("K8S_APPLICATION".equals(upper)) {
            return MODE_KUBERNETES_APPLICATION;
        }
        if (!MODE_SESSION_REST.equals(upper)
                && !MODE_YARN_APPLICATION.equals(upper)
                && !MODE_KUBERNETES_APPLICATION.equals(upper)) {
            throw new BdpException("FLINK_UNSUPPORTED_DEPLOYMENT_MODE", "Unsupported Flink deploymentMode: " + rawMode, 400);
        }
        return upper;
    }

    private static String normalizeRestUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String firstNonBlank(Map<String, Object> primary, Map<String, Object> secondary, String key) {
        String first = stringVal(primary, key);
        return (first != null && !first.isBlank()) ? first : stringVal(secondary, key);
    }

    private static String stringVal(Map<String, Object> map, String key) {
        if (map == null) {
            return null;
        }
        Object val = map.get(key);
        return val == null ? null : String.valueOf(val);
    }

    private static int intVal(Map<String, Object> map, String key, int defaultValue) {
        if (map == null) {
            return defaultValue;
        }
        Object val = map.get(key);
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val != null) {
            try {
                return Integer.parseInt(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    private static boolean boolVal(Map<String, Object> map, String key, boolean defaultValue) {
        if (map == null) {
            return defaultValue;
        }
        Object val = map.get(key);
        if (val instanceof Boolean b) {
            return b;
        }
        if (val != null) {
            return Boolean.parseBoolean(String.valueOf(val).trim());
        }
        return defaultValue;
    }
}
