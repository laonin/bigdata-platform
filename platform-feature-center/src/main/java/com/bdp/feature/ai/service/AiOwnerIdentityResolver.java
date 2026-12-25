package com.bdp.feature.ai.service;

import com.bdp.feature.ai.config.AiProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * Resolves and isolates AI dialogue session ownership on the server side.
 *
 * Security & Trust Boundaries:
 * - Default (no login): uses a server-issued cryptographically random HttpOnly cookie (BDP_AI_OWNER).
 *   Only a SHA-256 hash ("cookie:<32hex>") is persisted in MySQL — raw tokens are never logged or stored.
 * - Optional Tailscale identity: ONLY honored when bdp.ai.owner.trust-tailscale-header=true AND the direct TCP
 *   peer remoteAddr is loopback, reading Tailscale-User-Login. Arbitrary forwarded headers
 *   (X-Forwarded-User, X-User-Id, etc.) are NEVER trusted.
 */
@Component
public class AiOwnerIdentityResolver {

    private static final Pattern VALID_COOKIE_TOKEN = Pattern.compile("^[A-Za-z0-9_-]{24,80}$");
    private static final Pattern VALID_TS_LOGIN = Pattern.compile("^[A-Za-z0-9._@+-]{2,120}$");
    private static boolean loopbackPeer(String address) {
        if (address == null || !address.matches("[0-9A-Fa-f:.]+")) return false;
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (java.net.UnknownHostException ex) {
            return false;
        }
    }

    private final AiProperties properties;
    private final com.bdp.feature.service.FeatureActorContext actor;
    private final SecureRandom secureRandom = new SecureRandom();

    public AiOwnerIdentityResolver(AiProperties properties, com.bdp.feature.service.FeatureActorContext actor) {
        this.actor = actor;
        this.properties = properties;
    }

    public String resolveOrIssueOwner(HttpServletRequest request, HttpServletResponse response) {
        if (actor.currentUserId() != null) return "user:" + actor.currentUserId();
        String tsOwner = resolveTrustedTailscaleOwner(request);
        if (tsOwner != null) {
            return tsOwner;
        }

        String cookieName = properties.getOwner().getCookieName();
        String existingToken = extractCookie(request, cookieName);
        if (existingToken != null && VALID_COOKIE_TOKEN.matcher(existingToken).matches()) {
            return "cookie:" + sha256Prefix(existingToken);
        }

        // Issue a new cryptographically random HttpOnly owner cookie
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        String freshToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        if (response != null) {
            boolean secure = request != null && (request.isSecure()
                    || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto")));
            ResponseCookie cookie = ResponseCookie.from(cookieName, freshToken)
                    .httpOnly(true)
                    .secure(secure)
                    .sameSite("Lax")
                    .path("/")
                    .maxAge(Math.max(86400L, properties.getOwner().getCookieMaxAgeSeconds()))
                    .build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        return "cookie:" + sha256Prefix(freshToken);
    }

    public String resolveExistingOwnerOrNull(HttpServletRequest request) {
        if (actor.currentUserId() != null) return "user:" + actor.currentUserId();
        return resolveLegacyOwner(request);
    }

    public String resolveLegacyOwner(HttpServletRequest request) {
        String tsOwner = resolveTrustedTailscaleOwner(request);
        if (tsOwner != null) {
            return tsOwner;
        }
        String cookieName = properties.getOwner().getCookieName();
        String existingToken = extractCookie(request, cookieName);
        if (existingToken != null && VALID_COOKIE_TOKEN.matcher(existingToken).matches()) {
            return "cookie:" + sha256Prefix(existingToken);
        }
        return null;
    }

    private String resolveTrustedTailscaleOwner(HttpServletRequest request) {
        if (request == null || !properties.getOwner().isTrustTailscaleHeader()) {
            return null;
        }
        String remoteAddr = request.getRemoteAddr();
        if (!loopbackPeer(remoteAddr)) {
            return null;
        }
        String login = request.getHeader("Tailscale-User-Login");
        if (login == null) {
            return null;
        }
        String trimmed = login.trim().toLowerCase(Locale.ROOT);
        if (!VALID_TS_LOGIN.matcher(trimmed).matches()) {
            return null;
        }
        return "ts:" + sha256Prefix(trimmed);
    }

    private String extractCookie(HttpServletRequest request, String name) {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (Cookie c : request.getCookies()) {
            if (name.equals(c.getName()) && c.getValue() != null) {
                return c.getValue().trim();
            }
        }
        return null;
    }

    private String sha256Prefix(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < hash.length; i++) {
                sb.append(String.format("%02x", hash[i]));
            }
            return sb.toString();
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
