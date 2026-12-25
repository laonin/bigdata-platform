package com.bdp.flink.source;

import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.ControlPlaneClientConfig;
import com.bdp.flink.control.HttpMetadataPoller;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.flink.api.connector.source.Boundedness;
import org.apache.flink.api.connector.source.ReaderOutput;
import org.apache.flink.api.connector.source.Source;
import org.apache.flink.api.connector.source.SourceReader;
import org.apache.flink.api.connector.source.SourceReaderContext;
import org.apache.flink.api.connector.source.SourceSplit;
import org.apache.flink.api.connector.source.SplitEnumerator;
import org.apache.flink.api.connector.source.SplitEnumeratorContext;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.core.io.SimpleVersionedSerializer;

import java.io.IOException;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Flink 2.3.1 FLIP-27 control-plane metadata polling source using authenticated HTTP/HTTPS
 * workload endpoints ({@code GET /api/v1/internal/flink/attempts/{attemptId}/metadata-snapshot}).
 * <p>
 * Security & fault-tolerance behavior:
 * <ul>
 *   <li>Contains ZERO embedded credentials in source/split/checkpoint state.</li>
 *   <li>Refreshes {@link com.bdp.flink.control.TransientRuntimeCredentialManager} on each poll cycle.</li>
 *   <li>Retains cached metadata on transient {@code 5xx}/timeouts up to {@code maxMetadataStaleSeconds}.</li>
 *   <li>Immediately propagates {@link com.bdp.flink.control.AttemptUnauthorizedException} on HTTP
 *       {@code 401}/{@code 403} (after {@code TransientRuntimeCredentialManager} closes all external
 *       sinks/lookups) to terminate the Flink job without delay.</li>
 * </ul>
 */
