package com.bdp.server.security;

import jakarta.servlet.http.*;
import org.springframework.security.web.csrf.*;
import org.springframework.util.StringUtils;
import java.util.function.Supplier;

final class SpaCsrfTokenRequestHandler extends CsrfTokenRequestAttributeHandler {
    private final XorCsrfTokenRequestAttributeHandler xor = new XorCsrfTokenRequestAttributeHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> deferred) {
        xor.handle(request, response, deferred);
    }

    @Override
    public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken token) {
        String value = StringUtils.hasText(request.getHeader(token.getHeaderName()))
                ? super.resolveCsrfTokenValue(request, token) : xor.resolveCsrfTokenValue(request, token);
        // A stale cookie/header pair from a previous login cannot be replayed in this session.
        var session = request.getSession(false);
        if (session != null && session.getAttribute(CsrfCookieFilter.PIN) instanceof String pin
                && !pin.equals(token.getToken())) return null;
        return value;
    }
}
