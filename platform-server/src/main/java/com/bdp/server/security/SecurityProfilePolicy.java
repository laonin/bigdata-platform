package com.bdp.server.security;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
public class SecurityProfilePolicy {
    private static final Set<String> TEST_PROFILES = Set.of("h2", "test", "ai-sandbox");

    // Run before datasource initialization, migrations and security filter creation.
    @Bean
    static BeanFactoryPostProcessor validateAuthenticationPolicy(Environment environment) {
        return factory -> {
            if (environment.getProperty("bdp.security.enabled", Boolean.class, true)) return;
            var active = Arrays.stream(environment.getActiveProfiles())
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
            if (active.isEmpty() || !active.stream().allMatch(TEST_PROFILES::contains)) {
                throw new IllegalStateException(
                        "bdp.security.enabled=false requires non-empty active profiles strictly limited to explicit test profiles "
                                + TEST_PROFILES);
            }
        };
    }
}
