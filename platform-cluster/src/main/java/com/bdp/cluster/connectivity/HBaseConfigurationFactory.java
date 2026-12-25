package com.bdp.cluster.connectivity;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import jakarta.annotation.PreDestroy;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.HBaseConfiguration;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.ConnectionFactory;
import org.apache.hadoop.security.UserGroupInformation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.security.PrivilegedExceptionAction;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Security-hardened HBase {@link Configuration}, isolated per-cluster {@link UserGroupInformation},
 * and versioned reference-counted {@link Connection} factory.
 * <p>
 * Guarantees:
 * <ul>
 *   <li>Supports {@code SIMPLE} and {@code KERBEROS} authentication modes.</li>
 *   <li>Enforces a JVM-level conflict guard rejecting incompatible {@code krb5ConfPath} or
 *       JVM-global ZooKeeper SASL settings within the same JVM ({@code 400 HBASE_JVM_KRB5_CONFLICT}).</li>
 *   <li>Uses {@link UserGroupInformation#loginUserFromKeytabAndReturnUGI(String, String)}
 *       (never mutating global login user via {@code loginUserFromKeytab}) so multiple Kerberos
 *       principals execute concurrently in complete isolation.</li>
 *   <li>Reference-counted config-version rotation draining: in-flight RPC leases keep their
 *       {@link Connection} and materialized keytab file intact until completion.</li>
 * </ul>
 */
@Component
public class HBaseConfigurationFactory implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(HBaseConfigurationFactory.class);

    public static final String ERR_JVM_KRB5_CONFLICT = "HBASE_JVM_KRB5_CONFLICT";
    public static final String AUTH_SIMPLE = "SIMPLE";
    public static final String AUTH_KERBEROS = "KERBEROS";

    public record ClusterConnectionSpec(
            String clusterCode,
            int configVersion,
            Map<String, Object> connectionConfig,
            Map<String, Object> secretConfig
    ) {
        public ClusterConnectionSpec {
            if (clusterCode == null || clusterCode.isBlank()) {
                throw new IllegalArgumentException("clusterCode must not be blank");
            }
            connectionConfig = connectionConfig == null ? Map.of() : connectionConfig;
            secretConfig = secretConfig == null ? Map.of() : secretConfig;
        }

        @Override
        public String toString() {
            return "ClusterConnectionSpec{clusterCode=" + clusterCode + ", configVersion=" + configVersion + "}";
        }
    }

    @FunctionalInterface
    public interface HBaseAction<T> {
        T execute(Connection connection, Configuration configuration) throws Exception;
    }

    public interface UgiHandle {
        String principal();

        void checkTgtAndRelogin() throws IOException;

        <T> T doAs(PrivilegedExceptionAction<T> action) throws IOException, InterruptedException;
    }

    public interface UgiProvider {
        UgiHandle loginFromKeytab(Configuration conf, String principal, Path keytabPath) throws IOException;

        UgiHandle createSimpleUser(String username);
    }

    @FunctionalInterface
    public interface ConnectionOpener {
        Connection openConnection(Configuration conf, UgiHandle ugi) throws IOException, InterruptedException;
    }

    private final KeytabMaterializer keytabMaterializer;
    private final UgiProvider ugiProvider;
    private final ConnectionOpener connectionOpener;

    private final Object lock = new Object();
    private final Map<String, ManagedContext> activeContexts = new HashMap<>();
    private final List<ManagedContext> drainingContexts = new ArrayList<>();

    private String activeJvmKrb5ConfPath;
    private String activeJvmZkSaslClient;

    @Autowired
    public HBaseConfigurationFactory(KeytabMaterializer keytabMaterializer) {
        this(keytabMaterializer, new HadoopUgiProvider(), defaultConnectionOpener());
    }

    public HBaseConfigurationFactory(KeytabMaterializer keytabMaterializer,
                                     UgiProvider ugiProvider,
                                     ConnectionOpener connectionOpener) {
        this.keytabMaterializer = Objects.requireNonNull(keytabMaterializer, "keytabMaterializer must not be null");
        this.ugiProvider = Objects.requireNonNull(ugiProvider, "ugiProvider must not be null");
        this.connectionOpener = Objects.requireNonNull(connectionOpener, "connectionOpener must not be null");
    }

    public static String buildCacheKey(String clusterCode, String authMode, String principal, int configVersion) {
        String normCluster = clusterCode.trim();
        String normAuth = normalizeAuthMode(authMode);
        String normPrincipal = (principal == null || principal.isBlank()) ? AUTH_SIMPLE : principal.trim();
        return normCluster + ":" + normAuth + ":" + normPrincipal + ":" + configVersion;
    }

    public Configuration buildHadoopConfiguration(Map<String, Object> connectionConfig) {
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        String zkQuorum = stringVal(conn, "zkQuorum");
        if (zkQuorum == null || zkQuorum.isBlank()) {
            zkQuorum = stringVal(conn, "host");
        }
        if (zkQuorum == null || zkQuorum.isBlank()) {
            throw new BdpException("HBASE_CONFIG_INVALID", "HBase connectionConfig.zkQuorum is required", 400);
        }
        int zkPort = intVal(conn, "zkPort", 2181);
        String znodeParent = stringVal(conn, "znodeParent");
        if (znodeParent == null || znodeParent.isBlank()) {
            znodeParent = "/hbase";
        }
        int rpcTimeoutMs = intVal(conn, "rpcTimeoutMs", 5000);
        String authMode = normalizeAuthMode(stringVal(conn, "authMode"));

        Configuration conf = HBaseConfiguration.create();
        conf.set("hbase.zookeeper.quorum", zkQuorum.trim());
        conf.setInt("hbase.zookeeper.property.clientPort", zkPort);
        conf.set("zookeeper.znode.parent", znodeParent.trim());
        conf.setInt("hbase.rpc.timeout", rpcTimeoutMs);
        conf.setInt("hbase.client.operation.timeout", Math.max(rpcTimeoutMs * 2, 6000));
        conf.setInt("hbase.client.scanner.timeout.period", Math.max(rpcTimeoutMs * 2, 6000));
        conf.setInt("hbase.client.retries.number", 2);
        conf.setInt("zookeeper.recovery.retry", 1);

        if (AUTH_KERBEROS.equals(authMode)) {
            conf.set("hadoop.security.authentication", "kerberos");
            conf.set("hbase.security.authentication", "kerberos");
            String masterPrincipal = stringVal(conn, "masterPrincipal");
            if (masterPrincipal != null && !masterPrincipal.isBlank()) {
                conf.set("hbase.master.kerberos.principal", masterPrincipal.trim());
            }
            String rsPrincipal = stringVal(conn, "regionServerPrincipal");
            if (rsPrincipal != null && !rsPrincipal.isBlank()) {
                conf.set("hbase.regionserver.kerberos.principal", rsPrincipal.trim());
            }
        } else {
            conf.set("hadoop.security.authentication", "simple");
            conf.set("hbase.security.authentication", "simple");
        }
        return conf;
    }

    public <T> T executeProbe(ClusterConnectionSpec spec, HBaseAction<T> action) {
        // Unique namespace keeps both the UGI context and keytab isolated from committed versions.
        String probeId = "probe-" + java.util.UUID.randomUUID();
        ClusterConnectionSpec candidate = new ClusterConnectionSpec(probeId, spec.configVersion(),
                spec.connectionConfig(), spec.secretConfig());
        try {
            return executeWithLease(candidate, action);
        } finally {
            retireVersion(probeId, spec.configVersion());
        }
    }

    public <T> T executeWithLease(ClusterConnectionSpec spec, HBaseAction<T> action) {
        Objects.requireNonNull(action, "HBaseAction must not be null");
        try (ContextLease lease = acquireContextLease(spec)) {
            if (AUTH_KERBEROS.equals(lease.authMode())) {
                lease.ugi().checkTgtAndRelogin();
            }
            return lease.ugi().doAs((PrivilegedExceptionAction<T>) () ->
                    action.execute(lease.connection(), lease.configuration()));
        } catch (BdpException ex) {
            throw ex;
        } catch (Exception ex) {
            Throwable cause = (ex.getCause() != null && ex instanceof IOException) ? ex.getCause() : ex;
            if (cause instanceof BdpException bdpEx) {
                throw bdpEx;
            }
            throw new BdpException(
                    "HBASE_EXECUTION_FAILED",
                    "HBase operation failed for cluster '" + spec.clusterCode() + "'",
                    502
            );
        }
    }

    public ContextLease acquireContextLease(ClusterConnectionSpec spec) {
        Objects.requireNonNull(spec, "ClusterConnectionSpec must not be null");
        Map<String, Object> conn = spec.connectionConfig();
        Map<String, Object> sec = spec.secretConfig();

        String authMode = normalizeAuthMode(stringVal(conn, "authMode"));
        String principal = AUTH_KERBEROS.equals(authMode)
                ? requireKerberosPrincipal(spec.clusterCode(), conn)
                : AUTH_SIMPLE;
        String requestedKrb5 = normalizeOptionalPath(stringVal(conn, "krb5ConfPath"));
        String requestedZkSasl = normalizeOptionalLower(firstNonBlank(conn, "zookeeper.sasl.client", "zkSaslClient"));
        String cacheKey = buildCacheKey(spec.clusterCode(), authMode, principal, spec.configVersion());

        List<ManagedContext> toCloseOutsideLock = new ArrayList<>();
        ContextLease acquiredLease;

        synchronized (lock) {
            enforceAndClaimJvmGlobalsLocked(spec.clusterCode(), requestedKrb5, requestedZkSasl);

            // Retire any stale cached versions for the same clusterCode automatically
            retireStaleClusterContextsLocked(spec.clusterCode().trim(), cacheKey, toCloseOutsideLock);

            ManagedContext existing = activeContexts.get(cacheKey);
            if (existing != null && !existing.draining && !existing.closed && !isConnectionClosed(existing.connection)) {
                existing.refCount++;
                existing.inFlightCount++;
                acquiredLease = new ContextLease(this, existing);
            } else {
                if (existing != null) {
                    markDrainingLocked(cacheKey, existing, toCloseOutsideLock);
                }
                ManagedContext created = createContext(spec, cacheKey, authMode, principal, requestedKrb5, requestedZkSasl);
                // refCount = 1 (active cache ownership) + 1 (caller lease) = 2
                created.refCount = 2;
                created.inFlightCount = 1;
                activeContexts.put(cacheKey, created);
                acquiredLease = new ContextLease(this, created);
            }
        }

        closeContextsQuietly(toCloseOutsideLock);
        return acquiredLease;
    }

    public void retireVersion(String clusterCode, int configVersion) {
        if (clusterCode == null || clusterCode.isBlank()) {
            return;
        }
        String trimmedCluster = clusterCode.trim();
        List<ManagedContext> toCloseNow = new ArrayList<>();
        synchronized (lock) {
            List<String> keys = new ArrayList<>(activeContexts.keySet());
            for (String key : keys) {
                ManagedContext ctx = activeContexts.get(key);
                if (ctx != null && ctx.clusterCode.equals(trimmedCluster) && ctx.configVersion == configVersion) {
                    markDrainingLocked(key, ctx, toCloseNow);
                }
            }
            recomputeJvmGlobalsIfIdleLocked();
        }
        keytabMaterializer.retireVersion(keytabLogicalKey(trimmedCluster), configVersion);
        closeContextsQuietly(toCloseNow);
    }

    public void evictCluster(String clusterCode) {
        if (clusterCode == null || clusterCode.isBlank()) {
            return;
        }
        String trimmedCluster = clusterCode.trim();
        List<ManagedContext> toCloseNow = new ArrayList<>();
        synchronized (lock) {
            List<String> keys = new ArrayList<>(activeContexts.keySet());
            for (String key : keys) {
                ManagedContext ctx = activeContexts.get(key);
                if (ctx != null && ctx.clusterCode.equals(trimmedCluster)) {
                    markDrainingLocked(key, ctx, toCloseNow);
                }
            }
            recomputeJvmGlobalsIfIdleLocked();
        }
        keytabMaterializer.retireAllForKey(keytabLogicalKey(trimmedCluster));
        closeContextsQuietly(toCloseNow);
    }

    public int getInFlightCount(String clusterCode, int configVersion) {
        synchronized (lock) {
            for (ManagedContext ctx : activeContexts.values()) {
                if (ctx.clusterCode.equals(clusterCode) && ctx.configVersion == configVersion) {
                    return ctx.inFlightCount;
                }
            }
            for (ManagedContext ctx : drainingContexts) {
                if (ctx.clusterCode.equals(clusterCode) && ctx.configVersion == configVersion) {
                    return ctx.inFlightCount;
                }
            }
            return 0;
        }
    }

    public boolean isContextAlive(String clusterCode, int configVersion) {
        synchronized (lock) {
            for (ManagedContext ctx : activeContexts.values()) {
                if (ctx.clusterCode.equals(clusterCode) && ctx.configVersion == configVersion && !ctx.closed) {
                    return true;
                }
            }
            for (ManagedContext ctx : drainingContexts) {
                if (ctx.clusterCode.equals(clusterCode) && ctx.configVersion == configVersion && !ctx.closed) {
                    return true;
                }
            }
            return false;
        }
    }

    @Override
    @PreDestroy
    public void close() {
        List<ManagedContext> toCloseNow = new ArrayList<>();
        synchronized (lock) {
            List<String> keys = new ArrayList<>(activeContexts.keySet());
            for (String key : keys) {
                ManagedContext ctx = activeContexts.get(key);
                if (ctx != null) {
                    markDrainingLocked(key, ctx, toCloseNow);
                }
            }
            recomputeJvmGlobalsIfIdleLocked();
        }
        closeContextsQuietly(toCloseNow);
    }

    private void releaseLease(ManagedContext ctx) {
        boolean shouldCloseNow = false;
        synchronized (lock) {
            if (ctx.inFlightCount > 0) {
                ctx.inFlightCount--;
            }
            if (ctx.refCount > 0) {
                ctx.refCount--;
            }
            if (ctx.refCount == 0 && !ctx.closed) {
                ctx.closed = true;
                drainingContexts.remove(ctx);
                shouldCloseNow = true;
                recomputeJvmGlobalsIfIdleLocked();
            }
        }
        if (shouldCloseNow) {
            closeSingleContextQuietly(ctx);
        }
    }

    private void retireStaleClusterContextsLocked(String clusterCode,
                                                  String targetCacheKey,
                                                  List<ManagedContext> toCloseNow) {
        List<String> keys = new ArrayList<>(activeContexts.keySet());
        for (String key : keys) {
            if (key.equals(targetCacheKey)) {
                continue;
            }
            ManagedContext ctx = activeContexts.get(key);
            if (ctx != null && ctx.clusterCode.equals(clusterCode)) {
                keytabMaterializer.retireVersion(keytabLogicalKey(clusterCode), ctx.configVersion);
                markDrainingLocked(key, ctx, toCloseNow);
            }
        }
    }

    private void markDrainingLocked(String cacheKey, ManagedContext ctx, List<ManagedContext> toCloseNow) {
        activeContexts.remove(cacheKey, ctx);
        if (!ctx.draining) {
            ctx.draining = true;
            if (ctx.refCount > 0) {
                ctx.refCount--; // Release active-cache ownership reference
            }
            if (ctx.refCount == 0 && !ctx.closed) {
                ctx.closed = true;
                toCloseNow.add(ctx);
            } else if (!ctx.closed) {
                drainingContexts.add(ctx);
            }
        }
    }

    private void enforceAndClaimJvmGlobalsLocked(String clusterCode,
                                                 String requestedKrb5,
                                                 String requestedZkSasl) {
        if (requestedKrb5 != null) {
            if (activeJvmKrb5ConfPath != null && !activeJvmKrb5ConfPath.equals(requestedKrb5)) {
                throw new BdpException(
                        ERR_JVM_KRB5_CONFLICT,
                        "Cluster '" + clusterCode + "' requested krb5ConfPath='" + requestedKrb5
                                + "' which conflicts with active JVM krb5ConfPath='" + activeJvmKrb5ConfPath + "'",
                        400
                );
            }
            activeJvmKrb5ConfPath = requestedKrb5;
            System.setProperty("java.security.krb5.conf", requestedKrb5);
        }

        if (requestedZkSasl != null) {
            if (activeJvmZkSaslClient != null && !activeJvmZkSaslClient.equals(requestedZkSasl)) {
                throw new BdpException(
                        ERR_JVM_KRB5_CONFLICT,
                        "Cluster '" + clusterCode + "' requested JVM ZooKeeper SASL mode '" + requestedZkSasl
                                + "' which conflicts with active JVM ZooKeeper SASL mode '" + activeJvmZkSaslClient + "'",
                        400
                );
            }
            activeJvmZkSaslClient = requestedZkSasl;
        }
    }

    private void recomputeJvmGlobalsIfIdleLocked() {
        boolean anyKrb5StillAlive = false;
        boolean anyZkSaslStillAlive = false;
        for (ManagedContext ctx : activeContexts.values()) {
            if (!ctx.closed) {
                if (ctx.claimedKrb5Path != null) {
                    anyKrb5StillAlive = true;
                }
                if (ctx.claimedZkSasl != null) {
                    anyZkSaslStillAlive = true;
                }
            }
        }
        for (ManagedContext ctx : drainingContexts) {
            if (!ctx.closed) {
                if (ctx.claimedKrb5Path != null) {
                    anyKrb5StillAlive = true;
                }
                if (ctx.claimedZkSasl != null) {
                    anyZkSaslStillAlive = true;
                }
            }
        }
        if (!anyKrb5StillAlive) {
            activeJvmKrb5ConfPath = null;
        }
        if (!anyZkSaslStillAlive) {
            activeJvmZkSaslClient = null;
        }
    }

    private ManagedContext createContext(ClusterConnectionSpec spec,
                                         String cacheKey,
                                         String authMode,
                                         String principal,
                                         String claimedKrb5,
                                         String claimedZkSasl) {
        Configuration conf = buildHadoopConfiguration(spec.connectionConfig());
        KeytabMaterializer.Lease keytabLease = null;
        try {
            final UgiHandle ugi;
            if (AUTH_KERBEROS.equals(authMode)) {
                byte[] keytabBytes = decodeKeytabBytes(spec.clusterCode(), spec.secretConfig());
                keytabLease = keytabMaterializer.acquire(
                        keytabLogicalKey(spec.clusterCode()),
                        spec.configVersion(),
                        keytabBytes,
                        ".keytab"
                );
                ugi = ugiProvider.loginFromKeytab(conf, principal, keytabLease.getPath());
            } else {
                String simpleUser = firstNonBlank(spec.connectionConfig(), "simpleUsername", "username");
                if (simpleUser == null) {
                    simpleUser = System.getProperty("user.name", "bdp");
                }
                ugi = ugiProvider.createSimpleUser(simpleUser);
            }

            Connection connection = connectionOpener.openConnection(conf, ugi);
            return new ManagedContext(
                    cacheKey,
                    spec.clusterCode().trim(),
                    spec.configVersion(),
                    authMode,
                    conf,
                    ugi,
                    connection,
                    keytabLease,
                    claimedKrb5,
                    claimedZkSasl
            );
        } catch (BdpException ex) {
            if (keytabLease != null) {
                keytabLease.close();
            }
            throw ex;
        } catch (Exception ex) {
            if (keytabLease != null) {
                keytabLease.close();
            }
            throw new BdpException(
                    "HBASE_CONNECTION_INIT_FAILED",
                    "Failed initializing HBase connection context for cluster '" + spec.clusterCode() + "'",
                    502
            );
        }
    }

    private static byte[] decodeKeytabBytes(String clusterCode, Map<String, Object> secretConfig) {
        Object rawBytes = secretConfig.get("keytabBytes");
        if (rawBytes instanceof byte[] b && b.length > 0) {
            return b;
        }
        String b64 = stringVal(secretConfig, "keytabBase64");
        if (b64 == null || b64.isBlank()) {
            throw new BdpException(
                    "HBASE_KEYTAB_REQUIRED",
                    "secretConfig.keytabBase64 is required for KERBEROS HBase cluster '" + clusterCode + "'",
                    400
            );
        }
        try {
            byte[] decoded = Base64.getMimeDecoder().decode(b64.trim());
            if (decoded.length == 0) {
                throw new IllegalArgumentException("Decoded keytab is empty");
            }
            return decoded;
        } catch (IllegalArgumentException ex) {
            throw new BdpException(
                    "HBASE_KEYTAB_INVALID_BASE64",
                    "Invalid Base64 in secretConfig.keytabBase64 for cluster '" + clusterCode + "'",
                    400
            );
        }
    }

    private static String requireKerberosPrincipal(String clusterCode, Map<String, Object> conn) {
        String principal = firstNonBlank(conn, "kerberosPrincipal", "principal");
        if (principal == null || principal.isBlank()) {
            throw new BdpException(
                    "HBASE_PRINCIPAL_REQUIRED",
                    "connectionConfig.kerberosPrincipal is required for KERBEROS HBase cluster '" + clusterCode + "'",
                    400
            );
        }
        return principal.trim();
    }

    private static String keytabLogicalKey(String clusterCode) {
        return "hbase-keytab-" + clusterCode.trim();
    }

    private static String normalizeAuthMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTH_SIMPLE;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if (!AUTH_SIMPLE.equals(upper) && !AUTH_KERBEROS.equals(upper)) {
            throw new BdpException("HBASE_UNSUPPORTED_AUTH_MODE", "Unsupported HBase authMode: " + raw, 400);
        }
        return upper;
    }

    private static String normalizeOptionalPath(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    private static String normalizeOptionalLower(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isConnectionClosed(Connection connection) {
        try {
            return connection == null || connection.isClosed();
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void closeContextsQuietly(List<ManagedContext> contexts) {
        for (ManagedContext ctx : contexts) {
            closeSingleContextQuietly(ctx);
        }
    }

    private static void closeSingleContextQuietly(ManagedContext ctx) {
        try {
            if (ctx.connection != null) {
                ctx.connection.close();
            }
        } catch (Exception ex) {
            log.warn("Error closing retired HBase connection {}: {}", ctx.cacheKey, ex.getMessage());
        } finally {
            if (ctx.keytabLease != null) {
                try {
                    ctx.keytabLease.close();
                } catch (Exception ex) {
                    log.warn("Error releasing keytab lease for {}: {}", ctx.cacheKey, ex.getMessage());
                }
            }
        }
    }

    private static ConnectionOpener defaultConnectionOpener() {
        return (conf, ugi) -> {
            if (ugi != null) {
                return ugi.doAs((PrivilegedExceptionAction<Connection>) () -> ConnectionFactory.createConnection(conf));
            }
            return ConnectionFactory.createConnection(conf);
        };
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            String v = stringVal(map, key);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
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

    /**
     * Default Hadoop {@link UserGroupInformation} provider using isolated
     * {@link UserGroupInformation#loginUserFromKeytabAndReturnUGI(String, String)}.
     */
    public static final class HadoopUgiProvider implements UgiProvider {

        @Override
        public UgiHandle loginFromKeytab(Configuration conf, String principal, Path keytabPath) throws IOException {
            synchronized (HadoopUgiProvider.class) {
                if (!UserGroupInformation.isSecurityEnabled()) {
                    UserGroupInformation.setConfiguration(conf);
                }
            }
            // CRITICAL: Never use loginUserFromKeytab (which overwrites static JVM login user)!
            UserGroupInformation isolatedUgi = UserGroupInformation.loginUserFromKeytabAndReturnUGI(
                    principal,
                    keytabPath.toAbsolutePath().toString()
            );
            return new UgiHandle() {
                @Override
                public String principal() {
                    return isolatedUgi.getUserName();
                }

                @Override
                public void checkTgtAndRelogin() throws IOException {
                    isolatedUgi.checkTGTAndReloginFromKeytab();
                }

                @Override
                public <T> T doAs(PrivilegedExceptionAction<T> action) throws IOException, InterruptedException {
                    return isolatedUgi.doAs(action);
                }
            };
        }

        @Override
        public UgiHandle createSimpleUser(String username) {
            UserGroupInformation remoteUser = UserGroupInformation.createRemoteUser(username);
            return new UgiHandle() {
                @Override
                public String principal() {
                    return remoteUser.getUserName();
                }

                @Override
                public void checkTgtAndRelogin() {
                    // No-op for SIMPLE auth
                }

                @Override
                public <T> T doAs(PrivilegedExceptionAction<T> action) throws IOException, InterruptedException {
                    return remoteUser.doAs(action);
                }
            };
        }
    }

    private static final class ManagedContext {
        private final String cacheKey;
        private final String clusterCode;
        private final int configVersion;
        private final String authMode;
        private final Configuration configuration;
        private final UgiHandle ugi;
        private final Connection connection;
        private final KeytabMaterializer.Lease keytabLease;
        private final String claimedKrb5Path;
        private final String claimedZkSasl;

        private int refCount;
        private int inFlightCount;
        private boolean draining;
        private boolean closed;

        private ManagedContext(String cacheKey,
                               String clusterCode,
                               int configVersion,
                               String authMode,
                               Configuration configuration,
                               UgiHandle ugi,
                               Connection connection,
                               KeytabMaterializer.Lease keytabLease,
                               String claimedKrb5Path,
                               String claimedZkSasl) {
            this.cacheKey = cacheKey;
            this.clusterCode = clusterCode;
            this.configVersion = configVersion;
            this.authMode = authMode;
            this.configuration = configuration;
            this.ugi = ugi;
            this.connection = connection;
            this.keytabLease = keytabLease;
            this.claimedKrb5Path = claimedKrb5Path;
            this.claimedZkSasl = claimedZkSasl;
        }
    }

    public static final class ContextLease implements AutoCloseable {
        private final HBaseConfigurationFactory owner;
        private final ManagedContext ctx;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private ContextLease(HBaseConfigurationFactory owner, ManagedContext ctx) {
            this.owner = owner;
            this.ctx = ctx;
        }

        public String cacheKey() {
            return ctx.cacheKey;
        }

        public String clusterCode() {
            return ctx.clusterCode;
        }

        public int configVersion() {
            return ctx.configVersion;
        }

        public String authMode() {
            return ctx.authMode;
        }

        public Configuration configuration() {
            return ctx.configuration;
        }

        public UgiHandle ugi() {
            return ctx.ugi;
        }

        public Connection connection() {
            return ctx.connection;
        }

        public Path keytabPath() {
            return ctx.keytabLease == null ? null : ctx.keytabLease.getPath();
        }

        public boolean isDraining() {
            return ctx.draining;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                owner.releaseLease(ctx);
            }
        }
    }
}
