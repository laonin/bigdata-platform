package com.bdp.datasource.dto;

import com.bdp.common.domain.DatasourceType;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Internal-only decrypted datasource view combining bound {@code bdp_cluster} transport/security
 * configuration with datasource-level table/topic/database overrides.
 * <p>
 * MUST NEVER be serialized directly in public management REST controllers.
 */
public record ResolvedDatasourceSpec(
        Long id,
        Long environmentId,
        String environmentCode,
        Long clusterId,
        String clusterCode,
        String clusterType,
        String physicalClusterId,
        int configVersion,
        String datasourceCode,
        String datasourceName,
        DatasourceType datasourceType,
        String eventFormat,
        String discriminatorField,
        String tableName,
        boolean physicalVerified,
        int version,
        String status,
        Map<String, Object> connectionConfig,
        Map<String, Object> secretConfig,
        Map<String, Object> schemaMetadata,
        List<String> candidateDimensions,
        Map<String, Object> storageBinding
) {
    public ResolvedDatasourceSpec {
        connectionConfig = connectionConfig == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(connectionConfig));
        secretConfig = secretConfig == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(secretConfig));
        schemaMetadata = schemaMetadata == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(schemaMetadata));
        candidateDimensions = candidateDimensions == null
                ? List.of()
                : List.copyOf(candidateDimensions);
        storageBinding = storageBinding == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(storageBinding));
    }

    public com.bdp.common.spi.JobCutoverProvider.Source sourceBinding() {
        String topic = java.util.Objects.toString(connectionConfig.get("topic"), "").trim();
        if (datasourceType != DatasourceType.KAFKA || id == null || id <= 0 || topic.isEmpty()
                || eventFormat == null || eventFormat.isBlank() || physicalClusterId == null || physicalClusterId.isBlank())
            throw new com.bdp.common.exception.BdpException("JOB_INVALID_SOURCE",
                    "Verified Kafka identity, topic and event format required", 400);
        try {
            var format = com.bdp.common.domain.EventFormat.fromCode(eventFormat);
            if (format == com.bdp.common.domain.EventFormat.FLAT_JSON
                    && (discriminatorField == null || discriminatorField.isBlank())) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw new com.bdp.common.exception.BdpException("JOB_INVALID_SOURCE", "Invalid Kafka event parser binding", 400);
        }
        return new com.bdp.common.spi.JobCutoverProvider.Source(id, physicalClusterId, topic, eventFormat, discriminatorField);
    }

    public ResolvedStorageSpecDto toStorageSpecDto() {
        var dto = new ResolvedStorageSpecDto(
                id == null ? 0L : id,
                datasourceCode,
                datasourceType == null ? null : datasourceType.name(),
                clusterCode,
                clusterType,
                configVersion,
                tableName,
                connectionConfig,
                secretConfig
        );
        dto.setDatasourceVersion(version);
        return dto;
    }

    @Override
    public String toString() {
        return "ResolvedDatasourceSpec{" +
                "id=" + id +
                ", environmentId=" + environmentId +
                ", clusterCode='" + clusterCode + '\'' +
                ", clusterType='" + clusterType + '\'' +
                ", physicalClusterId='" + physicalClusterId + '\'' +
                ", configVersion=" + configVersion +
                ", datasourceCode='" + datasourceCode + '\'' +
                ", datasourceType=" + datasourceType +
                ", tableName='" + tableName + '\'' +
                ", physicalVerified=" + physicalVerified +
                ", status='" + status + '\'' +
                ", secretKeys=" + secretConfig.keySet() +
                '}';
    }
}
