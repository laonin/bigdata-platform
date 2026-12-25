package com.bdp.flink.source;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.flink.BdpDynamicFeatureJob;
import com.bdp.flink.control.ControlPlaneClientConfig;
import org.apache.flink.api.common.eventtime.Watermark;
import org.apache.flink.api.connector.source.Boundedness;
import org.apache.flink.api.connector.source.ReaderOutput;
import org.apache.flink.api.connector.source.Source;
import org.apache.flink.api.connector.source.SourceEvent;
import org.apache.flink.api.connector.source.SourceReader;
import org.apache.flink.api.connector.source.SourceReaderContext;
import org.apache.flink.api.connector.source.SourceOutput;
import org.apache.flink.api.connector.source.SplitEnumerator;
import org.apache.flink.api.connector.source.SplitEnumeratorContext;
import org.apache.flink.connector.kafka.source.KafkaSource;
import org.apache.flink.connector.kafka.source.enumerator.KafkaSourceEnumState;
import org.apache.flink.connector.kafka.source.enumerator.KafkaSourceEnumStateSerializer;
import org.apache.flink.connector.kafka.source.enumerator.initializer.OffsetsInitializer;
import org.apache.flink.connector.kafka.source.enumerator.subscriber.KafkaSubscriber;
import org.apache.flink.connector.kafka.source.split.KafkaPartitionSplit;
import org.apache.flink.connector.kafka.source.split.KafkaPartitionSplitSerializer;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.core.io.SimpleVersionedSerializer;
import org.apache.kafka.clients.consumer.OffsetResetStrategy;
import org.apache.kafka.common.TopicPartition;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;

/**
 * Only the launch identity crosses the JobGraph boundary. Both the JobManager enumerator and
 * TaskManager readers construct the native KafkaSource locally, including after recovery.
 */
public final class WorkloadKafkaSource implements Source<UnifiedEvent, KafkaPartitionSplit, KafkaSourceEnumState> {
    private static final long serialVersionUID = 1L;
    private final ControlPlaneClientConfig config;
    private final String group;
    private final String fallback;
    private final String cluster;
    private final int clusterVersion;
    private final Long cutoff;
    private final long skew;
    private final long lookback;
    private final long job;
    private final Long start;
    private final Map<String, Long> ends;
    private final Map<String, Binding> bindings;

    private record Binding(long datasourceId, String format, String discriminator) implements java.io.Serializable {}

    public WorkloadKafkaSource(FlinkBootstrapSpecDto bootstrap, ControlPlaneClientConfig config,
                               String group, String fallback) {
        BdpDynamicFeatureJob.validateBootstrapSpec(bootstrap);
        if (config.getAttemptId() != bootstrap.getAttemptId()) throw new IllegalArgumentException("ATTEMPT_MISMATCH");
        this.config = config;
        this.group = group;
        this.fallback = fallback;
        job = bootstrap.getJobId();
        cluster = bootstrap.getKafkaClusterCode();
        clusterVersion = bootstrap.getKafkaConfigVersion();
        cutoff = bootstrap.getCutoverTs();
        skew = bootstrap.getMaxOutOfOrdernessMs();
        lookback = bootstrap.getMaxWindowLookbackMs();
        start = bootstrap.getReplayStartTimestampMs();
        ends = Map.copyOf(bootstrap.getEndOffsetsAtLaunch());
        bindings = launchBindings(bootstrap);
    }

    private static Map<String, Binding> launchBindings(FlinkBootstrapSpecDto bootstrap) {
        Map<String, Binding> result = new HashMap<>();
        bootstrap.getTopicBindings().forEach(b -> result.put(b.getTopic().trim(),
                new Binding(b.getDatasourceId(), b.getEventFormat().trim(), b.getDiscriminatorField())));
        return Map.copyOf(result);
    }

