package com.bdp.flink.control;

import com.bdp.common.domain.FeatureMetadataDto;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.util.*;

/**
 * Task 3.1: Dual-table ordered incremental metadata poller for MySQL (and H2 MySQL-mode tests).
 *
 * Strict ordering invariant per poll cycle:
 *   1. FIRST polls `bdp_datasource` (prioritizing `HBASE_LOOKUP` first, then sink/source assets)
 *      and emits DATASOURCE_UPSERT / DATASOURCE_REMOVE for new or version-incremented records.
 *   2. SECOND polls `bdp_feature_meta` for ready features:
 *      - `(status = 0 AND backfill_status IN ('NONE', 'READY'))` (newly confirmed & backfilled features)
 *      - `status = 1` (already-online features for job startup / recovery idempotency)
 *      and emits FEATURE_UPSERT for new/upgraded versions, or FEATURE_REMOVE for disabled/failed/deleted features.
 */
public class MysqlMetadataPoller {
    private static final Logger LOG = LoggerFactory.getLogger(MysqlMetadataPoller.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String SQL_POLL_DATASOURCES =
            "SELECT id, datasource_code, datasource_name, datasource_type, event_format, " +
            "discriminator_field, connection_config, schema_metadata, candidate_dimensions, version, status " +
            "FROM bdp_datasource " +
            "ORDER BY CASE WHEN datasource_type = 'HBASE_LOOKUP' THEN 0 ELSE 1 END, id ASC";

    private static final String SQL_POLL_FEATURES =
            "SELECT id, feature_code, feature_name, version, datasource_id, job_id, source_table, " +
            "dimensions_json, lookup_datasource_ids, metric_type, window_type, window_size_seconds, " +
            "cutoff_ts, storage_type, target_table, groovy_script, python_script, status, backfill_status " +
            "FROM bdp_feature_meta " +
            "ORDER BY id ASC";

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final Set<Long> boundDatasourceIds;

    private final Map<Long, Integer> activeDatasourceVersions = new LinkedHashMap<>();
    private final Map<Long, String> activeFeatureFingerprints = new LinkedHashMap<>();
    private long sequenceCounter = 0L;
    private long pollBatchCounter = 0L;

    public MysqlMetadataPoller(String jdbcUrl, String username, String password) {
        this(jdbcUrl, username, password, Collections.emptySet());
    }

    public MysqlMetadataPoller(String jdbcUrl, String username, String password, Set<Long> boundDatasourceIds) {
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl is required");
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.boundDatasourceIds = boundDatasourceIds == null ? Collections.emptySet() : new LinkedHashSet<>(boundDatasourceIds);
    }

    public List<ControlBroadcastEvent> pollOnce() throws SQLException {
        long batchId = ++pollBatchCounter;
        List<ControlBroadcastEvent> emitted = new ArrayList<>();

        try (Connection conn = DriverManager.getConnection(jdbcUrl, username, password)) {
            // PHASE 1: Poll bdp_datasource FIRST (HBASE_LOOKUP first, then sinks/sources)
            pollDatasources(conn, batchId, emitted);
            // PHASE 2: Poll ready bdp_feature_meta SECOND
            pollFeatures(conn, batchId, emitted);
        }
        return emitted;
    }

    private void pollDatasources(Connection conn, long batchId, List<ControlBroadcastEvent> emitted) throws SQLException {
        Set<Long> currentActiveIds = new HashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_POLL_DATASOURCES);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long id = rs.getLong("id");
                String status = rs.getString("status");
                int version = rs.getInt("version");

                if ("ACTIVE".equalsIgnoreCase(status)) {
                    currentActiveIds.add(id);
                    Integer prevVer = activeDatasourceVersions.get(id);
                    if (prevVer == null || version > prevVer) {
                        ControlBroadcastEvent.DatasourcePayload payload = new ControlBroadcastEvent.DatasourcePayload();
                        payload.setId(id);
                        payload.setDatasourceCode(rs.getString("datasource_code"));
                        payload.setDatasourceName(rs.getString("datasource_name"));
                        payload.setDatasourceType(rs.getString("datasource_type"));
                        payload.setEventFormat(rs.getString("event_format"));
                        payload.setDiscriminatorField(rs.getString("discriminator_field"));
                        payload.setConnectionConfig(readMap(rs.getString("connection_config")));
                        payload.setSchemaMetadata(readMap(rs.getString("schema_metadata")));
                        payload.setCandidateDimensions(readStringList(rs.getString("candidate_dimensions")));
                        payload.setVersion(version);
                        payload.setStatus(status);

                        activeDatasourceVersions.put(id, version);
                        emitted.add(ControlBroadcastEvent.datasourceUpsert(++sequenceCounter, batchId, payload));
                    }
                }
            }
        }

        // Detect deactivated or deleted datasources
        Iterator<Map.Entry<Long, Integer>> it = activeDatasourceVersions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> entry = it.next();
            if (!currentActiveIds.contains(entry.getKey())) {
                it.remove();
                emitted.add(ControlBroadcastEvent.datasourceRemove(++sequenceCounter, batchId, entry.getKey()));
            }
        }
    }

    private void pollFeatures(Connection conn, long batchId, List<ControlBroadcastEvent> emitted) throws SQLException {
        Set<Long> currentReadyIds = new HashSet<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_POLL_FEATURES);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long id = rs.getLong("id");
                long datasourceId = rs.getLong("datasource_id");
                int status = rs.getInt("status");
                int version = rs.getInt("version");
                String backfillStatus = rs.getString("backfill_status");

                if (!boundDatasourceIds.isEmpty() && !boundDatasourceIds.contains(datasourceId)) {
                    continue;
                }

                boolean isReadyPending = (status == 0)
                        && ("NONE".equalsIgnoreCase(backfillStatus) || "READY".equalsIgnoreCase(backfillStatus));
                boolean isAlreadyOnline = (status == 1);

                if (isReadyPending || isAlreadyOnline) {
                    currentReadyIds.add(id);
                    String groovy = rs.getString("groovy_script");
                    // Fingerprint by version + script hash so a status 0->1 transition from our own ACK
                    // does NOT trigger redundant re-compilation of the exact same feature version!
                    String fingerprint = version + ":" + Objects.hashCode(groovy) + ":" + rs.getString("dimensions_json");
                    String prevFp = activeFeatureFingerprints.get(id);
                    if (!fingerprint.equals(prevFp)) {
                        FeatureMetadataDto dto = new FeatureMetadataDto();
                        dto.setId(id);
                        dto.setFeatureCode(rs.getString("feature_code"));
                        dto.setFeatureName(rs.getString("feature_name"));
                        dto.setVersion(version);
                        dto.setDatasourceId(datasourceId);
                        long jobIdVal = rs.getLong("job_id");
                        dto.setJobId(rs.wasNull() ? null : jobIdVal);
                        dto.setSourceTable(rs.getString("source_table"));
                        dto.setDimensions(readStringList(rs.getString("dimensions_json")));
                        dto.setLookupDatasourceIds(readLongList(rs.getString("lookup_datasource_ids")));
                        dto.setMetricType(rs.getString("metric_type"));
                        dto.setWindowType(rs.getString("window_type"));
                        long winSec = rs.getLong("window_size_seconds");
                        dto.setWindowSizeSeconds(rs.wasNull() ? null : winSec);
                        long cutoff = rs.getLong("cutoff_ts");
                        dto.setCutoffTs(rs.wasNull() ? null : cutoff);
                        dto.setStorageType(rs.getString("storage_type"));
                        dto.setTargetTable(rs.getString("target_table"));
                        dto.setGroovyScript(groovy);
                        dto.setPythonScript(rs.getString("python_script"));
                        dto.setStatus(status);
                        dto.setBackfillStatus(backfillStatus);

                        activeFeatureFingerprints.put(id, fingerprint);
                        emitted.add(ControlBroadcastEvent.featureUpsert(++sequenceCounter, batchId, dto));
                    }
                }
            }
        }

        // Detect disabled (status=3), failed (status=2), or deleted features
        Iterator<Map.Entry<Long, String>> it = activeFeatureFingerprints.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, String> entry = it.next();
            if (!currentReadyIds.contains(entry.getKey())) {
                it.remove();
                emitted.add(ControlBroadcastEvent.featureRemove(++sequenceCounter, batchId, entry.getKey()));
            }
        }
    }

    public Map<Long, Integer> getActiveDatasourceVersions() {
        return Collections.unmodifiableMap(activeDatasourceVersions);
    }

    public Map<Long, String> getActiveFeatureFingerprints() {
        return Collections.unmodifiableMap(activeFeatureFingerprints);
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            LOG.warn("Failed to parse JSON map: {}", ex.getMessage());
            return new LinkedHashMap<>();
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            LOG.warn("Failed to parse JSON string list: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }

    private List<Long> readLongList(String json) {
        if (json == null || json.isBlank()) {
            return new ArrayList<>();
        }
        try {
            return MAPPER.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            LOG.warn("Failed to parse JSON long list: {}", ex.getMessage());
            return new ArrayList<>();
        }
    }
}
