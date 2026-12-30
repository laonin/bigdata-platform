package com.bdp.server.config;

import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class OfflineWorkerRejectionTest {
    private static final String IDENTITY = "CLUSTER_IDENTITY_UNAVAILABLE";
    private static final String FAILED = """
            {"status":"FAILED","errorCode":"CLUSTER_IDENTITY_UNAVAILABLE","message":"driver-detail"}
            """;
    private static final Map<String, Object> PROBE = Map.of("action", "probe", "type", "STARROCKS_SQL");

    private static void check(int status, String body, Map<String, Object> payload, String expected, int http) {
        BdpException error = OfflineWorkerConfiguration.rejection(status, body, payload);
        assertEquals(expected, error.getErrorCode());
        assertEquals(http, error.getHttpStatus());
        assertFalse(error.getMessage().contains("driver-detail"));
        assertNull(error.getDetails());
        assertNull(error.getCause());
    }

    @Test void onlyExactProbeExposesSafeCode() {
        check(403, FAILED, PROBE, IDENTITY, 403);
        for (String action : new String[]{"dispatch", "heartbeat", "cancel", "status", "PROBE"}) {
            check(403, FAILED, Map.of("action", action, "type", "STARROCKS_SQL"), "WORKER_FORBIDDEN", 403);
        }
        check(403, FAILED, Map.of("action", "probe", "type", "DORIS_SQL"), "WORKER_FORBIDDEN", 403);
        check(403, FAILED, Map.of("action", "probe"), "WORKER_FORBIDDEN", 403);
        check(403, FAILED, Map.of("type", "STARROCKS_SQL"), "WORKER_FORBIDDEN", 403);
    }

    @Test void malformedOrAmbiguousBodiesAreGeneric() {
        for (String body : new String[]{null, "", "null", "[]", "{", "{}", "driver-detail",
                "{\"status\":\"FAILED\"}", "{\"errorCode\":\"" + IDENTITY + "\"}",
                FAILED.replace(IDENTITY, IDENTITY + " "), FAILED.replace("FAILED", "failed"),
                FAILED.replace("FAILED", "SUCCESS"), FAILED + "{}", FAILED + "driver-detail",
                FAILED.replace("{", "{\"status\":\"SUCCESS\","), FAILED.replace("{", "{\"errorCode\":null,")}) {
            check(403, body, PROBE, "WORKER_FORBIDDEN", 403);
        }
    }

    @Test void unrelatedHttpStatusesKeepTheirContracts() {
        check(401, FAILED, PROBE, "WORKER_FORBIDDEN", 403);
        check(400, FAILED, PROBE, "WORKER_FORBIDDEN", 403);
        check(404, FAILED, PROBE, "DISPATCH_NOT_FOUND", 404);
        check(409, FAILED, PROBE, "DISPATCH_CONFLICT", 409);
        check(429, FAILED, PROBE, "WORKER_BUSY", 429);
        check(500, FAILED, PROBE, "WORKER_UNAVAILABLE", 503);
    }

    @Test void noClientIdentityStillRejectsProbeBeforeTransport() {
        var gateway = new OfflineWorkerConfiguration().offlineWorkerGateway(new MockEnvironment(), new ObjectMapper());
        var error = assertThrows(BdpException.class, () -> gateway.call(PROBE));
        assertEquals("WORKER_NOT_CONFIGURED", error.getErrorCode());
        assertEquals(503, error.getHttpStatus());
    }
}
