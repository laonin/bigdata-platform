package com.bdp.common.spi.plugin;

import com.bdp.common.spi.ops.ComponentOpsProvider;

import java.util.Optional;

/**
 * Top-level component plugin SPI describing a cluster component type, its connection/secret
 * JSON Schemas, and an optional operational health/metrics probe provider.
 */
public interface BdpComponentPlugin {

    /**
     * Normalized uppercase type code matching {@code ^[A-Z][A-Z0-9_]{1,31}$}.
     */
    String typeCode();

    /**
     * Static metadata and JSON Schema descriptor for UI form rendering and backend validation.
     */
    ComponentPluginDescriptor descriptor();

    /**
     * Optional operational probe provider created directly by this plugin.
     */
    default Optional<ComponentOpsProvider> createOpsProvider() {
        return Optional.empty();
    }
}
