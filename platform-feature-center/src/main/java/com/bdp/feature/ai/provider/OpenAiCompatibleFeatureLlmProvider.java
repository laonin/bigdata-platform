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
import java.util.Locale;
import java.util.Map;

/**
 * OpenAI-compatible Chat Completions (/v1/chat/completions & /v1/models) provider.
 */
@Component
public class OpenAiCompatibleFeatureLlmProvider implements FeatureLlmProvider {

    private static final Logger LOG = LoggerFactory.getLogger(OpenAiCompatibleFeatureLlmProvider.class);

    private final AiProperties properties;
    private final AiRuntimeConfigService runtimeConfigService;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleFeatureLlmProvider(AiProperties properties, ObjectMapper objectMapper) {
        this(properties, null, objectMapper);
    }

    @Autowired
    public OpenAiCompatibleFeatureLlmProvider(AiProperties properties,
                                              @Autowired(required = false) AiRuntimeConfigService runtimeConfigService,
                                              ObjectMapper objectMapper) {
        this.properties = properties;
        this.runtimeConfigService = runtimeConfigService;
        this.objectMapper = objectMapper;
        int connectSec = Math.max(2, properties.getOpenai().getConnectTimeoutSeconds());
        this.httpClient = AiEndpointSecurityPolicy.buildNoRedirectClient(connectSec);
    }

    @Override
    public String providerId() {
        return "openai-compatible";
    }

    @Override
    public String modelName() {
        return currentSettings().model();
    }

    @Override
    public boolean isLocalOnly() {
        return AiEndpointSecurityPolicy.isLoopbackUrl(currentSettings().baseUrl());
    }

    @Override
    public LlmProviderStatus checkStatus() {
        return probeSettings(currentSettings()).status();
    }

    @Override
    public List<AiDiscoveredModelDto> listModels() {
        return probeSettings(currentSettings()).discoveredModels();
    }

    public FeatureLlmProviderRouter.ProbeOutcome probeSettings(AiRuntimeConfigService.OpenAiSettings cfg) {
        return probeSettings(cfg, false);
    }

    public FeatureLlmProviderRouter.ProbeOutcome probeSettings(AiRuntimeConfigService.OpenAiSettings cfg,
                                                               boolean allowCompletionProbe) {
        int probeBudgetSec = Math.max(4, Math.min(cfg.timeoutSeconds(), Math.max(8, cfg.connectTimeoutSeconds() * 2)));
        long deadlineNanos = AiEndpointSecurityPolicy.computeDeadlineNanos(probeBudgetSec);
        return probeSettings(cfg, allowCompletionProbe, deadlineNanos);
    }

