package com.bdp.common.spi.lookup;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry coordinating pluggable DimensionLookupProvider instances and serving LookupContext calls.
 */
public class DimensionLookupRegistry implements LookupContext, AutoCloseable {
    private final Map<String, DimensionLookupProvider> providers = new ConcurrentHashMap<>();

    public void registerProvider(DimensionLookupProvider provider) {
        if (provider == null || provider.providerType() == null || provider.providerType().isBlank()) {
            throw new IllegalArgumentException("DimensionLookupProvider and providerType must not be blank");
        }
        providers.put(provider.providerType().trim().toUpperCase(Locale.ROOT), provider);
    }

    public Optional<DimensionLookupProvider> getProvider(String providerType) {
        if (providerType == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(providers.get(providerType.trim().toUpperCase(Locale.ROOT)));
    }

    public Collection<DimensionLookupProvider> listProviders() {
        return Collections.unmodifiableCollection(providers.values());
    }

    @Override
    public Map<String, Object> lookupHBase(String tableOrCode, String rowKey) {
        DimensionLookupProvider provider = providers.get("HBASE_LOOKUP");
        if (provider == null || tableOrCode == null || rowKey == null) {
            return Collections.emptyMap();
        }
        return provider.lookup(tableOrCode, rowKey).orElse(Collections.emptyMap());
    }

    @Override
    public void close() {
        for (DimensionLookupProvider provider : providers.values()) {
            provider.close();
        }
    }
}
