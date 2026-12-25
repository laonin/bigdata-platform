package com.bdp.common.spi.ops;

import com.bdp.common.domain.ComponentType;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for {@link ComponentOpsProvider} SPI plugins keyed by normalized uppercase {@code typeCode}.
 */
public class ComponentOpsRegistry {
    private final Map<String, ComponentOpsProvider> providers = new ConcurrentHashMap<>();

    public void register(ComponentOpsProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("ComponentOpsProvider must not be null");
        }
        String typeCode = ComponentPluginDescriptor.normalizeAndValidateTypeCode(provider.supportedTypeCode());
        ComponentOpsProvider existing = providers.putIfAbsent(typeCode, provider);
        if (existing != null) {
            throw new IllegalStateException("Duplicate ComponentOpsProvider already registered for typeCode: " + typeCode
                    + " (" + existing.getClass().getName() + " and " + provider.getClass().getName() + ")");
        }
    }

    public Optional<ComponentOpsProvider> getProvider(String typeCode) {
        if (typeCode == null || typeCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(providers.get(typeCode.trim().toUpperCase(Locale.ROOT)));
    }

    public ComponentOpsProvider requireProvider(String typeCode) {
        return getProvider(typeCode).orElseThrow(() ->
                new IllegalStateException("No ComponentOpsProvider registered for type: " + typeCode));
    }

    public Optional<ComponentOpsProvider> getProvider(ComponentType type) {
        if (type == null) {
            return Optional.empty();
        }
        return getProvider(type.name());
    }

    public ComponentOpsProvider requireProvider(ComponentType type) {
        if (type == null) {
            throw new IllegalStateException("No ComponentOpsProvider registered for type: null");
        }
        return requireProvider(type.name());
    }

    public Collection<ComponentOpsProvider> listProviders() {
        return Collections.unmodifiableCollection(providers.values());
    }
}
