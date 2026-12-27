package com.bdp.feature.entity;

import jakarta.persistence.*;
import java.time.Instant;

/**
 * Persistent turn record stored in bdp_feature_ai_turn.
 */
@Entity
@Table(name = "bdp_feature_ai_turn")
public class BdpFeatureAiTurnEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "session_id", nullable = false, length = 64)
    private String sessionId;

    @Column(name = "turn_index", nullable = false)
    private Integer turnIndex;

    @Column(name = "user_message", nullable = false, columnDefinition = "TEXT")
    private String userMessage;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "assistant_reply", nullable = false, columnDefinition = "TEXT")
    private String assistantReply;

    @Column(name = "clarification_questions_json", columnDefinition = "TEXT")
    private String clarificationQuestionsJson;

    @Column(name = "unsupported_constraints_json", columnDefinition = "TEXT")
    private String unsupportedConstraintsJson;

    @Column(name = "validation_issues_json", columnDefinition = "TEXT")
    private String validationIssuesJson;

    @Column(name = "structured_intent_json", columnDefinition = "TEXT")
    private String structuredIntentJson;

    @Column(name = "draft_id", length = 64)
    private String draftId;

    @Column(name = "provider_id", nullable = false, length = 32)
    private String providerId = "ollama";

    @Column(name = "model_name", nullable = false, length = 64)
    private String modelName;

    @Column(name = "config_opt_version")
    private Long configOptVersion;

    @Column(name = "skill_version", nullable = false, length = 64)
    private String skillVersion;

    @Column(name = "latency_ms", nullable = false)
    private Long latencyMs = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @PrePersist
    public void prePersist() {
        if (this.createdAt == null) this.createdAt = Instant.now();
        if (this.latencyMs == null) this.latencyMs = 0L;
        if (this.providerId == null || this.providerId.isBlank()) this.providerId = "ollama";
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public Integer getTurnIndex() { return turnIndex; }
    public void setTurnIndex(Integer turnIndex) { this.turnIndex = turnIndex; }
    public String getUserMessage() { return userMessage; }
    public void setUserMessage(String userMessage) { this.userMessage = userMessage; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getAssistantReply() { return assistantReply; }
    public void setAssistantReply(String assistantReply) { this.assistantReply = assistantReply; }
    public String getClarificationQuestionsJson() { return clarificationQuestionsJson; }
    public void setClarificationQuestionsJson(String clarificationQuestionsJson) { this.clarificationQuestionsJson = clarificationQuestionsJson; }
    public String getUnsupportedConstraintsJson() { return unsupportedConstraintsJson; }
    public void setUnsupportedConstraintsJson(String unsupportedConstraintsJson) { this.unsupportedConstraintsJson = unsupportedConstraintsJson; }
    public String getValidationIssuesJson() { return validationIssuesJson; }
    public void setValidationIssuesJson(String validationIssuesJson) { this.validationIssuesJson = validationIssuesJson; }
    public String getStructuredIntentJson() { return structuredIntentJson; }
    public void setStructuredIntentJson(String structuredIntentJson) { this.structuredIntentJson = structuredIntentJson; }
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
    public Long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(Long latencyMs) { this.latencyMs = latencyMs; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
