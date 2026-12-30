package com.bdp.cluster.connectivity;

import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KafkaClientPropertiesFactory;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.spi.ops.ComponentHealthReport;
import com.bdp.common.spi.ops.ComponentInstanceSpec;
import com.bdp.common.spi.ops.ComponentOpsProvider;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hadoop.hbase.ClusterMetrics;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.DescribeClusterResult;
import org.apache.kafka.common.Node;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Default live cluster physical prober supporting {@code KAFKA}, {@code HBASE}, {@code DORIS},
 * {@code FLINK}, and arbitrary custom plugins registered in {@link ComponentOpsRegistry}.
 */
public class LiveClusterPhysicalProber implements ClusterPhysicalProber {

    private final KeytabMaterializer keytabMaterializer;
    private final HBaseConfigurationFactory hbaseConfigurationFactory;
    private final DorisJdbcFactory dorisJdbcFactory;
    private final FlinkEndpointResolver flinkEndpointResolver;
    private final ComponentOpsRegistry componentOpsRegistry;
    private final ObjectMapper objectMapper;

    public LiveClusterPhysicalProber(KeytabMaterializer keytabMaterializer,
                                     HBaseConfigurationFactory hbaseConfigurationFactory,
                                     DorisJdbcFactory dorisJdbcFactory,
                                     FlinkEndpointResolver flinkEndpointResolver,
                                     ComponentOpsRegistry componentOpsRegistry,
                                     ObjectMapper objectMapper) {
        this.keytabMaterializer = keytabMaterializer;
        this.hbaseConfigurationFactory = hbaseConfigurationFactory;
        this.dorisJdbcFactory = dorisJdbcFactory;
        this.flinkEndpointResolver = flinkEndpointResolver;
        this.componentOpsRegistry = componentOpsRegistry;
        this.objectMapper = objectMapper;
    }

    @Override
    public ProbeOutcome probe(String clusterCode,
                              String clusterType,
                              int configVersion,
                              Map<String, Object> connectionConfig,
                              Map<String, Object> secretConfig) {
        long start = System.currentTimeMillis();
        String probeKey = "probe-" + java.util.UUID.randomUUID();
        String normType = clusterType == null ? "" : clusterType.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;

        try {
            // If a custom plugin provider is registered for non-built-in types, delegate directly
            if (!isBuiltInType(normType)) {
                return probeViaOpsProvider(clusterCode, normType, configVersion, conn, sec, start);
            }

            return switch (normType) {
                case BuiltInComponentPlugins.TYPE_KAFKA -> probeKafka(probeKey, configVersion, conn, sec, start);
                case BuiltInComponentPlugins.TYPE_HBASE -> probeHBase(clusterCode, configVersion, conn, sec, start);
                case BuiltInComponentPlugins.TYPE_DORIS -> probeDoris(probeKey, configVersion, conn, sec, start);
                case BuiltInComponentPlugins.TYPE_FLINK -> probeFlink(clusterCode, configVersion, conn, sec, start);
                default -> probeViaOpsProvider(clusterCode, normType, configVersion, conn, sec, start);
            };
        } catch (BdpException ex) {
            if (ex.getHttpStatus() >= 400 && ex.getHttpStatus() < 500) {
                throw ex;
            }
            long latency = System.currentTimeMillis() - start;
            return new ProbeOutcome(false, "DOWN", null, null, sanitizeMessage(ex.getMessage(), sec), latency, Map.of());
        } catch (Exception ex) {
            long latency = System.currentTimeMillis() - start;
            return new ProbeOutcome(false, "DOWN", null, null, sanitizeMessage(ex.getMessage(), sec), latency, Map.of());
        } finally {
            if (BuiltInComponentPlugins.TYPE_KAFKA.equals(normType)) {
                keytabMaterializer.retireVersion(probeKey, configVersion);
            } else if (BuiltInComponentPlugins.TYPE_DORIS.equals(normType)) {
                keytabMaterializer.retireVersion("doris-truststore-" + probeKey, configVersion);
            }
        }
    }

