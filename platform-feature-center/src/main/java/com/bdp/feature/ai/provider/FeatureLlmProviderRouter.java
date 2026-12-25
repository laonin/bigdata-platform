package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.config.AiProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves the active pluggable FeatureLlmProvider based on server-side configuration (bdp.ai.provider).
 */
@Component
public class FeatureLlmProviderRouter {

    private final AiProperties properties;
    private final Map<String, FeatureLlmProvider> providersById = new LinkedHashMap<>();

    public FeatureLlmProviderRouter(AiProperties properties, List<FeatureLlmProvider> providers) {
        this.properties = properties;
        for (FeatureLlmProvider p : providers) {
            providersById.put(p.providerId().toLowerCase(Locale.ROOT), p);
        }
    }

    public FeatureLlmProvider activeProvider() {
        String configured = properties.getProvider() == null
                ? "disabled"
                : properties.getProvider().trim().toLowerCase(Locale.ROOT);
        FeatureLlmProvider provider = providersById.get(configured);
        if (provider == null) {
            throw new LlmInvocationException(
                    "LLM_UNKNOWN_PROVIDER",
                    "Configured AI provider '" + configured + "' is not registered. Available providers: "
                            + providersById.keySet(),
                    503
            );
        }
        return provider;
    }

    public List<String> availableProviderIds() {
        return List.copyOf(providersById.keySet());
    }
}
