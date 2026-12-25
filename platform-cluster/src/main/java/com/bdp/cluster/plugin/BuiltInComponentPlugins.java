package com.bdp.cluster.plugin;

import com.bdp.common.spi.plugin.BdpComponentPlugin;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Built-in {@link BdpComponentPlugin} definitions and JSON Schemas for
 * {@code KAFKA}, {@code HBASE}, {@code FLINK}, and {@code DORIS}.
 */
public final class BuiltInComponentPlugins {

    public static final String TYPE_KAFKA = "KAFKA";
    public static final String TYPE_HBASE = "HBASE";
    public static final String TYPE_FLINK = "FLINK";
    public static final String TYPE_DORIS = "DORIS";

    private BuiltInComponentPlugins() {
    }

    public static List<BdpComponentPlugin> all() {
        return List.of(
                simplePlugin(kafkaDescriptor()),
                simplePlugin(hbaseDescriptor()),
                simplePlugin(flinkDescriptor()),
                simplePlugin(dorisDescriptor())
        );
    }

    public static ComponentPluginDescriptor kafkaDescriptor() {
        Map<String, Object> connProps = new LinkedHashMap<>();
        connProps.put("bootstrapServers", prop("string", "Bootstrap Servers",
                "Comma-separated Kafka broker host:port endpoints", Map.of("minLength", 3)));
        connProps.put("securityProtocol", prop("string", "Security Protocol",
                "Kafka security.protocol (External SASL/SSL is Experimental until target-cluster live verification)",
                Map.of(
                        "enum", List.of("PLAINTEXT", "SSL", "SASL_PLAINTEXT", "SASL_SSL"),
                        "default", "PLAINTEXT"
                )));
        connProps.put("saslMechanism", prop("string", "SASL Mechanism",
                "SASL mechanism when using SASL_PLAINTEXT or SASL_SSL (Experimental until target-cluster live verification)",
                Map.of("enum", List.of("PLAIN", "SCRAM-SHA-256", "SCRAM-SHA-512", "GSSAPI"))));
        connProps.put("saslUsername", prop("string", "SASL Username", "PLAIN/SCRAM account name", Map.of()));
        connProps.put("truststoreType", prop("string", "Truststore type", "JKS or PKCS12", Map.of()));
        connProps.put("keystoreType", prop("string", "Keystore type", "JKS or PKCS12", Map.of()));
        connProps.put("kerberosServiceName", prop("string", "Kerberos Service Name",
                "Kafka SASL Kerberos service name (Experimental)", Map.of("default", "kafka")));
        connProps.put("kerberosPrincipal", prop("string", "Kerberos Principal",
                "Client Kerberos principal for GSSAPI (Experimental)", Map.of()));
        connProps.put("sslEndpointIdentificationAlgorithm", prop("string", "SSL Endpoint Identification Algorithm",
                "Hostname verification algorithm for TLS connections (default 'https')", Map.of("default", "https")));

        Map<String, Object> connectionSchema = objectSchema(
                "Kafka connection configuration. Note: External SASL/SSL connectivity is Experimental until target-cluster live verification.",
                List.of("bootstrapServers"),
                connProps
        );

        connectionSchema.put("additionalProperties", false);
        Map<String, Object> secProps = new LinkedHashMap<>();
        secProps.put("username", prop("string", "SASL Username", "PLAIN/SCRAM username", Map.of()));
        secProps.put("password", prop("string", "SASL Password", "PLAIN/SCRAM password", Map.of("format", "password")));
        secProps.put("keytabBase64", prop("string", "Keytab (Base64)",
                "Base64-encoded Kerberos keytab for GSSAPI (Experimental)", Map.of("format", "textarea")));
        secProps.put("truststorePem", prop("string", "Truststore Certificates (PEM)",
                "Inline PEM X.509 CA certificate(s) for TLS verification", Map.of("format", "textarea")));
        secProps.put("keystoreCertChainPem", prop("string", "Client Certificate Chain (PEM)",
                "Inline PEM X.509 client certificate chain for mTLS", Map.of("format", "textarea")));
        secProps.put("keystorePrivateKeyPem", prop("string", "Client Private Key (PEM)",
                "Inline PKCS#8 PEM private key for mTLS", Map.of("format", "textarea")));
        secProps.put("truststoreBase64", prop("string", "Truststore JKS/PKCS12 (Base64)",
                "Optional Base64 binary truststore converted to inline PEM", Map.of("format", "textarea")));
        secProps.put("truststorePassword", prop("string", "Truststore Password",
                "Password for binary truststore", Map.of("format", "password")));
        secProps.put("keystoreBase64", prop("string", "Keystore JKS/PKCS12 (Base64)",
                "Optional Base64 binary keystore converted to inline PEM", Map.of("format", "textarea")));
        secProps.put("keystorePassword", prop("string", "Keystore Password",
                "Password for binary keystore", Map.of("format", "password")));
        secProps.put("keyPassword", prop("string", "Private Key Password",
                "Private key password if encrypted", Map.of("format", "password")));

        Map<String, Object> secretSchema = objectSchema(
                "Encrypted Kafka SASL/SSL credentials (Experimental until target-cluster live verification).",
                List.of(),
                secProps
        );

        return ComponentPluginDescriptor.builder()
                .typeCode(TYPE_KAFKA)
                .displayName("Apache Kafka")
                .category("STREAMING")
                .defaultVersion("4.4.0")
                .experimental(false)
                .capabilities(Set.of(
                        PluginCapabilities.OPS_HEALTH,
                        PluginCapabilities.KAFKA_SOURCE,
                        PluginCapabilities.DATA_EXPLORER_KAFKA
                ))
                .supportedDeploymentModes(List.of("EXTERNAL_CLUSTER"))
                .connectionSchema(connectionSchema)
                .secretSchema(secretSchema)
                .build();
    }

