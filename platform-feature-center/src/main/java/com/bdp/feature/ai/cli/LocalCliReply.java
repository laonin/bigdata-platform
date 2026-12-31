package com.bdp.feature.ai.cli;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Strict response envelope decoder for controlled local CLI providers ({@code agy}, {@code codex-cli}, {@code claude-cli}).
 * Rejects duplicate keys, trailing JSON tokens, non-zero exits, timeouts, error envelopes, and oversized output.
 */
public final class LocalCliReply {
    public static final int MAX_BYTES = 65536;

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    public record Reply(boolean ok, String text, String reason) {
        public Reply {
            text = text == null ? "" : text;
            reason = reason == null ? "" : reason;
        }
    }

    private record JsonResult(JsonNode node, String error) {}

    private LocalCliReply() {}

    public static Reply parse(String provider, int exit, boolean timeout, String stdout) {
        String cliKey = LocalProviderPolicy.cliKey(provider);
        if (cliKey == null) {
            return fail("UNSUPPORTED_PROVIDER");
        }
        if (timeout) {
            return fail("TIMEOUT");
        }
        if (exit != 0) {
            return fail("NON_ZERO_EXIT");
        }
        if (stdout == null || stdout.isBlank()) {
            return fail("EMPTY_OUTPUT");
        }
        if (stdout.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return fail("OUTPUT_TOO_LARGE");
        }
        return switch (cliKey) {
            case "codex" -> ok(stdout);
            case "agy" -> parseAgy(stdout);
            case "claude" -> parseClaude(stdout);
            default -> fail("UNSUPPORTED_PROVIDER");
        };
    }

    private static Reply parseAgy(String stdout) {
        JsonResult jr = parseJsonObject(stdout);
        if (jr.error() != null) {
            return fail(jr.error());
        }
        JsonNode root = jr.node();
        JsonNode status = root.get("status");
        if (status == null) {
            return fail("MISSING_FIELD");
        }
        if (!status.isTextual() || !"SUCCESS".equals(status.textValue())) {
            return fail("INVALID_STATUS");
        }
        if (root.has("finished_reason")) {
            JsonNode fr = root.get("finished_reason");
            if (!fr.isTextual() || (!"stop".equals(fr.textValue()) && !"completed".equals(fr.textValue()))) {
                return fail("INVALID_FINISHED_REASON");
            }
        }
        JsonNode response = root.get("response");
        if (response == null) {
            return fail("MISSING_FIELD");
        }
        if (!response.isTextual()) {
            return fail("INVALID_FIELD_TYPE");
        }
        String text = response.textValue();
        if (text.isBlank()) {
            return fail("EMPTY_RESPONSE");
        }
        return ok(text);
    }

    private static Reply parseClaude(String stdout) {
        JsonResult jr = parseJsonObject(stdout);
        if (jr.error() != null) {
            return fail(jr.error());
        }
        JsonNode root = jr.node();
        JsonNode type = root.get("type");
        JsonNode subtype = root.get("subtype");
        JsonNode isError = root.get("is_error");
        JsonNode result = root.get("result");
        if (type == null || subtype == null || isError == null || result == null) {
            return fail("MISSING_FIELD");
        }
        if (!type.isTextual() || !"result".equals(type.textValue())) {
            return fail("INVALID_TYPE");
        }
        if (!subtype.isTextual() || !"success".equals(subtype.textValue())) {
            return fail("INVALID_SUBTYPE");
        }
        if (!isError.isBoolean()) {
            return fail("INVALID_FIELD_TYPE");
        }
        if (isError.booleanValue()) {
            return fail("CLI_ERROR");
        }
        if (!result.isTextual()) {
            return fail("INVALID_FIELD_TYPE");
        }
        String text = result.textValue();
        if (text.isBlank()) {
            return fail("EMPTY_RESPONSE");
        }
        return ok(text);
    }

    private static JsonResult parseJsonObject(String stdout) {
        try (JsonParser p = MAPPER.createParser(stdout)) {
            JsonNode root = MAPPER.readTree(p);
            if (root == null || !root.isObject()) {
                return new JsonResult(null, "INVALID_JSON");
            }
            if (p.nextToken() != null) {
                return new JsonResult(null, "TRAILING_JSON");
            }
            return new JsonResult(root, null);
        } catch (JsonProcessingException e) {
            String msg = e.getOriginalMessage();
            if (msg != null && (msg.contains("Duplicate field") || msg.contains("Duplicate property"))) {
                return new JsonResult(null, "DUPLICATE_KEY");
            }
            return new JsonResult(null, "INVALID_JSON");
        } catch (IOException e) {
            return new JsonResult(null, "INVALID_JSON");
        }
    }

    private static Reply ok(String text) {
        return new Reply(true, text, "");
    }

    private static Reply fail(String reason) {
        return new Reply(false, "", reason);
    }
}
