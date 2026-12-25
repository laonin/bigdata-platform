package com.bdp.feature.ai.dto;

import com.bdp.feature.dto.FeatureDraftResponse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class AiSessionResponse {
    private Long sinkDatasourceId;
    private String templateDigest;
    private String scriptOrigin = "COMPILER_TEMPLATE";
    private String lifecycleStage = "PENDING_LOAD";
    private Long lateDroppedEvents = 0L;
    private Long environmentId;

    private String sessionId;
    private String title;
    private String status;
    private String providerId;
    private String modelName;
    private String skillId;
    private String skillVersion;
    private int turnCount;
    private int maxTurns;
    private Long defaultDatasourceId;
    private Long defaultJobId;
    private String defaultStorageType;
    private String defaultTargetTable;
    private StructuredFeatureIntent currentIntent;
    private String currentDraftId;
    private FeatureDraftResponse currentDraft;
    private List<AiDialogueTurnRecord> turns = new ArrayList<>();
    private Instant lastMessageAt;
    private Instant createdAt;
    private Instant updatedAt;

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getSkillId() { return skillId; }
    public void setSkillId(String skillId) { this.skillId = skillId; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public int getTurnCount() { return turnCount; }
    public void setTurnCount(int turnCount) { this.turnCount = turnCount; }
    public int getMaxTurns() { return maxTurns; }
    public void setMaxTurns(int maxTurns) { this.maxTurns = maxTurns; }
    public Long getDefaultDatasourceId() { return defaultDatasourceId; }
    public void setDefaultDatasourceId(Long defaultDatasourceId) { this.defaultDatasourceId = defaultDatasourceId; }
    public Long getDefaultJobId() { return defaultJobId; }
    public void setDefaultJobId(Long defaultJobId) { this.defaultJobId = defaultJobId; }
    public String getDefaultStorageType() { return defaultStorageType; }
    public void setDefaultStorageType(String defaultStorageType) { this.defaultStorageType = defaultStorageType; }
    public String getDefaultTargetTable() { return defaultTargetTable; }
    public void setDefaultTargetTable(String defaultTargetTable) { this.defaultTargetTable = defaultTargetTable; }
    public StructuredFeatureIntent getCurrentIntent() { return currentIntent; }
    public void setCurrentIntent(StructuredFeatureIntent currentIntent) { this.currentIntent = currentIntent; }
    public String getCurrentDraftId() { return currentDraftId; }
    public void setCurrentDraftId(String currentDraftId) { this.currentDraftId = currentDraftId; }
    public FeatureDraftResponse getCurrentDraft() { return currentDraft; }
    public void setCurrentDraft(FeatureDraftResponse currentDraft) { this.currentDraft = currentDraft; }
    public List<AiDialogueTurnRecord> getTurns() { return turns; }
    public void setTurns(List<AiDialogueTurnRecord> turns) { this.turns = turns; }
    public Instant getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(Instant lastMessageAt) { this.lastMessageAt = lastMessageAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Long getSinkDatasourceId() { return sinkDatasourceId; }
    public void setSinkDatasourceId(Long value) { this.sinkDatasourceId = value; }
    public String getTemplateDigest() { return templateDigest; }
    public void setTemplateDigest(String value) { this.templateDigest = value; }
    public String getScriptOrigin() { return scriptOrigin; }
    public void setScriptOrigin(String value) { this.scriptOrigin = value; }
    public String getLifecycleStage() { return lifecycleStage; }
    public void setLifecycleStage(String value) { this.lifecycleStage = value; }
    public Long getLateDroppedEvents() { return lateDroppedEvents; }
    public void setLateDroppedEvents(Long value) { this.lateDroppedEvents = value; }
    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
    private Long claimedUserId;
    public Long getClaimedUserId() { return claimedUserId; }
    public void setClaimedUserId(Long value) { claimedUserId = value; }
    public Long getDefaultSinkDatasourceId() { return getSinkDatasourceId(); }
    public void setDefaultSinkDatasourceId(Long value) { setSinkDatasourceId(value); }
}
