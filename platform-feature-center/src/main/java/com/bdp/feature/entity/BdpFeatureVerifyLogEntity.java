package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Reconciliation verification run log stored in bdp_feature_verify_log.
 */
@Entity
@Table(name = "bdp_feature_verify_log")
public class BdpFeatureVerifyLogEntity {
    @Column(name = "attempt_id")
    private Long attemptId;
    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long value) { attemptId = value; }

    @Column(name = "feature_version")
    private Integer featureVersion;
    public Integer getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(Integer value) { featureVersion = value; }

    @Column(name = "checkpoint_id")
    private Long checkpointId;
    public Long getCheckpointId() { return checkpointId; }
    public void setCheckpointId(Long value) { checkpointId = value; }

    @Column(name = "verification_mode", length = 32)
    private String verificationMode;
    public String getVerificationMode() { return verificationMode; }
    public void setVerificationMode(String value) { verificationMode = value; }

    @Column(name = "as_of_ts")
    private Long asOfTs;
    public Long getAsOfTs() { return asOfTs; }
    public void setAsOfTs(Long value) { asOfTs = value; }


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "feature_id", nullable = false)
    private Long featureId;

    @Column(name = "feature_code", nullable = false, length = 64)
    private String featureCode;

    @Column(name = "storage_type", nullable = false, length = 32)
    private String storageType;

    @Column(name = "tolerance", nullable = false, precision = 20, scale = 8)
    private BigDecimal tolerance = new BigDecimal("0.00010000");

    @Column(name = "sample_count", nullable = false)
    private Integer sampleCount = 0;

    @Column(name = "mismatch_count", nullable = false)
    private Integer mismatchCount = 0;

    @Column(name = "verify_status", nullable = false, length = 32)
    private String verifyStatus;

    @Column(name = "details_json", nullable = false, columnDefinition = "TEXT")
    private String detailsJson;

    @Column(name = "verified_at", nullable = false)
    private Instant verifiedAt = Instant.now();

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getFeatureId() {
        return featureId;
    }

    public void setFeatureId(Long featureId) {
        this.featureId = featureId;
    }

    public String getFeatureCode() {
        return featureCode;
    }

    public void setFeatureCode(String featureCode) {
        this.featureCode = featureCode;
    }

    public String getStorageType() {
        return storageType;
    }

    public void setStorageType(String storageType) {
        this.storageType = storageType;
    }

    public BigDecimal getTolerance() {
        return tolerance;
    }

    public void setTolerance(BigDecimal tolerance) {
        this.tolerance = tolerance;
    }

    public Integer getSampleCount() {
        return sampleCount;
    }

    public void setSampleCount(Integer sampleCount) {
        this.sampleCount = sampleCount;
    }

    public Integer getMismatchCount() {
        return mismatchCount;
    }

    public void setMismatchCount(Integer mismatchCount) {
        this.mismatchCount = mismatchCount;
    }

    public String getVerifyStatus() {
        return verifyStatus;
    }

    public void setVerifyStatus(String verifyStatus) {
        this.verifyStatus = verifyStatus;
    }

    public String getDetailsJson() {
        return detailsJson;
    }

    public void setDetailsJson(String detailsJson) {
        this.detailsJson = detailsJson;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public void setVerifiedAt(Instant verifiedAt) {
        this.verifiedAt = verifiedAt;
    }
}
