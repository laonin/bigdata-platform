package com.bdp.explorer.kafka;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class KafkaMessageDecoderTest {

    @Test
    void decodesNullValue() {
        KafkaMessageDecoder.DecodedValue d = KafkaMessageDecoder.decode(null);
        assertNull(d.text());
        assertEquals("NULL", d.format());
        assertFalse(d.truncated());
        assertEquals(0, d.originalBytes());
    }

    @Test
    void decodesJsonObject() {
        byte[] raw = "{\"user_id\":\"u1\",\"amount\":42.5}".getBytes(StandardCharsets.UTF_8);
        KafkaMessageDecoder.DecodedValue d = KafkaMessageDecoder.decode(raw);
        assertEquals("JSON", d.format());
        assertFalse(d.truncated());
        assertTrue(d.text().contains("\"user_id\":\"u1\""));
    }

    @Test
    void decodesPlainTextAndMalformedBracesAsText() {
        KafkaMessageDecoder.DecodedValue plain = KafkaMessageDecoder.decode("hello world".getBytes(StandardCharsets.UTF_8));
        assertEquals("TEXT", plain.format());
        assertEquals("hello world", plain.text());

        KafkaMessageDecoder.DecodedValue badJson = KafkaMessageDecoder.decode("{not-json".getBytes(StandardCharsets.UTF_8));
        assertEquals("TEXT", badJson.format());
    }

    @Test
    void decodesInvalidUtf8AsBase64Binary() {
        byte[] raw = new byte[]{(byte) 0xFF, (byte) 0xFE, 0x01, 0x02};
        KafkaMessageDecoder.DecodedValue d = KafkaMessageDecoder.decode(raw);
        assertEquals("BINARY", d.format());
        assertEquals(Base64.getEncoder().encodeToString(raw), d.text());
        assertFalse(d.truncated());
        assertEquals(4, d.originalBytes());
    }

    @Test
    void truncatesPayloadLargerThan64Kb() {
        int size = KafkaMessageDecoder.MAX_BYTES + 1024;
        byte[] raw = "a".repeat(size).getBytes(StandardCharsets.UTF_8);
        KafkaMessageDecoder.DecodedValue d = KafkaMessageDecoder.decode(raw);
        assertEquals("TEXT", d.format());
        assertTrue(d.truncated());
        assertEquals(size, d.originalBytes());
        assertTrue(d.text().endsWith(KafkaMessageDecoder.TRUNCATED_SUFFIX));
        assertEquals(KafkaMessageDecoder.MAX_BYTES + KafkaMessageDecoder.TRUNCATED_SUFFIX.length(), d.text().length());
    }
}
