package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Idempotent per-subtask load ACK reported by Flink dynamic runtime into bdp_feature_load_ack.
 */
@Entity
@Table(name = "bdp_feature_load_ack",
       uniqueConstraints = @UniqueConstraint(
               name = "uk_bdp_feature_ack_attempt",
               columnNames = {"feature_id", "feature_version", "attempt_id", "subtask_index"}))
public class BdpFeatureLoadAckEntity {
    @Column(name = "attempt_id", nullable = false)
    private Long attemptId;


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "feature_id", nullable = false)
    private Long featureId;

    @Column(name = "feature_version", nullable = false)
    private Integer featureVersion;

    @Column(name = "job_id", nullable = true, length = 128)
    private String jobId;

    @Column(name = "subtask_index", nullable = false)
    private Integer subtaskIndex;

    @Column(name = "total_subtasks", nullable = false)
    private Integer totalSubtasks;

    @Column(name = "ack_status", nullable = false, length = 32)
    private String ackStatus;

    @Column(name = "message", columnDefinition = "TEXT")
    private String message;

    @Column(name = "reported_at", nullable = false)
    private Instant reportedAt = Instant.now();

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

    public Integer getFeatureVersion() {
        return featureVersion;
    }

    public void setFeatureVersion(Integer featureVersion) {
        this.featureVersion = featureVersion;
    }

    public String getJobId() {
        return jobId;
    }

    public void setJobId(String jobId) {
        this.jobId = jobId;
    }

    public Integer getSubtaskIndex() {
        return subtaskIndex;
    }

    public void setSubtaskIndex(Integer subtaskIndex) {
        this.subtaskIndex = subtaskIndex;
    }

    public Integer getTotalSubtasks() {
        return totalSubtasks;
    }

    public void setTotalSubtasks(Integer totalSubtasks) {
        this.totalSubtasks = totalSubtasks;
    }

    public String getAckStatus() {
        return ackStatus;
    }

    public void setAckStatus(String ackStatus) {
        this.ackStatus = ackStatus;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Instant getReportedAt() {
        return reportedAt;
    }

    public void setReportedAt(Instant reportedAt) {
        this.reportedAt = reportedAt;
    }

    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long value) { this.attemptId = value; }
}
