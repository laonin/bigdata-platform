package com.bdp.feature.dto;

/**
 * Idempotent subtask activation callback payload sent by Flink dynamic runtime.
 */
public class FeatureLoadAckRequest extends EnvironmentRequest {
    private Long attemptId;
    private Boolean catchupCompleted = false;
    private Long checkpointId;
    private Long coveredEventTimeMs;
    public Long getCoveredEventTimeMs() { return coveredEventTimeMs; }
    public void setCoveredEventTimeMs(Long value) { coveredEventTimeMs = value; }
    private Long lateDroppedEvents = 0L;
    private String lifecycleStage = "PENDING_LOAD";

    private Long featureId;
    private Integer featureVersion;
    private String jobId;
    private Integer subtaskIndex;
    private Integer totalSubtasks;
    private String ackStatus; // SUCCESS | FAILED
    private String message;

    public Long getFeatureId() { return featureId; }
    public void setFeatureId(Long featureId) { this.featureId = featureId; }
    public Integer getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(Integer featureVersion) { this.featureVersion = featureVersion; }
    public String getJobId() { return jobId; }
    public void setJobId(String jobId) { this.jobId = jobId; }
    public Integer getSubtaskIndex() { return subtaskIndex; }
    public void setSubtaskIndex(Integer subtaskIndex) { this.subtaskIndex = subtaskIndex; }
    public Integer getTotalSubtasks() { return totalSubtasks; }
    public void setTotalSubtasks(Integer totalSubtasks) { this.totalSubtasks = totalSubtasks; }
    public String getAckStatus() { return ackStatus; }
    public void setAckStatus(String ackStatus) { this.ackStatus = ackStatus; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public Long getAttemptId() { return attemptId; }
    public void setAttemptId(Long value) { this.attemptId = value; }
    public Boolean getCatchupCompleted() { return catchupCompleted; }
    public void setCatchupCompleted(Boolean value) { this.catchupCompleted = value; }
    public Long getCheckpointId() { return checkpointId; }
    public void setCheckpointId(Long value) { this.checkpointId = value; }
    public Long getLateDroppedEvents() { return lateDroppedEvents; }
    public void setLateDroppedEvents(Long value) { this.lateDroppedEvents = value; }
    public String getLifecycleStage() { return lifecycleStage; }
    public void setLifecycleStage(String value) { this.lifecycleStage = value; }
}
