package com.bdp.common.dto.flink;

import com.bdp.common.domain.FeatureMetadataDto;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dynamic feature & resolved datasource metadata snapshot polled by Flink parallel operators
 * on {@code open()} and background refresh ticks.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class FlinkMetadataSnapshotDto implements Serializable {
    private static final long serialVersionUID = 1L;

    private long snapshotEpoch;
    private long generatedAtMs;
    private Long cutoverTs;
    private Map<String, Long> endOffsetsAtLaunch = new LinkedHashMap<>();
    private List<FeatureMetadataDto> features = new ArrayList<>();
    private Map<Long, ResolvedStorageSpecDto> lookupDatasources = new LinkedHashMap<>();
    private Map<Long, ResolvedStorageSpecDto> sinkDatasources = new LinkedHashMap<>();

    public FlinkMetadataSnapshotDto() {
    }

    public long getSnapshotEpoch() {
        return snapshotEpoch;
    }

    public void setSnapshotEpoch(long snapshotEpoch) {
        this.snapshotEpoch = snapshotEpoch;
    }

    public long getGeneratedAtMs() {
        return generatedAtMs;
    }

    public void setGeneratedAtMs(long generatedAtMs) {
        this.generatedAtMs = generatedAtMs;
    }

    public Long getCutoverTs() {
        return cutoverTs;
    }

    public void setCutoverTs(Long cutoverTs) {
        this.cutoverTs = cutoverTs;
    }

    public Map<String, Long> getEndOffsetsAtLaunch() {
        return endOffsetsAtLaunch;
    }

    public void setEndOffsetsAtLaunch(Map<String, Long> endOffsetsAtLaunch) {
        this.endOffsetsAtLaunch = endOffsetsAtLaunch == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(endOffsetsAtLaunch);
    }

    public List<FeatureMetadataDto> getFeatures() {
        return features;
    }

    public void setFeatures(List<FeatureMetadataDto> features) {
        this.features = features == null
                ? new ArrayList<>()
                : new ArrayList<>(features);
    }

    public Map<Long, ResolvedStorageSpecDto> getLookupDatasources() {
        return lookupDatasources;
    }

    public void setLookupDatasources(Map<Long, ResolvedStorageSpecDto> lookupDatasources) {
        this.lookupDatasources = lookupDatasources == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(lookupDatasources);
    }

    public Map<Long, ResolvedStorageSpecDto> getSinkDatasources() {
        return sinkDatasources;
    }

    public void setSinkDatasources(Map<Long, ResolvedStorageSpecDto> sinkDatasources) {
        this.sinkDatasources = sinkDatasources == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(sinkDatasources);
    }

    @Override
    public String toString() {
        return "FlinkMetadataSnapshotDto{" +
                "snapshotEpoch=" + snapshotEpoch +
                ", generatedAtMs=" + generatedAtMs +
                ", cutoverTs=" + cutoverTs +
                ", endOffsetsAtLaunch=" + endOffsetsAtLaunch +
                ", featureCount=" + (features == null ? 0 : features.size()) +
                ", lookupDatasources=" + lookupDatasources +
                ", sinkDatasources=" + sinkDatasources +
                '}';
    }
}
