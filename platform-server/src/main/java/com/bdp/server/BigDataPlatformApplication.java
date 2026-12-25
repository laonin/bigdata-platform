package com.bdp.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Big Data Platform (BDP) Control Plane Server.
 * Unifies platform-datasource, platform-job-ops, and platform-feature-center under cleanly decoupled routes.
 */
@SpringBootApplication(scanBasePackages = "com.bdp",
        exclude = org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration.class)
@EntityScan(basePackages = "com.bdp")
@EnableJpaRepositories(basePackages = "com.bdp")
public class BigDataPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(BigDataPlatformApplication.class, args);
    }
}
