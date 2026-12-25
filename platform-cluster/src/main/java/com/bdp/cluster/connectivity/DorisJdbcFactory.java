package com.bdp.cluster.connectivity;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Security-hardened Apache Doris MySQL-protocol JDBC factory.
 * <p>
 * Builds sanitized JDBC URLs, materializes custom {@code truststorePem} CA bundles into protected
 * temporary PKCS12 files via {@link KeytabMaterializer}, ensures password values never leak in thrown
 * exceptions, and computes the trusted FE/BE redirect allowlist for {@code DorisRedirectValidator}.
 */
@Component
public class DorisJdbcFactory {

    private static final Pattern SAFE_HOST_PATTERN = Pattern.compile("^[A-Za-z0-9._\\-\\[\\]:]+$");
    private static final Pattern SAFE_DB_PATTERN = Pattern.compile("^[A-Za-z0-9_$\\-]*$");
    private static final String TRUSTSTORE_TEMP_PASS_PREFIX = "bdp-doris-ts-";

    @FunctionalInterface
    public interface JdbcDriverConnector {
        Connection connect(String jdbcUrl, Properties properties) throws SQLException;
    }

    public record BuiltJdbcSpec(
            String jdbcUrl,
            Properties properties,
            KeytabMaterializer.Lease truststoreLease
    ) implements AutoCloseable {
        @Override
        public void close() {
            if (truststoreLease != null) {
                truststoreLease.close();
            }
        }
    }

    private final KeytabMaterializer keytabMaterializer;
    private final JdbcDriverConnector driverConnector;

    @Autowired
    public DorisJdbcFactory(KeytabMaterializer keytabMaterializer) {
        this(keytabMaterializer, DriverManager::getConnection);
    }

    public DorisJdbcFactory(KeytabMaterializer keytabMaterializer,
                            JdbcDriverConnector driverConnector) {
        this.keytabMaterializer = Objects.requireNonNull(keytabMaterializer, "keytabMaterializer must not be null");
        this.driverConnector = Objects.requireNonNull(driverConnector, "driverConnector must not be null");
    }

    public BuiltJdbcSpec buildJdbcSpec(String clusterCode,
                                       int configVersion,
                                       Map<String, Object> connectionConfig,
                                       Map<String, Object> secretConfig) {
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;

        String feHost = firstNonBlank(conn, "feHost", "host");
        if (feHost == null || !SAFE_HOST_PATTERN.matcher(feHost.trim()).matches()) {
            throw new BdpException("DORIS_CONFIG_INVALID", "Invalid or missing Doris feHost", 400);
        }
        int queryPort = intVal(conn, "queryPort", 9030);
        if (queryPort < 1 || queryPort > 65535) {
            throw new BdpException("DORIS_CONFIG_INVALID", "Doris queryPort must be in 1..65535", 400);
        }
        String database = firstNonBlank(conn, "database");
        String safeDb = database == null ? "" : database.trim();
        if (!SAFE_DB_PATTERN.matcher(safeDb).matches()) {
            throw new BdpException("DORIS_CONFIG_INVALID", "Invalid Doris database identifier", 400);
        }
        String username = firstNonBlank(conn, "username", "user");
        if (username == null) {
            username = "root";
        }
        String password = firstNonBlank(sec, "password", "dorisPassword");
        if (password == null) {
            password = "";
        }
        boolean tlsEnabled = boolVal(conn, "tlsEnabled", false);
        String truststorePem = firstNonBlank(sec, "truststorePem");

        int connectTimeoutMs = intVal(conn, "connectTimeoutMs", 5000);
        int socketTimeoutMs = intVal(conn, "socketTimeoutMs", 15000);

        String jdbcUrl = "jdbc:mysql://" + feHost.trim() + ":" + queryPort + "/" + safeDb
                + "?useUnicode=true&characterEncoding=UTF-8"
                + "&allowLoadLocalInfile=false&allowUrlInLocalInfile=false&autoDeserialize=false";

        Properties props = new Properties();
        props.setProperty("user", username.trim());
        props.setProperty("password", password);
        props.setProperty("connectTimeout", String.valueOf(connectTimeoutMs));
        props.setProperty("socketTimeout", String.valueOf(socketTimeoutMs));

        KeytabMaterializer.Lease truststoreLease = null;
        if (tlsEnabled) {
            if (truststorePem != null && !truststorePem.isBlank()) {
                String storePass = TRUSTSTORE_TEMP_PASS_PREFIX + configVersion;
                byte[] pkcs12Bytes = PemSslContextHelper.toPkcs12Bytes(truststorePem, storePass.toCharArray());
                String logicalKey = "doris-truststore-" + (clusterCode == null || clusterCode.isBlank() ? "adhoc" : clusterCode.trim());
                truststoreLease = keytabMaterializer.acquire(logicalKey, configVersion, pkcs12Bytes, ".p12");
                props.setProperty("sslMode", "VERIFY_CA");
                props.setProperty("trustCertificateKeyStoreUrl", truststoreLease.getPath().toUri().toString());
                props.setProperty("trustCertificateKeyStoreType", "PKCS12");
                props.setProperty("trustCertificateKeyStorePassword", storePass);
            } else {
                props.setProperty("sslMode", "REQUIRED");
            }
        } else {
            props.setProperty("sslMode", "DISABLED");
        }

        return new BuiltJdbcSpec(jdbcUrl, props, truststoreLease);
    }

