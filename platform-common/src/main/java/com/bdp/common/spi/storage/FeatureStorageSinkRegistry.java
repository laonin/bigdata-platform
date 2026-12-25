package com.bdp.common.spi.storage;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry for FeatureStorageSink SPI plugins.
 */
public class FeatureStorageSinkRegistry {
    private final Map<String, FeatureStorageSink> sinks = new ConcurrentHashMap<>();

    public void register(FeatureStorageSink sink) {
        if (sink == null || sink.storageType() == null || sink.storageType().isBlank()) {
            throw new IllegalArgumentException("FeatureStorageSink and storageType must not be blank");
        }
        sinks.put(sink.storageType().trim().toUpperCase(Locale.ROOT), sink);
    }

    public Optional<FeatureStorageSink> getSink(String storageType) {
        if (storageType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(sinks.get(storageType.trim().toUpperCase(Locale.ROOT)));
    }

    public FeatureStorageSink requireSink(String storageType) {
        return getSink(storageType)
                .orElseThrow(() -> new IllegalArgumentException("No FeatureStorageSink registered for: " + storageType));
    }

    public Collection<FeatureStorageSink> listSinks() {
        return Collections.unmodifiableCollection(sinks.values());
    }
}
