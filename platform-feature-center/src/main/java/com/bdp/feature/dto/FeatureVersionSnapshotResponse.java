package com.bdp.feature.dto;

import java.time.Instant;

/**
 * Immutable historical version snapshot of a confirmed/published feature.
 */
public class FeatureVersionSnapshotResponse {
    private String snapshotId;
    private Long featureId;
    private int version;
    private boolean active;
    private String operation;
    private Integer restoredFromVersion;
    private String reason;
    private Long cutoffTs;
    private String scriptOrigin;
    private String templateDigest;
    private Long sinkDatasourceId;
    private String targetTable;
    private String storageType;
    private CoreLogicSummary coreLogicSummary;
    private String groovyScript;
    private String pythonScript;
    private String actor;
    private Instant createdAt;

    public String getSnapshotId() { return snapshotId; }
    public void setSnapshotId(String snapshotId) { this.snapshotId = snapshotId; }
    public Long getFeatureId() { return featureId; }
    public void setFeatureId(Long featureId) { this.featureId = featureId; }
    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public String getOperation() { return operation; }
    public void setOperation(String operation) { this.operation = operation; }
    public Integer getRestoredFromVersion() { return restoredFromVersion; }
    public void setRestoredFromVersion(Integer restoredFromVersion) { this.restoredFromVersion = restoredFromVersion; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Long getCutoffTs() { return cutoffTs; }
    public void setCutoffTs(Long cutoffTs) { this.cutoffTs = cutoffTs; }
    public String getScriptOrigin() { return scriptOrigin; }
    public void setScriptOrigin(String scriptOrigin) { this.scriptOrigin = scriptOrigin; }
    public String getTemplateDigest() { return templateDigest; }
    public void setTemplateDigest(String templateDigest) { this.templateDigest = templateDigest; }
    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long sinkDatasourceId) { this.sinkDatasourceId = sinkDatasourceId; }
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String targetTable) { this.targetTable = targetTable; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public CoreLogicSummary getCoreLogicSummary() { return coreLogicSummary; }
    public void setCoreLogicSummary(CoreLogicSummary coreLogicSummary) { this.coreLogicSummary = coreLogicSummary; }
    public String getGroovyScript() { return groovyScript; }
    public void setGroovyScript(String groovyScript) { this.groovyScript = groovyScript; }
    public String getPythonScript() { return pythonScript; }
    public void setPythonScript(String pythonScript) { this.pythonScript = pythonScript; }
    public String getActor() { return actor; }
    public void setActor(String actor) { this.actor = actor; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
