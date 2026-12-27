package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.dto.AiDiscoveredModelDto;

import java.util.List;
import java.util.Map;

/**
 * Pluggable SPI for LLM providers powering BDP multi-turn feature dialogue.
 * Implementations MUST enforce host allowlist & credential safety guarantees and NEVER fake AI output with templates.
 */
public interface FeatureLlmProvider {

    String providerId();

    String modelName();

    boolean isLocalOnly();

    LlmProviderStatus checkStatus();

    default List<AiDiscoveredModelDto> listModels() {
        return List.of();
    }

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
