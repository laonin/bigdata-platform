package com.bdp.common.spi.script;

import com.bdp.common.domain.ChangeKind;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Standardized read-only event row abstraction passed into Groovy filter/lookup/extractMetric methods.
 */
public interface EventRow {

    String getTableName();

    long getEventTimeMs();

    ChangeKind getChangeKind();

    Map<String, Object> getFields();

    default Object get(String fieldName) {
        return getFields() == null ? null : getFields().get(fieldName);
    }

    default String getString(String fieldName) {
        Object val = get(fieldName);
        return val == null ? null : String.valueOf(val);
    }

    default String getStringOrDefault(String fieldName, String defaultValue) {
        String val = getString(fieldName);
        return (val == null || val.isBlank()) ? defaultValue : val;
    }

    default BigDecimal getDecimal(String fieldName) {
        return getDecimalOrDefault(fieldName, null);
    }

    default BigDecimal getDecimalOrDefault(String fieldName, BigDecimal defaultValue) {
        Object val = get(fieldName);
        if (val == null) {
            return defaultValue;
        }
        if (val instanceof BigDecimal bd) {
            return bd;
        }
        try {
            return new BigDecimal(String.valueOf(val).trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    default Long getLong(String fieldName) {
        Object val = get(fieldName);
        if (val == null) {
            return null;
        }
        if (val instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(val).trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
