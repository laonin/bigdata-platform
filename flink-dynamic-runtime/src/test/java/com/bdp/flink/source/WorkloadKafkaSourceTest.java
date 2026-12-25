package com.bdp.flink.source;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.TopicSourceBindingDto;
import org.apache.flink.api.common.eventtime.Watermark;
import org.apache.flink.api.connector.source.ReaderOutput;
import org.apache.flink.api.connector.source.SourceOutput;
import org.apache.flink.api.connector.source.SourceReaderContext;
import org.apache.flink.configuration.Configuration;
import org.apache.flink.connector.base.source.reader.RecordsWithSplitIds;
import org.apache.flink.connector.base.source.reader.synchronization.FutureCompletingBlockingQueue;
import org.apache.flink.connector.kafka.source.metrics.KafkaSourceReaderMetrics;
import org.apache.flink.connector.kafka.source.reader.KafkaRecordEmitter;
import org.apache.flink.connector.kafka.source.reader.KafkaSourceReader;
import org.apache.flink.connector.kafka.source.reader.ScriptedSplitReader;
import org.apache.flink.connector.kafka.source.reader.fetcher.KafkaSourceFetcherManager;
import org.apache.flink.connector.kafka.source.split.KafkaPartitionSplit;
import org.apache.flink.core.io.InputStatus;
import org.apache.flink.metrics.groups.UnregisteredMetricsGroup;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;

class WorkloadKafkaSourceTest {
    private static final TopicPartition TP = new TopicPartition("orders", 0);

    @Test
    void sparseTailDrainsVisibleRowsBeforeMarkerAndContinuesFromLaunchEnd() throws Exception {
        verifyTail(List.of(7L));
    }

    @Test
    void emptyPollNeedsPositionEvidenceEvenWhenNoUserRecordIsEverVisible() throws Exception {
        verifyTail(List.of());
    }

    @Test
    void pollCrossingTheBoundaryDeliversTheLiveRowExactlyOnce() throws Exception {
        verifyTail(List.of(7L, 10L));
    }

    private void verifyTail(List<Long> fetched) throws Exception {
        boolean visible = !fetched.isEmpty();
        var metrics = UnregisteredMetricsGroup.createSourceReaderMetricGroup();
        var context = (SourceReaderContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SourceReaderContext.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "metricGroup" -> metrics;
                    case "getIndexOfSubtask" -> 0;
                    case "getConfiguration" -> new Configuration();
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        var kafkaMetrics = new KafkaSourceReaderMetrics(metrics);
        var queue = new FutureCompletingBlockingQueue<RecordsWithSplitIds<ConsumerRecord<byte[], byte[]>>>();
        var advance = new AtomicBoolean();
        var live = new AtomicBoolean();
        var fetchers = new KafkaSourceFetcherManager(queue, () -> new ScriptedSplitReader(context, kafkaMetrics,
                () -> new KafkaConsumer<byte[], byte[]>(Map.of("bootstrap.servers", "127.0.0.1:1",
                        "enable.auto.commit", false), new ByteArrayDeserializer(), new ByteArrayDeserializer()) {
                    @Override public ConsumerRecords<byte[], byte[]> poll(Duration timeout) {
                        if (assignment().contains(TP)) {
                            long next = position(TP);
                            if (next < 10 && advance.get()) {
                                seek(TP, fetched.contains(10L) ? 11 : 10);
                                return visible ? batch(fetched) : ConsumerRecords.empty();
                            }
                            if (next == 10 && live.get()) {
                                seek(TP, 11);
                                return batch(List.of(10L));
                            }
                        }
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
                        return ConsumerRecords.empty();
                    }
                }), ignored -> {});
        var schema = new BdpKafkaRecordDeserializationSchema(List.of(
                new TopicSourceBindingDto("orders", 10, "orders", "flat-json", "table")));
        var reader = new KafkaSourceReader<>(queue, fetchers, new KafkaRecordEmitter<>(schema),
                new Configuration(), context, kafkaMetrics);
        try (var source = new WorkloadKafkaSource.PositionReader(reader, Map.of("orders:0", 10L))) {
            var output = new Output();
            source.start();
            source.addSplits(List.of(new KafkaPartitionSplit(TP, 4)));
            source.notifyNoMoreSplits();
            output.pollUntil(source, () -> output.polls >= 3);
            assertTrue(output.rows.isEmpty(), "An empty poll below the launch end is not proof");
            assertEquals(4L, source.snapshotState(1).get(0).getStartingOffset());
            advance.set(true);
            output.pollUntil(source, () -> output.rows.size() >= (visible ? 2 : 1));
            assertEquals(visible ? List.of(7L, 9L) : List.of(9L), output.offsets());
            assertEquals(-1L, output.rows.get(output.rows.size() - 1).getDatasourceId());
            assertEquals(10L, source.snapshotState(2).get(0).getStartingOffset());
            live.set(true);
            output.pollUntil(source, () -> output.offsets().contains(10L));
            assertEquals(visible ? List.of(7L, 9L, 10L) : List.of(9L, 10L), output.offsets());
            assertEquals(11L, source.snapshotState(3).get(0).getStartingOffset());
        }
    }

    private static ConsumerRecords<byte[], byte[]> batch(List<Long> offsets) {
        var payload = "{\"table\":\"orders\"}".getBytes(StandardCharsets.UTF_8);
        return new ConsumerRecords<>(Map.of(TP, offsets.stream()
                .map(offset -> new ConsumerRecord<byte[], byte[]>("orders", 0, offset, null, payload)).toList()));
    }

    private static final class Output implements ReaderOutput<UnifiedEvent> {
        final List<UnifiedEvent> rows = new ArrayList<>();
        int polls;

        List<Long> offsets() { return rows.stream().map(UnifiedEvent::getSourceOffset).toList(); }

        void pollUntil(WorkloadKafkaSource.PositionReader reader, java.util.function.BooleanSupplier done)
                throws Exception {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!done.getAsBoolean()) {
                assertTrue(System.nanoTime() < deadline, "Timed out waiting for the Kafka reader");
                reader.isAvailable().get(5, TimeUnit.SECONDS);
                assertNotEquals(InputStatus.END_OF_INPUT, reader.pollNext(this));
                polls++;
            }
        }

        @Override public void collect(UnifiedEvent row) { rows.add(row); }
        @Override public void collect(UnifiedEvent row, long timestamp) { rows.add(row); }
        @Override public SourceOutput<UnifiedEvent> createOutputForSplit(String id) { return this; }
        @Override public void releaseOutputForSplit(String id) {}
        @Override public void emitWatermark(Watermark watermark) {}
        @Override public void markIdle() {}
        @Override public void markActive() {}
    }
}
