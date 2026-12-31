package com.bdp.datasource.service;

import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KafkaClientPropertiesFactory;
import com.bdp.common.security.KeytabMaterializer;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.sql.Connection;
import java.sql.Statement;
import java.sql.SQLException;
import java.util.Collection;
import java.util.stream.Collectors;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * Default live connectivity checker for Kafka, Doris, and HBase data sources.
 * <p>
 * Supports cluster-aware security factories ({@link KafkaClientPropertiesFactory},
 * {@link HBaseConfigurationFactory}, {@link DorisJdbcFactory}) when security protocols
 * or encrypted {@code secretConfig} credentials are supplied, while preserving fast TCP
 * endpoint checks for unauthenticated local/test endpoints and scrubbing secrets from
 * all diagnostic messages.
 */
@Component
public class DefaultDatasourceConnectivityChecker implements DatasourceConnectivityChecker {

    private static final int CONNECT_TIMEOUT_MS = 2500;

    private final KeytabMaterializer keytabMaterializer;
    private final HBaseConfigurationFactory hbaseConfigurationFactory;
    private final DorisJdbcFactory dorisJdbcFactory;

    public DefaultDatasourceConnectivityChecker() {
        this(null, null, null);
    }

    @Autowired
    public DefaultDatasourceConnectivityChecker(KeytabMaterializer keytabMaterializer,
                                                HBaseConfigurationFactory hbaseConfigurationFactory,
                                                DorisJdbcFactory dorisJdbcFactory) {
        this.keytabMaterializer = keytabMaterializer;
        this.hbaseConfigurationFactory = hbaseConfigurationFactory;
        this.dorisJdbcFactory = dorisJdbcFactory;
    }

    @Override
    public ConnectivityCheckResult check(DatasourceType type, Map<String, Object> config) {
        return check(type, null, 1, config, Map.of());
    }

    @Override
    public ConnectivityCheckResult check(DatasourceType type,
                                         String clusterCode,
                                         int configVersion,
                                         Map<String, Object> config,
                                         Map<String, Object> secretConfig) {
        long start = System.currentTimeMillis();
        if (type == null) {
            return new ConnectivityCheckResult(false, "", 0, "datasourceType is required");
        }
        if (config == null || config.isEmpty()) {
            return new ConnectivityCheckResult(false, "", 0, "connectionConfig is empty");
        }
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;
        String effectiveCode = (clusterCode == null || clusterCode.isBlank())
                ? "adhoc-ds-" + type.name().toLowerCase(Locale.ROOT)
                : clusterCode.trim();
        int effectiveVer = Math.max(1, configVersion);

        return switch (type) {
            case KAFKA -> checkKafka(effectiveCode, effectiveVer, config, sec, start);
            case DORIS, DORIS_SINK -> checkDoris(effectiveCode, effectiveVer, config, sec, start);
            case HBASE_LOOKUP, HBASE_SINK -> checkHBase(effectiveCode, effectiveVer, config, sec, start);
        };
    }

