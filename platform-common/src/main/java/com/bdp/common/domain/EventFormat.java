package com.bdp.common.domain;

/**
 * Supported Kafka payload serialization formats mapped to EventFormatParser SPI plugins.
 */
public enum EventFormat {
    CANAL_JSON("canal-json"),
    FLAT_JSON("flat-json");

    private final String code;

    EventFormat(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static EventFormat fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase().replace('_', '-');
        for (EventFormat fmt : values()) {
            if (fmt.code.equals(normalized) || fmt.name().equalsIgnoreCase(raw.trim())) {
                return fmt;
            }
        }
        throw new IllegalArgumentException("Unsupported event format: " + raw);
    }
}
