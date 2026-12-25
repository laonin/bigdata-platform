package com.bdp.common.security;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK builder producing Kafka 3.8+ client properties with inline {@code sasl.jaas.config}
 * and inline PEM SSL truststore/keystore properties so remote Flink TaskManagers require zero
 * pre-distributed JKS or global JAAS files.
 * <p>
 * Never mutates {@code System.setProperty("java.security.auth.login.config", ...)}.
 */
public class KafkaClientPropertiesFactory {

    public static final Set<String> SUPPORTED_PROTOCOLS = Set.of(
            "PLAINTEXT", "SSL", "SASL_PLAINTEXT", "SASL_SSL"
    );
    public static final Set<String> SUPPORTED_SASL_MECHANISMS = Set.of(
            "PLAIN", "SCRAM-SHA-256", "SCRAM-SHA-512", "GSSAPI"
    );

    public record BuiltKafkaConfig(
            Map<String, String> properties,
            List<KeytabMaterializer.Lease> leases
    ) implements AutoCloseable {
        public BuiltKafkaConfig {
            properties = properties == null
                    ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(properties));
            leases = leases == null
                    ? List.of()
                    : Collections.unmodifiableList(new ArrayList<>(leases));
        }

        @Override
        public String toString() {
            return "BuiltKafkaConfig{propertyNames=" + properties.keySet() + ", leases=" + leases.size() + "}";
        }

        public Map<String, String> getProperties() {
            return properties;
        }

        public List<KeytabMaterializer.Lease> getLeases() {
            return leases;
        }

