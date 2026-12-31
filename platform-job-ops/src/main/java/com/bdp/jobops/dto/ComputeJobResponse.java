package com.bdp.jobops.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Response DTO representing a managed Flink compute job in bdp_compute_job.
 */
public class ComputeJobResponse {
    private Boolean catchupCompleted;
    public Boolean getCatchupCompleted() { return catchupCompleted; }
    public void setCatchupCompleted(Boolean value) { catchupCompleted = value; }

    private Long postCatchupCheckpointId;
    public Long getPostCatchupCheckpointId() { return postCatchupCheckpointId; }
    public void setPostCatchupCheckpointId(Long value) { postCatchupCheckpointId = value; }

    private Long id;
    private String jobCode;
    private String jobName;
    private String engineType;
    private String flinkJobId;
    private String flinkRestUrl;
    private List<Long> datasourceIds = new ArrayList<>();
    private List<Long> sinkIds = new ArrayList<>();
    private int parallelism;
    private Map<String, Object> jobConfig = new LinkedHashMap<>();
    private String status;
    private String errorMessage;
    private Instant createdAt;
    private Instant updatedAt;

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

    public List<Long> getDatasourceIds() {
        return datasourceIds;
    }

    public void setDatasourceIds(List<Long> datasourceIds) {
        this.datasourceIds = datasourceIds;
    }

    public List<Long> getSinkIds() {
        return sinkIds;
    }

    public void setSinkIds(List<Long> sinkIds) {
        this.sinkIds = sinkIds;
    }

    public int getParallelism() {
        return parallelism;
    }

    public void setParallelism(int parallelism) {
        this.parallelism = parallelism;
    }

    public Map<String, Object> getJobConfig() {
        return jobConfig;
    }

    public void setJobConfig(Map<String, Object> jobConfig) {
        this.jobConfig = jobConfig;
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
    private Long environmentId;
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
    private String environmentCode;
    public String getEnvironmentCode() { return environmentCode; }
    public void setEnvironmentCode(String value) { this.environmentCode = value; }
    private Long flinkClusterId;
    public Long getFlinkClusterId() { return flinkClusterId; }
    public void setFlinkClusterId(Long value) { this.flinkClusterId = value; }
    private String flinkClusterCode;
    public String getFlinkClusterCode() { return flinkClusterCode; }
    public void setFlinkClusterCode(String value) { this.flinkClusterCode = value; }
    private String deploymentMode;
    public String getDeploymentMode() { return deploymentMode; }
    public void setDeploymentMode(String value) { this.deploymentMode = value; }
    private String submissionMode;
    public String getSubmissionMode() { return submissionMode; }
    public void setSubmissionMode(String value) { this.submissionMode = value; }
    private Long activeAttemptId;
    public Long getActiveAttemptId() { return activeAttemptId; }
    public void setActiveAttemptId(Long value) { this.activeAttemptId = value; }
    private Integer attemptNo;
    public Integer getAttemptNo() { return attemptNo; }
    public void setAttemptNo(Integer value) { this.attemptNo = value; }
    private Long errorAttemptId;
    public Long getErrorAttemptId() { return errorAttemptId; }
    public void setErrorAttemptId(Long value) { this.errorAttemptId = value; }
    private String errorSource;
    public String getErrorSource() { return errorSource; }
    public void setErrorSource(String value) { this.errorSource = value; }
    private String attemptStatus;
    public String getAttemptStatus() { return attemptStatus; }
    public void setAttemptStatus(String value) { this.attemptStatus = value; }
    private String externalAppId;
    public String getExternalAppId() { return externalAppId; }
    public void setExternalAppId(String value) { this.externalAppId = value; }
    private boolean experimental;
    public boolean getExperimental() { return experimental; }
    public void setExperimental(boolean value) { this.experimental = value; }
}
