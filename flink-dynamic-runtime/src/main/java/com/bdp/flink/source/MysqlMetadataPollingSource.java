package com.bdp.flink.source;

import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.control.MysqlMetadataPoller;
import org.apache.flink.api.connector.source.*;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.core.io.SimpleVersionedSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/**
 * Task 3.1: Flink 2.3.1 FLIP-27 Source polling MySQL metadata every 5-10 seconds (configurable)
 * without using deprecated/removed Flink 1.x SourceFunction APIs.
 *
 * Supports both CONTINUOUS_UNBOUNDED (production streaming) and BOUNDED (maxPolls > 0 for tests).
 */
public class MysqlMetadataPollingSource implements Source<ControlBroadcastEvent, MysqlMetadataPollingSource.SinglePollerSplit, MysqlMetadataPollingSource.PollerCheckpoint> {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(MysqlMetadataPollingSource.class);

    private final String jdbcUrl;
    private final String username;
    private final String password;
    private final long pollIntervalMs;
    private final int maxPolls; // <= 0 means unbounded continuous polling
    private final Set<Long> boundDatasourceIds;

    public MysqlMetadataPollingSource(String jdbcUrl,
                                      String username,
                                      String password,
                                      long pollIntervalMs,
                                      int maxPolls,
                                      Set<Long> boundDatasourceIds) {
        this.jdbcUrl = Objects.requireNonNull(jdbcUrl, "jdbcUrl is required");
        this.username = username == null ? "" : username;
        this.password = password == null ? "" : password;
        this.pollIntervalMs = Math.max(200L, pollIntervalMs);
        this.maxPolls = maxPolls;
        this.boundDatasourceIds = boundDatasourceIds == null ? Collections.emptySet() : new LinkedHashSet<>(boundDatasourceIds);
    }

    public static MysqlMetadataPollingSource continuous(String jdbcUrl, String username, String password, long pollIntervalMs) {
        return new MysqlMetadataPollingSource(jdbcUrl, username, password, pollIntervalMs, 0, Collections.emptySet());
    }

    public static MysqlMetadataPollingSource bounded(String jdbcUrl, String username, String password, long pollIntervalMs, int maxPolls) {
        return new MysqlMetadataPollingSource(jdbcUrl, username, password, pollIntervalMs, Math.max(1, maxPolls), Collections.emptySet());
    }

    @Override
    public Boundedness getBoundedness() {
        return maxPolls > 0 ? Boundedness.BOUNDED : Boundedness.CONTINUOUS_UNBOUNDED;
    }

    @Override
    public SplitEnumerator<SinglePollerSplit, PollerCheckpoint> createEnumerator(SplitEnumeratorContext<SinglePollerSplit> enumContext) {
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
        return new PollingSourceReader(readerContext, jdbcUrl, username, password, pollIntervalMs, maxPolls, boundDatasourceIds);
    }

    // ==================== FLIP-27 Split & Checkpoint ====================

    public static class SinglePollerSplit implements SourceSplit, Serializable {
        private static final long serialVersionUID = 1L;
        private final String id;

        public SinglePollerSplit(String id) {
            this.id = id;
        }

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
        @Override
        public int getVersion() { return 1; }

