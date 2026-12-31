package com.bdp.feature.ai.dto;

import java.util.ArrayList;
import java.util.List;

public class AiModelConfigResponse {
    private Long environmentId;
    private String environmentCode;
    private String configSource; // "SERVER_DEFAULT" | "RUNTIME_OVERRIDE"
    private long optVersion;
    private String updatedBy;
    private String updatedAt;
    private String provider;
    private List<String> availableProviders = new ArrayList<>();
    private boolean localCliEnabled;
    private List<AiCliProviderDto> cliProviders = new ArrayList<>();
    private OllamaProfileDto ollama = new OllamaProfileDto();
    private OpenAiProfileDto openai = new OpenAiProfileDto();
    private LocalCliProfileDto localCli = new LocalCliProfileDto();

    public static class OllamaProfileDto {
        private String baseUrl;
        private String model;
        private int timeoutSeconds;
        private int numCtx;
        private double temperature;
        private boolean think;
        private List<String> allowedHosts = new ArrayList<>();

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public int getNumCtx() { return numCtx; }
        public void setNumCtx(int numCtx) { this.numCtx = numCtx; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public boolean isThink() { return think; }
        public void setThink(boolean think) { this.think = think; }
        public List<String> getAllowedHosts() { return allowedHosts; }
        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts == null ? new ArrayList<>() : allowedHosts;
        }
    }

    public static class OpenAiProfileDto {
        private String baseUrl;
        private String model;
        private boolean hasApiKey;
        private String apiKeyMasked;
        private int timeoutSeconds;
        private double temperature;
        private int maxTokens;
        private String structuredOutputMode;
        private boolean allowInsecureHttp;
        private List<String> allowedHosts = new ArrayList<>();

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public boolean isHasApiKey() { return hasApiKey; }
        public void setHasApiKey(boolean hasApiKey) { this.hasApiKey = hasApiKey; }
        public String getApiKeyMasked() { return apiKeyMasked; }
        public void setApiKeyMasked(String apiKeyMasked) { this.apiKeyMasked = apiKeyMasked; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public String getStructuredOutputMode() { return structuredOutputMode; }
        public void setStructuredOutputMode(String structuredOutputMode) { this.structuredOutputMode = structuredOutputMode; }
        public boolean isAllowInsecureHttp() { return allowInsecureHttp; }
        public void setAllowInsecureHttp(boolean allowInsecureHttp) { this.allowInsecureHttp = allowInsecureHttp; }
        public List<String> getAllowedHosts() { return allowedHosts; }
        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts == null ? new ArrayList<>() : allowedHosts;
        }
    }

    public static class LocalCliProfileDto {
        private String agyModel;
        private String codexModel;
        private String claudeModel;

        public String getAgyModel() { return agyModel; }
        public void setAgyModel(String agyModel) { this.agyModel = agyModel; }
        public String getCodexModel() { return codexModel; }
        public void setCodexModel(String codexModel) { this.codexModel = codexModel; }
        public String getClaudeModel() { return claudeModel; }
        public void setClaudeModel(String claudeModel) { this.claudeModel = claudeModel; }
    }

    public Long getEnvironmentId() { return environmentId; }
    public void setEnvironmentId(Long environmentId) { this.environmentId = environmentId; }
    public String getEnvironmentCode() { return environmentCode; }
    public void setEnvironmentCode(String environmentCode) { this.environmentCode = environmentCode; }
    public String getConfigSource() { return configSource; }
    public void setConfigSource(String configSource) { this.configSource = configSource; }
    public long getOptVersion() { return optVersion; }
    public void setOptVersion(long optVersion) { this.optVersion = optVersion; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public List<String> getAvailableProviders() { return availableProviders; }
    public void setAvailableProviders(List<String> availableProviders) {
        this.availableProviders = availableProviders == null ? new ArrayList<>() : availableProviders;
    }
    public boolean isLocalCliEnabled() { return localCliEnabled; }
    public void setLocalCliEnabled(boolean localCliEnabled) { this.localCliEnabled = localCliEnabled; }
    public List<AiCliProviderDto> getCliProviders() { return cliProviders; }
    public void setCliProviders(List<AiCliProviderDto> cliProviders) {
        this.cliProviders = cliProviders == null ? new ArrayList<>() : cliProviders;
    }
    public OllamaProfileDto getOllama() { return ollama; }
    public void setOllama(OllamaProfileDto ollama) { this.ollama = ollama; }
    public OpenAiProfileDto getOpenai() { return openai; }
    public void setOpenai(OpenAiProfileDto openai) { this.openai = openai; }
    public LocalCliProfileDto getLocalCli() { return localCli; }
    public void setLocalCli(LocalCliProfileDto localCli) { this.localCli = localCli; }
}