        @Override
        public void close() {
            for (KeytabMaterializer.Lease lease : leases) {
                if (lease != null) {
                    lease.close();
                }
            }
        }
    }

    public static Map<String, String> buildProperties(Map<String, Object> connectionConfig,
                                                      Map<String, Object> secretConfig) {
        return buildProperties(connectionConfig, secretConfig, null, "default-kafka", 1);
    }

    public static Map<String, String> buildProperties(Map<String, Object> connectionConfig,
                                                      Map<String, Object> secretConfig,
                                                      KeytabMaterializer keytabMaterializer,
                                                      String clusterKey,
                                                      int configVersion) {
        // A plain Map has no lifecycle. Refuse to materialize a keytab without a lease owner.
        if (connectionConfig != null && "GSSAPI".equalsIgnoreCase(
                firstNonBlank(connectionConfig, "saslMechanism", "sasl.mechanism"))) {
            throw new IllegalArgumentException("GSSAPI requires try-with-resources using buildConfig");
        }
        try (BuiltKafkaConfig config = buildConfig(connectionConfig, secretConfig, null, clusterKey, configVersion)) {
            return config.properties();
        }
    }

    public static BuiltKafkaConfig buildConfig(Map<String, Object> connectionConfig,
                                               Map<String, Object> secretConfig,
                                               KeytabMaterializer keytabMaterializer,
                                               String clusterKey,
                                               int configVersion) {
        Map<String, Object> conn = connectionConfig == null ? Map.of() : connectionConfig;
        Map<String, Object> sec = secretConfig == null ? Map.of() : secretConfig;

        Map<String, String> props = new LinkedHashMap<>();
        List<KeytabMaterializer.Lease> leases = new ArrayList<>();

        String bootstrapServers = firstNonBlank(conn, "bootstrapServers", "bootstrap.servers");
        if (bootstrapServers != null) {
            props.put("bootstrap.servers", bootstrapServers.trim());
        }

        String rawProtocol = firstNonBlank(conn, "securityProtocol", "security.protocol");
        String protocol = (rawProtocol == null ? "PLAINTEXT" : rawProtocol.trim().toUpperCase(Locale.ROOT));
        if (!SUPPORTED_PROTOCOLS.contains(protocol)) {
            throw new IllegalArgumentException("Unsupported Kafka securityProtocol: " + rawProtocol);
        }
        props.put("security.protocol", protocol);

        try {
            if (protocol.startsWith("SASL_")) {
                configureSasl(conn, sec, keytabMaterializer, clusterKey, configVersion, props, leases);
            }
            if ("SSL".equals(protocol) || "SASL_SSL".equals(protocol)) {
                configureSslPem(conn, sec, props);
            }
            return new BuiltKafkaConfig(props, leases);
        } catch (RuntimeException failure) {
            leases.forEach(KeytabMaterializer.Lease::close);
            throw failure;
        }
    }

    private static void configureSasl(Map<String, Object> conn,
                                      Map<String, Object> sec,
                                      KeytabMaterializer keytabMaterializer,
                                      String clusterKey,
                                      int configVersion,
                                      Map<String, String> props,
                                      List<KeytabMaterializer.Lease> leases) {
        String rawMechanism = firstNonBlank(conn, "saslMechanism", "sasl.mechanism");
        if (rawMechanism == null) {
            throw new IllegalArgumentException("Kafka saslMechanism is required when securityProtocol uses SASL");
        }
        String mechanism = rawMechanism.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED_SASL_MECHANISMS.contains(mechanism)) {
            throw new IllegalArgumentException("Unsupported Kafka saslMechanism: " + rawMechanism);
        }
        props.put("sasl.mechanism", mechanism);

        switch (mechanism) {
            case "PLAIN" -> {
                String username = requireCredential("saslUsername", conn, sec, "saslUsername", "username");
                String password = requireCredential("saslPassword", sec, Map.of(), "saslPassword", "password");
                props.put("sasl.jaas.config",
                        "org.apache.kafka.common.security.plain.PlainLoginModule required "
                                + "username=\"" + escapeJaasValue(username) + "\" "
                                + "password=\"" + escapeJaasValue(password) + "\";");
            }
            case "SCRAM-SHA-256", "SCRAM-SHA-512" -> {
                String username = requireCredential("saslUsername", conn, sec, "saslUsername", "username");
                String password = requireCredential("saslPassword", sec, Map.of(), "saslPassword", "password");
                props.put("sasl.jaas.config",
                        "org.apache.kafka.common.security.scram.ScramLoginModule required "
                                + "username=\"" + escapeJaasValue(username) + "\" "
                                + "password=\"" + escapeJaasValue(password) + "\";");
            }
            case "GSSAPI" -> {
                if (keytabMaterializer == null) {
                    throw new IllegalArgumentException("KeytabMaterializer is required for Kafka GSSAPI SASL");
                }
                String principal = requireCredential(
                        "kerberosPrincipal", conn, sec, "kerberosPrincipal", "saslKerberosPrincipal", "principal");
                String serviceName = firstNonBlank(
                        conn, "saslKerberosServiceName", "kerberosServiceName", "sasl.kerberos.service.name");
                if (serviceName == null) {
                    serviceName = "kafka";
                }
                byte[] keytabBytes = resolveBinarySecret(sec, "keytabBase64", "keytabBytes");
                if (keytabBytes == null || keytabBytes.length == 0) {
                    throw new IllegalArgumentException("keytabBase64 is required in secretConfig for Kafka GSSAPI SASL");
                }

                String logicalKey = (clusterKey == null || clusterKey.isBlank())
                        ? "kafka-" + principal
                        : clusterKey.trim();
                KeytabMaterializer.Lease lease = keytabMaterializer.acquire(
                        logicalKey, configVersion, keytabBytes, ".keytab");
                leases.add(lease);

                String keytabPath = lease.getPath().toAbsolutePath().toString();
                props.put("sasl.kerberos.service.name", serviceName);
                props.put("sasl.jaas.config",
                        "com.sun.security.auth.module.Krb5LoginModule required "
                                + "useKeyTab=true storeKey=true doNotPrompt=true "
                                + "serviceName=\"" + escapeJaasValue(serviceName) + "\" "
                                + "keyTab=\"" + escapeJaasValue(keytabPath) + "\" "
                                + "principal=\"" + escapeJaasValue(principal) + "\";");
            }
            default -> throw new IllegalArgumentException("Unsupported Kafka saslMechanism: " + mechanism);
        }
    }

    private static void configureSslPem(Map<String, Object> conn,
                                        Map<String, Object> sec,
                                        Map<String, String> props) {
        Object rawEndpointAlgo = conn.containsKey("sslEndpointIdentificationAlgorithm")
                ? conn.get("sslEndpointIdentificationAlgorithm")
                : conn.get("ssl.endpoint.identification.algorithm");
        String endpointAlgo = rawEndpointAlgo == null ? "https" : String.valueOf(rawEndpointAlgo).trim();
        props.put("ssl.endpoint.identification.algorithm", endpointAlgo);

        // 1. Truststore: inline PEM or Base64 JKS/PKCS12 -> inline PEM X.509 certificates
        String truststorePem = firstNonBlank(sec, "truststorePem", "ssl.truststore.certificates");
        String truststoreBase64 = firstNonBlank(sec, "truststoreBase64");
        if (truststorePem != null) {
            validatePemContainsBlock(truststorePem, "CERTIFICATE", "truststorePem");
            props.put("ssl.truststore.type", "PEM");
            props.put("ssl.truststore.certificates", truststorePem.trim());
        } else if (truststoreBase64 != null) {
            String tsType = firstNonBlank(conn, "truststoreType", "ssl.truststore.type");
            String tsPassword = firstNonBlank(sec, "truststorePassword", "ssl.truststore.password");
            String convertedCertsPem = convertKeyStoreCertificatesToPem(truststoreBase64, tsType, tsPassword);
            props.put("ssl.truststore.type", "PEM");
            props.put("ssl.truststore.certificates", convertedCertsPem);
        }

        // 2. Keystore (mTLS): inline PEM or Base64 JKS/PKCS12 -> inline PEM cert chain + PKCS#8 private key
        String keystoreCertChainPem = firstNonBlank(
                sec, "keystoreCertChainPem", "ssl.keystore.certificate.chain");
        String keystorePrivateKeyPem = firstNonBlank(
                sec, "keystorePrivateKeyPem", "ssl.keystore.key");
        String keystoreBase64 = firstNonBlank(sec, "keystoreBase64");

        if (keystoreCertChainPem != null || keystorePrivateKeyPem != null) {
            if (keystoreCertChainPem == null || keystorePrivateKeyPem == null) {
                throw new IllegalArgumentException(
                        "Both keystoreCertChainPem and keystorePrivateKeyPem must be supplied for mTLS PEM keystore");
            }
            validatePemContainsBlock(keystoreCertChainPem, "CERTIFICATE", "keystoreCertChainPem");
            validatePemContainsBlock(keystorePrivateKeyPem, "PRIVATE KEY", "keystorePrivateKeyPem");
            props.put("ssl.keystore.type", "PEM");
            props.put("ssl.keystore.certificate.chain", keystoreCertChainPem.trim());
            props.put("ssl.keystore.key", keystorePrivateKeyPem.trim());
            String keyPassword = firstNonBlank(sec, "keyPassword", "ssl.key.password");
            if (keyPassword != null && keystorePrivateKeyPem.contains("ENCRYPTED PRIVATE KEY")) {
                props.put("ssl.key.password", keyPassword);
            }
        } else if (keystoreBase64 != null) {
            String ksType = firstNonBlank(conn, "keystoreType", "ssl.keystore.type");
            String ksPassword = firstNonBlank(sec, "keystorePassword", "ssl.keystore.password");
            String keyPassword = firstNonBlank(sec, "keyPassword", "ssl.key.password");
            ConvertedPemKeyMaterial pemMaterial = convertKeyStoreKeyMaterialToPem(
                    keystoreBase64, ksType, ksPassword, keyPassword);
            props.put("ssl.keystore.type", "PEM");
            props.put("ssl.keystore.certificate.chain", pemMaterial.certificateChainPem());
            props.put("ssl.keystore.key", pemMaterial.privateKeyPem());
        }
    }

    private static String convertKeyStoreCertificatesToPem(String base64Store,
                                                           String storeTypeHint,
                                                           String storePassword) {
        KeyStore ks = loadKeyStoreFromBase64(base64Store, storeTypeHint, storePassword);
        try {
            List<String> pemBlocks = new ArrayList<>();
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                Certificate[] chain = ks.getCertificateChain(alias);
                if (chain != null && chain.length > 0) {
                    for (Certificate cert : chain) {
                        pemBlocks.add(toPemBlock("CERTIFICATE", cert.getEncoded()));
                    }
                } else {
                    Certificate single = ks.getCertificate(alias);
                    if (single != null) {
                        pemBlocks.add(toPemBlock("CERTIFICATE", single.getEncoded()));
                    }
                }
            }
            if (pemBlocks.isEmpty()) {
                throw new IllegalArgumentException("Decoded truststore contains zero X.509 certificates");
            }
            return String.join("\n", pemBlocks);
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed converting binary truststore to inline PEM certificates", ex);
        }
    }

    private static ConvertedPemKeyMaterial convertKeyStoreKeyMaterialToPem(String base64Store,
                                                                           String storeTypeHint,
                                                                           String storePassword,
                                                                           String keyPassword) {
        KeyStore ks = loadKeyStoreFromBase64(base64Store, storeTypeHint, storePassword);
        char[] effectiveKeyPass = keyPassword != null
                ? keyPassword.toCharArray()
                : (storePassword != null ? storePassword.toCharArray() : new char[0]);
        try {
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (!ks.isKeyEntry(alias)) {
                    continue;
                }
                Key key = ks.getKey(alias, effectiveKeyPass);
                if (!(key instanceof PrivateKey privateKey)) {
                    continue;
                }
                byte[] pkcs8Bytes = privateKey.getEncoded();
                if (pkcs8Bytes == null || pkcs8Bytes.length == 0) {
                    throw new IllegalStateException("PrivateKey in keystore alias '" + alias + "' is non-extractable");
                }
                Certificate[] chain = ks.getCertificateChain(alias);
                if (chain == null || chain.length == 0) {
                    Certificate single = ks.getCertificate(alias);
                    if (single != null) {
                        chain = new Certificate[]{single};
                    }
                }
                if (chain == null || chain.length == 0) {
                    throw new IllegalArgumentException(
                            "Keystore key entry '" + alias + "' has no associated X.509 certificate chain");
                }
                List<String> certBlocks = new ArrayList<>(chain.length);
                for (Certificate cert : chain) {
                    certBlocks.add(toPemBlock("CERTIFICATE", cert.getEncoded()));
                }
                String certChainPem = String.join("\n", certBlocks);
                String privateKeyPem = toPemBlock("PRIVATE KEY", pkcs8Bytes);
                return new ConvertedPemKeyMaterial(certChainPem, privateKeyPem);
            }
            throw new IllegalArgumentException("Decoded keystore contains no PrivateKey entry");
        } catch (IllegalArgumentException | IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed converting binary keystore to inline PEM key material", ex);
        }
    }

    private static KeyStore loadKeyStoreFromBase64(String base64Store, String storeTypeHint, String password) {
        final byte[] storeBytes;
        try {
            storeBytes = Base64.getMimeDecoder().decode(base64Store.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid Base64 data for binary KeyStore/TrustStore", ex);
        }
        char[] passChars = password == null ? null : password.toCharArray();
        List<String> typesToTry = new ArrayList<>();
        if (storeTypeHint != null && !storeTypeHint.isBlank() && !"PEM".equalsIgnoreCase(storeTypeHint)) {
            typesToTry.add(storeTypeHint.trim().toUpperCase(Locale.ROOT));
        }
        if (!typesToTry.contains("PKCS12")) {
            typesToTry.add("PKCS12");
        }
        if (!typesToTry.contains("JKS")) {
            typesToTry.add("JKS");
        }

        Exception lastError = null;
        for (String type : typesToTry) {
            try {
                KeyStore ks = KeyStore.getInstance(type);
                ks.load(new ByteArrayInputStream(storeBytes), passChars);
                return ks;
            } catch (Exception ex) {
                lastError = ex;
            }
        }
        throw new IllegalArgumentException("Unable to load PKCS12/JKS KeyStore from Base64 data", lastError);
    }

    private static String toPemBlock(String label, byte[] derBytes) {
        String encoded = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(derBytes);
        return "-----BEGIN " + label + "-----\n" + encoded + "\n-----END " + label + "-----";
    }

    private static void validatePemContainsBlock(String pem, String expectedSuffix, String fieldName) {
        if (!pem.contains("BEGIN ") || !pem.contains(expectedSuffix)) {
            throw new IllegalArgumentException("Field '" + fieldName + "' does not contain a valid PEM " + expectedSuffix);
        }
    }

    public static String escapeJaasValue(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("JAAS credential value must not be null");
        }
        if (raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0 || raw.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("JAAS credential value must not contain control/newline characters");
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static byte[] resolveBinarySecret(Map<String, Object> sec, String base64Key, String bytesKey) {
        Object rawBytes = sec.get(bytesKey);
        if (rawBytes instanceof byte[] b && b.length > 0) {
            return b;
        }
        Object b64Obj = sec.get(base64Key);
        if (b64Obj != null && !String.valueOf(b64Obj).isBlank()) {
            try {
                return Base64.getMimeDecoder().decode(String.valueOf(b64Obj).trim());
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid Base64 in secretConfig." + base64Key, ex);
            }
        }
        return null;
    }

    private static String requireCredential(String label,
                                            Map<String, Object> primary,
                                            Map<String, Object> secondary,
                                            String... candidateKeys) {
        String val = firstNonBlankEither(primary, secondary, candidateKeys);
        if (val == null) {
            throw new IllegalArgumentException("Missing required Kafka credential '" + label + "'");
        }
        return val;
    }

    private static String firstNonBlankEither(Map<String, Object> primary,
                                              Map<String, Object> secondary,
                                              String... keys) {
        String first = firstNonBlank(primary, keys);
        return first != null ? first : firstNonBlank(secondary, keys);
    }

    private static String firstNonBlank(Map<String, Object> map, String... keys) {
        if (map == null || map.isEmpty()) {
            return null;
        }
        for (String key : keys) {
            Object val = map.get(key);
            if (val != null) {
                String str = String.valueOf(val);
                if (!str.isBlank()) {
                    return str;
                }
            }
        }
        return null;
    }

    private record ConvertedPemKeyMaterial(String certificateChainPem, String privateKeyPem) {}
}
