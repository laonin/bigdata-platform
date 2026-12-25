package com.bdp.feature.service;

import com.bdp.common.domain.DatasourceType;
import com.bdp.feature.dto.CoreLogicSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import org.springframework.stereotype.Service;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class OfflineDatasourceResolver {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final DatasourceService datasources;
    public OfflineDatasourceResolver(DatasourceService datasources) { this.datasources = datasources; }
    public ResolvedStorageSpecDto resolve(BdpFeatureMetaEntity feature) {
        String table = scriptValue(feature.getPythonScript(), "source_table");
        String database = scriptValue(feature.getPythonScript(), "source_database");
        var env = feature.getEnvironmentId();
        FeatureBindings.require(datasources, env, feature.getDatasourceId(), "KAFKA");
        Object binding = datasources.getById(env, feature.getDatasourceId()).getStorageBinding().get("offlineDatasourceId");
        Long bound = bindingId(binding);
        CoreLogicSummary summary = summary(feature);
        verifyLookups(feature, summary);
        Long compiled = summary == null ? null : summary.getOfflineDatasourceId();
        Long id = bound != null ? bound : compiled;
        if (id == null) {
            var matches = datasources.list(env, DatasourceType.DORIS).stream()
                    .filter(d -> Objects.equals(table, d.getTableName()))
                    .filter(d -> Objects.equals(database, d.getConnectionConfig().get("database"))).toList();
            if (matches.size() != 1) throw invalidSource();
            id = matches.get(0).getId();
        }
        var spec = FeatureBindings.require(datasources, env, id, "DORIS");
        if (table == null || database == null || !table.equals(spec.getTableName())
                || !database.equals(spec.getConnectionConfig().get("database"))
                || (compiled != null && (!compiled.equals(id) || !table.equals(summary.getOfflineTable())
                    || !database.equals(summary.getOfflineDatabase()))))
            throw invalidSource();
        return spec;
    }

    private void verifyLookups(BdpFeatureMetaEntity feature, CoreLogicSummary summary) {
        String json = feature.getLookupDatasourceIds();
        java.util.List<Long> ids;
        try {
            ids = json == null || json.isBlank() ? java.util.List.of()
                    : MAPPER.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<>() {});
        } catch (Exception ex) {
            throw new BdpException("INVALID_FX_LOOKUP", "Invalid lookup binding", 409);
        }
        if (ids == null || ids.size() > 1 || (summary != null && summary.getFxTable() != null && ids.isEmpty()))
            throw new BdpException("INVALID_FX_LOOKUP", "Lookup binding differs from compiled feature", 409);
        for (Long id : ids) {
            var spec = FeatureBindings.require(datasources, feature.getEnvironmentId(), id, "HBASE_LOOKUP");
            var metadata = datasources.getById(feature.getEnvironmentId(), id);
            String mapping = Objects.toString(metadata.getStorageBinding().get("offlineTable"), "");
            if (mapping.isBlank()) mapping = Objects.toString(metadata.getSchemaMetadata().get("offlineDorisTable"), null);
            String offlineTable = FeatureBindings.offlineLookup(spec.getTableName(), mapping);
            var qualifiers = CrossSourceMetadataRetriever.extractQualifiers(metadata.getSchemaMetadata(), spec.getConnectionConfig());
            if (summary == null || !Objects.equals(summary.getFxTable(), spec.getTableName())
                    || !offlineTable.equals(FeatureBindings.offlineLookup(summary.getFxTable(), summary.getOfflineFxTable()))
                    || summary.getFxQualifier() == null || !qualifiers.contains(summary.getFxQualifier()))
                throw new BdpException("INVALID_FX_LOOKUP", "Recompile after lookup changes", 409);
        }
    }

    private static CoreLogicSummary summary(BdpFeatureMetaEntity feature) {
        if (feature.getCoreLogicSummary() == null) return null;
        try {
            return MAPPER.readValue(feature.getCoreLogicSummary(), CoreLogicSummary.class);
        } catch (Exception ex) {
            throw invalidSource();
        }
    }

    static Long bindingId(Object binding) {
        if (binding == null) return null;
        try {
            return Long.valueOf(binding.toString());
        } catch (NumberFormatException ex) {
            throw invalidSource();
        }
    }

    private static BdpException invalidSource() {
        return new BdpException("OFFLINE_DATASOURCE_REQUIRED", "Bind the compiled offline database and table", 400);
    }

    private static String scriptValue(String script, String key) {
        if (script == null) return null;
        var matcher = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([a-zA-Z0-9_.]+)\"").matcher(script);
        return matcher.find() ? matcher.group(1) : null;
    }
}
