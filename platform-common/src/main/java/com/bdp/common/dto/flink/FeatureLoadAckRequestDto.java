package com.bdp.common.dto.flink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;

/**
 * Per-attempt, per-subtask feature load and catch-up acknowledgement payload reported from Flink
 * runtime operators to the control plane.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class FeatureLoadAckRequestDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long attemptId;
    private String jobId;
    private Long featureId;
    private int featureVersion;
    private int subtaskIndex;
    private int totalSubtasks;
    private String ackStatus;
    private String lifecycleStage;
    private boolean catchupCompleted;
    private Long checkpointId;
    private Long coveredEventTimeMs;
    public Long getCoveredEventTimeMs() { return coveredEventTimeMs; }
    public void setCoveredEventTimeMs(Long value) { coveredEventTimeMs = value; }
    private long lateDroppedEvents;
    private String message;

    public FeatureLoadAckRequestDto() {
    }

    public Long getAttemptId() {
        return attemptId;
    }

    public void setAttemptId(Long attemptId) {
        this.attemptId = attemptId;
    }

    public String getJobId() {
        return jobId;
    }

    public void setJobId(String jobId) {
        this.jobId = jobId;
    }

    public Long getFeatureId() {
        return featureId;
    }

    public void setFeatureId(Long featureId) {
        this.featureId = featureId;
    }

    public int getFeatureVersion() {
        return featureVersion;
    }

    public void setFeatureVersion(int featureVersion) {
        this.featureVersion = featureVersion;
    }

    public int getSubtaskIndex() {
        return subtaskIndex;
    }

    public void setSubtaskIndex(int subtaskIndex) {
        this.subtaskIndex = subtaskIndex;
    }

    public int getTotalSubtasks() {
        return totalSubtasks;
    }

    public void setTotalSubtasks(int totalSubtasks) {
        this.totalSubtasks = totalSubtasks;
    }

    public String getAckStatus() {
        return ackStatus;
    }

    public void setAckStatus(String ackStatus) {
        this.ackStatus = ackStatus;
    }

    public String getLifecycleStage() {
        return lifecycleStage;
    }

    public void setLifecycleStage(String lifecycleStage) {
        this.lifecycleStage = lifecycleStage;
    }

    public boolean isCatchupCompleted() {
        return catchupCompleted;
    }

    public void setCatchupCompleted(boolean catchupCompleted) {
        this.catchupCompleted = catchupCompleted;
    }

    public Long getCheckpointId() {
        return checkpointId;
    }

    public void setCheckpointId(Long checkpointId) {
        this.checkpointId = checkpointId;
    }

    public long getLateDroppedEvents() {
        return lateDroppedEvents;
    }

    public void setLateDroppedEvents(long lateDroppedEvents) {
        this.lateDroppedEvents = lateDroppedEvents;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    @Override
    public String toString() {
        return "FeatureLoadAckRequestDto{" +
                "attemptId=" + attemptId +
                ", jobId='" + jobId + '\'' +
                ", featureId=" + featureId +
                ", featureVersion=" + featureVersion +
                ", subtaskIndex=" + subtaskIndex +
                ", totalSubtasks=" + totalSubtasks +
                ", ackStatus='" + ackStatus + '\'' +
                ", lifecycleStage='" + lifecycleStage + '\'' +
                ", catchupCompleted=" + catchupCompleted +
                ", checkpointId=" + checkpointId +
                ", lateDroppedEvents=" + lateDroppedEvents +
                ", message='" + message + '\'' +
                '}';
    }
}
