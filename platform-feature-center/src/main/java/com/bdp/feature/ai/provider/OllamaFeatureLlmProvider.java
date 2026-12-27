package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDiscoveredModelDto;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Local loopback / allowlisted Ollama native /api/chat & /api/tags provider.
 */
@Component
public class OllamaFeatureLlmProvider implements FeatureLlmProvider {

    private static final Logger LOG = LoggerFactory.getLogger(OllamaFeatureLlmProvider.class);

    private final AiProperties properties;
    private final AiRuntimeConfigService runtimeConfigService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OllamaFeatureLlmProvider(AiProperties properties, ObjectMapper objectMapper) {
        this(properties, null, objectMapper);
    }

    @Autowired
    public OllamaFeatureLlmProvider(AiProperties properties,
                                    @Autowired(required = false) AiRuntimeConfigService runtimeConfigService,
                                    ObjectMapper objectMapper) {
        this.properties = properties;
        this.runtimeConfigService = runtimeConfigService;
        this.objectMapper = objectMapper;
        int connectSec = Math.max(2, properties.getOllama().getConnectTimeoutSeconds());
        this.httpClient = AiEndpointSecurityPolicy.buildNoRedirectClient(connectSec);
    }

    @Override
    public String providerId() {
        return "ollama";
    }

    @Override
    public String modelName() {
        return currentSettings().model();
    }

    @Override
    public boolean isLocalOnly() {
        return isLoopbackUrl(currentSettings().baseUrl());
    }

    @Override
    public LlmProviderStatus checkStatus() {
        return probeSettings(currentSettings()).status();
    }

    @Override
    public List<AiDiscoveredModelDto> listModels() {
        return probeSettings(currentSettings()).discoveredModels();
    }

    public FeatureLlmProviderRouter.ProbeOutcome probeSettings(AiRuntimeConfigService.OllamaSettings cfg) {
        long deadline = AiEndpointSecurityPolicy.computeDeadlineNanos(Math.max(4, cfg.connectTimeoutSeconds()));
        return probeSettings(cfg, deadline);
    }

