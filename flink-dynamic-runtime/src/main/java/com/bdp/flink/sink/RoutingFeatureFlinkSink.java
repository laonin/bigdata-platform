package com.bdp.flink.sink;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.control.StorageIdentity;
import com.bdp.flink.control.WorkloadSession;
import org.apache.flink.api.common.operators.ProcessingTimeService;
import java.util.concurrent.ScheduledFuture;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.flink.control.AttemptUnauthorizedException;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.TransientRuntimeCredentialManager;
import com.bdp.flink.lookup.HBaseConnectionPool;
import com.bdp.flink.state.ClusterAwareBaselineLoader;
import org.apache.flink.api.connector.sink2.Sink;
import org.apache.flink.api.connector.sink2.SinkWriter;
import org.apache.flink.api.connector.sink2.WriterInitContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Serializable;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Authoritative v2 Flink SinkV2 ({@link Sink}) routing every {@link FeatureOutputRecord} strictly by
 * {@code record.getSinkDatasourceId()} through {@link TransientRuntimeCredentialManager}.
 * <p>
 * Guarantees:
 * <ul>
 *   <li>Blocks {@link #createWriter(WriterInitContext)} on {@code ensureInitialSnapshotLoaded} so
 *       TaskManager restarts re-hydrate credentials before writing any records.</li>
 *   <li>Overrides {@code record.setTargetTable(spec.getTableName())} with the authoritative table name
 *       from {@link ResolvedStorageSpecDto}.</li>
 *   <li>Manages per-{@code (sinkDatasourceId, configVersion)} sink instances, flushing and closing old
 *       versions cleanly on L2 config rotation.</li>
 *   <li>Rejects unregistered {@code clusterType}/{@code datasourceType} with {@link IllegalStateException}
 *       without falling back to default sinks.</li>
 *   <li>Registers an emergency close hook with {@link TransientRuntimeCredentialManager} so HTTP
 *       {@code 401}/{@code 403} token revocation aborts and closes all external sink connections
 *       immediately.</li>
 * </ul>
 */
public class RoutingFeatureFlinkSink implements Sink<FeatureOutputRecord> {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(RoutingFeatureFlinkSink.class);

    @FunctionalInterface
    public interface StorageSinkFactory extends Serializable {
        FeatureStorageSink createSink(String storageKind,
                                      ResolvedStorageSpecDto spec,
                                      HBaseConnectionPool sharedHBasePool);
    }

    private final long attemptId;
    private final ControlPlaneClientConfig clientConfig;
    private final StorageSinkFactory sinkFactory;
    private long pollIntervalMs = 5000L;

    public RoutingFeatureFlinkSink(ControlPlaneClientConfig clientConfig) {
        this(
                Objects.requireNonNull(clientConfig, "clientConfig is required").getAttemptId(),
                clientConfig,
                RoutingFeatureFlinkSink::defaultCreateSink
        );
    }

    public RoutingFeatureFlinkSink(ControlPlaneClientConfig config, long pollIntervalMs) {
        this(config);
        this.pollIntervalMs = pollIntervalMs;
    }

    public RoutingFeatureFlinkSink(long attemptId,
                                   ControlPlaneClientConfig clientConfig,
                                   StorageSinkFactory sinkFactory) {
        if (attemptId <= 0L) {
            throw new IllegalArgumentException("attemptId must be > 0, got: " + attemptId);
        }
        this.attemptId = attemptId;
        this.clientConfig = clientConfig;
        this.sinkFactory = sinkFactory == null ? RoutingFeatureFlinkSink::defaultCreateSink : sinkFactory;
    }

    @Override
    public SinkWriter<FeatureOutputRecord> createWriter(WriterInitContext context) {
        RoutingSinkWriter writer = new RoutingSinkWriter(attemptId, clientConfig, sinkFactory, pollIntervalMs);
        if (context != null) writer.schedule(context.getProcessingTimeService());
        return writer;
    }

    private static FeatureStorageSink defaultCreateSink(String storageKind,
                                                        ResolvedStorageSpecDto spec,
                                                        HBaseConnectionPool sharedHBasePool) {
        return switch (storageKind) {
            case "DORIS" -> new DorisFeatureSink();
            case "HBASE" -> new HBaseFeatureSink(sharedHBasePool, false);
            default -> throw new IllegalStateException("Unsupported storageKind: " + storageKind);
        };
    }

    static final class RoutingSinkWriter implements SinkWriter<FeatureOutputRecord> {
        private record VersionedSink(StorageIdentity identity, int configVersion, String clusterCode, FeatureStorageSink sink) {
        }

        private final long attemptId;
        private final StorageSinkFactory sinkFactory;
        private final HBaseConnectionPool sharedHBasePool = new HBaseConnectionPool();
        private final Map<Long, VersionedSink> activeSinksByDatasourceId = new HashMap<>();
        private final AutoCloseable revocationHook;
        private final WorkloadSession session;
        private ScheduledFuture<?> timer;
        private Map<Long, ResolvedStorageSpecDto> checkedRoutes;
        private volatile boolean revoked;
        private volatile boolean closed;

        RoutingSinkWriter(long attemptId,
                          ControlPlaneClientConfig clientConfig,
                          StorageSinkFactory sinkFactory, long intervalMs) {
            this.attemptId = attemptId;
            this.sinkFactory = sinkFactory;

            TransientRuntimeCredentialManager credMgr = TransientRuntimeCredentialManager.getInstance();
            session = clientConfig == null ? null : new WorkloadSession(clientConfig, intervalMs);
            if (session != null) {
                session.current();
            } else if (credMgr.getCachedSnapshot(attemptId).isEmpty()) {
                throw new IllegalStateException(
                        "No snapshot loaded in TransientRuntimeCredentialManager for attemptId=" + attemptId);
            }

            this.revocationHook = this::emergencyAbortAndClose;
            credMgr.registerCloseHook(attemptId, this.revocationHook);
        }

        private void schedule(ProcessingTimeService clock) {
            if (session == null || closed || revoked) return;
            timer = clock.registerTimer(clock.getCurrentProcessingTime() + session.intervalMs(), ignored -> {
                if (closed || revoked) return;
                checkAuthorization();
                schedule(clock);
            });
        }

        private synchronized void checkAuthorization() {
            if (session == null) return;
            var authorized = session.current().getSinkDatasources();
            if (authorized == checkedRoutes) return;
            for (Long id : java.util.List.copyOf(activeSinksByDatasourceId.keySet())) {
                VersionedSink current = activeSinksByDatasourceId.get(id);
                ResolvedStorageSpecDto next = authorized.get(id);
                if (next == null) {
                    activeSinksByDatasourceId.remove(id);
                    abort(current.sink());
                    sharedHBasePool.retireClusterVersion(current.clusterCode(), current.configVersion());
                } else if (!current.identity().equals(new StorageIdentity(next))) {
                    retire(id, current);
                }
            }
            checkedRoutes = authorized;
        }

        private void retire(long id, VersionedSink current) {
            activeSinksByDatasourceId.remove(id);
            try {
                current.sink().flush();
            } finally {
                current.sink().close();
                sharedHBasePool.retireClusterVersion(current.clusterCode(), current.configVersion());
            }
        }

        @Override
        public synchronized void write(FeatureOutputRecord element, Context context) {
            if (element == null) {
                return;
            }
            if (revoked || TransientRuntimeCredentialManager.getInstance().isRevoked(attemptId)) {
                throw new AttemptUnauthorizedException(401, attemptId,
                        "Refusing sink write because attemptId=" + attemptId + " has been revoked");
            }
            checkAuthorization();
            if (com.bdp.common.domain.BaselineNamespace.reservedCode(element.getFeatureCode())
                    || com.bdp.common.domain.BaselineNamespace.SENTINEL_KEY.equals(element.getCompositeKey()))
                throw new IllegalArgumentException("Reserved baseline storage coordinate");
            Long sinkDatasourceId = element.getSinkDatasourceId();
            if (sinkDatasourceId == null || sinkDatasourceId <= 0L) {
                throw new IllegalStateException(
                        "FeatureOutputRecord for feature '" + element.getFeatureCode()
                                + "' is missing required sinkDatasourceId");
            }

            if (session != null && !session.current().getSinkDatasources().containsKey(sinkDatasourceId)) {
                session.refresh();
            }
            ResolvedStorageSpecDto spec = TransientRuntimeCredentialManager.getInstance()
                    .requireSinkDatasource(attemptId, sinkDatasourceId);
            String authoritativeTable = spec.getTableName() == null ? "" : spec.getTableName().trim();
            if (authoritativeTable.isEmpty()) {
                throw new IllegalStateException(
                        "Resolved sinkDatasourceId=" + sinkDatasourceId + " has blank authoritative tableName");
            }

            // Enforce authoritative targetTable derived strictly from sinkDatasourceId
            element.setTargetTable(authoritativeTable);

            FeatureStorageSink sink = resolveOrRotateSink(sinkDatasourceId, spec, authoritativeTable);
            sink.writeFeature(element);
        }

        private FeatureStorageSink resolveOrRotateSink(long sinkDatasourceId,
                                                       ResolvedStorageSpecDto spec,
                                                       String authoritativeTable) {
            VersionedSink current = activeSinksByDatasourceId.get(sinkDatasourceId);
            // Immutable production snapshots are compared once per refresh, never once per row.
            if (current != null && checkedRoutes != null && checkedRoutes.get(sinkDatasourceId) == spec) {
                return current.sink();
            }
            StorageIdentity identity = new StorageIdentity(spec);
            if (current != null && current.identity().equals(identity)) return current.sink();
            String storageKind = ClusterAwareBaselineLoader.resolveSupportedStorageKind(spec);
            if (current != null) retire(sinkDatasourceId, current);

            FeatureStorageSink created = sinkFactory.createSink(storageKind, spec, sharedHBasePool);
            Map<String, Object> mergedConfig = buildMergedSinkConfig(spec, authoritativeTable);
            created.open(mergedConfig);
            activeSinksByDatasourceId.put(
                    sinkDatasourceId,
                    new VersionedSink(identity, spec.getConfigVersion(), spec.getClusterCode(), created)
            );
            return created;
        }

        private static Map<String, Object> buildMergedSinkConfig(ResolvedStorageSpecDto spec,
                                                                 String authoritativeTable) {
            Map<String, Object> merged = new LinkedHashMap<>();
            if (spec.getConnectionConfig() != null) {
                merged.putAll(spec.getConnectionConfig());
            }
            if (spec.getSecretConfig() != null) {
                merged.putAll(spec.getSecretConfig());
            }
            if (spec.getClusterCode() != null && !spec.getClusterCode().isBlank()) {
                merged.put("clusterCode", spec.getClusterCode().trim());
            }
            merged.put("configVersion", spec.getConfigVersion());
            if ("HBASE".equals(ClusterAwareBaselineLoader.resolveSupportedStorageKind(spec))) {
                merged.put("columnFamily", StorageIdentity.columnFamily(spec));
            }
            merged.put("defaultTable", authoritativeTable);
            merged.put("tableName", authoritativeTable);
            merged.putIfAbsent("batchSize", 1);
            return merged;
        }

        @Override
        public synchronized void flush(boolean endOfInput) {
            if (revoked || TransientRuntimeCredentialManager.getInstance().isRevoked(attemptId)) {
                throw new AttemptUnauthorizedException(401, attemptId, "Attempt revoked");
            }
            checkAuthorization();
            for (VersionedSink vs : activeSinksByDatasourceId.values()) vs.sink().flush();
        }

        @Override
        public synchronized void close() throws IOException {
            closed = true;
            if (timer != null) timer.cancel(false);
            TransientRuntimeCredentialManager.getInstance().unregisterCloseHook(attemptId, revocationHook);
            // SinkV2 flushes before successful completion. Cancellation must not commit pending writes.
            emergencyAbortAndClose();
        }

        private static void abort(FeatureStorageSink sink) {
            try {
                if (sink instanceof DorisFeatureSink doris) doris.abortImmediately();
                else if (sink instanceof HBaseFeatureSink hbase) hbase.abortImmediately();
                else sink.close();
            } catch (Exception ex) {
                LOG.warn("Failed to abort storage client");
            }
        }

        private synchronized void emergencyAbortAndClose() {
            revoked = true;
            checkedRoutes = null;
            for (VersionedSink vs : activeSinksByDatasourceId.values()) abort(vs.sink());
            activeSinksByDatasourceId.clear();
            sharedHBasePool.close();
        }
    }
}
