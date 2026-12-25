package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.config.AiProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * Local loopback Ollama native /api/chat provider.
 *
 * Security & Privacy Guarantees:
 * - Requires an explicitly configured host allowlist.
 * - Uses native POST /api/chat with stream=false, think=false, structured JSON schema format, bounded num_ctx & timeout.
 * - Never reads external API keys, never calls /api/pull to download models, never logs raw business data or secrets.
 * - Never falls back silently to rule templates on error.
 */
@Component
public class OllamaFeatureLlmProvider implements FeatureLlmProvider {

    private static final Logger LOG = LoggerFactory.getLogger(OllamaFeatureLlmProvider.class);

    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OllamaFeatureLlmProvider(AiProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int connectSec = Math.max(2, properties.getOllama().getConnectTimeoutSeconds());
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(connectSec))
                .build();
    }

    @Override
    public String providerId() {
        return "ollama";
    }

    @Override
    public String modelName() {
        return properties.getOllama().getModel();
    }

    @Override
    public boolean isLocalOnly() {
        return isLoopbackUrl(properties.getOllama().getBaseUrl());
    }

    @Override
    public LlmProviderStatus checkStatus() {
        String baseUrl = properties.getOllama().getBaseUrl();
        String model = properties.getOllama().getModel();
        if (!isAllowedUrl(baseUrl)) {
            return new LlmProviderStatus(
                    true,
                    false,
                    false,
                    false,
                    providerId(),
                    model,
                    sanitizeEndpoint(baseUrl),
                    "Ollama endpoint host is not in bdp.ai.ollama.allowed-hosts."
            );
        }

        try {
            URI tagsUri = URI.create(stripTrailingSlash(baseUrl) + "/api/tags");
            HttpRequest req = HttpRequest.newBuilder(tagsUri)
                    .GET()
                    .timeout(Duration.ofSeconds(Math.max(3, properties.getOllama().getConnectTimeoutSeconds())))
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() != 200) {
                return new LlmProviderStatus(
                        true, false, false, isLocalOnly(), providerId(), model, sanitizeEndpoint(baseUrl),
                        "Local Ollama /api/tags returned HTTP " + resp.statusCode()
                );
            }

            JsonNode root = objectMapper.readTree(resp.body());
            boolean modelFound = false;
            JsonNode modelsNode = root.path("models");
            if (modelsNode.isArray()) {
                for (JsonNode item : modelsNode) {
                    String name = item.path("name").asText("");
                    String modelTag = item.path("model").asText("");
                    if (model.equalsIgnoreCase(name) || model.equalsIgnoreCase(modelTag)) {
                        modelFound = true;
                        break;
                    }
                }
            }

            if (!modelFound) {
                return new LlmProviderStatus(
                        true, true, false, isLocalOnly(), providerId(), model, sanitizeEndpoint(baseUrl),
                        "Local Ollama is reachable, but configured model '" + model + "' is not installed locally (auto-download is disabled)."
                );
            }
            return new LlmProviderStatus(
                    true, true, true, isLocalOnly(), providerId(), model, sanitizeEndpoint(baseUrl),
                    "Local Ollama ready (" + model + ")"
            );
        } catch (Exception ex) {
            return new LlmProviderStatus(
                    true, false, false, isLocalOnly(), providerId(), model, sanitizeEndpoint(baseUrl),
                    "Local Ollama unreachable at " + sanitizeEndpoint(baseUrl) + ": " + ex.getClass().getSimpleName()
            );
        }
    }

    @Override
    public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        AiProperties.OllamaConfig cfg = properties.getOllama();
        String baseUrl = cfg.getBaseUrl();
        String model = cfg.getModel();

        if (!isAllowedUrl(baseUrl)) {
            throw new LlmInvocationException(
                    "OLLAMA_HOST_NOT_ALLOWED",
                    "Configured Ollama endpoint host is not in the allowed hosts list.",
                    400,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("think", cfg.isThink());
        payload.put("format", jsonSchema);

        List<Map<String, String>> wireMessages = new ArrayList<>();
        for (LlmMessage msg : messages) {
            wireMessages.add(Map.of("role", msg.role(), "content", msg.content()));
        }
        payload.put("messages", wireMessages);

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", cfg.getTemperature());
        options.put("num_ctx", Math.max(2048, cfg.getNumCtx()));
        payload.put("options", options);

        long startMs = System.currentTimeMillis();
        try {
            String requestBody = objectMapper.writeValueAsString(payload);
            URI chatUri = URI.create(stripTrailingSlash(baseUrl) + "/api/chat");
            HttpRequest httpRequest = HttpRequest.newBuilder(chatUri)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(Math.max(5, cfg.getTimeoutSeconds())))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long latencyMs = System.currentTimeMillis() - startMs;

            int status = response.statusCode();
            if (status == 404) {
                throw new LlmInvocationException(
                        "LLM_MODEL_NOT_FOUND",
                        "Configured local Ollama model '" + model + "' was not found. Ensure local weights exist (auto-download is disabled).",
                        503,
                        Map.of("providerId", providerId(), "modelName", model, "httpStatus", status)
                );
            }
            if (status < 200 || status >= 300) {
                throw new LlmInvocationException(
                        "LLM_HTTP_ERROR",
                        "Ollama request failed (HTTP " + status + ")",
                        503,
                        Map.of("providerId", providerId(), "modelName", model, "httpStatus", status)
                );
            }

            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("message").path("content").asText("");
            if (content.isBlank()) {
                throw new LlmInvocationException(
                        "LLM_INVALID_OUTPUT",
                        "Local Ollama returned an empty assistant content payload.",
                        502,
                        Map.of("providerId", providerId(), "modelName", model)
                );
            }
            // Validate JSON parseability right at provider boundary
            try {
                JsonNode parsedContent = objectMapper.readTree(content);
                if (!parsedContent.isObject()) {
                    throw new IllegalArgumentException("Expected JSON object");
                }
            } catch (Exception parseEx) {
                throw new LlmInvocationException(
                        "LLM_INVALID_OUTPUT",
                        "Local model returned invalid non-JSON structured output.",
                        502,
                        Map.of("providerId", providerId(), "modelName", model)
                );
            }

            Integer promptTokens = root.has("prompt_eval_count") ? root.path("prompt_eval_count").asInt() : null;
            Integer completionTokens = root.has("eval_count") ? root.path("eval_count").asInt() : null;
            LOG.info("Local Ollama chat completed: model={}, latencyMs={}, promptTokens={}, completionTokens={}",
                    model, latencyMs, promptTokens, completionTokens);
            return new LlmChatResult(providerId(), model, content, latencyMs, promptTokens, completionTokens);
        } catch (LlmInvocationException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new LlmInvocationException(
                    "LLM_TIMEOUT",
                    "Local Ollama timed out after " + cfg.getTimeoutSeconds() + "s while running model '" + model + "'.",
                    504,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        } catch (Exception ex) {
            throw new LlmInvocationException(
                    "LLM_UNREACHABLE",
                    "Failed to connect to configured Ollama endpoint",
                    503,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
    }

    private boolean isAllowedUrl(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl);
            return Set.of("http", "https").contains(uri.getScheme()) && uri.getUserInfo() == null
                    && uri.getHost() != null && properties.getOllama().getAllowedHosts().stream()
                    .anyMatch(h -> h.trim().equalsIgnoreCase(uri.getHost()));
        } catch (Exception ex) { return false; }
    }

    public static boolean isLoopbackUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return false;
            }
            if (host == null) {
                return false;
            }
            return "localhost".equalsIgnoreCase(host) || (host.matches("[0-9.]+") || host.startsWith("["))
                    && java.net.InetAddress.getByName(host).isLoopbackAddress();
        } catch (Exception ex) {
            return false;
        }
    }

    private String sanitizeEndpoint(String rawUrl) {
        try {
            URI uri = URI.create(rawUrl.trim());
            int port = uri.getPort();
            return uri.getScheme() + "://" + uri.getHost() + (port > 0 ? ":" + port : "");
        } catch (Exception ex) {
            return "invalid-url";
        }
    }

    private String stripTrailingSlash(String url) {
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

}
