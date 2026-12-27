package com.bdp.feature.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Server-side configuration for AI feature dialogue & pluggable LLM providers.
 * Supports local loopback Ollama ("ollama"), OpenAI-compatible endpoints ("openai-compatible"),
 * and explicit disablement ("disabled"), with server-enforced host allowlists.
 */
@Component
@ConfigurationProperties(prefix = "bdp.ai")
public class AiProperties {

    /**
     * Active default provider selector: "ollama" | "openai-compatible" | "disabled".
     * Can be overridden at runtime per environment via ADMIN configuration persisted in bdp_system_state.
     */
    private String provider = "ollama";

    private OllamaConfig ollama = new OllamaConfig();
    private OpenAiConfig openai = new OpenAiConfig();
    private SessionConfig session = new SessionConfig();
    private SkillConfig skill = new SkillConfig();
    private OwnerConfig owner = new OwnerConfig();

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public OllamaConfig getOllama() { return ollama; }
    public void setOllama(OllamaConfig ollama) { this.ollama = ollama; }
    public OpenAiConfig getOpenai() { return openai; }
    public void setOpenai(OpenAiConfig openai) { this.openai = openai; }
    public SessionConfig getSession() { return session; }
    public void setSession(SessionConfig session) { this.session = session; }
    public SkillConfig getSkill() { return skill; }
    public void setSkill(SkillConfig skill) { this.skill = skill; }
    public OwnerConfig getOwner() { return owner; }
    public void setOwner(OwnerConfig owner) { this.owner = owner; }

    public static class OllamaConfig {
        private List<String> allowedHosts = new ArrayList<>();
        private String baseUrl = "";
        private String model = "qwen3.5:9b";
        private int timeoutSeconds = 180;
        private int connectTimeoutSeconds = 5;
        private int numCtx = 8192;
        private double temperature = 0.0;
        private boolean think = false;

        public List<String> getAllowedHosts() { return allowedHosts; }
        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts == null ? new ArrayList<>() : allowedHosts;
        }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
        public void setConnectTimeoutSeconds(int connectTimeoutSeconds) { this.connectTimeoutSeconds = connectTimeoutSeconds; }
        public int getNumCtx() { return numCtx; }
        public void setNumCtx(int numCtx) { this.numCtx = numCtx; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public boolean isThink() { return think; }
        public void setThink(boolean think) { this.think = think; }
    }

    public static class OpenAiConfig {
        private List<String> allowedHosts = new ArrayList<>();
        private boolean allowInsecureHttp = false;
        private String baseUrl = "";
        private String apiKey = "";
        private String model = "";
        private int timeoutSeconds = 60;
        private int connectTimeoutSeconds = 5;
        private double temperature = 0.0;
        private int maxTokens = 2048;
        private String structuredOutputMode = "json_schema";

        public List<String> getAllowedHosts() { return allowedHosts; }
        public void setAllowedHosts(List<String> allowedHosts) {
            this.allowedHosts = allowedHosts == null ? new ArrayList<>() : allowedHosts;
        }
        public boolean isAllowInsecureHttp() { return allowInsecureHttp; }
        public void setAllowInsecureHttp(boolean allowInsecureHttp) { this.allowInsecureHttp = allowInsecureHttp; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getModel() { return model; }
        public void setModel(String model) { this.model = model; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
        public void setConnectTimeoutSeconds(int connectTimeoutSeconds) { this.connectTimeoutSeconds = connectTimeoutSeconds; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public int getMaxTokens() { return maxTokens; }
        public void setMaxTokens(int maxTokens) { this.maxTokens = maxTokens; }
        public String getStructuredOutputMode() { return structuredOutputMode; }
        public void setStructuredOutputMode(String structuredOutputMode) { this.structuredOutputMode = structuredOutputMode; }
    }

    public static class SessionConfig {
        private int maxTurns = 0;
        private int contextWindowTurns = 6;
        private int maxSessions = 200;
        private int ttlMinutes = 60;
        private int maxMessageLength = 1500;

        public int getMaxTurns() { return maxTurns; }
        public void setMaxTurns(int maxTurns) { this.maxTurns = maxTurns; }
        public int getContextWindowTurns() { return contextWindowTurns; }
        public void setContextWindowTurns(int contextWindowTurns) { this.contextWindowTurns = contextWindowTurns; }
        public int getMaxSessions() { return maxSessions; }
        public void setMaxSessions(int maxSessions) { this.maxSessions = maxSessions; }
        public int getTtlMinutes() { return ttlMinutes; }
        public void setTtlMinutes(int ttlMinutes) { this.ttlMinutes = ttlMinutes; }
        public int getMaxMessageLength() { return maxMessageLength; }
        public void setMaxMessageLength(int maxMessageLength) { this.maxMessageLength = maxMessageLength; }
    }

    public static class OwnerConfig {
        private String cookieName = "BDP_AI_OWNER";
        private long cookieMaxAgeSeconds = 31536000L;
        private boolean trustTailscaleHeader = false;

        public String getCookieName() { return cookieName; }
        public void setCookieName(String cookieName) { this.cookieName = cookieName; }
        public long getCookieMaxAgeSeconds() { return cookieMaxAgeSeconds; }
        public void setCookieMaxAgeSeconds(long cookieMaxAgeSeconds) { this.cookieMaxAgeSeconds = cookieMaxAgeSeconds; }
        public boolean isTrustTailscaleHeader() { return trustTailscaleHeader; }
        public void setTrustTailscaleHeader(boolean trustTailscaleHeader) { this.trustTailscaleHeader = trustTailscaleHeader; }
    }

    public static class SkillConfig {
        private String resourcePath = "classpath:skills/bdp-feature-dev-skill-v1.1.json";

        public String getResourcePath() { return resourcePath; }
        public void setResourcePath(String resourcePath) { this.resourcePath = resourcePath; }
    }
}
