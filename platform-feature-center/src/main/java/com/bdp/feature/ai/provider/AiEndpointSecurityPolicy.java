package com.bdp.feature.ai.provider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared outbound LLM endpoint security & end-to-end deadline guard enforcing:
 * - Strict http/https scheme without userInfo, query, or fragment.
 * - Server-configured host allowlist (never editable via REST API).
 * - Link-local / cloud metadata (169.254.0.0/16, fe80::/10) and wildcard (0.0.0.0, ::) denial.
 * - Non-loopback cleartext HTTP denial when requireHttpsForRemote is true (protects Bearer API keys).
 * - Redirects disabled on HttpClient (HttpClient.Redirect.NEVER).
 * - True end-to-end wall-clock deadline covering both response headers AND full response body streaming
 *   on OpenJDK 17 (where HttpRequest.timeout only bounds header arrival).
 */
public final class AiEndpointSecurityPolicy {

    private static final int MAX_RESPONSE_BODY_BYTES = 4 * 1024 * 1024; // 4 MiB safety cap

    private static final ScheduledExecutorService DEADLINE_WATCHDOG =
            Executors.newScheduledThreadPool(2, runnable -> {
                Thread t = new Thread(runnable, "bdp-ai-http-deadline-watchdog");
                t.setDaemon(true);
                return t;
            });

    private AiEndpointSecurityPolicy() {
    }

    public record EndpointValidation(boolean allowed, boolean loopback, URI normalizedUri, String reason) {
    }

    public record BoundedHttpResponse(int statusCode, String body) {
    }

    public static HttpClient buildNoRedirectClient(int connectTimeoutSeconds) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(2, connectTimeoutSeconds)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public static long computeDeadlineNanos(int timeoutSeconds) {
        long clampedSeconds = Math.max(1L, timeoutSeconds);
        return System.nanoTime() + TimeUnit.SECONDS.toNanos(clampedSeconds);
    }

