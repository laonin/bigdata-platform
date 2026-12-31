package com.bdp.feature.ai.cli;

import com.bdp.feature.ai.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LocalCliCoreTest {

    private static final Set<String> ALL_PROVIDERS = Set.of("ollama", "agy", "codex", "codex-cli", "claude", "claude-cli");
    private static final String SECRET = "TOP_SECRET_MARKER_998877";

    // ==================== 1. LocalProviderPolicy ====================

    @Test
    void policyDefaultsToOllamaAndEnforcesAllGates() {
        var ollamaCtx = new LocalProviderPolicy.Context(1L, 1L, "feature", true, false, false, false, ALL_PROVIDERS, ALL_PROVIDERS);
        var d0 = LocalProviderPolicy.select(ollamaCtx, null);
        assertTrue(d0.allowed());
        assertEquals("ollama", d0.provider());

        var d1 = LocalProviderPolicy.select(ollamaCtx, "");
        assertTrue(d1.allowed());
        assertEquals("ollama", d1.provider());

        // CLI rejected when cliEnabled=false
        assertEquals("CLI_DISABLED", LocalProviderPolicy.select(ollamaCtx, "agy").reason());
        assertEquals("CLI_DISABLED", LocalProviderPolicy.select(ollamaCtx, "codex-cli").reason());
        assertEquals("CLI_DISABLED", LocalProviderPolicy.select(ollamaCtx, "claude-cli").reason());

        // CLI rejected when consent=false
        var noConsent = new LocalProviderPolicy.Context(1L, 1L, "sql", true, true, false, true, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("CONSENT_REQUIRED", LocalProviderPolicy.select(noConsent, "agy").reason());

        // CLI rejected when synthetic=false
        var noSynth = new LocalProviderPolicy.Context(1L, 1L, "sql", true, true, true, false, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("SYNTHETIC_REQUIRED", LocalProviderPolicy.select(noSynth, "codex-cli").reason());

        // Cross-environment rejected
        var crossEnv = new LocalProviderPolicy.Context(1L, 2L, "feature", true, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("ENVIRONMENT_INVALID", LocalProviderPolicy.select(crossEnv, "agy").reason());

        // Permission denied / invalid entry / invalid provider / disabled / unhealthy
        var noPerm = new LocalProviderPolicy.Context(1L, 1L, "feature", false, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("PERMISSION_DENIED", LocalProviderPolicy.select(noPerm, "ollama").reason());

        var badEntry = new LocalProviderPolicy.Context(1L, 1L, "admin", true, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("ENTRY_INVALID", LocalProviderPolicy.select(badEntry, "ollama").reason());

        var okCli = new LocalProviderPolicy.Context(7L, 7L, "sql", true, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
        assertEquals("PROVIDER_INVALID", LocalProviderPolicy.select(okCli, "bash").reason());
        assertTrue(LocalProviderPolicy.select(okCli, "agy").allowed());
        assertTrue(LocalProviderPolicy.select(okCli, "codex-cli").allowed());
        assertTrue(LocalProviderPolicy.select(okCli, "claude-cli").allowed());

        var disabledProv = new LocalProviderPolicy.Context(7L, 7L, "sql", true, true, true, true, Set.of("ollama"), ALL_PROVIDERS);
        assertEquals("PROVIDER_DISABLED", LocalProviderPolicy.select(disabledProv, "claude-cli").reason());

        var unhealthyProv = new LocalProviderPolicy.Context(7L, 7L, "sql", true, true, true, true, ALL_PROVIDERS, Set.of("ollama"));
        assertEquals("PROVIDER_UNHEALTHY", LocalProviderPolicy.select(unhealthyProv, "codex-cli").reason());
    }

    // ==================== 2. AgyStream ====================

    @Test
    void agyStreamEncodesSingleNdjsonUserEventAndValidatesTerminalResultOnly() {
        byte[] req = AgyStream.request("hello 世界");
        String line = new String(req, StandardCharsets.UTF_8);
        assertTrue(line.endsWith("\n"));
        assertEquals(1, line.split("\n", -1).length - 1);
        assertTrue(line.contains("\"event\":\"user\"") && line.contains("\"role\":\"user\"") && line.contains("hello 世界"));

        assertThrows(IllegalArgumentException.class, () -> AgyStream.request(null));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.request(""));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.request("測".repeat(12_000)));

        String validStream = "{\"event\":\"init\"}\n{\"event\":\"step_update\",\"step\":1}\n"
                + "{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"SELECT 1\"}}\n";
        String extracted = AgyStream.result(validStream);
        assertTrue(extracted.contains("\"status\":\"SUCCESS\"") && extracted.contains("SELECT 1"));

        // Reject missing init, trailing line after result, duplicate keys, failed status, blank response
        assertThrows(IllegalArgumentException.class, () -> AgyStream.result(
                "{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"ok\"}}\n"));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.result(validStream + "{\"event\":\"step_update\"}\n"));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.result(
                "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"status\":\"SUCCESS\",\"response\":\"ok\"}}\n"));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.result(
                "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"ERROR\",\"response\":\"ok\"}}\n"));
        assertThrows(IllegalArgumentException.class, () -> AgyStream.result(
                "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"\"}}\n"));
    }

    // ==================== 3. LocalCliReply ====================

    @Test
    void localCliReplyParsesValidEnvelopesAndRejectsMalformedTrailingDuplicateAndErrors() {
        var agyOk = LocalCliReply.parse("agy", 0, false,
                "{\"status\":\"SUCCESS\",\"finished_reason\":\"completed\",\"response\":\"{\\\"a\\\":1}\"}");
        assertTrue(agyOk.ok());
        assertEquals("{\"a\":1}", agyOk.text());

        var claudeOk = LocalCliReply.parse("claude-cli", 0, false,
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"SELECT 1\"}");
        assertTrue(claudeOk.ok());
        assertEquals("SELECT 1", claudeOk.text());

        var codexOk = LocalCliReply.parse("codex-cli", 0, false, "{\"script\":\"SELECT 1\",\"summary\":\"ok\"}");
        assertTrue(codexOk.ok());

        // Rejections
        assertEquals("UNSUPPORTED_PROVIDER", LocalCliReply.parse("unknown", 0, false, "ok").reason());
        assertEquals("TIMEOUT", LocalCliReply.parse("agy", 0, true, "{\"status\":\"SUCCESS\",\"response\":\"ok\"}").reason());
        assertEquals("NON_ZERO_EXIT", LocalCliReply.parse("agy", 1, false, "{\"status\":\"SUCCESS\",\"response\":\"ok\"}").reason());
        assertEquals("EMPTY_OUTPUT", LocalCliReply.parse("codex-cli", 0, false, "   ").reason());
        assertEquals("OUTPUT_TOO_LARGE", LocalCliReply.parse("codex-cli", 0, false, "x".repeat(LocalCliReply.MAX_BYTES + 1)).reason());
        assertEquals("TRAILING_JSON", LocalCliReply.parse("agy", 0, false,
                "{\"status\":\"SUCCESS\",\"response\":\"ok\"}{}").reason());
        assertEquals("DUPLICATE_KEY", LocalCliReply.parse("agy", 0, false,
                "{\"status\":\"SUCCESS\",\"response\":\"a\",\"response\":\"b\"}").reason());
        assertEquals("INVALID_FINISHED_REASON", LocalCliReply.parse("agy", 0, false,
                "{\"status\":\"SUCCESS\",\"finished_reason\":\"length\",\"response\":\"ok\"}").reason());
        assertEquals("CLI_ERROR", LocalCliReply.parse("claude", 0, false,
                "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":true,\"result\":\"err\"}").reason());
        assertEquals("INVALID_SUBTYPE", LocalCliReply.parse("claude", 0, false,
                "{\"type\":\"result\",\"subtype\":\"error\",\"is_error\":false,\"result\":\"err\"}").reason());
    }

    // ==================== 4. LocalCliBinaryDiscovery ====================

    @Test
    void binaryDiscoveryRespectsMachineGateAndFindsClaudeInnerNativeExecutable(@TempDir Path temp) throws Exception {
        Path appData = temp.resolve("AppData").resolve("Roaming");
        Path localAppData = temp.resolve("AppData").resolve("Local");
        Path agyExe = localAppData.resolve("agy").resolve("bin").resolve("agy.exe");
        Path claudeInnerExe = appData.resolve("npm").resolve("node_modules").resolve("@anthropic-ai")
                .resolve("claude-code").resolve("node_modules").resolve("@anthropic-ai")
                .resolve("claude-code-win32-x64").resolve("claude.exe");
        // Note: outer npm bin/claude.exe is intentionally MISSING while inner native binary exists!
        Files.createDirectories(agyExe.getParent());
        Files.writeString(agyExe, "stub");
        Files.createDirectories(claudeInnerExe.getParent());
        Files.writeString(claudeInnerExe, "stub");

        Map<String, String> env = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", localAppData.toString(),
                "APPDATA", appData.toString(),
                "PATH", appData.resolve("npm").toString()
        );

        AiProperties props = new AiProperties();
        // Default machine gate is FALSE
        assertFalse(props.getLocalCli().isEnabled());
        var disabledDiscovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);
        assertFalse(disabledDiscovery.detect("agy").available());
        assertFalse(disabledDiscovery.detect("claude-cli").available());
        assertTrue(disabledDiscovery.resolvedExecutables().isEmpty());

        // When gate is enabled, agy + inner claude native exe are discovered safely; codex is not installed
        props.getLocalCli().setEnabled(true);
        var enabledDiscovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);
        var agyInfo = enabledDiscovery.detect("agy");
        var claudeInfo = enabledDiscovery.detect("claude-cli");
        var codexInfo = enabledDiscovery.detect("codex-cli");

        assertTrue(agyInfo.available());
        assertEquals(agyExe.toAbsolutePath().normalize(), agyInfo.executablePath());
        assertTrue(claudeInfo.available());
        assertEquals(claudeInnerExe.toAbsolutePath().normalize(), claudeInfo.executablePath());
        assertFalse(codexInfo.available());
        assertNull(codexInfo.executablePath());
        assertFalse(agyInfo.endpointSummary().contains(temp.toString()), "Host paths must not leak in endpointSummary");
    }

    @Test
    void binaryDiscoveryFindsDesktopCodexHashedSubdirAndClaude3pNestedBinary(@TempDir Path temp) throws Exception {
        Path localAppData = temp.resolve("AppData").resolve("Local");
        Path appData = temp.resolve("AppData").resolve("Roaming");
        Path agyExe = localAppData.resolve("agy").resolve("bin").resolve("agy.exe");
        Path codexOld = localAppData.resolve("OpenAI").resolve("Codex").resolve("bin").resolve("1111aaaa").resolve("codex.exe");
        Path codexNew = localAppData.resolve("OpenAI").resolve("Codex").resolve("bin").resolve("9999ffff").resolve("codex.exe");
        Path claude3p = localAppData.resolve("Claude-3p").resolve("claude-code").resolve("2.1.183").resolve("abc123def").resolve("claude.exe");

        for (Path p : List.of(agyExe, codexOld, codexNew, claude3p)) {
            Files.createDirectories(p.getParent());
            Files.writeString(p, "stub");
        }
        // Make codexNew strictly newer than codexOld so descending sort selects it first
        Files.setLastModifiedTime(codexOld.getParent(), java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L));
        Files.setLastModifiedTime(codexNew.getParent(), java.nio.file.attribute.FileTime.fromMillis(1_800_000_000_000L));

        Map<String, String> env = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", localAppData.toString(),
                "APPDATA", appData.toString(),
                "PATH", ""
        );
        AiProperties props = new AiProperties();
        props.getLocalCli().setEnabled(true);
        var discovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);

        var agyInfo = discovery.detect("agy");
        var codexInfo = discovery.detect("codex-cli");
        var claudeInfo = discovery.detect("claude-cli");

        assertTrue(agyInfo.available());
        assertEquals(agyExe.toAbsolutePath().normalize(), agyInfo.executablePath());
        assertTrue(codexInfo.available());
        assertEquals(codexNew.toAbsolutePath().normalize(), codexInfo.executablePath());
        assertTrue(claudeInfo.available());
        assertEquals(claude3p.toAbsolutePath().normalize(), claudeInfo.executablePath());

        // Sanitized endpointSummary & disclosure must never leak personal or host filesystem paths
        for (var info : discovery.detectAll()) {
            assertFalse(info.endpointSummary().contains(temp.toString()));
            assertFalse(info.disclosure().contains(temp.toString()));
            assertTrue(info.endpointSummary().startsWith("local-cli://"));
        }

        // Read-only host detection check (no external process invoked, no personal path leaked in summaries)
        AiProperties hostProps = new AiProperties();
        hostProps.getLocalCli().setEnabled(true);
        var hostDiscovery = new LocalCliBinaryDiscovery(hostProps);
        String userHome = System.getProperty("user.home", "");
        String userName = System.getProperty("user.name", "");
        var hostDetected = hostDiscovery.detectAll();
        assertEquals(3, hostDetected.size());
        for (var info : hostDetected) {
            assertTrue(info.endpointSummary().startsWith("local-cli://"));
            if (!userHome.isBlank()) {
                assertFalse(info.endpointSummary().contains(userHome), "user.home must not leak in endpointSummary");
                assertFalse(info.disclosure().contains(userHome), "user.home must not leak in disclosure");
            }
            if (!userName.isBlank()) {
                assertFalse(info.endpointSummary().contains(userName), "user.name must not leak in endpointSummary");
            }
            if (info.available()) {
                assertNotNull(info.executablePath());
                assertTrue(Files.isRegularFile(info.executablePath()));
            }
        }
    }

    // ==================== 5. LocalCliTransport (Fake Process) ====================

    @Test
    void transportEnforcesFixedArgvZeroPromptLeakEnvScrubTimeoutKillAndConcurrency(@TempDir Path temp) throws Exception {
        Map<String, Path> exes = Map.of(
                "agy", temp.resolve("agy.exe").toAbsolutePath(),
                "codex-cli", temp.resolve("codex.exe").toAbsolutePath(),
                "claude-cli", temp.resolve("claude.exe").toAbsolutePath()
        );

        // Verify env scrubbing strips BDP secrets, JDBC URLs, master keys, and tokens
        Map<String, String> dirtyHostEnv = new LinkedHashMap<>();
        dirtyHostEnv.put("SystemRoot", "C:\\Windows");
        dirtyHostEnv.put("PATH", "C:\\Windows\\System32");
        dirtyHostEnv.put("BDP_SECURITY_MASTER_KEY", "secret-master-key");
        dirtyHostEnv.put("BDP_MYSQL_PASSWORD", "secret-db-pass");
        dirtyHostEnv.put("SPRING_DATASOURCE_JDBC_URL", "jdbc:mysql://secret");
        dirtyHostEnv.put("OPENAI_API_KEY", "sk-secret");
        dirtyHostEnv.put("AUTH_TOKEN", "tok-secret");
        Map<String, String> scrubbed = LocalCliTransport.safeRuntimeEnv(dirtyHostEnv);
        assertEquals("C:\\Windows", scrubbed.get("SystemRoot"));
        assertFalse(scrubbed.containsKey("BDP_SECURITY_MASTER_KEY"));
        assertFalse(scrubbed.containsKey("BDP_MYSQL_PASSWORD"));
        assertFalse(scrubbed.containsKey("SPRING_DATASOURCE_JDBC_URL"));
        assertFalse(scrubbed.containsKey("OPENAI_API_KEY"));
        assertFalse(scrubbed.containsKey("AUTH_TOKEN"));

        // Direct sensitive env key injection rejected by constructor
        assertThrows(IllegalArgumentException.class, () ->
                new LocalCliTransport(exes, Map.of("BDP_SECRET", "1")));

        // 1. agy command flags, NDJSON stdin, zero argv prompt leak, empty scratch dir cleaned
        AtomicReference<List<String>> capturedCmd = new AtomicReference<>();
        AtomicReference<Path> capturedDir = new AtomicReference<>();
        AtomicReference<Map<String, String>> capturedEnv = new AtomicReference<>();
        AtomicReference<FakeProcess> capturedProc = new AtomicReference<>();

        String agyWire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"OK_AGY\"}}\n";
        LocalCliTransport transport = new LocalCliTransport(exes, scrubbed, Duration.ofSeconds(2), pb -> {
            capturedCmd.set(List.copyOf(pb.command()));
            capturedDir.set(pb.directory().toPath());
            capturedEnv.set(Map.copyOf(pb.environment()));
            assertEquals(ProcessBuilder.Redirect.DISCARD, pb.redirectError());
            assertTrue(Files.isDirectory(pb.directory().toPath()));
            FakeProcess fp = FakeProcess.immediate(0, agyWire.getBytes(StandardCharsets.UTF_8));
            capturedProc.set(fp);
            return fp;
        }, 2, "gemini-4-neon-medium");

        var rAgy = transport.execute("agy", SECRET);
        assertEquals(0, rAgy.exit());
        assertTrue(capturedCmd.get().containsAll(List.of(
                "--no-server", "--sandbox", "--mode", "plan", "--disable-slash-commands",
                "--input-format", "stream-json", "--output-format", "stream-json", "--print=")));
        for (String arg : capturedCmd.get()) {
            assertFalse(arg.contains(SECRET), "Prompt must NEVER appear in argv");
        }
        assertEquals(new String(AgyStream.request(SECRET), StandardCharsets.UTF_8), capturedProc.get().stdinAsUtf8());
        assertTrue(capturedProc.get().stdinClosed());
        assertEquals(scrubbed, capturedEnv.get());
        assertFalse(Files.exists(capturedDir.get()), "Scratch working dir must be deleted after execution");

        // 2. codex-cli uses exec -s read-only -C <workDir> --output-last-message <file> -
        LocalCliTransport codexTransport = new LocalCliTransport(exes, scrubbed, Duration.ofSeconds(2), pb -> {
            capturedCmd.set(List.copyOf(pb.command()));
            capturedDir.set(pb.directory().toPath());
            Files.writeString(pb.directory().toPath().resolve("last-message.txt"),
                    "{\"script\":\"SELECT 1\",\"summary\":\"ok\"}", StandardCharsets.UTF_8);
            FakeProcess fp = FakeProcess.immediate(0, "IGNORED_STDOUT".getBytes(StandardCharsets.UTF_8));
            capturedProc.set(fp);
            return fp;
        });
        var rCodex = codexTransport.execute("codex-cli", "draft sql");
        assertEquals("{\"script\":\"SELECT 1\",\"summary\":\"ok\"}", rCodex.stdout());
        assertTrue(capturedCmd.get().containsAll(List.of("exec", "-s", "read-only", "-C", "-")));
        assertEquals("draft sql", capturedProc.get().stdinAsUtf8());
        assertFalse(Files.exists(capturedDir.get()));

        // 3. claude-cli uses print-only stdin mode with --tools ""
        LocalCliTransport claudeTransport = new LocalCliTransport(exes, scrubbed, Duration.ofSeconds(2), pb -> {
            capturedCmd.set(List.copyOf(pb.command()));
            capturedDir.set(pb.directory().toPath());
            return FakeProcess.immediate(0,
                    "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"OK_CLAUDE\"}".getBytes(StandardCharsets.UTF_8));
        });
        var rClaude = claudeTransport.execute("claude-cli", "hello claude");
        assertTrue(rClaude.stdout().contains("OK_CLAUDE"));
        assertTrue(capturedCmd.get().containsAll(List.of("-p", "--output-format", "json", "--tools", "")));
        assertFalse(Files.exists(capturedDir.get()));

        // 4. Timeout destroys hanging process and cleans temp dir
        LocalCliTransport timeoutTransport = new LocalCliTransport(exes, scrubbed, Duration.ofMillis(120), pb -> {
            capturedDir.set(pb.directory().toPath());
            FakeProcess fp = FakeProcess.hanging();
            capturedProc.set(fp);
            return fp;
        });
        var timeoutEx = assertThrows(LocalCliTransport.TransportException.class,
                () -> timeoutTransport.execute("agy", "slow"));
        assertEquals(LocalCliTransport.ErrorCode.TIMEOUT, timeoutEx.errorCode());
        assertTrue(capturedProc.get().destroyed());
        assertFalse(Files.exists(capturedDir.get()));

        // 5. Trailing JSON rejected without leaking secret
        LocalCliTransport trailingTransport = new LocalCliTransport(exes, scrubbed, Duration.ofSeconds(2),
                pb -> FakeProcess.immediate(0, ("{\"ok\":true}{}" + SECRET).getBytes(StandardCharsets.UTF_8)));
        var trailingEx = assertThrows(LocalCliTransport.TransportException.class,
                () -> trailingTransport.execute("claude-cli", SECRET));
        assertEquals(LocalCliTransport.ErrorCode.INVALID_OUTPUT, trailingEx.errorCode());
        assertFalse(trailingEx.getMessage().contains(SECRET));

        // 6. Concurrency semaphore rejects overflow immediately with BUSY
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        LocalCliTransport boundedTransport = new LocalCliTransport(exes, scrubbed, Duration.ofSeconds(5), pb -> {
            entered.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            return FakeProcess.immediate(0, agyWire.getBytes(StandardCharsets.UTF_8));
        }, 1, "gemini-4-neon-medium");

        var pool = Executors.newSingleThreadExecutor();
        try {
            var first = pool.submit(() -> boundedTransport.execute("agy", "first"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var busyEx = assertThrows(LocalCliTransport.TransportException.class,
                    () -> boundedTransport.execute("agy", "second"));
            assertEquals(LocalCliTransport.ErrorCode.BUSY, busyEx.errorCode());
            release.countDown();
            assertEquals(0, first.get(5, TimeUnit.SECONDS).exit());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    // ==================== 6. AssistantRoute + AssistantCliPort CrossReview ====================

    @Test
    void assistantRouteAndCliPortNeverFallbackAndPreserveInterrupts() {
        for (String entry : List.of("feature", "sql")) {
            for (String provider : List.of("agy", "codex-cli", "claude-cli")) {
                AtomicInteger nativeCalls = new AtomicInteger();
                AtomicInteger cliCalls = new AtomicInteger();
                AssistantRoute route = new AssistantRoute(
                        (p, e, pr) -> { nativeCalls.incrementAndGet(); return "native"; },
                        AssistantCliPort.of((p, pr) -> {
                            cliCalls.incrementAndGet();
                            return switch (p) {
                                case "agy" -> new LocalCliTransport.Result(0, false, "{\"status\":\"SUCCESS\",\"response\":\"ok-agy\"}");
                                case "claude" -> new LocalCliTransport.Result(0, false, "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"ok-claude\"}");
                                default -> new LocalCliTransport.Result(0, false, "ok-codex");
                            };
                        })
                );
                var ctx = new LocalProviderPolicy.Context(1L, 1L, entry, true, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
                var ok = route.dispatch(ctx, provider, "synthetic prompt");
                assertTrue(ok.ok());
                assertEquals(provider, ok.provider());
                assertEquals(1, cliCalls.get());
                assertEquals(0, nativeCalls.get());
            }
        }

        // Failure on CLI must NEVER fallback to nativePort or leak SECRET
        AtomicInteger nativeFallback = new AtomicInteger();
        AtomicInteger cliFails = new AtomicInteger();
        AssistantRoute failingRoute = new AssistantRoute(
                (p, e, pr) -> { nativeFallback.incrementAndGet(); return "should-never-run"; },
                AssistantCliPort.of((p, pr) -> {
                    cliFails.incrementAndGet();
                    throw new LocalCliTransport.TransportException(LocalCliTransport.ErrorCode.TIMEOUT, "boom " + SECRET);
                })
        );
        var ctx = new LocalProviderPolicy.Context(1L, 1L, "sql", true, true, true, true, ALL_PROVIDERS, ALL_PROVIDERS);
        var failOut = failingRoute.dispatch(ctx, "agy", SECRET);
        assertFalse(failOut.ok());
        assertEquals("CLI_TIMEOUT", failOut.code());
        assertEquals(1, cliFails.get());
        assertEquals(0, nativeFallback.get());
        assertFalse(failOut.candidate().contains(SECRET));
        assertFalse(failOut.code().contains(SECRET));

        // InterruptedException preserves thread interrupt flag and never falls back
        AssistantRoute interruptingRoute = new AssistantRoute(
                (p, e, pr) -> { nativeFallback.incrementAndGet(); return "should-never-run"; },
                AssistantCliPort.of((p, pr) -> { throw new InterruptedException(SECRET); })
        );
        var intOut = interruptingRoute.dispatch(ctx, "claude-cli", SECRET);
        try {
            assertTrue(Thread.interrupted(), "Interrupt flag must be preserved");
            assertFalse(intOut.ok());
            assertEquals("INTERRUPTED", intOut.code());
            assertEquals(0, nativeFallback.get());
        } finally {
            Thread.interrupted();
        }
    }

    // ==================== 7. Fast CLI Model Discovery, Validation & Argv Routing ====================

    @Test
    void fastModelValidationDiscoveryAndTransportArgvRouting(@TempDir Path temp) throws Exception {
        // Strict token validation (allowlist regex + never starts with '-')
        assertTrue(LocalCliBinaryDiscovery.isValidCliModelToken("gemini-4-neon-low"));
        assertTrue(LocalCliBinaryDiscovery.isValidCliModelToken("gpt-5.1-codex-mini"));
        assertTrue(LocalCliBinaryDiscovery.isValidCliModelToken("o4-mini"));
        assertTrue(LocalCliBinaryDiscovery.isValidCliModelToken("haiku"));
        assertTrue(LocalCliBinaryDiscovery.isValidCliModelToken("a".repeat(64)));

        for (String bad : List.of("", "   ", "-", "-m", "--model", "--sandbox=false",
                "haiku;id", "o4 mini", "a/b", "a:b", "a".repeat(65))) {
            assertFalse(LocalCliBinaryDiscovery.isValidCliModelToken(bad), "Should reject: " + bad);
        }
        assertFalse(LocalCliBinaryDiscovery.isValidCliModelToken(null));

        // Fast-first supported models discovery + custom configured default appended without duplicates
        AiProperties props = new AiProperties();
        props.getLocalCli().setEnabled(true);
        var discovery = new LocalCliBinaryDiscovery(props, true, k -> "", Files::isRegularFile);
        assertEquals(
                List.of("gemini-4-neon-low", "gemini-helium-low", "gemini-4-hydrogen-low", "claude-sonnet-5-5-low", "gemini-4-neon-medium"),
                discovery.supportedModelsFor("agy"));
        assertEquals(List.of("codex-cli", "gpt-5.1-codex-mini", "o4-mini"), discovery.supportedModelsFor("codex-cli"));
        assertEquals(List.of("haiku", "sonnet", "claude-cli"), discovery.supportedModelsFor("claude-cli"));
        assertEquals(discovery.supportedModelsFor("agy"), discovery.detect("agy").models());

        props.getLocalCli().setAgyModel("gemini-custom-fast");
        assertEquals(
                List.of("gemini-4-neon-low", "gemini-helium-low", "gemini-4-hydrogen-low", "claude-sonnet-5-5-low",
                        "gemini-4-neon-medium", "gemini-custom-fast"),
                discovery.supportedModelsFor("agy"));

        // Transport argv routing for explicit fast models & default omission
        Map<String, Path> exes = Map.of(
                "agy", temp.resolve("agy.exe").toAbsolutePath(),
                "codex-cli", temp.resolve("codex.exe").toAbsolutePath(),
                "claude-cli", temp.resolve("claude.exe").toAbsolutePath()
        );
        Map<String, String> env = Map.of("SystemRoot", "C:\\Windows");
        AtomicReference<List<String>> capturedCmd = new AtomicReference<>();
        AtomicInteger starts = new AtomicInteger();

        LocalCliTransport transport = new LocalCliTransport(exes, env, Duration.ofSeconds(2), pb -> {
            starts.incrementAndGet();
            List<String> cmd = List.copyOf(pb.command());
            capturedCmd.set(cmd);
            if (cmd.contains("--print=")) {
                String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"OK\"}}\n";
                return FakeProcess.immediate(0, wire.getBytes(StandardCharsets.UTF_8));
            }
            if (cmd.contains("exec")) {
                Files.writeString(pb.directory().toPath().resolve("last-message.txt"), "OK_CODEX", StandardCharsets.UTF_8);
                return FakeProcess.immediate(0, new byte[0]);
            }
            return FakeProcess.immediate(0,
                    "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"OK_CLAUDE\"}".getBytes(StandardCharsets.UTF_8));
        }, 2, "gemini-4-neon-medium");

        // Flag-injection rejected BEFORE starting subprocess
        for (String bad : List.of("--evil", "-m", "haiku;whoami", "model with space")) {
            assertThrows(IllegalArgumentException.class, () -> transport.execute("agy", "hi", bad));
            assertThrows(IllegalArgumentException.class, () -> transport.execute("codex-cli", "hi", bad));
            assertThrows(IllegalArgumentException.class, () -> transport.execute("claude-cli", "hi", bad));
        }
        assertEquals(0, starts.get());

        // agy explicit fast model overrides default
        transport.execute("agy", "hi", "gemini-4-neon-low");
        int agyModelIdx = capturedCmd.get().indexOf("--model");
        assertTrue(agyModelIdx > 0);
        assertEquals("gemini-4-neon-low", capturedCmd.get().get(agyModelIdx + 1));

        // codex explicit fast model includes -m before --output-last-message; "codex-cli" omits -m
        transport.execute("codex-cli", "hi", "o4-mini");
        int codexMIdx = capturedCmd.get().indexOf("-m");
        int codexOutIdx = capturedCmd.get().indexOf("--output-last-message");
        assertTrue(codexMIdx > 0 && codexMIdx < codexOutIdx);
        assertEquals("o4-mini", capturedCmd.get().get(codexMIdx + 1));

        transport.execute("codex-cli", "hi", "codex-cli");
        assertFalse(capturedCmd.get().contains("-m"));

        // claude explicit fast model appends --model; "claude-cli" omits --model
        transport.execute("claude-cli", "hi", "haiku");
        int claudeModelIdx = capturedCmd.get().indexOf("--model");
        assertTrue(claudeModelIdx > 0);
        assertEquals("haiku", capturedCmd.get().get(claudeModelIdx + 1));

        transport.execute("claude-cli", "hi", "claude-cli");
        assertFalse(capturedCmd.get().contains("--model"));

        // LocalCliAssistantExecutor rejects invalid model token with MODEL_INVALID and routes valid fast model
        Path agyExe = temp.resolve("AppData").resolve("Local").resolve("agy").resolve("bin").resolve("agy.exe");
        Files.createDirectories(agyExe.getParent());
        Files.writeString(agyExe, "stub");
        Map<String, String> envMap = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", temp.resolve("AppData").resolve("Local").toString(),
                "APPDATA", temp.resolve("AppData").resolve("Roaming").toString()
        );
        AiProperties execProps = new AiProperties();
        execProps.getLocalCli().setEnabled(true);
        var execDiscovery = new LocalCliBinaryDiscovery(execProps, true, envMap::get, Files::isRegularFile);
        AtomicInteger execStarts = new AtomicInteger();
        var executor = new LocalCliAssistantExecutor(execProps, execDiscovery, pb -> {
            execStarts.incrementAndGet();
            capturedCmd.set(List.copyOf(pb.command()));
            String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\"OK_EXEC\"}}\n";
            return FakeProcess.immediate(0, wire.getBytes(StandardCharsets.UTF_8));
        }, env);

        var invalidOut = executor.executeCli(1L, 1L, "sql", "agy", "--bad-flag", true, true, true, "hi");
        assertFalse(invalidOut.ok());
        assertEquals("MODEL_INVALID", invalidOut.code());
        assertEquals(0, execStarts.get());

        var validOut = executor.executeCli(1L, 1L, "sql", "agy", "gemini-helium-low", true, true, true, "hi");
        assertTrue(validOut.ok());
        assertEquals("OK_EXEC", validOut.candidate());
        int execIdx = capturedCmd.get().indexOf("--model");
        assertEquals("gemini-helium-low", capturedCmd.get().get(execIdx + 1));
    }

    private static final class FakeProcess extends Process {
        private final int exitCode;
        private final CountDownLatch done;
        private final AtomicBoolean destroyed = new AtomicBoolean(false);
        private final AtomicBoolean stdinClosed = new AtomicBoolean(false);
        private final ByteArrayOutputStream stdinCapture = new ByteArrayOutputStream();
        private final InputStream stdout;

        private FakeProcess(int exitCode, boolean immediate, InputStream stdout) {
            this.exitCode = exitCode;
            this.done = new CountDownLatch(immediate ? 0 : 1);
            this.stdout = stdout;
        }

        static FakeProcess immediate(int exitCode, byte[] stdoutBytes) {
            return new FakeProcess(exitCode, true, new ByteArrayInputStream(stdoutBytes));
        }

        static FakeProcess hanging() {
            InputStream blockingStdout = new InputStream() {
                @Override
                public int read() {
                    try { Thread.sleep(60_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return -1;
                }
            };
            return new FakeProcess(0, false, blockingStdout);
        }

        String stdinAsUtf8() { return stdinCapture.toString(StandardCharsets.UTF_8); }
        boolean stdinClosed() { return stdinClosed.get(); }
        boolean destroyed() { return destroyed.get(); }

        @Override public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override public void write(int b) { stdinCapture.write(b); }
                @Override public void write(byte[] b, int off, int len) { stdinCapture.write(b, off, len); }
                @Override public void close() { stdinClosed.set(true); }
            };
        }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() throws InterruptedException { done.await(); return exitCode; }
        @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException { return done.await(timeout, unit); }
        @Override public int exitValue() {
            if (done.getCount() > 0) throw new IllegalThreadStateException("still running");
            return exitCode;
        }
        @Override public void destroy() { destroyed.set(true); done.countDown(); }
        @Override public Process destroyForcibly() { destroy(); return this; }
        @Override public boolean isAlive() { return done.getCount() > 0; }
    }
}
