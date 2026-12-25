package com.bdp.feature.ai.provider;

import java.util.List;
import java.util.Map;

/**
 * Pluggable SPI for local LLM providers powering BDP multi-turn feature dialogue.
 * Implementations MUST enforce local-only privacy guarantees and NEVER fake AI output with templates.
 */
public interface FeatureLlmProvider {

    String providerId();

    String modelName();

    boolean isLocalOnly();

    LlmProviderStatus checkStatus();

    LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema);

    record LlmMessage(String role, String content) {
    }

    record LlmProviderStatus(
            boolean enabled,
            boolean reachable,
            boolean modelAvailable,
            boolean localOnly,
            String providerId,
            String modelName,
            String endpointSummary,
            String message
    ) {
    }

    record LlmChatResult(
            String providerId,
            String modelName,
            String rawJsonContent,
            long latencyMs,
            Integer promptTokens,
            Integer completionTokens
    ) {
    }
}
