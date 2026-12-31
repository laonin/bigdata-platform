package com.bdp.server.scriptassistant;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.exception.BdpException;
import com.bdp.feature.ai.cli.LocalCliAssistantExecutor;
import com.bdp.feature.ai.cli.LocalCliBinaryDiscovery;
import com.bdp.feature.ai.cli.LocalCliTransport;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.ai.service.AiRuntimeConfigService.EffectiveAiConfig;
import com.bdp.feature.ai.service.AiRuntimeConfigService.OllamaSettings;
import com.bdp.server.security.PermissionPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.bdp.server.scriptassistant.LocalScriptAssistant.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScriptAssistantCliTest {

    private static final String AI = "features:ai:dialogue";
    private static final String CREATE = "scheduler:task:create";
    private static final String EDIT = "scheduler:task:edit";
    private static final EnvironmentContext ENV = new EnvironmentContext(57L, "synthetic", false);

    @AfterEach
    void cleanup() {
        EnvironmentContextHolder.clear();
    }

    private record Harness(
            AiProperties props,
            ScriptAssistantController controller,
            LocalOllamaClient ollamaMock,
            AtomicInteger cliCalls
    ) {}

    private Harness createHarness(Path temp, boolean cliEnabled, LocalCliTransport.ProcessStarter starter) throws Exception {
        Path localAppData = temp.resolve("AppData").resolve("Local");
        Path appData = temp.resolve("AppData").resolve("Roaming");
        Path agyExe = localAppData.resolve("agy").resolve("bin").resolve("agy.exe");
        Path codexExe = localAppData.resolve("Programs").resolve("codex").resolve("codex.exe");
        Path claudeExe = appData.resolve("npm").resolve("node_modules").resolve("@anthropic-ai")
                .resolve("claude-code").resolve("node_modules").resolve("@anthropic-ai")
                .resolve("claude-code-win32-x64").resolve("claude.exe");
        for (Path p : List.of(agyExe, codexExe, claudeExe)) {
            Files.createDirectories(p.getParent());
            Files.writeString(p, "stub");
        }

        AiProperties props = new AiProperties();
        props.getLocalCli().setEnabled(cliEnabled);
        props.getLocalCli().setTimeoutSeconds(5);
        props.getLocalCli().setMaxConcurrency(2);

        Map<String, String> env = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", localAppData.toString(),
                "APPDATA", appData.toString()
        );
        var discovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);
        AtomicInteger cliCalls = new AtomicInteger();
        var executor = new LocalCliAssistantExecutor(props, discovery, pb -> {
            cliCalls.incrementAndGet();
            return starter.start(pb);
        }, Map.of("SystemRoot", "C:\\Windows"));

        var envResolver = mock(EnvironmentContextResolver.class);
        when(envResolver.resolveForRead("synthetic", null)).thenReturn(ENV);
        when(envResolver.resolveForMutation("synthetic", null)).thenReturn(ENV);

        var perms = mock(PermissionPolicy.class);
        when(perms.current("57")).thenReturn(Set.of(AI, CREATE, EDIT));

        var runtime = mock(AiRuntimeConfigService.class);
        var ollamaSettings = new OllamaSettings("http://127.0.0.1:11434", "qwen3.5:9b", 60, 5, 8192, 0.0, false, List.of("127.0.0.1"));
        when(runtime.resolveEffectiveConfig()).thenReturn(
                new EffectiveAiConfig(57L, "synthetic", "SERVER_DEFAULT", 0, null, null, "ollama", ollamaSettings, null));

        var ollamaClient = mock(LocalOllamaClient.class);
        var assistant = new LocalScriptAssistant(runtime, ollamaClient, executor);
        var controller = new ScriptAssistantController(envResolver, perms, assistant);
        return new Harness(props, controller, ollamaClient, cliCalls);
    }

    private static MockHttpServletRequest postReq(Map<String, Object> body) throws Exception {
        var req = new MockHttpServletRequest();
        req.addHeader("X-BDP-Environment", "synthetic");
        req.setContent(JSON.writeValueAsBytes(body));
        return req;
    }

    private static MockHttpServletRequest getReq() {
        var req = new MockHttpServletRequest();
        req.addHeader("X-BDP-Environment", "synthetic");
        return req;
    }

    private static Map<String, Object> validConsent(String provider, String model, long taskId, Long datasourceId, String engine, String script) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("confirmed", true);
        c.put("providerId", provider);
        c.put("modelName", model);
        c.put("destination", "MAY_LEAVE");
        c.put("environmentId", 57L);
        c.put("taskId", taskId);
        c.put("datasourceId", datasourceId);
        c.put("engine", engine);
        c.put("attachmentHash", LocalScriptAssistant.sha256Hex(script));
        return c;
    }

    @Test
    void providersEndpointDefaultsToOllamaAndHidesCliWhenGateDisabled(@TempDir Path temp) throws Exception {
        var disabled = createHarness(temp, false, pb -> fail("Must not invoke CLI"));
        var statusOff = disabled.controller().providers(getReq()).getData();
        assertEquals("ollama", statusOff.defaultProvider());
        assertFalse(statusOff.localCliEnabled());
        assertEquals(1, statusOff.providers().size());
        assertEquals("ollama", statusOff.providers().get(0).providerId());

        // Attempting to use agy when gate is OFF fails with 503 and NEVER falls back to Ollama
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskId", 0);
        body.put("engine", "MYSQL_SQL");
        body.put("datasourceId", null);
        body.put("prompt", "SELECT 1");
        body.put("provider", "agy");
        body.put("consent", validConsent("agy", "gemini-4-neon-medium", 0, null, "MYSQL_SQL", ""));
        var err = assertThrows(BdpException.class, () -> disabled.controller().suggest(postReq(body)));
        assertEquals(503, err.getHttpStatus());
        assertEquals("SCRIPT_AI_CLI_DISABLED", err.getErrorCode());
        verifyNoInteractions(disabled.ollamaMock());
        assertEquals(0, disabled.cliCalls().get());

        // When gate is ON, ollama remains default and CLI providers disclose MAY_LEAVE + requiresConsent=true
        var enabled = createHarness(temp, true, pb -> fail("Discovery must not start processes"));
        var statusOn = enabled.controller().providers(getReq()).getData();
        assertEquals("ollama", statusOn.defaultProvider());
        assertTrue(statusOn.localCliEnabled());
        assertEquals(4, statusOn.providers().size());
        for (int i = 1; i < 4; i++) {
            var p = statusOn.providers().get(i);
            assertFalse(p.localOnly());
            assertEquals("MAY_LEAVE", p.destination());
            assertTrue(p.requiresConsent());
            assertTrue(p.available());
        }
    }

    @Test
    void cliConsentValidationRejectsMissingOrStaleFieldsWith412AndExecutesValidCliCandidate(@TempDir Path temp) throws Exception {
        String candidateJson = "{\"script\":\"SELECT kind, MAX(n) AS peak FROM demo_events GROUP BY kind\",\"summary\":\"分組最大值候選，未執行。\"}";
        var h = createHarness(temp, true, pb -> {
            List<String> cmd = pb.command();
            if (cmd.contains("--print=")) {
                String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":"
                        + JSON.writeValueAsString(candidateJson) + "}}\n";
                return fakeImmediate(0, wire.getBytes(StandardCharsets.UTF_8));
            }
            if (cmd.contains("exec")) {
                Files.writeString(pb.directory().toPath().resolve("last-message.txt"), candidateJson, StandardCharsets.UTF_8);
                return fakeImmediate(0, new byte[0]);
            }
            String claude = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":"
                    + JSON.writeValueAsString(candidateJson) + "}";
            return fakeImmediate(0, claude.getBytes(StandardCharsets.UTF_8));
        });

        // 1. Missing consent -> 412 SCRIPT_AI_CONSENT_REQUIRED
        Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("taskId", 12);
        missing.put("engine", "DORIS_SQL");
        missing.put("datasourceId", 99);
        missing.put("prompt", "group max");
        missing.put("script", "SELECT 1");
        missing.put("provider", "agy");
        var e1 = assertThrows(BdpException.class, () -> h.controller().suggest(postReq(missing)));
        assertEquals(412, e1.getHttpStatus());
        assertEquals("SCRIPT_AI_CONSENT_REQUIRED", e1.getErrorCode());

        // 2. Stale consent on every bound dimension -> 412 SCRIPT_AI_CONSENT_STALE
        List<Map<String, Object>> staleConsents = List.of(
                validConsent("codex-cli", "gemini-4-neon-medium", 12, 99L, "DORIS_SQL", "SELECT 1"),
                validConsent("agy", "wrong-model", 12, 99L, "DORIS_SQL", "SELECT 1"),
                validConsent("agy", "gemini-4-neon-medium", 13, 99L, "DORIS_SQL", "SELECT 1"),
                validConsent("agy", "gemini-4-neon-medium", 12, 100L, "DORIS_SQL", "SELECT 1"),
                validConsent("agy", "gemini-4-neon-medium", 12, 99L, "MYSQL_SQL", "SELECT 1"),
                validConsent("agy", "gemini-4-neon-medium", 12, 99L, "DORIS_SQL", "SELECT 2") // attached SQL changed!
        );
        for (var stale : staleConsents) {
            var body = new LinkedHashMap<>(missing);
            body.put("consent", stale);
            var err = assertThrows(BdpException.class, () -> h.controller().suggest(postReq(body)));
            assertEquals(412, err.getHttpStatus());
            assertEquals("SCRIPT_AI_CONSENT_STALE", err.getErrorCode());
        }
        assertEquals(0, h.cliCalls().get());
        verifyNoInteractions(h.ollamaMock());

        // 3. Valid consent succeeds for agy, codex-cli, and claude-cli without touching Ollama
        for (var pair : List.of(
                List.of("agy", "gemini-4-neon-medium"),
                List.of("codex-cli", "codex-cli"),
                List.of("claude-cli", "claude-cli"))) {
            var body = new LinkedHashMap<>(missing);
            body.put("provider", pair.get(0));
            body.put("consent", validConsent(pair.get(0), pair.get(1), 12, 99L, "DORIS_SQL", "SELECT 1"));
            var resp = h.controller().suggest(postReq(body));
            assertTrue(resp.isSuccess());
            assertEquals("SELECT kind, MAX(n) AS peak FROM demo_events GROUP BY kind", resp.getData().script());
            assertEquals("分組最大值候選，未執行。", resp.getData().summary());
            assertEquals(pair.get(1), resp.getData().model());
        }
        assertEquals(3, h.cliCalls().get());
        verifyNoInteractions(h.ollamaMock());
    }

    @Test
    void cliFailuresTimeoutBusyAndInvalidOutputNeverFallbackToOllama(@TempDir Path temp) throws Exception {
        // 1. Invalid output (markdown fence inside script) -> 502 SCRIPT_AI_INVALID_OUTPUT
        String fenced = "{\"script\":\"```sql\\nSELECT 1\\n```\",\"summary\":\"bad\"}";
        var hInvalid = createHarness(temp, true, pb -> {
            String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":"
                    + JSON.writeValueAsString(fenced) + "}}\n";
            return fakeImmediate(0, wire.getBytes(StandardCharsets.UTF_8));
        });
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("taskId", 0);
        req.put("engine", "MYSQL_SQL");
        req.put("datasourceId", null);
        req.put("prompt", "test");
        req.put("provider", "agy");
        req.put("consent", validConsent("agy", "gemini-4-neon-medium", 0, null, "MYSQL_SQL", ""));

        var invalidErr = assertThrows(BdpException.class, () -> hInvalid.controller().suggest(postReq(req)));
        assertEquals(502, invalidErr.getHttpStatus());
        assertEquals("SCRIPT_AI_INVALID_OUTPUT", invalidErr.getErrorCode());
        verifyNoInteractions(hInvalid.ollamaMock());

        // 2. Timeout -> 504 SCRIPT_AI_TIMEOUT, no fallback
        var hTimeout = createHarness(temp, true, pb -> {
            throw new LocalCliTransport.TransportException(LocalCliTransport.ErrorCode.TIMEOUT, "timeout");
        });
        var timeoutErr = assertThrows(BdpException.class, () -> hTimeout.controller().suggest(postReq(req)));
        assertEquals(504, timeoutErr.getHttpStatus());
        assertEquals("SCRIPT_AI_TIMEOUT", timeoutErr.getErrorCode());
        verifyNoInteractions(hTimeout.ollamaMock());

        // 3. Concurrency saturation -> 429 SCRIPT_AI_BUSY, no fallback
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        var hBusy = createHarness(temp, true, pb -> {
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            String ok = "{\"script\":\"SELECT 1\",\"summary\":\"ok\"}";
            String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":"
                    + JSON.writeValueAsString(ok) + "}}\n";
            return fakeImmediate(0, wire.getBytes(StandardCharsets.UTF_8));
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> hBusy.controller().suggest(postReq(req)));
            var f2 = pool.submit(() -> hBusy.controller().suggest(postReq(req)));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            var busyErr = assertThrows(BdpException.class, () -> hBusy.controller().suggest(postReq(req)));
            assertEquals(429, busyErr.getHttpStatus());
            assertEquals("SCRIPT_AI_BUSY", busyErr.getErrorCode());
            release.countDown();
            assertTrue(f1.get(5, TimeUnit.SECONDS).isSuccess());
            assertTrue(f2.get(5, TimeUnit.SECONDS).isSuccess());
            verifyNoInteractions(hBusy.ollamaMock());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private static Process fakeImmediate(int exitCode, byte[] stdout) {
        AtomicBoolean alive = new AtomicBoolean(false);
        return new Process() {
            @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            @Override public InputStream getInputStream() { return new ByteArrayInputStream(stdout); }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return exitCode; }
            @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
            @Override public int exitValue() { return exitCode; }
            @Override public void destroy() { alive.set(false); }
            @Override public Process destroyForcibly() { return this; }
            @Override public boolean isAlive() { return alive.get(); }
        };
    }
}
