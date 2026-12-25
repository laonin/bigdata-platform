package com.bdp.flink.control;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Ordered control-plane broadcast event emitted by {@code HttpMetadataPollingSource} or {@code MysqlMetadataPollingSource}.
 * <p>
 * Within every polling cycle, {@code DATASOURCE_*} events (especially {@code HBASE_LOOKUP}) are ALWAYS emitted
 * strictly before {@code FEATURE_*} events so lookup tables are registered before dependent Groovy features compile.
 * <p>
 * Security invariant: {@link DatasourcePayload} stored in Flink {@code BroadcastState} contains ZERO secrets;
 * runtime credentials live exclusively in {@link TransientRuntimeCredentialManager}.
 */
public class ControlBroadcastEvent implements Serializable {
    private static final long serialVersionUID = 1L;

    public enum EventType {
        DATASOURCE_UPSERT,
        DATASOURCE_REMOVE,
        FEATURE_UPSERT,
        FEATURE_REMOVE,
        FEATURE_RECONCILE
    }

    public static class DatasourcePayload implements Serializable {
        private static final long serialVersionUID = 1L;

        private long id;
        private String datasourceCode;
        private String datasourceName;
        private String datasourceType;
        private String clusterCode;
        private String clusterType;
        private int configVersion = -1;
        private String tableName;
        private String eventFormat;
        private String discriminatorField;
        private Map<String, Object> connectionConfig = new LinkedHashMap<>();
        private Map<String, Object> schemaMetadata = new LinkedHashMap<>();
        private List<String> candidateDimensions = new ArrayList<>();
        private int version;
        private String status;

        public static DatasourcePayload fromResolvedStorageSpecWithoutSecrets(ResolvedStorageSpecDto spec) {
            DatasourcePayload payload = new DatasourcePayload();
            payload.setId(spec.getDatasourceId());
            payload.setDatasourceCode(spec.getDatasourceCode());
            payload.setDatasourceName(spec.getDatasourceCode());
            payload.setDatasourceType(spec.getDatasourceType());
            payload.setClusterCode(spec.getClusterCode());
            payload.setClusterType(spec.getClusterType());
            payload.setConfigVersion(spec.getConfigVersion());
            payload.setVersion(spec.getDatasourceVersion() > 0
                    ? spec.getDatasourceVersion() : spec.getConfigVersion());
            payload.setTableName(spec.getTableName());
            // v2 clients resolve the complete configuration locally. No connection data crosses the stream.
            payload.setStatus("ACTIVE");
            return payload;
        }

