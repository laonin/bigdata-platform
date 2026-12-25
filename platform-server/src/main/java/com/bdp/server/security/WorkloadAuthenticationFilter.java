package com.bdp.server.security;

import com.bdp.cluster.context.*;
import com.bdp.common.exception.BdpException;
import com.bdp.jobops.service.ServiceIdentityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.util.List;

final class WorkloadAuthenticationFilter extends OncePerRequestFilter {
    private final ServiceIdentityService identities;
    private final EnvironmentContextResolver environments;
    private final ObjectMapper mapper;
    private final boolean dev;

    WorkloadAuthenticationFilter(ServiceIdentityService identities, EnvironmentContextResolver environments,
                                 ObjectMapper mapper, boolean dev) {
        this.identities = identities;
        this.environments = environments;
        this.mapper = mapper;
        this.dev = dev;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        if (!dev && !req.isSecure()) {
            SessionEpochValidationFilter.error(mapper, res, 403, "HTTPS_REQUIRED_FOR_WORKLOAD_API");
            return;
        }
        var previous = EnvironmentContextHolder.get();
        try {
            var headers = req.getHeaders("Authorization");
            String header = headers.hasMoreElements() ? headers.nextElement() : "";
            if (!header.startsWith("Bearer ") || headers.hasMoreElements()) {
                SessionEpochValidationFilter.error(mapper, res, 401, "ATTEMPT_TOKEN_UNAUTHORIZED");
                return;
            }
            var identity = identities.authenticateAttemptToken(header);
            var env = environments.resolveActiveById(identity.environmentId());
            EnvironmentContextHolder.set(env);
            req.setAttribute("bdp.audit.environment", env.envCode());
            req.setAttribute("bdp.attempt", identity);
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(identity, null,
                            List.of(new SimpleGrantedAuthority("FLINK_ATTEMPT"))));
            chain.doFilter(req, res);
        } catch (BdpException ex) {
            SessionEpochValidationFilter.error(mapper, res, ex.getHttpStatus(), ex.getErrorCode());
        } finally {
            EnvironmentContextHolder.set(previous);
        }
    }
}