    private ProbeOutcome probeKafka(String clusterCode,
                                    int configVersion,
                                    Map<String, Object> conn,
                                    Map<String, Object> sec,
                                    long start) throws Exception {
        try (KafkaClientPropertiesFactory.BuiltKafkaConfig built =
                     KafkaClientPropertiesFactory.buildConfig(conn, sec, keytabMaterializer, clusterCode, configVersion)) {
            Properties props = new Properties();
            props.putAll(built.getProperties());
            props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 4000);
            props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 6000);
            props.put(AdminClientConfig.RETRIES_CONFIG, 1);
            props.put(AdminClientConfig.CLIENT_ID_CONFIG, "bdp-prober-" + clusterCode);

            try (AdminClient admin = AdminClient.create(props)) {
                DescribeClusterResult describe = admin.describeCluster();
                String clusterId = describe.clusterId().get(6, TimeUnit.SECONDS);
                Collection<Node> nodes = describe.nodes().get(6, TimeUnit.SECONDS);
                long latency = System.currentTimeMillis() - start;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("physicalClusterId", clusterId);
                metrics.put("brokerCount", nodes == null ? 0 : nodes.size());
                return new ProbeOutcome(
                        true,
                        "UP",
                        clusterId,
                        null,
                        "Kafka cluster reachable (" + (nodes == null ? 0 : nodes.size()) + " broker(s))",
                        latency,
                        metrics
                );
            }
        }
    }

    private ProbeOutcome probeHBase(String clusterCode,
                                    int configVersion,
                                    Map<String, Object> conn,
                                    Map<String, Object> sec,
                                    long start) {
        HBaseConfigurationFactory.ClusterConnectionSpec spec =
                new HBaseConfigurationFactory.ClusterConnectionSpec(clusterCode, configVersion, conn, sec);
        return hbaseConfigurationFactory.executeProbe(spec, (hbaseConn, conf) -> {
            try (Admin admin = hbaseConn.getAdmin()) {
                ClusterMetrics cm = admin.getClusterMetrics();
                String clusterId = cm.getClusterId();
                String hbaseVersion = cm.getHBaseVersion();
                int liveServers = cm.getLiveServerMetrics() == null ? 0 : cm.getLiveServerMetrics().size();
                int deadServers = cm.getDeadServerNames() == null ? 0 : cm.getDeadServerNames().size();
                long latency = System.currentTimeMillis() - start;
                Map<String, Object> metrics = new LinkedHashMap<>();
                metrics.put("physicalClusterId", clusterId);
                metrics.put("zkReachable", true);
                metrics.put("liveRegionServers", liveServers);
                metrics.put("deadRegionServers", deadServers);
                String status = liveServers > 0 ? "UP" : "DEGRADED";
                return new ProbeOutcome(
                        true,
                        status,
                        clusterId,
                        hbaseVersion,
                        "HBase cluster reachable (" + liveServers + " live RegionServer(s))",
                        latency,
                        metrics
                );
            }
        });
    }

    private ProbeOutcome probeDoris(String clusterCode,
                                    int configVersion,
                                    Map<String, Object> conn,
                                    Map<String, Object> sec,
                                    long start) throws Exception {
        try (Connection jdbcConn = dorisJdbcFactory.openConnection(clusterCode, configVersion, conn, sec);
             Statement stmt = jdbcConn.createStatement()) {
            String versionComment = null;
            try (ResultSet rs = stmt.executeQuery("SELECT @@version_comment")) {
                if (rs.next()) {
                    versionComment = rs.getString(1);
                }
            }

            String physicalClusterId = resolveDorisPhysicalId(stmt, conn, sec);
            long latency = System.currentTimeMillis() - start;
            Map<String, Object> metrics = new LinkedHashMap<>();
            metrics.put("physicalClusterId", physicalClusterId);
            metrics.put("queryPortReachable", true);
            if (versionComment != null) {
                metrics.put("versionComment", versionComment);
            }
            return new ProbeOutcome(
                    true,
                    "UP",
                    physicalClusterId,
                    dorisVersion(versionComment),
                    "Doris FE reachable",
                    latency,
                    metrics
            );
        }
    }

    // Doris can return a full build banner in @@version_comment. Keep that in metrics,
    // but never persist a banner longer than the cluster registry's version column.
    static String dorisVersion(String comment) {
        if (comment == null || comment.isBlank()) return null;
        String version = comment.strip().replaceFirst("(?i)^(?:doris\\s+version\\s+)?doris-(?=\\d)", "");
        if (version.length() <= 32) return version;
        var release = java.util.regex.Pattern.compile("^(\\d+\\.\\d+\\.\\d+)(?:[-+\\s].*)?$").matcher(version);
        return release.matches() && release.group(1).length() <= 32 ? release.group(1) : null;
    }

    private String resolveDorisPhysicalId(Statement stmt,
                                          Map<String, Object> conn,
                                          Map<String, Object> sec) {
        // 1. Prefer SHOW FRONTENDS cluster/master identity
        try (ResultSet rs = stmt.executeQuery("SHOW FRONTENDS")) {
            ResultSetMetaData meta = rs.getMetaData();
            int colCount = meta.getColumnCount();
            List<String> feFingerprints = new ArrayList<>();
            while (rs.next()) {
                String clusterIdCol = findColumnIgnoreCase(rs, meta, colCount, "ClusterId");
                if (clusterIdCol != null && !clusterIdCol.isBlank()) {
                    return "doris-cluster-" + clusterIdCol.trim();
                }
                String host = findColumnIgnoreCase(rs, meta, colCount, "Host", "IP");
                String editPort = findColumnIgnoreCase(rs, meta, colCount, "EditLogPort");
                String isMaster = findColumnIgnoreCase(rs, meta, colCount, "IsMaster");
                if (host != null && !host.isBlank()) {
                    String fp = host.trim().toLowerCase(Locale.ROOT) + ":" + (editPort == null ? "9010" : editPort.trim());
                    if ("true".equalsIgnoreCase(isMaster)) {
                        return "doris-fe-" + fp;
                    }
                    feFingerprints.add(fp);
                }
            }
            if (!feFingerprints.isEmpty()) {
                feFingerprints.sort(String::compareTo);
                return "doris-fe-" + feFingerprints.get(0);
            }
        } catch (Exception ignored) {
            // Non-admin user may lack SHOW FRONTENDS privilege; try HTTP /api/bootstrap next
        }

        // 2. Fallback to Doris FE HTTP /api/bootstrap which returns cluster_id JSON
        try {
            String feHost = String.valueOf(conn.getOrDefault("feHost", conn.getOrDefault("host", ""))).trim();
            if (feHost.isBlank()) throw new IllegalArgumentException("Doris feHost required");
            int feHttpPort = conn.get("feHttpPort") instanceof Number n ? n.intValue() : 8030;
            boolean tls = Boolean.TRUE.equals(conn.get("tlsEnabled"));
            String scheme = tls ? "https" : "http";
            HttpClient.Builder cb = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3));
            Object tsPem = sec.get("truststorePem");
            if (tls && tsPem instanceof String pem && !pem.isBlank()) {
                cb.sslContext(PemSslContextHelper.buildSslContextFromPem(pem));
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(scheme + "://" + feHost + ":" + feHttpPort + "/api/bootstrap"))
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();
            HttpResponse<String> resp = cb.build().send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300 && resp.body() != null) {
                JsonNode node = objectMapper.readTree(resp.body());
                JsonNode data = node.has("data") ? node.get("data") : node;
                if (data != null && data.hasNonNull("cluster_id")) {
                    return "doris-cluster-" + data.get("cluster_id").asText();
                }
            }
        } catch (Exception ignored) {
            // Fallback to server @@hostname query
        }

        // 3. Fallback to remote @@hostname
        try (ResultSet rs = stmt.executeQuery("SELECT @@hostname")) {
            if (rs.next() && rs.getString(1) != null && !rs.getString(1).isBlank()) {
                int queryPort = conn.get("queryPort") instanceof Number n ? n.intValue() : 9030;
                return "doris-host-" + rs.getString(1).trim().toLowerCase(Locale.ROOT) + ":" + queryPort;
            }
        } catch (Exception ignored) {
            // Ignore
        }
        return null;
    }

    private ProbeOutcome probeFlink(String clusterCode,
                                    int configVersion,
                                    Map<String, Object> conn,
                                    Map<String, Object> sec,
                                    long start) throws Exception {
        FlinkEndpointResolver.ResolvedFlinkEndpoint endpoint =
                flinkEndpointResolver.resolve(clusterCode, configVersion, conn, sec);

        if (endpoint.experimental()) {
            URI platform = flinkEndpointResolver.platformProbeUri(endpoint, conn);
            String identity = null;
            if (platform != null) {
                var request = HttpRequest.newBuilder(platform).timeout(java.time.Duration.ofSeconds(10))
                        .header("Accept", "application/json").GET().build();
                var response = flinkEndpointResolver.buildHttpClient(conn, sec)
                        .send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    var root = objectMapper.readTree(response.body());
                    if (FlinkEndpointResolver.MODE_YARN_APPLICATION.equals(endpoint.deploymentMode())) {
                        var info = root.path("clusterInfo");
                        String id = info.path("id").asText("");
                        if (id.matches("[1-9][0-9]{0,18}") && "STARTED".equals(info.path("state").asText())
                                && !"STANDBY".equals(info.path("haState").asText())) identity = "yarn-" + id;
                    } else {
                        var metadata = root.path("metadata");
                        String uid = metadata.path("uid").asText("");
                        if ("Namespace".equals(root.path("kind").asText())
                                && endpoint.k8sNamespace().equals(metadata.path("name").asText())
                                && "Active".equals(root.path("status").path("phase").asText())
                                && uid.matches("[a-zA-Z0-9-]{1,100}")) identity = "k8s-namespace-" + uid;
                    }
                }
            }
            boolean verified = identity != null;
            return new ProbeOutcome(verified, verified ? "UP" : "UNKNOWN", identity, null,
                    verified ? "Application platform verified" : "Application platform identity unavailable",
                    System.currentTimeMillis() - start, Map.of("deploymentMode", endpoint.deploymentMode(), "experimental", true));
        }

        HttpClient client = flinkEndpointResolver.buildHttpClient(conn, sec);
        HttpRequest overviewReq = flinkEndpointResolver.newRequestBuilder(endpoint, sec, "/overview").GET().build();
        HttpResponse<String> overviewResp = client.send(overviewReq, HttpResponse.BodyHandlers.ofString());
        if (overviewResp.statusCode() < 200 || overviewResp.statusCode() >= 300) {
            long latency = System.currentTimeMillis() - start;
            return new ProbeOutcome(
                    false,
                    "DOWN",
                    null,
                    null,
                    "Flink REST /overview returned HTTP " + overviewResp.statusCode(),
                    latency,
                    Map.of("httpStatus", overviewResp.statusCode())
            );
        }

        JsonNode overview = objectMapper.readTree(overviewResp.body());
        String flinkVersion = overview.hasNonNull("flink-version") ? overview.get("flink-version").asText() : null;
        int taskManagers = overview.hasNonNull("taskmanagers") ? overview.get("taskmanagers").asInt() : 0;
        int slotsTotal = overview.hasNonNull("slots-total") ? overview.get("slots-total").asInt() : 0;
        int slotsAvailable = overview.hasNonNull("slots-available") ? overview.get("slots-available").asInt() : 0;

        URI uri = URI.create(endpoint.restUrl());
        int port = uri.getPort() > 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
        String physicalClusterId = overview.hasNonNull("cluster-id")
                ? overview.get("cluster-id").asText()
                : "flink-" + uri.getHost().toLowerCase(Locale.ROOT) + ":" + port;

        // Also query /config best-effort per specification
        try {
            HttpRequest cfgReq = flinkEndpointResolver.newRequestBuilder(endpoint, sec, "/config").GET().build();
            client.send(cfgReq, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // Optional diagnostic endpoint
        }

        long latency = System.currentTimeMillis() - start;
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("physicalClusterId", physicalClusterId);
        metrics.put("taskManagers", taskManagers);
        metrics.put("slotsTotal", slotsTotal);
        metrics.put("slotsAvailable", slotsAvailable);
        metrics.put("deploymentMode", endpoint.deploymentMode());

        return new ProbeOutcome(
                true,
                "UP",
                physicalClusterId,
                flinkVersion,
                "Flink REST endpoint reachable",
                latency,
                metrics
        );
    }

    private ProbeOutcome probeViaOpsProvider(String clusterCode,
                                             String clusterType,
                                             int configVersion,
                                             Map<String, Object> conn,
                                             Map<String, Object> sec,
                                             long start) {
        Optional<ComponentOpsProvider> providerOpt = componentOpsRegistry.getProvider(clusterType);
        if (providerOpt.isEmpty()) {
            long latency = System.currentTimeMillis() - start;
            return new ProbeOutcome(
                    false,
                    "UNKNOWN",
                    null,
                    null,
                    "No ComponentOpsProvider registered for clusterType '" + clusterType + "'",
                    latency,
                    Map.of()
            );
        }

        ComponentInstanceSpec spec = new ComponentInstanceSpec(
                clusterCode,
                clusterType,
                clusterCode,
                null,
                configVersion,
                conn,
                sec
        );
        ComponentHealthReport report = providerOpt.get().checkHealth(spec);
        long latency = report.getLatencyMs() > 0 ? report.getLatencyMs() : (System.currentTimeMillis() - start);
        String status = report.getStatus() == null ? "UNKNOWN" : report.getStatus().trim().toUpperCase(Locale.ROOT);
        boolean reachable = "UP".equals(status) || "DEGRADED".equals(status);
        return new ProbeOutcome(
                reachable,
                status,
                report.getPhysicalClusterId(),
                report.getVersion(),
                sanitizeMessage(report.getMessage(), sec),
                latency,
                report.getMetrics()
        );
    }

    private static boolean isBuiltInType(String typeCode) {
        return BuiltInComponentPlugins.TYPE_KAFKA.equals(typeCode)
                || BuiltInComponentPlugins.TYPE_HBASE.equals(typeCode)
                || BuiltInComponentPlugins.TYPE_DORIS.equals(typeCode)
                || BuiltInComponentPlugins.TYPE_FLINK.equals(typeCode);
    }

    private static String findColumnIgnoreCase(ResultSet rs,
                                               ResultSetMetaData meta,
                                               int colCount,
                                               String... candidateNames) throws Exception {
        for (int i = 1; i <= colCount; i++) {
            String label = meta.getColumnLabel(i);
            String name = meta.getColumnName(i);
            for (String candidate : candidateNames) {
                if (candidate.equalsIgnoreCase(label) || candidate.equalsIgnoreCase(name)) {
                    return rs.getString(i);
                }
            }
        }
        return null;
    }

    private static String sanitizeMessage(String raw, Map<String, Object> secretConfig) {
        if (raw == null) {
            return "";
        }
        String sanitized = raw;
        if (secretConfig != null) {
            for (Object val : secretConfig.values()) {
                if (val instanceof String s && s.length() >= 3) {
                    sanitized = sanitized.replace(s, "******");
                }
            }
        }
        return sanitized;
    }
}