    public static ComponentPluginDescriptor hbaseDescriptor() {
        Map<String, Object> connProps = new LinkedHashMap<>();
        connProps.put("columnFamily", prop("string", "Legacy HBase column family",
                "Explicit default family for migrated HBase tables", Map.of("minLength", 1)));
        connProps.put("zkQuorum", prop("string", "ZooKeeper Quorum",
                "Comma-separated ZooKeeper quorum hosts", Map.of("minLength", 1)));
        connProps.put("zkPort", prop("integer", "ZooKeeper Client Port",
                "ZooKeeper client port (1..65535)",
                Map.of("minimum", 1, "maximum", 65535, "default", 2181)));
        connProps.put("znodeParent", prop("string", "ZooKeeper ZNode Parent",
                "Root HBase znode in ZooKeeper", Map.of("default", "/hbase")));
        connProps.put("webUiUrl", prop("string", "HBase Master Web UI URL",
                "Optional HBase Master Web UI endpoint", Map.of("pattern", "^[^@?#]*$")));
        connProps.put("authMode", prop("string", "Authentication Mode",
                "SIMPLE or KERBEROS (KERBEROS is Experimental until live KDC cluster verification)",
                Map.of("enum", List.of("SIMPLE", "KERBEROS"), "default", "SIMPLE")));
        connProps.put("kerberosPrincipal", prop("string", "Client Kerberos Principal",
                "Client principal for isolated UGI keytab login (Experimental)", Map.of()));
        connProps.put("masterPrincipal", prop("string", "HBase Master Principal",
                "hbase.master.kerberos.principal (Experimental)", Map.of()));
        connProps.put("regionServerPrincipal", prop("string", "HBase RegionServer Principal",
                "hbase.regionserver.kerberos.principal (Experimental)", Map.of()));
        connProps.put("krb5ConfPath", prop("string", "krb5.conf Path",
                "Path to krb5.conf; conflicting paths in the same JVM are rejected (Experimental)", Map.of()));
        connProps.put("rpcTimeoutMs", prop("integer", "RPC Timeout (ms)",
                "HBase client RPC timeout in milliseconds",
                Map.of("minimum", 100, "maximum", 300000, "default", 5000)));

        Map<String, Object> connectionSchema = objectSchema(
                "HBase / ZooKeeper connection configuration. Note: KERBEROS mode is Experimental until live KDC verification.",
                List.of("zkQuorum"),
                connProps
        );

        connectionSchema.put("additionalProperties", false);
        Map<String, Object> secProps = new LinkedHashMap<>();
        secProps.put("keytabBase64", prop("string", "Kerberos Keytab (Base64)",
                "Base64-encoded client keytab materialized per cluster/version (Experimental)",
                Map.of("format", "textarea")));

        Map<String, Object> secretSchema = objectSchema(
                "Encrypted HBase Kerberos credentials (Experimental).",
                List.of(),
                secProps
        );

        return ComponentPluginDescriptor.builder()
                .typeCode(TYPE_HBASE)
                .displayName("Apache HBase")
                .category("STORAGE")
                .defaultVersion("3.0.1")
                .experimental(false)
                .capabilities(Set.of(
                        PluginCapabilities.OPS_HEALTH,
                        PluginCapabilities.HBASE_LOOKUP,
                        PluginCapabilities.HBASE_SINK,
                        PluginCapabilities.DATA_EXPLORER_HBASE
                ))
                .supportedDeploymentModes(List.of("STANDALONE", "DISTRIBUTED"))
                .connectionSchema(connectionSchema)
                .secretSchema(secretSchema)
                .build();
    }

