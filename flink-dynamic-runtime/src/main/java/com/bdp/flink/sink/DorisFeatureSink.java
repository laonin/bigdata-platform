package com.bdp.flink.sink;

import com.bdp.common.security.DorisRedirectValidator;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.security.PemTlsHelper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Doris 4.2.0 {@link FeatureStorageSink} plugin writing/upserting real-time feature values into
 * a Doris Unique Key table via HTTP/HTTPS Stream Load JSON.
 * <p>
 * Security & protocol guarantees:
 * <ol>
 *   <li>Supports {@code tlsEnabled} ({@code https://} vs {@code http://}) and custom inline X.509
 *       {@code truststorePem} without mutating JVM-global SSL defaults.</li>
 *   <li>Sends PUT with {@code Expect: 100-continue} to Doris FE with {@code instanceFollowRedirects=false}.</li>
 *   <li>Validates every {@code 307}/{@code 308}/{@code 302}/{@code 301} {@code Location} target via
 *       {@link DorisRedirectValidator#validateRedirectTarget(URI, String, Collection)} (blocking
 *       HTTPS-to-HTTP scheme downgrades and untrusted BE host/port targets) BEFORE opening the BE
 *       connection or attaching {@code Authorization}.</li>
 * </ol>
 */
public class DorisFeatureSink implements FeatureStorageSink {
    private static final Logger LOG = LoggerFactory.getLogger(DorisFeatureSink.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String COLUMNS_HEADER =
            "feature_code,composite_key,dimensions_json,base_val,rt_delta,final_val,cutoff_ts,feature_version,updated_at";

    private String feHost;
    private int feHttpPort = 8030;
    private String database = "bdp_dw";
    private String defaultTable = "ads_bdp_feature_result";
    private String username = "root";
    private String password = "";
    private int batchSize = 50;
    private int timeoutMs = 15_000;
    private boolean tlsEnabled = false;
    private SSLSocketFactory customSslSocketFactory;
    private Set<String> allowedRedirectEndpoints = Collections.emptySet();

    private final Map<String, List<Map<String, Object>>> pendingRowsByTable = new LinkedHashMap<>();
    private int bufferedCount = 0;

    @Override
    public String storageType() {
        return "DORIS";
    }

    @Override
    public void open(Map<String, Object> sinkConfig) {
        Map<String, Object> cfg = sinkConfig == null ? Collections.emptyMap() : sinkConfig;
        this.feHost = extractFeHost(cfg, "");
        if (feHost.isBlank()) throw new IllegalArgumentException("Doris feHost required");
        this.feHttpPort = intVal(cfg.get("feHttpPort"), intVal(cfg.get("httpPort"), this.feHttpPort));
        this.database = str(cfg.get("database"), str(cfg.get("dbName"), this.database));
        this.defaultTable = str(cfg.get("defaultTable"), str(cfg.get("tableName"), this.defaultTable));
        this.username = str(cfg.get("username"), str(cfg.get("user"), this.username));
        this.password = cfg.get("password") == null ? this.password : String.valueOf(cfg.get("password"));
        this.batchSize = Math.max(1, intVal(cfg.get("batchSize"), this.batchSize));
        this.timeoutMs = Math.max(1000, intVal(cfg.get("timeoutMs"), this.timeoutMs));
        this.tlsEnabled = boolVal(cfg.get("tlsEnabled"),
                boolVal(cfg.get("sslEnabled"), boolVal(cfg.get("useSsl"), false)));

        String truststorePem = firstNonBlank(cfg, "truststorePem", "caCertPem", "ssl.truststore.certificates");
        this.customSslSocketFactory = truststorePem != null
                ? PemTlsHelper.buildSslSocketFactoryFromPem(truststorePem)
                : null;
        this.allowedRedirectEndpoints = extractAllowedRedirectEndpoints(cfg);
    }

    @Override
    public void writeFeature(FeatureOutputRecord record) {
        if (record == null || record.getFeatureCode() == null || record.getCompositeKey() == null) {
            return;
        }
        String rawTable = (record.getTargetTable() == null || record.getTargetTable().isBlank())
                ? defaultTable : record.getTargetTable().trim();

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("feature_code", record.getFeatureCode());
        row.put("composite_key", record.getCompositeKey());
        row.put("dimensions_json", toJson(record.getDimensions()));
        row.put("base_val", plain(record.getBaseVal()));
        row.put("rt_delta", plain(record.getRtDelta()));
        row.put("final_val", plain(record.getFinalVal()));
        row.put("cutoff_ts", record.getCutoffTs() == null ? 0L : record.getCutoffTs());
        row.put("feature_version", record.getFeatureVersion());
        row.put("updated_at", record.getUpdateTimeMs() > 0 ? record.getUpdateTimeMs() : System.currentTimeMillis());

        pendingRowsByTable.computeIfAbsent(rawTable, k -> new ArrayList<>()).add(row);
        bufferedCount++;
        if (bufferedCount >= batchSize) {
            flush();
        }
    }

    @Override
    public void flush() {
        if (pendingRowsByTable.isEmpty()) {
            return;
        }
        try {
            for (Map.Entry<String, List<Map<String, Object>>> entry : pendingRowsByTable.entrySet()) {
                List<Map<String, Object>> rows = entry.getValue();
                if (rows.isEmpty()) {
                    continue;
                }
                String db = database;
                String table = entry.getKey();
                if (table.contains(".")) {
                    String[] parts = table.split("\\.", 2);
                    db = parts[0];
                    table = parts[1];
                }
                streamLoadJson(db, table, rows);
            }
            pendingRowsByTable.clear();
            bufferedCount = 0;
        } catch (RuntimeException rex) {
            throw rex;
        } catch (Exception ex) {
            throw new IllegalStateException("Doris Stream Load flush failed");
        }
    }

    public Map<String, Object> streamLoadJson(String db, String table, List<Map<String, Object>> rows) throws Exception {
        byte[] payloadBytes = MAPPER.writeValueAsString(rows).getBytes(StandardCharsets.UTF_8);
        String label = "bdp_sl_" + table + "_" + System.currentTimeMillis() + "_"
                + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String authHeader = "Basic " + Base64.getEncoder()
                .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
        String scheme = tlsEnabled ? "https" : "http";
        String feUrl = scheme + "://" + feHost + ":" + feHttpPort + "/api/" + db + "/" + table + "/_stream_load";

        // Step 1: Resolve Doris FE redirect to BE and validate scheme + host + port allowlist BEFORE connecting to BE
        String targetUrl = resolveRedirectTarget(feUrl, authHeader, label);

        // Step 2: PUT JSON array directly to validated BE endpoint with preserved Authorization & Stream Load headers
        HttpURLConnection beConn = openConfiguredConnection(targetUrl);
        try {
            beConn.setRequestMethod("PUT");
            beConn.setInstanceFollowRedirects(false);
            beConn.setConnectTimeout(Math.min(5000, timeoutMs));
            beConn.setReadTimeout(timeoutMs);
            beConn.setDoOutput(true);
            beConn.setFixedLengthStreamingMode(payloadBytes.length);
            applyStreamLoadHeaders(beConn, authHeader, label, false);

            try (OutputStream os = beConn.getOutputStream()) {
                os.write(payloadBytes);
                os.flush();
            }

            int statusCode = beConn.getResponseCode();
            String responseBody = readResponseBody(beConn);
            if (statusCode < 200 || statusCode >= 300) {
                throw new IllegalStateException("Doris Stream Load HTTP " + statusCode);
            }

            Map<String, Object> parsed = MAPPER.readValue(responseBody, new TypeReference<>() {
            });
            String status = parsed.get("Status") == null ? "" : String.valueOf(parsed.get("Status"));
            if (!"Success".equalsIgnoreCase(status) && !"Publish Timeout".equalsIgnoreCase(status)) {
                throw new IllegalStateException("Doris Stream Load rejected");
            }
            LOG.info("Doris Stream Load succeeded: db={}, table={}, rows={}, label={}, tls={}",
                    db, table, rows.size(), label, tlsEnabled);
            return parsed;
        } finally {
            beConn.disconnect();
        }
    }

    private String resolveRedirectTarget(String feUrl, String authHeader, String label) throws Exception {
        URI originalFeUri = URI.create(feUrl);
        HttpURLConnection feConn = openConfiguredConnection(feUrl);
        try {
            feConn.setRequestMethod("PUT");
            feConn.setInstanceFollowRedirects(false);
            feConn.setConnectTimeout(Math.min(5000, timeoutMs));
            feConn.setReadTimeout(timeoutMs);
            feConn.setDoOutput(false);
            applyStreamLoadHeaders(feConn, authHeader, label, true);

            int code = feConn.getResponseCode();
            if (code == 307 || code == 308 || code == 302 || code == 301) {
                String location = stripEchoedDorisCredentials(feConn.getHeaderField("Location"));
                URI validatedTarget = DorisRedirectValidator.validateRedirectTarget(
                        originalFeUri,
                        location,
                        allowedRedirectEndpoints
                );
                return validatedTarget.toString();
            }
            if (code >= 200 && code < 300) {
                return feUrl;
            }
            throw new IllegalStateException("Doris FE Stream Load handshake failed HTTP " + code);
        } finally {
            feConn.disconnect();
        }
    }

    private HttpURLConnection openConfiguredConnection(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        if (conn instanceof HttpsURLConnection httpsConn && customSslSocketFactory != null) {
            httpsConn.setSSLSocketFactory(customSslSocketFactory);
        }
        return conn;
    }

    /**
     * Apache Doris 4.2 FE echoes the authenticated {@code username:[password]@} userinfo into the
     * {@code 307 Location} BE redirect URL. Strip ONLY exact echoed credentials for the configured
     * Doris user before passing to {@link DorisRedirectValidator} (which still strictly enforces
     * scheme anti-downgrade, host:port allowlist membership, and rejects arbitrary spoofed userinfo).
     */
    private String stripEchoedDorisCredentials(String locationHeader) {
        if (locationHeader == null || locationHeader.isBlank() || !locationHeader.contains("@")) {
            return locationHeader;
        }
        try {
            URI parsed = new URI(locationHeader.trim());
            String ui = parsed.getUserInfo();
            if (ui == null) {
                return locationHeader;
            }
            String expectedFull = username + ":" + password;
            String expectedEmptyPass = username + ":";
            if (ui.equals(expectedFull) || ui.equals(expectedEmptyPass) || ui.equals(username)) {
                return new URI(
                        parsed.getScheme(),
                        null,
                        parsed.getHost(),
                        parsed.getPort(),
                        parsed.getPath(),
                        parsed.getQuery(),
                        parsed.getFragment()
                ).toString();
            }
        } catch (Exception ignored) {
            // Fall through so DorisRedirectValidator raises DORIS_REDIRECT_INVALID_LOCATION
        }
        return locationHeader;
    }

    private void applyStreamLoadHeaders(HttpURLConnection conn, String authHeader, String label, boolean expectContinue) {
        conn.setRequestProperty("Authorization", authHeader);
        if (expectContinue) {
            conn.setRequestProperty("Expect", "100-continue");
        }
        conn.setRequestProperty("label", label);
        conn.setRequestProperty("format", "json");
        conn.setRequestProperty("strip_outer_array", "true");
        conn.setRequestProperty("columns", COLUMNS_HEADER);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
    }

    private String readResponseBody(HttpURLConnection conn) {
        try (InputStream is = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (is == null) {
                return "";
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            return "";
        }
    }

    @Override
    public void close() {
        try {
            flush();
        } catch (Exception ex) {
            LOG.warn("Error flushing DorisFeatureSink on close");
        }
    }

    /**
     * Immediately discards buffered rows without performing network I/O (used on emergency {@code 401/403} revocation).
     */
    public void abortImmediately() {
        pendingRowsByTable.clear();
        bufferedCount = 0;
        password = "";
        username = "";
        customSslSocketFactory = null;
    }

    private static String extractFeHost(Map<String, Object> cfg, String fallback) {
        String direct = firstNonBlank(cfg, "feHost", "host");
        if (direct != null) {
            return stripPortIfPresent(direct);
        }
        String list = firstNonBlank(cfg, "feHosts", "feHttpEndpoints", "feEndpoints");
        if (list != null) {
            String first = list.split(",")[0].trim();
            if (!first.isEmpty()) {
                return stripPortIfPresent(first);
            }
        }
        return fallback;
    }

    private static String stripPortIfPresent(String hostOrEndpoint) {
        String s = hostOrEndpoint.trim();
        if (s.contains("://")) {
            try {
                URI u = URI.create(s);
                if (u.getHost() != null) {
                    return u.getHost();
                }
            } catch (Exception ignored) {
            }
        }
        int colon = s.indexOf(':');
        return colon > 0 ? s.substring(0, colon).trim() : s;
    }

    private static Set<String> extractAllowedRedirectEndpoints(Map<String, Object> cfg) {
        Set<String> endpoints = new LinkedHashSet<>();
        String[] candidateKeys = {
                "allowedRedirectEndpoints",
                "redirectAllowlist",
                "streamLoadRedirectAllowlist",
                "beHttpEndpoints",
                "beEndpoints",
                "feHttpEndpoints",
                "feEndpoints"
        };
        for (String key : candidateKeys) {
            Object raw = cfg.get(key);
            if (raw instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        endpoints.add(String.valueOf(item).trim());
                    }
                }
            } else if (raw != null && !String.valueOf(raw).isBlank()) {
                for (String token : String.valueOf(raw).split(",")) {
                    if (!token.isBlank()) {
                        endpoints.add(token.trim());
                    }
                }
            }
        }

        Object rawBePort = cfg.get("beHttpPort");
        if (rawBePort != null) {
            int bePort = intVal(rawBePort, -1);
            if (bePort > 0) {
                String beHosts = firstNonBlank(cfg, "beHosts", "beHost", "feHost", "host");
                if (beHosts != null) {
                    for (String h : beHosts.split(",")) {
                        String cleanHost = stripPortIfPresent(h);
                        if (!cleanHost.isEmpty()) {
                            endpoints.add(cleanHost + ":" + bePort);
                        }
                    }
                }
            }
        }
        return Collections.unmodifiableSet(endpoints);
    }

    private static String firstNonBlank(Map<String, Object> cfg, String... keys) {
        for (String k : keys) {
            Object v = cfg.get(k);
            if (v instanceof Collection<?> col && !col.isEmpty()) {
                List<String> parts = new ArrayList<>();
                for (Object item : col) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        parts.add(String.valueOf(item).trim());
                    }
                }
                if (!parts.isEmpty()) {
                    return String.join(",", parts);
                }
            } else if (v != null) {
                String s = String.valueOf(v).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }

    private static String plain(BigDecimal bd) {
        return bd == null ? "0" : bd.toPlainString();
    }

    private static String toJson(Object obj) {
        try {
            return MAPPER.writeValueAsString(obj == null ? Collections.emptyMap() : obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private static String str(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }

    private static int intVal(Object o, int def) {
        if (o instanceof Number n) return n.intValue();
        if (o != null) {
            try { return Integer.parseInt(String.valueOf(o).trim()); } catch (NumberFormatException ignored) {}
        }
        return def;
    }

    private static boolean boolVal(Object o, boolean def) {
        if (o instanceof Boolean b) return b;
        if (o != null) {
            String s = String.valueOf(o).trim();
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
        }
        return def;
    }
}
