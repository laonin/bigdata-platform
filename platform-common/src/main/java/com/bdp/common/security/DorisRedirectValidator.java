package com.bdp.common.security;

import com.bdp.common.exception.BdpException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Security validator for Doris Stream Load {@code 307}/{@code 308} FE-to-BE redirects.
 * <p>
 * Prevents {@code Authorization} header exfiltration by enforcing:
 * <ol>
 *   <li>No HTTPS-to-HTTP scheme downgrade ({@code DORIS_REDIRECT_SCHEME_DOWNGRADE}).</li>
 *   <li>Target {@code host:port} membership in the cluster's trusted FE/BE endpoint allowlist
 *       ({@code DORIS_REDIRECT_UNTRUSTED_TARGET}).</li>
 * </ol>
 */
public class DorisRedirectValidator {

    public static final String ERR_SCHEME_DOWNGRADE = "DORIS_REDIRECT_SCHEME_DOWNGRADE";
    public static final String ERR_UNTRUSTED_TARGET = "DORIS_REDIRECT_UNTRUSTED_TARGET";
    public static final String ERR_INVALID_LOCATION = "DORIS_REDIRECT_INVALID_LOCATION";

    public static URI validateRedirectTarget(URI originalUri,
                                             String locationHeader,
                                             Collection<String> allowedEndpoints) {
        if (originalUri == null || originalUri.getScheme() == null || originalUri.getHost() == null) {
            throw new IllegalArgumentException("originalUri must be an absolute HTTP/HTTPS URI with a host");
        }
        String origScheme = originalUri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(origScheme) && !"https".equals(origScheme)) {
            throw new IllegalArgumentException("originalUri scheme must be http or https, got: " + origScheme);
        }
        if (locationHeader == null || locationHeader.isBlank()) {
            throw new BdpException(
                    ERR_INVALID_LOCATION,
                    "Doris Stream Load redirect response is missing Location header",
                    502
            );
        }

        final URI targetUri;
        try {
            URI parsedLocation = new URI(locationHeader.trim());
            targetUri = originalUri.resolve(parsedLocation);
        } catch (URISyntaxException | IllegalArgumentException ex) {
            throw new BdpException(
                    ERR_INVALID_LOCATION,
                    "Doris Stream Load redirect returned malformed Location URI",
                    502
            );
        }

        String targetScheme = targetUri.getScheme() == null ? "" : targetUri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(origScheme) && "http".equals(targetScheme)) {
            throw new BdpException(
                    ERR_SCHEME_DOWNGRADE,
                    "Blocked Doris Stream Load redirect downgrade from HTTPS to HTTP",
                    502
            );
        }
        if (!"http".equals(targetScheme) && !"https".equals(targetScheme)) {
            throw new BdpException(
                    ERR_UNTRUSTED_TARGET,
                    "Blocked Doris Stream Load redirect to unsupported URI scheme: " + targetScheme,
                    502
            );
        }
        if (targetUri.getHost() == null || targetUri.getHost().isBlank() || targetUri.getUserInfo() != null) {
            throw new BdpException(
                    ERR_UNTRUSTED_TARGET,
                    "Blocked Doris Stream Load redirect with missing host or embedded userinfo",
                    502
            );
        }

        Set<String> trustedHostPorts = new LinkedHashSet<>();
        trustedHostPorts.add(normalizeHostPort(origScheme, originalUri.getHost(), originalUri.getPort()));
        if (allowedEndpoints != null) {
            for (String rawAllowed : allowedEndpoints) {
                if (rawAllowed == null || rawAllowed.isBlank()) {
                    continue;
                }
                for (String token : rawAllowed.split(",")) {
                    String trimmed = token.trim();
                    if (!trimmed.isEmpty()) {
                        String normalized = parseEndpointHostPort(trimmed, targetScheme);
                        if (normalized != null) {
                            trustedHostPorts.add(normalized);
                        }
                    }
                }
            }
        }

        String targetHostPort = normalizeHostPort(targetScheme, targetUri.getHost(), targetUri.getPort());
        if (!trustedHostPorts.contains(targetHostPort)) {
            throw new BdpException(
                    ERR_UNTRUSTED_TARGET,
                    "Blocked Doris Stream Load redirect to untrusted target endpoint: " + targetHostPort,
                    502
            );
        }

        return targetUri;
    }

    public static String normalizeHostPort(String scheme, String host, int port) {
        String normalizedHost = host.trim().toLowerCase(Locale.ROOT);
        int effectivePort = port > 0 ? port : defaultPortForScheme(scheme);
        return normalizedHost + ":" + effectivePort;
    }

    private static String parseEndpointHostPort(String endpoint, String fallbackScheme) {
        try {
            if (endpoint.contains("://")) {
                URI uri = new URI(endpoint);
                if (uri.getHost() == null || uri.getHost().isBlank()) {
                    return null;
                }
                return normalizeHostPort(uri.getScheme(), uri.getHost(), uri.getPort());
            }
            URI synthetic = new URI(fallbackScheme + "://" + endpoint);
            if (synthetic.getHost() == null || synthetic.getHost().isBlank()) {
                return null;
            }
            return normalizeHostPort(fallbackScheme, synthetic.getHost(), synthetic.getPort());
        } catch (URISyntaxException ignored) {
            return null;
        }
    }

    private static int defaultPortForScheme(String scheme) {
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        return 80;
    }
}
