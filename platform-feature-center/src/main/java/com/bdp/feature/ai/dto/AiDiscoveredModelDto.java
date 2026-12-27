package com.bdp.feature.ai.dto;

public class AiDiscoveredModelDto {
    private String name;
    private String providerId;
    private String family;
    private String parameterSize;
    private String quantizationLevel;
    private Long sizeBytes;
    private String modifiedAt;
    private boolean active;

    public AiDiscoveredModelDto() {
    }

    public AiDiscoveredModelDto(String name,
                                String providerId,
                                String family,
                                String parameterSize,
                                String quantizationLevel,
                                Long sizeBytes,
                                String modifiedAt,
                                boolean active) {
        this.name = name;
        this.providerId = providerId;
        this.family = family;
        this.parameterSize = parameterSize;
        this.quantizationLevel = quantizationLevel;
        this.sizeBytes = sizeBytes;
        this.modifiedAt = modifiedAt;
        this.active = active;
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getProviderId() { return providerId; }
    public void setProviderId(String providerId) { this.providerId = providerId; }
    public String getFamily() { return family; }
    public void setFamily(String family) { this.family = family; }
    public String getParameterSize() { return parameterSize; }
    public void setParameterSize(String parameterSize) { this.parameterSize = parameterSize; }
    public String getQuantizationLevel() { return quantizationLevel; }
    public void setQuantizationLevel(String quantizationLevel) { this.quantizationLevel = quantizationLevel; }
    public Long getSizeBytes() { return sizeBytes; }
    public void setSizeBytes(Long sizeBytes) { this.sizeBytes = sizeBytes; }
    public String getModifiedAt() { return modifiedAt; }
    public void setModifiedAt(String modifiedAt) { this.modifiedAt = modifiedAt; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
}
