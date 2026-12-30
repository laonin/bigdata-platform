package com.bdp.explorer.kafka;

import com.bdp.explorer.kafka.KafkaExplorerDtos.KafkaHeaderEntry;
import com.bdp.explorer.kafka.KafkaExplorerDtos.KafkaMessageItem;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndTimestamp;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/**
 * One stateless snapshot. Offsets define the candidate sets. Producer timestamps can
 * go backwards, so only candidates are ranked and the response is not a global cursor.
 */
final class KafkaBrowsePage {
    private static final int SCAN_CAP = 5000;
    private static final int HEADER_ENTRY_CAP = 1024;
    private static final Duration POLL = Duration.ofMillis(350);

    private final int limit;
    private final Comparator<KafkaMessageItem> order;
    private final PriorityQueue<KafkaMessageItem> best;
    private int scanned;
    private boolean truncated;

    private KafkaBrowsePage(int limit, boolean latest) {
        this.limit = limit;
        var byTime = Comparator.comparingLong(KafkaMessageItem::timestamp)
                .thenComparingLong(KafkaMessageItem::offset);
        order = (latest ? byTime.reversed() : byTime).thenComparingInt(KafkaMessageItem::partition);
        best = new PriorityQueue<>(limit, order.reversed());
    }

    List<KafkaMessageItem> messages() {
        return best.stream().sorted(order).toList();
    }

    int scanned() { return scanned; }
    boolean truncated() { return truncated; }

    private void offer(KafkaMessageItem item) {
        if (best.size() == limit) {
            truncated = true;
            if (order.compare(item, best.element()) >= 0) return;
            best.remove();
        }
        best.add(item);
    }

