package com.bdp.explorer.kafka;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;

/**
 * DTOs for the Kafka UI-style Data Explorer endpoints.
 */
public final class KafkaExplorerDtos {

    private KafkaExplorerDtos() {
    }

    public record BrokerInfo(int id, String host, int port, String rack) {
    }

    public record KafkaOverview(
            String clusterId,
            String kafkaClusterId,
            String bootstrapServers,
            Integer controllerId,
            int brokerCount,
            List<BrokerInfo> brokers,
            int topicCount,
            int internalTopicCount,
            int totalPartitions,
            int consumerGroupCount
    ) {
    }

    public record TopicSummary(
            String name,
            int partitionCount,
            int replicationFactor,
            long messageCount,
            boolean internal
    ) {
    }

    public record CreateTopicRequest(
            String name,
            Integer partitions,
            Short replicationFactor,
            Map<String, String> configs
    ) {
    }

    public record PartitionInfo(
            int partition,
            int leader,
            List<Integer> replicas,
            List<Integer> isr,
            long earliestOffset,
            long latestOffset,
            long messageCount
    ) {
    }

    public record ConfigEntryDto(
            String name,
            String value,
            String source,
            boolean sensitive,
            boolean readOnly
    ) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record TopicConsumerGroupSummary(
            String groupId,
            String state,
            Long totalLag,
            int memberCount
    ) {
    }

    public record TopicDetail(
            String name,
            boolean internal,
            int partitionCount,
            int replicationFactor,
            long messageCount,
            List<PartitionInfo> partitions,
            List<ConfigEntryDto> configs,
            List<TopicConsumerGroupSummary> consumerGroups
    ) {
    }

    /** Kafka preserves order and allows the same header name more than once. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record KafkaHeaderEntry(String key, String value) {
    }

    public record KafkaMessageItem(
            String topic,
            int partition,
            long offset,
            long timestamp,
            String timestampType,
            KafkaMessageDecoder.DecodedValue key,
            KafkaMessageDecoder.DecodedValue value,
            Map<String, String> headers,
            List<KafkaHeaderEntry> headerEntries
    ) {
        /** Keep the previous constructor for callers with a single value per key. */
        public KafkaMessageItem(String topic, int partition, long offset, long timestamp, String timestampType,
                                KafkaMessageDecoder.DecodedValue key, KafkaMessageDecoder.DecodedValue value,
                                Map<String, String> headers) {
            this(topic, partition, offset, timestamp, timestampType, key, value, headers,
                    headers == null ? List.of() : headers.entrySet().stream()
                            .map(h -> new KafkaHeaderEntry(h.getKey(), h.getValue())).toList());
        }
    }

    public record MessageBrowseResponse(
            String topic,
            int partition,
            String seek,
            List<KafkaMessageItem> messages,
            int scannedCount,
            boolean truncated,
            long elapsedMs
    ) {
    }

    public record ProduceMessageRequest(
            String key,
            String value,
            Integer partition,
            Map<String, String> headers
    ) {
    }

    public record ProduceMessageResponse(
            String topic,
            int partition,
            long offset,
            long timestamp
    ) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ConsumerGroupSummary(
            String groupId,
            String state,
            String coordinator,
            int memberCount,
            int topicCount,
            Long totalLag
    ) {
    }

    public record ConsumerGroupMemberDto(
            String memberId,
            String clientId,
            String host,
            List<String> assignments
    ) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ConsumerGroupOffsetDto(
            String topic,
            int partition,
            Long currentOffset,
            Long endOffset,
            Long lag
    ) {
        // Preserve Java callers passing primitive offsets, including the live Kafka fixture.
        public ConsumerGroupOffsetDto(String topic, int partition, Long currentOffset, long endOffset, long lag) {
            this(topic, partition, currentOffset, Long.valueOf(endOffset), Long.valueOf(lag));
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record ConsumerGroupDetail(
            String groupId,
            String state,
            String coordinator,
            int memberCount,
            Long totalLag,
            List<ConsumerGroupMemberDto> members,
            List<ConsumerGroupOffsetDto> offsets
    ) {
    }
}
