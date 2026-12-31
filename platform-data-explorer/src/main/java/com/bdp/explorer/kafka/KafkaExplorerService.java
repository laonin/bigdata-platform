package com.bdp.explorer.kafka;

import org.springframework.transaction.annotation.Transactional;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.exception.BdpException;
import com.bdp.explorer.cluster.ExplorerClientCache;
import com.bdp.explorer.cluster.ExplorerClientCache.BuiltConsumerConfig;
import com.bdp.explorer.cluster.ExplorerClientCache.ClientLease;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.bdp.explorer.cluster.ExplorerClusterRegistry.ResolvedKafkaExplorerTarget;
import com.bdp.explorer.kafka.KafkaExplorerDtos.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * Environment-scoped Kafka explorer backend providing cluster overview, topic inspection/creation,
 * bounded stateless message browsing, message producing, and consumer group lag inspection.
 * <p>
 * Never logs message payloads or secret values.
 */
@Service
public class KafkaExplorerService {

    private static final long ADMIN_TIMEOUT_SEC = 8;
    private static final long BROWSE_WALL_CLOCK_MS = 4000;
    private static final Pattern TOPIC_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9._-]{1,249}$");
    private static final Set<String> SENSITIVE_CONFIG_HINTS = Set.of(
            "password", "secret", "token", "jaas", "sasl", "keystore", "truststore", "credential", "private.key"
    );

    private final ExplorerClusterRegistry clusterRegistry;
    private final ExplorerClientCache clientCache;
    private final MaintenanceGateService maintenanceGateService;

    public KafkaExplorerService(ExplorerClusterRegistry clusterRegistry,
                                ExplorerClientCache clientCache,
                                MaintenanceGateService maintenanceGateService) {
        this.clusterRegistry = clusterRegistry;
        this.clientCache = clientCache;
        this.maintenanceGateService = maintenanceGateService;
    }

    public KafkaOverview overview(String clusterId) {
        return overview(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId);
    }

    public KafkaOverview overview(Long environmentId, String clusterId) {
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            DescribeClusterResult dc = admin.describeCluster();
            String kafkaClusterId = await(dc.clusterId());
            Node controller = await(dc.controller());
            Collection<Node> nodes = await(dc.nodes());
            List<BrokerInfo> brokers = nodes.stream()
                    .sorted(Comparator.comparingInt(Node::id))
                    .map(n -> new BrokerInfo(n.id(), n.host(), n.port(), n.rack()))
                    .toList();

            ListTopicsOptions opts = new ListTopicsOptions().listInternal(true);
            Collection<TopicListing> listings = await(admin.listTopics(opts).listings());
            int internalCount = 0;
            List<String> allTopicNames = new ArrayList<>();
            for (TopicListing l : listings) {
                allTopicNames.add(l.name());
                if (l.isInternal() || l.name().startsWith("__")) {
                    internalCount++;
                }
            }
            int nonInternalCount = listings.size() - internalCount;
            int totalPartitions = 0;
            if (!allTopicNames.isEmpty()) {
                Map<String, TopicDescription> desc = await(admin.describeTopics(allTopicNames).allTopicNames());
                for (TopicDescription td : desc.values()) {
                    totalPartitions += td.partitions().size();
                }
            }
            int groupCount = await(admin.listConsumerGroups().all()).size();

            return new KafkaOverview(
                    target.info().id(),
                    kafkaClusterId,
                    target.info().bootstrapServers(),
                    controller != null && controller.id() >= 0 ? controller.id() : null,
                    brokers.size(),
                    brokers,
                    nonInternalCount,
                    internalCount,
                    totalPartitions,
                    groupCount
            );
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "overview", ex);
        }
    }

    public List<TopicSummary> listTopics(String clusterId, boolean includeInternal) {
        return listTopics(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, includeInternal);
    }

    public List<TopicSummary> listTopics(Long environmentId, String clusterId, boolean includeInternal) {
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            ListTopicsOptions opts = new ListTopicsOptions().listInternal(includeInternal);
            Collection<TopicListing> listings = await(admin.listTopics(opts).listings());
            List<String> names = listings.stream()
                    .filter(l -> includeInternal || (!l.isInternal() && !l.name().startsWith("__")))
                    .map(TopicListing::name)
                    .sorted()
                    .toList();
            if (names.isEmpty()) {
                return List.of();
            }

            Map<String, TopicDescription> descriptions = await(admin.describeTopics(names).allTopicNames());
            Map<TopicPartition, OffsetSpec> earliestReq = new HashMap<>();
            Map<TopicPartition, OffsetSpec> latestReq = new HashMap<>();
            for (TopicDescription td : descriptions.values()) {
                for (TopicPartitionInfo p : td.partitions()) {
                    TopicPartition tp = new TopicPartition(td.name(), p.partition());
                    earliestReq.put(tp, OffsetSpec.earliest());
                    latestReq.put(tp, OffsetSpec.latest());
                }
            }

            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> earliest =
                    earliestReq.isEmpty() ? Map.of() : await(admin.listOffsets(earliestReq).all());
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> latest =
                    latestReq.isEmpty() ? Map.of() : await(admin.listOffsets(latestReq).all());

            List<TopicSummary> result = new ArrayList<>();
            for (String name : names) {
                TopicDescription td = descriptions.get(name);
                if (td == null) {
                    continue;
                }
                int rf = td.partitions().isEmpty() ? 0 : td.partitions().get(0).replicas().size();
                long totalCount = 0;
                for (TopicPartitionInfo p : td.partitions()) {
                    TopicPartition tp = new TopicPartition(name, p.partition());
                    long start = offsetOf(earliest.get(tp));
                    long end = offsetOf(latest.get(tp));
                    totalCount += Math.max(0, end - start);
                }
                result.add(new TopicSummary(
                        name,
                        td.partitions().size(),
                        rf,
                        totalCount,
                        td.isInternal() || name.startsWith("__")
                ));
            }
            return result;
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "listTopics", ex);
        }
    }

    @Transactional
    public TopicSummary createTopic(String clusterId, CreateTopicRequest req) {
        return createTopic(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, req);
    }

    @Transactional
    public TopicSummary createTopic(Long environmentId, String clusterId, CreateTopicRequest req) {
        maintenanceGateService.assertReadyForMutation();
        if (req == null || req.name() == null || !TOPIC_NAME_PATTERN.matcher(req.name().trim()).matches()) {
            throw new BdpException("INVALID_ARGUMENT",
                    "Invalid topic name; must match ^[a-zA-Z0-9._-]{1,249}$", 400);
        }
        String name = req.name().trim();
        int partitions = req.partitions() == null ? 1 : req.partitions();
        short rf = req.replicationFactor() == null ? (short) 1 : req.replicationFactor();
        if (partitions < 1 || partitions > 100) {
            throw new BdpException("INVALID_ARGUMENT", "partitions must be between 1 and 100", 400);
        }
        if (rf < 1 || rf > 10) {
            throw new BdpException("INVALID_ARGUMENT", "replicationFactor must be between 1 and 10", 400);
        }

        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafkaForWrite(environmentId, clusterId, name);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            NewTopic newTopic = new NewTopic(name, partitions, rf);
            if (req.configs() != null && !req.configs().isEmpty()) {
                newTopic.configs(req.configs());
            }
            await(admin.createTopics(List.of(newTopic)).all());
            return new TopicSummary(name, partitions, rf, 0, name.startsWith("__"));
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            if (unwrapCause(ex) instanceof TopicExistsException) {
                throw new BdpException("TOPIC_ALREADY_EXISTS", "Topic already exists: " + name, 409);
            }
            throw handleAdminError(target, "createTopic", ex);
        }
    }

    public TopicDetail getTopicDetail(String clusterId, String topic) {
        return getTopicDetail(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, topic);
    }

    public TopicDetail getTopicDetail(Long environmentId, String clusterId, String topic) {
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            TopicDescription td = describeSingleTopic(admin, topic);

            Map<TopicPartition, OffsetSpec> earliestReq = new HashMap<>();
            Map<TopicPartition, OffsetSpec> latestReq = new HashMap<>();
            for (TopicPartitionInfo p : td.partitions()) {
                TopicPartition tp = new TopicPartition(topic, p.partition());
                earliestReq.put(tp, OffsetSpec.earliest());
                latestReq.put(tp, OffsetSpec.latest());
            }
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> earliest =
                    earliestReq.isEmpty() ? Map.of() : await(admin.listOffsets(earliestReq).all());
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> latest =
                    latestReq.isEmpty() ? Map.of() : await(admin.listOffsets(latestReq).all());

            List<PartitionInfo> partitions = new ArrayList<>();
            Map<TopicPartition, Long> endOffsetsMap = new HashMap<>();
            long totalMessages = 0;
            for (TopicPartitionInfo p : td.partitions().stream()
                    .sorted(Comparator.comparingInt(TopicPartitionInfo::partition)).toList()) {
                TopicPartition tp = new TopicPartition(topic, p.partition());
                long start = offsetOf(earliest.get(tp));
                long end = offsetOf(latest.get(tp));
                long count = Math.max(0, end - start);
                totalMessages += count;
                endOffsetsMap.put(tp, observedEnd(latest.get(tp)));
                partitions.add(new PartitionInfo(
                        p.partition(),
                        p.leader() != null ? p.leader().id() : -1,
                        p.replicas().stream().map(Node::id).toList(),
                        p.isr().stream().map(Node::id).toList(),
                        start,
                        end,
                        count
                ));
            }

            ConfigResource res = new ConfigResource(ConfigResource.Type.TOPIC, topic);
            Config cfg = await(admin.describeConfigs(List.of(res)).all()).get(res);
            List<ConfigEntryDto> configs = cfg == null ? List.of() : cfg.entries().stream()
                    .sorted(Comparator.comparing(ConfigEntry::name))
                    .map(e -> {
                        boolean masked = e.isSensitive() || isSensitiveConfigName(e.name());
                        return new ConfigEntryDto(
                                e.name(),
                                masked ? "******" : e.value(),
                                e.source() != null ? e.source().name() : "UNKNOWN",
                                masked,
                                e.isReadOnly()
                        );
                    })
                    .toList();

            List<TopicConsumerGroupSummary> groups = findTopicConsumerGroups(admin, topic, endOffsetsMap);
            int rf = td.partitions().isEmpty() ? 0 : td.partitions().get(0).replicas().size();
            return new TopicDetail(
                    topic,
                    td.isInternal() || topic.startsWith("__"),
                    partitions.size(),
                    rf,
                    totalMessages,
                    partitions,
                    configs,
                    groups
            );
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "getTopicDetail", ex);
        }
    }

    public MessageBrowseResponse browseMessages(
            String clusterId,
            String topic,
            int partition,
            String seekModeRaw,
            Long offset,
            Long timestamp,
            int limitRaw,
            String keywordRaw) {
        return browseMessages(
                clusterRegistry.currentOrDefaultEnvironmentId(),
                clusterId, topic, partition, seekModeRaw, offset, timestamp, limitRaw, keywordRaw
        );
    }

    public MessageBrowseResponse browseMessages(
            Long environmentId,
            String clusterId,
            String topic,
            int partition,
            String seekModeRaw,
            Long offset,
            Long timestamp,
            int limitRaw,
            String keywordRaw) {
        long started = System.nanoTime();
        String seek = seekModeRaw == null || seekModeRaw.isBlank() ? "LATEST" : seekModeRaw.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("LATEST", "EARLIEST", "OFFSET", "TIMESTAMP").contains(seek)) {
            throw new BdpException("INVALID_ARGUMENT", "seek must be LATEST, EARLIEST, OFFSET, or TIMESTAMP", 400);
        }
        if ("OFFSET".equals(seek) && (offset == null || offset < 0)) {
            throw new BdpException("INVALID_ARGUMENT", "Valid non-negative offset is required when seek=OFFSET", 400);
        }
        if ("TIMESTAMP".equals(seek) && (timestamp == null || timestamp < 0)) {
            throw new BdpException("INVALID_ARGUMENT", "Valid non-negative timestamp (epoch ms) is required when seek=TIMESTAMP", 400);
        }
        int limit = Math.max(1, Math.min(limitRaw <= 0 ? 50 : limitRaw, 200));
        String keyword = keywordRaw == null ? "" : keywordRaw.trim().toLowerCase(Locale.ROOT);

        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        TopicDescription td;
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            td = describeSingleTopic(adminLease.client(), topic);
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "browseMessages.describe", ex);
        }

        List<TopicPartition> targets = new ArrayList<>();
        for (TopicPartitionInfo p : td.partitions()) {
            if (partition < 0 || p.partition() == partition) {
                targets.add(new TopicPartition(topic, p.partition()));
            }
        }
        if (targets.isEmpty()) {
            throw new BdpException("INVALID_ARGUMENT", "Partition " + partition + " not found in topic " + topic, 400);
        }
        targets.sort(Comparator.comparingInt(TopicPartition::partition));

        try (BuiltConsumerConfig consumerConfig = clientCache.openKafkaConsumerConfig(target);
             KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(consumerConfig.properties())) {
            KafkaBrowsePage page = KafkaBrowsePage.read(consumer, targets, seek, offset, timestamp, limit,
                    keyword, started + TimeUnit.MILLISECONDS.toNanos(BROWSE_WALL_CLOCK_MS));
            return new MessageBrowseResponse(topic, partition, seek, page.messages(), page.scanned(),
                    page.truncated(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        } catch (BdpException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new BdpException("KAFKA_ERROR",
                    "Failed to browse messages: " + ExplorerClientCache.sanitizeSecrets(ex.getMessage(), target.secretConfig()),
                    502);
        }
    }

    @Transactional
    public ProduceMessageResponse produceMessage(String clusterId, String topic, ProduceMessageRequest req) {
        return produceMessage(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, topic, req);
    }

    @Transactional
    public ProduceMessageResponse produceMessage(Long environmentId, String clusterId, String topic, ProduceMessageRequest req) {
        maintenanceGateService.assertReadyForMutation();
        if (req == null || req.value() == null) {
            throw new BdpException("INVALID_ARGUMENT", "value is required", 400);
        }
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafkaForWrite(environmentId, clusterId, topic);
        // Verify topic exists first to avoid accidentally auto-creating unknown topics.
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            describeSingleTopic(adminLease.client(), topic);
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "produceMessage.describe", ex);
        }

        byte[] keyBytes = req.key() == null ? null : req.key().getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = req.value().getBytes(StandardCharsets.UTF_8);
        List<Header> headers = new ArrayList<>();
        if (req.headers() != null) {
            req.headers().forEach((k, v) -> {
                if (k != null && !k.isBlank()) {
                    headers.add(new RecordHeader(k, v == null ? null : v.getBytes(StandardCharsets.UTF_8)));
                }
            });
        }
        ProducerRecord<byte[], byte[]> record = new ProducerRecord<>(
                topic, req.partition(), null, keyBytes, valBytes, headers);

        try (ClientLease<KafkaProducer<byte[], byte[]>> producerLease = clientCache.acquireKafkaProducerLease(target)) {
            RecordMetadata meta = producerLease.client().send(record).get(ADMIN_TIMEOUT_SEC, TimeUnit.SECONDS);
            return new ProduceMessageResponse(meta.topic(), meta.partition(), meta.offset(), meta.timestamp());
        } catch (TimeoutException ex) {
            clientCache.evictKafkaProducer(target.info().id());
            throw new BdpException("KAFKA_ERROR", "Kafka produce timed out for topic " + topic, 502);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new BdpException("KAFKA_ERROR", "Kafka produce interrupted", 502);
        } catch (ExecutionException ex) {
            clientCache.evictKafkaProducer(target.info().id());
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            throw new BdpException("KAFKA_ERROR",
                    "Kafka produce failed: " + ExplorerClientCache.sanitizeSecrets(cause.getMessage(), target.secretConfig()),
                    502);
        }
    }

    public List<ConsumerGroupSummary> listConsumerGroups(String clusterId) {
        return listConsumerGroups(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId);
    }

    public List<ConsumerGroupSummary> listConsumerGroups(Long environmentId, String clusterId) {
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            Collection<ConsumerGroupListing> listings = await(admin.listConsumerGroups().all());
            List<String> groupIds = listings.stream().map(ConsumerGroupListing::groupId).sorted().toList();
            if (groupIds.isEmpty()) {
                return List.of();
            }
            Map<String, ConsumerGroupDescription> descriptions =
                    await(admin.describeConsumerGroups(groupIds).all());

            List<ConsumerGroupSummary> summaries = new ArrayList<>();
            Map<TopicPartition, Long> endCache = new HashMap<>();
            for (String gid : groupIds) {
                ConsumerGroupDescription desc = descriptions.get(gid);
                Map<TopicPartition, OffsetAndMetadata> offsets =
                        await(admin.listConsumerGroupOffsets(gid).partitionsToOffsetAndMetadata());
                Set<TopicPartition> scope = groupPartitions(desc, offsets);
                ensureEndOffsets(admin, scope, endCache);
                int committedTopics = (int) offsets.entrySet().stream()
                        .filter(entry -> entry.getValue() != null)
                        .map(entry -> entry.getKey().topic()).distinct().count();
                summaries.add(new ConsumerGroupSummary(
                        gid,
                        desc != null && desc.state() != null ? desc.state().toString() : "UNKNOWN",
                        desc != null && desc.coordinator() != null ? desc.coordinator().host() + ":" + desc.coordinator().port() : "",
                        desc != null ? desc.members().size() : 0,
                        committedTopics,
                        totalLag(scope, offsets, endCache)
                ));
            }
            return summaries;
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw handleAdminError(target, "listConsumerGroups", ex);
        }
    }

    public ConsumerGroupDetail getConsumerGroupDetail(String clusterId, String groupId) {
        return getConsumerGroupDetail(clusterRegistry.currentOrDefaultEnvironmentId(), clusterId, groupId);
    }

    public ConsumerGroupDetail getConsumerGroupDetail(Long environmentId, String clusterId, String groupId) {
        ResolvedKafkaExplorerTarget target = clusterRegistry.resolveKafka(environmentId, clusterId);
        try (ClientLease<AdminClient> adminLease = clientCache.acquireKafkaAdminLease(target)) {
            AdminClient admin = adminLease.client();
            ConsumerGroupDescription desc = await(admin.describeConsumerGroups(List.of(groupId)).all()).get(groupId);
            if (desc == null) {
                throw new BdpException("GROUP_NOT_FOUND", "Consumer group not found: " + groupId, 404);
            }
            Map<TopicPartition, OffsetAndMetadata> offsets =
                    await(admin.listConsumerGroupOffsets(groupId).partitionsToOffsetAndMetadata());
            Map<TopicPartition, Long> endCache = new HashMap<>();
            Set<TopicPartition> scope = groupPartitions(desc, offsets);
            ensureEndOffsets(admin, scope, endCache);

            List<ConsumerGroupOffsetDto> offsetDtos = scope.stream()
                    .sorted(Comparator.comparing(TopicPartition::topic).thenComparingInt(TopicPartition::partition))
                    .map(tp -> {
                        OffsetAndMetadata committed = offsets.get(tp);
                        Long end = endCache.get(tp);
                        return new ConsumerGroupOffsetDto(tp.topic(), tp.partition(),
                                committed == null ? null : committed.offset(), end, partitionLag(committed, end));
                    }).toList();

            List<ConsumerGroupMemberDto> members = desc.members().stream()
                    .map(m -> new ConsumerGroupMemberDto(
                            m.consumerId(),
                            m.clientId(),
                            m.host(),
                            m.assignment().topicPartitions().stream()
                                    .sorted(Comparator.comparing(TopicPartition::topic).thenComparingInt(TopicPartition::partition))
                                    .map(tp -> tp.topic() + ":" + tp.partition())
                                    .toList()
                    ))
                    .toList();

            return new ConsumerGroupDetail(
                    groupId,
                    desc.state() != null ? desc.state().toString() : "UNKNOWN",
                    desc.coordinator() != null ? desc.coordinator().host() + ":" + desc.coordinator().port() : "",
                    members.size(),
                    totalLag(scope, offsets, endCache),
                    members,
                    offsetDtos
            );
        } catch (BdpException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            if (unwrapCause(ex) instanceof GroupIdNotFoundException) {
                throw new BdpException("GROUP_NOT_FOUND", "Consumer group not found: " + groupId, 404);
            }
            throw handleAdminError(target, "getConsumerGroupDetail", ex);
        }
    }

    private List<TopicConsumerGroupSummary> findTopicConsumerGroups(
            AdminClient admin, String topic, Map<TopicPartition, Long> endOffsetsMap) {
        Collection<ConsumerGroupListing> listings = await(admin.listConsumerGroups().all());
        List<String> groupIds = listings.stream().map(ConsumerGroupListing::groupId).sorted().toList();
        if (groupIds.isEmpty()) {
            return List.of();
        }
        Map<String, ConsumerGroupDescription> descs = await(admin.describeConsumerGroups(groupIds).all());
        List<TopicConsumerGroupSummary> result = new ArrayList<>();
        for (String gid : groupIds) {
            Map<TopicPartition, OffsetAndMetadata> offsets =
                    await(admin.listConsumerGroupOffsets(gid).partitionsToOffsetAndMetadata());
            ConsumerGroupDescription desc = descs.get(gid);
            Set<TopicPartition> scope = groupPartitions(desc, offsets);
            scope.removeIf(tp -> !topic.equals(tp.topic()));
            if (!scope.isEmpty()) {
                result.add(new TopicConsumerGroupSummary(
                        gid,
                        desc != null && desc.state() != null ? desc.state().toString() : "UNKNOWN",
                        totalLag(scope, offsets, endOffsetsMap),
                        desc != null ? desc.members().size() : 0
                ));
            }
        }
        return result;
    }

    private TopicDescription describeSingleTopic(AdminClient admin, String topic) {
        try {
            Map<String, TopicDescription> map = await(admin.describeTopics(List.of(topic)).allTopicNames());
            TopicDescription td = map.get(topic);
            if (td == null) {
                throw new BdpException("TOPIC_NOT_FOUND", "Kafka topic not found: " + topic, 404);
            }
            return td;
        } catch (RuntimeException ex) {
            if (unwrapCause(ex) instanceof UnknownTopicOrPartitionException) {
                throw new BdpException("TOPIC_NOT_FOUND", "Kafka topic not found: " + topic, 404);
            }
            throw ex;
        }
    }

    // A group may be assigned new partitions without having committed them. Conversely,
    // offsets may outlive the last member. Neither the entire cluster nor just the commits
    // describe the observed scope of this group.
    private static Set<TopicPartition> groupPartitions(ConsumerGroupDescription group,
                                                        Map<TopicPartition, OffsetAndMetadata> offsets) {
        Set<TopicPartition> partitions = new HashSet<>(offsets.keySet());
        if (group != null) {
            group.members().forEach(member -> partitions.addAll(member.assignment().topicPartitions()));
        }
        return partitions;
    }

    private static Long observedEnd(ListOffsetsResult.ListOffsetsResultInfo info) {
        return info == null || info.offset() < 0 ? null : info.offset();
    }

    private static Long partitionLag(OffsetAndMetadata committed, Long end) {
        // Independently sampled offsets can be inconsistent. Never present that as caught up.
        if (committed == null || end == null || committed.offset() > end) return null;
        return end - committed.offset();
    }

    private static Long totalLag(Set<TopicPartition> scope, Map<TopicPartition, OffsetAndMetadata> offsets,
                                 Map<TopicPartition, Long> ends) {
        if (scope.isEmpty()) return null;
        long total = 0;
        for (TopicPartition tp : scope) {
            Long lag = partitionLag(offsets.get(tp), ends.get(tp));
            if (lag == null || lag > Long.MAX_VALUE - total) return null;
            total += lag;
        }
        return total;
    }

    private void ensureEndOffsets(AdminClient admin, Set<TopicPartition> partitions, Map<TopicPartition, Long> cache) {
        Map<TopicPartition, OffsetSpec> req = new HashMap<>();
        for (TopicPartition tp : partitions) {
            if (!cache.containsKey(tp)) {
                req.put(tp, OffsetSpec.latest());
            }
        }
        if (req.isEmpty()) {
            return;
        }
        Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> res = await(admin.listOffsets(req).all());
        res.forEach((tp, info) -> cache.put(tp, observedEnd(info)));
    }

    private boolean isSensitiveConfigName(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String hint : SENSITIVE_CONFIG_HINTS) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private long offsetOf(ListOffsetsResult.ListOffsetsResultInfo info) {
        return info == null || info.offset() < 0 ? 0L : info.offset();
    }

    private <T> T await(Future<T> future) {
        try {
            return future.get(ADMIN_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            throw new RuntimeException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(ex);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause() == null ? ex : ex.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new RuntimeException(cause);
        }
    }

    private Throwable unwrapCause(Throwable ex) {
        Throwable cur = ex;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur;
    }

    private BdpException handleAdminError(ResolvedKafkaExplorerTarget target, String op, RuntimeException ex) {
        Throwable root = unwrapCause(ex);
        String clusterCode = target.info().id();
        if (root instanceof TimeoutException || root instanceof org.apache.kafka.common.errors.TimeoutException
                || root instanceof org.apache.kafka.common.errors.NetworkException) {
            clientCache.evictKafkaAdmin(clusterCode);
        }
        return new BdpException("KAFKA_ERROR",
                "Kafka " + op + " failed on cluster " + clusterCode + ": "
                        + ExplorerClientCache.sanitizeSecrets(root.getMessage(), target.secretConfig()),
                502);
    }
}
