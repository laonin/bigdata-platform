package com.bdp.feature.service;

import com.bdp.datasource.service.DatasourceService;
import com.bdp.common.exception.BdpException;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import org.springframework.beans.factory.annotation.Autowired;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.util.*;

@Service
public class OfflineBackfillDispatcher {
    public record BackfillExecutionResult(boolean success, String status, String message, int rowsWritten,
                                          String taskId, String executorMode) {
        public BackfillExecutionResult(boolean success, String status, String message, int rowsWritten) {
            this(success, status, message, rowsWritten, null, null);
        }
    }
    static final String DRY_RUN_COMPLETED = "DRY_RUN_COMPLETED";
    private final FeatureActorContext actor;
    private final BackfillExecutor executor;
    private final FeatureSinkResolver sinks;
    private final OfflineDatasourceResolver offline;
    private final FeatureStorageAccessor storage;
    private final FeatureEnvironmentSupport environment;
    private final BdpFeatureMetaRepository features;
    public OfflineBackfillDispatcher(BackfillExecutor executor, DatasourceService datasources,
            OfflineDatasourceResolver offline, FeatureStorageAccessor storage, FeatureEnvironmentSupport environment, BdpFeatureMetaRepository features) {
        this(executor, datasources, offline, storage, environment, features, null);
    }

    @Autowired
    public OfflineBackfillDispatcher(BackfillExecutor executor, DatasourceService datasources,
            OfflineDatasourceResolver offline, FeatureStorageAccessor storage, FeatureEnvironmentSupport environment,
            BdpFeatureMetaRepository features, FeatureActorContext actor) {
        this.actor = actor;
        this.features = features;
        this.executor = executor;
        this.sinks = new FeatureSinkResolver(datasources);
        this.offline = offline;
        this.storage = storage;
        this.environment = environment;
    }
    long verifiedFrontier(BdpFeatureMetaEntity feature, long requested) {
        return storage.resolveCutover(feature.getEnvironmentId(), offline.resolve(feature), requested);
    }

    public BackfillExecutionResult execute(BdpFeatureMetaEntity feature, boolean dryRun) {
        return execute(feature, dryRun, null, null);
    }

    BackfillExecutionResult execute(BdpFeatureMetaEntity feature, boolean dryRun, Runnable checkOwnership) {
        return execute(feature, dryRun, checkOwnership, null);
    }

    BackfillExecutionResult execute(BdpFeatureMetaEntity feature, boolean dryRun, Runnable checkOwnership, String requestedTaskId) {
        String taskId = (requestedTaskId != null && !requestedTaskId.isBlank())
                ? requestedTaskId.trim() : ("bf-" + UUID.randomUUID());
        String executorMode = null;
        environment.mutation();
        environment.check(feature.getEnvironmentId(), "FEATURE", feature.getId());
        String origin = ScriptAuthorization.authorize(feature.getPythonScript(), feature.getTemplateDigest(),
                feature.getScriptOrigin(), actor != null && actor.isAdmin());
        if (!dryRun && feature.getId() != null && (checkOwnership == null
                || !"RUNNING".equals(feature.getBackfillStatus()) || feature.getBaselineProofJson() != null))
            return failed("Formal backfill requires a committed fence and its publisher", taskId, executorMode);
        try {
            var sink = sinks.resolve(feature.getEnvironmentId(), feature.getSinkDatasourceId(), null, null);
            var doris = offline.resolve(feature);
            var conn = doris.getConnectionConfig(); var secrets = doris.getSecretConfig();
            Object host = conn.getOrDefault("feHost", conn.get("host"));
            if (host == null || host.toString().isBlank()) return failed("Doris host is required", taskId, executorMode);
            if (!dryRun) {
                long cutoff = storage.resolveCutover(feature.getEnvironmentId(), doris, feature.getCutoffTs());
                if (cutoff <= 0 || cutoff > feature.getCutoffTs())
                    throw new BdpException("OFFLINE_WATERMARK_REQUIRED", "Verified offline watermark required", 409);
                feature.setCutoffTs(cutoff);
            }
            String rawMode = executor.mode();
            executorMode = (rawMode == null || rawMode.isBlank()) ? "CUSTOM" : rawMode;
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("taskId", taskId);
            payload.put("featureCode", feature.getFeatureCode()); payload.put("pythonScript", feature.getPythonScript());
            payload.put("cutoffTs", feature.getCutoffTs()); payload.put("dryRun", dryRun);
            payload.put("featureVersion", feature.getVersion());
            payload.put("templateDigest", feature.getTemplateDigest());
            payload.put("allowCustomScript", "ADMIN_CUSTOM".equals(origin));
            payload.put("dorisHost", host); payload.put("dorisPort", conn.getOrDefault("queryPort", 9030));
            payload.put("dorisUser", conn.getOrDefault("username", conn.getOrDefault("user", "root")));
            payload.put("dorisPassword", secrets.getOrDefault("password", secrets.getOrDefault("dorisPassword", "")));
            payload.put("dorisTls", Boolean.parseBoolean(String.valueOf(conn.getOrDefault("tlsEnabled", false))));
            Map<String, Object> result = executor.execute(payload);
            if ("ISOLATED_WORKER".equals(executorMode) && !taskId.equals(result.get("taskId"))) {
                return failed("Worker response did not confirm dispatch taskId", taskId, executorMode);
            }
            if (dryRun) {
                Object status = result.getOrDefault("backfill_status", result.get("status"));
                if (!Boolean.TRUE.equals(result.get("dry_run")) ||
                        !(DRY_RUN_COMPLETED.equals(status) || "READY".equals(status)))
                    return failed("Worker did not confirm dry-run", taskId, executorMode);
                return new BackfillExecutionResult(true, DRY_RUN_COMPLETED, "Dry-run completed", 0, taskId, executorMode);
            }
            if (!"READY".equals(result.get("status")) || !Boolean.FALSE.equals(result.get("dry_run"))
                    || DRY_RUN_COMPLETED.equals(result.get("backfill_status"))
                    || !(result.get("cutoff_ts") instanceof Number cutoff) || cutoff.longValue() != feature.getCutoffTs())
                return failed("Worker did not confirm real backfill at the requested cutoff", taskId, executorMode);
            return writeBaselines(feature, sink.getDatasourceType(), result, checkOwnership, taskId, executorMode);
        } catch (BdpException ex) {
            if (ex.getHttpStatus() >= 500) return failed("Offline backfill execution failed", taskId, executorMode);
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            return failed("Offline backfill execution failed", taskId, executorMode);
        }
    }

