package com.bdp.explorer.kafka;

import com.bdp.explorer.cluster.ExplorerClientCache;
import com.bdp.explorer.cluster.ExplorerClusterRegistry;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KafkaGroupLagTest {
    private static final TopicPartition P0 = new TopicPartition("events", 0);
    private static final TopicPartition P1 = new TopicPartition("events", 1);
    private static final TopicPartition OTHER = new TopicPartition("other", 0);
    private static final Map<TopicPartition, Long> ENDS = Map.of(P0, 0L, P1, 1L, OTHER, 7L);
    private static final Set<TopicPartition> BOTH = Set.of(P0, P1);
    private static final ObjectMapper JSON = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);

    @Test void freshAssignmentIsNotCaughtUp() {
        var result = inspect(BOTH, Map.of(), ENDS);
        assertViews(result, null, null, 0);
        var offsets = result.detail.offsets();
        assertEquals(2, offsets.size());
        assertNull(offsets.get(1).currentOffset());
        assertNull(offsets.get(1).lag());
        assertEquals(1L, offsets.get(1).endOffset());
        assertTrue(JSON.valueToTree(result.detail).at("/totalLag").isNull());
        assertTrue(JSON.valueToTree(result.summary).at("/totalLag").isNull());
        assertTrue(JSON.valueToTree(result.topic).at("/totalLag").isNull());
        assertTrue(JSON.valueToTree(result.detail).at("/offsets/1/lag").isNull());
    }

    @Test void partialCommitKeepsKnownRowsButNotPartialSum() {
        var result = inspect(BOTH, Map.of(P1, new OffsetAndMetadata(0)), ENDS);
        assertViews(result, null, null, 1);
        assertEquals(2, result.detail.offsets().size());
        assertNull(result.detail.offsets().get(0).lag());
        assertEquals(1L, result.detail.offsets().get(1).lag());
    }

    @Test void trueZeroAndPositiveLagStayNumeric() {
        assertViews(inspect(BOTH, Map.of(P0, new OffsetAndMetadata(0), P1, new OffsetAndMetadata(1)), ENDS), 0L, 0L, 1);
        assertViews(inspect(BOTH, Map.of(P0, new OffsetAndMetadata(0), P1, new OffsetAndMetadata(0)), ENDS), 1L, 1L, 1);
    }

    @Test void assignmentsOnOtherTopicsDoNotPoisonKnownTopic() {
        var result = inspect(Set.of(P0, P1, OTHER), Map.of(P0, new OffsetAndMetadata(0), P1, new OffsetAndMetadata(1)), ENDS);
        assertViews(result, null, 0L, 1);
    }

    @Test void inactiveGroupsUseCommittedScopeOnly() {
        var result = inspect(Set.of(), Map.of(P1, new OffsetAndMetadata(0), OTHER, new OffsetAndMetadata(5)), ENDS);
        assertViews(result, 3L, 1L, 2);
        assertEquals(2, result.detail.offsets().size());
        var empty = inspect(Set.of(), Map.of(), ENDS);
        assertNull(empty.summary.totalLag());
        assertNull(empty.detail.totalLag());
        assertNull(empty.topic);
    }

    @Test void missingOrNegativeEndIsNotInventedFromCommit() {
        for (var ends : List.of(Map.of(P0, 0L), Map.of(P0, 0L, P1, -1L))) {
            var result = inspect(BOTH, Map.of(P0, new OffsetAndMetadata(0), P1, new OffsetAndMetadata(0)), ends);
            assertViews(result, null, null, 1);
            assertNull(result.detail.offsets().get(1).endOffset());
        }
    }

    @Test void inconsistentObservationAndOverflowAreNotPresentedAsZero() {
        var ahead = inspect(BOTH, Map.of(P0, new OffsetAndMetadata(1), P1, new OffsetAndMetadata(1)), ENDS);
        assertViews(ahead, null, null, 1);
        assertNull(ahead.detail.offsets().get(0).lag());
        var overflow = inspect(BOTH, Map.of(P0, new OffsetAndMetadata(0), P1, new OffsetAndMetadata(0)),
                Map.of(P0, Long.MAX_VALUE, P1, 1L));
        assertViews(overflow, null, null, 1);
    }

    @Test void nullOffsetIsNotACommit() {
        assertViews(inspect(BOTH, Collections.singletonMap(P1, null), ENDS), null, null, 0);
    }

    private record Views(KafkaExplorerDtos.ConsumerGroupSummary summary, KafkaExplorerDtos.ConsumerGroupDetail detail,
                         KafkaExplorerDtos.TopicConsumerGroupSummary topic) {}

    private static void assertViews(Views result, Long groupLag, Long topicLag, int committedTopicCount) {
        assertAll(() -> assertEquals(groupLag, result.detail.totalLag()),
                () -> assertEquals(groupLag, result.summary.totalLag()),
                () -> assertEquals(topicLag, result.topic.totalLag()),
                () -> assertEquals(committedTopicCount, result.summary.topicCount()));
    }

    @SuppressWarnings("unchecked")
    private static Views inspect(Set<TopicPartition> assigned, Map<TopicPartition, OffsetAndMetadata> offsets,
                                 Map<TopicPartition, Long> ends) {
        var registry = mock(ExplorerClusterRegistry.class);
        var cache = mock(ExplorerClientCache.class);
        ExplorerClientCache.ClientLease<AdminClient> lease = mock(ExplorerClientCache.ClientLease.class);
        var target = mock(ExplorerClusterRegistry.ResolvedKafkaExplorerTarget.class);
        var admin = mock(AdminClient.class);
        when(registry.resolveKafka(12L, "qa")).thenReturn(target);
        when(cache.acquireKafkaAdminLease(target)).thenReturn(lease);
        when(lease.client()).thenReturn(admin);

        var groups = mock(ListConsumerGroupsResult.class);
        when(admin.listConsumerGroups()).thenReturn(groups);
        when(groups.all()).thenReturn(KafkaFuture.completedFuture(List.of(new ConsumerGroupListing("fresh", false))));
        var desc = mock(ConsumerGroupDescription.class);
        var member = mock(MemberDescription.class);
        when(member.assignment()).thenReturn(new MemberAssignment(assigned));
        when(desc.members()).thenReturn(assigned.isEmpty() ? List.of() : List.of(member));
        var groupInfo = mock(DescribeConsumerGroupsResult.class);
        when(admin.describeConsumerGroups(List.of("fresh"))).thenReturn(groupInfo);
        when(groupInfo.all()).thenReturn(KafkaFuture.completedFuture(Map.of("fresh", desc)));
        var positions = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets("fresh")).thenReturn(positions);
        when(positions.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(offsets));

        var topics = mock(DescribeTopicsResult.class);
        var info = new TopicDescription("events", false, List.of(
                new TopicPartitionInfo(0, null, List.of(), List.of()),
                new TopicPartitionInfo(1, null, List.of(), List.of())));
        when(admin.describeTopics(List.of("events"))).thenReturn(topics);
        when(topics.allTopicNames()).thenReturn(KafkaFuture.completedFuture(Map.of("events", info)));
        var configs = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(anyCollection())).thenReturn(configs);
        when(configs.all()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        when(admin.listOffsets(anyMap())).thenAnswer(call -> {
            Map<TopicPartition, OffsetSpec> requested = call.getArgument(0);
            var response = mock(ListOffsetsResult.class);
            Map<TopicPartition, ListOffsetsResult.ListOffsetsResultInfo> observed = new HashMap<>();
            requested.forEach((tp, spec) -> {
                if (ends.containsKey(tp)) observed.put(tp, new ListOffsetsResult.ListOffsetsResultInfo(
                        spec instanceof OffsetSpec.EarliestSpec ? 0L : ends.get(tp), 0L, Optional.empty()));
            });
            when(response.all()).thenReturn(KafkaFuture.completedFuture(observed));
            return response;
        });

        var service = new KafkaExplorerService(registry, cache, null);
        var views = new Views(service.listConsumerGroups(12L, "qa").get(0),
                service.getConsumerGroupDetail(12L, "qa", "fresh"),
                service.getTopicDetail(12L, "qa", "events").consumerGroups().stream().findFirst().orElse(null));
        // Only read-only Admin calls allowed. No consumer/producer, reset, or join.
        for (var invocation : mockingDetails(admin).getInvocations()) {
            assertTrue(Set.of("listConsumerGroups", "describeConsumerGroups", "listConsumerGroupOffsets",
                    "describeTopics", "describeConfigs", "listOffsets").contains(invocation.getMethod().getName()));
        }
        verify(cache, times(3)).acquireKafkaAdminLease(target);
        verifyNoMoreInteractions(cache);
        verify(lease, times(3)).close();
        return views;
    }
}
