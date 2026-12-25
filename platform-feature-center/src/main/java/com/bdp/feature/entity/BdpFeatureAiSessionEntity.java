package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Persistent AI feature dialogue session stored in bdp_feature_ai_session.
 * Stores only hashed owner_key, validated structured intent, and safe preferences (no credentials/raw metadata).
 */
@Entity
@Table(name = "bdp_feature_ai_session")
public class BdpFeatureAiSessionEntity {
    @Column(name = "environment_id", nullable = false)
    private Long environmentId;
    @Column(name = "default_sink_datasource_id")
    private Long defaultSinkDatasourceId;
    @Column(name = "claimed_user_id")
    private Long claimedUserId;


    @Id
    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Column(name = "owner_key", nullable = false, length = 128)
    private String ownerKey;

    @Column(name = "title", nullable = false, length = 160)
    private String title;

    @Column(name = "status", nullable = false, length = 32)
    private String status = "ACTIVE";

    @Column(name = "provider_id", nullable = false, length = 32)
    private String providerId = "ollama";

    @Column(name = "model_name", nullable = false, length = 64)
    private String modelName = "qwen3.5:4b";

    @Column(name = "skill_id", nullable = false, length = 64)
    private String skillId = "bdp-feature-dev";

    @Column(name = "skill_version", nullable = false, length = 64)
    private String skillVersion = "bdp-feature-dev@1.1.0";

    @Column(name = "default_datasource_id")
    private Long defaultDatasourceId;

    @Column(name = "default_job_id")
    private Long defaultJobId;

    @Column(name = "default_storage_type", length = 32)
    private String defaultStorageType;

    @Column(name = "default_target_table", length = 257)
    private String defaultTargetTable;

    @Column(name = "default_locale", length = 16)
    private String defaultLocale;

    @Column(name = "current_intent_json", columnDefinition = "TEXT")
    private String currentIntentJson;

    @Column(name = "current_draft_id", length = 64)
    private String currentDraftId;

    @Column(name = "turn_count", nullable = false)
    private Integer turnCount = 0;

    @Version
    @Column(name = "opt_version", nullable = false)
    private Long optVersion = 0L;

    @Column(name = "last_message_at", nullable = false)
    private Instant lastMessageAt = Instant.now();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        if (this.createdAt == null) this.createdAt = now;
        if (this.lastMessageAt == null) this.lastMessageAt = now;
        this.updatedAt = now;
        if (this.status == null) this.status = "ACTIVE";
        if (this.turnCount == null) this.turnCount = 0;
        if (this.optVersion == null) this.optVersion = 0L;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public String getOwnerKey() { return ownerKey; }
    public void setOwnerKey(String ownerKey) { this.ownerKey = ownerKey; }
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
    public Long getDefaultDatasourceId() { return defaultDatasourceId; }
    public void setDefaultDatasourceId(Long defaultDatasourceId) { this.defaultDatasourceId = defaultDatasourceId; }
    public Long getDefaultJobId() { return defaultJobId; }
    public void setDefaultJobId(Long defaultJobId) { this.defaultJobId = defaultJobId; }
    public String getDefaultStorageType() { return defaultStorageType; }
    public void setDefaultStorageType(String defaultStorageType) { this.defaultStorageType = defaultStorageType; }
    public String getDefaultTargetTable() { return defaultTargetTable; }
    public void setDefaultTargetTable(String defaultTargetTable) { this.defaultTargetTable = defaultTargetTable; }
    public String getDefaultLocale() { return defaultLocale; }
    public void setDefaultLocale(String defaultLocale) { this.defaultLocale = defaultLocale; }
    public String getCurrentIntentJson() { return currentIntentJson; }
    public void setCurrentIntentJson(String currentIntentJson) { this.currentIntentJson = currentIntentJson; }
    public String getCurrentDraftId() { return currentDraftId; }
    public void setCurrentDraftId(String currentDraftId) { this.currentDraftId = currentDraftId; }
    public Integer getTurnCount() { return turnCount; }
    public void setTurnCount(Integer turnCount) { this.turnCount = turnCount; }
    public Long getOptVersion() { return optVersion; }
    public void setOptVersion(Long optVersion) { this.optVersion = optVersion; }
    public Instant getLastMessageAt() { return lastMessageAt; }
    public void setLastMessageAt(Instant lastMessageAt) { this.lastMessageAt = lastMessageAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long value) { this.environmentId = value; }
    public Long getDefaultSinkDatasourceId() { return defaultSinkDatasourceId; }
    public void setDefaultSinkDatasourceId(Long value) { this.defaultSinkDatasourceId = value; }
    public Long getClaimedUserId() { return claimedUserId; }
    public void setClaimedUserId(Long value) { this.claimedUserId = value; }
}
