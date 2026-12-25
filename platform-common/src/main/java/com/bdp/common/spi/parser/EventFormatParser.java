package com.bdp.common.spi.parser;

import com.bdp.common.domain.UnifiedEvent;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

/**
 * SPI #2: Pluggable event format parser normalizing Kafka payloads (e.g., canal-json, flat-json)
 * into UnifiedEvent records with changelog semantics.
 */
public interface EventFormatParser extends Serializable {

    /**
     * Format identifier such as "canal-json" or "flat-json".
     */
    String formatName();

    /**
     * Parses a raw payload into zero, one, or multiple UnifiedEvent records
     * (e.g., canal-json UPDATE may emit both UPDATE_BEFORE and UPDATE_AFTER).
     */
    List<UnifiedEvent> parse(long datasourceId, byte[] payload, Map<String, Object> parserConfig);
}
