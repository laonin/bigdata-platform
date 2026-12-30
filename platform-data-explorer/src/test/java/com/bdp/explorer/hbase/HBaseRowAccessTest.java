package com.bdp.explorer.hbase;

import com.bdp.common.exception.BdpException;
import org.apache.hadoop.hbase.HConstants;
import org.apache.hadoop.hbase.client.Scan;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HBaseRowAccessTest {
    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void displayCollisionDoesNotMakeTheKeysInterchangeable() {
        byte[] packed = {'a', 0, 1};
        String displayed = HBaseCellCodec.decode(packed).text();
        assertEquals("a\\x00\\x01", displayed);
        assertArrayEquals(bytes(displayed), HBaseRowCursor.start(displayed, null));
        String token = HBaseRowCursor.encode(packed);
        assertArrayEquals(packed, HBaseRowCursor.start(null, token));
        assertNotEquals(token, HBaseRowCursor.encode(bytes(displayed)));
        assertArrayEquals(bytes(token), HBaseRowCursor.start(token, null));
    }

    @Test
    void opaqueCursorsAndManualTextHaveSeparateInputs() {
        assertNull(HBaseRowCursor.start(null, null));
        assertNull(HBaseRowCursor.start("", null));
        for (String text : List.of(" 訂單\\x01 ", "城:02", "v1.AQ", "😀", "\\", "a+b/=")) {
            byte[] key = bytes(text);
            assertArrayEquals(key, HBaseRowCursor.start(text, null));
            assertArrayEquals(key, HBaseRowCursor.start(null, HBaseRowCursor.encode(key)));
        }
        byte[] longest = new byte[HConstants.MAX_ROW_LENGTH];
        longest[0] = (byte) 255;
        assertArrayEquals(longest, HBaseRowCursor.start(null, HBaseRowCursor.encode(longest)));
    }

    @Test
    void invalidCursorsNeverFallBackToAnUnboundedScan() {
        for (String bad : List.of("", " ", "v1.", "v2.AQ", "v1.AQ==", "v1.A", "v1.!",
                "v1.AR", HBaseRowCursor.encode(new byte[HConstants.MAX_ROW_LENGTH + 1]))) {
            var ex = assertThrows(BdpException.class, () -> HBaseRowCursor.start(null, bad));
            assertEquals("INVALID_ARGUMENT", ex.getErrorCode());
            assertEquals(400, ex.getHttpStatus());
        }
        assertThrows(BdpException.class, () -> HBaseRowCursor.start("a", "v1.AQ"));
    }

    @Test
    void wideBoundsCannotReplaceEitherEndOfAPrefix() {
        var range = HBaseRowRange.text("p:", "a", true, "z", true);
        var scan = new Scan();
        range.applyTo(scan);
        assertArrayEquals(bytes("p:"), scan.getStartRow());
        assertArrayEquals(bytes("p;"), scan.getStopRow());
        assertTrue(scan.includeStartRow());
        assertFalse(scan.includeStopRow());
        assertTrue(range.contains("p:"));
        assertFalse(range.contains("p;"));
        assertFalse(HBaseRowRange.text("p:", "p:", false, "p;", true).contains("p:"));
        assertFalse(HBaseRowRange.text("p:", "p:", false, "p;", true).contains("p;"));
    }

    @Test
    void unsignedByteOrderAndEmptyIntersection() {
        assertTrue(HBaseRowRange.compare("😀", "高") > 0);
        assertTrue(HBaseRowRange.browse("城", bytes("龍")).isEmpty());
        assertTrue(HBaseRowRange.browse("p:", bytes("p;")).isEmpty());
        assertTrue(HBaseRowRange.text("p", null, true, "p", false).isEmpty());
        var single = HBaseRowRange.text("城", "城", true, "城", true);
        assertFalse(single.isEmpty());
        assertTrue(single.contains("城"));
        assertFalse(single.contains("城1"));
        var range = HBaseRowRange.text("ÿ", null, true, null, true);
        assertTrue(range.contains("ÿ1"));
        assertFalse(range.contains("Ā"));
        assertThrows(IllegalStateException.class,
                () -> HBaseRowRange.text(null, null, true, "", true).applyTo(new Scan()));
    }
}
