package com.bdp.feature.ai.dto;

import com.bdp.feature.dto.EnvironmentRequest;

public class AiModelConfigUpdateRequest extends EnvironmentRequest {
    private Long optVersion;
    private String provider;
    private Boolean verifyConnectivity;
    private OllamaPatch ollama;
    private OpenAiPatch openai;

    public static class OllamaPatch {
        private String baseUrl;
        private String model;
        private Integer timeoutSeconds;
        private Integer numCtx;
        private Double temperature;
        private Boolean think;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public Integer getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(Integer timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public Integer getNumCtx() { return numCtx; }
        public void setNumCtx(Integer numCtx) { this.numCtx = numCtx; }
        public Double getTemperature() { return temperature; }
        public void setTemperature(Double temperature) { this.temperature = temperature; }
        public Boolean getThink() { return think; }
        public void setThink(Boolean think) { this.think = think; }
    }

    public static class OpenAiPatch {
        private String baseUrl;
        private String model;
        private String apiKey;
        private Integer timeoutSeconds;
        private Double temperature;
        private Integer maxTokens;
        private String structuredOutputMode;

        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public Integer getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(Integer timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public Double getTemperature() { return temperature; }
        public void setTemperature(Double temperature) { this.temperature = temperature; }
        public Integer getMaxTokens() { return maxTokens; }
        public void setMaxTokens(Integer maxTokens) { this.maxTokens = maxTokens; }
        public String getStructuredOutputMode() { return structuredOutputMode; }
        public void setStructuredOutputMode(String structuredOutputMode) { this.structuredOutputMode = structuredOutputMode; }
    }

    public Long getOptVersion() { return optVersion; }
    public void setOptVersion(Long optVersion) { this.optVersion = optVersion; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public Boolean getVerifyConnectivity() { return verifyConnectivity; }
    public void setVerifyConnectivity(Boolean verifyConnectivity) { this.verifyConnectivity = verifyConnectivity; }
    public OllamaPatch getOllama() { return ollama; }
    public void setOllama(OllamaPatch ollama) { this.ollama = ollama; }
    public OpenAiPatch getOpenai() { return openai; }
    public void setOpenai(OpenAiPatch openai) { this.openai = openai; }
}
