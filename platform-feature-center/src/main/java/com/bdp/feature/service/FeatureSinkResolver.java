package com.bdp.feature.service;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.FeatureDraftRequest;
import org.springframework.stereotype.Service;

@Service
public class FeatureSinkResolver {
    private final DatasourceService datasources;
    public FeatureSinkResolver(DatasourceService datasources) { this.datasources = datasources; }

    public ResolvedStorageSpecDto resolve(Long env, Long id, String storage, String table) {
        if (id == null) throw new BdpException("SINK_DATASOURCE_REQUIRED", "Select a verified sink datasource in this environment", 400);
        var spec = datasources.requireActiveVerifiedDatasource(env, id);
        String type = spec.getDatasourceType();
        if (!("HBASE_SINK".equals(type) || "DORIS_SINK".equals(type)))
            throw new BdpException("SINK_DATASOURCE_REQUIRED", "Datasource is not a supported sink", 400);
        String targetStorage = "HBASE_SINK".equals(type) ? "HBASE" : "DORIS";
        if ((table != null && !table.isBlank() && !table.trim().equals(spec.getTableName()))
                || (storage != null && !storage.isBlank() && !targetStorage.equalsIgnoreCase(storage.trim())))
            throw new BdpException("INVALID_TARGET_TABLE_OVERRIDE", "Target table and storage type must match the sink datasource", 400);
        if (spec.getTableName() == null || spec.getTableName().isBlank())
            throw new BdpException("SINK_DATASOURCE_REQUIRED", "Sink datasource must specify a table", 400);
        return spec;
    }

    public ResolvedStorageSpecDto resolveBound(Long env, Long id, String storage, String table) {
        return resolve(env, id, storage, table);
    }

    public void apply(Long env, FeatureDraftRequest request) {
        var spec = resolve(env, request.getSinkDatasourceId(), request.getStorageType(), request.getTargetTable());
        request.setSinkDatasourceId(spec.getDatasourceId());
        request.setStorageType("HBASE_SINK".equals(spec.getDatasourceType()) ? "HBASE" : "DORIS");
        request.setTargetTable(spec.getTableName());
    }
}
