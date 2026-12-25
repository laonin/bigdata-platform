package com.bdp.common.spi.ops;

import com.bdp.common.domain.ComponentType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Standardized health & live metrics snapshot produced by a ComponentOpsProvider plugin.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ComponentHealthReport {
    private String instanceCode;
    private String componentType;
    private String displayName;
    private String version;
    private String status; // UP | DEGRADED | DOWN
    private long latencyMs;
    private String endpointSummary;
    private String message;
    private String physicalClusterId;
    private Map<String, Object> metrics = new LinkedHashMap<>();
    private Set<String> supportedOperations = Set.of("HEALTH_CHECK", "COLLECT_METRICS");
    private Instant checkedAt = Instant.now();

    public String getInstanceCode() {
        return instanceCode;
    }

    public void setInstanceCode(String instanceCode) {
        this.instanceCode = instanceCode;
    }

    public String getComponentType() {
        return componentType;
    }

    @JsonIgnore
    public ComponentType getComponentTypeEnum() {
        if (componentType == null || componentType.isBlank()) {
            return null;
        }
        try {
            return ComponentType.valueOf(componentType);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @JsonSetter("componentType")
    public void setComponentType(String componentType) {
        this.componentType = componentType == null || componentType.isBlank()
                ? null
                : componentType.trim().toUpperCase(Locale.ROOT);
    }

    @JsonIgnore
    public void setComponentType(ComponentType componentType) {
        this.componentType = componentType == null ? null : componentType.name().toUpperCase(Locale.ROOT);
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getLatencyMs() {
        return latencyMs;
    }

    public void setLatencyMs(long latencyMs) {
        this.latencyMs = latencyMs;
    }

    public String getEndpointSummary() {
        return endpointSummary;
    }

    public void setEndpointSummary(String endpointSummary) {
        this.endpointSummary = endpointSummary;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public String getPhysicalClusterId() {
        if (physicalClusterId != null && !physicalClusterId.isBlank()) {
            return physicalClusterId;
        }
        if (metrics != null) {
            Object explicit = metrics.get("physicalClusterId");
            if (explicit != null && !String.valueOf(explicit).isBlank()) {
                return String.valueOf(explicit);
            }
            Object legacy = metrics.get("clusterId");
            if (legacy != null && !String.valueOf(legacy).isBlank()) {
                return String.valueOf(legacy);
            }
        }
        return physicalClusterId;
    }

    public void setPhysicalClusterId(String physicalClusterId) {
        this.physicalClusterId = physicalClusterId;
    }

    public Map<String, Object> getMetrics() {
        return metrics;
    }

    public void setMetrics(Map<String, Object> metrics) {
        this.metrics = metrics == null ? new LinkedHashMap<>() : new LinkedHashMap<>(metrics);
    }

    public Set<String> getSupportedOperations() {
        return supportedOperations;
    }

    public void setSupportedOperations(Set<String> supportedOperations) {
        this.supportedOperations = supportedOperations;
    }

    public Instant getCheckedAt() {
        return checkedAt;
    }

    public void setCheckedAt(Instant checkedAt) {
        this.checkedAt = checkedAt;
    }
}
