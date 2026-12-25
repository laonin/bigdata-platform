package com.bdp.cluster.service;

import com.bdp.common.domain.HBaseTableName;
import com.bdp.cluster.entity.BdpStorageCoordinateLockEntity;
import com.bdp.cluster.repository.BdpStorageCoordinateLockRepository;
import com.bdp.common.exception.BdpException;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Atomic physical storage coordinate lock manager enforcing zero cross-environment collisions
 * across shared Kafka, HBase, Doris, and plugin clusters.
 */
@Service
public class StorageCoordinateLockService {

    public static final String ERR_PHYSICAL_ID_REQUIRED = "PHYSICAL_CLUSTER_ID_REQUIRED";
    public static final String ERR_CROSS_ENV_COLLISION = "CROSS_ENV_STORAGE_COLLISION";

    private final BdpStorageCoordinateLockRepository lockRepository;

    @Autowired
    private JdbcTemplate jdbc;

    public StorageCoordinateLockService(BdpStorageCoordinateLockRepository lockRepository) {
        this.lockRepository = lockRepository;
    }

    /**
     * Builds the canonical coordinate key {@code <CATEGORY>::<physicalClusterId>::<namespaceOrDb>::<tableOrTopic>}.
     * <p>
     * Strictly rejects null/blank {@code physicalClusterId} with HTTP 409 {@code PHYSICAL_CLUSTER_ID_REQUIRED}
     * so unverified endpoint strings can never enter {@code bdp_storage_coordinate_lock}.
     */
    public String buildCoordinateKey(String storageCategory,
                                     String physicalClusterId,
                                     String namespaceOrDb,
                                     String tableOrTopic) {
        if (physicalClusterId == null || physicalClusterId.isBlank()) {
            throw new BdpException(
                    ERR_PHYSICAL_ID_REQUIRED,
                    "Verified physicalClusterId is required before building or acquiring a physical storage coordinate lock",
                    409
            );
        }
        if (storageCategory == null || storageCategory.isBlank()) {
            throw new BdpException("INVALID_STORAGE_COORDINATE", "storageCategory must not be blank", 400);
        }
        if (tableOrTopic == null || tableOrTopic.isBlank()) {
            throw new BdpException("INVALID_STORAGE_COORDINATE", "tableOrTopic must not be blank", 400);
        }

        String cat = normalizeStorageCategory(storageCategory);
        String pid = physicalClusterId.trim();
        String ns = namespaceOrDb == null ? "" : namespaceOrDb.trim();
        String target = tableOrTopic.trim();

        if ("KAFKA".equals(cat)) {
            ns = "-";
        } else if ("HBASE".equals(cat)) {
            HBaseTableName table = HBaseTableName.parse(ns, target);
            ns = table.namespace();
            target = table.qualifier();
        } else if ("DORIS".equals(cat)) {
            int dotIdx = target.indexOf('.');
            if (dotIdx > 0 && ns.isEmpty()) {
                ns = target.substring(0, dotIdx).trim();
                target = target.substring(dotIdx + 1).trim();
            }
            if (ns.isEmpty()) {
                throw new BdpException(
                        "INVALID_STORAGE_COORDINATE",
                        "Doris coordinate requires non-blank database name",
                        400
                );
            }
        } else {
            if (ns.isEmpty()) {
                ns = "default";
            }
        }

        if (target.isEmpty()) {
            throw new BdpException("INVALID_STORAGE_COORDINATE", "Resolved tableOrTopic must not be blank", 400);
        }

        return cat + "::" + pid + "::" + ns + "::" + target;
    }

