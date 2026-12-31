package com.bdp.feature.ai.dto;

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
        String disclosure
) {}
