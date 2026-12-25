package com.bdp.feature.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Persisted feature metadata DTO returned after confirmation and during feature inspection.
 */
public class FeatureMetaResponse {
    private Long sinkDatasourceId;
    private String templateDigest;
    private String scriptOrigin = "COMPILER_TEMPLATE";
    private String lifecycleStage = "PENDING_LOAD";
    private Long lateDroppedEvents = 0L;
    private Long environmentId;

    private Long id;
    private String featureCode;
    private String featureName;
    private int version;
    private Long datasourceId;
    private Long jobId;
    private String sourceTable;
    private List<String> dimensions = new ArrayList<>();
    private List<Long> lookupDatasourceIds = new ArrayList<>();
    private String metricType;
    private String windowType;
    private Long windowSizeSeconds;
    private Long cutoffTs;
    private String storageType;
    private String targetTable;
    private CoreLogicSummary coreLogicSummary;
    private String groovyScript;
    private String pythonScript;
    private int status;
    private boolean baselineValid;
    private String baselineInvalidReason;
    public boolean isBaselineValid() { return baselineValid; }
    public void setBaselineValid(boolean value) { baselineValid = value; }
    public String getBaselineInvalidReason() { return baselineInvalidReason; }
    public void setBaselineInvalidReason(String value) { baselineInvalidReason = value; }

    private String backfillStatus;
    private String backfillMessage;
    private String backfillTaskId;
    private String backfillExecutor;
    private String errorMessage;
    private int ackedSubtasks;
    private int totalSubtasks;
    private String latestVerifyStatus;
    private Instant latestVerifiedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getFeatureName() { return featureName; }
    public void setFeatureName(String featureName) { this.featureName = featureName; }
    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }
    public Long getDatasourceId() { return datasourceId; }
    public void setDatasourceId(Long datasourceId) { this.datasourceId = datasourceId; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public String getSourceTable() { return sourceTable; }
    public void setSourceTable(String sourceTable) { this.sourceTable = sourceTable; }
    public List<String> getDimensions() { return dimensions; }
    public void setDimensions(List<String> dimensions) { this.dimensions = dimensions; }
    public List<Long> getLookupDatasourceIds() { return lookupDatasourceIds; }
    public void setLookupDatasourceIds(List<Long> lookupDatasourceIds) { this.lookupDatasourceIds = lookupDatasourceIds; }
    public String getMetricType() { return metricType; }
    public void setMetricType(String metricType) { this.metricType = metricType; }
    public String getWindowType() { return windowType; }
    public void setWindowType(String windowType) { this.windowType = windowType; }
    public Long getWindowSizeSeconds() { return windowSizeSeconds; }
    public void setWindowSizeSeconds(Long windowSizeSeconds) { this.windowSizeSeconds = windowSizeSeconds; }
    public Long getCutoffTs() { return cutoffTs; }
    public void setCutoffTs(Long cutoffTs) { this.cutoffTs = cutoffTs; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public CoreLogicSummary getCoreLogicSummary() { return coreLogicSummary; }
    public void setCoreLogicSummary(CoreLogicSummary coreLogicSummary) { this.coreLogicSummary = coreLogicSummary; }
    public String getGroovyScript() { return groovyScript; }
    public void setGroovyScript(String groovyScript) { this.groovyScript = groovyScript; }
    public String getPythonScript() { return pythonScript; }
    public void setPythonScript(String pythonScript) { this.pythonScript = pythonScript; }
    public int getStatus() { return status; }
    public void setStatus(int status) { this.status = status; }
    public String getBackfillStatus() { return backfillStatus; }
    public void setBackfillStatus(String backfillStatus) { this.backfillStatus = backfillStatus; }
    public String getBackfillMessage() { return backfillMessage; }
    public void setBackfillMessage(String backfillMessage) { this.backfillMessage = backfillMessage; }
    public String getBackfillTaskId() { return backfillTaskId; }
    public void setBackfillTaskId(String backfillTaskId) { this.backfillTaskId = backfillTaskId; }
    public String getBackfillExecutor() { return backfillExecutor; }
    public void setBackfillExecutor(String backfillExecutor) { this.backfillExecutor = backfillExecutor; }
    public String getErrorMessage() { return errorMessage; }
    public void setErrorMessage(String errorMessage) { this.errorMessage = errorMessage; }
    public int getAckedSubtasks() { return ackedSubtasks; }
    public void setAckedSubtasks(int ackedSubtasks) { this.ackedSubtasks = ackedSubtasks; }
    public int getTotalSubtasks() { return totalSubtasks; }
    public void setTotalSubtasks(int totalSubtasks) { this.totalSubtasks = totalSubtasks; }
    public String getLatestVerifyStatus() { return latestVerifyStatus; }
    public void setLatestVerifyStatus(String latestVerifyStatus) { this.latestVerifyStatus = latestVerifyStatus; }
    public Instant getLatestVerifiedAt() { return latestVerifiedAt; }
    public void setLatestVerifiedAt(Instant latestVerifiedAt) { this.latestVerifiedAt = latestVerifiedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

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
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
}