    private ConnectivityCheckResult checkKafka(String clusterCode,
                                               int configVersion,
                                               Map<String, Object> config,
                                               Map<String, Object> sec,
                                               long start) {
        String bootstrap = stringVal(config, "bootstrapServers");
        if (bootstrap == null || bootstrap.isBlank()) {
            bootstrap = stringVal(config, "bootstrap.servers");
        }
        if (bootstrap == null || bootstrap.isBlank()) {
            return new ConnectivityCheckResult(false, "", 0, "Missing required field: bootstrapServers");
        }
        String firstBroker = bootstrap.split(",")[0].trim();

        String protocol = stringVal(config, "securityProtocol");
        if (protocol == null || protocol.isBlank()) {
            protocol = stringVal(config, "security.protocol");
        }
        boolean hasAuthOrTls = (protocol != null && !"PLAINTEXT".equalsIgnoreCase(protocol)) || !sec.isEmpty();

        // Always validate security properties via KafkaClientPropertiesFactory first
        try (KafkaClientPropertiesFactory.BuiltKafkaConfig built =
                     KafkaClientPropertiesFactory.buildConfig(config, sec, keytabMaterializer, "ds-" + clusterCode, configVersion)) {
            if (hasAuthOrTls) {
                Properties props = new Properties();
                props.putAll(built.getProperties());
                props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 3500);
                props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 5000);
                props.put(AdminClientConfig.RETRIES_CONFIG, 1);
                props.put(AdminClientConfig.CLIENT_ID_CONFIG, "bdp-ds-check-" + clusterCode);
                try (AdminClient admin = AdminClient.create(props)) {
                    String remoteId = admin.describeCluster().clusterId().get(5, TimeUnit.SECONDS);
                    long latency = System.currentTimeMillis() - start;
                    return new ConnectivityCheckResult(
                            true,
                            firstBroker,
                            latency,
                            "Authenticated Kafka AdminClient probe succeeded (clusterId=" + remoteId + ")"
                    );
                }
            }
        } catch (BdpException ex) {
            throw ex;
        } catch (IllegalArgumentException ex) {
            throw new BdpException("DATASOURCE_VALIDATION_FAILED", sanitize(ex.getMessage(), sec), 400);
        } catch (Exception ex) {
            long latency = System.currentTimeMillis() - start;
            return new ConnectivityCheckResult(false, firstBroker, latency,
                    "Kafka security connectivity probe failed: " + sanitize(ex.getMessage(), sec));
        }

        HostPort hp = parseHostPort(firstBroker, 9092);
        return probeTcp(hp.host(), hp.port(), firstBroker, start);
    }

    @Override
    public ConnectivityCheckResult checkDorisRead(String clusterCode, int version,
                                                  Map<String, Object> config, Map<String, Object> secrets,
                                                  Collection<String> fields) {
        if (dorisJdbcFactory == null) {
            return new ConnectivityCheckResult(false, "", 0, "DORIS_READ_UNCONFIRMED");
        }
        long start = System.currentTimeMillis();
        String host = stringVal(config, "feHost");
        if (host == null || host.isBlank()) host = stringVal(config, "host");
        String endpoint = host + ":" + intVal(config, "queryPort", 9030);
        String database = stringVal(config, "database");
        String table = stringVal(config, "tableName");
        if (!validIdentifier(database) || !validIdentifier(table)
                || fields.stream().anyMatch(name -> !validIdentifier(name))) {
            return new ConnectivityCheckResult(false, endpoint, 0, "DORIS_MAPPING_INVALID");
        }
        // Only identifiers from the canonical binding. No user SQL, no row materialization.
        String projection = fields.isEmpty() ? "*" : fields.stream()
                .map(name -> "`" + name + "`").collect(Collectors.joining(", "));
        String sql = "SELECT " + projection + " FROM `" + database + "`.`" + table + "` LIMIT 0";
        try (Connection conn = dorisJdbcFactory.openConnection(clusterCode, version, config, secrets);
             Statement stmt = conn.createStatement()) {
            stmt.setQueryTimeout(5);
            try (var result = stmt.executeQuery(sql)) {
                if (result == null) return new ConnectivityCheckResult(false, endpoint,
                        System.currentTimeMillis() - start, "DORIS_READ_UNCONFIRMED");
                return new ConnectivityCheckResult(true, endpoint, System.currentTimeMillis() - start,
                        fields.isEmpty() ? "DORIS_TABLE_READABLE" : "DORIS_FIELDS_READABLE");
            }
        } catch (SQLException ex) {
            return new ConnectivityCheckResult(false, endpoint, System.currentTimeMillis() - start, readFailure(ex));
        } catch (BdpException ex) {
            // Never forward the driver's message, SQL, or connection properties.
            return new ConnectivityCheckResult(false, endpoint, System.currentTimeMillis() - start,
                    "DORIS_CONNECTION_FAILED");
        }
    }

    private static boolean validIdentifier(String name) {
        return name != null && name.matches("[A-Za-z0-9_$-]{1,128}");
    }

    private static String readFailure(SQLException ex) {
        String state = ex.getSQLState();
        int code = ex.getErrorCode();
        if ("42S02".equals(state) || code == 1146) return "DORIS_TABLE_MISSING";
        if ("42S22".equals(state) || code == 1054) return "DORIS_COLUMN_MISSING";
        if ("42501".equals(state) || code == 90096 || code == 1142 || code == 1143 || code == 1044) {
            return "DORIS_READ_DENIED";
        }
        return "DORIS_READ_UNCONFIRMED";
    }

    private ConnectivityCheckResult checkDoris(String clusterCode,
                                               int configVersion,
                                               Map<String, Object> config,
                                               Map<String, Object> sec,
                                               long start) {
        String host = stringVal(config, "feHost");
        if (host == null || host.isBlank()) {
            host = stringVal(config, "host");
        }
        if (host == null || host.isBlank()) {
            return new ConnectivityCheckResult(false, "", 0, "Missing required field: host (or feHost)");
        }
        int port = intVal(config, "queryPort", intVal(config, "httpPort", 9030));
        String endpoint = host + ":" + port;

        boolean tlsEnabled = Boolean.TRUE.equals(config.get("tlsEnabled"))
                || "true".equalsIgnoreCase(stringVal(config, "tlsEnabled"));
        boolean useJdbcProbe = dorisJdbcFactory != null && (tlsEnabled || !sec.isEmpty());

        if (dorisJdbcFactory != null) {
            // Validate sanitized JDBC URL & truststore PEM parameters via DorisJdbcFactory
            try (DorisJdbcFactory.BuiltJdbcSpec ignored =
                         dorisJdbcFactory.buildJdbcSpec(clusterCode, configVersion, config, sec)) {
                // Validated
            } catch (BdpException ex) {
                throw ex;
            } catch (Exception ex) {
                long latency = System.currentTimeMillis() - start;
                return new ConnectivityCheckResult(false, endpoint, latency,
                        "Invalid Doris security configuration: " + sanitize(ex.getMessage(), sec));
            }
        }

        if (useJdbcProbe) {
            try (Connection jdbcConn = dorisJdbcFactory.openConnection(clusterCode, configVersion, config, sec);
                 Statement stmt = jdbcConn.createStatement()) {
                stmt.execute("SELECT 1");
                long latency = System.currentTimeMillis() - start;
                return new ConnectivityCheckResult(true, endpoint, latency, "Doris JDBC connection succeeded");
            } catch (Exception ex) {
                long latency = System.currentTimeMillis() - start;
                return new ConnectivityCheckResult(false, endpoint, latency,
                        "Doris JDBC connectivity check failed: " + sanitize(ex.getMessage(), sec));
            }
        }

        return probeTcp(host, port, endpoint, start);
    }

    private ConnectivityCheckResult checkHBase(String clusterCode,
                                               int configVersion,
                                               Map<String, Object> config,
                                               Map<String, Object> sec,
                                               long start) {
        String zkQuorum = stringVal(config, "zkQuorum");
        if (zkQuorum == null || zkQuorum.isBlank()) {
            zkQuorum = stringVal(config, "host");
        }
        if (zkQuorum == null || zkQuorum.isBlank()) {
            return new ConnectivityCheckResult(false, "", 0, "Missing required field: zkQuorum");
        }
        String firstHost = zkQuorum.split(",")[0].trim();
        int zkPort = intVal(config, "zkPort", 2181);
        HostPort hp = firstHost.contains(":") ? parseHostPort(firstHost, zkPort) : new HostPort(firstHost, zkPort);
        String endpoint = hp.host() + ":" + hp.port();

        String authMode = stringVal(config, "authMode");
        boolean isKerberos = "KERBEROS".equalsIgnoreCase(authMode);

        if (hbaseConfigurationFactory != null) {
            // Always validate Hadoop/HBase configuration structure
            hbaseConfigurationFactory.buildHadoopConfiguration(config);
            if (isKerberos || !sec.isEmpty()) {
                try {
                    HBaseConfigurationFactory.ClusterConnectionSpec spec =
                            new HBaseConfigurationFactory.ClusterConnectionSpec(clusterCode, configVersion, config, sec);
                    return hbaseConfigurationFactory.executeProbe(spec, (conn, conf) -> {
                        try (Admin admin = conn.getAdmin()) {
                            admin.getClusterMetrics();
                        }
                        long latency = System.currentTimeMillis() - start;
                        return new ConnectivityCheckResult(true, endpoint, latency,
                                "HBase authenticated connection probe succeeded");
                    });
                } catch (BdpException ex) {
                    if (ex.getHttpStatus() >= 400 && ex.getHttpStatus() < 500) {
                        throw ex;
                    }
                    long latency = System.currentTimeMillis() - start;
                    return new ConnectivityCheckResult(false, endpoint, latency, sanitize(ex.getMessage(), sec));
                } catch (Exception ex) {
                    long latency = System.currentTimeMillis() - start;
                    return new ConnectivityCheckResult(false, endpoint, latency,
                            "HBase connectivity probe failed: " + sanitize(ex.getMessage(), sec));
                }
            }
        }

        return probeTcp(hp.host(), hp.port(), endpoint, start);
    }

    private ConnectivityCheckResult probeTcp(String host, int port, String label, long start) {
        if (host == null || host.isBlank() || port <= 0 || port > 65535) {
            return new ConnectivityCheckResult(false, label, 0, "Invalid host or port: " + label);
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            long latency = System.currentTimeMillis() - start;
            return new ConnectivityCheckResult(true, label, latency, "TCP connection succeeded");
        } catch (Exception ex) {
            long latency = System.currentTimeMillis() - start;
            return new ConnectivityCheckResult(false, label, latency,
                    "Unable to reach endpoint " + label + ": " + ex.getMessage());
        }
    }

    private static String sanitize(String raw, Map<String, Object> secretConfig) {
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

    private record HostPort(String host, int port) {
    }

    private HostPort parseHostPort(String raw, int defaultPort) {
        String[] parts = raw.split(":");
        String host = parts[0].trim();
        int port = defaultPort;
        if (parts.length > 1) {
            try {
                port = Integer.parseInt(parts[1].trim());
            } catch (NumberFormatException ignored) {
                port = -1;
            }
        }
        return new HostPort(host, port);
    }

    private String stringVal(Map<String, Object> map, String key) {
        Object val = map.get(key);
        return val == null ? null : String.valueOf(val).trim();
    }

    private int intVal(Map<String, Object> map, String key, int defaultValue) {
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
}
