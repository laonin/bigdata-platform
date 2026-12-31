package com.bdp.feature.ai.cli;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.common.exception.BdpException;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDialogueTurnRequest;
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
        assertEquals(1, probe.discoveredModels().size());
        assertEquals("agy", probe.discoveredModels().get(0).getProviderId());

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
