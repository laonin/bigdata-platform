package com.bdp.jobops.dto;

import com.bdp.common.domain.ComponentType;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request payload to register a managed component instance for operational health inspection.
 */
public class ComponentInstanceRequest {
    private String instanceCode;
    private String componentType;
    private String displayName;
    private String version;
    private Map<String, Object> endpointConfig = new LinkedHashMap<>();

    public String getInstanceCode() {
        return instanceCode;
    }

    public void setInstanceCode(String instanceCode) {
        this.instanceCode = instanceCode;
    }

    public String getComponentType() {
        return componentType;
    }

    @com.fasterxml.jackson.annotation.JsonSetter("componentType")
    public void setComponentType(String componentType) {
        this.componentType = componentType==null ? null : componentType.trim().toUpperCase(java.util.Locale.ROOT);
    }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public void setComponentType(ComponentType componentType) {this.componentType=componentType==null?null:componentType.name();}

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

    public Map<String, Object> getEndpointConfig() {
        return endpointConfig;
    }

    public void setEndpointConfig(Map<String, Object> endpointConfig) {
        this.endpointConfig = endpointConfig == null ? new LinkedHashMap<>() : endpointConfig;
    }
}
