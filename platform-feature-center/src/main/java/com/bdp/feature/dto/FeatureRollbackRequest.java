package com.bdp.feature.dto;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/**
 * Explicit audited request to roll back a feature to a chosen historical version snapshot.
 */
public class FeatureRollbackRequest extends EnvironmentRequest {
    @JsonDeserialize(using = ReviewedVersionDeserializer.class)
    private Integer expectedVersion;
    @JsonDeserialize(using = ReviewedVersionDeserializer.class)
    private Integer targetVersion;
    private Long cutoffTs;
    private Long jobId;
    private boolean approvalConfirmed;
    private String reason;

    public Integer getExpectedVersion() { return expectedVersion; }
    public void setExpectedVersion(Integer expectedVersion) { this.expectedVersion = expectedVersion; }
    public Integer getTargetVersion() { return targetVersion; }
    public void setTargetVersion(Integer targetVersion) { this.targetVersion = targetVersion; }
    public Long getCutoffTs() { return cutoffTs; }
    public void setCutoffTs(Long cutoffTs) { this.cutoffTs = cutoffTs; }
    public Long getJobId() { return jobId; }
    public void setJobId(Long jobId) { this.jobId = jobId; }
    public boolean isApprovalConfirmed() { return approvalConfirmed; }
    public void setApprovalConfirmed(boolean approvalConfirmed) { this.approvalConfirmed = approvalConfirmed; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
}