    public FeatureLlmProviderRouter.ProbeOutcome probeSettings(AiRuntimeConfigService.OllamaSettings cfg,
                                                               long deadlineNanoTime) {
        String baseUrl = cfg.baseUrl();
        String model = cfg.model() == null ? "" : cfg.model().trim();
        var check = AiEndpointSecurityPolicy.validate(
                baseUrl, cfg.allowedHosts(), false, "bdp.ai.ollama.allowed-hosts");
        if (!check.allowed()) {
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, false, false, false, providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            check.reason()
                    ),
                    List.of()
            );
        }

        try {
            URI tagsUri = URI.create(AiEndpointSecurityPolicy.stripTrailingSlash(baseUrl) + "/api/tags");
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(tagsUri).GET();
            var resp = AiEndpointSecurityPolicy.sendBoundedString(httpClient, reqBuilder, deadlineNanoTime);
            if (resp.statusCode() != 200) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, false, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "Ollama /api/tags returned HTTP " + resp.statusCode()
                        ),
                        List.of()
                );
            }

            JsonNode root = objectMapper.readTree(resp.body());
            JsonNode modelsNode = root.get("models");
            if (modelsNode == null || !modelsNode.isArray()) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "Ollama /api/tags returned malformed catalog response."
                        ),
                        List.of()
                );
            }

            boolean modelValid = AiRuntimeConfigService.isValidModelIdentifier(model);
            boolean modelFound = false;
            List<AiDiscoveredModelDto> discovered = new ArrayList<>();
            for (JsonNode item : modelsNode) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                String name = strictTextOrEmpty(item, "name");
                String modelTag = strictTextOrEmpty(item, "model");
                String display = !name.isEmpty() ? name : modelTag;
                if (!AiRuntimeConfigService.isValidModelIdentifier(display)) {
                    continue;
                }
                boolean matches = modelValid
                        && (model.equals(name) || model.equals(modelTag));
                if (matches) {
                    modelFound = true;
                }
                JsonNode details = item.path("details");
                Long sizeBytes = item.hasNonNull("size") ? item.path("size").asLong() : null;
                discovered.add(new AiDiscoveredModelDto(
                        display,
                        providerId(),
                        textOrNull(details, "family"),
                        textOrNull(details, "parameter_size"),
                        textOrNull(details, "quantization_level"),
                        sizeBytes,
                        textOrNull(item, "modified_at"),
                        matches
                ));
            }

            if (!modelValid) {
                String reason = model.isEmpty()
                        ? "Ollama is reachable (" + discovered.size() + " usable models discovered); select a model to activate."
                        : "Configured Ollama model identifier contains control characters or exceeds "
                                + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH + " characters.";
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                reason
                        ),
                        discovered
                );
            }

            if (!modelFound) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "Ollama is reachable, but configured model '" + model
                                        + "' is not installed locally (discovered " + discovered.size() + " models)."
                        ),
                        discovered
                );
            }
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, true, true, check.loopback(), providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            "Ollama ready (" + model + ")"
                    ),
                    discovered
            );
        } catch (Exception ex) {
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, false, false, check.loopback(), providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            "Ollama unreachable at " + AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl)
                                    + ": " + ex.getClass().getSimpleName()
                    ),
                    List.of()
            );
        }
    }

    @Override
    public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        return chatStructuredWithSettings(currentSettings(), messages, jsonSchema);
    }

    public LlmChatResult chatStructuredWithSettings(AiRuntimeConfigService.OllamaSettings cfg,
                                                    List<LlmMessage> messages,
                                                    Map<String, Object> jsonSchema) {
        String baseUrl = cfg.baseUrl();
        String model = cfg.model() == null ? "" : cfg.model().trim();

        var check = AiEndpointSecurityPolicy.validate(
                baseUrl, cfg.allowedHosts(), false, "bdp.ai.ollama.allowed-hosts");
        if (!check.allowed()) {
            throw new LlmInvocationException(
                    "OLLAMA_HOST_NOT_ALLOWED",
                    check.reason(),
                    400,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
        if (!AiRuntimeConfigService.isValidModelIdentifier(model)) {
            throw new LlmInvocationException(
                    "AI_MODEL_INVALID",
                    "Configured Ollama model identifier must be 1.."
                            + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH + " printable characters.",
                    400,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("think", cfg.think());
        payload.put("format", jsonSchema);

        List<Map<String, String>> wireMessages = new ArrayList<>();
        for (LlmMessage msg : messages) {
            wireMessages.add(Map.of("role", msg.role(), "content", msg.content()));
        }
        payload.put("messages", wireMessages);

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", cfg.temperature());
        options.put("num_ctx", Math.max(2048, cfg.numCtx()));
        payload.put("options", options);

        int timeoutSec = Math.max(1, cfg.timeoutSeconds());
        long deadlineNanos = AiEndpointSecurityPolicy.computeDeadlineNanos(timeoutSec);
        long startMs = System.currentTimeMillis();
        try {
            String requestBody = objectMapper.writeValueAsString(payload);
            URI chatUri = URI.create(AiEndpointSecurityPolicy.stripTrailingSlash(baseUrl) + "/api/chat");
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(chatUri)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json");

            var response = AiEndpointSecurityPolicy.sendBoundedString(httpClient, reqBuilder, deadlineNanos);
            long latencyMs = System.currentTimeMillis() - startMs;

            int status = response.statusCode();
            if (status == 404) {
                throw new LlmInvocationException(
                        "LLM_MODEL_NOT_FOUND",
                        "Configured local Ollama model '" + model + "' was not found. Ensure local weights exist.",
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
            validateJsonObjectContent(content, model);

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
                    "Local Ollama timed out after " + timeoutSec + "s while running model '" + model + "'.",
                    504,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new LlmInvocationException(
                    "LLM_INTERRUPTED",
                    "Interrupted while awaiting Ollama response",
                    503,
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

    public static boolean isLoopbackUrl(String rawUrl) {
        return AiEndpointSecurityPolicy.isLoopbackUrl(rawUrl);
    }

    private AiRuntimeConfigService.OllamaSettings currentSettings() {
        if (runtimeConfigService != null) {
            return runtimeConfigService.resolveEffectiveConfig().ollama();
        }
        AiProperties.OllamaConfig ol = properties.getOllama();
        return new AiRuntimeConfigService.OllamaSettings(
                ol.getBaseUrl() == null ? "" : ol.getBaseUrl().trim(),
                ol.getModel() == null ? "" : ol.getModel().trim(),
                Math.max(1, ol.getTimeoutSeconds()),
                Math.max(2, ol.getConnectTimeoutSeconds()),
                Math.max(2048, ol.getNumCtx()),
                ol.getTemperature(),
                ol.isThink(),
                ol.getAllowedHosts() == null ? List.of() : List.copyOf(ol.getAllowedHosts())
        );
    }

    private void validateJsonObjectContent(String content, String model) {
        try {
            JsonNode parsed = objectMapper.readTree(content);
            if (!parsed.isObject()) {
                throw new IllegalArgumentException("Expected JSON object");
            }
        } catch (Exception parseEx) {
            throw new LlmInvocationException(
                    "LLM_INVALID_OUTPUT",
                    "Model returned invalid non-JSON structured output.",
                    502,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
    }

    private static String strictTextOrEmpty(JsonNode parent, String field) {
        if (parent == null || !parent.isObject()) {
            return "";
        }
        JsonNode child = parent.get(field);
        return (child != null && child.isTextual()) ? child.asText().trim() : "";
    }

    private static String textOrNull(JsonNode parent, String field) {
        if (parent == null || !parent.hasNonNull(field)) {
            return null;
        }
        String v = parent.path(field).asText("").trim();
        return v.isEmpty() ? null : v;
    }
}
