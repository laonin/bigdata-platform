package com.bdp.feature.ai.cli;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDialogueTurnRequest;
import com.bdp.feature.ai.dto.AiModelConfigUpdateRequest;
import com.bdp.feature.ai.provider.DisabledFeatureLlmProvider;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.ai.provider.FeatureLlmProviderRouter;
import com.bdp.feature.ai.provider.LlmInvocationException;
import com.bdp.feature.ai.provider.LocalCliFeatureLlmProvider;
import com.bdp.feature.ai.service.AiFeatureDialogueService;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.entity.BdpFeatureAiSessionEntity;
import com.bdp.feature.knowledge.service.FeatureKnowledgeService;
import com.bdp.feature.repository.BdpFeatureAiSessionRepository;
import com.bdp.feature.repository.BdpFeatureAiTurnRepository;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.service.CrossSourceMetadataRetriever;
import com.bdp.feature.service.FeatureActorContext;
import com.bdp.feature.service.FeatureEnvironmentSupport;
import com.bdp.feature.service.FeatureOnboardingService;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.bdp.feature.service.FeatureSinkResolver;
import com.bdp.datasource.service.DatasourceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FeatureLlmProviderRouterCliTest {

    @AfterEach
    void tearDown() {
        EnvironmentContextHolder.clear();
    }

    @Test
    void routerClassifiesAllCliProvidersAsMayLeaveAndRespectsMachineGate(@TempDir Path temp) throws Exception {
        Path agyExe = temp.resolve("AppData").resolve("Local").resolve("agy").resolve("bin").resolve("agy.exe");
        Files.createDirectories(agyExe.getParent());
        Files.writeString(agyExe, "stub");

        AiProperties props = new AiProperties();
        Map<String, String> env = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", temp.resolve("AppData").resolve("Local").toString(),
                "APPDATA", temp.resolve("AppData").resolve("Roaming").toString()
        );
        var discovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);
        var mapper = new ObjectMapper();
        AtomicInteger cliStarts = new AtomicInteger();
        var executor = new LocalCliAssistantExecutor(props, discovery, pb -> {
            cliStarts.incrementAndGet();
            String json = "{\"action\":\"CLARIFY\",\"assistantReply\":\"ok\",\"clarificationQuestions\":[],\"unsupportedConstraints\":[],\"intent\":null}";
            String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":"
                    + mapper.writeValueAsString(json) + "}}\n";
            return fakeImmediateProcess(0, wire.getBytes(StandardCharsets.UTF_8));
        }, Map.of("SystemRoot", "C:\\Windows"));

        var agy = new LocalCliFeatureLlmProvider("agy", executor, mapper);
        var codex = new LocalCliFeatureLlmProvider("codex-cli", executor, mapper);
        var claude = new LocalCliFeatureLlmProvider("claude-cli", executor, mapper);
        var disabled = new DisabledFeatureLlmProvider();
        var router = new FeatureLlmProviderRouter(props, List.of(disabled, agy, codex, claude));

        // 1. Default machine gate OFF -> CLI providers hidden from availableProviderIds & fail closed on chatStructured
        assertEquals(List.of("disabled"), router.availableProviderIds());
        for (String cliId : List.of("agy", "codex-cli", "claude-cli")) {
            var snap = new AiRuntimeConfigService.EffectiveAiConfig(
                    1L, "default", "RUNTIME_OVERRIDE", 2L, "admin", "now", cliId, null, null);
            assertEquals(FeatureLlmProviderRouter.Destination.MAY_LEAVE, router.destination(snap));
            assertFalse(router.providerById(cliId).isLocalOnly());
            var status = router.providerById(cliId).checkStatus();
            assertFalse(status.enabled());
            assertFalse(status.localOnly());
            var ex = assertThrows(LlmInvocationException.class, () ->
                    router.bindSnapshot(snap).chatStructured(List.of(new FeatureLlmProvider.LlmMessage("user", "hi")), Map.of()));
            assertEquals(503, ex.getHttpStatus());
        }
        assertEquals(0, cliStarts.get());

        // 2. Enable machine gate -> agy is detected & usable, codex/claude unavailable, still MAY_LEAVE
        props.getLocalCli().setEnabled(true);
        assertTrue(router.availableProviderIds().containsAll(List.of("agy", "codex-cli", "claude-cli")));
        var agySnap = new AiRuntimeConfigService.EffectiveAiConfig(
                1L, "default", "RUNTIME_OVERRIDE", 3L, "admin", "now", "agy", null, null);
        var probe = router.probeStatusAndAllUsableModels(agySnap);
        assertTrue(probe.status().enabled());
        assertTrue(probe.status().reachable());
        assertTrue(probe.status().modelAvailable());
        assertFalse(probe.status().localOnly());
        assertTrue(probe.status().message().contains("cloud-hosted"));
        assertEquals(5, probe.discoveredModels().size());
        assertTrue(probe.discoveredModels().stream().allMatch(m -> "agy".equals(m.getProviderId())));
        assertEquals("gemini-4-neon-low", probe.discoveredModels().get(0).getName());
        assertEquals(1, probe.discoveredModels().stream().filter(m -> m.isActive()).count());
        assertEquals("gemini-4-neon-medium",
                probe.discoveredModels().stream().filter(m -> m.isActive()).findFirst().orElseThrow().getName());

        EnvironmentContextHolder.set(new EnvironmentContext(1L, "default", true));
        var res = router.bindSnapshot(agySnap).chatStructured(
                List.of(new FeatureLlmProvider.LlmMessage("user", "draft feature")), Map.of("type", "object"));
        assertEquals("agy", res.providerId());
        assertEquals("gemini-4-neon-medium", res.modelName());
        assertTrue(res.rawJsonContent().contains("\"action\":\"CLARIFY\""));
        assertEquals(1, cliStarts.get());
    }

    @Test
    void dialogueServiceRejectsMissingAndStaleConsentWith412BeforeCliInvocation(@TempDir Path temp) throws Exception {
        Path agyExe = temp.resolve("AppData").resolve("Local").resolve("agy").resolve("bin").resolve("agy.exe");
        Files.createDirectories(agyExe.getParent());
        Files.writeString(agyExe, "stub");

        AiProperties props = new AiProperties();
        props.getLocalCli().setEnabled(true);
        Map<String, String> envMap = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", temp.resolve("AppData").resolve("Local").toString(),
                "APPDATA", temp.resolve("AppData").resolve("Roaming").toString()
        );
        var discovery = new LocalCliBinaryDiscovery(props, true, envMap::get, Files::isRegularFile);
        var mapper = new ObjectMapper();
        AtomicInteger cliStarts = new AtomicInteger();
        var executor = new LocalCliAssistantExecutor(props, discovery, pb -> {
            cliStarts.incrementAndGet();
            String badReply = "NOT_JSON_OUTPUT";
            String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":\""
                    + badReply + "\"}}\n";
            return fakeImmediateProcess(0, wire.getBytes(StandardCharsets.UTF_8));
        }, Map.of("SystemRoot", "C:\\Windows"));

        var agy = new LocalCliFeatureLlmProvider("agy", executor, mapper);
        var runtimeConfig = mock(AiRuntimeConfigService.class);
        var cfg = new AiRuntimeConfigService.EffectiveAiConfig(
                5L, "staging", "RUNTIME_OVERRIDE", 7L, "admin", "now", "agy", null, null);
        when(runtimeConfig.resolveEffectiveConfig()).thenReturn(cfg);

        var router = new FeatureLlmProviderRouter(props, runtimeConfig, List.of(agy));
        var skillRegistry = mock(FeatureDevSkillRegistry.class);
        when(skillRegistry.getActiveSkill()).thenReturn(new FeatureDevSkillRegistry.SkillDefinition(
                "bdp-skill", "1.2", "1.2", "sha", "desc",
                List.of("SUM", "MAX"), List.of("ROLLING"), List.of("WITHDRAW"), List.of("USD"),
                "System prompt", Map.of("type", "object")));
        var metadataRetriever = mock(CrossSourceMetadataRetriever.class);
        when(metadataRetriever.retrieve(any(), any(), any())).thenReturn(new CrossSourceMetadataContext());
        var knowledge = mock(FeatureKnowledgeService.class);
        when(knowledge.tryAnswerKnowledgeQuestion(any(), any())).thenReturn(Optional.empty());
        when(knowledge.buildCompactPromptCatalog(anyInt())).thenReturn(List.of());

        var sessionEntity = new BdpFeatureAiSessionEntity();
        sessionEntity.setSessionId("ai-cli-session-1");
        sessionEntity.setEnvironmentId(5L);
        sessionEntity.setOwnerKey("user:1");
        sessionEntity.setClaimedUserId(1L);
        sessionEntity.setStatus("ACTIVE");
        sessionEntity.setTurnCount(0);
        sessionEntity.setOptVersion(1L);

        var sessionRepo = mock(BdpFeatureAiSessionRepository.class);
        when(sessionRepo.findById("ai-cli-session-1")).thenReturn(Optional.of(sessionEntity));
        var turnRepo = mock(BdpFeatureAiTurnRepository.class);
        when(turnRepo.findBySessionIdOrderByTurnIndexAsc("ai-cli-session-1")).thenReturn(List.of());
        var tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        var envSupport = mock(FeatureEnvironmentSupport.class);
        when(envSupport.id()).thenReturn(5L);
        var actor = mock(FeatureActorContext.class);
        when(actor.currentUserId()).thenReturn(1L);

        var dialogue = new AiFeatureDialogueService(
                props, runtimeConfig, skillRegistry, router, metadataRetriever,
                mock(com.bdp.feature.ai.service.StructuredIntentValidator.class),
                mock(FeatureScriptGeneratorService.class),
                mock(FeatureOnboardingService.class),
                knowledge, sessionRepo, turnRepo, mock(BdpFeatureDraftRepository.class),
                tx, mapper, envSupport, mock(FeatureSinkResolver.class), actor, mock(DatasourceService.class));
        dialogue.setCliExecutor(executor);

        EnvironmentContextHolder.set(new EnvironmentContext(5L, "staging", false));

        // 1. Missing consent -> 412 AI_MODEL_CONFIRMATION_REQUIRED (0 CLI calls)
        AiDialogueTurnRequest noConsentReq = new AiDialogueTurnRequest();
        noConsentReq.setMessage("建立自訂聚合特徵");
        noConsentReq.setExpectedTurnCount(0);
        var ex1 = assertThrows(BdpException.class, () -> dialogue.sendTurn("user:1", "ai-cli-session-1", noConsentReq));
        assertEquals(412, ex1.getHttpStatus());
        assertEquals("AI_MODEL_CONFIRMATION_REQUIRED", ex1.getErrorCode());
        assertEquals(0, cliStarts.get());

        // 2. Stale consent (wrong provider / model / destination / env / optVersion / turn) -> 412 AI_MODEL_ROUTE_CHANGED
        List<AiDialogueTurnRequest.ModelConsent> staleCases = List.of(
                new AiDialogueTurnRequest.ModelConsent(true, 5L, 7L, "ollama", "gemini-4-neon-medium", "MAY_LEAVE", "ai-cli-session-1", 0, null, null, null),
                new AiDialogueTurnRequest.ModelConsent(true, 5L, 7L, "agy", "other-model", "MAY_LEAVE", "ai-cli-session-1", 0, null, null, null),
                new AiDialogueTurnRequest.ModelConsent(true, 5L, 7L, "agy", "gemini-4-neon-medium", "LOOPBACK", "ai-cli-session-1", 0, null, null, null),
                new AiDialogueTurnRequest.ModelConsent(true, 99L, 7L, "agy", "gemini-4-neon-medium", "MAY_LEAVE", "ai-cli-session-1", 0, null, null, null),
                new AiDialogueTurnRequest.ModelConsent(true, 5L, 6L, "agy", "gemini-4-neon-medium", "MAY_LEAVE", "ai-cli-session-1", 0, null, null, null),
                new AiDialogueTurnRequest.ModelConsent(true, 5L, 7L, "agy", "gemini-4-neon-medium", "MAY_LEAVE", "ai-cli-session-1", 1, null, null, null)
        );
        for (var stale : staleCases) {
            AiDialogueTurnRequest req = new AiDialogueTurnRequest();
            req.setMessage("建立自訂聚合特徵");
            req.setExpectedTurnCount(0);
            req.setModelConsent(stale);
            var ex = assertThrows(BdpException.class, () -> dialogue.sendTurn("user:1", "ai-cli-session-1", req));
            assertEquals(412, ex.getHttpStatus());
            assertEquals("AI_MODEL_ROUTE_CHANGED", ex.getErrorCode());
        }
        assertEquals(0, cliStarts.get());

        // 3. Valid bound consent -> dispatches to CLI once (fails with 502 due to non-JSON stub, proving dispatch!)
        AiDialogueTurnRequest validReq = new AiDialogueTurnRequest();
        validReq.setMessage("建立自訂聚合特徵");
        validReq.setExpectedTurnCount(0);
        validReq.setModelConsent(new AiDialogueTurnRequest.ModelConsent(
                true, 5L, 7L, "agy", "gemini-4-neon-medium", "MAY_LEAVE", "ai-cli-session-1", 0, null, null, null));
        var dispatchEx = assertThrows(LlmInvocationException.class,
                () -> dialogue.sendTurn("user:1", "ai-cli-session-1", validReq));
        assertEquals(502, dispatchEx.getHttpStatus());
        assertEquals(1, cliStarts.get());
    }

    @Test
    void routerPinsPerEnvironmentFastCliModelsAndPersistsValidatedCliModelOverrides(@TempDir Path temp) throws Exception {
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
        props.getLocalCli().setEnabled(true);
        Map<String, String> env = Map.of(
                "USERPROFILE", temp.toString(),
                "LOCALAPPDATA", localAppData.toString(),
                "APPDATA", appData.toString()
        );
        var discovery = new LocalCliBinaryDiscovery(props, true, env::get, Files::isRegularFile);
        var mapper = new ObjectMapper();
        AtomicReference<List<String>> lastCmd = new AtomicReference<>();
        String json = "{\"action\":\"CLARIFY\",\"assistantReply\":\"ok\",\"clarificationQuestions\":[],\"unsupportedConstraints\":[],\"intent\":null}";
        var executor = new LocalCliAssistantExecutor(props, discovery, pb -> {
            List<String> cmd = List.copyOf(pb.command());
            lastCmd.set(cmd);
            if (cmd.contains("--print=")) {
                String wire = "{\"event\":\"init\"}\n{\"event\":\"result\",\"result\":{\"status\":\"SUCCESS\",\"response\":"
                        + mapper.writeValueAsString(json) + "}}\n";
                return fakeImmediateProcess(0, wire.getBytes(StandardCharsets.UTF_8));
            }
            if (cmd.contains("exec")) {
                Files.writeString(pb.directory().toPath().resolve("last-message.txt"), json, StandardCharsets.UTF_8);
                return fakeImmediateProcess(0, new byte[0]);
            }
            String claude = "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":"
                    + mapper.writeValueAsString(json) + "}";
            return fakeImmediateProcess(0, claude.getBytes(StandardCharsets.UTF_8));
        }, Map.of("SystemRoot", "C:\\Windows"));

        var agy = new LocalCliFeatureLlmProvider("agy", executor, mapper);
        var codex = new LocalCliFeatureLlmProvider("codex-cli", executor, mapper);
        var claude = new LocalCliFeatureLlmProvider("claude-cli", executor, mapper);
        var router = new FeatureLlmProviderRouter(props, List.of(agy, codex, claude));

        var fastSettings = new AiRuntimeConfigService.LocalCliSettings("gemini-4-neon-low", "o4-mini", "haiku");
        EnvironmentContextHolder.set(new EnvironmentContext(2L, "staging", false));

        // 1. agy pinned to gemini-4-neon-low
        var agySnap = new AiRuntimeConfigService.EffectiveAiConfig(
                2L, "staging", "RUNTIME_OVERRIDE", 4L, "admin", "now", "agy", null, null, fastSettings);
        var agyProbe = router.probeStatusAndAllUsableModels(agySnap);
        assertEquals("gemini-4-neon-low", agyProbe.status().modelName());
        assertEquals(1, agyProbe.discoveredModels().stream().filter(m -> m.isActive()).count());
        assertEquals("gemini-4-neon-low",
                agyProbe.discoveredModels().stream().filter(m -> m.isActive()).findFirst().orElseThrow().getName());
        assertEquals(11, agyProbe.discoveredModels().size()); // 5 agy + 3 codex + 3 claude
        var agyBound = router.bindSnapshot(agySnap);
        assertEquals("gemini-4-neon-low", agyBound.modelName());
        var agyRes = agyBound.chatStructured(List.of(new FeatureLlmProvider.LlmMessage("user", "hi")), Map.of());
        assertEquals("gemini-4-neon-low", agyRes.modelName());
        assertEquals("gemini-4-neon-low", lastCmd.get().get(lastCmd.get().indexOf("--model") + 1));

        // 2. codex-cli pinned to o4-mini
        var codexSnap = new AiRuntimeConfigService.EffectiveAiConfig(
                2L, "staging", "RUNTIME_OVERRIDE", 5L, "admin", "now", "codex-cli", null, null, fastSettings);
        assertEquals("o4-mini", router.probeCandidate(codexSnap).status().modelName());
        var codexRes = router.bindSnapshot(codexSnap)
                .chatStructured(List.of(new FeatureLlmProvider.LlmMessage("user", "hi")), Map.of());
        assertEquals("o4-mini", codexRes.modelName());
        assertEquals("o4-mini", lastCmd.get().get(lastCmd.get().indexOf("-m") + 1));

        // 3. claude-cli pinned to haiku
        var claudeSnap = new AiRuntimeConfigService.EffectiveAiConfig(
                2L, "staging", "RUNTIME_OVERRIDE", 6L, "admin", "now", "claude-cli", null, null, fastSettings);
        assertEquals("haiku", router.probeCandidate(claudeSnap).status().modelName());
        var claudeRes = router.bindSnapshot(claudeSnap)
                .chatStructured(List.of(new FeatureLlmProvider.LlmMessage("user", "hi")), Map.of());
        assertEquals("haiku", claudeRes.modelName());
        assertEquals("haiku", lastCmd.get().get(lastCmd.get().indexOf("--model") + 1));

        // 4. AiRuntimeConfigService validates & reflects per-env CLI overrides in candidate + masked response
        var jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.RowMapper.class), any()))
                .thenReturn(List.of());
        var envResolver = mock(com.bdp.cluster.context.EnvironmentContextResolver.class);
        var envSupport = mock(FeatureEnvironmentSupport.class);
        var actor = mock(FeatureActorContext.class);
        when(actor.isAdmin()).thenReturn(true);
        var runtime = new AiRuntimeConfigService(
                props, new SecretCipher("0123456789abcdef0123456789abcdef", false),
                envSupport, envResolver, actor, jdbc, mapper);
        runtime.setCliExecutor(executor);

        AiModelConfigUpdateRequest validPatch = new AiModelConfigUpdateRequest();
        validPatch.setProvider("agy");
        var cliPatch = new AiModelConfigUpdateRequest.LocalCliPatch();
        cliPatch.setAgyModel("gemini-4-neon-low");
        cliPatch.setCodexModel("o4-mini");
        cliPatch.setClaudeModel("haiku");
        validPatch.setLocalCli(cliPatch);

        var candidate = runtime.buildCandidateConfigForTest(validPatch);
        assertEquals("gemini-4-neon-low", candidate.cliModelFor("agy"));
        assertEquals("o4-mini", candidate.cliModelFor("codex-cli"));
        assertEquals("haiku", candidate.cliModelFor("claude-cli"));

        var masked = runtime.toMaskedResponse(candidate, router.availableProviderIds());
        assertEquals("gemini-4-neon-low", masked.getLocalCli().getAgyModel());
        assertEquals("o4-mini", masked.getLocalCli().getCodexModel());
        assertEquals("haiku", masked.getLocalCli().getClaudeModel());
        var agyDto = masked.getCliProviders().stream()
                .filter(p -> "agy".equals(p.providerId())).findFirst().orElseThrow();
        assertEquals("gemini-4-neon-low", agyDto.modelName());
        assertEquals(5, agyDto.models().size());

        // Invalid CLI model flag-injection rejected with 400 AI_MODEL_INVALID
        AiModelConfigUpdateRequest badPatch = new AiModelConfigUpdateRequest();
        badPatch.setProvider("agy");
        var badCli = new AiModelConfigUpdateRequest.LocalCliPatch();
        badCli.setAgyModel("--evil-flag");
        badPatch.setLocalCli(badCli);
        var badEx = assertThrows(BdpException.class, () -> runtime.buildCandidateConfigForTest(badPatch));
        assertEquals(400, badEx.getHttpStatus());
        assertEquals("AI_MODEL_INVALID", badEx.getErrorCode());
    }

    private static Process fakeImmediateProcess(int exitCode, byte[] stdout) {
        CountDownLatch done = new CountDownLatch(0);
        return new Process() {
            @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            @Override public InputStream getInputStream() { return new ByteArrayInputStream(stdout); }
            @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
            @Override public int waitFor() { return exitCode; }
            @Override public boolean waitFor(long timeout, TimeUnit unit) { return true; }
            @Override public int exitValue() { return exitCode; }
            @Override public void destroy() { done.countDown(); }
            @Override public Process destroyForcibly() { return this; }
            @Override public boolean isAlive() { return false; }
        };
    }
}