    private record Range(TopicPartition tp, long start, long end) {
        long span() { return end - start; }
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0L, deadline - System.nanoTime()));
    }

    static KafkaBrowsePage read(Consumer<byte[], byte[]> consumer, List<TopicPartition> targets,
                                String seek, Long offset, Long timestamp, int limit, String keyword,
                                long deadline) {
        boolean latest = "LATEST".equals(seek);
        boolean byTime = "TIMESTAMP".equals(seek);
        KafkaBrowsePage page = new KafkaBrowsePage(limit, latest);
        if (remaining(deadline).isZero()) {
            page.truncated = true;
            return page;
        }
        consumer.assign(targets);
        var begins = consumer.beginningOffsets(targets, remaining(deadline));
        var ends = consumer.endOffsets(targets, remaining(deadline));
        Map<TopicPartition, OffsetAndTimestamp> times = Map.of();
        if (byTime) {
            Map<TopicPartition, Long> request = new HashMap<>();
            targets.forEach(tp -> request.put(tp, timestamp));
            times = consumer.offsetsForTimes(request, remaining(deadline));
        }

        List<Range> ranges = new ArrayList<>();
        for (TopicPartition tp : targets) {
            long start = begins.get(tp);
            long end = ends.get(tp);
            if (byTime) {
                OffsetAndTimestamp found = times.get(tp);
                if (found == null) continue;
                start = Math.max(start, found.offset());
            } else if ("OFFSET".equals(seek)) {
                start = Math.max(start, offset);
            }
            if (start < end) ranges.add(new Range(tp, start, end));
        }

        // Divide before polling. Small ranges donate unused slots to larger ones.
        // Unfiltered reads consider at most limit records per partition. Filters
        // may need the full shared allowance to find sparse matches.
        ranges.sort(Comparator.comparingLong(Range::span).thenComparingInt(r -> r.tp().partition()));
        int available = SCAN_CAP;
        int perPartition = keyword.isEmpty() && !byTime ? limit : SCAN_CAP;
        Map<TopicPartition, Integer> quotas = new LinkedHashMap<>();
        Map<TopicPartition, Long> starts = new LinkedHashMap<>();
        for (int i = 0; i < ranges.size(); i++) {
            Range range = ranges.get(i);
            if (available == 0) {
                page.truncated = true;
                break;
            }
            int share = Math.max(1, available / (ranges.size() - i));
            int budget = (int) Math.min(range.span(), Math.min(perPartition, share));
            available -= budget;
            quotas.put(range.tp(), budget);
            // LATEST uses an offset suffix, which can contain compacted gaps.
            long from = latest ? range.end() - budget : range.start();
            if (from > range.start()) page.truncated = true;
            starts.put(range.tp(), from);
        }

        if (!starts.isEmpty()) {
            consumer.assign(starts.keySet());
            starts.forEach(consumer::seek);
            page.collect(consumer, quotas, ends, byTime ? timestamp : null, keyword, deadline);
        }
        return page;
    }

    private void collect(Consumer<byte[], byte[]> consumer, Map<TopicPartition, Integer> quotas,
                         Map<TopicPartition, Long> ends, Long since, String keyword, long deadline) {
        while (!quotas.isEmpty()) {
            Duration left = remaining(deadline);
            if (left.isZero()) {
                truncated = true;
                return;
            }
            var batch = consumer.poll(left.compareTo(POLL) < 0 ? left : POLL);
            for (TopicPartition tp : batch.isEmpty() ? List.copyOf(quotas.keySet()) : batch.partitions()) {
                if (deadline - System.nanoTime() <= 0) {
                    truncated = true;
                    return;
                }
                Integer budget = quotas.get(tp);
                if (budget == null) continue;
                long end = ends.get(tp);
                boolean done = false;
                for (var rec : batch.records(tp)) {
                    if (rec.offset() >= end) {
                        done = true;
                        break;
                    }
                    if (deadline - System.nanoTime() <= 0) {
                        truncated = true;
                        return;
                    }
                    if (budget == 0) {
                        truncated = true;
                        done = true;
                        break;
                    }
                    scanned++;
                    budget--;
                    // offsetsForTimes locates the first hit only. Later records may predate it.
                    if (since == null || rec.timestamp() >= since) {
                        var item = toMessageItem(rec);
                        if (keyword.isEmpty() || matchesKeyword(item, keyword)) offer(item);
                    }
                    if (rec.offset() + 1 == end) {
                        done = true;
                        break;
                    }
                }
                // position also advances over holes. Never consult it for the unread
                // tail of a batch because poll already advanced past that tail.
                if (!done && (batch.isEmpty() || budget == 0)) {
                    done = consumer.position(tp, remaining(deadline)) >= end;
                }
                if (done || budget == 0) {
                    if (!done) truncated = true;
                    quotas.remove(tp);
                    consumer.pause(List.of(tp));
                } else {
                    quotas.put(tp, budget);
                }
            }
        }
    }

    private KafkaMessageItem toMessageItem(ConsumerRecord<byte[], byte[]> rec) {
        // Share the decoded strings across both views. Bound aggregate bytes and
        // entry count separately because empty headers cost no payload bytes.
        Map<String, String> headers = new LinkedHashMap<>();
        List<KafkaHeaderEntry> entries = new ArrayList<>();
        int remainingBytes = KafkaMessageDecoder.MAX_BYTES;
        for (Header header : rec.headers()) {
            String key = header.key();
            if (entries.size() >= HEADER_ENTRY_CAP || key.length() > remainingBytes) {
                truncated = true;
                break;
            }
            int keyBytes = key.getBytes(StandardCharsets.UTF_8).length;
            if (keyBytes > remainingBytes) {
                truncated = true;
                break;
            }
            remainingBytes -= keyBytes;
            byte[] raw = header.value();
            String value = null;
            boolean clipped = raw != null && raw.length > remainingBytes;
            if (raw != null) {
                int length = Math.min(raw.length, remainingBytes);
                if (clipped) {
                    // A proper UTF-8 prefix cannot end in the middle of a code point.
                    while (length > 0 && (raw[length] & 0xc0) == 0x80) length--;
                }
                value = new String(raw, 0, length, StandardCharsets.UTF_8);
                if (clipped) value += KafkaMessageDecoder.TRUNCATED_SUFFIX;
                remainingBytes -= length;
            }
            entries.add(new KafkaHeaderEntry(key, value));
            headers.put(key, value);
            if (clipped) {
                truncated = true;
                break;
            }
        }
        return new KafkaMessageItem(rec.topic(), rec.partition(), rec.offset(), rec.timestamp(),
                rec.timestampType() != null ? rec.timestampType().name() : "NO_TIMESTAMP_TYPE",
                KafkaMessageDecoder.decode(rec.key()), KafkaMessageDecoder.decode(rec.value()),
                headers, List.copyOf(entries));
    }

    private static boolean matchesKeyword(KafkaMessageItem item, String keywordLower) {
        if (contains(item.key().text(), keywordLower) || contains(item.value().text(), keywordLower)) return true;
        for (KafkaHeaderEntry entry : item.headerEntries()) {
            if (contains(entry.key(), keywordLower) || contains(entry.value(), keywordLower)) return true;
        }
        return false;
    }

    private static boolean contains(String text, String keywordLower) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(keywordLower);
    }
}
