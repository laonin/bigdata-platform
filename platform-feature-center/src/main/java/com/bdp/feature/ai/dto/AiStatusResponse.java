package com.bdp.feature.ai.dto;

import java.util.ArrayList;
import java.util.List;

public class AiStatusResponse {
    private Long environmentId;
    private String environmentCode;
    private Long optVersion;
    private boolean enabled;
    private boolean reachable;
    private boolean modelAvailable;
    private boolean localOnly;
    private String modelDestination;
    public String getModelDestination() { return modelDestination; }
    public void setModelDestination(String value) { this.modelDestination = value; }
    private String providerId;
    private List<String> availableProviders;
    private boolean localCliEnabled;
    private List<AiCliProviderDto> cliProviders = new ArrayList<>();
    private String modelName;
    private String endpointSummary;
    private String configSource;
    private List<AiDiscoveredModelDto> installedModels = new ArrayList<>();
    private String skillId;
    private String skillVersion;
    private String skillChecksum;
    private int maxTurnsPerSession;
    private String message;

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public String getEnvironmentCode() { return environmentCode; }
    public void setEnvironmentCode(String environmentCode) { this.environmentCode = environmentCode; }
    public Long getOptVersion() { return optVersion; }
    public void setOptVersion(Long optVersion) { this.optVersion = optVersion; }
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
    public boolean isLocalCliEnabled() { return localCliEnabled; }
    public void setLocalCliEnabled(boolean localCliEnabled) { this.localCliEnabled = localCliEnabled; }
    public List<AiCliProviderDto> getCliProviders() { return cliProviders; }
    public void setCliProviders(List<AiCliProviderDto> cliProviders) {
        this.cliProviders = cliProviders == null ? new ArrayList<>() : cliProviders;
    }
    public String getModelName() { return modelName; }
    public void setModelName(String modelName) { this.modelName = modelName; }
    public String getEndpointSummary() { return endpointSummary; }
    public void setEndpointSummary(String endpointSummary) { this.endpointSummary = endpointSummary; }
    public String getConfigSource() { return configSource; }
    public void setConfigSource(String configSource) { this.configSource = configSource; }
    public List<AiDiscoveredModelDto> getInstalledModels() { return installedModels; }
    public void setInstalledModels(List<AiDiscoveredModelDto> installedModels) {
        this.installedModels = installedModels == null ? new ArrayList<>() : installedModels;
    }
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