    private BackfillExecutionResult writeBaselines(BdpFeatureMetaEntity feature, String type, Map<String, Object> result,
                                                   Runnable checkOwnership, String taskId, String executorMode) {
        // The runner fills omitted versions. Require proof even for an empty replacement.
        if ((result.containsKey("feature_code") && !feature.getFeatureCode().equals(result.get("feature_code")))
                || !matchesVersion(feature, result) || !(result.get("baseline_rows") instanceof List<?> values)
                || !(result.get("rows_written") instanceof Number count) || count.longValue() != values.size())
            return failed("Worker returned incomplete baseline rows", taskId, executorMode);
        List<FeatureStorageAccessor.BaselineWriteRow> writes = new ArrayList<>();
        for (Object item : values) {
            if (!(item instanceof Map<?, ?> row) || !matchesVersion(feature, row) || !feature.getFeatureCode().equals(row.get("feature_code"))
                    || !(row.get("cutoff_ts") instanceof Number cutoff) || cutoff.longValue() != feature.getCutoffTs())
                return failed("Invalid baseline row from worker", taskId, executorMode);
            Map<String, String> dimensions = new LinkedHashMap<>();
            if (row.get("dimensions") instanceof Map<?, ?> dims) dims.forEach((k,v) -> dimensions.put(k.toString(), v.toString()));
            writes.add(new FeatureStorageAccessor.BaselineWriteRow(feature.getFeatureCode(), row.get("composite_key").toString(),
                    dimensions, new BigDecimal(row.get("base_val").toString()), feature.getCutoffTs(), feature.getVersion()));
        }
        if (feature.getVersion() == null || feature.getVersion() <= 0) return failed("Invalid target version", taskId, executorMode);
        Runnable guard = checkOwnership == null ? () -> {} : checkOwnership;
        guard.run();
        int rows = "HBASE_SINK".equals(type)
                ? storage.writeHBaseBaselines(feature.getEnvironmentId(), feature.getSinkDatasourceId(), feature.getFeatureCode(),
                        feature.getVersion(), writes, guard)
                : storage.writeDorisBaselines(feature.getEnvironmentId(), feature.getSinkDatasourceId(), feature.getFeatureCode(),
                        feature.getVersion(), writes, guard);
        if (rows != writes.size()) return failed("Incomplete baseline write", taskId, executorMode);
        return new BackfillExecutionResult(true, "READY", "Offline backfill completed", rows, taskId, executorMode);
    }

    private static boolean matchesVersion(BdpFeatureMetaEntity feature, Map<?, ?> row) {
        return feature.getVersion() == null ? !row.containsKey("feature_version")
                : feature.getVersion().toString().equals(String.valueOf(row.get("feature_version")));
    }

    /** Legacy Java overload resolves only a matching feature in the current/default environment. */
    public BackfillExecutionResult execute(String code, String script, long cutoff, boolean dryRun) {
        var feature = features.findByEnvironmentIdAndFeatureCode(environment.id(), code).orElse(null);
        if (feature == null || !Objects.equals(feature.getCutoffTs(), cutoff))
            return failed("Backfill request does not match a registered feature in this environment");
        if (!ScriptDigestHelper.sha256Normalized(feature.getPythonScript()).equals(ScriptDigestHelper.sha256Normalized(script)))
            throw ScriptAuthorization.denied();
        return execute(feature, dryRun);
    }
    public BackfillExecutionResult execute(String code, String script, long cutoff, boolean dryRun, String storageType, String table, int version) {
        var feature = features.findByEnvironmentIdAndFeatureCode(environment.id(), code).orElse(null);
        if (feature == null || feature.getVersion() != version)
            return failed("Backfill target/version does not match the registered feature");
        sinks.resolve(environment.id(), feature.getSinkDatasourceId(), storageType, table);
        return execute(code, script, cutoff, dryRun);
    }
    private static BackfillExecutionResult failed(String message) { return new BackfillExecutionResult(false, "FAILED", message, 0, null, null); }
    private static BackfillExecutionResult failed(String message, String taskId, String executorMode) {
        return new BackfillExecutionResult(false, "FAILED", message, 0, taskId, executorMode);
    }
}
