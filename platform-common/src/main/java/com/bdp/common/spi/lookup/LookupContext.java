package com.bdp.common.spi.lookup;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Safe, sandboxed lookup context injected into Groovy feature scripts' lookup(EventRow, LookupContext) stage.
 * Prevents scripts from creating unmanaged connections directly.
 */
public interface LookupContext {

    /**
     * Looks up a row by RowKey from a registered hot-loaded HBase lookup table (by datasource_code or table name).
     * Returns an empty map if not found or timed out (never throws unhandled connection errors).
     */
    Map<String, Object> lookupHBase(String tableOrCode, String rowKey);

    /**
     * Convenience helper reading a string column with explicit fallback.
     */
    default String lookupHBaseString(String tableOrCode, String rowKey, String qualifier, String defaultValue) {
        Map<String, Object> row = lookupHBase(tableOrCode, rowKey);
        if (row == null || !row.containsKey(qualifier) || row.get(qualifier) == null) {
            return defaultValue;
        }
        return String.valueOf(row.get(qualifier));
    }

    /**
     * Convenience helper reading a high-precision BigDecimal column with explicit fallback.
     */
    default BigDecimal lookupHBaseDecimal(String tableOrCode, String rowKey, String qualifier, BigDecimal defaultValue) {
        Map<String, Object> row = lookupHBase(tableOrCode, rowKey);
        if (row == null || !row.containsKey(qualifier) || row.get(qualifier) == null) {
            return defaultValue;
        }
        Object raw = row.get(qualifier);
        if (raw instanceof BigDecimal bd) {
            return bd;
        }
        try {
            return new BigDecimal(String.valueOf(raw).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }
}
