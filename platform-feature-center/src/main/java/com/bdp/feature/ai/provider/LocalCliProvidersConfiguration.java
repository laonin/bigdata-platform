package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.cli.LocalCliAssistantExecutor;
import com.bdp.feature.ai.cli.LocalProviderPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class LocalCliProvidersConfiguration {

    @Bean("agyFeatureLlmProvider")
    public LocalCliFeatureLlmProvider agyFeatureLlmProvider(LocalCliAssistantExecutor executor,
                                                            ObjectMapper objectMapper) {
        return new LocalCliFeatureLlmProvider(LocalProviderPolicy.PROVIDER_AGY, executor, objectMapper);
    }

    @Bean("codexCliFeatureLlmProvider")
    public LocalCliFeatureLlmProvider codexCliFeatureLlmProvider(LocalCliAssistantExecutor executor,
                                                                 ObjectMapper objectMapper) {
        return new LocalCliFeatureLlmProvider(LocalProviderPolicy.PROVIDER_CODEX_CLI, executor, objectMapper);
    }

    @Bean("claudeCliFeatureLlmProvider")
    public LocalCliFeatureLlmProvider claudeCliFeatureLlmProvider(LocalCliAssistantExecutor executor,
                                                                   ObjectMapper objectMapper) {
        return new LocalCliFeatureLlmProvider(LocalProviderPolicy.PROVIDER_CLAUDE_CLI, executor, objectMapper);
    }
}