    /**
     * Executes {@code requestBuilder} with a hard wall-clock {@code deadlineNanoTime} covering both
     * response header arrival and complete body streaming, actively closing the response InputStream
     * and cancelling the exchange if the body stalls after headers arrive.
     */
    public static BoundedHttpResponse sendBoundedString(HttpClient client,
                                                        HttpRequest.Builder requestBuilder,
                                                        long deadlineNanoTime)
            throws IOException, InterruptedException {
        long remainingBeforeDispatch = deadlineNanoTime - System.nanoTime();
        if (remainingBeforeDispatch <= 0L) {
            throw new HttpTimeoutException("HTTP request deadline expired before dispatch");
        }

        HttpRequest request = requestBuilder
                .timeout(Duration.ofNanos(Math.max(1_000_000L, remainingBeforeDispatch)))
                .build();

        AtomicBoolean headerWaitAborted = new AtomicBoolean(false);
        CompletableFuture<HttpResponse<InputStream>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
        future.whenComplete((resp, err) -> {
            if (headerWaitAborted.get() && resp != null && resp.body() != null) {
                try {
                    resp.body().close();
                } catch (IOException ignored) {
                }
            }
        });

        long remainingForHeaders = deadlineNanoTime - System.nanoTime();
        if (remainingForHeaders <= 0L) {
            headerWaitAborted.set(true);
            future.cancel(true);
            closeCompletedResponseStreamQuietly(future);
            throw new HttpTimeoutException("HTTP response headers deadline expired");
        }

        final HttpResponse<InputStream> response;
        try {
            response = future.get(remainingForHeaders, TimeUnit.NANOSECONDS);
        } catch (InterruptedException ie) {
            headerWaitAborted.set(true);
            future.cancel(true);
            closeCompletedResponseStreamQuietly(future);
            Thread.currentThread().interrupt();
            throw ie;
        } catch (TimeoutException te) {
            headerWaitAborted.set(true);
            future.cancel(true);
            closeCompletedResponseStreamQuietly(future);
            throw new HttpTimeoutException("HTTP response headers timed out");
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            if (cause instanceof HttpTimeoutException hte) {
                throw hte;
            }
            if (cause instanceof IOException ioe) {
                throw ioe;
            }
            if (cause instanceof InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw ie;
            }
            throw new IOException("HTTP request failed", cause);
        }

        InputStream bodyStream = response.body();
        if (bodyStream == null) {
            return new BoundedHttpResponse(response.statusCode(), "");
        }

        long remainingForBody = deadlineNanoTime - System.nanoTime();
        if (remainingForBody <= 0L) {
            try { bodyStream.close(); } catch (IOException ignored) {}
            future.cancel(true);
            throw new HttpTimeoutException("HTTP response body deadline expired");
        }

        AtomicBoolean timedOut = new AtomicBoolean(false);
        ScheduledFuture<?> killer = DEADLINE_WATCHDOG.schedule(() -> {
            timedOut.set(true);
            try {
                bodyStream.close();
            } catch (IOException ignored) {
            }
            future.cancel(true);
        }, remainingForBody, TimeUnit.NANOSECONDS);

        try (InputStream in = bodyStream) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1024);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (timedOut.get() || System.nanoTime() >= deadlineNanoTime) {
                    throw new HttpTimeoutException("HTTP response body read timed out");
                }
                if (out.size() + n > MAX_RESPONSE_BODY_BYTES) {
                    throw new IOException("HTTP response body exceeded maximum size of " + MAX_RESPONSE_BODY_BYTES + " bytes");
                }
                out.write(buf, 0, n);
            }
            if (timedOut.get() || System.nanoTime() > deadlineNanoTime) {
                throw new HttpTimeoutException("HTTP response body read timed out");
            }
            return new BoundedHttpResponse(response.statusCode(), out.toString(StandardCharsets.UTF_8));
        } catch (HttpTimeoutException hte) {
            throw hte;
        } catch (IOException ioe) {
            if (timedOut.get() || System.nanoTime() >= deadlineNanoTime) {
                throw new HttpTimeoutException("HTTP response body read timed out");
            }
            throw ioe;
        } finally {
            killer.cancel(false);
        }
    }

    private static void closeCompletedResponseStreamQuietly(CompletableFuture<HttpResponse<InputStream>> future) {
        if (future.isDone() && !future.isCompletedExceptionally() && !future.isCancelled()) {
            try {
                HttpResponse<InputStream> completed = future.getNow(null);
                if (completed != null && completed.body() != null) {
                    completed.body().close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    public static EndpointValidation validate(String rawUrl,
                                              List<String> allowedHosts,
                                              boolean requireHttpsForRemote,
                                              String allowlistPropertyLabel) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return new EndpointValidation(false, false, null, "Endpoint baseUrl is not configured.");
        }
        final URI uri;
        try {
            uri = URI.create(rawUrl.trim());
        } catch (Exception ex) {
            return new EndpointValidation(false, false, null, "Endpoint baseUrl is not a valid URI.");
        }

        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!Set.of("http", "https").contains(scheme)) {
            return new EndpointValidation(false, false, null, "Endpoint baseUrl must use http or https.");
        }
        if (uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            return new EndpointValidation(false, false, null,
                    "Endpoint baseUrl must not contain credentials, query parameters, or fragments.");
        }
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            return new EndpointValidation(false, false, null, "Endpoint baseUrl is missing a valid host.");
        }
        String normalizedHost = stripIpv6Brackets(rawHost).toLowerCase(Locale.ROOT);

        if (isForbiddenSpecialLiteral(normalizedHost)) {
            return new EndpointValidation(false, false, null,
                    "Endpoint host resolves to a forbidden link-local or wildcard address.");
        }

        boolean hostAllowed = allowedHosts != null && allowedHosts.stream()
                .filter(h -> h != null && !h.isBlank())
                .map(h -> stripIpv6Brackets(h.trim()).toLowerCase(Locale.ROOT))
                .anyMatch(h -> h.equals(normalizedHost));
        if (!hostAllowed) {
            return new EndpointValidation(false, false, null,
                    "Endpoint host '" + normalizedHost + "' is not in " + allowlistPropertyLabel + ".");
        }

        boolean loopback = isLoopbackHost(rawHost);
        if (isLinkLocalOrAnyLocalResolved(rawHost)) {
            return new EndpointValidation(false, loopback, null,
                    "Endpoint host resolves to a forbidden link-local or unspecified address.");
        }

        if (!loopback && requireHttpsForRemote && !"https".equals(scheme)) {
            return new EndpointValidation(false, false, null,
                    "Non-loopback endpoint '" + normalizedHost + "' requires https:// to protect credentials.");
        }

        return new EndpointValidation(true, loopback, uri, "OK");
    }

    public static boolean isLoopbackUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                return false;
            }
            return isLoopbackHost(uri.getHost());
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean isLoopbackHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            return false;
        }
        String h = stripIpv6Brackets(rawHost.trim());
        if ("localhost".equalsIgnoreCase(h)) {
            return true;
        }
        if (isIpLiteral(h)) {
            try {
                return InetAddress.getByName(rawHost.trim()).isLoopbackAddress();
            } catch (Exception ex) {
                return false;
            }
        }
        return false;
    }

    public static String originKey(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? "" : stripIpv6Brackets(uri.getHost()).toLowerCase(Locale.ROOT);
            if (scheme.isEmpty() || host.isEmpty()) {
                return "";
            }
            int port = uri.getPort();
            if (port <= 0) {
                port = "https".equals(scheme) ? 443 : 80;
            }
            return scheme + "://" + host + ":" + port;
        } catch (Exception ex) {
            return "";
        }
    }

    public static String sanitizeEndpoint(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "unconfigured";
        }
        try {
            URI uri = URI.create(rawUrl.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return "invalid-url";
            }
            int port = uri.getPort();
            String path = uri.getRawPath() == null ? "" : stripTrailingSlash(uri.getRawPath());
            return uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getHost().toLowerCase(Locale.ROOT)
                    + (port > 0 ? ":" + port : "") + path;
        } catch (Exception ex) {
            return "invalid-url";
        }
    }

    public static String stripTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String stripIpv6Brackets(String host) {
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean isIpLiteral(String unbracketedHost) {
        return unbracketedHost.matches("[0-9.]+") || unbracketedHost.contains(":");
    }

    private static boolean isForbiddenSpecialLiteral(String host) {
        return "0.0.0.0".equals(host)
                || "::".equals(host)
                || "0:0:0:0:0:0:0:0".equals(host)
                || host.startsWith("169.254.")
                || host.startsWith("fe80:");
    }

    private static boolean isLinkLocalOrAnyLocalResolved(String rawHost) {
        String unbracketed = stripIpv6Brackets(rawHost.trim());
        if (!isIpLiteral(unbracketed)) {
            return false;
        }
        try {
            InetAddress addr = InetAddress.getByName(rawHost.trim());
            return addr.isAnyLocalAddress() || addr.isLinkLocalAddress() || addr.isMulticastAddress();
        } catch (Exception ex) {
            return true;
        }
    }
}
