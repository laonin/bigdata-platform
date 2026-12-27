package com.bdp.feature;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Test Spring Boot application for {@code platform-datasource} executing the real V1 + V2 + V3
 * Flyway SQL migrations on H2 ({@code MODE=MySQL;DATABASE_TO_LOWER=TRUE}) with {@code ddl-auto=validate}.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@ComponentScan(
        basePackages = {"com.bdp.cluster", "com.bdp.datasource", "com.bdp.feature"},
        excludeFilters = @ComponentScan.Filter(type = FilterType.ANNOTATION, classes = TestConfiguration.class)
)
@EntityScan(basePackages = {"com.bdp.cluster.entity", "com.bdp.datasource.entity", "com.bdp.feature.entity"})
@EnableJpaRepositories(basePackages = {"com.bdp.cluster.repository", "com.bdp.datasource.repository", "com.bdp.feature.repository"})
public class FeatureTestApplication {

    @Bean
    public DataSource dataSource() {
        String dbName = "bdp_datasource_test_" + UUID.randomUUID().toString().replace("-", "");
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
