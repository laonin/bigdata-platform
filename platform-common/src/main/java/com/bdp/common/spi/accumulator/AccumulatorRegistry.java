package com.bdp.common.spi.accumulator;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry for AccumulatorPlugin SPI implementations.
 */
public class AccumulatorRegistry {
    private final Map<String, AccumulatorPlugin> plugins = new ConcurrentHashMap<>();

    public void register(AccumulatorPlugin plugin) {
        if (plugin == null || plugin.type() == null || plugin.type().isBlank()) {
            throw new IllegalArgumentException("AccumulatorPlugin and type must not be blank");
        }
        plugins.put(plugin.type().trim().toUpperCase(Locale.ROOT), plugin);
    }

    public Optional<AccumulatorPlugin> getPlugin(String type) {
        if (type == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(plugins.get(type.trim().toUpperCase(Locale.ROOT)));
    }

    public AccumulatorPlugin requirePlugin(String type) {
        return getPlugin(type)
                .orElseThrow(() -> new IllegalArgumentException("No AccumulatorPlugin registered for type: " + type));
    }

    public Collection<AccumulatorPlugin> listPlugins() {
        return Collections.unmodifiableCollection(plugins.values());
    }
}
