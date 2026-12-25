package com.bdp.common.spi.parser;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry for EventFormatParser SPI implementations.
 */
public class EventFormatParserRegistry {
    private final Map<String, EventFormatParser> parsers = new ConcurrentHashMap<>();

    public void register(EventFormatParser parser) {
        if (parser == null || parser.formatName() == null || parser.formatName().isBlank()) {
            throw new IllegalArgumentException("EventFormatParser and formatName must not be blank");
        }
        parsers.put(normalize(parser.formatName()), parser);
    }

    public Optional<EventFormatParser> getParser(String formatName) {
        if (formatName == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(parsers.get(normalize(formatName)));
    }

    public EventFormatParser requireParser(String formatName) {
        return getParser(formatName)
                .orElseThrow(() -> new IllegalArgumentException("No EventFormatParser registered for format: " + formatName));
    }

    public Collection<EventFormatParser> listParsers() {
        return Collections.unmodifiableCollection(parsers.values());
    }

    private String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
