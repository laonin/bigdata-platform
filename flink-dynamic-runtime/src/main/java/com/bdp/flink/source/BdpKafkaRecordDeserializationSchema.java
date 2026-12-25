package com.bdp.flink.source;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.TopicSourceBindingDto;
import com.bdp.common.spi.parser.EventFormatParser;
import com.bdp.common.spi.parser.EventFormatParserRegistry;
import com.bdp.flink.parser.DefaultEventFormatParsers;
import org.apache.flink.api.common.serialization.DeserializationSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.connector.kafka.source.reader.deserializer.KafkaRecordDeserializationSchema;
import org.apache.flink.util.Collector;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Multi-topic FLIP-27 {@link KafkaRecordDeserializationSchema} mapping each Kafka
 * {@link ConsumerRecord#topic()} to its authoritative {@link TopicSourceBindingDto}
 * ({@code datasourceId}, {@code eventFormat}, {@code discriminatorField}) and stamping
 * {@code sourceTopic}, {@code sourcePartition}, {@code sourceOffset}, and
 * {@code kafkaRecordTimestampMs} onto every emitted {@link UnifiedEvent}.
 */
public class BdpKafkaRecordDeserializationSchema implements KafkaRecordDeserializationSchema<UnifiedEvent> {
    private static final long serialVersionUID = 1L;
    private static final Logger LOG = LoggerFactory.getLogger(BdpKafkaRecordDeserializationSchema.class);

    private final Map<String, TopicSourceBindingDto> bindingsByTopic;
    private transient EventFormatParserRegistry parserRegistry;
    private final Map<String, Long> pendingEnds;

    public BdpKafkaRecordDeserializationSchema(List<TopicSourceBindingDto> topicBindings) {
        this(topicBindings, Map.of());
    }

    /** Record-based fallback for standalone callers. WorkloadKafkaSource owns its split markers. */
    public BdpKafkaRecordDeserializationSchema(List<TopicSourceBindingDto> topicBindings, Map<String, Long> ends) {
        this.bindingsByTopic = validateAndIndexBindings(topicBindings);
        this.pendingEnds = new LinkedHashMap<>(ends);
    }

    public static Map<String, TopicSourceBindingDto> validateAndIndexBindings(List<TopicSourceBindingDto> bindings) {
        if (bindings == null || bindings.isEmpty()) {
            throw new IllegalArgumentException("Kafka topicBindings must not be empty");
        }
        Map<String, TopicSourceBindingDto> indexed = new LinkedHashMap<>();
        EventFormatParserRegistry validationRegistry = DefaultEventFormatParsers.createDefaultRegistry();

        for (TopicSourceBindingDto binding : bindings) {
            if (binding == null) {
                throw new IllegalArgumentException("TopicSourceBindingDto entry must not be null");
            }
            String topic = binding.getTopic() == null ? "" : binding.getTopic().trim();
            if (topic.isEmpty()) {
                throw new IllegalArgumentException("TopicSourceBindingDto.topic must not be blank");
            }
            if (binding.getDatasourceId() <= 0L) {
                throw new IllegalArgumentException(
                        "TopicSourceBindingDto.datasourceId must be > 0 for topic '" + topic
                                + "', got: " + binding.getDatasourceId());
            }
            String format = binding.getEventFormat() == null ? "" : binding.getEventFormat().trim();
            if (format.isEmpty()) {
                throw new IllegalArgumentException(
                        "TopicSourceBindingDto.eventFormat must not be blank for topic '" + topic + "'");
            }
            validationRegistry.requireParser(format);

            if (indexed.containsKey(topic)) {
                throw new IllegalArgumentException("Duplicate Kafka topic binding is forbidden: " + topic);
            }
            TopicSourceBindingDto copy = new TopicSourceBindingDto(
                    topic,
                    binding.getDatasourceId(),
                    binding.getDatasourceCode(),
                    format,
                    binding.getDiscriminatorField()
            );
            indexed.put(topic, copy);
        }
        return Collections.unmodifiableMap(indexed);
    }

    public Map<String, TopicSourceBindingDto> getBindingsByTopic() {
        return bindingsByTopic;
    }

    @Override
    public void open(DeserializationSchema.InitializationContext context) {
        this.parserRegistry = DefaultEventFormatParsers.createDefaultRegistry();
    }

    @Override
    public void deserialize(ConsumerRecord<byte[], byte[]> record, Collector<UnifiedEvent> out) {
        if (record == null) return;
        TopicSourceBindingDto binding = bindingsByTopic.get(record.topic());
        if (binding == null) {
            throw new IllegalArgumentException("Received Kafka record from unbound topic: " + record.topic());
        }
        if (parserRegistry == null) {
            parserRegistry = DefaultEventFormatParsers.createDefaultRegistry();
        }
        EventFormatParser parser = parserRegistry.requireParser(binding.getEventFormat());
        Map<String, Object> parserCfg = (binding.getDiscriminatorField() != null
                && !binding.getDiscriminatorField().isBlank())
                ? Map.of("discriminatorField", binding.getDiscriminatorField().trim())
                : Collections.emptyMap();

        List<UnifiedEvent> events = List.of();
        if (record.value() != null && record.value().length > 0) {
            try {
                events = parser.parse(binding.getDatasourceId(), record.value(), parserCfg);
            } catch (Exception invalid) {
                LOG.warn("Malformed Kafka record on topic={} partition={} offset={}",
                        record.topic(), record.partition(), record.offset());
            }
        }
        // Collector failures must fail the checkpoint. A Canal record may produce multiple rows.
        for (UnifiedEvent event : events) {
            if (event == null) continue;
            event.setDatasourceId(binding.getDatasourceId());
            event.setSourceTopic(record.topic());
            event.setSourcePartition(record.partition());
            event.setSourceOffset(record.offset());
            event.setKafkaRecordTimestampMs(record.timestamp());
            out.collect(event);
        }
        String partition = record.topic() + ":" + record.partition();
        Long end = pendingEnds.get(partition);
        if (end != null && record.offset() >= end - 1) {
            out.collect(position(record.topic(), record.partition(), record.offset() + 1));
            pendingEnds.remove(partition);
        }
    }

    /** A reserved negative datasource id cannot collide with any validated binding. */
    public static UnifiedEvent position(String topic, int partition, long nextOffset) {
        UnifiedEvent marker = new UnifiedEvent();
        marker.setDatasourceId(-1L);
        marker.setSourceTopic(topic);
        marker.setSourcePartition(partition);
        marker.setSourceOffset(nextOffset - 1);
        return marker;
    }

    @Override
    public TypeInformation<UnifiedEvent> getProducedType() {
        return TypeInformation.of(UnifiedEvent.class);
    }
}
