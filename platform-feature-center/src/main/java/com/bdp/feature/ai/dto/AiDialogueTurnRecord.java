package com.bdp.feature.ai.dto;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class AiDialogueTurnRecord {
    private int turnIndex;
    private String userMessage;
    private String status; // READY_FOR_DRAFT | NEEDS_CLARIFICATION | REJECTED
    private String assistantReply;
    private List<String> clarificationQuestions = new ArrayList<>();
    private List<UnsupportedConstraint> unsupportedConstraints = new ArrayList<>();
    private List<String> validationIssues = new ArrayList<>();
    private String draftId;
    private String providerId;
    private String modelName;
    private Long configOptVersion;
    private String skillVersion;
    private long latencyMs;
    private Instant createdAt;

    public int getTurnIndex() { return turnIndex; }
    public void setTurnIndex(int turnIndex) { this.turnIndex = turnIndex; }
    public String getUserMessage() { return userMessage; }
    public void setUserMessage(String userMessage) { this.userMessage = userMessage; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getAssistantReply() { return assistantReply; }
    public void setAssistantReply(String assistantReply) { this.assistantReply = assistantReply; }
    public List<String> getClarificationQuestions() { return clarificationQuestions; }
    public void setClarificationQuestions(List<String> clarificationQuestions) { this.clarificationQuestions = clarificationQuestions; }
    public List<UnsupportedConstraint> getUnsupportedConstraints() { return unsupportedConstraints; }
    public void setUnsupportedConstraints(List<UnsupportedConstraint> unsupportedConstraints) { this.unsupportedConstraints = unsupportedConstraints; }
    public List<String> getValidationIssues() { return validationIssues; }
    public void setValidationIssues(List<String> validationIssues) { this.validationIssues = validationIssues; }
    public String getDraftId() { return draftId; }
    public void setDraftId(String draftId) { this.draftId = draftId; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public Long getConfigOptVersion() { return configOptVersion; }
    public void setConfigOptVersion(Long configOptVersion) { this.configOptVersion = configOptVersion; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
