package com.bdp.feature.ai.provider;

import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.feature.ai.cli.AssistantRoute;
import com.bdp.feature.ai.cli.LocalCliAssistantExecutor;
import com.bdp.feature.ai.cli.LocalCliBinaryDiscovery;
import com.bdp.feature.ai.cli.LocalProviderPolicy;
import com.bdp.feature.ai.dto.AiDiscoveredModelDto;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Controlled local CLI implementation of {@link FeatureLlmProvider} for {@code agy}, {@code codex-cli}, and {@code claude-cli}.
 *
 * Honest classification:
 * - {@link #isLocalOnly()} is ALWAYS {@code false} (classified as {@code Destination.MAY_LEAVE}) because
 *   although invoked via a local CLI binary, prompts are processed by cloud-hosted models.
 * - Never falls back to Ollama or OpenAI on failure or timeout.
 * - Never places prompts on command-line argv (always stdin via {@link com.bdp.feature.ai.cli.LocalCliTransport}).
 */
public class LocalCliFeatureLlmProvider implements FeatureLlmProvider {

    private final String providerId;
    private final LocalCliAssistantExecutor executor;
    private final ObjectMapper objectMapper;

    public LocalCliFeatureLlmProvider(String providerId,
                                      LocalCliAssistantExecutor executor,
                                      ObjectMapper objectMapper) {
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null || LocalProviderPolicy.PROVIDER_OLLAMA.equals(canonical)) {
            throw new IllegalArgumentException("Unsupported local CLI provider: " + providerId);
        }
        this.providerId = canonical;
        this.executor = Objects.requireNonNull(executor, "executor");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public String providerId() {
        return providerId;
    }

    @Override
    public String modelName() {
        return executor.detect(providerId).defaultModel();
    }

    @Override
    public boolean isLocalOnly() {
        return false;
    }

    @Override
    public LlmProviderStatus checkStatus() {
        LocalCliBinaryDiscovery.DetectedCli info = executor.detect(providerId);
        boolean gateEnabled = executor.isMachineGateEnabled();
        if (!gateEnabled) {
            return new LlmProviderStatus(
                    false,
                    false,
                    false,
                    false,
                    providerId,
                    info.defaultModel(),
                    info.endpointSummary(),
                    "Local CLI assistants are disabled by machine policy (bdp.ai.local-cli.enabled=false)."
            );
        }
        if (!info.available()) {
            return new LlmProviderStatus(
                    true,
                    false,
                    false,
                    false,
                    providerId,
                    info.defaultModel(),
                    info.endpointSummary(),
                    info.displayName() + " binary not found in fixed allowlisted paths. " + info.disclosure()
            );
        }
        return new LlmProviderStatus(
                true,
                true,
                true,
                false,
                providerId,
                info.defaultModel(),
                info.endpointSummary(),
                info.displayName() + " detected. " + info.disclosure()
        );
    }

    @Override
    public List<AiDiscoveredModelDto> listModels() {
        LocalCliBinaryDiscovery.DetectedCli info = executor.detect(providerId);
        if (!executor.isMachineGateEnabled() || !info.available()) {
            return List.of();
        }
        return List.of(new AiDiscoveredModelDto(
                info.defaultModel(),
                providerId,
                "local-cli-cloud",
                null,
                null,
                null,
                null,
                false
        ));
    }

    @Override
    public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        if (!executor.isMachineGateEnabled()) {
            throw new LlmInvocationException(
                    "LLM_CLI_DISABLED",
                    "Local CLI providers are disabled by machine policy (bdp.ai.local-cli.enabled=false).",
                    503
            );
        }
        var envCtx = EnvironmentContextHolder.get();
        long envId = (envCtx != null && envCtx.environmentId() != null && envCtx.environmentId() > 0)
                ? envCtx.environmentId() : 1L;
        String prompt = buildStructuredPrompt(messages, jsonSchema);
        long start = System.currentTimeMillis();
        AssistantRoute.Outcome outcome = executor.executeCli(
                envId,
                envId,
                "feature",
                providerId,
                true,
                true,
                true,
                prompt
        );
        long latencyMs = Math.max(1L, System.currentTimeMillis() - start);
        if (!outcome.ok()) {
            throw mapFailure(outcome.code());
        }
        String rawJson = extractJsonPayload(outcome.candidate());
        return new LlmChatResult(providerId, modelName(), rawJson, latencyMs, null, null);
    }

    private LlmInvocationException mapFailure(String code) {
        return switch (code == null ? "" : code) {
            case "CLI_DISABLED" -> new LlmInvocationException(
                    "LLM_CLI_DISABLED", "Local CLI provider is disabled by machine policy.", 503);
            case "CLI_BUSY" -> new LlmInvocationException(
                    "LLM_CLI_BUSY", "Local CLI provider capacity is busy. Please retry shortly.", 429);
            case "CLI_TIMEOUT" -> new LlmInvocationException(
                    "LLM_TIMEOUT", "Local CLI execution timed out. No fallback provider was called.", 504);
            case "INTERRUPTED" -> new LlmInvocationException(
                    "LLM_INTERRUPTED", "Local CLI execution was interrupted.", 503);
            case "CLI_INVALID_OUTPUT", "OUTPUT_EMPTY", "OUTPUT_TOO_LARGE" -> new LlmInvocationException(
                    "LLM_INVALID_OUTPUT", "Local CLI returned invalid or truncated structured output.", 502);
            case "PROMPT_TOO_LARGE" -> new LlmInvocationException(
                    "LLM_PROMPT_TOO_LARGE", "Prompt exceeds the 32 KiB local CLI input limit.", 400);
            case "PROVIDER_UNHEALTHY", "PROVIDER_DISABLED" -> new LlmInvocationException(
                    "LLM_CLI_UNAVAILABLE", "Selected local CLI provider is not available on this host.", 503);
            default -> new LlmInvocationException(
                    "LLM_CLI_ERROR", "Local CLI execution failed. No fallback provider was called.", 503);
        };
    }

    private String buildStructuredPrompt(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are acting strictly as a structured JSON intent parser for BDP Feature Studio.\n");
        sb.append("Never run tools, commands, or file operations. Return ONLY a single valid JSON object with no markdown fences.\n");
        if (jsonSchema != null && !jsonSchema.isEmpty()) {
            try {
                sb.append("Required JSON Schema:\n")
                        .append(objectMapper.writeValueAsString(jsonSchema))
                        .append("\n\n");
            } catch (Exception ignored) {
            }
        }
        if (messages != null) {
            for (LlmMessage msg : messages) {
                if (msg == null || msg.content() == null || msg.content().isBlank()) {
                    continue;
                }
                sb.append("[").append(msg.role()).append("]\n").append(msg.content().trim()).append("\n\n");
            }
        }
        return sb.toString().trim();
    }

    static String extractJsonPayload(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new LlmInvocationException("LLM_INVALID_OUTPUT", "Empty response from local CLI provider.", 502);
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                trimmed = trimmed.substring(firstNewline + 1, lastFence).trim();
            }
        }
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            throw new LlmInvocationException("LLM_INVALID_OUTPUT", "Local CLI did not return a valid JSON object.", 502);
        }
        return trimmed;
    }
}
