package com.bdp.feature.ai.dto;

import java.time.Instant;

/**
 * Compact conversation summary item returned by GET /api/v1/ai/sessions.
 */
public class AiSessionSummary {
    private String sessionId;
    private String title;
    private String status;
    private String modelName;
    private String skillVersion;
    private int turnCount;
    private String currentDraftId;
    private String currentDraftStage;
    private Instant lastMessageAt;
    private Instant createdAt;
    private Instant updatedAt;

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public int getTurnCount() { return turnCount; }
    public void setTurnCount(int turnCount) { this.turnCount = turnCount; }
    public String getCurrentDraftId() { return currentDraftId; }
    public void setCurrentDraftId(String currentDraftId) { this.currentDraftId = currentDraftId; }
    public String getCurrentDraftStage() { return currentDraftStage; }
    public void setCurrentDraftStage(String currentDraftStage) { this.currentDraftStage = currentDraftStage; }
    public Instant getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(Instant lastMessageAt) { this.lastMessageAt = lastMessageAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
