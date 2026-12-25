package com.bdp.cluster.context;

/**
 * Immutable resolved execution environment context for a request or background operation.
 */
public record EnvironmentContext(
        Long environmentId,
        String envCode,
        boolean defaultEnv
) {
}
