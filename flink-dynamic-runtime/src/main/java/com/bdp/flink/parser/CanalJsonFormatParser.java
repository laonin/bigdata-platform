package com.bdp.flink.parser;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.parser.EventFormatParser;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Task 3.1: Canal JSON EventFormatParser plugin expanding MySQL Binlog Canal payloads into
 * UnifiedEvent records with full changelog semantics:
 *   - INSERT -> +I (ChangeKind.INSERT)
 *   - DELETE -> -D (ChangeKind.DELETE)
 *   - UPDATE -> -U (ChangeKind.UPDATE_BEFORE with full reconstructed before-image)
 *             + +U (ChangeKind.UPDATE_AFTER with after-image and oldFields)
 */
public class CanalJsonFormatParser implements EventFormatParser {
    private static final long serialVersionUID = 1L;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String formatName() {
        return "canal-json";
    }

    @Override
    public List<UnifiedEvent> parse(long datasourceId, byte[] payload, Map<String, Object> parserConfig) {
        if (payload == null || payload.length == 0) {
            return Collections.emptyList();
        }
        Map<String, Object> cfg = parserConfig == null ? Collections.emptyMap() : parserConfig;
        String eventTimeField = cfg.get("eventTimeField") == null ? "event_time" : String.valueOf(cfg.get("eventTimeField"));

        try {
            JsonNode root = MAPPER.readTree(new String(payload, StandardCharsets.UTF_8));
            if (root == null || !root.isObject()) {
                return Collections.emptyList();
            }
            if (root.path("isDdl").asBoolean(false)) {
                return Collections.emptyList();
            }

            String database = root.path("database").asText("default");
            String table = root.path("table").asText("");
            String opType = root.path("type").asText("").trim().toUpperCase(Locale.ROOT);
            JsonNode dataNode = root.path("data");
            JsonNode oldNode = root.path("old");

            if (table.isEmpty() || !dataNode.isArray() || dataNode.isEmpty()) {
                return Collections.emptyList();
            }

            long envelopeTs = resolveEnvelopeTs(root);
            List<UnifiedEvent> events = new ArrayList<>();

            for (int i = 0; i < dataNode.size(); i++) {
                JsonNode rowNode = dataNode.get(i);
                if (rowNode == null || !rowNode.isObject()) {
                    continue;
                }
                Map<String, Object> dataMap = MAPPER.convertValue(rowNode, new TypeReference<LinkedHashMap<String, Object>>() {
                });
                long rowEventTime = resolveRowEventTime(dataMap, eventTimeField, envelopeTs);

                switch (opType) {
                    case "INSERT" -> events.add(new UnifiedEvent(
                            datasourceId, database, table, ChangeKind.INSERT, rowEventTime, dataMap, Collections.emptyMap()));

                    case "DELETE" -> events.add(new UnifiedEvent(
                            datasourceId, database, table, ChangeKind.DELETE, rowEventTime, dataMap, dataMap));

                    case "UPDATE" -> {
                        Map<String, Object> beforeImage = new LinkedHashMap<>(dataMap);
                        if (oldNode.isArray() && i < oldNode.size() && oldNode.get(i).isObject()) {
                            Map<String, Object> oldDiff = MAPPER.convertValue(
                                    oldNode.get(i), new TypeReference<LinkedHashMap<String, Object>>() {
                                    });
                            // Canal "old" contains only changed fields; overlay onto after-image to reconstruct full before-image
                            beforeImage.putAll(oldDiff);
                        }
                        long beforeEventTime = resolveRowEventTime(beforeImage, eventTimeField, rowEventTime);
                        events.add(new UnifiedEvent(
                                datasourceId, database, table, ChangeKind.UPDATE_BEFORE, beforeEventTime, beforeImage, Collections.emptyMap()));
                        events.add(new UnifiedEvent(
                                datasourceId, database, table, ChangeKind.UPDATE_AFTER, rowEventTime, dataMap, beforeImage));
                    }

                    default -> {
                        // Ignore non-DML Canal event types (e.g., CREATE, ALTER, QUERY)
                    }
                }
            }
            return events;
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to parse canal-json payload: " + ex.getMessage(), ex);
        }
    }

    private long resolveEnvelopeTs(JsonNode root) {
        Long es = root.has("es") ? FlatJsonFormatParser.parseEpochMillis(root.get("es").asLong()) : null;
        if (es != null && es > 0) {
            return es;
        }
        Long ts = root.has("ts") ? FlatJsonFormatParser.parseEpochMillis(root.get("ts").asLong()) : null;
        if (ts != null && ts > 0) {
            return ts;
        }
        return System.currentTimeMillis();
    }

    private long resolveRowEventTime(Map<String, Object> row, String eventTimeField, long fallbackTs) {
        Object v = row.get(eventTimeField);
        if (v == null && !"event_time".equals(eventTimeField)) {
            v = row.get("event_time");
        }
        Long parsed = FlatJsonFormatParser.parseEpochMillis(v);
        return parsed != null ? parsed : fallbackTs;
    }
}
