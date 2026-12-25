package com.bdp.cluster.config;

import com.bdp.cluster.plugin.BuiltInComponentPlugins;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.common.security.SecretCipher;
import com.bdp.common.spi.ops.ComponentOpsProvider;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.bdp.common.spi.plugin.BdpComponentPlugin;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.common.spi.plugin.ComponentPluginRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Spring configuration exposing platform security primitives ({@link SecretCipher},
 * {@link KeytabMaterializer}) and extensible plugin registries ({@link ComponentPluginRegistry},
 * {@link ComponentOpsRegistry}).
 */
@Configuration
public class ClusterModuleConfig {

    private static final Logger log = LoggerFactory.getLogger(ClusterModuleConfig.class);

    @Bean
    @ConditionalOnMissingBean
    public SecretCipher secretCipher(
            @Value("${bdp.security.master-key:${BDP_MASTER_KEY:}}") String masterKey,
            @Value("${bdp.security.master-key-file:}") String masterKeyFile,
            @Value("${bdp.security.dev-mode:false}") boolean devMode) {
        String effectiveKey = masterKey;
        if ((effectiveKey == null || effectiveKey.isBlank())
                && masterKeyFile != null && !masterKeyFile.isBlank()) {
            try {
                effectiveKey = Files.readString(Path.of(masterKeyFile.trim()), StandardCharsets.UTF_8).trim();
            } catch (IOException ex) {
                throw new IllegalStateException("Failed reading bdp.security.master-key-file: " + masterKeyFile, ex);
            }
        }
        return new SecretCipher(effectiveKey, devMode);
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public KeytabMaterializer keytabMaterializer(
            @Value("${bdp.security.secrets-temp-dir:}") String secretsTempDir) {
        if (secretsTempDir != null && !secretsTempDir.isBlank()) {
            return new KeytabMaterializer(Path.of(secretsTempDir.trim()));
        }
        return new KeytabMaterializer();
    }

    @Bean
    @ConditionalOnMissingBean
    public ComponentOpsRegistry componentOpsRegistry(
            ObjectProvider<List<ComponentOpsProvider>> opsProvidersProvider) {
        ComponentOpsRegistry registry = new ComponentOpsRegistry();
        List<ComponentOpsProvider> providers = opsProvidersProvider.getIfAvailable();
        if (providers != null) {
            for (ComponentOpsProvider provider : providers) {
                registry.register(provider);
            }
        }
        return registry;
    }

    @Bean
    @ConditionalOnMissingBean
    public ComponentPluginRegistry componentPluginRegistry(
            ComponentOpsRegistry opsRegistry,
            ObjectProvider<List<BdpComponentPlugin>> pluginBeansProvider) {
        ComponentPluginRegistry registry = new ComponentPluginRegistry();

        // 1. Register built-in plugins (KAFKA, HBASE, FLINK, DORIS)
        for (BdpComponentPlugin builtIn : BuiltInComponentPlugins.all()) {
            registerPluginWithOps(registry, opsRegistry, builtIn);
        }

        // 2. Register any Spring-managed BdpComponentPlugin beans
        List<BdpComponentPlugin> springPlugins = pluginBeansProvider.getIfAvailable();
        if (springPlugins != null) {
            for (BdpComponentPlugin plugin : springPlugins) {
                registerPluginWithOps(registry, opsRegistry, plugin);
            }
        }

        // 3. Auto-discover Java ServiceLoader<BdpComponentPlugin> implementations
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) {
            cl = ClusterModuleConfig.class.getClassLoader();
        }
        for (BdpComponentPlugin discovered : ServiceLoader.load(BdpComponentPlugin.class, cl)) {
            registerPluginWithOps(registry, opsRegistry, discovered);
            log.info("Loaded component plugin via ServiceLoader: {}", discovered.typeCode());
        }

        // 4. Auto-load META-INF/bdp-plugin.json descriptors (skipping any already registered by code/ServiceLoader)
        List<ComponentPluginDescriptor> manifests = registry.loadManifestDescriptors(cl);
        if (!manifests.isEmpty()) {
            log.info("Loaded {} component plugin descriptor(s) from {}",
                    manifests.size(), ComponentPluginRegistry.MANIFEST_RESOURCE_PATH);
        }

        return registry;
    }

    public static void registerPluginWithOps(ComponentPluginRegistry pluginRegistry,
                                             ComponentOpsRegistry opsRegistry,
                                             BdpComponentPlugin plugin) {
        pluginRegistry.register(plugin);
        if (opsRegistry != null) {
            plugin.createOpsProvider().ifPresent(opsRegistry::register);
        }
    }
}
