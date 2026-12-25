package com.bdp.flink.parser;

import com.bdp.common.spi.parser.EventFormatParserRegistry;

/**
 * Factory creating the default EventFormatParserRegistry pre-loaded with flat-json and canal-json plugins.
 */
public final class DefaultEventFormatParsers {

    private DefaultEventFormatParsers() {
    }

    public static EventFormatParserRegistry createDefaultRegistry() {
        EventFormatParserRegistry registry = new EventFormatParserRegistry();
        registry.register(new FlatJsonFormatParser());
        registry.register(new CanalJsonFormatParser());
        return registry;
    }
}
