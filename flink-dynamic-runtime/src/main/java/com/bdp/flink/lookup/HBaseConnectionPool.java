package com.bdp.flink.lookup;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.control.StorageIdentity;
import com.bdp.common.security.KeytabMaterializer;
import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.HBaseConfiguration;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.ConnectionFactory;
import org.apache.hadoop.security.UserGroupInformation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.security.PrivilegedExceptionAction;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Cluster-aware, version-draining HBase {@link Connection} pool supporting both {@code SIMPLE}
 * and isolated per-cluster {@code KERBEROS} {@link UserGroupInformation} contexts.
 * <p>
 * Key invariants:
 * <ul>
 *   <li>Contexts are keyed by {@code clusterCode + ":" + authMode + ":" + principal + ":" + configVersion}.</li>
 *   <li>{@code KERBEROS} mode materializes protected {@code 0600}/owner-ACL temp keytabs via
 *       {@link KeytabMaterializer}, creates an isolated UGI via
 *       {@link UserGroupInformation#loginUserFromKeytabAndReturnUGI(String, String)} (never mutating
 *       global {@code loginUserFromKeytab}), runs operations inside {@code ugi.doAs(...)}, and renews
 *       TGTs via {@link UserGroupInformation#checkTGTAndReloginFromKeytab()}.</li>
 *   <li>When a newer {@code configVersion} arrives for {@code clusterCode}, older version contexts are
 *       marked retired and drained cleanly: active in-flight {@link ConnectionLease}s continue
 *       uninterrupted, and the retired {@link Connection} + temporary keytab file are closed/zero-wiped
 *       as soon as the last in-flight lease closes.</li>
 *   <li>Incompatible multi-cluster JVM-level {@code krb5.conf} overrides are explicitly rejected.</li>
 * </ul>
 */
public class HBaseConnectionPool implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(HBaseConnectionPool.class);

    private static final Object JVM_KRB5_LOCK = new Object();
    private static String activeJvmKrb5Config;

    @FunctionalInterface
    public interface HBaseAction<T> {
        T run(Connection connection) throws Exception;
    }

    @FunctionalInterface
    public interface UgiLoginFunction {
        UserGroupInformation loginFromKeytab(Configuration conf, String principal, Path keytabPath) throws IOException;
    }

    @FunctionalInterface
    public interface ConnectionCreator {
        Connection create(Configuration conf, UserGroupInformation ugi) throws IOException;
    }

    private static String requireQuorum(String quorum) {
        if (quorum == null || quorum.isBlank()) throw new IllegalArgumentException("HBase zkQuorum required");
        return quorum.trim();
    }

    public record HBaseClientSpec(
            String clusterCode,
            String authMode,
            String principal,
            int configVersion,
            String zkQuorum,
            int zkPort,
            String znodeParent,
            int timeoutMs,
            byte[] keytabBytes,
            String masterPrincipal,
            String regionServerPrincipal,
            String rpcProtection,
            String krb5Conf
    ) {
        public HBaseClientSpec {
            zkQuorum = zkQuorum == null ? "" : zkQuorum.trim();
            zkPort = zkPort <= 0 ? 2181 : zkPort;
            znodeParent = (znodeParent == null || znodeParent.isBlank()) ? "/hbase" : znodeParent.trim();
            clusterCode = (clusterCode == null || clusterCode.isBlank())
                    ? (zkQuorum + ":" + zkPort + ":" + znodeParent)
                    : clusterCode.trim();
            authMode = (authMode == null || authMode.isBlank())
                    ? "SIMPLE"
                    : authMode.trim().toUpperCase(Locale.ROOT);
            if (!"SIMPLE".equals(authMode) && !"KERBEROS".equals(authMode)) {
                throw new IllegalArgumentException("Unsupported HBase authMode: " + authMode);
            }
            principal = principal == null ? "" : principal.trim();
            if ("KERBEROS".equals(authMode)) {
                if (principal.isEmpty()) {
                    throw new IllegalArgumentException("HBase KERBEROS authMode requires a non-blank principal");
                }
                if (keytabBytes == null || keytabBytes.length == 0) {
                    throw new IllegalArgumentException("HBase KERBEROS authMode requires keytabBase64/keytabBytes");
                }
            }
            configVersion = Math.max(1, configVersion);
            timeoutMs = Math.max(500, timeoutMs);
            keytabBytes = keytabBytes == null ? null : keytabBytes.clone();
        }

        public String poolKey() {
            return clusterCode + ":" + authMode + ":" + principal + ":" + configVersion;
        }

        public String keytabLogicalKey() {
            return "hbase-" + clusterCode + "-" + principal;
        }

        public static HBaseClientSpec simple(String zkQuorum, int zkPort, String znodeParent, int timeoutMs) {
            return new HBaseClientSpec(
                    null, "SIMPLE", "", 1, zkQuorum, zkPort, znodeParent, timeoutMs,
                    null, null, null, null, null
            );
        }

        public static HBaseClientSpec fromResolvedSpec(ResolvedStorageSpecDto spec, int defaultTimeoutMs) {
            Objects.requireNonNull(spec, "spec is required");
            return fromMaps(
                    spec.getClusterCode(),
                    spec.getConfigVersion(),
                    spec.getConnectionConfig(),
                    spec.getSecretConfig(),
                    defaultTimeoutMs
            );
        }

        public static HBaseClientSpec fromMaps(String clusterCode,
                                               int configVersion,
                                               Map<String, Object> connectionConfig,
                                               Map<String, Object> secretConfig,
                                               int defaultTimeoutMs) {
            Map<String, Object> conn = connectionConfig == null ? Collections.emptyMap() : connectionConfig;
            Map<String, Object> sec = secretConfig == null ? Collections.emptyMap() : secretConfig;

            String zkQuorum = firstNonBlank(conn, "zkQuorum", "hbase.zookeeper.quorum", "host");
            int zkPort = intVal(firstNonNull(conn, "zkPort", "hbase.zookeeper.property.clientPort", "port"), 2181);
            String znode = firstNonBlank(conn, "znodeParent", "zookeeper.znode.parent");
            int timeoutMs = intVal(firstNonNull(conn, "timeoutMs", "lookupTimeoutMs", "rpcTimeoutMs"), defaultTimeoutMs);

            String rawAuth = firstNonBlank(conn, "authMode", "securityMode", "hbase.security.authentication");
            String principal = firstNonBlankEither(conn, sec, "kerberosPrincipal", "principal", "clientPrincipal");
            byte[] keytab = extractKeytabBytes(sec, conn);
            if (rawAuth == null && keytab != null && principal != null) {
                rawAuth = "KERBEROS";
            }

            String masterPrinc = firstNonBlank(conn, "masterPrincipal", "hbaseMasterPrincipal", "hbase.master.kerberos.principal");
            String rsPrinc = firstNonBlank(conn, "regionServerPrincipal", "hbaseRegionServerPrincipal", "hbase.regionserver.kerberos.principal");
            String rpcProt = firstNonBlank(conn, "rpcProtection", "hbase.rpc.protection");
            String krb5 = firstNonBlankEither(conn, sec, "krb5Conf", "krb5ConfPath", "java.security.krb5.conf");

            String effectiveClusterCode = (clusterCode != null && !clusterCode.isBlank())
                    ? clusterCode
                    : firstNonBlank(conn, "clusterCode");
            int effectiveVer = configVersion > 0 ? configVersion : intVal(conn.get("configVersion"), 1);

            return new HBaseClientSpec(
                    effectiveClusterCode,
                    rawAuth,
                    principal,
                    effectiveVer,
                    zkQuorum,
                    zkPort,
                    znode,
                    timeoutMs,
                    keytab,
                    masterPrinc,
                    rsPrinc,
                    rpcProt,
                    krb5
            );
        }

        private static byte[] extractKeytabBytes(Map<String, Object> primary, Map<String, Object> secondary) {
            Object rawBytes = primary.get("keytabBytes");
            if (!(rawBytes instanceof byte[])) {
                rawBytes = secondary.get("keytabBytes");
            }
            if (rawBytes instanceof byte[] bytes && bytes.length > 0) {
                return bytes;
            }
            String b64 = firstNonBlankEither(primary, secondary, "keytabBase64");
            if (b64 != null) {
                try {
                    return Base64.getMimeDecoder().decode(b64.trim());
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Invalid Base64 in HBase keytabBase64");
                }
            }
            return null;
        }
    }

    public final class ConnectionLease implements AutoCloseable {
        private final PooledContext context;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private ConnectionLease(PooledContext context) {
            this.context = context;
        }

        public Connection getConnection() {
            return context.connection;
        }

        public UserGroupInformation getUgi() {
            return context.ugi;
        }

        public String getPoolKey() {
            return context.poolKey;
        }

        public int getConfigVersion() {
            return context.configVersion;
        }

        public Path getMaterializedKeytabPath() {
            return context.keytabLease == null ? null : context.keytabLease.getPath();
        }

        public <T> T execute(HBaseAction<T> action) throws Exception {
            Objects.requireNonNull(action, "action is required");
            if (context.ugi == null) {
                return action.run(context.connection);
            }
            if (context.ugi.isFromKeytab()) {
                context.ugi.checkTGTAndReloginFromKeytab();
            }
            return context.ugi.doAs((PrivilegedExceptionAction<T>) () -> action.run(context.connection));
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                releaseLease(context);
            }
        }
    }

    private static final class PooledContext {
        final String poolKey;
        final String clusterCode;
        final String authMode;
        final String principal;
        final int configVersion;
        final StorageIdentity identity;
        final String keytabLogicalKey;
        final Connection connection;
        final UserGroupInformation ugi;
        final KeytabMaterializer.Lease keytabLease;
        final AtomicInteger activeLeases = new AtomicInteger(0);
        boolean retired = false;
        boolean closed = false;

        PooledContext(HBaseClientSpec spec, String keytabLogicalKey, StorageIdentity identity,
                      Connection connection,
                      UserGroupInformation ugi,
                      KeytabMaterializer.Lease keytabLease) {
            this.poolKey = spec.poolKey();
            this.clusterCode = spec.clusterCode();
            this.authMode = spec.authMode();
            this.principal = spec.principal();
            this.configVersion = spec.configVersion();
            this.keytabLogicalKey = keytabLogicalKey;
            this.identity = identity;
            this.connection = connection;
            this.ugi = ugi;
            this.keytabLease = keytabLease;
        }
    }

    private final Object lock = new Object();
    private final Map<String, PooledContext> contexts = new HashMap<>();
    private final KeytabMaterializer keytabMaterializer;
    private final boolean ownsMaterializer;
    private final UgiLoginFunction ugiLoginFunction;
    private final ConnectionCreator connectionCreator;

    public HBaseConnectionPool() {
        this(new KeytabMaterializer(), true, HBaseConnectionPool::defaultUgiLogin, HBaseConnectionPool::defaultCreateConnection);
    }

    public HBaseConnectionPool(KeytabMaterializer keytabMaterializer,
                               boolean ownsMaterializer,
                               UgiLoginFunction ugiLoginFunction,
                               ConnectionCreator connectionCreator) {
        this.keytabMaterializer = Objects.requireNonNull(keytabMaterializer, "keytabMaterializer is required");
        this.ownsMaterializer = ownsMaterializer;
        this.ugiLoginFunction = Objects.requireNonNull(ugiLoginFunction, "ugiLoginFunction is required");
        this.connectionCreator = Objects.requireNonNull(connectionCreator, "connectionCreator is required");
    }

    public String clusterKey(String zkQuorum, int zkPort, String znodeParent) {
        String quorum = requireQuorum(zkQuorum);
        int port = zkPort <= 0 ? 2181 : zkPort;
        String znode = (znodeParent == null || znodeParent.isBlank()) ? "/hbase" : znodeParent.trim();
        return quorum + ":" + port + ":" + znode;
    }

    /**
     * Backward-compatible {@code SIMPLE} connection accessor preserved for existing callers & live tests.
     */
    public Connection getOrCreate(String zkQuorum, int zkPort, String znodeParent, int timeoutMs) throws IOException {
        HBaseClientSpec spec = HBaseClientSpec.simple(zkQuorum, zkPort, znodeParent, timeoutMs);
        PooledContext ctx = getOrCreateContext(spec, false);
        return ctx.connection;
    }

    public ConnectionLease acquireLease(HBaseClientSpec spec) throws IOException {
        Objects.requireNonNull(spec, "spec is required");
        PooledContext ctx = getOrCreateContext(spec, true);
        return new ConnectionLease(ctx);
    }

    public <T> T execute(HBaseClientSpec spec, HBaseAction<T> action) throws Exception {
        try (ConnectionLease lease = acquireLease(spec)) {
            return lease.execute(action);
        }
    }

    private PooledContext getOrCreateContext(HBaseClientSpec spec, boolean acquireLeaseRef) throws IOException {
        requireQuorum(spec.zkQuorum());
        String key = spec.poolKey();
        List<PooledContext> toCloseImmediately = new ArrayList<>();
        PooledContext result;

        synchronized (lock) {
            // Per-lookup deadlines do not change a cluster or its authentication context.
            StorageIdentity identity = new StorageIdentity(java.util.Arrays.asList(
                    spec.zkQuorum(), spec.zkPort(), spec.znodeParent(), spec.keytabBytes(),
                    spec.masterPrincipal(), spec.regionServerPrincipal(), spec.rpcProtection(), spec.krb5Conf()));
            PooledContext existing = contexts.get(key);
            if (existing != null && existing.identity.equals(identity) && !existing.retired && !existing.closed && !existing.connection.isClosed()) {
                if (acquireLeaseRef) {
                    existing.activeLeases.incrementAndGet();
                }
                return existing;
            }

            validateJvmKrb5Compatibility(spec.krb5Conf());
            // A replaced keytab may still be leased even when the cluster version did not change.
            String materializationKey = spec.keytabLogicalKey() + "-" + java.util.UUID.randomUUID();

            Configuration conf = buildHadoopConfiguration(spec);
            KeytabMaterializer.Lease keytabLease = null;
            UserGroupInformation ugi = null;
            Connection conn = null;
            try {
                if ("KERBEROS".equals(spec.authMode())) {
                    keytabLease = keytabMaterializer.acquire(
                            materializationKey,
                            spec.configVersion(),
                            spec.keytabBytes(),
                            ".keytab"
                    );
                    ugi = ugiLoginFunction.loginFromKeytab(conf, spec.principal(), keytabLease.getPath());
                }
                LOG.info("Opening pooled HBase context for poolKey={}", key);
                conn = connectionCreator.create(conf, ugi);
            } catch (IOException | RuntimeException ex) {
                if (conn != null) {
                    try { conn.close(); } catch (Exception ignored) {}
                }
                if (keytabLease != null) {
                    keytabMaterializer.retireVersion(materializationKey, spec.configVersion());
                    keytabLease.close();
                }
                throw ex;
            }

            if (existing != null && !existing.retired) {
                existing.retired = true;
                if (existing.keytabLease != null) {
                    keytabMaterializer.retireVersion(existing.keytabLogicalKey, existing.configVersion);
                }
                if (existing.activeLeases.get() == 0 && !existing.closed) {
                    existing.closed = true;
                    toCloseImmediately.add(existing);
                }
            }
            result = new PooledContext(spec, materializationKey, identity, conn, ugi, keytabLease);
            if (acquireLeaseRef) {
                result.activeLeases.set(1);
            }
            contexts.put(key, result);

            // Retire any older configVersion contexts for the same clusterCode (draining in-flight leases safely)
            for (PooledContext candidate : new ArrayList<>(contexts.values())) {
                if (candidate != result
                        && candidate.clusterCode.equals(spec.clusterCode())
                        && candidate.configVersion < spec.configVersion()) {
                    candidate.retired = true;
                    if ("KERBEROS".equals(candidate.authMode)) {
                        keytabMaterializer.retireVersion(candidate.keytabLogicalKey, candidate.configVersion);
                    }
                    if (candidate.activeLeases.get() <= 0 && !candidate.closed) {
                        candidate.closed = true;
                        contexts.remove(candidate.poolKey, candidate);
                        toCloseImmediately.add(candidate);
                    }
                }
            }
        }

        for (PooledContext retiredIdle : toCloseImmediately) {
            closeContextResources(retiredIdle);
        }
        return result;
    }

    public void retireClusterVersion(String clusterCode, int maxVersionToRetire) {
        if (clusterCode == null || clusterCode.isBlank()) {
            return;
        }
        List<PooledContext> toCloseImmediately = new ArrayList<>();
        synchronized (lock) {
            for (PooledContext candidate : new ArrayList<>(contexts.values())) {
                if (candidate.clusterCode.equals(clusterCode.trim())
                        && candidate.configVersion <= maxVersionToRetire) {
                    candidate.retired = true;
                    if ("KERBEROS".equals(candidate.authMode)) {
                        keytabMaterializer.retireVersion(candidate.keytabLogicalKey, candidate.configVersion);
                    }
                    if (candidate.activeLeases.get() <= 0 && !candidate.closed) {
                        candidate.closed = true;
                        contexts.remove(candidate.poolKey, candidate);
                        toCloseImmediately.add(candidate);
                    }
                }
            }
        }
        for (PooledContext ctx : toCloseImmediately) {
            closeContextResources(ctx);
        }
    }

    private void releaseLease(PooledContext ctx) {
        boolean shouldCloseNow = false;
        synchronized (lock) {
            int remaining = ctx.activeLeases.decrementAndGet();
            if (remaining < 0) {
                ctx.activeLeases.set(0);
                remaining = 0;
            }
            if (ctx.retired && remaining == 0 && !ctx.closed) {
                ctx.closed = true;
                contexts.remove(ctx.poolKey, ctx);
                shouldCloseNow = true;
            }
        }
        if (shouldCloseNow) {
            closeContextResources(ctx);
        }
    }

    public int activeConnectionCount() {
        synchronized (lock) {
            return (int) contexts.values().stream()
                    .filter(c -> !c.closed && !c.connection.isClosed())
                    .count();
        }
    }

    public int activeLeaseCount(String poolKey) {
        synchronized (lock) {
            PooledContext ctx = contexts.get(poolKey);
            return ctx == null ? 0 : ctx.activeLeases.get();
        }
    }

    public boolean isPoolKeyTracked(String poolKey) {
        synchronized (lock) {
            PooledContext ctx = contexts.get(poolKey);
            return ctx != null && !ctx.closed;
        }
    }

    @Override
    public void close() {
        List<PooledContext> toClose;
        synchronized (lock) {
            toClose = new ArrayList<>(contexts.values());
            for (PooledContext ctx : toClose) {
                ctx.retired = true;
                ctx.closed = true;
            }
            contexts.clear();
        }
        for (PooledContext ctx : toClose) {
            closeContextResources(ctx);
        }
        if (ownsMaterializer) {
            keytabMaterializer.close();
        }
    }

    public static void resetJvmKrb5TrackingForTesting() {
        synchronized (JVM_KRB5_LOCK) {
            activeJvmKrb5Config = null;
        }
    }

    private static void validateJvmKrb5Compatibility(String requestedKrb5Conf) {
        if (requestedKrb5Conf == null || requestedKrb5Conf.isBlank()) {
            return;
        }
        String normalized = requestedKrb5Conf.trim();
        synchronized (JVM_KRB5_LOCK) {
            if (activeJvmKrb5Config == null) {
                activeJvmKrb5Config = normalized;
            } else if (!activeJvmKrb5Config.equals(normalized)) {
                throw new IllegalStateException(
                        "Incompatible JVM-level krb5.conf across HBase clusters in the same JVM: active='"
                                + activeJvmKrb5Config + "' vs requested='" + normalized + "'");
            }
        }
    }

    private static Configuration buildHadoopConfiguration(HBaseClientSpec spec) {
        Configuration conf = HBaseConfiguration.create();
        conf.set("hbase.zookeeper.quorum", spec.zkQuorum());
        conf.setInt("hbase.zookeeper.property.clientPort", spec.zkPort());
        conf.set("zookeeper.znode.parent", spec.znodeParent());
        conf.setInt("hbase.rpc.timeout", spec.timeoutMs());
        conf.setInt("hbase.client.operation.timeout", spec.timeoutMs() * 2);
        conf.setInt("hbase.client.scanner.timeout.period", spec.timeoutMs() * 2);
        conf.setInt("hbase.client.retries.number", 2);
        conf.setInt("zookeeper.recovery.retry", 1);

        if ("KERBEROS".equals(spec.authMode())) {
            conf.set("hadoop.security.authentication", "kerberos");
            conf.set("hbase.security.authentication", "kerberos");
            if (spec.masterPrincipal() != null && !spec.masterPrincipal().isBlank()) {
                conf.set("hbase.master.kerberos.principal", spec.masterPrincipal().trim());
            }
            if (spec.regionServerPrincipal() != null && !spec.regionServerPrincipal().isBlank()) {
                conf.set("hbase.regionserver.kerberos.principal", spec.regionServerPrincipal().trim());
            }
            if (spec.rpcProtection() != null && !spec.rpcProtection().isBlank()) {
                conf.set("hbase.rpc.protection", spec.rpcProtection().trim());
            }
        } else {
            conf.set("hadoop.security.authentication", "simple");
            conf.set("hbase.security.authentication", "simple");
        }
        return conf;
    }

    private static UserGroupInformation defaultUgiLogin(Configuration conf,
                                                        String principal,
                                                        Path keytabPath) throws IOException {
        synchronized (UserGroupInformation.class) {
            UserGroupInformation.setConfiguration(conf);
            return UserGroupInformation.loginUserFromKeytabAndReturnUGI(
                    principal,
                    keytabPath.toAbsolutePath().toString()
            );
        }
    }

    private static Connection defaultCreateConnection(Configuration conf,
                                                      UserGroupInformation ugi) throws IOException {
        if (ugi == null) {
            return ConnectionFactory.createConnection(conf);
        }
        try {
            return ugi.doAs((PrivilegedExceptionAction<Connection>) () -> ConnectionFactory.createConnection(conf));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted opening Kerberos HBase Connection", ie);
        }
    }

    private static void closeContextResources(PooledContext ctx) {
        try {
            if (ctx.connection != null && !ctx.connection.isClosed()) {
                ctx.connection.close();
            }
        } catch (Exception ex) {
            LOG.warn("Error closing HBase connection for cluster={}", ctx.clusterCode);
        } finally {
            if (ctx.keytabLease != null) {
                ctx.keytabLease.close();
            }
        }
    }

    private static Object firstNonNull(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                return val;
            }
        }
        return null;
    }

    private static String firstNonBlankEither(Map<String, Object> primary,
                                              Map<String, Object> secondary,
                                              String... keys) {
        String first = firstNonBlank(primary, keys);
        return first != null ? first : firstNonBlank(secondary, keys);
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String str = String.valueOf(val).trim();
                if (!str.isEmpty()) {
                    return str;
                }
            }
        }
        return null;
    }

    private static int intVal(Object o, int def) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        if (o != null) {
            try {
                return Integer.parseInt(String.valueOf(o).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }
}
