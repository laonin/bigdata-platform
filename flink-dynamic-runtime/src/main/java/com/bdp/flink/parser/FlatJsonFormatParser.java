package com.bdp.flink.parser;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.parser.EventFormatParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Task 3.1: Flat JSON EventFormatParser plugin routing events by a configurable discriminator field
 * (default: "table_name"). Supports both single JSON object and JSON array payloads.
 */
public class FlatJsonFormatParser implements EventFormatParser {
    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final DateTimeFormatter SPACE_TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Override
    public String formatName() {
        return "flat-json";
    }

    @Override
    public List<UnifiedEvent> parse(long datasourceId, byte[] payload, Map<String, Object> parserConfig) {
        if (payload == null || payload.length == 0) {
            return Collections.emptyList();
        }
        Map<String, Object> cfg = parserConfig == null ? Collections.emptyMap() : parserConfig;
        String discriminatorField = getString(cfg, "discriminatorField", "table_name");
        String defaultTable = getString(cfg, "defaultTable", "");
        String databaseName = getString(cfg, "databaseName", "default");
        String eventTimeField = getString(cfg, "eventTimeField", "event_time");

        try {
            JsonNode root = MAPPER.readTree(new String(payload, StandardCharsets.UTF_8));
            if (root == null || root.isNull()) {
                return Collections.emptyList();
            }
            List<UnifiedEvent> results = new ArrayList<>();
            if (root.isArray()) {
                for (JsonNode item : root) {
                    if (item.isObject()) {
                        UnifiedEvent ev = parseObject(datasourceId, item, discriminatorField, defaultTable, databaseName, eventTimeField);
                        if (ev != null) {
                            results.add(ev);
                        }
                    }
                }
            } else if (root.isObject()) {
                UnifiedEvent ev = parseObject(datasourceId, root, discriminatorField, defaultTable, databaseName, eventTimeField);
                if (ev != null) {
                    results.add(ev);
                }
            }
            return results;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to parse flat-json payload: " + ex.getMessage(), ex);
        }
    }

    private UnifiedEvent parseObject(long datasourceId,
                                     JsonNode node,
                                     String discriminatorField,
                                     String defaultTable,
                                     String databaseName,
                                     String eventTimeField) {
        Map<String, Object> fields = MAPPER.convertValue(node, new TypeReference<LinkedHashMap<String, Object>>() {
        });
        Object tableObj = fields.get(discriminatorField);
        if (tableObj == null && !"table_name".equals(discriminatorField)) {
            tableObj = fields.get("table_name");
        }
        String tableName = tableObj == null ? defaultTable : String.valueOf(tableObj).trim();
        if (tableName.isEmpty()) {
            return null;
        }

        String db = fields.containsKey("database") && fields.get("database") != null
                ? String.valueOf(fields.get("database")).trim()
                : databaseName;
        long eventTimeMs = extractEventTimeMs(fields, eventTimeField);
        return new UnifiedEvent(datasourceId, db, tableName, ChangeKind.INSERT, eventTimeMs, fields, Collections.emptyMap());
    }

    static long extractEventTimeMs(Map<String, Object> fields, String preferredField) {
        List<String> candidates = new ArrayList<>();
        if (preferredField != null && !preferredField.isBlank()) {
            candidates.add(preferredField);
        }
        candidates.add("event_time");
        candidates.add("eventTime");
        candidates.add("ts");
        candidates.add("timestamp");

        for (String key : candidates) {
            Object val = fields.get(key);
            Long parsed = parseEpochMillis(val);
            if (parsed != null) {
                return parsed;
            }
        }
        return System.currentTimeMillis();
    }

    static Long parseEpochMillis(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number n) {
            long v = n.longValue();
            return normalizeEpoch(v);
        }
        String s = String.valueOf(raw).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return normalizeEpoch(Long.parseLong(s));
        } catch (NumberFormatException ignored) {
            // Try ISO-8601 or standard SQL timestamp
        }
        try {
            return Instant.parse(s).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return LocalDateTime.parse(s, SPACE_TS_FMT).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static long normalizeEpoch(long v) {
        // Epoch seconds (< 100 billion) -> convert to millis
        if (v > 0 && v < 100_000_000_000L) {
            return v * 1000L;
        }
        return v;
    }

    private static String getString(Map<String, Object> cfg, String key, String defaultVal) {
        Object v = cfg.get(key);
        if (v == null) {
            return defaultVal;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? defaultVal : s;
    }
}
