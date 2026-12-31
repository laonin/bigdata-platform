package com.bdp.feature.ai.cli;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Strict NDJSON stream-json codec for local {@code agy} CLI invocations.
 * Encodes a single user message event over stdin (zero argv prompt injection)
 * and accepts only a valid {@code init -> step_update* -> result(SUCCESS)} stream with no trailing lines.
 */
public final class AgyStream {
    public static final int MAX_REQ_BYTES = 32 * 1024;
    public static final int MAX_RES_BYTES = 64 * 1024;
    private static final String ERR_REQ = "invalid request";
    private static final String ERR_RES = "invalid result";
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private AgyStream() {}

    public static byte[] request(String s) {
        if (s == null || s.isEmpty() || s.getBytes(StandardCharsets.UTF_8).length > MAX_REQ_BYTES) {
            throw new IllegalArgumentException(ERR_REQ);
        }
        try {
            ObjectNode root = MAPPER.createObjectNode();
            root.put("event", "user");
            ObjectNode msg = root.putObject("message");
            msg.put("role", "user");
            msg.put("content", s);
            byte[] json = MAPPER.writeValueAsBytes(root);
            byte[] out = Arrays.copyOf(json, json.length + 1);
            out[json.length] = '\n';
            return out;
        } catch (Exception e) {
            throw new IllegalArgumentException(ERR_REQ);
        }
    }

    public static String result(String s) {
        if (s == null || s.isEmpty() || s.getBytes(StandardCharsets.UTF_8).length > MAX_RES_BYTES) {
            throw new IllegalArgumentException(ERR_RES);
        }
        String body = s.endsWith("\n") ? s.substring(0, s.length() - 1) : s;
        if (body.isEmpty()) {
            throw new IllegalArgumentException(ERR_RES);
        }
        String[] lines = body.split("\n", -1);
        int state = 0;
        ObjectNode resultObj = null;
        for (String raw : lines) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty()) {
                throw new IllegalArgumentException(ERR_RES);
            }
            ObjectNode obj = parseObjectLine(line);
            JsonNode evNode = obj.get("event");
            if (evNode == null || !evNode.isTextual()) {
                throw new IllegalArgumentException(ERR_RES);
            }
            String ev = evNode.asText();
            if (state == 0) {
                if (!"init".equals(ev)) {
                    throw new IllegalArgumentException(ERR_RES);
                }
                state = 1;
            } else if (state == 1) {
                if ("step_update".equals(ev)) {
                    continue;
                }
                if (!"result".equals(ev)) {
                    throw new IllegalArgumentException(ERR_RES);
                }
                JsonNode nested = obj.get("result");
                if (nested == null || !nested.isObject()) {
                    throw new IllegalArgumentException(ERR_RES);
                }
                JsonNode status = nested.get("status");
                JsonNode response = nested.get("response");
                if (status == null || !status.isTextual() || !"SUCCESS".equals(status.asText())
                        || response == null || !response.isTextual() || response.asText().isEmpty()) {
                    throw new IllegalArgumentException(ERR_RES);
                }
                resultObj = (ObjectNode) nested;
                state = 2;
            } else {
                throw new IllegalArgumentException(ERR_RES);
            }
        }
        if (state != 2 || resultObj == null) {
            throw new IllegalArgumentException(ERR_RES);
        }
        try {
            return MAPPER.writeValueAsString(resultObj);
        } catch (Exception e) {
            throw new IllegalArgumentException(ERR_RES);
        }
    }

    private static ObjectNode parseObjectLine(String line) {
        try (JsonParser p = MAPPER.createParser(line)) {
            if (p.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException(ERR_RES);
            }
            JsonNode node = MAPPER.readTree(p);
            if (node == null || !node.isObject() || p.nextToken() != null) {
                throw new IllegalArgumentException(ERR_RES);
            }
            return (ObjectNode) node;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(ERR_RES);
        }
    }
}
