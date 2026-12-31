package com.bdp.server.config;

import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Verifies Gap #52 bounded transient retry on read-only worker probe/heartbeat calls:
 * - Recovers cleanly from 1-2 stale socket IOExceptions or transient 503s during publish probe.
 * - Fails promptly with 503 WORKER_UNAVAILABLE when worker is genuinely offline (zero false green).
 * - Never retries 4xx denials or mutating submit dispatches.
 */
class OfflineWorkerRetryTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private static final Map<String, Object> PROBE = Map.of("action", "probe", "type", "MYSQL_SQL");
    private static final Map<String, Object> SUBMIT = Map.of("action", "submit", "dispatchId", "d-1", "type", "MYSQL_SQL");

    private static HttpResponse<String> response(int status, String body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return status; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            @Override public String body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return URI.create("https://127.0.0.1:9443/api/v1/worker/offline"); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        };
    }

    @Test
    void transientIoExceptionAnd503DuringProbeRecoverWithinBoundedRetries() {
        AtomicInteger calls = new AtomicInteger();
        var result = OfflineWorkerConfiguration.callWithRetry(payload -> {
            int n = calls.incrementAndGet();
            if (n == 1) throw new IOException("HTTP/1.1 header parser received no bytes");
            if (n == 2) return response(503, "{\"status\":\"FAILED\",\"errorCode\":\"STATE_UNAVAILABLE\"}");
            return response(200, "{\"status\":\"SUCCESS\"}");
        }, mapper, PROBE, 5L, 2000L);

        assertEquals("SUCCESS", result.path("status").asText());
        assertEquals(3, calls.get(), "Expected 2 retries after transient IO/503 errors");
    }

    @Test
    void genuinelyOfflineWorkerFailsPromptlyWith503WithoutFalseGreen() {
        AtomicInteger calls = new AtomicInteger();
        BdpException ex = assertThrows(BdpException.class, () ->
                OfflineWorkerConfiguration.callWithRetry(payload -> {
                    calls.incrementAndGet();
                    throw new IOException("Connection refused");
                }, mapper, PROBE, 5L, 2000L));

        assertEquals(503, ex.getHttpStatus());
        assertEquals("WORKER_UNAVAILABLE", ex.getErrorCode());
        assertEquals(3, calls.get(), "Initial attempt + 2 bounded retries max");
    }

    @Test
    void nonRetryable403AndMutatingSubmitNeverRetry() {
        AtomicInteger forbiddenCalls = new AtomicInteger();
        BdpException denied = assertThrows(BdpException.class, () ->
                OfflineWorkerConfiguration.callWithRetry(payload -> {
                    forbiddenCalls.incrementAndGet();
                    return response(403, "{\"status\":\"FAILED\",\"errorCode\":\"PROBE_FAILED\"}");
                }, mapper, PROBE, 5L, 2000L));
        assertEquals(403, denied.getHttpStatus());
        assertEquals("WORKER_FORBIDDEN", denied.getErrorCode());
        assertEquals(1, forbiddenCalls.get());

        AtomicInteger submitCalls = new AtomicInteger();
        BdpException submitErr = assertThrows(BdpException.class, () ->
                OfflineWorkerConfiguration.callWithRetry(payload -> {
                    submitCalls.incrementAndGet();
                    return response(503, "{\"status\":\"FAILED\",\"errorCode\":\"WORKER_STOPPING\"}");
                }, mapper, SUBMIT, 5L, 2000L));
        assertEquals(503, submitErr.getHttpStatus());
        assertEquals("WORKER_UNAVAILABLE", submitErr.getErrorCode());
        assertEquals(1, submitCalls.get(), "Mutating submit must never blindly retry");
    }
}
