package com.bdp.server.scriptassistant;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import com.bdp.feature.ai.provider.AiEndpointSecurityPolicy.BoundedHttpResponse;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.ai.service.AiRuntimeConfigService.EffectiveAiConfig;
import com.bdp.feature.ai.service.AiRuntimeConfigService.OllamaSettings;
import com.bdp.server.security.PermissionPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.bdp.server.scriptassistant.LocalScriptAssistant.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScriptAssistantTest {
    private static final String AI = "features:ai:dialogue";
    private static final String CREATE = "scheduler:task:create";
    private static final String EDIT = "scheduler:task:edit";
    private static final EnvironmentContext ENV = new EnvironmentContext(57L, "synthetic", false);
    private static final String LOCAL = "http://127.0.0.1:11434";
    private static final String NEW = """
            {"taskId":0,"engine":"MYSQL_SQL","prompt":"生成常量查詢","datasourceId":null}
            """;
    private static final String EXISTING = """
            {"taskId":89231,"engine":"MYSQL_SQL","prompt":"改為常量","script":"SELECT 2","datasourceId":37952}
            """;

    private final EnvironmentContextResolver environments = mock(EnvironmentContextResolver.class);
    private final PermissionPolicy permissions = mock(PermissionPolicy.class);
    private final AiRuntimeConfigService runtime = mock(AiRuntimeConfigService.class);
    private final FakeClient client = new FakeClient();
    private final ScriptAssistantController controller = new ScriptAssistantController(
            environments, permissions, new LocalScriptAssistant(runtime, client));

    @BeforeEach
    void setup() {
        when(environments.resolveForMutation("synthetic", null)).thenReturn(ENV);
        when(permissions.current("57")).thenReturn(Set.of(AI, CREATE));
        config(57L, "ollama", LOCAL, "fixture:1", "127.0.0.1");
    }

    private void config(long id, String provider, String base, String model, String host) {
        var local = new OllamaSettings(base, model, 600, 100, 99999, 0.1, true, List.of(host));
        var config = new EffectiveAiConfig(id, "synthetic", "SERVER_DEFAULT", 0, null, null, provider, local, null);
        doAnswer(call -> {
            assertSame(ENV, EnvironmentContextHolder.get());
            return config;
        }).when(runtime).resolveEffectiveConfig();
    }

    @AfterEach
    void cleanup() {
        EnvironmentContextHolder.clear();
    }

    private static MockHttpServletRequest request(String body) {
        var request = new MockHttpServletRequest();
        request.addHeader("X-BDP-Environment", "synthetic");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private BdpException rejected(String body, int status) {
        var error = assertThrows(BdpException.class, () -> controller.suggest(request(body)));
        assertEquals(status, error.getHttpStatus());
        assertNull(error.getDetails());
        assertNull(error.getCause());
        return error;
    }

    @Test
    void exactRouteAndPermissionPairForEachMode() throws Exception {
        var method = ScriptAssistantController.class.getMethod("suggest", HttpServletRequest.class);
        assertEquals(AI, method.getAnnotation(RequirePermission.class).value());
        assertEquals("/api/v1/offline-tasks/script-assistant", method.getAnnotation(PostMapping.class).value()[0]);
        rejected(EXISTING, 403);
        when(permissions.current("57")).thenReturn(Set.of(EDIT, AI));
        rejected(NEW, 403);
        when(permissions.current("57")).thenReturn(Set.of(CREATE, EDIT));
        rejected(NEW, 403);
        rejected(EXISTING, 403);
        when(permissions.current("57")).thenReturn(Set.of(AI));
        rejected(NEW, 403);
        rejected(EXISTING, 403);
        verifyNoInteractions(runtime);
        assertEquals(0, client.calls);
    }

    @Test
    void environmentIsExplicitAndCannotFallBackOrCrossScopes() {
        when(environments.resolveForMutation(null, null)).thenThrow(new BdpException("MISSING_ENV_HEADER", "missing"));
        var missing = request(NEW);
        missing.removeHeader("X-BDP-Environment");
        assertEquals("MISSING_ENV_HEADER", assertThrows(BdpException.class,
                () -> controller.suggest(missing)).getErrorCode());
        verifyNoInteractions(permissions, runtime);
        var previous = new EnvironmentContext(2L, "other", true);
        EnvironmentContextHolder.set(previous);
        config(2L, "ollama", LOCAL, "fixture", "127.0.0.1");
        rejected(NEW, 503);
        assertSame(previous, EnvironmentContextHolder.get());
        assertEquals(0, client.calls);
    }

    @ParameterizedTest
    @ValueSource(strings = {"MYSQL_SQL", "DORIS_SQL", "HIVE_SQL", "STARROCKS_SQL"})
    void onlyExplicitUserContentAndDialectAreSent(String engine) {
        when(permissions.current("57")).thenReturn(Set.of(AI, EDIT));
        var result = controller.suggest(request(EXISTING.replace("MYSQL_SQL", engine)));
        assertEquals("OK", result.getCode());
        assertEquals(new LocalScriptAssistant.Candidate("SELECT 1", "常量範例", "fixture:1"), result.getData());
        assertNull(EnvironmentContextHolder.get());
        assertEquals(2, client.calls);
        var payload = client.chat;
        assertEquals("fixture:1", payload.path("model").textValue());
        assertFalse(payload.path("stream").asBoolean(true));
        assertFalse(payload.path("think").asBoolean(true));
        assertEquals(8192, payload.at("/options/num_ctx").intValue());
        assertEquals(2048, payload.at("/options/num_predict").intValue());
        assertFalse(payload.at("/format/additionalProperties").asBoolean(true));
        assertEquals(2, payload.path("messages").size());
        String system = payload.at("/messages/0/content").textValue();
        assertTrue(system.contains(engine) && system.contains("Never execute") && system.contains("language"));
        assertEquals(JSON.valueToTree(Map.of("prompt", "改為常量", "script", "SELECT 2")), client.user);
        for (String forbidden : List.of("89231", "37952", "synthetic", "datasourceId", "taskId")) {
            assertFalse(payload.toString().contains(forbidden));
        }
    }

    @Test
    void optionalAttachmentAndInclusiveBounds() throws IOException {
        assertTrue(controller.suggest(request(NEW)).isSuccess());
        assertEquals("", client.user.path("script").textValue());
        assertTrue(controller.suggest(request(NEW.replace("生成常量查詢", "問")
                .replace("}", ",\"script\":null}"))).isSuccess());
        assertEquals("", client.user.path("script").textValue());
        String max = JSON.writeValueAsString(Map.of("taskId", 0, "engine", "DORIS_SQL",
                "prompt", "問".repeat(2000), "script", "例".repeat(12000)));
        assertTrue(controller.suggest(request(max)).isSuccess());
        assertEquals(12000, client.user.path("script").textValue().length());
        assertEquals(2000, client.user.path("prompt").textValue().length());
    }

    @Test
    void rejectsChunkedOversizeWithoutContentLength() {
        var chunked = new MockHttpServletRequest() {
            @Override public long getContentLengthLong() { return -1; }
        };
        chunked.addHeader("X-BDP-Environment", "synthetic");
        chunked.setContent((NEW + " ".repeat(96 * 1024)).getBytes(StandardCharsets.UTF_8));
        var error = assertThrows(BdpException.class, () -> controller.suggest(chunked));
        assertEquals(413, error.getHttpStatus());
        verifyNoInteractions(runtime);
    }

    @Test
    void rejectsInvalidTypesUnknownFieldsOversizeAndAmbiguousJsonBeforeInference() {
        for (String task : List.of("-1", "null", "\"0\"", "0.1", "9223372036854775808")) {
            rejected(NEW.replace(":0,", ":" + task + ","), 400);
        }
        for (String invalid : List.of("", "  ", "x".repeat(2001))) {
            rejected(NEW.replace("生成常量查詢", invalid), 400);
        }
        rejected(NEW.replace("\"taskId\":0,", ""), 400);
        rejected(NEW.replace("\"生成常量查詢\"", "42"), 400);
        rejected(NEW.replace("MYSQL_SQL", "SHELL"), 400);
        rejected(NEW.replace("null", "{}"), 400);
        rejected(NEW.replace("}", ",\"script\":false}"), 400);
        rejected(NEW.replace("}", ",\"script\":\"" + "x".repeat(12001) + "\"}"), 400);
        rejected(NEW.replace("}", ",\"database\":\"ignored\"}"), 400);
        rejected(NEW.replace("}", ",\"taskId\":8}"), 400);
        rejected(NEW + "{}", 400);
        rejected("x".repeat(96 * 1024 + 1), 413);
        verifyNoInteractions(runtime);
        assertEquals(0, client.calls);
    }

    @Test
    void failsClosedForNonLocalOrDisabledRuntimeAndUnapprovedEndpoints() {
        for (String provider : List.of("openai-compatible", "disabled")) {
            config(57L, provider, LOCAL, "fixture", "127.0.0.1");
            rejected(NEW, 503);
        }
        for (String base : List.of("https://example.invalid", "http://127.0.0.1?x=1",
                "http://user@127.0.0.1", "file://127.0.0.1", "http://127.0.0.1/proxy")) {
            config(57L, "ollama", base, "fixture", java.net.URI.create(base).getHost());
            rejected(NEW, 503);
        }
        config(57L, "ollama", LOCAL, "fixture", "localhost");
        rejected(NEW, 503);
        for (String model : List.of("", "x".repeat(65), "fixture:cloud", "fixture:4b-cloud")) {
            config(57L, "ollama", LOCAL, model, "127.0.0.1");
            rejected(NEW, 503);
        }
        assertEquals(0, client.calls);
    }

    @Test
    void noUserContentLeavesBeforeLocalModelCheck() {
        config(57L, "ollama", "http://localhost:11434/", "fixture:1", "localhost");
        for (String info : List.of("{}", "{\"model_info\":{}}",
                "{\"remote_host\":\"remote\",\"model_info\":{\"x\":1}}",
                "{\"remote_model\":\"other\",\"model_info\":{\"x\":1}}")) {
            client.info = info;
            rejected(NEW, 503);
        }
        assertNull(client.chat);
    }

    @Test
    void rejectsTruncatedMalformedAndOversizedModelResponses() throws IOException {
        String valid = client.content;
        for (String invalid : List.of("[]", valid + "{}", "not JSON", "{}", valid.replace("常量範例", " "),
                valid.replace("SELECT 1", "X".repeat(12001)), valid.replace("常量範例", "X".repeat(501)),
                valid.replace("\"SELECT 1\"", "17"), valid.replace("}", ",\"model\":\"unexpected\"}"),
                valid.replace("}", ",\"summary\":\"second\"}"))) {
            client.content = invalid;
            assertEquals("SCRIPT_AI_INVALID_OUTPUT", rejected(NEW, 502).getErrorCode());
        }
        client.content = valid;
        for (String wire : List.of("not JSON", "X".repeat(131073), "{\"error\":\"internal\"}",
                JSON.writeValueAsString(Map.of("done", true, "done_reason", "length", "message", Map.of("content", valid))))) {
            client.wire = wire;
            rejected(NEW, 502);
        }
    }

    @Test
    void interruptionDoesNotLeakDiagnosticsOrLoseThreadInterrupt() {
        client.interrupt = true;
        try {
            var error = rejected(NEW, 503);
            assertEquals("SCRIPT_AI_INTERRUPTED", error.getErrorCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void upstreamFailuresAreSanitizedAndReleaseCapacity() {
        client.failure = new HttpTimeoutException("private diagnostics");
        var error = (LocalScriptAssistant.Failure) rejected(NEW, 504);
        var result = controller.failure(error);
        assertEquals(504, result.getStatusCode().value());
        assertEquals("SCRIPT_AI_TIMEOUT", result.getBody().getCode());
        assertFalse(result.getBody().getMessage().contains("private"));
        client.failure = new IOException("private diagnostics");
        assertFalse(rejected(NEW, 503).getMessage().contains("private"));
        client.failure = null;
        client.status = 302;
        rejected(NEW, 503);
        client.status = 200;
        assertTrue(controller.suggest(request(NEW)).isSuccess());
    }

    @Test
    void limitsConcurrentWorkWithoutQueueing() throws Exception {
        var started = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            throw new IllegalStateException("sensitive config");
        }).when(runtime).resolveEffectiveConfig();
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> rejected(NEW, 503));
            var second = pool.submit(() -> rejected(NEW, 503));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            rejected(NEW, 429);
            release.countDown();
            assertFalse(first.get().getMessage().contains("sensitive"));
            second.get();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // Intercept before dispatch. Consume the in-memory publisher without opening a socket.
    private static class FakeClient extends LocalOllamaClient {
        int calls;
        int status = 200;
        long showDeadline;
        String info = "{\"model_info\":{\"general.architecture\":\"fixture\"}}";
        String content = "{\"script\":\"SELECT 1\",\"summary\":\"常量範例\"}";
        String wire;
        IOException failure;
        boolean interrupt;
        JsonNode chat;
        JsonNode user;

        @Override
        BoundedHttpResponse send(HttpClient http, HttpRequest.Builder builder, long deadline)
                throws IOException, InterruptedException {
            calls++;
            var request = builder.build();
            assertEquals("127.0.0.1", request.uri().getHost());
            assertEquals("POST", request.method());
            assertSame(HttpClient.Builder.NO_PROXY, http.proxy().orElseThrow());
            assertEquals(HttpClient.Redirect.NEVER, http.followRedirects());
            assertEquals(5, http.connectTimeout().orElseThrow().toSeconds());
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            assertTrue(deadline - System.nanoTime() <= TimeUnit.SECONDS.toNanos(60));
            var bytes = new java.io.ByteArrayOutputStream();
            request.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<>() {
                public void onSubscribe(java.util.concurrent.Flow.Subscription s) { s.request(Long.MAX_VALUE); }
                public void onNext(java.nio.ByteBuffer buffer) {
                    byte[] chunk = new byte[buffer.remaining()];
                    buffer.get(chunk);
                    bytes.writeBytes(chunk);
                }
                public void onError(Throwable error) { fail(error); }
                public void onComplete() {}
            });
            var payload = JSON.readTree(bytes.toByteArray());
            if (interrupt) throw new InterruptedException("private diagnostics");
            if (failure != null) throw failure;
            if ("/api/show".equals(request.uri().getPath())) {
                showDeadline = deadline;
                assertEquals(JSON.valueToTree(Map.of("model", "fixture:1")), payload);
                return new BoundedHttpResponse(status, info);
            }
            assertEquals(showDeadline, deadline);
            assertEquals("/api/chat", request.uri().getPath());
            chat = payload;
            user = JSON.readTree(payload.at("/messages/1/content").textValue());
            var body = Map.of("done", true, "message", Map.of("content", content));
            return new BoundedHttpResponse(status, wire == null ? JSON.writeValueAsString(body) : wire);
        }
    }
}
