package com.bdp.jobops.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Managed Flink compute job entity stored in bdp_compute_job.
 */
@Entity
@Table(name = "bdp_compute_job", uniqueConstraints = @UniqueConstraint(name="uk_bdp_env_compute_job_code", columnNames={"environment_id","job_code"}))
public class BdpComputeJobEntity {

    @Column(name = "environment_id", nullable = false)
    private Long environmentId;
    @Column(name = "flink_cluster_id")
    private Long flinkClusterId;
    @Column(name = "active_attempt_id")
    private Long activeAttemptId;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "job_code", nullable = false, length = 64)
    private String jobCode;

    @Column(name = "job_name", nullable = false, length = 128)
    private String jobName;

    @Column(name = "engine_type", nullable = false, length = 32)
    private String engineType = "FLINK";

    @Column(name = "flink_job_id", length = 128)
    private String flinkJobId;

    @Column(name = "flink_rest_url", nullable = true, length = 256)
    private String flinkRestUrl;

    @Column(name = "datasource_ids_json", nullable = false, columnDefinition = "TEXT")
    private String datasourceIdsJson;

    @Column(name = "sink_ids_json", columnDefinition = "TEXT")
    private String sinkIdsJson;

    @Column(name = "parallelism", nullable = false)
    private Integer parallelism = 2;

    @Column(name = "job_config_json", columnDefinition = "TEXT")
    private String jobConfigJson;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "CREATED";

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
        if (this.engineType == null) {
            this.engineType = "FLINK";
        }
        if (this.parallelism == null) {
            this.parallelism = 2;
        }
        if (this.status == null) {
            this.status = "CREATED";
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

    public String getJobCode() {
        return jobCode;
    }

    public void setJobCode(String jobCode) {
        this.jobCode = jobCode;
    }

    public String getJobName() {
        return jobName;
    }

    public void setJobName(String jobName) {
        this.jobName = jobName;
    }

    public String getEngineType() {
        return engineType;
    }

    public void setEngineType(String engineType) {
        this.engineType = engineType;
    }

    public String getFlinkJobId() {
        return flinkJobId;
    }

    public void setFlinkJobId(String flinkJobId) {
        this.flinkJobId = flinkJobId;
    }

    public String getFlinkRestUrl() {
        return flinkRestUrl;
    }

    public void setFlinkRestUrl(String flinkRestUrl) {
        this.flinkRestUrl = flinkRestUrl;
    }

    public String getDatasourceIdsJson() {
        return datasourceIdsJson;
    }

    public void setDatasourceIdsJson(String datasourceIdsJson) {
        this.datasourceIdsJson = datasourceIdsJson;
    }

    public String getSinkIdsJson() {
        return sinkIdsJson;
    }

    public void setSinkIdsJson(String sinkIdsJson) {
        this.sinkIdsJson = sinkIdsJson;
    }

    public Integer getParallelism() {
        return parallelism;
    }

    public void setParallelism(Integer parallelism) {
        this.parallelism = parallelism;
    }

    public String getJobConfigJson() {
        return jobConfigJson;
    }

    public void setJobConfigJson(String jobConfigJson) {
        this.jobConfigJson = jobConfigJson;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
    public void setEnvironmentId(Long value) { environmentId = value; }
    public Long getFlinkClusterId() { return flinkClusterId; }
    public void setFlinkClusterId(Long value) { flinkClusterId = value; }
    public Long getActiveAttemptId() { return activeAttemptId; }
    public void setActiveAttemptId(Long value) { activeAttemptId = value; }
}
