package com.bdp.common.spi.plugin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Metadata and JSON Schema contract describing a managed big data component plugin
 * (built-in or third-party).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class ComponentPluginDescriptor implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final Pattern TYPE_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{1,31}$");
    public static final Set<String> VALID_CATEGORIES = Set.of(
            "STREAMING", "STORAGE", "COMPUTE", "OLAP", "CUSTOM"
    );

    private String typeCode;
    private String displayName;
    private String category = "CUSTOM";
    private String defaultVersion;
    private boolean experimental;
    private Set<String> capabilities = new LinkedHashSet<>();
    private List<String> supportedDeploymentModes = new ArrayList<>();
    private Map<String, Object> connectionSchema = new LinkedHashMap<>();
    private Map<String, Object> secretSchema = new LinkedHashMap<>();

    public ComponentPluginDescriptor() {
    }

    public ComponentPluginDescriptor(String typeCode,
                                     String displayName,
                                     String category,
                                     String defaultVersion,
                                     boolean experimental,
                                     Set<String> capabilities,
                                     List<String> supportedDeploymentModes,
                                     Map<String, Object> connectionSchema,
                                     Map<String, Object> secretSchema) {
        setTypeCode(typeCode);
        this.displayName = displayName;
        setCategory(category);
        this.defaultVersion = defaultVersion;
        this.experimental = experimental;
        setCapabilities(capabilities);
        setSupportedDeploymentModes(supportedDeploymentModes);
        setConnectionSchema(connectionSchema);
        setSecretSchema(secretSchema);
    }

    public static String normalizeAndValidateTypeCode(String rawTypeCode) {
        if (rawTypeCode == null || rawTypeCode.isBlank()) {
            throw new IllegalArgumentException("Component typeCode must not be blank");
        }
        String normalized = rawTypeCode.trim().toUpperCase(Locale.ROOT);
        if (!TYPE_CODE_PATTERN.matcher(normalized).matches()) {
            throw new IllegalArgumentException(
                    "Invalid component typeCode '" + rawTypeCode + "': must match ^[A-Z][A-Z0-9_]{1,31}$");
        }
        return normalized;
    }

    public void validate() {
        this.typeCode = normalizeAndValidateTypeCode(this.typeCode);
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalArgumentException("ComponentPluginDescriptor displayName must not be blank for " + typeCode);
        }
        if (category == null || category.isBlank()) {
            throw new IllegalArgumentException("ComponentPluginDescriptor category must not be blank for " + typeCode);
        }
        String normalizedCategory = category.trim().toUpperCase(Locale.ROOT);
        if (!VALID_CATEGORIES.contains(normalizedCategory)) {
            throw new IllegalArgumentException(
                    "Invalid category '" + category + "' for " + typeCode + ": must be one of " + VALID_CATEGORIES);
        }
        this.category = normalizedCategory;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getTypeCode() {
        return typeCode;
    }

    public void setTypeCode(String typeCode) {
        this.typeCode = typeCode == null || typeCode.isBlank()
                ? null
                : typeCode.trim().toUpperCase(Locale.ROOT);
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category == null || category.isBlank()
                ? null
                : category.trim().toUpperCase(Locale.ROOT);
    }

    public String getDefaultVersion() {
        return defaultVersion;
    }

    public void setDefaultVersion(String defaultVersion) {
        this.defaultVersion = defaultVersion;
    }

    public boolean isExperimental() {
        return experimental;
    }

    public void setExperimental(boolean experimental) {
        this.experimental = experimental;
    }

    public Set<String> getCapabilities() {
        return Collections.unmodifiableSet(capabilities);
    }

    public void setCapabilities(Set<String> capabilities) {
        this.capabilities = capabilities == null ? new LinkedHashSet<>() : new LinkedHashSet<>(capabilities);
    }

    public List<String> getSupportedDeploymentModes() {
        return Collections.unmodifiableList(supportedDeploymentModes);
    }

    public void setSupportedDeploymentModes(List<String> supportedDeploymentModes) {
        this.supportedDeploymentModes = supportedDeploymentModes == null
                ? new ArrayList<>()
                : new ArrayList<>(supportedDeploymentModes);
    }

    public Map<String, Object> getConnectionSchema() {
        return Collections.unmodifiableMap(connectionSchema);
    }

    public void setConnectionSchema(Map<String, Object> connectionSchema) {
        this.connectionSchema = connectionSchema == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(connectionSchema);
    }

    public Map<String, Object> getSecretSchema() {
        return Collections.unmodifiableMap(secretSchema);
    }

    public void setSecretSchema(Map<String, Object> secretSchema) {
        this.secretSchema = secretSchema == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(secretSchema);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof ComponentPluginDescriptor that)) {
            return false;
        }
        return Objects.equals(typeCode, that.typeCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(typeCode);
    }

    @Override
    public String toString() {
        return "ComponentPluginDescriptor{" +
                "typeCode='" + typeCode + '\'' +
                ", displayName='" + displayName + '\'' +
                ", category='" + category + '\'' +
                ", defaultVersion='" + defaultVersion + '\'' +
                ", experimental=" + experimental +
                ", capabilities=" + capabilities +
                '}';
    }

    public static final class Builder {
        private String typeCode;
        private String displayName;
        private String category = "CUSTOM";
        private String defaultVersion;
        private boolean experimental;
        private Set<String> capabilities = new LinkedHashSet<>();
        private List<String> supportedDeploymentModes = new ArrayList<>();
        private Map<String, Object> connectionSchema = new LinkedHashMap<>();
        private Map<String, Object> secretSchema = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder typeCode(String typeCode) {
            this.typeCode = typeCode;
            return this;
        }

        public Builder displayName(String displayName) {
            this.displayName = displayName;
            return this;
        }

        public Builder category(String category) {
            this.category = category;
            return this;
        }

        public Builder defaultVersion(String defaultVersion) {
            this.defaultVersion = defaultVersion;
            return this;
        }

        public Builder experimental(boolean experimental) {
            this.experimental = experimental;
            return this;
        }

        public Builder capabilities(Set<String> capabilities) {
            this.capabilities = capabilities == null ? new LinkedHashSet<>() : new LinkedHashSet<>(capabilities);
            return this;
        }

        public Builder supportedDeploymentModes(List<String> supportedDeploymentModes) {
            this.supportedDeploymentModes = supportedDeploymentModes == null
                    ? new ArrayList<>()
                    : new ArrayList<>(supportedDeploymentModes);
            return this;
        }

        public Builder connectionSchema(Map<String, Object> connectionSchema) {
            this.connectionSchema = connectionSchema == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(connectionSchema);
            return this;
        }

        public Builder secretSchema(Map<String, Object> secretSchema) {
            this.secretSchema = secretSchema == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(secretSchema);
            return this;
        }

        public ComponentPluginDescriptor build() {
            ComponentPluginDescriptor descriptor = new ComponentPluginDescriptor(
                    typeCode,
                    displayName,
                    category,
                    defaultVersion,
                    experimental,
                    capabilities,
                    supportedDeploymentModes,
                    connectionSchema,
                    secretSchema
            );
            descriptor.validate();
            return descriptor;
        }
    }
}