    public Connection openConnection(String clusterCode,
                                     int configVersion,
                                     Map<String, Object> connectionConfig,
                                     Map<String, Object> secretConfig) {
        BuiltJdbcSpec spec = buildJdbcSpec(clusterCode, configVersion, connectionConfig, secretConfig);
        String password = spec.properties().getProperty("password");
        String tsPassword = spec.properties().getProperty("trustCertificateKeyStorePassword");
        try {
            Connection rawConn = driverConnector.connect(spec.jdbcUrl(), spec.properties());
            if (spec.truststoreLease() == null) {
                return rawConn;
            }
            return wrapConnectionWithLease(rawConn, spec.truststoreLease(), password, tsPassword);
        } catch (Exception ex) {
            spec.close();
            throw new BdpException(
                    "DORIS_JDBC_CONNECT_FAILED",
                    "Failed connecting to Doris JDBC endpoint for cluster '" + clusterCode + "': "
                            + sanitizeSecretText(ex.getMessage(), password, tsPassword),
                    502
            );
        }
    }

    /**
     * Builds the canonical FE + BE {@code host:port} allowlist for {@code DorisRedirectValidator}.
     */
    public static Set<String> buildAllowedRedirectEndpoints(Map<String, Object> connectionConfig) {
        if (connectionConfig == null || connectionConfig.isEmpty()) {
            return Set.of();
        }
        Set<String> endpoints = new LinkedHashSet<>();
        String feHost = firstNonBlank(connectionConfig, "feHost", "host");
        int feHttpPort = intVal(connectionConfig, "feHttpPort", 8030);
        int beHttpPort = intVal(connectionConfig, "beHttpPort", 8040);
        if (feHost != null && !feHost.isBlank()) {
            String normHost = feHost.trim().toLowerCase(Locale.ROOT);
            endpoints.add(normHost + ":" + feHttpPort);
            endpoints.add(normHost + ":" + beHttpPort);
        }
        Object rawAllowed = connectionConfig.get("allowedRedirectEndpoints");
        if (rawAllowed instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    endpoints.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
        } else if (rawAllowed instanceof String csv && !csv.isBlank()) {
            for (String token : csv.split(",")) {
                if (!token.isBlank()) {
                    endpoints.add(token.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        return Collections.unmodifiableSet(endpoints);
    }

    public static String sanitizeSecretText(String rawMessage, String... secretsToScrub) {
        if (rawMessage == null) {
            return "";
        }
        String sanitized = rawMessage;
        if (secretsToScrub != null) {
            for (String secret : secretsToScrub) {
                if (secret != null && !secret.isEmpty()) {
                    sanitized = sanitized.replace(secret, "******");
                }
            }
        }
        return sanitized;
    }

    private static Connection wrapConnectionWithLease(Connection delegate,
                                                      KeytabMaterializer.Lease lease,
                                                      String... secretsToScrub) {
        AtomicBoolean leaseClosed = new AtomicBoolean(false);
        InvocationHandler handler = (proxy, method, args) -> {
            if ("close".equals(method.getName()) && (args == null || args.length == 0)) {
                try {
                    if (delegate != null) {
                        delegate.close();
                    }
                    return null;
                } finally {
                    if (leaseClosed.compareAndSet(false, true)) {
                        lease.close();
                    }
                }
            }
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException ite) {
                Throwable target = ite.getTargetException();
                if (target instanceof SQLException sqlEx) {
                    throw new SQLException(
                            sanitizeSecretText(sqlEx.getMessage(), secretsToScrub),
                            sqlEx.getSQLState(),
                            sqlEx.getErrorCode()
                    );
                }
                throw target;
            }
        };
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                handler
        );
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String str = String.valueOf(val);
                if (!str.isBlank()) {
                    return str;
                }
            }
        }
        return null;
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