        @Override
        public byte[] serialize(SinglePollerSplit split) throws IOException {
            return split.splitId().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        @Override
        public SinglePollerSplit deserialize(int version, byte[] serialized) throws IOException {
            return new SinglePollerSplit(new String(serialized, java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static class CheckpointSerializer implements SimpleVersionedSerializer<PollerCheckpoint> {
        @Override
        public int getVersion() { return 1; }

        @Override
        public byte[] serialize(PollerCheckpoint cp) {
            return new byte[]{(byte) (cp.assigned ? 1 : 0)};
        }

        @Override
        public PollerCheckpoint deserialize(int version, byte[] serialized) {
            return new PollerCheckpoint(serialized != null && serialized.length > 0 && serialized[0] == 1);
        }
    }

    // ==================== FLIP-27 Enumerator ====================

    private static class SinglePollerEnumerator implements SplitEnumerator<SinglePollerSplit, PollerCheckpoint> {
        private final SplitEnumeratorContext<SinglePollerSplit> context;
        private boolean assigned;

        SinglePollerEnumerator(SplitEnumeratorContext<SinglePollerSplit> context, boolean assigned) {
            this.context = context;
            this.assigned = assigned;
        }

        @Override
        public void start() {
            // Wait for reader registration
        }

        @Override
        public void handleSplitRequest(int subtaskId, String requesterHostname) {
            assignIfNeeded(subtaskId);
        }

        @Override
        public void addSplitsBack(List<SinglePollerSplit> splits, int subtaskId) {
            if (splits != null && !splits.isEmpty()) {
                this.assigned = false;
            }
        }

        @Override
        public void addReader(int subtaskId) {
            assignIfNeeded(subtaskId);
        }

        private void assignIfNeeded(int subtaskId) {
            if (!assigned && subtaskId == 0) {
                context.assignSplit(new SinglePollerSplit("mysql-meta-poller-0"), subtaskId);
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

    // ==================== FLIP-27 SourceReader ====================

    private static class PollingSourceReader implements SourceReader<ControlBroadcastEvent, SinglePollerSplit> {
        private final SourceReaderContext context;
        private final MysqlMetadataPoller poller;
        private final long pollIntervalMs;
        private final int maxPolls;

        private final Deque<ControlBroadcastEvent> buffer = new ArrayDeque<>();
        private SinglePollerSplit activeSplit;
        private boolean noMoreSplits;
        private int pollsExecuted = 0;
        private long nextPollTimeMs = 0L;

        PollingSourceReader(SourceReaderContext context,
                            String jdbcUrl,
                            String username,
                            String password,
                            long pollIntervalMs,
                            int maxPolls,
                            Set<Long> boundDatasourceIds) {
            this.context = context;
            this.poller = new MysqlMetadataPoller(jdbcUrl, username, password, boundDatasourceIds);
            this.pollIntervalMs = pollIntervalMs;
            this.maxPolls = maxPolls;
        }

        @Override
        public void start() {
            context.sendSplitRequest();
        }

        @Override
        public InputStatus pollNext(ReaderOutput<ControlBroadcastEvent> output) {
            if (!buffer.isEmpty()) {
                output.collect(buffer.pollFirst());
                return buffer.isEmpty() ? InputStatus.NOTHING_AVAILABLE : InputStatus.MORE_AVAILABLE;
            }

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

            try {
                List<ControlBroadcastEvent> batch = poller.pollOnce();
                pollsExecuted++;
                nextPollTimeMs = System.currentTimeMillis() + pollIntervalMs;
                if (!batch.isEmpty()) {
                    buffer.addAll(batch);
                    output.collect(buffer.pollFirst());
                    return buffer.isEmpty() ? InputStatus.NOTHING_AVAILABLE : InputStatus.MORE_AVAILABLE;
                }
            } catch (Exception ex) {
                LOG.error("MySQL metadata poll failed (will retry next interval): {}", ex.getMessage(), ex);
                pollsExecuted++;
                nextPollTimeMs = System.currentTimeMillis() + pollIntervalMs;
            }

            if (maxPolls > 0 && pollsExecuted >= maxPolls) {
                return InputStatus.END_OF_INPUT;
            }
            return InputStatus.NOTHING_AVAILABLE;
        }

        @Override
        public List<SinglePollerSplit> snapshotState(long checkpointId) {
            return activeSplit == null ? Collections.emptyList() : Collections.singletonList(activeSplit);
        }

        @Override
        public CompletableFuture<Void> isAvailable() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void addSplits(List<SinglePollerSplit> splits) {
            if (splits != null && !splits.isEmpty()) {
                this.activeSplit = splits.get(0);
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
