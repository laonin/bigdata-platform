package com.bdp.feature.service;

import com.bdp.common.domain.HBaseTableName;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Server-owned evidence. Never populated from a draft or a client-supplied summary. */
@Service
public class BaselineEvidence {
    record Coordinate(long datasourceId, int datasourceVersion, String physicalClusterId, String type,
                      String namespaceOrDatabase, String table, String columnFamily) {}
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Proof(long featureId, int featureVersion, Coordinate offline, Coordinate sink,
                 long verifiedCutoverTs, long offlineWatermarkMs, UUID batchId,
                 String taskId, String executorMode) {
        Proof(long featureId, int featureVersion, Coordinate offline, Coordinate sink,
              long verifiedCutoverTs, long offlineWatermarkMs, UUID batchId) {
            this(featureId, featureVersion, offline, sink, verifiedCutoverTs, offlineWatermarkMs, batchId, null, null);
        }
    }

    private final OfflineDatasourceResolver offline;
    private final FeatureSinkResolver sinks;
    private final DatasourceService registry;
    private final ObjectMapper mapper;

    public BaselineEvidence(OfflineDatasourceResolver offline, FeatureSinkResolver sinks,
                            DatasourceService registry, ObjectMapper mapper) {
        this.offline = offline;
        this.sinks = sinks;
        this.registry = registry;
        this.mapper = mapper;
    }

    private Coordinate coordinate(Long env, ResolvedStorageSpecDto spec) {
        var ds = registry.resolveDatasourceFullSpec(env, spec.getDatasourceId());
        String table = spec.getTableName();
        String family = null;
        String scope;
        if ("HBASE_SINK".equals(spec.getDatasourceType())) {
            var name = HBaseTableName.parse(null, table);
            scope = name.namespace();
            table = name.qualifier();
            family = Objects.toString(spec.getConnectionConfig().get("columnFamily"), "");
            if (family.isBlank()) throw mismatch();
        } else {
            scope = Objects.toString(spec.getConnectionConfig().get("database"), "");
        }
        if (scope.isBlank() || table == null || table.isBlank() || ds.physicalClusterId() == null
                || ds.physicalClusterId().isBlank() || ds.version() != spec.getDatasourceVersion()) throw mismatch();
        return new Coordinate(ds.id(), ds.version(), ds.physicalClusterId(), spec.getDatasourceType(), scope, table, family);
    }

    Proof capture(BdpFeatureMetaEntity f, UUID batch) {
        return capture(f, batch, null, null);
    }

    Proof capture(BdpFeatureMetaEntity f, UUID batch, String taskId, String executorMode) {
        Long env = f.getEnvironmentId();
        var source = coordinate(env, offline.resolve(f));
        var sink = coordinate(env, sinks.resolve(env, f.getSinkDatasourceId(), null, null));
        // resolveCutover returns the inclusive verified watermark capped at the requested time.
        return new Proof(f.getId(), f.getVersion(), source, sink, f.getCutoffTs(), f.getCutoffTs(),
                batch, taskId, executorMode);
    }

    Optional<Proof> readValidProof(BdpFeatureMetaEntity f) {
        if (f.getBaselineProofJson() == null || !"READY".equals(f.getBackfillStatus())) return Optional.empty();
        try {
            Proof proof = mapper.readValue(f.getBaselineProofJson(), Proof.class);
            if (proof.batchId() != null && proof.verifiedCutoverTs() > 0
                    && proof.equals(capture(f, proof.batchId(), proof.taskId(), proof.executorMode()))) {
                return Optional.of(proof);
            }
            return Optional.empty();
        } catch (Exception invalid) {
            return Optional.empty();
        }
    }

    boolean valid(BdpFeatureMetaEntity f) {
        return readValidProof(f).isPresent();
    }

    static BdpException mismatch() {
        return new BdpException("OFFLINE_CUTOVER_MISMATCH",
                "Run a formal rebackfill against the current storage bindings at a common cutoff", 409);
    }
}
