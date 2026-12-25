package com.bdp.common.domain;

import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Normalized event record emitted by EventFormatParser implementations and consumed by Flink dynamic runtime.
 */
public class UnifiedEvent implements Serializable {
    private static final long serialVersionUID = 1L;

    private long datasourceId;
    private String databaseName;
    private String tableName;
    private ChangeKind changeKind;
    private long eventTimeMs;
    private Map<String, Object> fields;
    private Map<String, Object> oldFields;
    private String sourceTopic;
    private Integer sourcePartition;
    private Long sourceOffset;
    private Long kafkaRecordTimestampMs;

    public UnifiedEvent() {
        this.changeKind = ChangeKind.INSERT;
        this.fields = new LinkedHashMap<>();
        this.oldFields = Collections.emptyMap();
    }

    public UnifiedEvent(long datasourceId,
                        String databaseName,
                        String tableName,
                        ChangeKind changeKind,
                        long eventTimeMs,
                        Map<String, Object> fields,
                        Map<String, Object> oldFields) {
        this.datasourceId = datasourceId;
        this.databaseName = databaseName;
        this.tableName = tableName;
        this.changeKind = changeKind == null ? ChangeKind.INSERT : changeKind;
        this.eventTimeMs = eventTimeMs;
        this.fields = fields == null ? new LinkedHashMap<>() : new LinkedHashMap<>(fields);
        this.oldFields = oldFields == null ? Collections.emptyMap() : new LinkedHashMap<>(oldFields);
    }

    public long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(long datasourceId) {
        this.datasourceId = datasourceId;
    }

    public String getDatabaseName() {
        return databaseName;
    }

    public void setDatabaseName(String databaseName) {
        this.databaseName = databaseName;
    }

    public String getTableName() {
        return tableName;
    }

    public void setTableName(String tableName) {
        this.tableName = tableName;
    }

    public ChangeKind getChangeKind() {
        return changeKind;
    }

    public void setChangeKind(ChangeKind changeKind) {
        this.changeKind = changeKind;
    }

    public long getEventTimeMs() {
        return eventTimeMs;
    }

    public void setEventTimeMs(long eventTimeMs) {
        this.eventTimeMs = eventTimeMs;
    }

    public Map<String, Object> getFields() {
        return fields;
    }

    public void setFields(Map<String, Object> fields) {
        this.fields = fields;
    }

    public Map<String, Object> getOldFields() {
        return oldFields;
    }

    public void setOldFields(Map<String, Object> oldFields) {
        this.oldFields = oldFields == null ? Collections.emptyMap() : new LinkedHashMap<>(oldFields);
    }

    public String getSourceTopic() {
        return sourceTopic;
    }

    public void setSourceTopic(String sourceTopic) {
        this.sourceTopic = sourceTopic;
    }

    public Integer getSourcePartition() {
        return sourcePartition;
    }

    public void setSourcePartition(Integer sourcePartition) {
        this.sourcePartition = sourcePartition;
    }

    public Long getSourceOffset() {
        return sourceOffset;
    }

    public void setSourceOffset(Long sourceOffset) {
        this.sourceOffset = sourceOffset;
    }

    public Long getKafkaRecordTimestampMs() {
        return kafkaRecordTimestampMs;
    }

    public void setKafkaRecordTimestampMs(Long kafkaRecordTimestampMs) {
        this.kafkaRecordTimestampMs = kafkaRecordTimestampMs;
    }
}
