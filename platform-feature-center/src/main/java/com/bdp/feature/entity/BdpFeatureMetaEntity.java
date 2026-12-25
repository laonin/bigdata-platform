package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Confirmed real-time feature metadata stored in bdp_feature_meta.
 * Only persisted AFTER explicit user Core Logic & Code Review confirmation!
 */
@Entity
@Table(name = "bdp_feature_meta")
public class BdpFeatureMetaEntity {
    @Column(name = "baseline_proof_json", columnDefinition = "TEXT")
    private String baselineProofJson;
    public String getBaselineProofJson() { return baselineProofJson; }
    public void setBaselineProofJson(String value) { baselineProofJson = value; }

    @Column(name = "load_attempt_id")
    private Long loadAttemptId;
    public Long getLoadAttemptId() { return loadAttemptId; }
    public void setLoadAttemptId(Long value) { loadAttemptId = value; }

    @Column(name = "load_feature_version")
    private Integer loadFeatureVersion;
    public Integer getLoadFeatureVersion() { return loadFeatureVersion; }
    public void setLoadFeatureVersion(Integer value) { loadFeatureVersion = value; }

    @Column(name = "activated_after_bootstrap", nullable = false)
    private boolean activatedAfterBootstrap;
    public boolean isActivatedAfterBootstrap() { return activatedAfterBootstrap; }
    public void setActivatedAfterBootstrap(boolean value) { activatedAfterBootstrap = value; }

    @Column(name = "checkpoint_floor")
    private Long checkpointFloor;
    public Long getCheckpointFloor() { return checkpointFloor; }
    public void setCheckpointFloor(Long value) { checkpointFloor = value; }

    @Column(name = "ready_checkpoint_id")
    private Long readyCheckpointId;
    public Long getReadyCheckpointId() { return readyCheckpointId; }
    public void setReadyCheckpointId(Long value) { readyCheckpointId = value; }

