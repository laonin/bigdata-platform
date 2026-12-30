package com.bdp.explorer.hbase;

import com.bdp.common.exception.BdpException;
import org.apache.hadoop.hbase.HConstants;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Continuation of a live scan at its first unread key. Display strings are never parsed. */
final class HBaseRowCursor {
    private static final String VERSION = "v1.";
    private static final int MAX_LENGTH = VERSION.length() + (HConstants.MAX_ROW_LENGTH * 4 + 2) / 3;

    private HBaseRowCursor() {}

    static String encode(byte[] row) {
        return VERSION + Base64.getUrlEncoder().withoutPadding().encodeToString(row);
    }

    static byte[] start(String startRow, String cursor) {
        boolean manual = startRow != null && !startRow.isEmpty();
        if (cursor == null) {
            if (!manual) return null;
            byte[] row = startRow.getBytes(StandardCharsets.UTF_8);
            if (row.length > HConstants.MAX_ROW_LENGTH) throw invalid();
            return row;
        }
        if (manual || !cursor.startsWith(VERSION) || cursor.length() > MAX_LENGTH) throw invalid();
        byte[] row;
        try {
            row = Base64.getUrlDecoder().decode(cursor.substring(VERSION.length()));
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        if (row.length == 0 || !encode(row).equals(cursor)) throw invalid();
        return row;
    }

    private static BdpException invalid() {
        return new BdpException("INVALID_ARGUMENT", "Invalid HBase row cursor or start row", 400);
    }
}
