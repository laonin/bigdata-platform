package com.bdp.feature.ai.dto;

import java.util.List;

/**
 * Sanitized status descriptor for a controlled local CLI assistant provider.
 * Never exposes host filesystem paths or credentials; always discloses cloud-backed execution.
 */
public record AiCliProviderDto(
        String providerId,
        String displayName,
        String modelName,
        boolean enabled,
        boolean available,
        boolean localOnly,
        String destination,
        String endpointSummary,
        String disclosure,
        List<String> models
) {
    public AiCliProviderDto {
        models = models == null ? List.of() : List.copyOf(models);
    }

    public AiCliProviderDto(
            String providerId,
            String displayName,
            String modelName,
            boolean enabled,
            boolean available,
            boolean localOnly,
            String destination,
            String endpointSummary,
            String disclosure
    ) {
        this(providerId, displayName, modelName, enabled, available, localOnly, destination, endpointSummary, disclosure,
                (modelName == null || modelName.isBlank()) ? List.of() : List.of(modelName));
    }
}