    /**
     * Resolves canonical coordinate key(s) for a {@code bdp_datasource} row given its verified {@code physicalClusterId}.
     */
    public List<String> buildCoordinateKeysForDatasource(String clusterType,
                                                         String physicalClusterId,
                                                         String datasourceType,
                                                         Map<String, Object> dsConnectionConfig,
                                                         String explicitTableName) {
        if (physicalClusterId == null || physicalClusterId.isBlank()) {
            throw new BdpException(
                    ERR_PHYSICAL_ID_REQUIRED,
                    "Verified physicalClusterId is required before building datasource storage coordinate locks",
                    409
            );
        }
        Map<String, Object> conn = dsConnectionConfig == null ? Map.of() : dsConnectionConfig;
        String category = resolveCategory(clusterType, datasourceType);
        Set<String> keys = new LinkedHashSet<>();

        switch (category) {
            case "KAFKA" -> {
                List<String> topics = extractKafkaTopics(conn, explicitTableName);
                for (String topic : topics) {
                    keys.add(buildCoordinateKey("KAFKA", physicalClusterId, "-", topic));
                }
            }
            case "HBASE" -> {
                String ns = firstNonBlank(conn, "namespace");
                String tbl = firstNonBlankText(explicitTableName,
                        firstNonBlank(conn, "tableName", "table"));
                if (tbl != null) {
                    keys.add(buildCoordinateKey("HBASE", physicalClusterId, ns, tbl));
                }
            }
            case "DORIS" -> {
                String db = firstNonBlank(conn, "database");
                String tbl = firstNonBlankText(explicitTableName,
                        firstNonBlank(conn, "tableName", "table"));
                if (db != null) {
                    keys.add(buildCoordinateKey("DORIS", physicalClusterId, db, tbl != null ? tbl : "*"));
                }
            }
            default -> {
                String ns = firstNonBlank(conn, "database", "namespace");
                String tbl = firstNonBlankText(explicitTableName,
                        firstNonBlank(conn, "tableName", "table", "topic"));
                if (tbl != null) {
                    keys.add(buildCoordinateKey(category, physicalClusterId, ns, tbl));
                }
            }
        }
        return List.copyOf(keys);
    }

    /**
     * Atomically locks or verifies ownership of {@code coordinateKey} for {@code environmentId}.
     * Throws HTTP 409 {@code CROSS_ENV_STORAGE_COLLISION} if owned by another environment.
     */
    @Transactional
    public BdpStorageCoordinateLockEntity acquireOrVerifyLock(String coordinateKey,
                                                              Long environmentId,
                                                              Long clusterId,
                                                              Long datasourceId) {
        if (coordinateKey == null || coordinateKey.isBlank()) {
            throw new BdpException("INVALID_STORAGE_COORDINATE", "coordinateKey must not be blank", 400);
        }
        Objects.requireNonNull(environmentId, "environmentId must not be null");
        Objects.requireNonNull(clusterId, "clusterId must not be null");
        Objects.requireNonNull(datasourceId, "datasourceId must not be null");

        String key = coordinateKey.trim();
        // The PK arbitrates simultaneous first claims, including claims from different clusters.
        jdbc.update("""
                INSERT INTO bdp_storage_coordinate_lock (coordinate_key, environment_id, cluster_id, datasource_id)
                VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE coordinate_key = coordinate_key
                """, key, environmentId, clusterId, datasourceId);
        BdpStorageCoordinateLockEntity owner = lockRepository.findByCoordinateKeyForUpdate(key).orElseThrow();
        if (!environmentId.equals(owner.getEnvironmentId())) {
            throw new BdpException(ERR_CROSS_ENV_COLLISION, "Storage coordinate belongs to another environment", 409);
        }
        jdbc.update("""
                INSERT INTO bdp_storage_coordinate_ref (coordinate_key, cluster_id, datasource_id)
                VALUES (?, ?, ?) ON DUPLICATE KEY UPDATE datasource_id = datasource_id
                """, key, clusterId, datasourceId);
        return owner;
    }

    /**
     * Checks under {@code PESSIMISTIC_WRITE} whether {@code coordinateKey} is locked by a different environment
     * without throwing an exception (used by drift-fencing transactions that must commit {@code FENCED_COLLISION}).
     */
    @Transactional
    public Optional<BdpStorageCoordinateLockEntity> findConflictingEnvironmentLock(String coordinateKey,
                                                                                   Long expectedEnvironmentId) {
        Optional<BdpStorageCoordinateLockEntity> existingOpt =
                lockRepository.findByCoordinateKeyForUpdate(coordinateKey.trim());
        if (existingOpt.isPresent() && !Objects.equals(existingOpt.get().getEnvironmentId(), expectedEnvironmentId)) {
            return existingOpt;
        }
        return Optional.empty();
    }

