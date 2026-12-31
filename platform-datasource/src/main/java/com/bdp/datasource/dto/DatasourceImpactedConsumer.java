package com.bdp.datasource.dto;

/**
 * Environment-scoped "Where-Used" consumer summary returned in 409 conflict details
 * when disabling or deleting a referenced datasource is blocked.
 */
public record DatasourceImpactedConsumer(
        String type,
        Long id,
        String code,
        String name,
        String state
) {}
