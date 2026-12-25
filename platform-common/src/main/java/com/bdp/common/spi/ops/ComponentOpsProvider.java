package com.bdp.common.spi.ops;

import com.bdp.common.domain.ComponentType;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * SPI #1: Pluggable operational health & management provider for big data components
 * (Kafka, HBase, Flink, Doris, and arbitrary third-party plugin typeCodes).
 */
public interface ComponentOpsProvider {

    /**
     * Legacy built-in enum accessor. Non-enum plugins keep the default {@code null} and override
     * {@link #supportedTypeCode()} instead.
     */
    default ComponentType supportedType() {
        return null;
    }

    /**
     * Normalized uppercase component type code managed by this provider (e.g. {@code KAFKA}, {@code STARROCKS}).
     */
    default String supportedTypeCode() {
        ComponentType type = supportedType();
        if (type != null) {
            return type.name().toUpperCase(Locale.ROOT);
        }
        throw new IllegalStateException(
                "ComponentOpsProvider " + getClass().getName() + " must override supportedTypeCode() or supportedType()");
    }

    /**
     * Probes the live component endpoint and returns structured health status and diagnostics.
     */
    ComponentHealthReport checkHealth(ComponentInstanceSpec spec);

    /**
     * Collects operational metrics from the live component instance.
     */
    default Map<String, Object> collectMetrics(ComponentInstanceSpec spec) {
        return checkHealth(spec).getMetrics();
    }

    /**
     * Declares supported ops actions (Phase 1: health & metrics; extensible to start/stop/config/topic ops).
     */
    default Set<String> supportedOperations() {
        return Set.of("HEALTH_CHECK", "COLLECT_METRICS");
    }
}
