package com.bdp.server;

import com.bdp.server.security.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class PlatformSecurityStartupAndConfigurationTest {
    private static final String PASSWORD = "synthetic-admin-password-marker";
    private static final String MASTER_KEY = "synthetic-master-key-marker-12345";

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {BdpUserEntity.class, com.bdp.cluster.entity.BdpEnvironmentEntity.class})
    @EnableJpaRepositories(basePackageClasses = {BdpUserRepository.class, com.bdp.cluster.repository.BdpEnvironmentRepository.class})
    @Import({UserService.class, SecurityProfilePolicy.class, PermissionPolicy.class, SecurityActorContext.class,
            com.bdp.cluster.context.EnvironmentContextResolver.class})
    static class Bootstrap {}

    @Test
    void emptyMigratedDatabaseRejectsMissingInitialPasswordInSecureMode(CapturedOutput output) {
        var failure = assertThrows(IllegalStateException.class, () -> {
            try (var ignored = new SpringApplicationBuilder(Bootstrap.class)
                    .web(WebApplicationType.NONE).profiles("h2").run("--bdp.security.enabled=true",
                            "--bdp.security.dev-mode=false", "--bdp.security.admin.password=",
                            "--bdp.security.master-key=" + MASTER_KEY,
                            "--spring.datasource.url=" + databaseUrl(),
                            "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate")) {
                fail("An empty account table must block secure startup");
            }
        });
        Throwable cause = failure;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().contains("BDP_ADMIN_PASSWORD"), cause::getMessage);
        assertTrue(output.getAll().contains("BDP_ADMIN_PASSWORD"));
        assertSafeLogs(output);
    }

    private static String databaseUrl() {
        return "jdbc:h2:mem:startup_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE";
    }

    private static void assertSafeLogs(CapturedOutput output) {
        assertFalse(output.getAll().contains(PASSWORD));
        assertFalse(output.getAll().contains(MASTER_KEY));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", "default", "dev", "staging", "prod", "prod-ai",
            "default,h2", "h2,default", "h2,dev", "test,staging",
            "prod-ai,h2", "h2,prod", "test,production"
    })
    void rejectsDisabledAuthenticationOutsideTestProfiles(String profiles, CapturedOutput output) {
        var failure = assertThrows(IllegalStateException.class, () -> {
            try (var ignored = new SpringApplicationBuilder(Bootstrap.class).web(WebApplicationType.NONE)
                    .run("--spring.profiles.active=" + profiles, "--bdp.security.enabled=false",
                            "--bdp.security.admin.password=" + PASSWORD, "--bdp.security.master-key=" + MASTER_KEY)) {
                fail("Unsafe authentication policy must block startup");
            }
        });
        assertTrue(failure.getMessage().contains("bdp.security.enabled=false"));
        assertTrue(output.getAll().contains("bdp.security.enabled=false"));
        assertSafeLogs(output);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void h2StartsWithExplicitPolicyAndDoesNotLogCredentials(boolean enabled, CapturedOutput output) {
        try (var context = new SpringApplicationBuilder(Bootstrap.class).web(WebApplicationType.NONE)
                .run("--spring.profiles.active=h2", "--bdp.security.enabled=" + enabled,
                        "--bdp.security.dev-mode=false", "--bdp.security.admin.password=" + PASSWORD,
                        "--bdp.security.master-key=" + MASTER_KEY, "--spring.datasource.url=" + databaseUrl())) {
            assertTrue(context.isActive());
            assertEquals(enabled ? 1L : 0L, context.getBean(BdpUserRepository.class).count());
        }
        assertTrue(output.getAll().contains("Started "));
        assertSafeLogs(output);
    }

    @Test
    void noPersonalEndpointsOrMachinePathsInRuntimeSources() throws IOException {
        var banned = Pattern.compile("(?i)/home/[a-z0-9_-]+/bigdata|[A-Z]:[/\\\\]+service|-wsl-local|127\\.0\\.0\\.1");
        var root = Path.of("").toAbsolutePath();
        if (!Files.exists(root.resolve("platform-server"))) root = root.getParent();
        var files = new ArrayList<Path>();
        try (var modules = Files.list(root)) {
            for (var module : modules.toList()) {
                String name = module.getFileName().toString();
                if (!name.startsWith("platform-") && !name.equals("flink-dynamic-runtime")) continue;
                var sources = module.resolve("src/main/java");
                if (!Files.isDirectory(sources)) continue;
                try (var tree = Files.walk(sources)) {
                    tree.filter(p -> p.toString().endsWith(".java"))
                            .filter(p -> !p.endsWith("AiSandboxFixtureInitializer.java")).forEach(files::add);
                }
            }
        }
        assertTrue(files.stream().anyMatch(p -> p.endsWith("BdpDynamicFeatureJob.java")));
        for (var profile : List.of("application.yml", "application-prod-ai.yml", "application-ai-sandbox.yml"))
            files.add(root.resolve("platform-server/src/main/resources").resolve(profile));
        for (var file : files) assertFalse(banned.matcher(Files.readString(file)).find(), file.toString());
    }
}
