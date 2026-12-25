package com.bdp.common.spi.ops;

import com.bdp.common.domain.ComponentType;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Specification of a managed big data component instance passed to ComponentOpsProvider.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ComponentInstanceSpec {
    private String instanceCode;
    private String componentType;
    private String displayName;
    private String version;
    private int configVersion = 1;
    private Map<String, Object> endpointConfig;
    private Map<String, Object> secretConfig;

    public ComponentInstanceSpec() {
        this.endpointConfig = new LinkedHashMap<>();
        this.secretConfig = new LinkedHashMap<>();
    }

    public ComponentInstanceSpec(String instanceCode,
                                 ComponentType componentType,
                                 String displayName,
                                 String version,
                                 Map<String, Object> endpointConfig) {
        this(instanceCode,
                componentType == null ? null : componentType.name(),
                displayName,
                version,
                1,
                endpointConfig,
                null);
    }

    public ComponentInstanceSpec(String instanceCode,
                                 String componentType,
                                 String displayName,
                                 String version,
                                 Map<String, Object> endpointConfig) {
        this(instanceCode, componentType, displayName, version, 1, endpointConfig, null);
    }

    public ComponentInstanceSpec(String instanceCode,
                                 String componentType,
                                 String displayName,
                                 String version,
                                 int configVersion,
                                 Map<String, Object> endpointConfig,
                                 Map<String, Object> secretConfig) {
        this.instanceCode = instanceCode;
        setComponentType(componentType);
        this.displayName = displayName;
        this.version = version;
        this.configVersion = configVersion;
        this.endpointConfig = endpointConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(endpointConfig);
        this.secretConfig = secretConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(secretConfig);
    }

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

    public int getConfigVersion() {
        return configVersion;
    }

    public void setConfigVersion(int configVersion) {
        this.configVersion = configVersion;
    }

    public Map<String, Object> getEndpointConfig() {
        return Collections.unmodifiableMap(endpointConfig);
    }

    public void setEndpointConfig(Map<String, Object> endpointConfig) {
        this.endpointConfig = endpointConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(endpointConfig);
    }

    public Map<String, Object> getSecretConfig() {
        return Collections.unmodifiableMap(secretConfig);
    }

    public void setSecretConfig(Map<String, Object> secretConfig) {
        this.secretConfig = secretConfig == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(secretConfig);
    }

    public String getStringEndpoint(String key, String defaultValue) {
        Object val = endpointConfig.get(key);
        return val == null ? defaultValue : String.valueOf(val);
    }

    public int getIntEndpoint(String key, int defaultValue) {
        Object val = endpointConfig.get(key);
        if (val instanceof Number n) {
            return n.intValue();
        }
        if (val != null) {
            try {
                return Integer.parseInt(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
                return defaultValue;
            }
        }
        return defaultValue;
    }

    public String getStringSecret(String key, String defaultValue) {
        Object val = secretConfig.get(key);
        return val == null ? defaultValue : String.valueOf(val);
    }

    @Override
    public String toString() {
        return "ComponentInstanceSpec{" +
                "instanceCode='" + instanceCode + '\'' +
                ", componentType='" + componentType + '\'' +
                ", displayName='" + displayName + '\'' +
                ", version='" + version + '\'' +
                ", configVersion=" + configVersion +
                ", endpointConfig=" + endpointConfig +
                ", secretConfig=[REDACTED keys=" + secretConfig.keySet() + "]" +
                '}';
    }
}