        public static Map<String, Object> sanitizeNonSecretConfig(Map<String, Object> raw) {
            if (raw == null || raw.isEmpty()) {
                return new LinkedHashMap<>();
            }
            Map<String, Object> safe = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : raw.entrySet()) {
                String key = entry.getKey();
                if (key == null || isSensitiveKey(key)) {
                    continue;
                }
                Object val = entry.getValue();
                if (val instanceof Map<?, ?> nested) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> nestedCast = (Map<String, Object>) nested;
                    safe.put(key, sanitizeNonSecretConfig(nestedCast));
                } else {
                    safe.put(key, val);
                }
            }
            return safe;
        }

        private static boolean isSensitiveKey(String key) {
            String lower = key.toLowerCase(Locale.ROOT);
            return lower.contains("password")
                    || lower.contains("secret")
                    || lower.contains("token")
                    || lower.contains("keytab")
                    || lower.contains("jaas")
                    || lower.contains("privatekey")
                    || lower.contains("private_key")
                    || lower.contains("credential")
                    || lower.contains("keystore")
                    || lower.contains("truststore");
        }

        public long getId() { return id; }
        public void setId(long id) { this.id = id; }
        public String getDatasourceCode() { return datasourceCode; }
        public void setDatasourceCode(String datasourceCode) { this.datasourceCode = datasourceCode; }
        public String getDatasourceName() { return datasourceName; }
        public void setDatasourceName(String datasourceName) { this.datasourceName = datasourceName; }
        public String getDatasourceType() { return datasourceType; }
        public void setDatasourceType(String datasourceType) { this.datasourceType = datasourceType; }
        public String getClusterCode() { return clusterCode; }
        public void setClusterCode(String clusterCode) { this.clusterCode = clusterCode; }
        public String getClusterType() { return clusterType; }
        public void setClusterType(String clusterType) { this.clusterType = clusterType; }
        /** Cluster configuration revision. Legacy MySQL events only carry version. */
        public int getConfigVersion() { return configVersion >= 0 ? configVersion : version; }
        public void setConfigVersion(int configVersion) { this.configVersion = configVersion; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getEventFormat() { return eventFormat; }
        public void setEventFormat(String eventFormat) { this.eventFormat = eventFormat; }
        public String getDiscriminatorField() { return discriminatorField; }
        public void setDiscriminatorField(String discriminatorField) { this.discriminatorField = discriminatorField; }
        public Map<String, Object> getConnectionConfig() { return connectionConfig; }
        public void setConnectionConfig(Map<String, Object> connectionConfig) {
            this.connectionConfig = sanitizeNonSecretConfig(connectionConfig);
        }
        public Map<String, Object> getSchemaMetadata() { return schemaMetadata; }
        public void setSchemaMetadata(Map<String, Object> schemaMetadata) {
            this.schemaMetadata = sanitizeNonSecretConfig(schemaMetadata);
        }
        public List<String> getCandidateDimensions() { return candidateDimensions; }
        public void setCandidateDimensions(List<String> candidateDimensions) {
            this.candidateDimensions = candidateDimensions == null ? new ArrayList<>() : new ArrayList<>(candidateDimensions);
        }
        /** Datasource revision. Older snapshots only supply the cluster revision. */
        public int getVersion() { return version > 0 ? version : getConfigVersion(); }
        public void setVersion(int version) { this.version = version; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
    }

    private EventType eventType;
    // Zero denotes a legacy producer without an activation cursor.
    private long activationEpoch;
    private long sequenceNo;
    private long pollBatchId;
    private long emittedAtMs;
    private DatasourcePayload datasource;
    private FeatureMetadataDto feature;
    private Long removedId;
    private Set<Long> activeFeatureIds;

    public ControlBroadcastEvent() {
    }

    public static ControlBroadcastEvent datasourceUpsert(long seq, long batchId, DatasourcePayload ds) {
        ControlBroadcastEvent e = new ControlBroadcastEvent();
        e.eventType = EventType.DATASOURCE_UPSERT;
        e.sequenceNo = seq;
        e.pollBatchId = batchId;
        e.emittedAtMs = System.currentTimeMillis();
        e.datasource = ds;
        return e;
    }

    public static ControlBroadcastEvent datasourceRemove(long seq, long batchId, long datasourceId) {
        ControlBroadcastEvent e = new ControlBroadcastEvent();
        e.eventType = EventType.DATASOURCE_REMOVE;
        e.sequenceNo = seq;
        e.pollBatchId = batchId;
        e.emittedAtMs = System.currentTimeMillis();
        e.removedId = datasourceId;
        return e;
    }

    public static ControlBroadcastEvent featureUpsert(long seq, long batchId, FeatureMetadataDto feature) {
        ControlBroadcastEvent e = new ControlBroadcastEvent();
        e.eventType = EventType.FEATURE_UPSERT;
        e.sequenceNo = seq;
        e.pollBatchId = batchId;
        e.emittedAtMs = System.currentTimeMillis();
        e.feature = feature;
        return e;
    }

    public static ControlBroadcastEvent featureRemove(long seq, long batchId, long featureId) {
        ControlBroadcastEvent e = new ControlBroadcastEvent();
        e.eventType = EventType.FEATURE_REMOVE;
        e.sequenceNo = seq;
        e.pollBatchId = batchId;
        e.emittedAtMs = System.currentTimeMillis();
        e.removedId = featureId;
        return e;
    }

    public static ControlBroadcastEvent featureReconcile(long seq, long batchId, Set<Long> ids) {
        ControlBroadcastEvent e = new ControlBroadcastEvent();
        e.eventType = EventType.FEATURE_RECONCILE;
        e.sequenceNo = seq;
        e.pollBatchId = batchId;
        e.emittedAtMs = System.currentTimeMillis();
        e.activeFeatureIds = new HashSet<>(ids);
        return e;
    }

    public Set<Long> getActiveFeatureIds() { return activeFeatureIds; }
    public void setActiveFeatureIds(Set<Long> ids) { activeFeatureIds = ids; }
    public EventType getEventType() { return eventType; }
    public void setEventType(EventType eventType) { this.eventType = eventType; }
    public long getActivationEpoch() { return activationEpoch; }
    public void setActivationEpoch(long activationEpoch) { this.activationEpoch = activationEpoch; }

    public long getSequenceNo() { return sequenceNo; }
    public void setSequenceNo(long sequenceNo) { this.sequenceNo = sequenceNo; }
    public long getPollBatchId() { return pollBatchId; }
    public void setPollBatchId(long pollBatchId) { this.pollBatchId = pollBatchId; }
    public long getEmittedAtMs() { return emittedAtMs; }
    public void setEmittedAtMs(long emittedAtMs) { this.emittedAtMs = emittedAtMs; }
    public DatasourcePayload getDatasource() { return datasource; }
    public void setDatasource(DatasourcePayload datasource) { this.datasource = datasource; }
    public FeatureMetadataDto getFeature() { return feature; }
    public void setFeature(FeatureMetadataDto feature) { this.feature = feature; }
    public Long getRemovedId() { return removedId; }
    public void setRemovedId(Long removedId) { this.removedId = removedId; }
}
