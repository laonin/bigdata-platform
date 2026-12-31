package com.bdp.feature.ai.dto;

import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.dto.FeatureDraftResponse;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeItem;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public class AiDialogueTurnResponse {
    private String bucketOfferId;
    public String getBucketOfferId() { return bucketOfferId; }
    public void setBucketOfferId(String id) { bucketOfferId = id; }

    private String sessionId;
    private int turnIndex;
    // Response-only evidence for the current page. Never restores an intent or draft.
    public record ReviewVersions(int source, int sink) {}
    private ReviewVersions reviewVersions;
    public ReviewVersions getReviewVersions() { return reviewVersions; }
    public void setReviewVersions(ReviewVersions versions) { reviewVersions = versions; }
    private Integer restateTurnIndex;
    public Integer getRestateTurnIndex() { return restateTurnIndex; }
    public void setRestateTurnIndex(Integer value) { restateTurnIndex = value; }
    private Integer restorableTurnIndex;
    public Integer getRestorableTurnIndex() { return restorableTurnIndex; }
    public void setRestorableTurnIndex(Integer value) { restorableTurnIndex = value; }
    private int maxTurns;
    private String status; // READY_FOR_DRAFT | NEEDS_CLARIFICATION | REJECTED | KNOWLEDGE_ANSWER
    private String assistantReply;
    private List<String> clarificationQuestions = new ArrayList<>();
    private List<UnsupportedConstraint> unsupportedConstraints = new ArrayList<>();
    private List<String> validationIssues = new ArrayList<>();
    private List<FeatureKnowledgeItem> referencedKnowledge = new ArrayList<>();
    private StructuredFeatureIntent structuredIntent;
    private FeatureDraftRequest compiledDraftRequest;
    private FeatureDraftResponse draft;
    private String providerId;
    private String modelName;
    private Long configOptVersion;
    private String skillId;
    private String skillVersion;
    private String skillChecksum;
    private long latencyMs;
    private Instant createdAt;

    public String getSessionId() { return sessionId; }
    public void setSessionId(String sessionId) { this.sessionId = sessionId; }
    public int getTurnIndex() { return turnIndex; }
    public void setTurnIndex(int turnIndex) { this.turnIndex = turnIndex; }
    public int getMaxTurns() { return maxTurns; }
    public void setMaxTurns(int maxTurns) { this.maxTurns = maxTurns; }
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
    public List<FeatureKnowledgeItem> getReferencedKnowledge() { return referencedKnowledge; }
    public void setReferencedKnowledge(List<FeatureKnowledgeItem> referencedKnowledge) { this.referencedKnowledge = referencedKnowledge; }
    public StructuredFeatureIntent getStructuredIntent() { return structuredIntent; }
    public void setStructuredIntent(StructuredFeatureIntent structuredIntent) { this.structuredIntent = structuredIntent; }
    public FeatureDraftRequest getCompiledDraftRequest() { return compiledDraftRequest; }
    public void setCompiledDraftRequest(FeatureDraftRequest compiledDraftRequest) { this.compiledDraftRequest = compiledDraftRequest; }
    public FeatureDraftResponse getDraft() { return draft; }
    public void setDraft(FeatureDraftResponse draft) { this.draft = draft; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public Long getConfigOptVersion() { return configOptVersion; }
    public void setConfigOptVersion(Long configOptVersion) { this.configOptVersion = configOptVersion; }
    public String getSkillId() { return skillId; }
    public void setSkillId(String skillId) { this.skillId = skillId; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public String getSkillChecksum() { return skillChecksum; }
    public void setSkillChecksum(String skillChecksum) { this.skillChecksum = skillChecksum; }
    public long getLatencyMs() { return latencyMs; }
    public void setLatencyMs(long latencyMs) { this.latencyMs = latencyMs; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}