public class HttpMetadataPollingSource implements Source<
        ControlBroadcastEvent,
        HttpMetadataPollingSource.SinglePollerSplit,
        HttpMetadataPollingSource.PollerCheckpoint> {
    private static final long serialVersionUID = 1L;

    private final ControlPlaneClientConfig clientConfig;
    private final long pollIntervalMs;
    private final int maxPolls;

    public HttpMetadataPollingSource(ControlPlaneClientConfig clientConfig,
                                     long pollIntervalMs,
                                     int maxPolls) {
        this.clientConfig = Objects.requireNonNull(clientConfig, "clientConfig is required");
        this.pollIntervalMs = Math.max(100L, pollIntervalMs <= 0 ? 5_000L : pollIntervalMs);
        this.maxPolls = maxPolls;
    }

    public static HttpMetadataPollingSource continuous(ControlPlaneClientConfig clientConfig, long pollIntervalMs) {
        return new HttpMetadataPollingSource(clientConfig, pollIntervalMs, 0);
    }

    public static HttpMetadataPollingSource bounded(ControlPlaneClientConfig clientConfig,
                                                    long pollIntervalMs,
                                                    int maxPolls) {
        return new HttpMetadataPollingSource(clientConfig, pollIntervalMs, Math.max(1, maxPolls));
    }

    @Override
    public Boundedness getBoundedness() {
        return maxPolls > 0 ? Boundedness.BOUNDED : Boundedness.CONTINUOUS_UNBOUNDED;
    }

    @Override
    public SplitEnumerator<SinglePollerSplit, PollerCheckpoint> createEnumerator(
            SplitEnumeratorContext<SinglePollerSplit> enumContext) {
        return new SinglePollerEnumerator(enumContext, false);
    }

    @Override
    public SplitEnumerator<SinglePollerSplit, PollerCheckpoint> restoreEnumerator(
            SplitEnumeratorContext<SinglePollerSplit> enumContext,
            PollerCheckpoint checkpoint) {
        return new SinglePollerEnumerator(enumContext, checkpoint != null && checkpoint.assigned);
    }

    @Override
    public SimpleVersionedSerializer<SinglePollerSplit> getSplitSerializer() {
        return new SplitSerializer();
    }

    @Override
    public SimpleVersionedSerializer<PollerCheckpoint> getEnumeratorCheckpointSerializer() {
        return new CheckpointSerializer();
    }

    @Override
    public SourceReader<ControlBroadcastEvent, SinglePollerSplit> createReader(SourceReaderContext readerContext) {
        return new PollingSourceReader(readerContext, clientConfig, pollIntervalMs, maxPolls);
    }

    public static class SinglePollerSplit implements SourceSplit, Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;

        private final HttpMetadataPoller.Snapshot snapshot;

        public SinglePollerSplit(String id) {
            // Keep a fresh cursor distinct from a restored v1 split.
            this(id, HttpMetadataPoller.Snapshot.empty());
        }

        public SinglePollerSplit(String id, HttpMetadataPoller.Snapshot snapshot) {
            this.id = id;
            this.snapshot = snapshot;
        }

        public HttpMetadataPoller.Snapshot snapshot() { return snapshot; }

        @Override
        public String splitId() {
            return id;
        }
    }

    public static class PollerCheckpoint implements Serializable {
        private static final long serialVersionUID = 1L;
        final boolean assigned;

        public PollerCheckpoint(boolean assigned) {
            this.assigned = assigned;
        }
    }

    private static class SplitSerializer implements SimpleVersionedSerializer<SinglePollerSplit> {
        private static final ObjectMapper JSON = new ObjectMapper();
        private record Payload(String id, HttpMetadataPoller.Snapshot snapshot) {}

        @Override
        public int getVersion() {
            return 2;
        }

        @Override
        public byte[] serialize(SinglePollerSplit split) throws IOException {
            return JSON.writeValueAsBytes(new Payload(split.splitId(), split.snapshot()));
        }

        @Override
        public SinglePollerSplit deserialize(int version, byte[] serialized) throws IOException {
            if (version == 1) return new SinglePollerSplit(new String(serialized, StandardCharsets.UTF_8), null);
            if (version != 2) throw new IOException("Unsupported poller split version " + version);
            var payload = JSON.readValue(serialized, Payload.class);
            return new SinglePollerSplit(payload.id(), payload.snapshot());
        }
    }

    private static class CheckpointSerializer implements SimpleVersionedSerializer<PollerCheckpoint> {
        @Override
        public int getVersion() {
            return 1;
        }

        @Override
        public byte[] serialize(PollerCheckpoint cp) {
            return new byte[]{(byte) (cp.assigned ? 1 : 0)};
        }

        @Override
        public PollerCheckpoint deserialize(int version, byte[] serialized) {
            return new PollerCheckpoint(serialized != null && serialized.length > 0 && serialized[0] == 1);
        }
    }

    private static class SinglePollerEnumerator implements SplitEnumerator<SinglePollerSplit, PollerCheckpoint> {
        private final SplitEnumeratorContext<SinglePollerSplit> context;
        private boolean assigned;
        private SinglePollerSplit pending = new SinglePollerSplit("http-meta-poller-v2-0");

        SinglePollerEnumerator(SplitEnumeratorContext<SinglePollerSplit> context, boolean assigned) {
            this.context = context;
            this.assigned = assigned;
        }

        @Override
        public void start() {
        }

        @Override
        public void handleSplitRequest(int subtaskId, String requesterHostname) {
            assignIfNeeded(subtaskId);
        }

        @Override
        public void addSplitsBack(List<SinglePollerSplit> splits, int subtaskId) {
            if (splits != null && !splits.isEmpty()) {
                pending = splits.get(0);
                this.assigned = false;
            }
        }

        @Override
        public void addReader(int subtaskId) {
            assignIfNeeded(subtaskId);
        }

        private void assignIfNeeded(int subtaskId) {
            if (!assigned && subtaskId == 0) {
                context.assignSplit(pending, subtaskId);
                context.signalNoMoreSplits(subtaskId);
                assigned = true;
            } else {
                context.signalNoMoreSplits(subtaskId);
            }
        }

        @Override
        public PollerCheckpoint snapshotState(long checkpointId) {
            return new PollerCheckpoint(assigned);
        }

        @Override
        public void close() {
        }
    }

    private static class PollingSourceReader implements SourceReader<ControlBroadcastEvent, SinglePollerSplit> {
        private final SourceReaderContext context;
        private final HttpMetadataPoller poller;
        private final long pollIntervalMs;
        private final int maxPolls;

        private SinglePollerSplit activeSplit;
        private boolean noMoreSplits;
        private int pollsExecuted = 0;
        private long nextPollTimeMs = 0L;

        PollingSourceReader(SourceReaderContext context,
                            ControlPlaneClientConfig clientConfig,
                            long pollIntervalMs,
                            int maxPolls) {
            this.context = context;
            this.poller = new HttpMetadataPoller(clientConfig);
            this.pollIntervalMs = pollIntervalMs;
            this.maxPolls = maxPolls;
        }

        @Override
        public void start() {
            context.sendSplitRequest();
        }

        @Override
        public InputStatus pollNext(ReaderOutput<ControlBroadcastEvent> output) throws IOException {
            if (activeSplit == null) {
                return noMoreSplits ? InputStatus.END_OF_INPUT : InputStatus.NOTHING_AVAILABLE;
            }

            if (maxPolls > 0 && pollsExecuted >= maxPolls) {
                return InputStatus.END_OF_INPUT;
            }

            long now = System.currentTimeMillis();
            if (now < nextPollTimeMs) {
                try {
                    Thread.sleep(Math.min(100L, nextPollTimeMs - now));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                return InputStatus.NOTHING_AVAILABLE;
            }

            // NOTE: AttemptUnauthorizedException (401/403) and fatal stale-exceeded IllegalStateException
            // MUST NOT be caught/swallowed here; let them abort the Flink task immediately!
            List<ControlBroadcastEvent> batch = poller.pollOnce();
            pollsExecuted++;
            nextPollTimeMs = System.currentTimeMillis() + pollIntervalMs;
            // Emit the full diff in one mailbox turn. A checkpoint must never persist
            // a cursor that already includes controls still waiting in a local queue.
            for (var event : batch) output.collect(event);

            if (maxPolls > 0 && pollsExecuted >= maxPolls) {
                return InputStatus.END_OF_INPUT;
            }
            return InputStatus.NOTHING_AVAILABLE;
        }

        @Override
        public List<SinglePollerSplit> snapshotState(long checkpointId) {
            return activeSplit == null ? Collections.emptyList() : Collections.singletonList(
                    new SinglePollerSplit(activeSplit.splitId(), poller.snapshotState()));
        }

        @Override
        public CompletableFuture<Void> isAvailable() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void addSplits(List<SinglePollerSplit> splits) {
            if (splits != null && !splits.isEmpty()) {
                this.activeSplit = splits.get(0);
                poller.restoreState(activeSplit.snapshot(), maxPolls == 0);
            }
        }

        @Override
        public void notifyNoMoreSplits() {
            this.noMoreSplits = true;
        }

        @Override
        public void close() {
        }
    }
}
