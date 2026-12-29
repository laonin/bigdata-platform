package com.bdp.server;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.context.ContextConfiguration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that db/migration/V1__init_bdp_schema.sql + db/migration/V2__ai_dialogue_and_feature_knowledge.sql
 * (V2 applied twice for re-entrancy) followed by V3 through V6 pass Hibernate 6.5 ddl-auto=validate with ZERO schema
 * mismatches before production MySQL deployment.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:bdp_v2_validate;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "bdp.seed.components.enabled=false",
        "bdp.security.dev-mode=true",
        "bdp.backfill.mode=LOCAL_DEV_SUBPROCESS",
        "bdp.security.secrets-temp-dir=target/test-secrets-${random.uuid}",
        "bdp.knowledge.sync-on-startup=true",
        "bdp.ai.provider=disabled"
})
@ContextConfiguration(initializers = V2SchemaHibernateValidateTest.SchemaInit.class)
class V2SchemaHibernateValidateTest {

    static class SchemaInit implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext ctx) {
            ClassPathResource v1 = new ClassPathResource("db/migration/V1__init_bdp_schema.sql");
            ClassPathResource v2 = new ClassPathResource("db/migration/V2__ai_dialogue_and_feature_knowledge.sql");
            try (Connection conn = DriverManager.getConnection(
                    "jdbc:h2:mem:bdp_v2_validate;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                    "sa", "")) {
                ScriptUtils.executeSqlScript(conn, v1);
                ScriptUtils.executeSqlScript(conn, v2);
                // Execute V2 a second time to verify re-entrancy with existing tables
                ScriptUtils.executeSqlScript(conn, v2);
                ScriptUtils.executeSqlScript(conn, new ClassPathResource(
                        "db/migration/V3__environments_clusters_security_rbac.sql"));
                ScriptUtils.executeSqlScript(conn, new ClassPathResource(
                        "db/migration/V4__ai_turn_provider_attribution.sql"));
                ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/migration/V5__environment_roles.sql"));
                ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/migration/V6__offline_scheduler.sql"));
            } catch (Exception e) {
                throw new RuntimeException("Failed to initialize H2 schema from V1 through V6 SQL", e);
            }
        }
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void hibernateValidatesV3AfterReentrantV2() {
        List<String> tables = jdbcTemplate.queryForList(
                "SELECT LOWER(TABLE_NAME) FROM INFORMATION_SCHEMA.TABLES WHERE LOWER(TABLE_SCHEMA) = 'public'",
                String.class);
        assertTrue(tables.contains("bdp_rbac_meta"));
        assertTrue(tables.contains("bdp_offline_task"));
        assertTrue(tables.contains("bdp_job_submission_attempt"));
        assertTrue(tables.contains("bdp_feature_ai_session"), "Missing bdp_feature_ai_session");
        assertTrue(tables.contains("bdp_feature_ai_turn"), "Missing bdp_feature_ai_turn");
        assertTrue(tables.contains("bdp_feature_draft"), "Missing bdp_feature_draft");
        assertTrue(tables.contains("bdp_feature_knowledge"), "Missing bdp_feature_knowledge");
    }
}
