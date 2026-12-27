package com.bdp.cluster;

import com.bdp.common.api.ApiResponse;
import com.bdp.common.exception.BdpException;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.Enumeration;
import java.util.UUID;

/**
 * Shared test Spring Boot application & H2 (MODE=MySQL;DATABASE_TO_LOWER=TRUE) initializer
 * executing the real V1 + V2 + V3 Flyway SQL scripts prior to Hibernate {@code ddl-auto=validate}.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@ComponentScan(
        basePackages = "com.bdp.cluster",
        excludeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = TestConfiguration.class)
)
@EntityScan(basePackages = "com.bdp.cluster.entity")
@EnableJpaRepositories(basePackages = "com.bdp.cluster.repository")
public class ClusterTestApplication {

    /**
     * Self-signed RSA-2048 PKCS12 fixture (password: changeit) used to extract a real X.509 PEM certificate.
     */
    private static final String TEST_PKCS12_BASE64 =
            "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";

    @Bean
    public DataSource dataSource() {
        String dbName = "bdp_cluster_test_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:" + dbName + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE");
        ds.setUsername("sa");
        ds.setPassword("");

        Path migrationDir = resolveMigrationDir();
        ResourceDatabasePopulator populator = new ResourceDatabasePopulator();
        populator.setSqlScriptEncoding("UTF-8");
        populator.addScript(new FileSystemResource(migrationDir.resolve("V1__init_bdp_schema.sql")));
        populator.addScript(new FileSystemResource(migrationDir.resolve("V2__ai_dialogue_and_feature_knowledge.sql")));
        populator.addScript(new FileSystemResource(migrationDir.resolve("V3__environments_clusters_security_rbac.sql")));
        populator.addScript(new FileSystemResource(migrationDir.resolve("V4__ai_turn_provider_attribution.sql")));
        populator.execute(ds);
        return ds;
    }

    public static Path resolveMigrationDir() {
        Path fromModuleDir = Path.of("..", "platform-server", "src", "main", "resources", "db", "migration");
        if (Files.isDirectory(fromModuleDir)) {
            return fromModuleDir.toAbsolutePath().normalize();
        }
        Path fromRootDir = Path.of("platform-server", "src", "main", "resources", "db", "migration");
        if (Files.isDirectory(fromRootDir)) {
            return fromRootDir.toAbsolutePath().normalize();
        }
        throw new IllegalStateException("Could not locate platform-server/src/main/resources/db/migration");
    }

    public static String sampleCertificatePem() {
        try {
            byte[] p12 = Base64.getDecoder().decode(TEST_PKCS12_BASE64);
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(new ByteArrayInputStream(p12), "changeit".toCharArray());
            Enumeration<String> aliases = ks.aliases();
            while (aliases.hasMoreElements()) {
                Certificate cert = ks.getCertificate(aliases.nextElement());
                if (cert != null) {
                    String b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                            .encodeToString(cert.getEncoded());
                    return "-----BEGIN CERTIFICATE-----\n" + b64 + "\n-----END CERTIFICATE-----";
                }
            }
            throw new IllegalStateException("No certificate found in TEST_PKCS12_BASE64");
        } catch (Exception ex) {
            throw new IllegalStateException("Failed extracting sample PEM certificate", ex);
        }
    }

    @RestControllerAdvice
    public static class TestExceptionHandler {
        @ExceptionHandler(BdpException.class)
        public ResponseEntity<ApiResponse<Object>> handleBdpException(BdpException ex) {
            HttpStatus status = HttpStatus.resolve(ex.getHttpStatus());
            if (status == null) {
                status = HttpStatus.BAD_REQUEST;
            }
            return ResponseEntity.status(status)
                    .body(ApiResponse.fail(ex.getErrorCode(), ex.getMessage(), ex.getDetails()));
        }
    }
}
