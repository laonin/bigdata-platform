package com.bdp.feature.service;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.CrossSourceMetadataContext.HBaseLookupSchema;

import java.util.List;

public final class FeatureBindings {
    private FeatureBindings() {}

    public static ResolvedStorageSpecDto require(DatasourceService registry, Long env, Long id, String type) {
        if (id == null || id <= 0) throw new BdpException("INVALID_DATASOURCE_ID", "Datasource ID required", 400);
        var spec = registry.requireActiveVerifiedDatasource(env, id);
        if (!type.equals(spec.getDatasourceType()))
            throw new BdpException("INVALID_DATASOURCE_TYPE", "Expected " + type + " datasource", 400);
        return spec;
    }

    static String offlineLookup(String physical, String configured) {
        var table = com.bdp.common.domain.HBaseTableName.parse(null, physical);
        String value = configured;
        if ((value == null || value.isBlank()) && "default".equals(table.namespace())) value = table.qualifier();
        if (value == null || !value.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw new BdpException("OFFLINE_LOOKUP_TABLE_REQUIRED",
                    "Configure storageBinding.offlineTable or schemaMetadata.offlineDorisTable as a Doris identifier", 400);
        return value;
    }

    public static List<String> fxQualifiers(HBaseLookupSchema lookup) {
        if (lookup.getQualifiers() == null) return List.of();
        return lookup.getQualifiers().stream().filter(FeatureBindings::isIdentifier).distinct().toList();
    }

    private static boolean isIdentifier(String value) {
        return value != null && value.matches("[A-Za-z_][A-Za-z0-9_]*");
    }

    static String identifier(String value) {
        if (!isIdentifier(value))
            throw new BdpException("INVALID_FEATURE_IDENTIFIER", "Invalid feature SQL identifier", 400);
        return value;
    }
}
