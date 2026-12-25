package com.bdp.flink.control;

import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;

import java.util.concurrent.TimeUnit;

/** Task-local client. No dependency on the JVM that hosts the broadcast poller. */
public final class WorkloadSession {
    private final ControlPlaneClientConfig config;
    private final ControlPlaneWorkloadClient client;
    private final TransientRuntimeCredentialManager manager = TransientRuntimeCredentialManager.getInstance();
    private final long intervalMs;
    private long lastPollNanos;
    private boolean initialized;

    public WorkloadSession(ControlPlaneClientConfig config, long intervalMs) {
        this.config = config;
        this.client = config.createClient();
        this.intervalMs = Math.max(100L, Math.min(intervalMs, config.getMaxMetadataStaleSeconds() * 500L));
    }

    public long intervalMs() {
        return intervalMs;
    }

    public FlinkMetadataSnapshotDto current() {
        if (!initialized || System.nanoTime() - lastPollNanos >= TimeUnit.MILLISECONDS.toNanos(intervalMs)) {
            return refresh();
        }
        try {
            return manager.getCachedSnapshot(config.getAttemptId()).orElseThrow();
        } catch (IllegalStateException expired) {
            return refresh();
        }
    }

    public FlinkMetadataSnapshotDto refresh() {
        FlinkMetadataSnapshotDto snapshot = manager.refresh(config.getAttemptId(), client,
                config.getMaxMetadataStaleSeconds());
        initialized = true;
        lastPollNanos = System.nanoTime();
        return snapshot;
    }
}
