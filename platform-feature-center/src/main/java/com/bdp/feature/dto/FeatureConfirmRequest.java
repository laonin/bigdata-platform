package com.bdp.feature.dto;

/**
 * Explicit user confirmation payload to transition a reviewed draft into bdp_feature_meta (status = 0)
 * and trigger Doris offline baseline backfill.
 */
public class FeatureConfirmRequest extends EnvironmentRequest {
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = ReviewedVersionDeserializer.class)
    private Integer expectedRevision;
    public Integer getExpectedRevision() { return expectedRevision; }
    public void setExpectedRevision(Integer value) { this.expectedRevision = value; }
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = ReviewedVersionDeserializer.class)
    private Integer expectedVersion;
    public Integer getExpectedVersion() { return expectedVersion; }
    public void setExpectedVersion(Integer value) { this.expectedVersion = value; }

    private Long jobId;
    public Long getJobId() { return jobId; }
    public void setJobId(Long value) { jobId = value; }

    private String targetTable;
    public String getTargetTable() { return targetTable; }
    public void setTargetTable(String value) { targetTable = value; }
    private String storageType;
    public String getStorageType() { return storageType; }
    public void setStorageType(String value) { storageType = value; }
    private Long sinkDatasourceId;
    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { sinkDatasourceId = value; }
    private String confirmedBy = "operator";
    private Long cutoffTs;
    private boolean dryRunBackfill = false;

    public String getConfirmedBy() { return confirmedBy; }
    public void setConfirmedBy(String confirmedBy) { this.confirmedBy = confirmedBy; }
    public Long getCutoffTs() { return cutoffTs; }
    public void setCutoffTs(Long cutoffTs) { this.cutoffTs = cutoffTs; }
    public boolean isDryRunBackfill() { return dryRunBackfill; }
    public void setDryRunBackfill(boolean dryRunBackfill) { this.dryRunBackfill = dryRunBackfill; }
}
