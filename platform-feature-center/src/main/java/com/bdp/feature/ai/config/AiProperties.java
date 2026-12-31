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
    private LocalCliConfig localCli = new LocalCliConfig();
    private SessionConfig session = new SessionConfig();
    private SkillConfig skill = new SkillConfig();
    private OwnerConfig owner = new OwnerConfig();

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public OllamaConfig getOllama() { return ollama; }
    public void setOllama(OllamaConfig ollama) { this.ollama = ollama; }
    public OpenAiConfig getOpenai() { return openai; }
    public void setOpenai(OpenAiConfig openai) { this.openai = openai; }
    public LocalCliConfig getLocalCli() { return localCli; }
    public void setLocalCli(LocalCliConfig localCli) { this.localCli = localCli == null ? new LocalCliConfig() : localCli; }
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
        private String resourcePath = "classpath:skills/bdp-feature-dev-skill-v1.2.json";

        public String getResourcePath() { return resourcePath; }
        public void setResourcePath(String resourcePath) { this.resourcePath = resourcePath; }
    }

    /**
     * Machine-level capability gate for controlled local CLI providers ({@code agy}, {@code codex-cli}, {@code claude-cli}).
     * Disabled by default ({@code enabled = false}). Never exposes user-editable executable paths.
     */
    public static class LocalCliConfig {
        private boolean enabled = false;
        private int timeoutSeconds = 75;
        private int maxConcurrency = 2;
        private boolean agyEnabled = true;
        private boolean codexEnabled = true;
        private boolean claudeEnabled = true;
        private String agyModel = "gemini-4-neon-medium";
        private String codexModel = "codex-cli";
        private String claudeModel = "claude-cli";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public int getMaxConcurrency() { return maxConcurrency; }
        public void setMaxConcurrency(int maxConcurrency) { this.maxConcurrency = maxConcurrency; }
        public boolean isAgyEnabled() { return agyEnabled; }
        public void setAgyEnabled(boolean agyEnabled) { this.agyEnabled = agyEnabled; }
        public boolean isCodexEnabled() { return codexEnabled; }
        public void setCodexEnabled(boolean codexEnabled) { this.codexEnabled = codexEnabled; }
        public boolean isClaudeEnabled() { return claudeEnabled; }
        public void setClaudeEnabled(boolean claudeEnabled) { this.claudeEnabled = claudeEnabled; }
        public String getAgyModel() { return agyModel; }
        public void setAgyModel(String agyModel) { this.agyModel = agyModel; }
        public String getCodexModel() { return codexModel; }
        public void setCodexModel(String codexModel) { this.codexModel = codexModel; }
        public String getClaudeModel() { return claudeModel; }
        public void setClaudeModel(String claudeModel) { this.claudeModel = claudeModel; }
    }
}
