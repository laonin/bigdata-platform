package com.bdp.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KafkaClientPropertiesFactoryTest {

    /**
     * Self-signed RSA-2048 test PKCS12 fixture (CN=kafka-test.bdp.local, O=BDP, password: changeit).
     */
    private static final String TEST_PKCS12_BASE64 =
            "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";

    @Test
    void buildsPlaintextAndSaslPlainWithProperJaasEscapingAndZeroSystemPropertyMutation() {
        String priorJaasProp = System.getProperty("java.security.auth.login.config");

        Map<String, String> plainProps = KafkaClientPropertiesFactory.buildProperties(
                Map.of("bootstrapServers", "10.0.0.1:9092"),
                Map.of()
        );
        assertEquals("10.0.0.1:9092", plainProps.get("bootstrap.servers"));
        assertEquals("PLAINTEXT", plainProps.get("security.protocol"));

        Map<String, String> saslPlain = KafkaClientPropertiesFactory.buildProperties(
                Map.of(
                        "bootstrapServers", "10.0.0.1:9093",
                        "securityProtocol", "SASL_PLAINTEXT",
                        "saslMechanism", "PLAIN",
                        "saslUsername", "svc_user"
                ),
                Map.of("saslPassword", "p@ss\"with\\slash")
        );
        assertEquals("SASL_PLAINTEXT", saslPlain.get("security.protocol"));
        assertEquals("PLAIN", saslPlain.get("sasl.mechanism"));
        assertEquals(
                "org.apache.kafka.common.security.plain.PlainLoginModule required "
                        + "username=\"svc_user\" password=\"p@ss\\\"with\\\\slash\";",
                saslPlain.get("sasl.jaas.config")
        );
        assertEquals(priorJaasProp, System.getProperty("java.security.auth.login.config"));

        // Newline injection attempt in JAAS credential must be rejected
        assertThrows(IllegalArgumentException.class, () ->
                KafkaClientPropertiesFactory.buildProperties(
                        Map.of(
                                "securityProtocol", "SASL_PLAINTEXT",
                                "saslMechanism", "PLAIN",
                                "saslUsername", "bad\nuser"
                        ),
                        Map.of("saslPassword", "pw")
                ));
    }

    @Test
    void buildsSaslSslScram256And512WithInlinePemCertificatesAndZeroLocalFiles() {
        String sampleCertPem = "-----BEGIN CERTIFICATE-----\nMIIB...SAMPLE...\n-----END CERTIFICATE-----";
        String sampleKeyPem = "-----BEGIN PRIVATE KEY-----\nMIIE...KEY...\n-----END PRIVATE KEY-----";

        KafkaClientPropertiesFactory.BuiltKafkaConfig scram256 = KafkaClientPropertiesFactory.buildConfig(
                Map.of(
                        "bootstrapServers", "kafka-tls.bdp.local:9094",
                        "securityProtocol", "SASL_SSL",
                        "saslMechanism", "SCRAM-SHA-256",
                        "saslUsername", "flink_consumer"
                ),
                Map.of(
                        "saslPassword", "scram256Secret",
                        "truststorePem", sampleCertPem,
                        "keystoreCertChainPem", sampleCertPem,
                        "keystorePrivateKeyPem", sampleKeyPem
                ),
                null,
                "kafka-prod",
                1
        );
        assertTrue(scram256.leases().isEmpty(), "Inline PEM + SCRAM must require zero local files");
        Map<String, String> props = scram256.properties();
        assertEquals("SASL_SSL", props.get("security.protocol"));
        assertEquals("SCRAM-SHA-256", props.get("sasl.mechanism"));
        assertTrue(props.get("sasl.jaas.config").contains("ScramLoginModule required"));
        assertEquals("https", props.get("ssl.endpoint.identification.algorithm"));
        assertEquals("PEM", props.get("ssl.truststore.type"));
        assertEquals(sampleCertPem, props.get("ssl.truststore.certificates"));
        assertEquals("PEM", props.get("ssl.keystore.type"));
        assertEquals(sampleCertPem, props.get("ssl.keystore.certificate.chain"));
        assertEquals(sampleKeyPem, props.get("ssl.keystore.key"));

        Map<String, String> scram512 = KafkaClientPropertiesFactory.buildProperties(
                Map.of(
                        "securityProtocol", "SASL_SSL",
                        "saslMechanism", "SCRAM-SHA-512",
                        "saslUsername", "admin_scram",
                        "sslEndpointIdentificationAlgorithm", ""
                ),
                Map.of(
                        "saslPassword", "scram512Secret",
                        "truststorePem", sampleCertPem
                )
        );
        assertEquals("SCRAM-SHA-512", scram512.get("sasl.mechanism"));
        assertEquals("", scram512.get("ssl.endpoint.identification.algorithm"));
    }

    @Test
    void convertsInMemoryPkcs12KeystoreAndTruststoreToValidInlinePem() throws Exception {
        // Also build a truststore-only PKCS12 from the extracted X.509 certificate in memory
        KeyStore sourceKs = KeyStore.getInstance("PKCS12");
        sourceKs.load(
                new ByteArrayInputStream(Base64.getDecoder().decode(TEST_PKCS12_BASE64)),
                "changeit".toCharArray()
        );
        Certificate expectedCert = sourceKs.getCertificate("testclient");
        assertNotNull(expectedCert);

        KeyStore trustOnlyKs = KeyStore.getInstance("PKCS12");
        trustOnlyKs.load(null, "trustpass".toCharArray());
        trustOnlyKs.setCertificateEntry("ca-root", expectedCert);
        ByteArrayOutputStream trustBaos = new ByteArrayOutputStream();
        trustOnlyKs.store(trustBaos, "trustpass".toCharArray());
        String truststoreBase64 = Base64.getEncoder().encodeToString(trustBaos.toByteArray());

        Map<String, String> props = KafkaClientPropertiesFactory.buildProperties(
                Map.of(
                        "bootstrapServers", "kafka-mtls.bdp.local:9093",
                        "securityProtocol", "SSL",
                        "truststoreType", "PKCS12",
                        "keystoreType", "PKCS12"
                ),
                Map.of(
                        "truststoreBase64", truststoreBase64,
                        "truststorePassword", "trustpass",
                        "keystoreBase64", TEST_PKCS12_BASE64,
                        "keystorePassword", "changeit",
                        "keyPassword", "changeit"
                )
        );

        assertEquals("SSL", props.get("security.protocol"));
        assertEquals("PEM", props.get("ssl.truststore.type"));
        assertEquals("PEM", props.get("ssl.keystore.type"));
        assertNull(props.get("ssl.key.password"),
                "Unencrypted PKCS#8 PEM private key must not set ssl.key.password");

        String trustPem = props.get("ssl.truststore.certificates");
        String chainPem = props.get("ssl.keystore.certificate.chain");
        String keyPem = props.get("ssl.keystore.key");

        assertTrue(trustPem.startsWith("-----BEGIN CERTIFICATE-----"));
        assertTrue(chainPem.startsWith("-----BEGIN CERTIFICATE-----"));
        assertTrue(keyPem.startsWith("-----BEGIN PRIVATE KEY-----"));

        // Cryptographically parse back the emitted PEM cert & private key and verify RSA signature!
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate parsedTrustCert = (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(trustPem.getBytes(StandardCharsets.US_ASCII)));
        X509Certificate parsedChainCert = (X509Certificate) cf.generateCertificate(
                new ByteArrayInputStream(chainPem.getBytes(StandardCharsets.US_ASCII)));
        assertTrue(parsedTrustCert.getSubjectX500Principal().getName().contains("CN=kafka-test.bdp.local"));
        assertArrayEquals(expectedCert.getEncoded(), parsedChainCert.getEncoded());

        String strippedKeyB64 = keyPem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] pkcs8Der = Base64.getDecoder().decode(strippedKeyB64);
        PrivateKey parsedPrivateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(pkcs8Der));

        byte[] challenge = "bdp-kafka-mtls-inline-pem-challenge".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(parsedPrivateKey);
        signer.update(challenge);
        byte[] sig = signer.sign();

        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(parsedChainCert.getPublicKey());
        verifier.update(challenge);
        assertTrue(verifier.verify(sig), "Converted inline PEM PrivateKey must match inline PEM X.509 certificate");
    }

    @Test
    void buildsGssapiKerberosWithReferenceCountedKeytabLease(@TempDir Path tempDir) throws Exception {
        byte[] fakeKeytab = new byte[]{0x05, 0x02, 0x00, 0x1A, 0x4B, 0x52, 0x42, 0x35};
        String keytabB64 = Base64.getEncoder().encodeToString(fakeKeytab);

        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("bdp-secrets-kafka"))) {
            Path leasedKeytabPath;
            try (KafkaClientPropertiesFactory.BuiltKafkaConfig built =
                         KafkaClientPropertiesFactory.buildConfig(
                                 Map.of(
                                         "bootstrapServers", "kafka-krb.bdp.local:9092",
                                         "securityProtocol", "SASL_PLAINTEXT",
                                         "saslMechanism", "GSSAPI",
                                         "kerberosPrincipal", "flink/worker@BDP.LOCAL",
                                         "saslKerberosServiceName", "kafka"
                                 ),
                                 Map.of("keytabBase64", keytabB64),
                                 materializer,
                                 "kafka-krb-cluster",
                                 3
                         )) {
                assertEquals(1, built.leases().size());
                leasedKeytabPath = built.leases().get(0).getPath();
                assertTrue(Files.exists(leasedKeytabPath));
                assertArrayEquals(fakeKeytab, Files.readAllBytes(leasedKeytabPath));

                String jaas = built.properties().get("sasl.jaas.config");
                assertTrue(jaas.contains("Krb5LoginModule required"));
                assertTrue(jaas.contains("principal=\"flink/worker@BDP.LOCAL\""));
                assertTrue(jaas.contains("serviceName=\"kafka\""));
                assertEquals("kafka", built.properties().get("sasl.kerberos.service.name"));

                // Retire version while Kafka client lease is still active -> file stays intact!
                materializer.retireVersion("kafka-krb-cluster", 3);
                assertTrue(Files.exists(leasedKeytabPath));
            }
            // Closing BuiltKafkaConfig releases the lease -> retired keytab wiped & deleted
            assertFalse(Files.exists(leasedKeytabPath));
        }
    }

    @Test
    void refusesPublicPasswordAndClosesLeasesOnConfigurationFailure(@TempDir Path temp) {
        Map<String, Object> plain = Map.of("securityProtocol", "SASL_SSL", "saslMechanism", "PLAIN",
                "saslUsername", "user", "saslPassword", "public-value");
        assertThrows(IllegalArgumentException.class, () -> KafkaClientPropertiesFactory.buildProperties(plain, Map.of()));
        Map<String, Object> gss = Map.of("securityProtocol", "SASL_SSL", "saslMechanism", "GSSAPI",
                "kerberosPrincipal", "svc@REALM");
        try (KeytabMaterializer materializer = new KeytabMaterializer(temp.resolve("leases"))) {
            assertThrows(IllegalArgumentException.class, () -> KafkaClientPropertiesFactory.buildProperties(
                    gss, Map.of("keytabBase64", "YWJj"), materializer, "lease-test", 7));
            assertFalse(materializer.isVersionTracked("lease-test", 7));
            assertThrows(IllegalArgumentException.class, () -> KafkaClientPropertiesFactory.buildConfig(
                    gss, Map.of("keytabBase64", "YWJj", "truststorePem", "invalid"),
                    materializer, "lease-test", 7));
            assertEquals(0, materializer.activeRefCount("lease-test", 7));
            try (var built = KafkaClientPropertiesFactory.buildConfig(plain, Map.of("password", "protected"),
                    materializer, "plain", 1)) {
                assertFalse(built.toString().contains("protected"));
            }
        }
    }
}
