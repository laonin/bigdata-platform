package com.bdp.flink.routing;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Dynamically fanned-out event envelope keyed by `featureId@dim1=v1#dim2=v2`.
 */
public class RoutedFeatureEvent implements Serializable {
    private static final long serialVersionUID = 1L;

    private long featureId;
    private String featureCode;
    private int featureVersion;
    // Zero is reserved for legacy producers that do not participate in epoch routing.
    private long activationEpoch;
    private String definitionDigest;
    // Standalone routes have no workload endpoint from which to resolve a delayed control.
    private FeatureMetadataDto featureDefinition;
    private String routingKey;
    private String compositeKey;
    private Map<String, String> dimensions = new LinkedHashMap<>();
    private UnifiedEvent event;
    private boolean replayedFromFanoutBuffer;
    // Non-null only on a completeness marker. MIN_VALUE means no missing history.
    private Long unbufferedMaxTs;

    public boolean isReplayedFromFanoutBuffer() { return replayedFromFanoutBuffer; }
    public void setReplayedFromFanoutBuffer(boolean value) { replayedFromFanoutBuffer = value; }
    public Long getUnbufferedMaxTs() { return unbufferedMaxTs; }
    public void setUnbufferedMaxTs(Long value) { unbufferedMaxTs = value; }

    public RoutedFeatureEvent() {
    }

    public RoutedFeatureEvent(long featureId,
                              String featureCode,
                              int featureVersion,
                              String routingKey,
                              String compositeKey,
                              Map<String, String> dimensions,
                              UnifiedEvent event) {
        this.featureId = featureId;
        this.featureCode = featureCode;
        this.featureVersion = featureVersion;
        this.routingKey = routingKey;
        this.compositeKey = compositeKey;
        this.dimensions = dimensions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(dimensions);
        this.event = event;
    }

    public long getFeatureId() { return featureId; }
    public void setFeatureId(long featureId) { this.featureId = featureId; }
    public String getFeatureCode() { return featureCode; }
    public void setFeatureCode(String featureCode) { this.featureCode = featureCode; }
    public int getFeatureVersion() { return featureVersion; }
    public void setFeatureVersion(int featureVersion) { this.featureVersion = featureVersion; }
    public long getActivationEpoch() { return activationEpoch; }
    public void setActivationEpoch(long activationEpoch) { this.activationEpoch = activationEpoch; }
    public String getDefinitionDigest() { return definitionDigest; }
    public void setDefinitionDigest(String digest) { definitionDigest = digest; }
    public FeatureMetadataDto getFeatureDefinition() { return featureDefinition; }
    public void setFeatureDefinition(FeatureMetadataDto definition) { featureDefinition = definition; }
    public String getRoutingKey() { return routingKey; }
    public void setRoutingKey(String routingKey) { this.routingKey = routingKey; }
    public String getCompositeKey() { return compositeKey; }
    public void setCompositeKey(String compositeKey) { this.compositeKey = compositeKey; }
    public Map<String, String> getDimensions() { return dimensions; }
    public void setDimensions(Map<String, String> dimensions) {
        this.dimensions = dimensions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(dimensions);
    }
    public UnifiedEvent getEvent() { return event; }
    public void setEvent(UnifiedEvent event) { this.event = event; }
}
