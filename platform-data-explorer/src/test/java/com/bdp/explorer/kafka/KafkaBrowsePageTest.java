package com.bdp.explorer.kafka;

import com.bdp.explorer.kafka.KafkaExplorerDtos.KafkaHeaderEntry;
import com.bdp.explorer.kafka.KafkaExplorerDtos.KafkaMessageItem;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.record.TimestampType;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class KafkaBrowsePageTest {
    private static final TopicPartition A = new TopicPartition("orders", 0);
    private static final TopicPartition B = new TopicPartition("orders", 1);
    private static final TopicPartition C = new TopicPartition("orders", 2);

    private static final class Fixture extends MockConsumer<byte[], byte[]> {
        final Map<TopicPartition, OffsetAndTimestamp> times = new HashMap<>();
        final List<TopicPartition> partitions;

        Fixture(Map<TopicPartition, Long> ends) {
            super(OffsetResetStrategy.NONE);
            partitions = new ArrayList<>(ends.keySet());
            partitions.sort(Comparator.comparingInt(TopicPartition::partition));
            updateEndOffsets(ends);
            Map<TopicPartition,Long> starts = new HashMap<>();
            partitions.forEach(p -> starts.put(p, 0L));
            updateBeginningOffsets(starts);
        }

        @Override
        public Map<TopicPartition, OffsetAndTimestamp> offsetsForTimes(Map<TopicPartition, Long> request,
                                                                      Duration timeout) {
            return times;
        }

        void row(TopicPartition tp, long offset, long time, String value, RecordHeaders headers) {
            byte[] bytes = value.getBytes(UTF_8);
            addRecord(new ConsumerRecord<>(tp.topic(), tp.partition(), offset, time, TimestampType.CREATE_TIME,
                    -1, bytes.length, null, bytes, headers, Optional.empty()));
        }

        void row(TopicPartition tp, long offset, long time) {
            row(tp, offset, time, "test", new RecordHeaders());
        }

        KafkaBrowsePage read(String mode, int limit, String keyword) {
            return KafkaBrowsePage.read(this, partitions, mode, 3L, 100L, limit, keyword,
                    System.nanoTime() + TimeUnit.SECONDS.toNanos(4));
        }
    }

    private static List<String> ids(KafkaBrowsePage page) {
        return page.messages().stream().map(m -> m.partition()+"@"+m.offset()).toList();
    }

    @Test void independentOfPartitionArrivalAcrossPolls() {
        for (var first : List.of(A, B)) {
            var f = new Fixture(Map.of(A, 4L, B, 4L, C, 0L));
            var second = first.equals(A) ? B : A;
            f.schedulePollTask(() -> {
                for (int i=0; i<4; i++) f.row(first, i, i*2L+first.partition());
            });
            f.schedulePollTask(() -> {
                for (int i=0; i<4; i++) f.row(second, i, i*2L+second.partition());
            });
            var p = f.read("EARLIEST", 2, "");
            assertEquals(List.of("0@0","1@0"), ids(p));
            assertTrue(p.truncated());
            assertEquals(4,p.scanned());
        }
    }

    @Test void exactLastPageAndEmptyNextPage() {
        var f = new Fixture(Map.of(A, 6L));
        f.schedulePollTask(() -> {
            for (int i=3; i<7; i++) f.row(A, i, i); // offset 6 arrived after snapshot
        });
        var p = f.read("OFFSET", 3, "");
        assertEquals(List.of("0@3","0@4","0@5"), ids(p));
        assertFalse(p.truncated());
        var empty = new Fixture(Map.of(A, 3L)).read("OFFSET", 3, "");
        assertEquals(0,empty.scanned());
        assertFalse(empty.truncated());
    }

    @Test void latestSuffixExcludesOlderOffsetsEvenWhenTheyHaveNewerTimestamps() {
        var f = new Fixture(Map.of(A, 1000L, B, 1L, C, 0L));
        f.schedulePollTask(() -> {
            assertEquals(998, f.position(A));
            f.row(A, 997, 9999);
            f.row(A, 998, 250);
            f.row(A, 999, 100);
            f.row(B, 0, 240);
        });
        var p = f.read("LATEST", 2, "");
        assertEquals(List.of("0@998","1@0"), ids(p));
        assertEquals(3,p.scanned());
        assertTrue(p.truncated());
    }

    @Test void latestAndEarliestTiesAreDeterministic() {
        for (var mode : List.of("EARLIEST", "LATEST")) {
            var f = new Fixture(Map.of(A, 2L, B, 2L));
            f.schedulePollTask(() -> {
                for (var tp : List.of(B,A)) { f.row(tp,0,5); f.row(tp,1,5); }
            });
            var p = f.read(mode, 4, "");
            assertEquals(mode.equals("LATEST") ? List.of("0@1","1@1","0@0","1@0")
                : List.of("0@0","1@0","0@1","1@1"), ids(p));
            assertFalse(p.truncated());
        }
    }

    @Test void nonMonotoneTimestampsAndMissingTimestampOffset() {
        var f = new Fixture(Map.of(A, 5L, B, 7L, C, 3L));
        f.times.put(A, new OffsetAndTimestamp(2, 120));
        f.times.put(C, new OffsetAndTimestamp(3, 101)); // outside end
        f.schedulePollTask(() -> {
            assertEquals(Set.of(A), f.assignment());
            f.row(A, 2, 120);
            f.row(A, 3, 90);
            f.row(A, 4, 100);
        });
        var p = f.read("TIMESTAMP", 2, "");
        assertEquals(List.of("0@4","0@2"), ids(p));
        assertFalse(p.truncated());
        assertEquals(3,p.scanned());
    }

    @Test void keywordCapAndOneMoreRecord() {
        for (int n : List.of(5000,5001)) {
            var f = new Fixture(Map.of(A,(long)n));
            f.schedulePollTask(() -> {
                for (int i=0; i<n; i++) f.row(A,i,i,i>=4999?"目標":"普通",new RecordHeaders());
            });
            var p = f.read("EARLIEST", 1, "目標");
            assertEquals(List.of("0@4999"), ids(p));
            assertEquals(5000,p.scanned());
            assertEquals(n>5000,p.truncated());
        }
    }

    @Test void latestKeywordBudgetFlowsToBusyPartition() {
        var f = new Fixture(Map.of(A, 8000L, B, 1L, C, 0L));
        f.schedulePollTask(() -> {
            assertEquals(3001, f.position(A));
            f.row(B,0,2);
            f.row(A,3001,3,"目標",new RecordHeaders());
            f.row(A,7999,4);
        });
        var p = f.read("LATEST", 3, "目標");
        assertEquals(List.of("0@3001"), ids(p));
        assertTrue(p.truncated());
    }

    @Test void exactMatchesDoNotTruncateButAnAdditionalMatchDoes() {
        for (int count : List.of(2,3)) {
            var f = new Fixture(Map.of(A, 4L));
            f.schedulePollTask(() -> {
                for(int i=0; i<4; i++) f.row(A,i,4-i,i<count?"MATCH":"other",new RecordHeaders());
            });
            var p=f.read("EARLIEST",2,"match");
            assertEquals(count>2,p.truncated());
            assertEquals(count==2 ? List.of("0@1","0@0") : List.of("0@2","0@1"), ids(p));
        }
    }

    @Test void noDataDoesNotConsumeBudgetAndExpiredDeadlineDoesNotPoll() {
        var f = new Fixture(Map.of(A,0L));
        assertFalse(f.read("EARLIEST",20,"").truncated());
        f = new Fixture(Map.of(A,10L));
        f.schedulePollTask(() -> fail("deadline already expired"));
        var p = KafkaBrowsePage.read(f,List.of(A),"LATEST",null,null,1,"",System.nanoTime()-1);
        assertTrue(p.truncated());
        assertEquals(0,p.scanned());
    }

    private static KafkaBrowsePage headers(RecordHeaders headers, String word) {
        var f = new Fixture(Map.of(A,1L));
        f.schedulePollTask(() -> f.row(A,0,100,"body",headers));
        return f.read("EARLIEST",1,word);
    }

    @Test void duplicateHeadersOrderedNullableAndSearchable() {
        var h = new RecordHeaders();
        h.add("region","華東".getBytes(UTF_8));
        h.add("empty",null);
        h.add("region","華北".getBytes(UTF_8));
        h.add("empty",new byte[0]);
        h.add("NullValue",null);
        for(String word : List.of("華東","華北","region","nullvalue")) {
            var p=headers(h,word);
            assertFalse(p.truncated());
            KafkaMessageItem item=p.messages().get(0);
            assertEquals("華北",item.headers().get("region"));
            assertEquals("",item.headers().get("empty"));
            assertTrue(item.headers().containsKey("NullValue"));
            assertNull(item.headers().get("NullValue"));
            assertEquals(List.of(new KafkaHeaderEntry("region","華東"),new KafkaHeaderEntry("empty",null),
                new KafkaHeaderEntry("region","華北"),new KafkaHeaderEntry("empty",""),
                new KafkaHeaderEntry("NullValue",null)),item.headerEntries());
            var json = new ObjectMapper()
                    .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                    .valueToTree(item);
            assertTrue(json.at("/headerEntries/1/value").isNull());
            assertEquals("華北",json.at("/headers/region").asText());
        }
    }

    @Test void headerBytesSharedAcrossEntriesAndMultibyteClipping() {
        var h = new RecordHeaders();
        h.add("a",new byte[KafkaMessageDecoder.MAX_BYTES-6]);
        h.add("b","華東".getBytes(UTF_8));
        h.add("c","excluded".getBytes(UTF_8));
        var p=headers(h,"華");
        assertTrue(p.truncated());
        assertEquals("華"+KafkaMessageDecoder.TRUNCATED_SUFFIX,p.messages().get(0).headers().get("b"));
        assertEquals(2,p.messages().get(0).headerEntries().size());
        assertTrue(headers(h,"excluded").messages().isEmpty());
    }

    @Test void nullHeadersAlsoHaveACountBound() {
        var h=new RecordHeaders();
        for(int i=0;i<2000;i++) h.add("",null);
        var p=headers(h,"");
        assertTrue(p.truncated());
        assertEquals(1024,p.messages().get(0).headerEntries().size());
    }
}