    private KafkaSource<UnifiedEvent> resolve() {
        FlinkBootstrapSpecDto bootstrap = config.createClient().fetchBootstrapSpec();
        BdpDynamicFeatureJob.validateBootstrapSpec(bootstrap);
        if (job != bootstrap.getJobId() || !Objects.equals(cluster, bootstrap.getKafkaClusterCode())
                || clusterVersion != bootstrap.getKafkaConfigVersion() || !Objects.equals(cutoff, bootstrap.getCutoverTs())
                || skew != bootstrap.getMaxOutOfOrdernessMs() || lookback != bootstrap.getMaxWindowLookbackMs()
                || !bindings.equals(launchBindings(bootstrap)) || !Objects.equals(start, bootstrap.getReplayStartTimestampMs())
                || !ends.equals(bootstrap.getEndOffsetsAtLaunch())) {
            throw new IllegalStateException("KAFKA_LAUNCH_MISMATCH");
        }
        Properties props = new Properties();
        props.putAll(bootstrap.getKafkaClientProperties());
        if (props.getProperty("bootstrap.servers", "").isBlank()) {
            throw new IllegalArgumentException("KAFKA_BOOTSTRAP_MISSING");
        }
        String groupId = group == null || group.isBlank()
                ? props.getProperty("group.id", "bdp-dynamic-feature-job-" + job) : group.trim();
        KafkaSubscriber subscriber = KafkaSubscriber.getTopicListSubscriber(bindings.keySet().stream().sorted().toList());
        return KafkaSource.<UnifiedEvent>builder()
                .setProperties(props)
                .setGroupId(groupId)
                .setKafkaSubscriber(admin -> {
                    var partitions = subscriber.getSubscribedTopicPartitions(admin);
                    if (!ends.isEmpty() && (partitions.size() != ends.size() || partitions.stream()
                            .anyMatch(tp -> !ends.containsKey(tp.topic() + ":" + tp.partition())))) {
                        throw new IllegalStateException("KAFKA_PARTITION_SNAPSHOT_MISMATCH");
                    }
                    return partitions;
                })
                .setStartingOffsets(new ConcreteOffsets(BdpDynamicFeatureJob.resolveBootstrapStartingOffsets(bootstrap, fallback)))
                .setProperty("enable.auto.commit", "false")
                .setProperty("commit.offsets.on.checkpoint", "true")
                .setDeserializer(new BdpKafkaRecordDeserializationSchema(bootstrap.getTopicBindings()))
                .build();
    }

    @Override public Boundedness getBoundedness() { return Boundedness.CONTINUOUS_UNBOUNDED; }
    @Override public SimpleVersionedSerializer<KafkaPartitionSplit> getSplitSerializer() {
        return new KafkaPartitionSplitSerializer();
    }
    @Override public SimpleVersionedSerializer<KafkaSourceEnumState> getEnumeratorCheckpointSerializer() {
        return new KafkaSourceEnumStateSerializer();
    }
    @Override public SplitEnumerator<KafkaPartitionSplit, KafkaSourceEnumState> createEnumerator(
            SplitEnumeratorContext<KafkaPartitionSplit> context) {
        return resolve().createEnumerator(context);
    }
    @Override public SplitEnumerator<KafkaPartitionSplit, KafkaSourceEnumState> restoreEnumerator(
            SplitEnumeratorContext<KafkaPartitionSplit> context, KafkaSourceEnumState checkpoint) throws Exception {
        return resolve().restoreEnumerator(context, checkpoint);
    }

    @Override
    public SourceReader<UnifiedEvent, KafkaPartitionSplit> createReader(SourceReaderContext context) throws Exception {
        return new PositionReader(resolve().createReader(context), ends);
    }

    /** Resolve special Kafka markers once, so even idle partitions have an exact assigned position. */
    static final class ConcreteOffsets implements OffsetsInitializer {
        private static final long serialVersionUID = 1L;
        private final OffsetsInitializer delegate;
        ConcreteOffsets(OffsetsInitializer delegate) { this.delegate = delegate; }
        @Override public OffsetResetStrategy getAutoOffsetResetStrategy() { return delegate.getAutoOffsetResetStrategy(); }
        @Override public Map<TopicPartition, Long> getPartitionOffsets(Collection<TopicPartition> partitions,
                                                                      PartitionOffsetsRetriever retriever) {
            Map<TopicPartition, Long> result = new HashMap<>(delegate.getPartitionOffsets(partitions, retriever));
            List<TopicPartition> committed = partitions.stream()
                    .filter(tp -> result.get(tp) == KafkaPartitionSplit.COMMITTED_OFFSET).toList();
            if (!committed.isEmpty()) {
                var offsets = retriever.committedOffsets(committed);
                committed.forEach(tp -> result.put(tp, offsets.getOrDefault(tp,
                        getAutoOffsetResetStrategy() == OffsetResetStrategy.EARLIEST
                                ? KafkaPartitionSplit.EARLIEST_OFFSET : KafkaPartitionSplit.LATEST_OFFSET)));
            }
            List<TopicPartition> earliest = partitions.stream()
                    .filter(tp -> result.get(tp) == KafkaPartitionSplit.EARLIEST_OFFSET).toList();
            List<TopicPartition> latest = partitions.stream()
                    .filter(tp -> result.get(tp) == KafkaPartitionSplit.LATEST_OFFSET).toList();
            if (!earliest.isEmpty()) result.putAll(retriever.beginningOffsets(earliest));
            if (!latest.isEmpty()) result.putAll(retriever.endOffsets(latest));
            return result;
        }
    }

