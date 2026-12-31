package com.bdp.server.scriptassistant;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.feature.ai.provider.AiEndpointSecurityPolicy.BoundedHttpResponse;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.ai.service.AiRuntimeConfigService.EffectiveAiConfig;
import com.bdp.feature.ai.service.AiRuntimeConfigService.OllamaSettings;
import com.bdp.server.security.PermissionPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.bdp.server.scriptassistant.LocalScriptAssistant.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LocalOllamaEndpointTest {
    private static final String MODEL = "fixture:1";
    private static final String API = "/api/v1/offline-tasks/script-assistant";
    private static final String BODY = """
            {"taskId":0,"engine":"MYSQL_SQL","prompt":"Synthetic constant"}
            """;
    private final RecordingClient client = new RecordingClient();

    private static OllamaSettings settings(String base, String allowedHost, String model) {
        return new OllamaSettings(base, model, 20, 2, 4096, 0.1, true, List.of(allowedHost));
    }

    @ParameterizedTest
    @CsvSource({
            "http://localhost,              localhost, http://127.0.0.1",
            "https://LOCALHOST/,            localhost, https://127.0.0.1",
            "http://localhost:11434/,       LOCALHOST, http://127.0.0.1:11434",
            "https://localhost:443,         localhost, https://127.0.0.1:443",
            "http://127.0.0.1/,             127.0.0.1, http://127.0.0.1",
            "https://127.0.0.2:12400,       127.0.0.2, https://127.0.0.2:12400",
            "http://[::1],                  ::1,       http://[::1]",
            "https://[::1]:12401/,          [::1],     https://[::1]:12401"
    })
    void pinsOnlyLocalhostAndKeepsBothRequestOrigins(String base, String allowedHost, String expected)
            throws Exception {
        client.chat(settings(base, allowedHost, MODEL), Map.of());
        URI origin = URI.create(expected);
        assertEquals(List.of(origin.resolve("/api/show"), origin.resolve("/api/chat")), client.requests);
    }

    @ParameterizedTest
    @CsvSource({
            "http://localhost,              127.0.0.1, fixture:1",
            "http://127.0.0.1,              localhost, fixture:1",
            "http://[::1],                  localhost, fixture:1",
            "https://example.invalid,       example.invalid, fixture:1",
            "http://localhost/proxy,        localhost, fixture:1",
            "http://[::1]:11434/api/chat,   ::1,       fixture:1",
            "http://127.0.0.1?x=1,          127.0.0.1, fixture:1",
            "http://localhost/#other,       localhost, fixture:1",
            "http://user@localhost,         localhost, fixture:1",
            "file://localhost,              localhost, fixture:1",
            "http://localhost,              localhost, fixture:cloud",
            "http://[::1],                  ::1,       fixture:4b-cloud"
    })
    void rejectsBeforeEitherRequest(String base, String allowedHost, String model) {
        var error = assertThrows(LocalScriptAssistant.Failure.class,
                () -> client.chat(settings(base, allowedHost, model), Map.of()));
        assertEquals("SCRIPT_AI_LOCAL_ONLY", error.getErrorCode());
        assertTrue(client.requests.isEmpty());
    }

    private MockMvc api(String base) {
        var resolver = mock(EnvironmentContextResolver.class);
        var permissions = mock(PermissionPolicy.class);
        var runtime = mock(AiRuntimeConfigService.class);
        when(resolver.resolveForMutation("synthetic", null))
                .thenReturn(new EnvironmentContext(57L, "synthetic", false));
        when(permissions.current("57")).thenReturn(Set.of("features:ai:dialogue", "scheduler:task:create"));
        when(runtime.resolveEffectiveConfig()).thenReturn(new EffectiveAiConfig(57L, "synthetic",
                "SERVER_DEFAULT", 0, null, null, "ollama", settings(base, "localhost", MODEL), null));
        return MockMvcBuilders.standaloneSetup(new ScriptAssistantController(resolver, permissions,
                new LocalScriptAssistant(runtime, client))).build();
    }

    @Test
    void assistantReturnsCandidateOnlyAfterLocalMetadata() throws Exception {
        api("http://localhost:12402/").perform(post(API).header("X-BDP-Environment", "synthetic")
                        .contentType("application/json").content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.script").value("SELECT 1"))
                .andExpect(jsonPath("$.data.model").value(MODEL));
        assertEquals(List.of(URI.create("http://127.0.0.1:12402/api/show"),
                URI.create("http://127.0.0.1:12402/api/chat")), client.requests);
    }

    @Test
    void assistantRejectsDisallowedBasePathWithoutSending() throws Exception {
        api("http://localhost:12402/proxy").perform(post(API).header("X-BDP-Environment", "synthetic")
                        .contentType("application/json").content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SCRIPT_AI_LOCAL_ONLY"));
        assertTrue(client.requests.isEmpty());
    }

    // Intercept before transport. No socket, model or configured endpoint is used.
    private static final class RecordingClient extends LocalOllamaClient {
        final List<URI> requests = new ArrayList<>();

        @Override
        BoundedHttpResponse send(HttpClient http, HttpRequest.Builder builder, long deadline) throws IOException {
            var request = builder.build();
            requests.add(request.uri());
            assertSame(HttpClient.Builder.NO_PROXY, http.proxy().orElseThrow());
            assertEquals(HttpClient.Redirect.NEVER, http.followRedirects());
            assertEquals("POST", request.method());
            if ("/api/show".equals(request.uri().getPath())) {
                return new BoundedHttpResponse(200, "{\"model_info\":{\"family\":\"fixture\"}}");
            }
            String content = JSON.writeValueAsString(Map.of("script", "SELECT 1", "summary", "Fixture"));
            return new BoundedHttpResponse(200, JSON.writeValueAsString(Map.of(
                    "done", true, "done_reason", "stop", "message", Map.of("content", content))));
        }
    }
}