    public FeatureLlmProviderRouter.ProbeOutcome probeSettings(AiRuntimeConfigService.OpenAiSettings cfg,
                                                               boolean allowCompletionProbe,
                                                               long deadlineNanos) {
        String baseUrl = cfg.baseUrl();
        String model = cfg.model() == null ? "" : cfg.model().trim();
        var check = AiEndpointSecurityPolicy.validate(
                baseUrl, cfg.allowedHosts(), !cfg.allowInsecureHttp(), "bdp.ai.openai.allowed-hosts");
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

        boolean modelValid = AiRuntimeConfigService.isValidModelIdentifier(model);
        String apiBase = resolveApiBase(check.normalizedUri());

        try {
            URI modelsUri = URI.create(apiBase + "/models");
            HttpRequest.Builder builder = HttpRequest.newBuilder(modelsUri)
                    .GET()
                    .header("Accept", "application/json");
            if (cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
                builder.header("Authorization", "Bearer " + cfg.apiKey().trim());
            }

            var resp = AiEndpointSecurityPolicy.sendBoundedString(httpClient, builder, deadlineNanos);
            int code = resp.statusCode();
            if (code == 401 || code == 403) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "OpenAI-compatible endpoint is reachable, but authentication failed (HTTP " + code + ")."
                        ),
                        List.of()
                );
            }
            if (code == 404 || code == 405) {
                if (!modelValid) {
                    return new FeatureLlmProviderRouter.ProbeOutcome(
                            new LlmProviderStatus(
                                    true, true, false, check.loopback(), providerId(), model,
                                    AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                    model.isEmpty()
                                            ? "OpenAI-compatible model name is not configured (/models HTTP " + code + ")."
                                            : "Configured OpenAI-compatible model identifier exceeds "
                                                    + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH + " characters."
                            ),
                            List.of()
                    );
                }
                if (allowCompletionProbe) {
                    // Explicit Test/Verify: perform bounded 1-token model probe on /chat/completions
                    return verifyModelViaLightweightCompletion(
                            apiBase, baseUrl, model, check.loopback(), cfg, deadlineNanos);
                }
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "Endpoint reachable (/models unsupported HTTP " + code
                                        + "; run Test Connection to verify model '" + model + "')."
                        ),
                        List.of()
                );
            }
            if (code < 200 || code >= 300) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, false, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "OpenAI-compatible /models returned HTTP " + code
                        ),
                        List.of()
                );
            }

            final JsonNode root;
            try {
                root = objectMapper.readTree(resp.body());
            } catch (Exception malformed) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "OpenAI-compatible /models returned invalid JSON."
                        ),
                        List.of()
                );
            }

            JsonNode data = root == null || !root.isObject() ? null : root.get("data");
            if (data == null || !data.isArray()) {
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                "OpenAI-compatible /models response is missing a valid 'data' model array."
                        ),
                        List.of()
                );
            }

            List<AiDiscoveredModelDto> discovered = new ArrayList<>();
            boolean found = false;
            for (JsonNode item : data) {
                if (item == null || !item.isObject()) {
                    continue;
                }
                JsonNode idNode = item.get("id");
                if (idNode == null || !idNode.isTextual()) {
                    continue;
                }
                String id = idNode.asText().trim();
                if (!AiRuntimeConfigService.isValidModelIdentifier(id)) {
                    continue;
                }
                boolean matches = modelValid && model.equals(id);
                if (matches) {
                    found = true;
                }
                JsonNode ownedByNode = item.get("owned_by");
                String ownedBy = (ownedByNode != null && ownedByNode.isTextual()) ? ownedByNode.asText() : null;
                discovered.add(new AiDiscoveredModelDto(
                        id, providerId(), ownedBy, null, null, null, null, matches
                ));
            }

            if (!modelValid) {
                String msg = model.isEmpty()
                        ? "OpenAI-compatible endpoint reachable (" + discovered.size() + " usable models discovered); select a model."
                        : "Configured OpenAI-compatible model identifier contains control characters or exceeds "
                                + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH + " characters.";
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, false, check.loopback(), providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                msg
                        ),
                        discovered
                );
            }

            String msg = found
                    ? "OpenAI-compatible ready (" + model + ")"
                    : "Endpoint reachable (" + discovered.size() + " models listed), but '" + model + "' was not found in /models.";
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, true, found, check.loopback(), providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            msg
                    ),
                    discovered
            );
        } catch (Exception ex) {
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, false, false, check.loopback(), providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            "OpenAI-compatible endpoint unreachable at "
                                    + AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl)
                                    + ": " + ex.getClass().getSimpleName()
                    ),
                    List.of()
            );
        }
    }

    private FeatureLlmProviderRouter.ProbeOutcome verifyModelViaLightweightCompletion(
            String apiBase,
            String baseUrl,
            String model,
            boolean loopback,
            AiRuntimeConfigService.OpenAiSettings cfg,
            long deadlineNanos) {
        try {
            URI chatUri = URI.create(apiBase + "/chat/completions");
            Map<String, Object> probeBody = new LinkedHashMap<>();
            probeBody.put("model", model);
            probeBody.put("stream", false);
            probeBody.put("max_tokens", 1);
            probeBody.put("temperature", 0.0);
            probeBody.put("messages", List.of(Map.of("role", "user", "content", "ping")));

            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(chatUri)
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(probeBody), StandardCharsets.UTF_8))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json");
            if (cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + cfg.apiKey().trim());
            }

            var resp = AiEndpointSecurityPolicy.sendBoundedString(httpClient, reqBuilder, deadlineNanos);
            int code = resp.statusCode();
            if (code >= 200 && code < 300) {
                JsonNode parsed = objectMapper.readTree(resp.body());
                boolean validChoices = isStructurallyValidChatCompletion(parsed);
                return new FeatureLlmProviderRouter.ProbeOutcome(
                        new LlmProviderStatus(
                                true, true, validChoices, loopback, providerId(), model,
                                AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                                validChoices
                                        ? "OpenAI-compatible ready (" + model + "; verified via /chat/completions)"
                                        : "OpenAI-compatible /chat/completions returned malformed payload."
                        ),
                        List.of()
                );
            }
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, true, false, loopback, providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            "Endpoint reachable, but model '" + model + "' probe failed (HTTP " + code + ")."
                    ),
                    List.of()
            );
        } catch (Exception ex) {
            return new FeatureLlmProviderRouter.ProbeOutcome(
                    new LlmProviderStatus(
                            true, true, false, loopback, providerId(), model,
                            AiEndpointSecurityPolicy.sanitizeEndpoint(baseUrl),
                            "Model availability could not be verified (" + ex.getClass().getSimpleName() + ")."
                    ),
                    List.of()
            );
        }
    }

    @Override
    public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        return chatStructuredWithSettings(currentSettings(), messages, jsonSchema);
    }

    public LlmChatResult chatStructuredWithSettings(AiRuntimeConfigService.OpenAiSettings cfg,
                                                    List<LlmMessage> messages,
                                                    Map<String, Object> jsonSchema) {
        String baseUrl = cfg.baseUrl();
        String model = cfg.model() == null ? "" : cfg.model().trim();

        var check = AiEndpointSecurityPolicy.validate(
                baseUrl, cfg.allowedHosts(), !cfg.allowInsecureHttp(), "bdp.ai.openai.allowed-hosts");
        if (!check.allowed()) {
            throw new LlmInvocationException(
                    "OPENAI_HOST_NOT_ALLOWED",
                    check.reason(),
                    400,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
        if (model.isEmpty()) {
            throw new LlmInvocationException(
                    "AI_MODEL_REQUIRED",
                    "OpenAI-compatible model name is not configured.",
                    400,
                    Map.of("providerId", providerId())
            );
        }
        if (!AiRuntimeConfigService.isValidModelIdentifier(model)) {
            throw new LlmInvocationException(
                    "AI_MODEL_INVALID",
                    "Configured OpenAI-compatible model identifier must be 1.."
                            + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH + " printable characters.",
                    400,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }

        boolean preferJsonSchema = !"json_object".equalsIgnoreCase(cfg.structuredOutputMode());
        URI chatUri = URI.create(resolveApiBase(check.normalizedUri()) + "/chat/completions");

        // Single shared wall-clock deadline covering primary attempt, response body streaming, AND any fallback attempt!
        int timeoutSec = Math.max(1, cfg.timeoutSeconds());
        long sharedDeadlineNanos = AiEndpointSecurityPolicy.computeDeadlineNanos(timeoutSec);
        long startMs = System.currentTimeMillis();
        try {
            var response = sendChatCompletion(
                    chatUri, cfg, model, messages, jsonSchema, preferJsonSchema, sharedDeadlineNanos);
            if (preferJsonSchema && response.statusCode() == 400 && isRecognizedUnsupportedJsonSchemaFormat(response.body())) {
                LOG.info("OpenAI-compatible endpoint does not support json_schema response_format; retrying with json_object within shared deadline for model={}", model);
                response = sendChatCompletion(
                        chatUri, cfg, model, messages, jsonSchema, false, sharedDeadlineNanos);
            }
            long latencyMs = System.currentTimeMillis() - startMs;

            int status = response.statusCode();
            if (status == 401 || status == 403) {
                throw new LlmInvocationException(
                        "LLM_AUTH_FAILED",
                        "OpenAI-compatible endpoint rejected authentication (HTTP " + status + ").",
                        503,
                        Map.of("providerId", providerId(), "modelName", model, "httpStatus", status)
                );
            }
            if (status == 404) {
                throw new LlmInvocationException(
                        "LLM_MODEL_NOT_FOUND",
                        "Configured model '" + model + "' or chat completions path returned HTTP 404.",
                        503,
                        Map.of("providerId", providerId(), "modelName", model, "httpStatus", status)
                );
            }
            if (status < 200 || status >= 300) {
                throw new LlmInvocationException(
                        "LLM_HTTP_ERROR",
                        "OpenAI-compatible request failed (HTTP " + status + ")",
                        503,
                        Map.of("providerId", providerId(), "modelName", model, "httpStatus", status)
                );
            }

            JsonNode root = objectMapper.readTree(response.body());
            JsonNode choices = root.path("choices");
            String rawContent = (choices.isArray() && !choices.isEmpty())
                    ? choices.get(0).path("message").path("content").asText("")
                    : "";
            String cleanedContent = unwrapMarkdownJsonFence(rawContent);
            if (cleanedContent.isBlank()) {
                throw new LlmInvocationException(
                        "LLM_INVALID_OUTPUT",
                        "OpenAI-compatible model returned an empty assistant content payload.",
                        502,
                        Map.of("providerId", providerId(), "modelName", model)
                );
            }
            validateJsonObjectContent(cleanedContent, model);

            JsonNode usage = root.path("usage");
            Integer promptTokens = usage.has("prompt_tokens") ? usage.path("prompt_tokens").asInt() : null;
            Integer completionTokens = usage.has("completion_tokens") ? usage.path("completion_tokens").asInt() : null;
            LOG.info("OpenAI-compatible chat completed: model={}, latencyMs={}, promptTokens={}, completionTokens={}",
                    model, latencyMs, promptTokens, completionTokens);
            return new LlmChatResult(providerId(), model, cleanedContent, latencyMs, promptTokens, completionTokens);
        } catch (LlmInvocationException ex) {
            throw ex;
        } catch (HttpTimeoutException ex) {
            throw new LlmInvocationException(
                    "LLM_TIMEOUT",
                    "OpenAI-compatible endpoint timed out after " + timeoutSec
                            + "s while running model '" + model + "'.",
                    504,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new LlmInvocationException(
                    "LLM_INTERRUPTED",
                    "Interrupted while awaiting OpenAI-compatible response",
                    503,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        } catch (Exception ex) {
            throw new LlmInvocationException(
                    "LLM_UNREACHABLE",
                    "Failed to connect to configured OpenAI-compatible endpoint",
                    503,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
    }

    private AiEndpointSecurityPolicy.BoundedHttpResponse sendChatCompletion(
            URI chatUri,
            AiRuntimeConfigService.OpenAiSettings cfg,
            String model,
            List<LlmMessage> messages,
            Map<String, Object> jsonSchema,
            boolean useStrictJsonSchema,
            long sharedDeadlineNanos) throws Exception {
        String schemaText = objectMapper.writeValueAsString(jsonSchema);
        List<Map<String, String>> wireMessages = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            LlmMessage msg = messages.get(i);
            String content = msg.content();
            if (!useStrictJsonSchema && i == 0 && "system".equalsIgnoreCase(msg.role())) {
                content = content + "\n\n[STRICT JSON OUTPUT CONTRACT]\nYou MUST respond with a single valid JSON object matching this exact JSON Schema (no markdown fences, no extra keys):\n"
                        + schemaText;
            }
            wireMessages.add(Map.of("role", msg.role(), "content", content));
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("temperature", cfg.temperature());
        payload.put("max_tokens", Math.max(256, cfg.maxTokens()));
        payload.put("messages", wireMessages);

        if (useStrictJsonSchema) {
            Map<String, Object> jsonSchemaSpec = new LinkedHashMap<>();
            jsonSchemaSpec.put("name", "bdp_feature_dialogue_response");
            jsonSchemaSpec.put("strict", true);
            jsonSchemaSpec.put("schema", jsonSchema);
            payload.put("response_format", Map.of("type", "json_schema", "json_schema", jsonSchemaSpec));
        } else {
            payload.put("response_format", Map.of("type", "json_object"));
        }

        String requestBody = objectMapper.writeValueAsString(payload);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(chatUri)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json");
        if (cfg.apiKey() != null && !cfg.apiKey().isBlank()) {
            reqBuilder.header("Authorization", "Bearer " + cfg.apiKey().trim());
        }
        return AiEndpointSecurityPolicy.sendBoundedString(httpClient, reqBuilder, sharedDeadlineNanos);
    }

    /**
     * Preserves raw percent-encoded path segments from {@link URI#getRawPath()} so valid encoded
     * gateway path segments never change meaning or produce an invalid URI.
     */
    public static String resolveApiBase(URI validatedUri) {
        String rawPath = validatedUri.getRawPath() == null
                ? ""
                : AiEndpointSecurityPolicy.stripTrailingSlash(validatedUri.getRawPath());
        int port = validatedUri.getPort();
        String authority = validatedUri.getScheme().toLowerCase(Locale.ROOT) + "://"
                + validatedUri.getHost() + (port > 0 ? ":" + port : "");
        if (rawPath.isEmpty()) {
            return authority + "/v1";
        }
        if (rawPath.endsWith("/chat/completions")) {
            String stripped = rawPath.substring(0, rawPath.length() - "/chat/completions".length());
            return authority + (stripped.isEmpty() ? "/v1" : stripped);
        }
        return authority + rawPath;
    }

    static String unwrapMarkdownJsonFence(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return trimmed;
    }

    static boolean isStructurallyValidChatCompletion(JsonNode parsed) {
        if (parsed == null || !parsed.isObject()) {
            return false;
        }
        JsonNode choices = parsed.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            return false;
        }
        JsonNode first = choices.get(0);
        if (first == null || !first.isObject()) {
            return false;
        }
        JsonNode message = first.get("message");
        if (message != null) {
            if (!message.isObject()) {
                return false;
            }
            JsonNode role = message.get("role");
            if (role == null || !role.isTextual() || !"assistant".equals(role.asText())) {
                return false;
            }
            boolean hasValidPayload = false;
            if (message.has("content") && !message.get("content").isNull()) {
                JsonNode content = message.get("content");
                if (content.isTextual()) {
                    hasValidPayload = true;
                } else if (content.isArray() && !content.isEmpty()) {
                    boolean allBlocksObjects = true;
                    for (JsonNode block : content) {
                        if (block == null || !block.isObject()) {
                            allBlocksObjects = false;
                            break;
                        }
                    }
                    if (!allBlocksObjects) {
                        return false;
                    }
                    hasValidPayload = true;
                } else {
                    // Reject non-textual / non-block-array content such as {"content":{}} or numbers
                    return false;
                }
            }
            if (message.has("tool_calls") && !message.get("tool_calls").isNull()) {
                JsonNode toolCalls = message.get("tool_calls");
                if (!toolCalls.isArray()) {
                    return false;
                }
                if (!toolCalls.isEmpty()) {
                    for (JsonNode tc : toolCalls) {
                        if (tc == null || !tc.isObject()) {
                            return false;
                        }
                    }
                    hasValidPayload = true;
                }
            }
            if (message.has("refusal") && !message.get("refusal").isNull()) {
                JsonNode refusal = message.get("refusal");
                if (!refusal.isTextual()) {
                    return false;
                }
                if (!refusal.asText().isBlank()) {
                    hasValidPayload = true;
                }
            }
            return hasValidPayload;
        }
        return false;
    }

    private static final String OPT_QUOTE = "['\"`]?";
    private static final String TARGET_QUALIFIER =
            "(?:\\s+(?:by|for|on|with|in)\\s+(?:this\\s+|the\\s+)?(?:model|endpoint|provider|api|server|engine|deployment)(?:\\s+[a-z0-9_./:-]+)?"
            + "|\\s+by\\s+[a-z0-9_./:-]+)?";
    private static final String ALLOWED_LEGACY_FORMAT_TOKEN = OPT_QUOTE + "(?:text|json_object)" + OPT_QUOTE;
    private static final String ALLOWED_LEGACY_FORMAT_LIST =
            "[\\[(]?\\s*" + ALLOWED_LEGACY_FORMAT_TOKEN
            + "(?:\\s*(?:,\\s*(?:or\\s+|and\\s+)?|/|(?:\\bor\\b|\\band\\b))\\s*" + ALLOWED_LEGACY_FORMAT_TOKEN + ")+"
            + "\\s*[\\])]?";
    private static final String TRAILING_REMEDIATION_HINT =
            "(?:\\s*[.;,]\\s*(?:please\\s+)?use\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN
            + "(?:\\s+(?:or|and)\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN + ")?"
            + "(?:\\s+instead)?)?";
    private static final String PREFIX_ANCHOR =
            "^\\s*(?:(?:(?:http\\s+)?400\\s+)?(?:bad\\s+request|invalid\\s+(?:request(?:\\s+error)?|parameter|value|argument|input|format)|unsupported\\s+(?:parameter|value|format)|validation\\s+error|error)\\s*[:;,-]\\s*)?";
    private static final String CLAUSE_END = TRAILING_REMEDIATION_HINT + "\\s*[.!?)\\]]*\\s*$";

    private static final java.util.regex.Pattern ALLOWED_RESPONSE_FORMAT_PARAM_PATTERN =
            java.util.regex.Pattern.compile(
                    "^(?:body\\.)?response_format(?:\\.type|\\[\\s*['\"`]?type['\"`]?\\s*\\])?$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern NESTED_JSON_SCHEMA_PATH_PATTERN =
            java.util.regex.Pattern.compile(
                    "json_schema(?:\\.[a-z0-9_$]|\\[)|response_format\\s*\\[\\s*['\"`]?json_schema",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern PARAM_SCOPED_LEGACY_FORMAT_PATTERN =
            java.util.regex.Pattern.compile(
                    PREFIX_ANCHOR + "(?:"
                    + "expected\\s+" + ALLOWED_LEGACY_FORMAT_LIST
                    + "|must\\s+be(?:\\s+one\\s+of)?\\s*:?\\s*" + ALLOWED_LEGACY_FORMAT_LIST
                    + "|only\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN
                        + "(?:\\s+(?:or|and)\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN + ")?"
                        + "\\s+(?:is|are)\\s+supported" + TARGET_QUALIFIER
                    + ")" + CLAUSE_END,
                    java.util.regex.Pattern.CASE_INSENSITIVE
            );

    private static final java.util.regex.Pattern UNSUPPORTED_JSON_SCHEMA_FORMAT_PATTERN =
            java.util.regex.Pattern.compile(
                    PREFIX_ANCHOR + "(?:"
                    + "(?:" + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE
                        + "\\s+(?:type\\s+|of\\s+type\\s+)?" + OPT_QUOTE + "json_schema" + OPT_QUOTE
                        + "\\s+is\\s+not\\s+(?:supported|implemented|available)" + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + "|(?:" + OPT_QUOTE + "json_schema" + OPT_QUOTE
                        + "\\s+(?:" + OPT_QUOTE + "response_format" + OPT_QUOTE + "\\s+)?is\\s+not\\s+(?:supported|implemented|available)"
                        + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + "|(?:type\\s+" + OPT_QUOTE + "json_schema" + OPT_QUOTE
                        + "\\s+is\\s+not\\s+(?:supported|implemented|available)"
                        + "(?:\\s+for\\s+" + OPT_QUOTE + "response_format" + OPT_QUOTE + ")?"
                        + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + "|(?:(?:this\\s+|the\\s+)?(?:model|endpoint|provider|api|server|engine|deployment)\\s+"
                        + "(?:['\"`]?[a-z0-9_./:-]+['\"`]?\\s+)?(?:does\\s+not|doesn't)\\s+support\\s+"
                        + "(?:" + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE + "\\s+(?:type\\s+|of\\s+type\\s+)?)?"
                        + OPT_QUOTE + "json_schema" + OPT_QUOTE
                        + "(?:\\s+" + OPT_QUOTE + "response_format" + OPT_QUOTE + ")?" + CLAUSE_END + ")"
                    + "|(?:" + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE
                        + "\\s+(?:is\\s+not\\s+(?:supported|implemented|available)|not\\s+supported)"
                        + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + "|(?:" + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE
                        + "\\s+must\\s+be(?:\\s+one\\s+of)?\\s*:?\\s*" + ALLOWED_LEGACY_FORMAT_LIST + CLAUSE_END + ")"
                    + "|(?:(?:unknown|unrecognized|invalid|unsupported)\\s+"
                        + "(?:" + OPT_QUOTE + "response_format" + OPT_QUOTE + "\\s+type|" + OPT_QUOTE + "response_format\\.type" + OPT_QUOTE + ")"
                        + "(?:\\s*[:=]?\\s*" + OPT_QUOTE + "json_schema" + OPT_QUOTE + ")?"
                        + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + "|(?:(?:(?:invalid|unsupported|unknown|unrecognized|bad)\\s+(?:(?:parameter|value|type|format)\\s+)?(?:for\\s+|of\\s+)?)?"
                        + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE
                        + "\\s*[:;,-]\\s*expected\\s+" + ALLOWED_LEGACY_FORMAT_LIST + CLAUSE_END + ")"
                    + "|(?:only\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN
                        + "(?:\\s+(?:or|and)\\s+" + ALLOWED_LEGACY_FORMAT_TOKEN + ")?"
                        + "(?:\\s+" + OPT_QUOTE + "response_format" + OPT_QUOTE + "(?:\\s+types?)?\\s+(?:is|are)\\s+supported"
                        + "|\\s+(?:is|are)\\s+supported\\s+for\\s+" + OPT_QUOTE + "response_format(?:\\.type)?" + OPT_QUOTE + ")"
                        + TARGET_QUALIFIER + CLAUSE_END + ")"
                    + ")",
                    java.util.regex.Pattern.CASE_INSENSITIVE
            );

    private static final com.fasterxml.jackson.databind.ObjectMapper STRICT_ERROR_MAPPER =
            new ObjectMapper()
                    .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private static final java.util.regex.Pattern GENERIC_HTTP_400_LABEL_PATTERN =
            java.util.regex.Pattern.compile(
                    "^\\s*(?:(?:http\\s+)?(?:400|422)\\s+)?(?:bad\\s+request|invalid[_\\s]+request(?:[_\\s]+error)?|invalid[_\\s]+parameter|validation[_\\s]+error|error)\\s*[.!]?\\s*$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    private static final java.util.regex.Pattern ALLOWED_ERROR_CODE_OR_TYPE_PATTERN =
            java.util.regex.Pattern.compile(
                    "^(?:400|http_400|bad_request(?:_error)?|invalid_request(?:_error)?|invalid_(?:parameter(?:_error|_value)?|value|argument|type|response_format)|unsupported_(?:parameter|value|type|format|response_format|json_schema)|(?:json_schema|response_format)_not_supported)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * Parses the HTTP 400 error envelope and matches ONLY clause-anchored canonical
     * "response_format type json_schema is unsupported" gateway responses, explicitly rejecting
     * schema-definition, constraint, keyword, and conflicting envelope errors.
     */
    public static boolean isRecognizedUnsupportedJsonSchemaFormat(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String trimmedBody = body.trim();
        List<String> candidateMessages = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean hasValidatedFormatParam =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        boolean looksLikeJson = trimmedBody.startsWith("{")
                || trimmedBody.startsWith("[");
        try {
            JsonNode root = STRICT_ERROR_MAPPER.readTree(trimmedBody);
            if (root == null) {
                return false;
            }
            if (root.isTextual()) {
                String text = root.asText().trim().toLowerCase(Locale.ROOT);
                if (text.isEmpty()) {
                    return false;
                }
                candidateMessages.add(text);
            } else if (root.isObject()) {
                if (!validateEnvelopeCodeAndType(root) || !validateEnvelopeParam(root, hasValidatedFormatParam)) {
                    return false;
                }
                if (!collectTextualEnvelopeField(root, "message", candidateMessages)
                        || !collectTextualEnvelopeField(root, "detail", candidateMessages)) {
                    return false;
                }
                if (root.has("error") && !root.get("error").isNull()) {
                    JsonNode err = root.get("error");
                    if (err.isObject()) {
                        if (!validateEnvelopeCodeAndType(err) || !validateEnvelopeParam(err, hasValidatedFormatParam)) {
                            return false;
                        }
                        int beforeErrMsgs = candidateMessages.size();
                        if (!collectTextualEnvelopeField(err, "message", candidateMessages)
                                || !collectTextualEnvelopeField(err, "detail", candidateMessages)) {
                            return false;
                        }
                        if (candidateMessages.size() == beforeErrMsgs) {
                            return false;
                        }
                    } else if (err.isTextual()) {
                        String errText = err.asText().trim().toLowerCase(Locale.ROOT);
                        if (!errText.isEmpty()) {
                            candidateMessages.add(errText);
                        }
                    } else {
                        return false;
                    }
                }
                if (candidateMessages.isEmpty()) {
                    return false;
                }
            } else {
                return false;
            }
        } catch (Exception ex) {
            if (looksLikeJson) {
                return false;
            }
            candidateMessages.add(trimmedBody.toLowerCase(Locale.ROOT));
        }

        for (String msg : candidateMessages) {
            if (hasDisqualifyingSchemaMarker(msg)) {
                return false;
            }
        }

        boolean matchedAtLeastOne = false;
        for (String msg : candidateMessages) {
            boolean matchesUnsupportedFormat = UNSUPPORTED_JSON_SCHEMA_FORMAT_PATTERN.matcher(msg).find()
                    || (hasValidatedFormatParam.get() && PARAM_SCOPED_LEGACY_FORMAT_PATTERN.matcher(msg).find());
            if (matchesUnsupportedFormat) {
                matchedAtLeastOne = true;
            } else if (!GENERIC_HTTP_400_LABEL_PATTERN.matcher(msg).matches()) {
                return false;
            }
        }
        return matchedAtLeastOne;
    }

    private static boolean validateEnvelopeCodeAndType(JsonNode obj) {
        for (String listField : List.of("errors", "details", "violations", "causes", "loc")) {
            if (obj.has(listField) && !obj.get(listField).isNull()) {
                return false;
            }
        }
        for (String field : List.of("code", "type")) {
            if (obj.has(field) && !obj.get(field).isNull()) {
                JsonNode node = obj.get(field);
                if ("code".equals(field) && node.isIntegralNumber()) {
                    if (!node.canConvertToInt() || node.intValue() != 400) {
                        return false;
                    }
                    continue;
                }
                if (!node.isTextual()) {
                    return false;
                }
                String val = node.asText().trim().toLowerCase(Locale.ROOT);
                if (!val.isEmpty() && !ALLOWED_ERROR_CODE_OR_TYPE_PATTERN.matcher(val).matches()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean validateEnvelopeParam(
            JsonNode obj,
            java.util.concurrent.atomic.AtomicBoolean hasValidatedFormatParam) {
        for (String paramField : List.of("param", "field", "path", "pointer", "target")) {
            if (obj.has(paramField) && !obj.get(paramField).isNull()) {
                JsonNode node = obj.get(paramField);
                if (!node.isTextual()) {
                    return false;
                }
                String paramLower = node.asText().trim().toLowerCase(Locale.ROOT);
                if (!paramLower.isEmpty()) {
                    if (!ALLOWED_RESPONSE_FORMAT_PARAM_PATTERN.matcher(paramLower).matches()) {
                        return false;
                    }
                    hasValidatedFormatParam.set(true);
                }
            }
        }
        return true;
    }

    private static boolean collectTextualEnvelopeField(
            JsonNode obj,
            String field,
            List<String> sink) {
        if (obj.has(field) && !obj.get(field).isNull()) {
            JsonNode node = obj.get(field);
            if (!node.isTextual()) {
                return false;
            }
            String text = node.asText().trim().toLowerCase(Locale.ROOT);
            if (!text.isEmpty()) {
                sink.add(text);
            }
        }
        return true;
    }

    private static boolean hasDisqualifyingSchemaMarker(String messageLower) {
        String withoutJsonSchemaToken = messageLower.replace("json_schema", "");
        if (withoutJsonSchemaToken.contains("schema")) {
            return true;
        }
        if (NESTED_JSON_SCHEMA_PATH_PATTERN.matcher(messageLower).find()) {
            return true;
        }
        for (String schemaValidationMarker : List.of(
                "in json_schema",
                "in 'json_schema'",
                "in \"json_schema\"",
                "within json_schema",
                "inside json_schema",
                "under json_schema",
                "default value",
                "constraint",
                "keyword",
                "properties",
                "property",
                "strict",
                "enum",
                "patternproperties",
                "additionalproperties",
                "minlength",
                "maxlength",
                "minitems",
                "maxitems",
                "uniqueitems",
                "prefixitems",
                "multipleof",
                "missing required",
                "oneof",
                "anyof",
                "allof",
                "response_format.json_schema",
                "draft-07",
                "$ref",
                "$defs")) {
            if (messageLower.contains(schemaValidationMarker)) {
                return true;
            }
        }
        return false;
    }

    private void validateJsonObjectContent(String content, String model) {
        try {
            JsonNode parsed = objectMapper.readTree(content);
            if (!parsed.isObject()) {
                throw new IllegalArgumentException("Expected JSON object");
            }
        } catch (Exception ex) {
            throw new LlmInvocationException(
                    "LLM_INVALID_OUTPUT",
                    "OpenAI-compatible model returned invalid non-JSON structured output.",
                    502,
                    Map.of("providerId", providerId(), "modelName", model)
            );
        }
    }

    private AiRuntimeConfigService.OpenAiSettings currentSettings() {
        if (runtimeConfigService != null) {
            return runtimeConfigService.resolveEffectiveConfig().openai();
        }
        AiProperties.OpenAiConfig oa = properties.getOpenai();
        return new AiRuntimeConfigService.OpenAiSettings(
                oa.getBaseUrl() == null ? "" : oa.getBaseUrl().trim(),
                oa.getModel() == null ? "" : oa.getModel().trim(),
                oa.getApiKey() == null ? "" : oa.getApiKey().trim(),
                Math.max(1, oa.getTimeoutSeconds()),
                Math.max(2, oa.getConnectTimeoutSeconds()),
                oa.getTemperature(),
                Math.max(256, oa.getMaxTokens()),
                oa.getStructuredOutputMode() == null ? "json_schema" : oa.getStructuredOutputMode().trim(),
                oa.isAllowInsecureHttp(),
                oa.getAllowedHosts() == null ? List.of() : List.copyOf(oa.getAllowedHosts())
        );
    }
}
