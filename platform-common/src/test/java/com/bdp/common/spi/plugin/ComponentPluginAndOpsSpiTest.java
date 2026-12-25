package com.bdp.common.spi.plugin;

import com.bdp.common.domain.ComponentType;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.dto.flink.FeatureLoadAckRequestDto;
import com.bdp.common.dto.flink.FlinkBootstrapSpecDto;
import com.bdp.common.dto.flink.FlinkMetadataSnapshotDto;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.dto.flink.TopicSourceBindingDto;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.ops.ComponentHealthReport;
import com.bdp.common.spi.ops.ComponentInstanceSpec;
import com.bdp.common.spi.ops.ComponentOpsProvider;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ComponentPluginAndOpsSpiTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    public static class StarRocksTestPlugin implements BdpComponentPlugin {
        @Override
        public String typeCode() {
            return "STARROCKS";
        }

        @Override
        public ComponentPluginDescriptor descriptor() {
            return ComponentPluginDescriptor.builder()
                    .typeCode("STARROCKS")
                    .displayName("StarRocks OLAP")
                    .category("OLAP")
                    .defaultVersion("3.3.0")
                    .experimental(true)
                    .capabilities(Set.of("OPS_PROBE"))
                    .supportedDeploymentModes(List.of("EXTERNAL"))
                    .connectionSchema(Map.of(
                            "type", "object",
                            "required", List.of("feHttpUrl", "httpPort"),
                            "additionalProperties", false,
                            "properties", Map.of(
                                    "feHttpUrl", Map.of("type", "string", "pattern", "^https?://.+"),
                                    "httpPort", Map.of("type", "integer", "minimum", 1, "maximum", 65535),
                                    "loadMode", Map.of("type", "string", "enum", List.of("STREAM_LOAD", "ROUTINE_LOAD")),
                                    "tlsEnabled", Map.of("type", "boolean")
                            )
                    ))
                    .secretSchema(Map.of(
                            "type", "object",
                            "required", List.of("password"),
                            "properties", Map.of(
                                    "password", Map.of("type", "string", "minLength", 6)
                            )
                    ))
                    .build();
        }

        @Override
        public Optional<ComponentOpsProvider> createOpsProvider() {
            return Optional.of(spec -> {
                ComponentHealthReport report = new ComponentHealthReport();
                report.setInstanceCode(spec.getInstanceCode());
                report.setComponentType(spec.getComponentType());
                report.setDisplayName(spec.getDisplayName());
                report.setVersion(spec.getVersion());
                report.setStatus("UP");
                report.setPhysicalClusterId("sr-cluster-uuid-01");
                report.setEndpointSummary(spec.getStringEndpoint("feHttpUrl", ""));
                report.setMetrics(Map.of("feNodes", 3));
                return report;
            });
        }
    }

    @Test
    void nonEnumStarRocksPluginFlowsThroughRegistryOpsAndJacksonSerialization() throws Exception {
        ComponentPluginRegistry pluginRegistry = new ComponentPluginRegistry();
        ComponentOpsRegistry opsRegistry = new ComponentOpsRegistry();

        StarRocksTestPlugin starRocksPlugin = new StarRocksTestPlugin();
        pluginRegistry.register(starRocksPlugin);

        ComponentOpsProvider starRocksOps = new ComponentOpsProvider() {
            @Override
            public String supportedTypeCode() {
                return "starrocks"; // mixed/lowercase normalized to STARROCKS
            }

            @Override
            public ComponentHealthReport checkHealth(ComponentInstanceSpec spec) {
                return starRocksPlugin.createOpsProvider().orElseThrow().checkHealth(spec);
            }
        };
        opsRegistry.register(starRocksOps);

        assertNull(starRocksOps.supportedType());
        assertTrue(pluginRegistry.isRegistered("starrocks"));
        assertEquals("STARROCKS", pluginRegistry.requireDescriptor("STARROCKS").getTypeCode());

        ComponentInstanceSpec spec = new ComponentInstanceSpec(
                "sr-prod-01",
                "starrocks",
                "StarRocks Production",
                "3.3.0",
                2,
                Map.of("feHttpUrl", "https://sr-fe.internal:8030", "httpPort", 8030),
                Map.of("password", "TopSecretPassword123!")
        );
        assertEquals("STARROCKS", spec.getComponentType());
        assertNull(spec.getComponentTypeEnum());
        assertEquals(2, spec.getConfigVersion());
        assertEquals("TopSecretPassword123!", spec.getStringSecret("password", ""));
        assertFalse(spec.toString().contains("TopSecretPassword123!"), "ComponentInstanceSpec.toString() must redact secrets");

        ComponentHealthReport report = opsRegistry.requireProvider("STARROCKS").checkHealth(spec);
        assertEquals("STARROCKS", report.getComponentType());
        assertNull(report.getComponentTypeEnum());
        assertEquals("sr-cluster-uuid-01", report.getPhysicalClusterId());

        String json = objectMapper.writeValueAsString(report);
        assertTrue(json.contains("\"componentType\":\"STARROCKS\""));
        assertFalse(json.contains("componentTypeEnum"));

        ComponentHealthReport deserialized = objectMapper.readValue(json, ComponentHealthReport.class);
        assertEquals("STARROCKS", deserialized.getComponentType());
        assertNull(deserialized.getComponentTypeEnum());
        assertEquals("sr-cluster-uuid-01", deserialized.getPhysicalClusterId());
    }

    @Test
    void legacyEnumCompatibilityAndPhysicalClusterIdMetricsFallback() throws Exception {
        ComponentOpsRegistry opsRegistry = new ComponentOpsRegistry();
        opsRegistry.register(new ComponentOpsProvider() {
            @Override
            public ComponentType supportedType() {
                return ComponentType.KAFKA;
            }

            @Override
            public ComponentHealthReport checkHealth(ComponentInstanceSpec spec) {
                ComponentHealthReport r = new ComponentHealthReport();
                r.setInstanceCode(spec.getInstanceCode());
                r.setComponentType(ComponentType.KAFKA);
                r.setStatus("UP");
                r.setMetrics(Map.of("clusterId", "kraft-id-99"));
                return r;
            }
        });

        ComponentInstanceSpec spec = new ComponentInstanceSpec(
                "kafka-main", ComponentType.KAFKA, "Kafka", "3.8.0", Map.of("bootstrapServers", "127.0.0.1:9092"));
        assertEquals("KAFKA", spec.getComponentType());
        assertEquals(ComponentType.KAFKA, spec.getComponentTypeEnum());

        ComponentHealthReport report = opsRegistry.requireProvider("kafka").checkHealth(spec);
        assertEquals("KAFKA", report.getComponentType());
        assertEquals(ComponentType.KAFKA, report.getComponentTypeEnum());
        assertEquals("kraft-id-99", report.getPhysicalClusterId());

        String specJson = objectMapper.writeValueAsString(spec);
        ComponentInstanceSpec specCopy = objectMapper.readValue(specJson, ComponentInstanceSpec.class);
        assertEquals("KAFKA", specCopy.getComponentType());
        assertEquals(ComponentType.KAFKA, specCopy.getComponentTypeEnum());
    }

    @Test
    void duplicateAndInvalidTypeCodesAreRejected() {
        ComponentPluginRegistry pluginRegistry = new ComponentPluginRegistry();
        StarRocksTestPlugin plugin = new StarRocksTestPlugin();
        pluginRegistry.register(plugin);

        assertThrows(IllegalStateException.class, () -> pluginRegistry.register(new StarRocksTestPlugin()));
        assertThrows(IllegalStateException.class, () -> pluginRegistry.registerDescriptor(plugin.descriptor()));
        assertThrows(IllegalArgumentException.class, () ->
                ComponentPluginDescriptor.normalizeAndValidateTypeCode("1INVALID"));
        assertThrows(IllegalArgumentException.class, () ->
                ComponentPluginDescriptor.normalizeAndValidateTypeCode("bad-hyphen"));

        ComponentOpsRegistry opsRegistry = new ComponentOpsRegistry();
        ComponentOpsProvider p1 = new ComponentOpsProvider() {
            @Override
            public String supportedTypeCode() {
                return "STARROCKS";
            }

            @Override
            public ComponentHealthReport checkHealth(ComponentInstanceSpec spec) {
                return new ComponentHealthReport();
            }
        };
        opsRegistry.register(p1);
        assertThrows(IllegalStateException.class, () -> opsRegistry.register(p1));

        // Provider implementing neither supportedType() nor supportedTypeCode() fails fast
        ComponentOpsProvider brokenProvider = spec -> new ComponentHealthReport();
        assertThrows(IllegalStateException.class, () -> opsRegistry.register(brokenProvider));
    }

    @Test
    void serviceLoaderAndManifestDiscoveryFromClasspath(@TempDir Path tempClasspath) throws IOException {
        Path servicesDir = tempClasspath.resolve("META-INF/services");
        Files.createDirectories(servicesDir);
        Files.writeString(
                servicesDir.resolve(BdpComponentPlugin.class.getName()),
                StarRocksTestPlugin.class.getName() + "\n",
                StandardCharsets.UTF_8
        );

        Path manifestFile = tempClasspath.resolve("META-INF/bdp-plugin.json");
        Files.writeString(
                manifestFile,
                """
                {
                  "plugins": [
                    {
                      "typeCode": "CLICKHOUSE",
                      "displayName": "ClickHouse Analytics",
                      "category": "OLAP",
                      "defaultVersion": "24.8",
                      "experimental": true,
                      "capabilities": ["OPS_PROBE"],
                      "supportedDeploymentModes": ["EXTERNAL"],
                      "connectionSchema": {
                        "type": "object",
                        "required": ["httpUrl"],
                        "properties": { "httpUrl": { "type": "string" } }
                      },
                      "secretSchema": { "type": "object" }
                    }
                  ]
                }
                """,
                StandardCharsets.UTF_8
        );

        ComponentPluginRegistry registry = new ComponentPluginRegistry();
        try (URLClassLoader cl = new URLClassLoader(
                new URL[]{tempClasspath.toUri().toURL()},
                getClass().getClassLoader())) {
            List<ComponentPluginDescriptor> fromSl = registry.discoverFromServiceLoader(cl);
            assertEquals(1, fromSl.size());
            assertTrue(registry.getPlugin("STARROCKS").isPresent());

            List<ComponentPluginDescriptor> fromManifest = registry.loadManifestDescriptors(cl);
            assertEquals(1, fromManifest.size());
            assertEquals("CLICKHOUSE", registry.requireDescriptor("clickhouse").getTypeCode());
        }
    }

    @Test
    void pluginJsonSchemaValidatorChecksRequiredTypesBoundsPatternsEnumsAndAdditionalProperties() {
        ComponentPluginDescriptor descriptor = new StarRocksTestPlugin().descriptor();

        // Valid config
        List<String> ok = PluginJsonSchemaValidator.validateDescriptorConfigs(
                descriptor,
                Map.of(
                        "feHttpUrl", "https://sr-fe:8030",
                        "httpPort", 8030,
                        "loadMode", "STREAM_LOAD",
                        "tlsEnabled", true
                ),
                Map.of("password", "strongPass!")
        );
        assertTrue(ok.isEmpty(), () -> "Expected no schema violations but got: " + ok);

        // Invalid config hitting required blank, regex pattern, min/max, enum, type, additionalProperties, minLength
        List<String> violations = PluginJsonSchemaValidator.validate(
                descriptor.getConnectionSchema(),
                Map.of(
                        "feHttpUrl", "ftp://bad-scheme",
                        "httpPort", 70000,
                        "loadMode", "INVALID_MODE",
                        "tlsEnabled", "not-a-boolean",
                        "rogueField", 123
                )
        );
        assertEquals(5, violations.size(), () -> "Unexpected violations: " + violations);

        // Blank required string rejected
        List<String> blankViolations = PluginJsonSchemaValidator.validate(
                descriptor.getConnectionSchema(),
                Map.of("feHttpUrl", "   ")
        );
        assertEquals(2, blankViolations.size());

        BdpException ex = assertThrows(BdpException.class, () ->
                PluginJsonSchemaValidator.validateDescriptorConfigsOrThrow(
                        descriptor, Map.of(), Map.of("password", "123")));
        assertEquals("PLUGIN_SCHEMA_VALIDATION_FAILED", ex.getErrorCode());
        assertEquals(400, ex.getHttpStatus());
    }

    @Test
    void flinkWorkloadContractDtosSerializeCleanlyAndRedactSecretsInToString() throws Exception {
        FeatureMetadataDto feature = new FeatureMetadataDto();
        feature.setId(10L);
        feature.setFeatureCode("user_pay_sum");
        feature.setSinkDatasourceId(42L);
        assertEquals(42L, feature.getSinkDatasourceId());

        FeatureOutputRecord outputRecord = new FeatureOutputRecord();
        outputRecord.setFeatureId(10L);
        outputRecord.setSinkDatasourceId(42L);
        assertEquals(42L, outputRecord.getSinkDatasourceId());

        ResolvedStorageSpecDto sinkSpec = new ResolvedStorageSpecDto(
                42L, "doris_rt_sink", "DORIS_SINK", "doris-prod", "DORIS", 3,
                "rt_feature_vals",
                Map.of("feHttpNodes", "https://fe1:8443"),
                Map.of("password", "SuperSecretDorisPw!")
        );
        assertFalse(sinkSpec.toString().contains("SuperSecretDorisPw!"));

        FlinkBootstrapSpecDto bootstrap = new FlinkBootstrapSpecDto();
        bootstrap.setAttemptId(101L);
        bootstrap.setJobId(7L);
        bootstrap.setFlinkJobName("bdp-rt-prod");
        bootstrap.setEnvironmentCode("prod");
        bootstrap.setKafkaClusterCode("kafka-prod");
        bootstrap.setKafkaConfigVersion(2);
        bootstrap.setKafkaClientProperties(Map.of(
                "bootstrap.servers", "kafka1:9093",
                "sasl.jaas.config", "ScramLoginModule required username=\"u\" password=\"UltraSecretKafkaPw!\";",
                "ssl.keystore.key", "-----BEGIN PRIVATE KEY-----\nSECRETKEYDATA\n-----END PRIVATE KEY-----"
        ));
        bootstrap.setTopicBindings(List.of(
                new TopicSourceBindingDto("orders_tp", 5L, "kafka_orders", "FLAT_JSON", "event_type")
        ));
        bootstrap.setCutoverTs(1700000000000L);
        bootstrap.setMaxOutOfOrdernessMs(900_000L);
        bootstrap.setMaxWindowLookbackMs(3_600_000L);
        bootstrap.setReplayStartTimestampMs(1699995500000L);
        bootstrap.setEndOffsetsAtLaunch(Map.of("orders_tp-0", 1500L));
        bootstrap.setMaxMetadataStaleSeconds(300);
        bootstrap.setPollIntervalMs(10_000L);

        String bootstrapToString = bootstrap.toString();
        assertFalse(bootstrapToString.contains("UltraSecretKafkaPw!"));
        assertFalse(bootstrapToString.contains("SECRETKEYDATA"));

        String bootstrapJson = objectMapper.writeValueAsString(bootstrap);
        FlinkBootstrapSpecDto bootstrapCopy = objectMapper.readValue(bootstrapJson, FlinkBootstrapSpecDto.class);
        assertEquals(101L, bootstrapCopy.getAttemptId());
        assertEquals("orders_tp", bootstrapCopy.getTopicBindings().get(0).getTopic());
        assertEquals(1500L, bootstrapCopy.getEndOffsetsAtLaunch().get("orders_tp-0"));

        FlinkMetadataSnapshotDto snapshot = new FlinkMetadataSnapshotDto();
        snapshot.setSnapshotEpoch(9L);
        snapshot.setGeneratedAtMs(1700000010000L);
        snapshot.setCutoverTs(1700000000000L);
        snapshot.setFeatures(List.of(feature));
        snapshot.setSinkDatasources(Map.of(42L, sinkSpec));
        assertFalse(snapshot.toString().contains("SuperSecretDorisPw!"));

        FlinkMetadataSnapshotDto snapshotCopy = objectMapper.readValue(
                objectMapper.writeValueAsString(snapshot), FlinkMetadataSnapshotDto.class);
        assertEquals(42L, snapshotCopy.getFeatures().get(0).getSinkDatasourceId());
        assertEquals("SuperSecretDorisPw!",
                snapshotCopy.getSinkDatasources().get(42L).getSecretConfig().get("password"));

        FeatureLoadAckRequestDto ack = new FeatureLoadAckRequestDto();
        ack.setAttemptId(101L);
        ack.setJobId("flink-remote-jid");
        ack.setFeatureId(10L);
        ack.setFeatureVersion(2);
        ack.setSubtaskIndex(0);
        ack.setTotalSubtasks(4);
        ack.setAckStatus("SUCCESS");
        ack.setLifecycleStage("ONLINE");
        ack.setCatchupCompleted(true);
        ack.setCheckpointId(15L);
        ack.setLateDroppedEvents(3L);
        ack.setMessage("Caught up and checkpointed");

        FeatureLoadAckRequestDto ackCopy = objectMapper.readValue(
                objectMapper.writeValueAsString(ack), FeatureLoadAckRequestDto.class);
        assertTrue(ackCopy.isCatchupCompleted());
        assertEquals(15L, ackCopy.getCheckpointId());
        assertEquals("ONLINE", ackCopy.getLifecycleStage());
    }
}