    public static ComponentPluginDescriptor flinkDescriptor() {
        Map<String, Object> connProps = new LinkedHashMap<>();
        connProps.put("deploymentMode", prop("string", "Deployment Mode",
                "Flink execution target (YARN_APPLICATION and KUBERNETES_APPLICATION are Experimental)",
                Map.of(
                        "enum", List.of("SESSION_REST", "YARN_APPLICATION", "KUBERNETES_APPLICATION"),
                        "default", "SESSION_REST"
                )));
        connProps.put("restUrl", prop("string", "Flink REST URL",
                "JobManager REST endpoint (e.g. https://flink.internal:8081)", Map.of("pattern", "^[^@?#]*$")));
        connProps.put("yarnResourceManagerUrl", prop("string", "YARN ResourceManager URL",
                "Trusted ResourceManager API base URL for Application verification", Map.of("pattern", "^[^@?#]*$")));
        connProps.put("k8sApiUrl", prop("string", "Kubernetes API URL",
                "Trusted API server or authenticated proxy for namespace verification", Map.of("pattern", "^[^@?#]*$")));
        connProps.put("providedConnectorsVerified", prop("boolean", "Provided connectors verified",
                "Confirm the required connectors are installed on the Application cluster", Map.of("default", false)));
        connProps.put("flinkHome", prop("string", "Flink Home Directory",
                "Local Flink distribution path for CLI application submission (Experimental)", Map.of()));
        connProps.put("jarUri", prop("string", "Runtime JAR URI",
                "URI or path to flink-dynamic-runtime JAR", Map.of("pattern", "^[^@?#]*$")));
        connProps.put("yarnQueue", prop("string", "YARN Queue",
                "Target YARN queue for YARN_APPLICATION mode (Experimental)", Map.of()));
        connProps.put("hadoopConfDir", prop("string", "Hadoop Conf Dir",
                "HADOOP_CONF_DIR for YARN_APPLICATION mode (Experimental)", Map.of()));
        connProps.put("k8sClusterId", prop("string", "Kubernetes Cluster ID",
                "Flink kubernetes.cluster-id for KUBERNETES_APPLICATION mode (Experimental)", Map.of()));
        connProps.put("k8sNamespace", prop("string", "Kubernetes Namespace",
                "Target Kubernetes namespace for KUBERNETES_APPLICATION mode (Experimental)", Map.of()));
        connProps.put("k8sServiceAccount", prop("string", "Kubernetes Service Account",
                "ServiceAccount for Flink pods (Experimental)", Map.of()));
        connProps.put("k8sContainerImage", prop("string", "Kubernetes Container Image",
                "Container image for KUBERNETES_APPLICATION mode (Experimental)", Map.of()));
        connProps.put("tlsEnabled", prop("boolean", "TLS Enabled",
                "Require HTTPS TLS when communicating with Flink REST endpoint", Map.of("default", false)));

        Map<String, Object> connectionSchema = objectSchema(
                "Apache Flink compute cluster settings. Note: YARN_APPLICATION and KUBERNETES_APPLICATION modes are Experimental.",
                List.of("deploymentMode"),
                connProps
        );

        connectionSchema.put("additionalProperties", false);
        Map<String, Object> secProps = new LinkedHashMap<>();
        connectionSchema.put("allOf", List.of(
                applicationRequirements("YARN_APPLICATION", List.of("yarnQueue")),
                applicationRequirements("KUBERNETES_APPLICATION",
                        List.of("k8sClusterId", "k8sNamespace", "k8sServiceAccount", "k8sContainerImage"))));
        secProps.put("basicAuthUsername", prop("string", "HTTP Basic Auth Username",
                "Optional Basic Auth username for Flink REST endpoint", Map.of()));
        secProps.put("basicAuthPassword", prop("string", "HTTP Basic Auth Password",
                "Optional Basic Auth password for Flink REST endpoint", Map.of("format", "password")));
        secProps.put("truststorePem", prop("string", "Truststore Certificates (PEM)",
                "Custom PEM X.509 CA certificate(s) for Flink HTTPS REST endpoint", Map.of("format", "textarea")));

        Map<String, Object> secretSchema = objectSchema(
                "Encrypted Flink REST authentication and TLS truststore material.",
                List.of(),
                secProps
        );

        return ComponentPluginDescriptor.builder()
                .typeCode(TYPE_FLINK)
                .displayName("Apache Flink")
                .category("COMPUTE")
                .defaultVersion("2.3.1")
                .experimental(false)
                .capabilities(Set.of(
                        PluginCapabilities.OPS_HEALTH,
                        PluginCapabilities.FLINK_RUNTIME
                ))
                .supportedDeploymentModes(List.of("SESSION_REST", "YARN_APPLICATION", "KUBERNETES_APPLICATION"))
                .connectionSchema(connectionSchema)
                .secretSchema(secretSchema)
                .build();
    }

