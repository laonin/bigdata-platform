package com.bdp.server.security;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.web.csrf.*;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;

final class CsrfCookieFilter extends OncePerRequestFilter {
    static final String PIN = CsrfCookieFilter.class.getName();
    private final CookieCsrfTokenRepository tokens;

    CsrfCookieFilter(CookieCsrfTokenRepository tokens) { this.tokens = tokens; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        var csrfToken = (CsrfToken) req.getAttribute(CsrfToken.class.getName());
        if (csrfToken != null) csrfToken.getToken();
        var session = req.getSession(false);
        if (session != null && session.getAttribute(PIN) instanceof String pin) {
            var cookie = tokens.loadToken(req);
            if (cookie == null || !pin.equals(cookie.getToken()))
                tokens.saveToken(new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", pin), req, res);
        }
        chain.doFilter(req, res);
    }
}