    /**
     * Read [start, launchEnd) as a bounded prefix. KafkaPartitionSplitReader checks
     * consumer.position() against the stopping offset after every poll, including empty polls.
     * SourceReaderBase releases the split output only after draining the entire fetch. Hand off
     * to the live split in that same mailbox turn so a checkpoint never loses the partition.
     */
    static final class PositionReader implements SourceReader<UnifiedEvent, KafkaPartitionSplit> {
        private final SourceReader<UnifiedEvent, KafkaPartitionSplit> reader;
        private final Map<String, Long> ends;
        private final ArrayDeque<UnifiedEvent> positions = new ArrayDeque<>();
        private final Map<String, KafkaPartitionSplit> replay = new HashMap<>();
        private final List<KafkaPartitionSplit> continuations = new ArrayList<>();
        private CompletableFuture<Void> assigned = new CompletableFuture<>();

        PositionReader(SourceReader<UnifiedEvent, KafkaPartitionSplit> reader, Map<String, Long> ends) {
            this.reader = reader;
            this.ends = ends;
        }

        @Override public void addSplits(List<KafkaPartitionSplit> splits) {
            List<KafkaPartitionSplit> assignedSplits = new ArrayList<>(splits.size());
            for (var split : splits) {
                Long end = ends.get(split.getTopic() + ":" + split.getPartition());
                if (end == null) {
                    assignedSplits.add(split);
                } else if (split.getStartingOffset() >= end) {
                    // A snapshot may have captured the last row before the prefix was released.
                    assignedSplits.add(new KafkaPartitionSplit(split.getTopicPartition(), split.getStartingOffset()));
                    positions.add(BdpKafkaRecordDeserializationSchema.position(
                            split.getTopic(), split.getPartition(), split.getStartingOffset()));
                } else {
                    var prefix = new KafkaPartitionSplit(split.getTopicPartition(), split.getStartingOffset(), end);
                    replay.put(prefix.splitId(), prefix);
                    assignedSplits.add(prefix);
                }
            }
            reader.addSplits(assignedSplits);
            if (!positions.isEmpty()) assigned.complete(null);
        }

        @Override public InputStatus pollNext(ReaderOutput<UnifiedEvent> output) throws Exception {
            if (positions.isEmpty()) {
                if (replay.isEmpty()) return reader.pollNext(output);
                InputStatus status = reader.pollNext(new ReplayOutput(output));
                if (continuations.isEmpty()) return status;
                reader.addSplits(List.copyOf(continuations));
                continuations.clear();
                return InputStatus.MORE_AVAILABLE;
            }
            output.collect(positions.remove());
            if (positions.isEmpty()) assigned = new CompletableFuture<>();
            return InputStatus.MORE_AVAILABLE;
        }

        private final class ReplayOutput implements ReaderOutput<UnifiedEvent> {
            private final ReaderOutput<UnifiedEvent> output;

            ReplayOutput(ReaderOutput<UnifiedEvent> output) { this.output = output; }

            @Override public void releaseOutputForSplit(String id) {
                var prefix = replay.remove(id);
                if (prefix != null) {
                    long end = prefix.getStoppingOffset().orElseThrow();
                    output.collect(BdpKafkaRecordDeserializationSchema.position(
                            prefix.getTopic(), prefix.getPartition(), end));
                    // Explicitly replace the cached stopping offset when reusing the same fetcher.
                    continuations.add(new KafkaPartitionSplit(prefix.getTopicPartition(), end, Long.MAX_VALUE));
                }
                output.releaseOutputForSplit(id);
            }

            @Override public SourceOutput<UnifiedEvent> createOutputForSplit(String id) {
                return output.createOutputForSplit(id);
            }
            @Override public void collect(UnifiedEvent event) { output.collect(event); }
            @Override public void collect(UnifiedEvent event, long timestamp) { output.collect(event, timestamp); }
            @Override public void emitWatermark(Watermark watermark) { output.emitWatermark(watermark); }
            @Override public void markIdle() { output.markIdle(); }
            @Override public void markActive() { output.markActive(); }
        }
        @Override public CompletableFuture<Void> isAvailable() {
            return positions.isEmpty() ? reader.isAvailable().applyToEither(assigned, v -> v) : assigned;
        }
        @Override public void start() { reader.start(); }
        @Override public void close() throws Exception { reader.close(); }
        @Override public List<KafkaPartitionSplit> snapshotState(long id) { return reader.snapshotState(id); }
        @Override public void notifyNoMoreSplits() { reader.notifyNoMoreSplits(); }
        @Override public void handleSourceEvents(SourceEvent event) { reader.handleSourceEvents(event); }
        @Override public void notifyCheckpointComplete(long id) throws Exception { reader.notifyCheckpointComplete(id); }
        @Override public void notifyCheckpointAborted(long id) throws Exception { reader.notifyCheckpointAborted(id); }
        @Override public void pauseOrResumeSplits(Collection<String> pause, Collection<String> resume) {
            reader.pauseOrResumeSplits(pause, resume);
        }
    }
}
