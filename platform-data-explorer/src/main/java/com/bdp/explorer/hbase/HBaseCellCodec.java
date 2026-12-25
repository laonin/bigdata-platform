package com.bdp.explorer.hbase;

import com.bdp.common.exception.BdpException;
import com.bdp.explorer.hbase.HBaseExplorerDtos.CellValue;
import com.bdp.explorer.hbase.HBaseExplorerDtos.RowItem;
import org.apache.hadoop.hbase.Cell;
import org.apache.hadoop.hbase.CellUtil;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Result;
import org.apache.hadoop.hbase.util.Bytes;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Shared codec for decoding HBase rowkeys, column names, and cell values consistently
 * across both the table browser and the read-only HBase SQL executor.
 */
public final class HBaseCellCodec {

    public static final int MAX_BYTES = 64 * 1024;
    public static final String TRUNCATED_SUFFIX = "…(truncated)";

    private HBaseCellCodec() {
    }

    public record DecodedBytes(String text, boolean binary, boolean truncated, int originalBytes) {
    }

    public static DecodedBytes decode(byte[] raw) {
        if (raw == null) {
            return new DecodedBytes("", false, false, 0);
        }
        int originalLen = raw.length;
        boolean truncated = originalLen > MAX_BYTES;
        byte[] slice = truncated ? Arrays.copyOf(raw, MAX_BYTES) : raw;

        String utf8 = tryStrictUtf8(slice, truncated);
        if (utf8 != null && !containsControlChars(utf8)) {
            return new DecodedBytes(truncated ? utf8 + TRUNCATED_SUFFIX : utf8, false, truncated, originalLen);
        }
        String bin = Bytes.toStringBinary(slice);
        if (truncated) {
            bin = bin + TRUNCATED_SUFFIX;
        }
        return new DecodedBytes(bin, true, truncated, originalLen);
    }

    public static RowItem toRowItem(Result result, Set<String> columnCollector) {
        DecodedBytes rk = decode(result.getRow());
        Map<String, CellValue> cells = new LinkedHashMap<>();
        if (result.rawCells() != null) {
            for (Cell cell : result.rawCells()) {
                String cf = decodeSimple(CellUtil.cloneFamily(cell));
                String q = decodeSimple(CellUtil.cloneQualifier(cell));
                String colKey = cf + ":" + q;
                DecodedBytes val = decode(CellUtil.cloneValue(cell));
                // Keep latest cell timestamp per cf:qualifier (rawCells come newest first per column).
                cells.putIfAbsent(colKey, new CellValue(val.text(), cell.getTimestamp(), val.binary(), val.truncated(), val.originalBytes()));
                if (columnCollector != null) {
                    columnCollector.add(colKey);
                }
            }
        }
        return new RowItem(rk.text(), rk.binary(), cells);
    }

    public static String decodeSimple(byte[] raw) {
        if (raw == null) {
            return "";
        }
        String utf8 = tryStrictUtf8(raw, false);
        return utf8 != null ? utf8 : Bytes.toStringBinary(raw);
    }

    public static String displayTableName(TableName tn) {
        if ("default".equals(tn.getNamespaceAsString())) {
            return tn.getQualifierAsString();
        }
        return tn.getNameAsString();
    }

    public static TableName parseTableName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BdpException("INVALID_ARGUMENT", "Table name is required", 400);
        }
        String cleaned = raw.trim();
        try {
            return TableName.valueOf(cleaned);
        } catch (IllegalArgumentException ex) {
            throw new BdpException("INVALID_ARGUMENT", "Invalid HBase table name: " + cleaned, 400);
        }
    }

    private static String tryStrictUtf8(byte[] bytes, boolean allowTrailingTrim) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            if (!allowTrailingTrim) {
                return null;
            }
            for (int trim = 1; trim <= 3 && bytes.length - trim > 0; trim++) {
                try {
                    decoder.reset();
                    return decoder.decode(ByteBuffer.wrap(bytes, 0, bytes.length - trim)).toString();
                } catch (CharacterCodingException ignored) {
                    // keep trying
                }
            }
            return null;
        }
    }

    private static boolean containsControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t') {
                return true;
            }
            if (c == 0x7F) {
                return true;
            }
        }
        return false;
    }
}
