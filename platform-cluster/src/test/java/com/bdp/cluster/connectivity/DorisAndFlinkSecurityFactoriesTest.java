package com.bdp.cluster.connectivity;

import com.bdp.cluster.ClusterTestApplication;
import com.bdp.cluster.config.ClusterModuleConfig;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.DorisRedirectValidator;
import com.bdp.common.security.KeytabMaterializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DorisAndFlinkSecurityFactoriesTest {

    @Test
    void secretCipherBeanFailsFastWhenDevModeFalseAndMasterKeyMissing() {
        ClusterModuleConfig cfg = new ClusterModuleConfig();
        IllegalStateException ex = assertThrows(IllegalStateException.class, () ->
                cfg.secretCipher("", "", false));
        assertTrue(ex.getMessage().contains("BDP_MASTER_KEY"));
    }

    @Test
    void dorisJdbcFactoryMaterializesCustomPemTruststoreScrubsPasswordsAndValidatesRedirects(@TempDir Path tempDir) throws Exception {
        String caPem = ClusterTestApplication.sampleCertificatePem();
        AtomicReference<Path> capturedP12Path = new AtomicReference<>();
        AtomicBoolean underlyingJdbcClosed = new AtomicBoolean(false);

        try (KeytabMaterializer materializer = new KeytabMaterializer(tempDir.resolve("doris-secrets"))) {
            DorisJdbcFactory factory = new DorisJdbcFactory(materializer, (url, props) -> {
                assertTrue(url.startsWith("jdbc:mysql://doris-fe.bdp.local:9030/bdp_prod?"));
                assertTrue(url.contains("allowLoadLocalInfile=false"));
                assertTrue(url.contains("autoDeserialize=false"));
                assertEquals("VERIFY_CA", props.getProperty("sslMode"));
                assertEquals("PKCS12", props.getProperty("trustCertificateKeyStoreType"));
                Path p12 = Path.of(URI.create(props.getProperty("trustCertificateKeyStoreUrl")));
                assertTrue(Files.isRegularFile(p12), "Temporary PKCS12 truststore must exist when JDBC connects");
                capturedP12Path.set(p12);
                return (Connection) Proxy.newProxyInstance(
                        Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class},
                        (p, m, a) -> {
                            if ("close".equals(m.getName())) {
                                underlyingJdbcClosed.set(true);
                                return null;
                            }
                            if ("isClosed".equals(m.getName())) {
                                return underlyingJdbcClosed.get();
                            }
                            return null;
                        }
                );
            });

            try (Connection conn = factory.openConnection(
                    "doris-prod",
                    1,
                    Map.of("feHost", "doris-fe.bdp.local", "queryPort", 9030, "database", "bdp_prod", "username", "bdp_svc", "tlsEnabled", true),
                    Map.of("password", "TopSecretDorisPw!99", "truststorePem", caPem))) {
                assertNotNull(conn);
                assertEquals(1, materializer.activeRefCount("doris-truststore-doris-prod", 1));
            }
            assertTrue(underlyingJdbcClosed.get());
            assertEquals(0, materializer.activeRefCount("doris-truststore-doris-prod", 1));
            materializer.retireVersion("doris-truststore-doris-prod", 1);
            assertFalse(Files.exists(capturedP12Path.get()), "Retired Doris PKCS12 truststore must be wiped & deleted");

            // Verify password scrubbing when JDBC driver throws an exception containing credentials
            DorisJdbcFactory failingFactory = new DorisJdbcFactory(materializer, (url, props) -> {
                throw new SQLException("Access denied using password=" + props.getProperty("password"));
            });
            BdpException connectErr = assertThrows(BdpException.class, () ->
                    failingFactory.openConnection(
                            "doris-fail",
                            1,
                            Map.of("feHost", "127.0.0.1", "username", "root"),
                            Map.of("password", "UltraSecretPassword#2026")));
            assertEquals("DORIS_JDBC_CONNECT_FAILED", connectErr.getErrorCode());
            assertFalse(connectErr.getMessage().contains("UltraSecretPassword#2026"),
                    "Doris JDBC failure message must never leak plaintext password");
            assertTrue(connectErr.getMessage().contains("******"));
        }

        // Verify allowed redirect endpoints helper + DorisRedirectValidator
        Set<String> allowed = DorisJdbcFactory.buildAllowedRedirectEndpoints(Map.of(
                "feHost", "fe1.bdp.local",
                "feHttpPort", 8030,
                "beHttpPort", 8040,
                "allowedRedirectEndpoints", List.of("be1.bdp.local:8040", "be2.bdp.local:8040")
        ));
        URI trustedTarget = DorisRedirectValidator.validateRedirectTarget(
                URI.create("https://fe1.bdp.local:8030/api/db/tbl/_stream_load"),
                "https://be2.bdp.local:8040/api/db/tbl/_stream_load",
                allowed
        );
        assertEquals("be2.bdp.local", trustedTarget.getHost());

        BdpException downgrade = assertThrows(BdpException.class, () ->
                DorisRedirectValidator.validateRedirectTarget(
                        URI.create("https://fe1.bdp.local:8030/api/db/tbl/_stream_load"),
                        "http://be2.bdp.local:8040/api/db/tbl/_stream_load",
                        allowed
                ));
        assertEquals(DorisRedirectValidator.ERR_SCHEME_DOWNGRADE, downgrade.getErrorCode());
    }

    @Test
    void flinkEndpointResolverEnforcesHttpsWhenTlsRequiredAndAttachesBasicAuth() {
        String caPem = ClusterTestApplication.sampleCertificatePem();
        FlinkEndpointResolver prodResolver = new FlinkEndpointResolver(false);

        // Plaintext HTTP rejected when tlsEnabled=true (or custom truststorePem in non-dev mode)
        BdpException tlsErr = assertThrows(BdpException.class, () ->
                prodResolver.resolve(
                        "flink-prod",
                        1,
                        Map.of("deploymentMode", "SESSION_REST", "restUrl", "http://flink.bdp.local:8081", "tlsEnabled", true),
                        Map.of()
                ));
        assertEquals("FLINK_TLS_HTTPS_REQUIRED", tlsErr.getErrorCode());
        assertEquals(400, tlsErr.getHttpStatus());

        // HTTPS + Basic Auth + custom PEM truststore succeeds
        FlinkEndpointResolver.ResolvedFlinkEndpoint resolved = prodResolver.resolve(
                "flink-prod",
                2,
                Map.of("deploymentMode", "SESSION_REST", "restUrl", "https://flink.bdp.local:8081/", "tlsEnabled", true),
                Map.of("basicAuthUsername", "flink_admin", "basicAuthPassword", "s3cr3t", "truststorePem", caPem)
        );
        assertEquals("https://flink.bdp.local:8081", resolved.restUrl());
        assertFalse(resolved.experimental());
        assertTrue(resolved.tlsEnabled());
        assertTrue(resolved.basicAuthConfigured());

        HttpClient client = prodResolver.buildHttpClient(
                Map.of("tlsEnabled", true),
                Map.of("truststorePem", caPem)
        );
        assertNotNull(client.sslContext());

        HttpRequest req = prodResolver.newRequestBuilder(
                resolved,
                Map.of("basicAuthUsername", "flink_admin", "basicAuthPassword", "s3cr3t"),
                "/overview"
        ).GET().build();
        assertEquals(URI.create("https://flink.bdp.local:8081/overview"), req.uri());
        assertTrue(req.headers().firstValue("Authorization").orElse("").startsWith("Basic "));

        // YARN & Kubernetes modes marked experimental
        FlinkEndpointResolver.ResolvedFlinkEndpoint k8s = prodResolver.resolve(
                "flink-k8s",
                1,
                Map.of("deploymentMode", "KUBERNETES_APPLICATION", "k8sNamespace", "bdp-rt", "k8sClusterId", "rt-job-1"),
                Map.of()
        );
        assertTrue(k8s.experimental());
        assertEquals("KUBERNETES_APPLICATION", k8s.deploymentMode());
    }
}