    @Column(name = "environment_id", nullable = false)
    private Long environmentId;
    @Column(name = "sink_datasource_id")
    private Long sinkDatasourceId;
    @Column(name = "template_digest", length = 128)
    private String templateDigest;
    @Column(name = "script_origin", nullable = false, length = 32)
    private String scriptOrigin = "COMPILER_TEMPLATE";
    @Column(name = "lifecycle_stage", nullable = false, length = 32)
    private String lifecycleStage = "PENDING_LOAD";
    @Column(name = "late_dropped_events", nullable = false)
    private Long lateDroppedEvents = 0L;


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "feature_code", nullable = false, length = 64)
    private String featureCode;

    @Column(name = "feature_name", nullable = false, length = 128)
    private String featureName;

    @Column(name = "version", nullable = false)
    private Integer version = 1;

    @Column(name = "datasource_id", nullable = false)
    private Long datasourceId;

    @Column(name = "job_id")
    private Long jobId;

    @Column(name = "source_table", nullable = false, length = 128)
    private String sourceTable;

    @Column(name = "dimensions_json", nullable = false, columnDefinition = "TEXT")
    private String dimensionsJson;

    @Column(name = "lookup_datasource_ids", columnDefinition = "TEXT")
    private String lookupDatasourceIds;

    @Column(name = "metric_type", nullable = false, length = 32)
    private String metricType;

    @Column(name = "window_type", nullable = false, length = 32)
    private String windowType;

    @Column(name = "window_size_seconds")
    private Long windowSizeSeconds;

    @Column(name = "cutoff_ts")
    private Long cutoffTs;

    @Column(name = "storage_type", nullable = false, length = 32)
    private String storageType = "DORIS";

    @Column(name = "target_table", nullable = false, length = 257)
    private String targetTable;

    @Column(name = "core_logic_summary", nullable = false, columnDefinition = "TEXT")
    private String coreLogicSummary;

    @Column(name = "groovy_script", nullable = false, columnDefinition = "TEXT")
    private String groovyScript;

    @Column(name = "python_script", columnDefinition = "TEXT")
    private String pythonScript;

    @Column(name = "status", nullable = false)
    private Integer status = 0;

    @Column(name = "backfill_status", nullable = false, length = 32)
    private String backfillStatus = "NONE";

    @Column(name = "backfill_message", columnDefinition = "TEXT")
    private String backfillMessage;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
        if (this.version == null) {
            this.version = 1;
        }
        if (this.status == null) {
            this.status = 0;
        }
        if (this.backfillStatus == null) {
            this.backfillStatus = "NONE";
        }
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getFeatureCode() {
        return featureCode;
    }

    public void setFeatureCode(String featureCode) {
        this.featureCode = featureCode;
    }

    public String getFeatureName() {
        return featureName;
    }

    public void setFeatureName(String featureName) {
        this.featureName = featureName;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public Long getDatasourceId() {
        return datasourceId;
    }

    public void setDatasourceId(Long datasourceId) {
        this.datasourceId = datasourceId;
    }

    public Long getJobId() {
        return jobId;
    }

    public void setJobId(Long jobId) {
        this.jobId = jobId;
    }

    public String getSourceTable() {
        return sourceTable;
    }

    public void setSourceTable(String sourceTable) {
        this.sourceTable = sourceTable;
    }

    public String getDimensionsJson() {
        return dimensionsJson;
    }

    public void setDimensionsJson(String dimensionsJson) {
        this.dimensionsJson = dimensionsJson;
    }

    public String getLookupDatasourceIds() {
        return lookupDatasourceIds;
    }

    public void setLookupDatasourceIds(String lookupDatasourceIds) {
        this.lookupDatasourceIds = lookupDatasourceIds;
    }

    public String getMetricType() {
        return metricType;
    }

    public void setMetricType(String metricType) {
        this.metricType = metricType;
    }

    public String getWindowType() {
        return windowType;
    }

    public void setWindowType(String windowType) {
        this.windowType = windowType;
    }

    public Long getWindowSizeSeconds() {
        return windowSizeSeconds;
    }

    public void setWindowSizeSeconds(Long windowSizeSeconds) {
        this.windowSizeSeconds = windowSizeSeconds;
    }

    public Long getCutoffTs() {
        return cutoffTs;
    }

    public void setCutoffTs(Long cutoffTs) {
        this.cutoffTs = cutoffTs;
    }

    public String getStorageType() {
        return storageType;
    }

    public void setStorageType(String storageType) {
        this.storageType = storageType;
    }

    public String getTargetTable() {
        return targetTable;
    }

    public void setTargetTable(String targetTable) {
        this.targetTable = targetTable;
    }

    public String getCoreLogicSummary() {
        return coreLogicSummary;
    }

    public void setCoreLogicSummary(String coreLogicSummary) {
        this.coreLogicSummary = coreLogicSummary;
    }

    public String getGroovyScript() {
        return groovyScript;
    }

    public void setGroovyScript(String groovyScript) {
        this.groovyScript = groovyScript;
    }

    public String getPythonScript() {
        return pythonScript;
    }

    public void setPythonScript(String pythonScript) {
        this.pythonScript = pythonScript;
    }

    public Integer getStatus() {
        return status;
    }

    public void setStatus(Integer status) {
        this.status = status;
    }

    public String getBackfillStatus() {
        return backfillStatus;
    }

    public void setBackfillStatus(String backfillStatus) {
        this.backfillStatus = backfillStatus;
    }

    public String getBackfillMessage() {
        return backfillMessage;
    }

    public void setBackfillMessage(String backfillMessage) {
        this.backfillMessage = backfillMessage;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
    public String getTemplateDigest() { return templateDigest; }
    public void setTemplateDigest(String value) { this.templateDigest = value; }
    public String getScriptOrigin() { return scriptOrigin; }
    public void setScriptOrigin(String value) { this.scriptOrigin = value; }
    public String getLifecycleStage() { return lifecycleStage; }
    public void setLifecycleStage(String value) { this.lifecycleStage = value; }
    public Long getLateDroppedEvents() { return lateDroppedEvents; }
    public void setLateDroppedEvents(Long value) { this.lateDroppedEvents = value; }
}
