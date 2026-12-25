package org.apache.flink.connector.kafka.source.reader;

import org.apache.flink.api.connector.source.SourceReaderContext;
import org.apache.flink.connector.kafka.source.metrics.KafkaSourceReaderMetrics;
import org.apache.kafka.clients.consumer.KafkaConsumer;

import java.util.Properties;
import java.util.function.Supplier;

/** Test-only access to the connector's package-private consumer factory. Keep real fetch/position logic. */
public final class ScriptedSplitReader extends KafkaPartitionSplitReader {
    private final Supplier<KafkaConsumer<byte[], byte[]>> factory;

    public ScriptedSplitReader(SourceReaderContext context, KafkaSourceReaderMetrics metrics,
                               Supplier<KafkaConsumer<byte[], byte[]>> factory) {
        super(new Properties(), context, metrics);
        this.factory = factory;
    }

    @Override
    KafkaConsumer<byte[], byte[]> createConsumer(Properties properties) {
        return factory.get();
    }
}
