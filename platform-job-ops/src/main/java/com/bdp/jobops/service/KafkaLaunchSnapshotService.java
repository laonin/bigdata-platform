package com.bdp.jobops.service;

import com.bdp.common.security.*;
import com.bdp.datasource.dto.ResolvedDatasourceSpec;

import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.TopicPartition;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class KafkaLaunchSnapshotService {
    public record Snapshot(Map<String, Long> endOffsets, boolean retentionInsufficient) {}

    private final KeytabMaterializer files;

    public KafkaLaunchSnapshotService(KeytabMaterializer files) {
        this.files = files;
    }

    public Snapshot capture(List<ResolvedDatasourceSpec> sources, Long replayStart) {
        var first = sources.get(0);
        String leaseKey = "snapshot-" + first.environmentId() + "-" + first.clusterId();
        try (var cfg =
                KafkaClientPropertiesFactory.buildConfig(
                        first.connectionConfig(),
                        first.secretConfig(),
                        files,
                        leaseKey,
                        first.configVersion())) {
            Properties p = new Properties();
            p.putAll(cfg.getProperties());
            p.putIfAbsent("request.timeout.ms", "5000");
            p.putIfAbsent("default.api.timeout.ms", "10000");
            try (var admin = AdminClient.create(p)) {
                var names =
                        sources.stream()
                                .map(s -> String.valueOf(s.connectionConfig().get("topic")))
                                .toList();
                var topics = admin.describeTopics(names).allTopicNames().get(10, TimeUnit.SECONDS);
                Map<TopicPartition, OffsetSpec> latest = new LinkedHashMap<>(),
                        atTime = new LinkedHashMap<>(),
                        earliest = new LinkedHashMap<>();
                topics.forEach(
                        (name, d) ->
                                d.partitions()
                                        .forEach(
                                                part -> {
                                                    var tp =
                                                            new TopicPartition(
                                                                    name, part.partition());
                                                    latest.put(tp, OffsetSpec.latest());
                                                    earliest.put(tp, OffsetSpec.earliest());
                                                    if (replayStart != null)
                                                        atTime.put(
                                                                tp,
                                                                OffsetSpec.forTimestamp(
                                                                        replayStart));
                                                }));
                var ends = admin.listOffsets(latest).all().get(10, TimeUnit.SECONDS);
                Map<String, Long> offsets = new LinkedHashMap<>();
                ends.forEach((tp, o) -> offsets.put(tp.topic() + ":" + tp.partition(), o.offset()));
                boolean insufficient = false;
                if (replayStart != null) {
                    var starts = admin.listOffsets(earliest).all().get(10, TimeUnit.SECONDS);
                    var requested = admin.listOffsets(atTime).all().get(10, TimeUnit.SECONDS);
                    insufficient =
                            starts.entrySet().stream()
                                    .anyMatch(
                                            e -> {
                                                var found = requested.get(e.getKey());
                                                return retentionGap(
                                                        e.getValue().offset(),
                                                        ends.get(e.getKey()).offset(),
                                                        found.offset(),
                                                        found.timestamp(),
                                                        replayStart);
                                            });
                }
                return new Snapshot(offsets, insufficient);
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new com.bdp.common.exception.BdpException(
                    JobErrors.KAFKA_SNAPSHOT_FAILED,
                    "Unable to snapshot Kafka launch offsets",
                    502);
        } finally {
            files.retireVersion(leaseKey, first.configVersion());
        }
    }

    enum Retention { SUFFICIENT, INSUFFICIENT, UNPROVABLE }

    static boolean retentionGap(long earliest, long end, long offset, long timestamp, long replayStart) {
        return retention(earliest, end, offset, timestamp, replayStart) != Retention.SUFFICIENT;
    }

    static Retention retention(long earliest, long end, long offset, long timestamp, long replayStart) {
        if (earliest < 0 || end < earliest)
            throw new IllegalStateException("Inconsistent Kafka snapshot");
        if (earliest == 0) return Retention.SUFFICIENT;
        // A non-zero empty log has lost its entire prefix. No retained record can prove coverage.
        if (earliest == end) return Retention.UNPROVABLE;
        if (offset < 0) return Retention.SUFFICIENT;
        if (offset < earliest || timestamp < 0) return Retention.UNPROVABLE;
        return offset == earliest && timestamp > replayStart ? Retention.INSUFFICIENT : Retention.SUFFICIENT;
    }
}
