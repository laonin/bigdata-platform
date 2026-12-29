package com.bdp.server.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Configures CORS for local UI dev and SPA fallback routing for the bundled platform-ui static frontend.
 */
@Configuration
public class SpaWebConfig implements WebMvcConfigurer {

    private final String[] origins;

    public SpaWebConfig(@org.springframework.beans.factory.annotation.Value("${bdp.web.allowed-origins:}") String allowed) {
        origins = java.util.Arrays.stream(allowed.split(",")).map(String::trim)
                .filter(s -> !s.isEmpty() && !s.contains("*")).toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        if (origins.length == 0) return;
        registry.addMapping("/api/**")
                .allowedOrigins(origins).allowCredentials(true)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS")
                .allowedHeaders("*")
                .exposedHeaders("X-Total-Count");
    }

    @Controller
    public static class SpaForwardController {
        @GetMapping(value = {"/login", "/offline-tasks", "/admin", "/admin/**", "/ops", "/datasources", "/jobs", "/features", "/features/**", "/explorer", "/explorer/**"})
        public String forwardSpa() {
            return "forward:/index.html";
        }
    }
}
