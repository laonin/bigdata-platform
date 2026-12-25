package com.bdp.common.spi.plugin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry for {@link BdpComponentPlugin} and {@link ComponentPluginDescriptor} instances.
 * <p>
 * Keyed by normalized uppercase {@code typeCode}; duplicate or malformed {@code typeCode} registrations
 * are rejected immediately. Supports classpath {@link ServiceLoader} discovery and
 * {@code META-INF/bdp-plugin.json} manifest loading (external JAR URLClassLoader loading is intentionally
 * deferred per architecture specification).
 */
public class ComponentPluginRegistry {
    public static final String MANIFEST_RESOURCE_PATH = "META-INF/bdp-plugin.json";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final Map<String, ComponentPluginDescriptor> descriptors = new ConcurrentHashMap<>();
    private final Map<String, BdpComponentPlugin> plugins = new ConcurrentHashMap<>();

    public void register(BdpComponentPlugin plugin) {
        if (plugin == null) {
            throw new IllegalArgumentException("BdpComponentPlugin must not be null");
        }
        String pluginTypeCode = ComponentPluginDescriptor.normalizeAndValidateTypeCode(plugin.typeCode());
        ComponentPluginDescriptor descriptor = plugin.descriptor();
        if (descriptor == null) {
            throw new IllegalArgumentException("ComponentPluginDescriptor must not be null for plugin " + pluginTypeCode);
        }
        if (descriptor.getTypeCode() == null || descriptor.getTypeCode().isBlank()) {
            descriptor.setTypeCode(pluginTypeCode);
        }
        descriptor.validate();
        if (!pluginTypeCode.equals(descriptor.getTypeCode())) {
            throw new IllegalArgumentException("Plugin typeCode '" + pluginTypeCode
                    + "' does not match descriptor typeCode '" + descriptor.getTypeCode() + "'");
        }

        ComponentPluginDescriptor existing = descriptors.putIfAbsent(pluginTypeCode, descriptor);
        if (existing != null) {
            throw new IllegalStateException("Duplicate component plugin typeCode already registered: " + pluginTypeCode
                    + " (" + source(pluginTypeCode) + " and " + plugin.getClass().getName() + ")");
        }
        plugins.put(pluginTypeCode, plugin);
    }

    private String source(String typeCode) {
        BdpComponentPlugin plugin = plugins.get(typeCode);
        return plugin == null ? MANIFEST_RESOURCE_PATH : plugin.getClass().getName();
    }

    public void registerDescriptor(ComponentPluginDescriptor descriptor) {
        if (descriptor == null) {
            throw new IllegalArgumentException("ComponentPluginDescriptor must not be null");
        }
        descriptor.validate();
        String typeCode = descriptor.getTypeCode();
        ComponentPluginDescriptor existing = descriptors.putIfAbsent(typeCode, descriptor);
        if (existing != null) {
            throw new IllegalStateException("Duplicate component plugin typeCode already registered: " + typeCode
                    + " (" + source(typeCode) + " and " + MANIFEST_RESOURCE_PATH + ")");
        }
    }

    public Optional<ComponentPluginDescriptor> getDescriptor(String typeCode) {
        if (typeCode == null || typeCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(descriptors.get(typeCode.trim().toUpperCase( java.util.Locale.ROOT )));
    }

    public ComponentPluginDescriptor requireDescriptor(String typeCode) {
        return getDescriptor(typeCode).orElseThrow(() ->
                new IllegalStateException("No ComponentPluginDescriptor registered for typeCode: " + typeCode));
    }

    public Optional<BdpComponentPlugin> getPlugin(String typeCode) {
        if (typeCode == null || typeCode.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(plugins.get(typeCode.trim().toUpperCase(java.util.Locale.ROOT)));
    }

    public boolean isRegistered(String typeCode) {
        return getDescriptor(typeCode).isPresent();
    }

    public Collection<ComponentPluginDescriptor> listDescriptors() {
        return Collections.unmodifiableCollection(descriptors.values());
    }

    public Collection<BdpComponentPlugin> listPlugins() {
        return Collections.unmodifiableCollection(plugins.values());
    }

    /**
     * Discovers and registers {@link BdpComponentPlugin} implementations via Java {@link ServiceLoader}
     * from the given classpath {@link ClassLoader}.
     */
    public List<ComponentPluginDescriptor> discoverFromServiceLoader(ClassLoader classLoader) {
        ClassLoader effectiveCl = resolveClassLoader(classLoader);
        List<ComponentPluginDescriptor> loaded = new ArrayList<>();
        ServiceLoader<BdpComponentPlugin> loader = ServiceLoader.load(BdpComponentPlugin.class, effectiveCl);
        for (BdpComponentPlugin plugin : loader) {
            register(plugin);
            loaded.add(plugin.descriptor());
        }
        return Collections.unmodifiableList(loaded);
    }

    /**
     * Loads and registers {@link ComponentPluginDescriptor} manifests from {@code META-INF/bdp-plugin.json}
     * resources visible to the supplied classpath {@link ClassLoader}.
     */
    public List<ComponentPluginDescriptor> loadManifestDescriptors(ClassLoader classLoader) {
        ClassLoader effectiveCl = resolveClassLoader(classLoader);
        List<ComponentPluginDescriptor> loaded = new ArrayList<>();
        try {
            Enumeration<URL> urls = effectiveCl.getResources(MANIFEST_RESOURCE_PATH);
            while (urls.hasMoreElements()) {
                URL url = urls.nextElement();
                try (InputStream in = url.openStream()) {
                    JsonNode root = OBJECT_MAPPER.readTree(in);
                    if (root == null || root.isNull()) {
                        continue;
                    }
                    if (root.isArray()) {
                        for (JsonNode item : root) {
                            ComponentPluginDescriptor desc = OBJECT_MAPPER.treeToValue(item, ComponentPluginDescriptor.class);
                            registerDescriptor(desc);
                            loaded.add(desc);
                        }
                    } else if (root.has("plugins") && root.get("plugins").isArray()) {
                        for (JsonNode item : root.get("plugins")) {
                            ComponentPluginDescriptor desc = OBJECT_MAPPER.treeToValue(item, ComponentPluginDescriptor.class);
                            registerDescriptor(desc);
                            loaded.add(desc);
                        }
                    } else {
                        ComponentPluginDescriptor desc = OBJECT_MAPPER.treeToValue(root, ComponentPluginDescriptor.class);
                        registerDescriptor(desc);
                        loaded.add(desc);
                    }
                }
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed reading " + MANIFEST_RESOURCE_PATH + " manifest resources", ex);
        }
        return Collections.unmodifiableList(loaded);
    }

    private static ClassLoader resolveClassLoader(ClassLoader classLoader) {
        if (classLoader != null) {
            return classLoader;
        }
        ClassLoader contextCl = Thread.currentThread().getContextClassLoader();
        return contextCl != null ? contextCl : ComponentPluginRegistry.class.getClassLoader();
    }
}
