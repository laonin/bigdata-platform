package com.bdp.jobops.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Request to launch a Flink compute job bound to 1..N registered datasource_id entries.
 */
public class ComputeJobLaunchRequest {
    private final Map<String, Object> overrides = new LinkedHashMap<>();
    public Map<String, Object> runtimeOverrides() { return Map.copyOf(overrides); }

    public void setJarUri(String value) { if (value != null) overrides.put("jarUri", value); }

    public void setJarPath(String value) { if (value != null) overrides.put("jarPath", value); }

    public void setK8sContainerImage(String value) { if (value != null) overrides.put("k8sContainerImage", value); }

    public void setEntryClass(String value) { if (value != null) overrides.put("entryClass", value); }

    private String jobCode;
    private boolean createOnly;
    // Preserve JSON scalar types. Jackson's integer conversion would accept "1", true or 1.5.
    private JsonNode expectedSourceVersions;
    private JsonNode expectedSinkVersions;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public JsonNode getExpectedSourceVersions() { return expectedSourceVersions; }
    public void setExpectedSourceVersions(JsonNode value) { expectedSourceVersions = value; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public JsonNode getExpectedSinkVersions() { return expectedSinkVersions; }
    public void setExpectedSinkVersions(JsonNode value) { expectedSinkVersions = value; }

    private Long confirmWindowWarmupForJobId;

    /** Explicit consent for this relaunch only. Do not coerce strings, booleans or fractional IDs. */
    public void setConfirmWindowWarmupForJobId(com.fasterxml.jackson.databind.JsonNode value) {
        confirmWindowWarmupForJobId = value != null && value.isIntegralNumber() && value.canConvertToLong()
                && value.longValue() > 0 ? value.longValue() : null;
    }

    public boolean acceptsWindowWarmupFor(Long jobId) {
        return jobId != null && jobId.equals(confirmWindowWarmupForJobId);
    }

    private String jobName;
    private String flinkRestUrl;
    private List<Long> datasourceIds = new ArrayList<>();
    private List<Long> sinkIds = new ArrayList<>();
    private Integer parallelism = 2;
    private Map<String, Object> jobConfig = new LinkedHashMap<>();

    /** Reject a reused code in this environment. Omitted or false allows relaunch. */
    public boolean isCreateOnly() {
        return createOnly;
    }

    public void setCreateOnly(boolean createOnly) {
        this.createOnly = createOnly;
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
        this.datasourceIds = datasourceIds == null ? new ArrayList<>() : datasourceIds;
    }

    public List<Long> getSinkIds() {
        return sinkIds;
    }

    public void setSinkIds(List<Long> sinkIds) {
        this.sinkIds = sinkIds == null ? new ArrayList<>() : sinkIds;
    }

    public Integer getParallelism() {
        return parallelism;
    }

    public void setParallelism(Integer parallelism) {
        this.parallelism = parallelism;
    }

    public Map<String, Object> getJobConfig() {
        return jobConfig;
    }

    public void setJobConfig(Map<String, Object> jobConfig) {
        this.jobConfig = jobConfig == null ? new LinkedHashMap<>() : jobConfig;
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
    private String attemptStatus;
    public String getAttemptStatus() { return attemptStatus; }
    public void setAttemptStatus(String value) { this.attemptStatus = value; }
    private String externalAppId;
    public String getExternalAppId() { return externalAppId; }
    public void setExternalAppId(String value) { this.externalAppId = value; }
}
