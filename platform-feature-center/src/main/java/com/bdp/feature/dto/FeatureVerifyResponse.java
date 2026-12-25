package com.bdp.feature.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Reconciliation verification run report persisted in bdp_feature_verify_log.
 */
public class FeatureVerifyResponse {
    private Long attemptId;
    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long value) { attemptId = value; }

    private Integer featureVersion;
    public Integer getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(Integer value) { featureVersion = value; }

    private Long checkpointId;
    public Long getCheckpointId() { return checkpointId; }
    public void setCheckpointId(Long value) { checkpointId = value; }

    private String verificationMode;
    public String getVerificationMode() { return verificationMode; }
    public void setVerificationMode(String value) { verificationMode = value; }

    private Long asOfTs;
    public Long getAsOfTs() { return asOfTs; }
    public void setAsOfTs(Long value) { asOfTs = value; }

    private Long logId;
    private Long featureId;
    private String featureCode;
    private String storageType;
    private String verifyStatus; // PASSED | FAILED
    private BigDecimal tolerance;
    private int sampleCount;
    private int mismatchCount;
    private Instant verifiedAt;
    private String offlineSql;
    private List<FeatureVerifyItem> items = new ArrayList<>();

    public Long getLogId() { return logId; }
    public void setLogId(Long logId) { this.logId = logId; }
    public Long getFeatureId() { return featureId; }
    public void setFeatureId(Long featureId) { this.featureId = featureId; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public String getStorageType() { return storageType; }
    public void setStorageType(String storageType) { this.storageType = storageType; }
    public String getVerifyStatus() { return verifyStatus; }
    public void setVerifyStatus(String verifyStatus) { this.verifyStatus = verifyStatus; }
    public BigDecimal getTolerance() { return tolerance; }
    public void setTolerance(BigDecimal tolerance) { this.tolerance = tolerance; }
    public int getSampleCount() { return sampleCount; }
    public void setSampleCount(int sampleCount) { this.sampleCount = sampleCount; }
    public int getMismatchCount() { return mismatchCount; }
    public void setMismatchCount(int mismatchCount) { this.mismatchCount = mismatchCount; }
    public Instant getVerifiedAt() { return verifiedAt; }
    public void setVerifiedAt(Instant verifiedAt) { this.verifiedAt = verifiedAt; }
    public String getOfflineSql() { return offlineSql; }
    public void setOfflineSql(String offlineSql) { this.offlineSql = offlineSql; }
    public List<FeatureVerifyItem> getItems() { return items; }
    public void setItems(List<FeatureVerifyItem> items) { this.items = items; }
}