    @Transactional
    public void releaseLocksForDatasource(Long datasourceId) {
        if (datasourceId == null) {
            return;
        }
        releaseReferences("datasource_id", datasourceId);
    }

    @Transactional
    public void releaseLocksForDatasources(Collection<Long> datasourceIds) {
        if (datasourceIds == null || datasourceIds.isEmpty()) {
            return;
        }
        datasourceIds.stream().distinct().sorted().forEach(this::releaseLocksForDatasource);
    }

    @Transactional
    public void releaseLocksForCluster(Long clusterId) {
        if (clusterId == null) {
            return;
        }
        releaseReferences("cluster_id", clusterId);
    }

    private record Reference(long clusterId, long datasourceId) {}

    private void releaseReferences(String column, Long id) {
        // Use a current read after waiting for a concurrent rekey. One cluster may hold several refs per key.
        List<String> keys = jdbc.queryForList(
                "SELECT coordinate_key FROM bdp_storage_coordinate_ref WHERE " + column + " = ? ORDER BY coordinate_key FOR UPDATE",
                String.class, id);
        for (String key : new LinkedHashSet<>(keys)) {
            BdpStorageCoordinateLockEntity owner = lockRepository.findByCoordinateKeyForUpdate(key).orElseThrow();
            jdbc.update("DELETE FROM bdp_storage_coordinate_ref WHERE coordinate_key = ? AND " + column + " = ?", key, id);
            List<Reference> remaining = jdbc.query("""
                    SELECT cluster_id, datasource_id FROM bdp_storage_coordinate_ref
                    WHERE coordinate_key = ? ORDER BY cluster_id, datasource_id LIMIT 1 FOR UPDATE
                    """, (rs, index) -> new Reference(rs.getLong(1), rs.getLong(2)), key);
            if (remaining.isEmpty()) {
                lockRepository.delete(owner);
            } else {
                // Keep legacy readers' representative valid without dropping any sibling claims.
                owner.setClusterId(remaining.get(0).clusterId());
                owner.setDatasourceId(remaining.get(0).datasourceId());
            }
            lockRepository.flush();
        }
    }

    private static String normalizeStorageCategory(String rawCategory) {
        String upper = rawCategory.trim().toUpperCase(Locale.ROOT);
        if (upper.startsWith("HBASE")) {
            return "HBASE";
        }
        if (upper.startsWith("DORIS")) {
            return "DORIS";
        }
        if (upper.startsWith("KAFKA")) {
            return "KAFKA";
        }
        return upper;
    }

    private static String resolveCategory(String clusterType, String datasourceType) {
        if (datasourceType != null && !datasourceType.isBlank()) {
            return normalizeStorageCategory(datasourceType);
        }
        if (clusterType != null && !clusterType.isBlank()) {
            return normalizeStorageCategory(clusterType);
        }
        return "CUSTOM";
    }

    private static List<String> extractKafkaTopics(Map<String, Object> conn, String explicitTableName) {
        List<String> topics = new ArrayList<>();
        if (explicitTableName != null && !explicitTableName.isBlank()) {
            for (String token : explicitTableName.split(",")) {
                if (!token.isBlank()) {
                    topics.add(token.trim());
                }
            }
        }
        if (topics.isEmpty()) {
            Object rawTopics = conn.get("topics");
            if (rawTopics instanceof Collection<?> col) {
                for (Object item : col) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        topics.add(String.valueOf(item).trim());
                    }
                }
            } else {
                String single = firstNonBlank(conn, "topic", "topics");
                if (single != null) {
                    for (String token : single.split(",")) {
                        if (!token.isBlank()) {
                            topics.add(token.trim());
                        }
                    }
                }
            }
        }
        return topics;
    }

    private static String firstNonBlankText(String primary, String secondary) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        if (secondary != null && !secondary.isBlank()) {
            return secondary.trim();
        }
        return null;
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String s = String.valueOf(val).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return null;
    }
}
