package com.bdp.feature.ai.dto;

import java.util.List;

public class AiStatusResponse {
    private boolean enabled;
    private boolean reachable;
    private boolean modelAvailable;
    private boolean localOnly;
    private String providerId;
    private List<String> availableProviders;
    private String modelName;
    private String endpointSummary;
    private String skillId;
    private String skillVersion;
    private String skillChecksum;
    private int maxTurnsPerSession;
    private String message;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public boolean isReachable() { return reachable; }
    public void setReachable(boolean reachable) { this.reachable = reachable; }
    public boolean isModelAvailable() { return modelAvailable; }
    public void setModelAvailable(boolean modelAvailable) { this.modelAvailable = modelAvailable; }
    public boolean isLocalOnly() { return localOnly; }
    public void setLocalOnly(boolean localOnly) { this.localOnly = localOnly; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public List<String> getAvailableProviders() { return availableProviders; }
    public void setAvailableProviders(List<String> availableProviders) { this.availableProviders = availableProviders; }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getEndpointSummary() { return endpointSummary; }
    public void setEndpointSummary(String endpointSummary) { this.endpointSummary = endpointSummary; }
    public String getSkillId() { return skillId; }
    public void setSkillId(String skillId) { this.skillId = skillId; }
    public String getSkillVersion() { return skillVersion; }
    public void setSkillVersion(String skillVersion) { this.skillVersion = skillVersion; }
    public String getSkillChecksum() { return skillChecksum; }
    public void setSkillChecksum(String skillChecksum) { this.skillChecksum = skillChecksum; }
    public int getMaxTurnsPerSession() { return maxTurnsPerSession; }
    public void setMaxTurnsPerSession(int maxTurnsPerSession) { this.maxTurnsPerSession = maxTurnsPerSession; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
}
