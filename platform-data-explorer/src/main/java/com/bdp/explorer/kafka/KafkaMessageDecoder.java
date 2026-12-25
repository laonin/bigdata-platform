package com.bdp.explorer.kafka;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * Pure decoder converting raw Kafka byte arrays into structured UI-safe payloads.
 * Uses strict UTF-8 decoding, detects JSON objects/arrays, falls back to Base64 for binary,
 * and caps displayed output at 64 KB.
 */
public final class KafkaMessageDecoder {

    public static final int MAX_BYTES = 64 * 1024;
    public static final String TRUNCATED_SUFFIX = "…(truncated)";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private KafkaMessageDecoder() {
    }

    public record DecodedValue(
            String text,
            String format,
            boolean truncated,
            int originalBytes
    ) {
    }

    public static DecodedValue decode(byte[] raw) {
        if (raw == null) {
            return new DecodedValue(null, "NULL", false, 0);
        }
        int originalLen = raw.length;
        boolean truncated = originalLen > MAX_BYTES;
        byte[] slice = truncated ? Arrays.copyOf(raw, MAX_BYTES) : raw;

        String utf8 = tryDecodeStrictUtf8(slice, truncated);
        if (utf8 == null) {
            String b64 = Base64.getEncoder().encodeToString(slice);
            if (truncated) {
                b64 = b64 + TRUNCATED_SUFFIX;
            }
            return new DecodedValue(b64, "BINARY", truncated, originalLen);
        }

        String format = detectFormat(utf8, truncated);
        String out = truncated ? utf8 + TRUNCATED_SUFFIX : utf8;
        return new DecodedValue(out, format, truncated, originalLen);
    }

    private static String tryDecodeStrictUtf8(byte[] bytes, boolean allowTrailingTrim) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            if (!allowTrailingTrim) {
                return null;
            }
            // If we sliced at MAX_BYTES in the middle of a multi-byte UTF-8 sequence, trim up to 3 trailing bytes.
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

    private static String detectFormat(String text, boolean truncated) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return "TEXT";
        }
        char first = trimmed.charAt(0);
        if (first != '{' && first != '[') {
            return "TEXT";
        }
        if (truncated) {
            // Cannot parse truncated JSON, treat as JSON hint only if it looks clearly structured.
            return trimmed.contains(":") || first == '[' ? "JSON" : "TEXT";
        }
        try {
            MAPPER.readTree(trimmed);
            return "JSON";
        } catch (Exception ex) {
            return "TEXT";
        }
    }
}
