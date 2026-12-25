package com.bdp.feature.ai.provider;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Explicit disabled provider used when server configuration sets bdp.ai.provider=disabled.
 * Never simulates AI output; clearly directs users to enable local Ollama or use the manual rule-template entry.
 */
@Component
public class DisabledFeatureLlmProvider implements FeatureLlmProvider {

    @Override
    public String providerId() {
        return "disabled";
    }

    @Override
    public String modelName() {
        return "none";
    }

    @Override
    public boolean isLocalOnly() {
        return true;
    }

    @Override
    public LlmProviderStatus checkStatus() {
        return new LlmProviderStatus(
                false,
                false,
                false,
                true,
                providerId(),
                modelName(),
                "disabled",
                "AI dialogue provider is disabled by server configuration (bdp.ai.provider=disabled). Use the manual Rule Template studio or switch to local Ollama."
        );
    }

    @Override
    public LlmChatResult chatStructured(List<LlmMessage> messages, Map<String, Object> jsonSchema) {
        throw new LlmInvocationException(
                "LLM_PROVIDER_DISABLED",
                "AI dialogue provider is disabled on server (bdp.ai.provider=disabled). Please use the manual Rule Template studio or configure local Ollama.",
                503
        );
    }
}
