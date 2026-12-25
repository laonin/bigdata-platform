package com.bdp.explorer.cluster;

import com.bdp.cluster.connectivity.HBaseConfigurationFactory;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KafkaClientPropertiesFactory;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedHBaseExplorerTarget;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedKafkaExplorerTarget;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Versioned, security-hardened client cache for Data Explorer Kafka and HBase operations.
 * <p>
 * Guarantees:
 * <ul>
 *   <li>Kafka {@link AdminClient} and {@link KafkaProducer} instances are keyed by
 *       {@code clusterCode + ":" + configVersion} and configured via {@link KafkaClientPropertiesFactory}
 *       (supporting {@code PLAINTEXT}, {@code SSL}, {@code SASL_PLAINTEXT}, {@code SASL_SSL} with inline
 *       JAAS and inline PEM certificates).</li>
 *   <li>Reference-counted graceful draining on {@code configVersion} rotation or eviction: in-flight
 *       requests retain their lease on the previous client and keytab material until completion, after
 *       which the retired client and temporary keytabs are closed automatically.</li>
 *   <li>HBase operations delegate directly through {@link HBaseConfigurationFactory#executeWithLease}
 *       for isolated per-cluster Kerberos UGI and reference-counted connection draining.</li>
 *   <li>Zero secret values or Kafka message payloads are ever logged.</li>
 * </ul>
 */
@Component
public class ExplorerClientCache {

    private static final Logger log = LoggerFactory.getLogger(ExplorerClientCache.class);

    @FunctionalInterface
    public interface AdminClientFactory {
        AdminClient create(Properties properties);
    }

    @FunctionalInterface
    public interface ProducerFactory {
        KafkaProducer<byte[], byte[]> create(Properties properties);
    }

    public record BuiltConsumerConfig(
            Properties properties,
            KafkaClientPropertiesFactory.BuiltKafkaConfig securityConfig
    ) implements AutoCloseable {
        @Override
        public void close() {
            if (securityConfig != null) {
                securityConfig.close();
            }
        }
    }

    private final KeytabMaterializer keytabMaterializer;
    private final HBaseConfigurationFactory hbaseConfigurationFactory;
    private final AdminClientFactory adminClientFactory;
    private final ProducerFactory producerFactory;

    private final Object kafkaLock = new Object();
    private final Map<String, ManagedKafkaClient<AdminClient>> activeAdmins = new HashMap<>();
    private final List<ManagedKafkaClient<AdminClient>> drainingAdmins = new ArrayList<>();
    private final Map<String, ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> activeProducers = new HashMap<>();
    private final List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> drainingProducers = new ArrayList<>();

    @Autowired
    public ExplorerClientCache(KeytabMaterializer keytabMaterializer,
                               HBaseConfigurationFactory hbaseConfigurationFactory) {
        this(keytabMaterializer, hbaseConfigurationFactory, AdminClient::create, KafkaProducer::new);
    }

    public ExplorerClientCache(KeytabMaterializer keytabMaterializer,
                               HBaseConfigurationFactory hbaseConfigurationFactory,
                               AdminClientFactory adminClientFactory,
                               ProducerFactory producerFactory) {
        this.keytabMaterializer = Objects.requireNonNull(keytabMaterializer, "keytabMaterializer must not be null");
        this.hbaseConfigurationFactory = Objects.requireNonNull(hbaseConfigurationFactory, "hbaseConfigurationFactory must not be null");
        this.adminClientFactory = Objects.requireNonNull(adminClientFactory, "adminClientFactory must not be null");
        this.producerFactory = Objects.requireNonNull(producerFactory, "producerFactory must not be null");
    }

    public static String buildKafkaCacheKey(String clusterCode, int configVersion) {
        if (clusterCode == null || clusterCode.isBlank()) {
            throw new IllegalArgumentException("clusterCode must not be blank");
        }
        return clusterCode.trim() + ":" + Math.max(1, configVersion);
    }

    public ClientLease<AdminClient> acquireKafkaAdminLease(ResolvedKafkaExplorerTarget target) {
        Objects.requireNonNull(target, "ResolvedKafkaExplorerTarget must not be null");
        String clusterCode = target.info().id().trim();
        int configVersion = Math.max(1, target.info().configVersion());
        String cacheKey = buildKafkaCacheKey(clusterCode, configVersion);

        List<ManagedKafkaClient<AdminClient>> toCloseOutsideLock = new ArrayList<>();
        ClientLease<AdminClient> lease;

        synchronized (kafkaLock) {
            retireStaleEntriesLocked(clusterCode, cacheKey, activeAdmins, drainingAdmins, toCloseOutsideLock);
            ManagedKafkaClient<AdminClient> existing = activeAdmins.get(cacheKey);
            if (existing != null && !existing.draining && !existing.closed) {
                existing.refCount++;
                existing.inFlightCount++;
                lease = new ClientLease<>(existing, this::releaseAdminLease);
            } else {
                if (existing != null) {
                    markDrainingLocked(cacheKey, existing, activeAdmins, drainingAdmins, toCloseOutsideLock);
                }
                ManagedKafkaClient<AdminClient> created = createManagedAdmin(target, cacheKey, clusterCode, configVersion);
                created.refCount = 2; // 1 active cache + 1 caller lease
                created.inFlightCount = 1;
                activeAdmins.put(cacheKey, created);
                lease = new ClientLease<>(created, this::releaseAdminLease);
            }
        }

        closeAdminsQuietly(toCloseOutsideLock);
        return lease;
    }

    public ClientLease<KafkaProducer<byte[], byte[]>> acquireKafkaProducerLease(ResolvedKafkaExplorerTarget target) {
        Objects.requireNonNull(target, "ResolvedKafkaExplorerTarget must not be null");
        String clusterCode = target.info().id().trim();
        int configVersion = Math.max(1, target.info().configVersion());
        String cacheKey = buildKafkaCacheKey(clusterCode, configVersion);

        List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> toCloseOutsideLock = new ArrayList<>();
        ClientLease<KafkaProducer<byte[], byte[]>> lease;

        synchronized (kafkaLock) {
            retireStaleEntriesLocked(clusterCode, cacheKey, activeProducers, drainingProducers, toCloseOutsideLock);
            ManagedKafkaClient<KafkaProducer<byte[], byte[]>> existing = activeProducers.get(cacheKey);
            if (existing != null && !existing.draining && !existing.closed) {
                existing.refCount++;
                existing.inFlightCount++;
                lease = new ClientLease<>(existing, this::releaseProducerLease);
            } else {
                if (existing != null) {
                    markDrainingLocked(cacheKey, existing, activeProducers, drainingProducers, toCloseOutsideLock);
                }
                ManagedKafkaClient<KafkaProducer<byte[], byte[]>> created =
                        createManagedProducer(target, cacheKey, clusterCode, configVersion);
                created.refCount = 2;
                created.inFlightCount = 1;
                activeProducers.put(cacheKey, created);
                lease = new ClientLease<>(created, this::releaseProducerLease);
            }
        }

        closeProducersQuietly(toCloseOutsideLock);
        return lease;
    }

    public BuiltConsumerConfig openKafkaConsumerConfig(ResolvedKafkaExplorerTarget target) {
        Objects.requireNonNull(target, "ResolvedKafkaExplorerTarget must not be null");
        String clusterCode = target.info().id().trim();
        int configVersion = Math.max(1, target.info().configVersion());
        try {
            KafkaClientPropertiesFactory.BuiltKafkaConfig built = KafkaClientPropertiesFactory.buildConfig(
                    target.connectionConfig(),
                    target.secretConfig(),
                    keytabMaterializer,
                    "explorer-kafka-consumer-" + clusterCode,
                    configVersion
            );
            Properties props = new Properties();
            props.putAll(built.getProperties());
            if (!props.containsKey(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG)
                    && target.info().bootstrapServers() != null
                    && !target.info().bootstrapServers().isBlank()) {
                props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, target.info().bootstrapServers());
            }
            props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
            props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
            props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
            props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            props.put(ConsumerConfig.REQUEST_TIMEOUT_MS_CONFIG, 4000);
            props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 5000);
            props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 500);
            props.put(ConsumerConfig.CLIENT_ID_CONFIG, "bdp-explorer-browser-" + clusterCode + "-v" + configVersion);
            return new BuiltConsumerConfig(props, built);
        } catch (IllegalArgumentException ex) {
            throw new BdpException("KAFKA_CONFIG_INVALID",
                    sanitizeSecrets(ex.getMessage(), target.secretConfig()), 400);
        }
    }

    public <T> T executeHBase(ResolvedHBaseExplorerTarget target,
                              HBaseConfigurationFactory.HBaseAction<T> action) {
        Objects.requireNonNull(target, "ResolvedHBaseExplorerTarget must not be null");
        Objects.requireNonNull(action, "HBaseAction must not be null");

        Map<String, Object> conn = new HashMap<>(target.connectionConfig());
        if (!conn.containsKey("zkQuorum") && target.info().zkQuorum() != null && !target.info().zkQuorum().isBlank()) {
            conn.put("zkQuorum", target.info().zkQuorum());
        }
        if (!conn.containsKey("zkPort") && target.info().zkPort() > 0) {
            conn.put("zkPort", target.info().zkPort());
        }

        HBaseConfigurationFactory.ClusterConnectionSpec spec =
                new HBaseConfigurationFactory.ClusterConnectionSpec(
                        target.info().id().trim(),
                        Math.max(1, target.info().configVersion()),
                        conn,
                        target.secretConfig()
                );
        return hbaseConfigurationFactory.executeWithLease(spec, action);
    }

    public void retireKafkaVersion(String clusterCode, int configVersion) {
        if (clusterCode == null || clusterCode.isBlank()) {
            return;
        }
        String cacheKey = buildKafkaCacheKey(clusterCode, configVersion);
        List<ManagedKafkaClient<AdminClient>> adminsToClose = new ArrayList<>();
        List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> producersToClose = new ArrayList<>();

        synchronized (kafkaLock) {
            ManagedKafkaClient<AdminClient> admin = activeAdmins.get(cacheKey);
            if (admin != null) {
                markDrainingLocked(cacheKey, admin, activeAdmins, drainingAdmins, adminsToClose);
            }
            ManagedKafkaClient<KafkaProducer<byte[], byte[]>> prod = activeProducers.get(cacheKey);
            if (prod != null) {
                markDrainingLocked(cacheKey, prod, activeProducers, drainingProducers, producersToClose);
            }
        }

        closeAdminsQuietly(adminsToClose);
        closeProducersQuietly(producersToClose);
    }

    public void evictKafkaAdmin(String clusterId) {
        if (clusterId == null || clusterId.isBlank()) {
            return;
        }
        String trimmed = clusterId.trim();
        List<ManagedKafkaClient<AdminClient>> toClose = new ArrayList<>();
        synchronized (kafkaLock) {
            for (String key : new ArrayList<>(activeAdmins.keySet())) {
                ManagedKafkaClient<AdminClient> entry = activeAdmins.get(key);
                if (entry != null && entry.clusterCode.equals(trimmed)) {
                    markDrainingLocked(key, entry, activeAdmins, drainingAdmins, toClose);
                }
            }
        }
        closeAdminsQuietly(toClose);
    }

    public void evictKafkaProducer(String clusterId) {
        if (clusterId == null || clusterId.isBlank()) {
            return;
        }
        String trimmed = clusterId.trim();
        List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> toClose = new ArrayList<>();
        synchronized (kafkaLock) {
            for (String key : new ArrayList<>(activeProducers.keySet())) {
                ManagedKafkaClient<KafkaProducer<byte[], byte[]>> entry = activeProducers.get(key);
                if (entry != null && entry.clusterCode.equals(trimmed)) {
                    markDrainingLocked(key, entry, activeProducers, drainingProducers, toClose);
                }
            }
        }
        closeProducersQuietly(toClose);
    }

    public void evictHBase(String clusterId) {
        if (clusterId == null || clusterId.isBlank()) {
            return;
        }
        hbaseConfigurationFactory.evictCluster(clusterId.trim());
    }

    public int getAdminInFlightCount(String clusterCode, int configVersion) {
        synchronized (kafkaLock) {
            ManagedKafkaClient<AdminClient> c = findKafkaEntryLocked(clusterCode, configVersion, activeAdmins, drainingAdmins);
            return c == null ? 0 : c.inFlightCount;
        }
    }

    public boolean isAdminVersionAlive(String clusterCode, int configVersion) {
        synchronized (kafkaLock) {
            ManagedKafkaClient<AdminClient> c = findKafkaEntryLocked(clusterCode, configVersion, activeAdmins, drainingAdmins);
            return c != null && !c.closed;
        }
    }

    public int getProducerInFlightCount(String clusterCode, int configVersion) {
        synchronized (kafkaLock) {
            ManagedKafkaClient<KafkaProducer<byte[], byte[]>> c =
                    findKafkaEntryLocked(clusterCode, configVersion, activeProducers, drainingProducers);
            return c == null ? 0 : c.inFlightCount;
        }
    }

    public boolean isProducerVersionAlive(String clusterCode, int configVersion) {
        synchronized (kafkaLock) {
            ManagedKafkaClient<KafkaProducer<byte[], byte[]>> c =
                    findKafkaEntryLocked(clusterCode, configVersion, activeProducers, drainingProducers);
            return c != null && !c.closed;
        }
    }

    @PreDestroy
    public void closeAll() {
        List<ManagedKafkaClient<AdminClient>> adminsToClose = new ArrayList<>();
        List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> producersToClose = new ArrayList<>();
        synchronized (kafkaLock) {
            for (String key : new ArrayList<>(activeAdmins.keySet())) {
                ManagedKafkaClient<AdminClient> entry = activeAdmins.get(key);
                if (entry != null) {
                    markDrainingLocked(key, entry, activeAdmins, drainingAdmins, adminsToClose);
                }
            }
            for (String key : new ArrayList<>(activeProducers.keySet())) {
                ManagedKafkaClient<KafkaProducer<byte[], byte[]>> entry = activeProducers.get(key);
                if (entry != null) {
                    markDrainingLocked(key, entry, activeProducers, drainingProducers, producersToClose);
                }
            }
        }
        closeAdminsQuietly(adminsToClose);
        closeProducersQuietly(producersToClose);
    }

    public static String sanitizeSecrets(String raw, Map<String, Object> secretConfig) {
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

    private ManagedKafkaClient<AdminClient> createManagedAdmin(ResolvedKafkaExplorerTarget target,
                                                               String cacheKey,
                                                               String clusterCode,
                                                               int configVersion) {
        KafkaClientPropertiesFactory.BuiltKafkaConfig built = null;
        try {
            built = KafkaClientPropertiesFactory.buildConfig(
                    target.connectionConfig(),
                    target.secretConfig(),
                    keytabMaterializer,
                    "explorer-kafka-admin-" + clusterCode,
                    configVersion
            );
            Properties props = new Properties();
            props.putAll(built.getProperties());
            if (!props.containsKey(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG)
                    && target.info().bootstrapServers() != null
                    && !target.info().bootstrapServers().isBlank()) {
                props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, target.info().bootstrapServers());
            }
            props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
            props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 8000);
            props.put(AdminClientConfig.RETRIES_CONFIG, 1);
            props.put(AdminClientConfig.CLIENT_ID_CONFIG, "bdp-explorer-admin-" + clusterCode + "-v" + configVersion);

            AdminClient client = adminClientFactory.create(props);
            return new ManagedKafkaClient<>(cacheKey, clusterCode, configVersion, client, built);
        } catch (Exception ex) {
            if (built != null) {
                built.close();
            }
            if (ex instanceof IllegalArgumentException) {
                throw new BdpException("KAFKA_CONFIG_INVALID",
                        sanitizeSecrets(ex.getMessage(), target.secretConfig()), 400);
            }
            throw new BdpException("KAFKA_CLIENT_INIT_FAILED",
                    "Failed creating Kafka AdminClient for '" + clusterCode + "': "
                            + sanitizeSecrets(ex.getMessage(), target.secretConfig()), 502);
        }
    }

    private ManagedKafkaClient<KafkaProducer<byte[], byte[]>> createManagedProducer(ResolvedKafkaExplorerTarget target,
                                                                                    String cacheKey,
                                                                                    String clusterCode,
                                                                                    int configVersion) {
        KafkaClientPropertiesFactory.BuiltKafkaConfig built = null;
        try {
            built = KafkaClientPropertiesFactory.buildConfig(
                    target.connectionConfig(),
                    target.secretConfig(),
                    keytabMaterializer,
                    "explorer-kafka-producer-" + clusterCode,
                    configVersion
            );
            Properties props = new Properties();
            props.putAll(built.getProperties());
            if (!props.containsKey(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG)
                    && target.info().bootstrapServers() != null
                    && !target.info().bootstrapServers().isBlank()) {
                props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, target.info().bootstrapServers());
            }
            props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
            props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
            props.put(ProducerConfig.ACKS_CONFIG, "all");
            props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 5000);
            props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
            props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
            props.put(ProducerConfig.RETRIES_CONFIG, 1);
            props.put(ProducerConfig.CLIENT_ID_CONFIG, "bdp-explorer-producer-" + clusterCode + "-v" + configVersion);

            KafkaProducer<byte[], byte[]> producer = producerFactory.create(props);
            return new ManagedKafkaClient<>(cacheKey, clusterCode, configVersion, producer, built);
        } catch (Exception ex) {
            if (built != null) {
                built.close();
            }
            if (ex instanceof IllegalArgumentException) {
                throw new BdpException("KAFKA_CONFIG_INVALID",
                        sanitizeSecrets(ex.getMessage(), target.secretConfig()), 400);
            }
            throw new BdpException("KAFKA_CLIENT_INIT_FAILED",
                    "Failed creating KafkaProducer for '" + clusterCode + "': "
                            + sanitizeSecrets(ex.getMessage(), target.secretConfig()), 502);
        }
    }

    private void releaseAdminLease(ManagedKafkaClient<AdminClient> entry) {
        boolean closeNow = false;
        synchronized (kafkaLock) {
            if (entry.inFlightCount > 0) {
                entry.inFlightCount--;
            }
            if (entry.refCount > 0) {
                entry.refCount--;
            }
            if (entry.refCount == 0 && !entry.closed) {
                entry.closed = true;
                drainingAdmins.remove(entry);
                closeNow = true;
            }
        }
        if (closeNow) {
            closeSingleAdminQuietly(entry);
        }
    }

    private void releaseProducerLease(ManagedKafkaClient<KafkaProducer<byte[], byte[]>> entry) {
        boolean closeNow = false;
        synchronized (kafkaLock) {
            if (entry.inFlightCount > 0) {
                entry.inFlightCount--;
            }
            if (entry.refCount > 0) {
                entry.refCount--;
            }
            if (entry.refCount == 0 && !entry.closed) {
                entry.closed = true;
                drainingProducers.remove(entry);
                closeNow = true;
            }
        }
        if (closeNow) {
            closeSingleProducerQuietly(entry);
        }
    }

    private static <C> void retireStaleEntriesLocked(String clusterCode,
                                                     String targetCacheKey,
                                                     Map<String, ManagedKafkaClient<C>> activeMap,
                                                     List<ManagedKafkaClient<C>> drainingList,
                                                     List<ManagedKafkaClient<C>> toCloseNow) {
        for (String key : new ArrayList<>(activeMap.keySet())) {
            if (key.equals(targetCacheKey)) {
                continue;
            }
            ManagedKafkaClient<C> entry = activeMap.get(key);
            if (entry != null && entry.clusterCode.equals(clusterCode)) {
                markDrainingLocked(key, entry, activeMap, drainingList, toCloseNow);
            }
        }
    }

    private static <C> void markDrainingLocked(String cacheKey,
                                               ManagedKafkaClient<C> entry,
                                               Map<String, ManagedKafkaClient<C>> activeMap,
                                               List<ManagedKafkaClient<C>> drainingList,
                                               List<ManagedKafkaClient<C>> toCloseNow) {
        activeMap.remove(cacheKey, entry);
        if (!entry.draining) {
            entry.draining = true;
            if (entry.refCount > 0) {
                entry.refCount--; // Drop active-cache residency reference
            }
            if (entry.refCount == 0 && !entry.closed) {
                entry.closed = true;
                toCloseNow.add(entry);
            } else if (!entry.closed) {
                drainingList.add(entry);
            }
        }
    }

    private static <C> ManagedKafkaClient<C> findKafkaEntryLocked(String clusterCode,
                                                                  int configVersion,
                                                                  Map<String, ManagedKafkaClient<C>> activeMap,
                                                                  List<ManagedKafkaClient<C>> drainingList) {
        for (ManagedKafkaClient<C> entry : activeMap.values()) {
            if (entry.clusterCode.equals(clusterCode) && entry.configVersion == configVersion) {
                return entry;
            }
        }
        for (ManagedKafkaClient<C> entry : drainingList) {
            if (entry.clusterCode.equals(clusterCode) && entry.configVersion == configVersion) {
                return entry;
            }
        }
        return null;
    }

    private void closeAdminsQuietly(List<ManagedKafkaClient<AdminClient>> list) {
        for (ManagedKafkaClient<AdminClient> entry : list) {
            closeSingleAdminQuietly(entry);
        }
    }

    private void closeSingleAdminQuietly(ManagedKafkaClient<AdminClient> entry) {
        try {
            if (entry.client != null) {
                entry.client.close(Duration.ofSeconds(2));
            }
        } catch (Exception ex) {
            log.warn("Error closing retired Kafka AdminClient {}: {}", entry.cacheKey, ex.getClass().getSimpleName());
        } finally {
            if (entry.builtConfig != null) {
                entry.builtConfig.close();
            }
        }
    }

    private void closeProducersQuietly(List<ManagedKafkaClient<KafkaProducer<byte[], byte[]>>> list) {
        for (ManagedKafkaClient<KafkaProducer<byte[], byte[]>> entry : list) {
            closeSingleProducerQuietly(entry);
        }
    }

    private void closeSingleProducerQuietly(ManagedKafkaClient<KafkaProducer<byte[], byte[]>> entry) {
        try {
            if (entry.client != null) {
                entry.client.close(Duration.ofSeconds(2));
            }
        } catch (Exception ex) {
            log.warn("Error closing retired KafkaProducer {}: {}", entry.cacheKey, ex.getClass().getSimpleName());
        } finally {
            if (entry.builtConfig != null) {
                entry.builtConfig.close();
            }
        }
    }

    private static final class ManagedKafkaClient<C> {
        private final String cacheKey;
        private final String clusterCode;
        private final int configVersion;
        private final C client;
        private final KafkaClientPropertiesFactory.BuiltKafkaConfig builtConfig;
        private int refCount;
        private int inFlightCount;
        private boolean draining;
        private boolean closed;

        private ManagedKafkaClient(String cacheKey,
                                   String clusterCode,
                                   int configVersion,
                                   C client,
                                   KafkaClientPropertiesFactory.BuiltKafkaConfig builtConfig) {
            this.cacheKey = cacheKey;
            this.clusterCode = clusterCode;
            this.configVersion = configVersion;
            this.client = client;
            this.builtConfig = builtConfig;
        }
    }

    public static final class ClientLease<C> implements AutoCloseable {
        @FunctionalInterface
        private interface Releaser<C> {
            void release(ManagedKafkaClient<C> entry);
        }

        private final ManagedKafkaClient<C> entry;
        private final Releaser<C> releaser;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private ClientLease(ManagedKafkaClient<C> entry, Releaser<C> releaser) {
            this.entry = entry;
            this.releaser = releaser;
        }

        public String cacheKey() {
            return entry.cacheKey;
        }

        public String clusterCode() {
            return entry.clusterCode;
        }

        public int configVersion() {
            return entry.configVersion;
        }

        public C client() {
            return entry.client;
        }

        public boolean isDraining() {
            return entry.draining;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                releaser.release(entry);
            }
        }
    }
}
