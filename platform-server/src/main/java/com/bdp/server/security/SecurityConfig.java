package com.bdp.server.security;

import com.bdp.jobops.service.ServiceIdentityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.server.ConfigurableServletWebServerFactory;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.*;

import static org.springframework.http.HttpMethod.*;
import static com.bdp.server.security.SessionEpochValidationFilter.error;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    @Value("${bdp.security.enabled:true}") private boolean enabled;
    @Value("${bdp.security.dev-mode:false}") private boolean dev;
    @Value("${server.servlet.session.cookie.secure:false}") private boolean secure;

    @Bean
    WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> cookiePolicy() {
        return factory -> factory.addInitializers(context -> {
            var cookie = context.getSessionCookieConfig();
            cookie.setHttpOnly(true);
            if (!dev || secure) cookie.setSecure(true);
        });
    }

    @Bean
    CookieCsrfTokenRepository tokens() {
        var repo = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repo.setCookieCustomizer(cookie -> {
            cookie.sameSite("Lax");
            if (!dev || secure) cookie.secure(true);
        });
        return repo;
    }

    @Bean
    HttpSessionSecurityContextRepository contexts() { return new HttpSessionSecurityContextRepository(); }

    @Bean @Order(1)
    SecurityFilterChain workload(HttpSecurity http, ServiceIdentityService identities, ObjectMapper mapper,
                                 com.bdp.cluster.context.EnvironmentContextResolver environments) throws Exception {
        return http.securityMatcher("/api/v1/internal/flink/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .csrf(AbstractHttpConfigurer::disable)
                .addFilterBefore(new WorkloadAuthenticationFilter(identities, environments, mapper, dev), BasicAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a.anyRequest().hasAuthority("FLINK_ATTEMPT")).build();
    }

    @Bean
    SecurityFilterChain browser(HttpSecurity http, UserService users, ObjectMapper mapper,
                                CookieCsrfTokenRepository tokens, HttpSessionSecurityContextRepository contexts)
            throws Exception {
        http.cors(Customizer.withDefaults()).requestCache(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable).httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable);
        if (!enabled) return http.csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.anyRequest().permitAll()).build();

        http.securityContext(c -> c.securityContextRepository(contexts))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> error(mapper, res, 401, "UNAUTHORIZED"))
                        .accessDeniedHandler((req, res, ex) -> {
                            if (req.getAttribute(SessionEpochValidationFilter.ACTOR) == null
                                    && !req.getRequestURI().equals(req.getContextPath() + "/api/v1/auth/login"))
                                error(mapper, res, 401, "UNAUTHORIZED");
                            else error(mapper, res, 403, "FORBIDDEN");
                        }))
                .csrf(c -> c.csrfTokenRepository(tokens).csrfTokenRequestHandler(new SpaCsrfTokenRequestHandler()))
                .addFilterBefore(new SessionEpochValidationFilter(users, mapper), CsrfFilter.class)
                .addFilterAfter(new CsrfCookieFilter(tokens), BasicAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a
                        .requestMatchers(GET, "/", "/index.html", "/assets/**", "/favicon.ico", "/login", "/admin/**",
                                "/ops", "/datasources", "/jobs", "/features/**", "/explorer/**",
                                "/actuator/health", "/api/v1/auth/csrf").permitAll()
                        .requestMatchers(POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(GET, "/api/v1/auth/me", "/api/v1/environments/**", "/api/v1/cluster-plugins/**",
                                "/api/v1/clusters/**", "/api/v1/ops/components", "/api/v1/ops/components/*/health",
                                "/api/v1/ops/providers", "/api/v1/datasources/**", "/api/v1/jobs/**",
                                "/api/v1/features/**", "/api/v1/knowledge/**", "/api/v1/ai/status",
                                "/api/v1/ai/models", "/api/v1/ai/sessions/**", "/api/v1/explorer/**").authenticated()
                        .requestMatchers(POST, "/api/v1/auth/logout", "/api/v1/explorer/hbase/*/sql",
                                "/api/v1/explorer/doris/*/sql", "/api/v1/features/*/query-value").authenticated()
                        .requestMatchers(POST, "/api/v1/ops/components/probe", "/api/v1/ops/components/*/probe",
                                "/api/v1/datasources", "/api/v1/datasources/test-connection", "/api/v1/jobs",
                                "/api/v1/jobs/*/sync", "/api/v1/jobs/*/cancel", "/api/v1/jobs/*/reconcile",
                                "/api/v1/features/draft", "/api/v1/features/draft/*/confirm", "/api/v1/features/validate",
                                "/api/v1/features/*/verify", "/api/v1/features/*/rebackfill",
                                "/api/v1/ai/sessions", "/api/v1/ai/sessions/*/turns", "/api/v1/ai/sessions/*/reset",
                                "/api/v1/ai/sessions/*/claim", "/api/v1/knowledge/features/rebuild",
                                "/api/v1/explorer/kafka/*/topics", "/api/v1/explorer/kafka/*/messages",
                                "/api/v1/explorer/kafka/*/topics/*/messages").hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers(PUT, "/api/v1/datasources/*", "/api/v1/features/draft/*").hasAnyRole("OPERATOR", "ADMIN")
                        .requestMatchers(DELETE, "/api/v1/datasources/*").hasAnyRole("OPERATOR", "ADMIN")
                        .anyRequest().hasRole("ADMIN"));
        return http.build();
    }
}
