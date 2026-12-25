package com.bdp.common.spi.script;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry for ScriptEngineAdapter SPI implementations.
 */
public class ScriptEngineRegistry {
    private final Map<String, ScriptEngineAdapter> adapters = new ConcurrentHashMap<>();

    public void register(ScriptEngineAdapter adapter) {
        if (adapter == null || adapter.engineType() == null || adapter.engineType().isBlank()) {
            throw new IllegalArgumentException("ScriptEngineAdapter and engineType must not be blank");
        }
        adapters.put(adapter.engineType().trim().toUpperCase(Locale.ROOT), adapter);
    }

    public Optional<ScriptEngineAdapter> getAdapter(String engineType) {
        if (engineType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(adapters.get(engineType.trim().toUpperCase(Locale.ROOT)));
    }

    public ScriptEngineAdapter requireAdapter(String engineType) {
        return getAdapter(engineType)
                .orElseThrow(() -> new IllegalArgumentException("No ScriptEngineAdapter registered for: " + engineType));
    }

    public Collection<ScriptEngineAdapter> listAdapters() {
        return Collections.unmodifiableCollection(adapters.values());
    }
}
