package com.bdp.flink.control;

import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * JVM-local transient cache of decrypted runtime storage credentials and metadata snapshots keyed
 * by {@code attemptId}.
 * <p>
 * Guarantees:
 * <ul>
 *   <li>NEVER serialized into Flink {@code BroadcastState}, checkpoints, or savepoints.</li>
 *   <li>{@link #ensureInitialSnapshotLoaded} blocks parallel operator {@code open()} calls until the
 *       initial snapshot is fetched, coalescing concurrent subtasks in the same TaskManager JVM onto
 *       one HTTP call (supporting TaskManager failover re-hydration before replayed events flow).</li>
 *   <li>{@code 5xx} / timeout retains the cached snapshot up to {@code maxMetadataStaleSeconds}
 *       (default 300s) and throws fatal {@link IllegalStateException} once exceeded.</li>
 *   <li>{@code 401} / {@code 403} immediately marks the attempt revoked, clears cached secrets,
 *       invokes {@link #closeAllExternalResourcesImmediately(long)}, and throws
 *       {@link AttemptUnauthorizedException}.</li>
 * </ul>
 */
public final class TransientRuntimeCredentialManager {
    private static final Logger LOG = LoggerFactory.getLogger(TransientRuntimeCredentialManager.class);

    private static final TransientRuntimeCredentialManager INSTANCE = new TransientRuntimeCredentialManager();

    private final ConcurrentHashMap<Long, AttemptCredentialState> statesByAttempt = new ConcurrentHashMap<>();
    private volatile LongSupplier clock = System::currentTimeMillis;

    public TransientRuntimeCredentialManager() {
    }

    public static TransientRuntimeCredentialManager getInstance() {
        return INSTANCE;
    }

    public void setClockForTesting(LongSupplier customClock) {
        this.clock = customClock == null ? System::currentTimeMillis : customClock;
    }

    public FlinkMetadataSnapshotDto ensureInitialSnapshotLoaded(ControlPlaneClientConfig config) {
        Objects.requireNonNull(config, "config is required");
        return ensureInitialSnapshotLoaded(
                config.getAttemptId(),
                config::createClient,
                config.getMaxMetadataStaleSeconds()
        );
    }

    public FlinkMetadataSnapshotDto ensureInitialSnapshotLoaded(long attemptId,
                                                                ControlPlaneWorkloadClient client,
                                                                int maxMetadataStaleSeconds) {
        Objects.requireNonNull(client, "client is required");
        return ensureInitialSnapshotLoaded(attemptId, () -> client, maxMetadataStaleSeconds);
    }

    private FlinkMetadataSnapshotDto ensureInitialSnapshotLoaded(long attemptId,
                                                                 java.util.function.Supplier<ControlPlaneWorkloadClient> clientFactory,
                                                                 int maxMetadataStaleSeconds) {
        AttemptCredentialState state = stateFor(attemptId);
        if (state.revoked) {
            throw state.revocationException();
        }
        FlinkMetadataSnapshotDto existing = state.latestSnapshot;
        if (existing != null && !expired(state)) {
            return existing;
        }

        CompletableFuture<FlinkMetadataSnapshotDto> inflight;
        boolean leader = false;
        synchronized (state) {
            if (state.revoked) {
                throw state.revocationException();
            }
            if (state.latestSnapshot != null && !expired(state)) {
                return state.latestSnapshot;
            }
            if (state.inFlightInitialFetch == null) {
                state.inFlightInitialFetch = new CompletableFuture<>();
                leader = true;
            }
            inflight = state.inFlightInitialFetch;
        }

        if (leader) {
            try {
                FlinkMetadataSnapshotDto loaded = refresh(attemptId, clientFactory.get(), maxMetadataStaleSeconds);
                synchronized (state) {
                    state.inFlightInitialFetch = null;
                }
                inflight.complete(loaded);
                return loaded;
            } catch (Throwable t) {
                synchronized (state) {
                    state.inFlightInitialFetch = null;
                }
                inflight.completeExceptionally(t);
                throw rethrowUnchecked(t);
            }
        } else {
            try {
                return inflight.join();
            } catch (CompletionException ce) {
                throw rethrowUnchecked(ce.getCause() != null ? ce.getCause() : ce);
            }
        }
    }

    public FlinkMetadataSnapshotDto refresh(ControlPlaneClientConfig config) {
        Objects.requireNonNull(config, "config is required");
        return refresh(config.getAttemptId(), config.createClient(), config.getMaxMetadataStaleSeconds());
    }

    public FlinkMetadataSnapshotDto refresh(long attemptId,
                                            ControlPlaneWorkloadClient client,
                                            int maxMetadataStaleSeconds) {
        Objects.requireNonNull(client, "client is required");
        AttemptCredentialState state = stateFor(attemptId);
        if (state.revoked) {
            throw state.revocationException();
        }

        try {
            FlinkMetadataSnapshotDto fresh = client.fetchMetadataSnapshot(attemptId);
            if (fresh == null) {
                throw new ControlPlaneTransientException(null, "Control plane returned null metadata snapshot");
            }
            synchronized (state) {
                if (state.revoked) {
                    throw state.revocationException();
                }
                if (state.latestSnapshot != null && fresh.getSnapshotEpoch() > 0
                        && fresh.getSnapshotEpoch() < state.latestSnapshot.getSnapshotEpoch()) {
                    return getCachedSnapshot(attemptId).orElseThrow();
                }
                state.maxAgeMs = 1000L * (maxMetadataStaleSeconds > 0 ? maxMetadataStaleSeconds
                        : ControlPlaneClientConfig.DEFAULT_MAX_METADATA_STALE_SECONDS);
                state.latestSnapshot = fresh;
                state.lastSuccessfulRefreshMs = clock.getAsLong();
            }
            return fresh;
        } catch (AttemptUnauthorizedException unauthorized) {
            handleRevocation(state, unauthorized);
            throw unauthorized;
        } catch (ControlPlaneTransientException transientEx) {
            FlinkMetadataSnapshotDto cached = state.latestSnapshot;
            if (cached == null) {
                throw transientEx;
            }
            int effectiveMaxStaleSec = maxMetadataStaleSeconds <= 0
                    ? ControlPlaneClientConfig.DEFAULT_MAX_METADATA_STALE_SECONDS
                    : maxMetadataStaleSeconds;
            long maxStaleMs = effectiveMaxStaleSec * 1000L;
            long staleDurationMs = Math.max(0L, clock.getAsLong() - state.lastSuccessfulRefreshMs);
            if (staleDurationMs <= maxStaleMs) {
                LOG.warn("Control plane transient failure for attemptId={}; retaining cached metadata snapshot " +
                                "(staleMs={} <= maxStaleMs={})",
                        attemptId, staleDurationMs, maxStaleMs);
                return cached;
            }
            throw new IllegalStateException(
                    "Control plane metadata snapshot stale duration (" + staleDurationMs
                            + "ms) exceeded maxMetadataStaleSeconds (" + effectiveMaxStaleSec
                            + "s) for attemptId=" + attemptId
            );
        }
    }

    /**
     * Seeds a snapshot directly into transient JVM memory (strictly for isolated unit/MiniCluster tests
     * that do not spin up an HTTP control plane). Never persisted in Flink checkpoints.
     */
    public void seedSnapshotForTesting(long attemptId, FlinkMetadataSnapshotDto snapshot) {
        AttemptCredentialState state = stateFor(attemptId);
        synchronized (state) {
            state.revoked = false;
            state.revocationCause = null;
            state.latestSnapshot = snapshot;
            state.lastSuccessfulRefreshMs = clock.getAsLong();
        }
    }

    public Optional<FlinkMetadataSnapshotDto> getCachedSnapshot(long attemptId) {
        AttemptCredentialState state = statesByAttempt.get(attemptId);
        if (state == null) {
            return Optional.empty();
        }
        if (state.revoked) {
            throw state.revocationException();
        }
        if (expired(state)) {
            throw new IllegalStateException("Metadata expired for attemptId=" + attemptId);
        }
        return Optional.ofNullable(state.latestSnapshot);
    }

    public Optional<ResolvedStorageSpecDto> getLookupDatasource(long attemptId, long datasourceId) {
        FlinkMetadataSnapshotDto snapshot = getCachedSnapshot(attemptId).orElse(null);
        if (snapshot == null || snapshot.getLookupDatasources() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshot.getLookupDatasources().get(datasourceId));
    }

    public Optional<ResolvedStorageSpecDto> getSinkDatasource(long attemptId, long datasourceId) {
        FlinkMetadataSnapshotDto snapshot = getCachedSnapshot(attemptId).orElse(null);
        if (snapshot == null || snapshot.getSinkDatasources() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshot.getSinkDatasources().get(datasourceId));
    }

    public ResolvedStorageSpecDto requireSinkDatasource(long attemptId, long datasourceId) {
        AttemptCredentialState state = statesByAttempt.get(attemptId);
        if (state != null && state.revoked) {
            throw state.revocationException();
        }
        if (state == null || state.latestSnapshot == null) {
            throw new IllegalStateException(
                    "No metadata snapshot loaded in TransientRuntimeCredentialManager for attemptId=" + attemptId);
        }
        Map<Long, ResolvedStorageSpecDto> sinks = getCachedSnapshot(attemptId).orElseThrow().getSinkDatasources();
        ResolvedStorageSpecDto spec = sinks == null ? null : sinks.get(datasourceId);
        if (spec == null) {
            throw new IllegalStateException(
                    "Sink datasourceId=" + datasourceId + " is not authorized or present in snapshot for attemptId=" + attemptId);
        }
        return spec;
    }

    public void registerCloseHook(long attemptId, AutoCloseable hook) {
        if (hook == null) {
            return;
        }
        AttemptCredentialState state = stateFor(attemptId);
        boolean closeImmediately;
        AttemptUnauthorizedException cause = null;
        synchronized (state) {
            closeImmediately = state.revoked;
            if (!closeImmediately) {
                state.closeHooks.add(hook);
            } else {
                cause = state.revocationException();
            }
        }
        if (closeImmediately) {
            safeCloseHook(attemptId, hook);
            throw cause;
        }
    }

    public void unregisterCloseHook(long attemptId, AutoCloseable hook) {
        if (hook == null) {
            return;
        }
        AttemptCredentialState state = statesByAttempt.get(attemptId);
        if (state != null) {
            state.closeHooks.remove(hook);
        }
    }

    public void closeAllExternalResourcesImmediately(long attemptId) {
        AttemptCredentialState state = statesByAttempt.get(attemptId);
        if (state == null) {
            return;
        }
        List<AutoCloseable> hooksToClose;
        synchronized (state) {
            hooksToClose = new ArrayList<>(state.closeHooks);
            state.closeHooks.clear();
        }
        for (AutoCloseable hook : hooksToClose) {
            safeCloseHook(attemptId, hook);
        }
    }

    public boolean isRevoked(long attemptId) {
        AttemptCredentialState state = statesByAttempt.get(attemptId);
        return state != null && state.revoked;
    }

    public void clearAttempt(long attemptId) {
        statesByAttempt.remove(attemptId);
    }

    public void clearAll() {
        statesByAttempt.clear();
        clock = System::currentTimeMillis;
    }

    private boolean expired(AttemptCredentialState state) {
        return state.latestSnapshot != null && clock.getAsLong() - state.lastSuccessfulRefreshMs > state.maxAgeMs;
    }

    public void revoke(long attemptId, AttemptUnauthorizedException rejection) {
        handleRevocation(stateFor(attemptId), rejection);
    }

    private void handleRevocation(AttemptCredentialState state, AttemptUnauthorizedException unauthorized) {
        synchronized (state) {
            if (state.revoked) return;
            state.revoked = true;
            state.revocationCause = unauthorized;
            state.latestSnapshot = null;
        }
        LOG.error("Attempt {} token unauthorized/revoked (HTTP {}); closing all external sinks/lookups immediately!",
                state.attemptId, unauthorized.getHttpStatus());
        closeAllExternalResourcesImmediately(state.attemptId);
    }

    private static void safeCloseHook(long attemptId, AutoCloseable hook) {
        try {
            hook.close();
        } catch (Exception ex) {
            LOG.warn("Error closing external resource hook during revocation for attemptId={}", attemptId);
        }
    }

    private AttemptCredentialState stateFor(long attemptId) {
        if (attemptId <= 0L) {
            throw new IllegalArgumentException("attemptId must be > 0, got: " + attemptId);
        }
        return statesByAttempt.computeIfAbsent(attemptId, AttemptCredentialState::new);
    }

    private static RuntimeException rethrowUnchecked(Throwable t) {
        if (t instanceof RuntimeException re) {
            return re;
        }
        if (t instanceof Error err) {
            throw err;
        }
        return new IllegalStateException(t.getMessage(), t);
    }

    private static final class AttemptCredentialState {
        final long attemptId;
        final Set<AutoCloseable> closeHooks = ConcurrentHashMap.newKeySet();
        volatile FlinkMetadataSnapshotDto latestSnapshot;
        volatile long maxAgeMs = 1000L * ControlPlaneClientConfig.DEFAULT_MAX_METADATA_STALE_SECONDS;
        volatile long lastSuccessfulRefreshMs;
        volatile boolean revoked;
        volatile AttemptUnauthorizedException revocationCause;
        CompletableFuture<FlinkMetadataSnapshotDto> inFlightInitialFetch;

        AttemptCredentialState(long attemptId) {
            this.attemptId = attemptId;
        }

        AttemptUnauthorizedException revocationException() {
            AttemptUnauthorizedException cause = this.revocationCause;
            return cause != null
                    ? cause
                    : new AttemptUnauthorizedException(401, attemptId, "Attempt " + attemptId + " has been revoked");
        }
    }
}