    public static ComponentPluginDescriptor dorisDescriptor() {
        Map<String, Object> connProps = new LinkedHashMap<>();
        connProps.put("feHost", prop("string", "FE Host",
                "Apache Doris Frontend hostname or IP", Map.of("minLength", 1)));
        connProps.put("queryPort", prop("integer", "FE MySQL Query Port",
                "Doris FE MySQL protocol port",
                Map.of("minimum", 1, "maximum", 65535, "default", 9030)));
        connProps.put("feHttpPort", prop("integer", "FE HTTP Port",
                "Doris FE HTTP / Stream Load port",
                Map.of("minimum", 1, "maximum", 65535, "default", 8030)));
        connProps.put("beHttpPort", prop("integer", "BE HTTP Port",
                "Default Doris BE HTTP / Stream Load port",
                Map.of("minimum", 1, "maximum", 65535, "default", 8040)));
        connProps.put("allowedRedirectEndpoints", prop("array", "Allowed Stream Load Redirect Endpoints",
                "Trusted FE/BE host:port allowlist permitted to receive Stream Load Authorization headers on 307 redirect",
                Map.of("items", Map.of(
                        "type", "string",
                        "pattern", "^[^:\\s]+:[0-9]{1,5}$"
                ))));
        connProps.put("database", prop("string", "Default Database",
                "Optional default Doris database name", Map.of()));
        connProps.put("username", prop("string", "Database Username",
                "Doris MySQL / Stream Load username", Map.of("minLength", 1)));
        connProps.put("tlsEnabled", prop("boolean", "TLS Enabled",
                "Enable TLS for Doris JDBC metadata queries and HTTPS Stream Load", Map.of("default", false)));

        Map<String, Object> connectionSchema = objectSchema(
                "Apache Doris FE/BE query and Stream Load configuration.",
                List.of("feHost", "username"),
                connProps
        );

        connectionSchema.put("additionalProperties", false);
        Map<String, Object> secProps = new LinkedHashMap<>();
        secProps.put("password", prop("string", "Database Password",
                "Doris password (encrypted at rest, never exposed in public responses)",
                Map.of("format", "password")));
        secProps.put("truststorePem", prop("string", "Truststore Certificates (PEM)",
                "Custom PEM X.509 CA certificate(s) for Doris TLS", Map.of("format", "textarea")));

        Map<String, Object> secretSchema = objectSchema(
                "Encrypted Doris database password and TLS truststore material.",
                List.of(),
                secProps
        );

        return ComponentPluginDescriptor.builder()
                .typeCode(TYPE_DORIS)
                .displayName("Apache Doris")
                .category("OLAP")
                .defaultVersion("4.2.0")
                .experimental(false)
                .capabilities(Set.of(
                        PluginCapabilities.OPS_HEALTH,
                        PluginCapabilities.DORIS_OFFLINE,
                        PluginCapabilities.DORIS_SINK,
                        PluginCapabilities.DATA_EXPLORER_DORIS
                ))
                .supportedDeploymentModes(List.of("EXTERNAL_CLUSTER"))
                .connectionSchema(connectionSchema)
                .secretSchema(secretSchema)
                .build();
    }

    private static BdpComponentPlugin simplePlugin(ComponentPluginDescriptor descriptor) {
        return new BdpComponentPlugin() {
            @Override
            public String typeCode() {
                return descriptor.getTypeCode();
            }

            @Override
            public ComponentPluginDescriptor descriptor() {
                return descriptor;
            }
        };
    }

    private static Map<String, Object> applicationRequirements(String mode, List<String> fields) {
        List<String> required = new java.util.ArrayList<>(List.of("flinkHome", "jarUri", "providedConnectorsVerified"));
        required.addAll(fields);
        return Map.of("if", Map.of("properties", Map.of("deploymentMode", Map.of("enum", List.of(mode)))),
                "then", Map.of("required", required,
                        "properties", Map.of("providedConnectorsVerified", Map.of("enum", List.of(true)))));
    }

    private static Map<String, Object> objectSchema(String description,
                                                    List<String> required,
                                                    Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("description", description);
        if (required != null && !required.isEmpty()) {
            schema.put("required", required);
        }
        schema.put("properties", properties);
        return schema;
    }

    private static Map<String, Object> prop(String type,
                                            String title,
                                            String description,
                                            Map<String, Object> extras) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", type);
        map.put("title", title);
        map.put("description", description);
        if (extras != null && !extras.isEmpty()) {
            map.putAll(extras);
        }
        return map;
    }
}
