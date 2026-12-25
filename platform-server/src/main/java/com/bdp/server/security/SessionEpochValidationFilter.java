package com.bdp.server.security;

import com.bdp.common.api.ApiResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

final class SessionEpochValidationFilter extends OncePerRequestFilter {
    static final String USER_ID = "bdp.userId";
    static final String EPOCH = "bdp.sessionEpoch";
    static final String ACTOR = "bdp.audit.actor";
    private final UserService users;
    private final ObjectMapper mapper;

    SessionEpochValidationFilter(UserService users, ObjectMapper mapper) {
        this.users = users;
        this.mapper = mapper;
    }

    static void bind(UserService.AuthUser user, HttpServletRequest request) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.role()))));
        SecurityContextHolder.setContext(context);
        request.setAttribute(ACTOR, user);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        var session = req.getSession(false);
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null || (session != null && session.getAttribute(USER_ID) != null)) {
            var user = session != null && auth != null && auth.getPrincipal() instanceof UserService.AuthUser principal
                    && principal.id().equals(session.getAttribute(USER_ID))
                    && session.getAttribute(EPOCH) instanceof Long epoch
                    ? users.validate(principal.id(), epoch, principal.role()) : null;
            if (user == null) {
                SecurityContextHolder.clearContext();
                if (session != null) session.invalidate();
                error(mapper, res, 401, "UNAUTHORIZED");
                return;
            }
            bind(user, req);
        }
        chain.doFilter(req, res);
    }

    static void error(ObjectMapper mapper, HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), ApiResponse.fail(code, code));
    }
}
