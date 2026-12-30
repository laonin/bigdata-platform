package com.bdp.explorer.hbase;

import org.apache.hadoop.hbase.client.Scan;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** One intersection in HBase's unsigned byte order. Null is unbounded, not an empty key. */
public final class HBaseRowRange {
    private final byte[] start;
    private final boolean includeStart;
    private final byte[] stop;
    private final boolean includeStop;

    private HBaseRowRange(byte[] start, boolean includeStart, byte[] stop, boolean includeStop) {
        this.start = start;
        this.includeStart = includeStart;
        this.stop = stop;
        this.includeStop = includeStop;
    }

    public static HBaseRowRange text(String prefix, String start, boolean includeStart,
                                     String stop, boolean includeStop) {
        return intersect(prefix, bytes(start), includeStart, bytes(stop), includeStop);
    }

    static HBaseRowRange browse(String prefix, byte[] start) {
        return intersect(prefix, start == null ? null : start.clone(), true, null, false);
    }

    private static byte[] bytes(String value) {
        return value == null ? null : value.getBytes(StandardCharsets.UTF_8);
    }

    public static int compare(String a, String b) {
        return Arrays.compareUnsigned(bytes(a), bytes(b));
    }

    private static HBaseRowRange intersect(String prefix, byte[] start, boolean includeStart,
                                           byte[] stop, boolean includeStop) {
        if (prefix != null && !prefix.isEmpty()) {
            byte[] low = bytes(prefix);
            if (start == null || Arrays.compareUnsigned(low, start) > 0) {
                start = low;
                includeStart = true;
            }
            // UTF-8 never contains 0xff. The exclusive successor need not itself be valid UTF-8.
            byte[] high = low.clone();
            high[high.length - 1]++;
            if (stop == null || Arrays.compareUnsigned(high, stop) <= 0) {
                stop = high;
                includeStop = false;
            }
        }
        return new HBaseRowRange(start, includeStart, stop, includeStop);
    }

    public boolean isEmpty() {
        // HBase stores no zero-length keys and treats a zero-length stop as unbounded.
        if (stop == null) return false;
        if (stop.length == 0) return true;
        if (start == null) return false;
        int cmp = Arrays.compareUnsigned(start, stop);
        return cmp > 0 || (cmp == 0 && !(includeStart && includeStop));
    }

    public boolean contains(String key) {
        if (key.isEmpty()) return false;
        byte[] raw = bytes(key);
        int lower = start == null ? 1 : Arrays.compareUnsigned(raw, start);
        int upper = stop == null ? -1 : Arrays.compareUnsigned(raw, stop);
        return (lower > 0 || (includeStart && lower == 0))
                && (upper < 0 || (includeStop && upper == 0));
    }

    public void applyTo(Scan scan) {
        if (isEmpty()) throw new IllegalStateException("Cannot scan an empty row range");
        if (start != null && start.length != 0) scan.withStartRow(start.clone(), includeStart);
        if (stop != null) scan.withStopRow(stop.clone(), includeStop);
    }
}
