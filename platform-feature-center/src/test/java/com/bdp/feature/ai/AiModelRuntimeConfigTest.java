package com.bdp.feature.ai;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import com.bdp.feature.FeatureTestApplication;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDialogueTurnRequest;
import com.bdp.feature.ai.dto.AiModelConfigUpdateRequest;
import com.bdp.feature.ai.provider.AiEndpointSecurityPolicy;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.ai.provider.FeatureLlmProviderRouter;
import com.bdp.feature.ai.provider.LlmInvocationException;
import com.bdp.feature.ai.provider.OllamaFeatureLlmProvider;
import com.bdp.feature.ai.provider.OpenAiCompatibleFeatureLlmProvider;
import com.bdp.feature.ai.service.AiFeatureDialogueService;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.service.FeatureActorContext;
import com.bdp.feature.service.FeatureEnvironmentSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration, concurrency, deadline, and security regression test suite for configurable multi-provider AI feature models:
 * - Local Ollama auto-discovery (/api/tags) & hot-switching across qwen3.5:9b, qwen3.5:4b, gemma4:12b
 * - OpenAI-compatible (/v1/models & /v1/chat/completions) with AES-256-GCM encrypted API key in bdp_system_state
 * - Current locking reads (FOR UPDATE on bdp_environment + bdp_system_state) preventing MySQL REPEATABLE READ lost updates
 * - Monotonic optVersion across reset tombstones (ABA protection) & required optVersion on PUT and DELETE
 * - Immutable per-operation BoundProvider snapshot isolation across concurrent runtime switches
 * - Single shared wall-clock deadline covering response headers, stalled body streaming, and json_object fallback
 * - 64-character VARCHAR persistence guarantee through real bdp_feature_ai_session & bdp_feature_ai_turn rows
 * - Missing/empty/malformed/404 /models catalog resilience, recognized-only fallback, and percent-encoded URI preservation
 */
@SpringBootTest(
        classes = FeatureTestApplication.class,
        properties = {
                "spring.jpa.hibernate.ddl-auto=validate",
                "bdp.security.dev-mode=false",
                "bdp.security.master-key=0123456789abcdef0123456789abcdef",
                "bdp.upgrade.runner.enabled=false",
                "bdp.knowledge.sync-on-startup=false"
        }
)
@AutoConfigureMockMvc
class AiModelRuntimeConfigTest {

    private static final String MODEL_64_CHARS = "qwen35-custom-enterprise-finetune-20261227-release-candidate-v01";

    private static HttpServer mockLlmServer;
    private static int serverPort;
    private static final AtomicReference<String> lastOllamaChatModel = new AtomicReference<>("");
    private static final AtomicReference<String> lastOpenAiAuthHeader = new AtomicReference<>("");
    private static final AtomicInteger openAiChatCalls = new AtomicInteger(0);
    private static final AtomicInteger ollamaTagsCalls = new AtomicInteger(0);
    private static final AtomicInteger gateway404CompletionProbes = new AtomicInteger(0);
    private static final AtomicInteger malformedSchemaCalls = new AtomicInteger(0);
    private static final AtomicReference<String> lastTestAuthHeader = new AtomicReference<>("");

    private static final String SAMPLE_DIALOGUE_JSON = """
            {
              "action": "CLARIFY",
              "assistantReply": "請確認統計視窗。",
              "clarificationQuestions": ["請問是近7天還是歷史至今？"],
              "unsupportedConstraints": [],
              "intent": {
                "sourceDatasourceCode": "kafka_fin_ledger_rt",
                "sourceTable": "fin_ledger",
                "dimensions": ["user_id"],
                "metricType": "SUM",
                "amountField": "amount",
                "windowType": "LIFETIME",
                "windowValue": 0,
                "windowUnit": "NONE",
                "filterBizType": "WITHDRAW",
                "additionalFilterFields": [],
                "useFxConversion": false,
                "fxLookupCode": "",
                "targetCurrency": "",
                "storageType": "HBASE",
                "targetTable": "bdp_rt_feature_store",
                "featureName": "用戶累計出金"
              }
            }
            """;

    @BeforeAll
    static void startEmbeddedLlmServer() throws IOException {
        assertEquals(64, MODEL_64_CHARS.length());
        mockLlmServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockLlmServer.setExecutor(Executors.newCachedThreadPool());
        serverPort = mockLlmServer.getAddress().getPort();

        // 1. Ollama /api/tags (includes 3 real models + exact 64-char model for session/turn persistence verification)
        mockLlmServer.createContext("/api/tags", exchange -> {
            ollamaTagsCalls.incrementAndGet();
            respondJson(exchange, 200, """
                {
                  "models": [
                    {
                      "name": "qwen3.5:9b",
                      "model": "qwen3.5:9b",
                      "size": 6500000000,
                      "details": { "family": "qwen3.5", "parameter_size": "9B", "quantization_level": "Q4_K_M" }
                    },
                    {
                      "name": "qwen3.5:4b",
                      "model": "qwen3.5:4b",
                      "size": 2700000000,
                      "details": { "family": "qwen3.5", "parameter_size": "4B", "quantization_level": "Q4_K_M" }
                    },
                    {
                      "name": "gemma4:12b",
                      "model": "gemma4:12b",
                      "size": 7800000000,
                      "details": { "family": "gemma4", "parameter_size": "12B", "quantization_level": "Q4_K_M" }
                    },
                    {
                      "name": "%s",
                      "model": "%s",
                      "size": 6500000000,
                      "details": { "family": "qwen3.5", "parameter_size": "9B", "quantization_level": "Q4_K_M" }
                    }
                  ]
                }
                """.formatted(MODEL_64_CHARS, MODEL_64_CHARS));
        });

        // 2. Ollama /api/chat
        mockLlmServer.createContext("/api/chat", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode reqJson = new ObjectMapper().readTree(reqBody);
            lastOllamaChatModel.set(reqJson.path("model").asText(""));
            String escaped = new ObjectMapper().writeValueAsString(SAMPLE_DIALOGUE_JSON.trim());
            respondJson(exchange, 200,
                    "{\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "},\"prompt_eval_count\":120,\"eval_count\":45}");
        });

        // 3. OpenAI-compatible /v1/models
        mockLlmServer.createContext("/v1/models", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            lastOpenAiAuthHeader.set(auth == null ? "" : auth);
            if (!"Bearer sk-live-secret-marker-999".equals(auth)) {
                respondJson(exchange, 401, "{\"error\":{\"message\":\"Invalid API key\"}}");
                return;
            }
            respondJson(exchange, 200, """
                    {
                      "object": "list",
                      "data": [
                        { "id": "deepseek-chat", "owned_by": "deepseek" },
                        { "id": "qwen-coder-plus", "owned_by": "alibaba" }
                      ]
                    }
                    """);
        });

        // 4. OpenAI-compatible /v1/chat/completions (rejects json_schema -> verifies recognized json_object fallback)
        mockLlmServer.createContext("/v1/chat/completions", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            lastOpenAiAuthHeader.set(auth == null ? "" : auth);
            if (!"Bearer sk-live-secret-marker-999".equals(auth)) {
                respondJson(exchange, 401, "{\"error\":{\"message\":\"Unauthorized\"}}");
                return;
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode reqJson = new ObjectMapper().readTree(reqBody);
            openAiChatCalls.incrementAndGet();
            String rfType = reqJson.path("response_format").path("type").asText("");
            if ("json_schema".equals(rfType)) {
                respondJson(exchange, 400, "{\"error\":{\"message\":\"response_format type json_schema is not supported\"}}");
                return;
            }
            String fencedContent = "```json\n" + SAMPLE_DIALOGUE_JSON.trim() + "\n```";
            String escaped = new ObjectMapper().writeValueAsString(fencedContent);
            respondJson(exchange, 200,
                    "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "}}],\"usage\":{\"prompt_tokens\":90,\"completion_tokens\":38}}");
        });

        // 5. Stalled body streaming endpoint (delivers 200 OK headers immediately, then stalls mid-body)
        mockLlmServer.createContext("/stalled/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write("{\"choices\":[".getBytes(StandardCharsets.UTF_8));
                os.flush();
                Thread.sleep(4_000L);
            } catch (Exception ignored) {
            }
        });

        // 6. Shared fallback deadline endpoint: 400 unsupported json_schema takes 650ms, then json_object stalls 2.5s
        mockLlmServer.createContext("/shared-budget/v1/chat/completions", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode reqJson = new ObjectMapper().readTree(reqBody);
            String rfType = reqJson.path("response_format").path("type").asText("");
            if ("json_schema".equals(rfType)) {
                try { Thread.sleep(650L); } catch (InterruptedException ignored) {}
                respondJson(exchange, 400, "{\"error\":{\"message\":\"json_schema is not supported by this model\"}}");
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write("{\"choices\":[".getBytes(StandardCharsets.UTF_8));
                os.flush();
                Thread.sleep(2_500L);
            } catch (Exception ignored) {
            }
        });

        // 7. Catalog edge cases (P2-01 & P2-02 & P2-07)
        mockLlmServer.createContext("/empty-catalog/v1/models", exchange -> {
            lastTestAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization") == null
                    ? "" : exchange.getRequestHeaders().getFirst("Authorization"));
            respondJson(exchange, 200, "{\"object\":\"list\",\"data\":[]}");
        });
        mockLlmServer.createContext("/missing-data/v1/models", exchange ->
                respondJson(exchange, 200, "{\"object\":\"list\"}"));
        mockLlmServer.createContext("/malformed/v1/models", exchange ->
                respondJson(exchange, 200, "{not-valid-json"));
        mockLlmServer.createContext("/no-models-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/no-models-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            gateway404CompletionProbes.incrementAndGet();
            respondJson(exchange, 200, "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ok\"}}]}");
        });
        mockLlmServer.createContext("/bad-ollama/api/tags", exchange ->
                respondJson(exchange, 200, "{\"unexpected\":true}"));
        mockLlmServer.createContext("/schema-bug/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            malformedSchemaCalls.incrementAndGet();
            respondJson(exchange, 400,
                    "{\"error\":{\"message\":\"Invalid schema for response_format 'bdp_feature_dialogue_response': missing required property\"}}");
        });
        mockLlmServer.createContext("/unknown-keyword-bug/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            malformedSchemaCalls.incrementAndGet();
            respondJson(exchange, 400,
                    "{\"error\":{\"message\":\"Unknown keyword in response_format.json_schema\",\"param\":\"response_format.json_schema.schema\"}}");
        });
        mockLlmServer.createContext("/empty-choices-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/empty-choices-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{}]}");
        });
        mockLlmServer.createContext("/object-content-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/object-content-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{\"message\":{\"content\":{}}}]}");
        });
        mockLlmServer.createContext("/null-role-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/null-role-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{\"message\":{\"role\":null}}]}");
        });
        mockLlmServer.createContext("/large-catalog/v1/models", exchange -> {
            StringBuilder sb = new StringBuilder("{\"object\":\"list\",\"data\":[");
            for (int i = 1; i <= 210; i++) {
                if (i > 1) sb.append(',');
                sb.append("{\"id\":\"enterprise-model-").append(i).append("\",\"owned_by\":\"org\"}");
            }
            // Also include an unusable 65-char model ID -> MUST be filtered out of usable catalog (R3-P2-05)
            sb.append(",{\"id\":\"").append(MODEL_64_CHARS).append("X\",\"owned_by\":\"org\"}");
            // R4-P2-05 & R4-P2-06: Non-textual IDs (boolean/number) must NOT coerce, and case-sensitive Model-A / model-a must stay distinct!
            sb.append(",{\"id\":true},{\"id\":12345},{\"id\":\"Model-A\"},{\"id\":\"model-a\"}");
            sb.append("]}");
            respondJson(exchange, 200, sb.toString());
        });
        mockLlmServer.createContext("/legacy-text-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/legacy-text-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{\"text\":\"\"}]}");
        });
        mockLlmServer.createContext("/missing-role-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/missing-role-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");
        });
        mockLlmServer.createContext("/bogus-role-404/v1/models", exchange ->
                respondJson(exchange, 404, "{\"error\":\"not found\"}"));
        mockLlmServer.createContext("/bogus-role-404/v1/chat/completions", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respondJson(exchange, 200, "{\"choices\":[{\"message\":{\"role\":\"bogus\",\"content\":\"ok\"}}]}");
        });
        mockLlmServer.createContext("/hang-headers", exchange -> {
            try {
                Thread.sleep(5_000L);
            } catch (InterruptedException ignored) {
            } finally {
                exchange.close();
            }
        });
        mockLlmServer.createContext("/slow-ollama/api/chat", exchange -> {
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            try {
                if (reqBody.contains("TURN_SLOW_STALE")) {
                    Thread.sleep(450L);
                } else {
                    Thread.sleep(60L);
                }
            } catch (InterruptedException ignored) {
            }
            String escaped = new ObjectMapper().writeValueAsString(SAMPLE_DIALOGUE_JSON.trim());
            respondJson(exchange, 200,
                    "{\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "},\"prompt_eval_count\":80,\"eval_count\":30}");
        });

        mockLlmServer.start();
    }

    @AfterAll
    static void stopEmbeddedLlmServer() {
        if (mockLlmServer != null) {
            mockLlmServer.stop(0);
        }
    }

    private static void respondJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("bdp.ai.provider", () -> "ollama");
        registry.add("bdp.ai.ollama.base-url", () -> "http://127.0.0.1:" + serverPort);
        registry.add("bdp.ai.ollama.allowed-hosts", () -> "127.0.0.1,localhost");
        registry.add("bdp.ai.ollama.model", () -> "qwen3.5:9b");
        registry.add("bdp.ai.openai.allowed-hosts", () -> "127.0.0.1,localhost,api.deepseek.com");
        registry.add("bdp.ai.openai.api-key", () -> "sk-server-default-key");
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MaintenanceGateService gate;
    @Autowired private FeatureLlmProviderRouter router;
    @Autowired private AiRuntimeConfigService runtimeConfigService;
    @Autowired private AiFeatureDialogueService dialogueService;
    @Autowired private OllamaFeatureLlmProvider ollamaProvider;
    @Autowired private OpenAiCompatibleFeatureLlmProvider openAiProvider;
    @MockBean private FeatureActorContext actor;
    @MockBean private com.bdp.feature.service.BackfillExecutor backfillExecutor;

    @BeforeEach
    void unlockMaintenanceAndCleanOverrides() {
        gate.unlockGate(Map.of());
        when(actor.isAdmin()).thenReturn(true);
        when(actor.currentRole()).thenReturn("ADMIN");
        when(actor.currentUsername()).thenReturn("admin");
        when(actor.currentUserId()).thenReturn(1L);
        jdbc.update("DELETE FROM bdp_system_state WHERE state_key LIKE 'AI_MODEL_CONFIG::%'");
        openAiChatCalls.set(0);
        ollamaTagsCalls.set(0);
        gateway404CompletionProbes.set(0);
        malformedSchemaCalls.set(0);
        lastTestAuthHeader.set("");
    }

    @Test
    void discoversOllamaModelsHotSwitchesToOpenAiEncryptedAndResetsMonotonically() throws Exception {
        // 1. Default status discovers local Ollama models with qwen3.5:9b active
        JsonNode initialStatus = mapper.readTree(mvc.perform(get("/api/v1/ai/status"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals("SERVER_DEFAULT", initialStatus.path("configSource").asText());
        assertEquals("ollama", initialStatus.path("providerId").asText());
        assertEquals("qwen3.5:9b", initialStatus.path("modelName").asText());
        assertTrue(initialStatus.path("reachable").asBoolean());
        assertTrue(initialStatus.path("modelAvailable").asBoolean());
        assertEquals(4, initialStatus.path("installedModels").size());

        // 2. Hot-switch active Ollama model from qwen3.5:9b -> gemma4:12b without restart
        String switchToGemma = mapper.writeValueAsString(Map.of(
                "optVersion", 0,
                "provider", "ollama",
                "verifyConnectivity", true,
                "ollama", Map.of("model", "gemma4:12b")
        ));
        JsonNode savedGemma = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(switchToGemma))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals("RUNTIME_OVERRIDE", savedGemma.path("configSource").asText());
        assertEquals(1L, savedGemma.path("optVersion").asLong());
        assertEquals("gemma4:12b", savedGemma.path("ollama").path("model").asText());

        FeatureLlmProvider.LlmChatResult gemmaChat = router.bindActiveProvider().chatStructured(
                List.of(new FeatureLlmProvider.LlmMessage("system", "Return JSON"),
                        new FeatureLlmProvider.LlmMessage("user", "test")),
                Map.of("type", "object"));
        assertEquals("ollama", gemmaChat.providerId());
        assertEquals("gemma4:12b", gemmaChat.modelName());
        assertEquals("gemma4:12b", lastOllamaChatModel.get());

        // 3. Hot-switch to OpenAI-compatible provider with encrypted API key & verify json_schema -> json_object fallback
        String rawSecret = "sk-live-secret-marker-999";
        String switchToOpenAi = mapper.writeValueAsString(Map.of(
                "optVersion", 1,
                "provider", "openai-compatible",
                "verifyConnectivity", true,
                "openai", Map.of(
                        "baseUrl", "http://127.0.0.1:" + serverPort + "/v1",
                        "model", "deepseek-chat",
                        "apiKey", rawSecret,
                        "structuredOutputMode", "json_schema"
                )
        ));
        JsonNode savedOpenAi = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(switchToOpenAi))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals("openai-compatible", savedOpenAi.path("provider").asText());
        assertEquals(2L, savedOpenAi.path("optVersion").asLong());
        assertTrue(savedOpenAi.path("openai").path("hasApiKey").asBoolean());
        assertEquals("******", savedOpenAi.path("openai").path("apiKeyMasked").asText());
        assertFalse(savedOpenAi.toString().contains(rawSecret));

        // Unified usable-model catalog exposes BOTH local Ollama models AND configured OpenAI-compatible models
        JsonNode unifiedModels = mapper.readTree(mvc.perform(get("/api/v1/ai/models"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertTrue(unifiedModels.size() >= 6, "Unified catalog must list both Ollama and OpenAI usable models");
        JsonNode openAiActiveStatus = mapper.readTree(mvc.perform(get("/api/v1/ai/status"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertTrue(openAiActiveStatus.path("installedModels").size() >= 6);

        String rawDbJson = jdbc.queryForObject(
                "SELECT detail_json FROM bdp_system_state WHERE state_key = 'AI_MODEL_CONFIG::1'", String.class);
        assertNotNull(rawDbJson);
        assertFalse(rawDbJson.contains(rawSecret));
        assertTrue(rawDbJson.contains("\"v1:"));

        FeatureLlmProvider.LlmChatResult openAiChat = router.bindActiveProvider().chatStructured(
                List.of(new FeatureLlmProvider.LlmMessage("system", "System prompt"),
                        new FeatureLlmProvider.LlmMessage("user", "Calculate withdrawals")),
                Map.of("type", "object"));
        assertEquals("openai-compatible", openAiChat.providerId());
        assertEquals("deepseek-chat", openAiChat.modelName());
        assertEquals(2, openAiChatCalls.get(), "Expected 1st json_schema attempt + 2nd json_object fallback");
        assertEquals("CLARIFY", mapper.readTree(openAiChat.rawJsonContent()).path("action").asText());

        // 4. Credential exfiltration fence: changing baseUrl host while sending masked "******" MUST fail with 400
        String exfilAttempt = mapper.writeValueAsString(Map.of(
                "optVersion", 2,
                "provider", "openai-compatible",
                "verifyConnectivity", false,
                "openai", Map.of(
                        "baseUrl", "https://api.deepseek.com/v1",
                        "model", "deepseek-chat",
                        "apiKey", "******"
                )
        ));
        JsonNode exfilRejected = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exfilAttempt))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString());
        assertEquals("AI_API_KEY_REQUIRED_ON_HOST_CHANGE", exfilRejected.path("code").asText());

        // 5. Resetting runtime override requires optVersion and advances optVersion monotonically (2 -> 3)
        JsonNode resetResp = mapper.readTree(mvc.perform(delete("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .param("optVersion", "2"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals("SERVER_DEFAULT", resetResp.path("configSource").asText());
        assertEquals(3L, resetResp.path("optVersion").asLong());
        assertEquals("ollama", resetResp.path("provider").asText());
        assertEquals("qwen3.5:9b", resetResp.path("ollama").path("model").asText());
    }

    @Test
    void abaResetRecreateRejectsStaleRevisionAndRequiresExplicitOptVersion() throws Exception {
        // Unversioned PUT (even with verifyConnectivity=true) is rejected immediately without probing
        int tagsBefore = ollamaTagsCalls.get();
        JsonNode missingOnPut = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "provider", "ollama",
                                "verifyConnectivity", true,
                                "ollama", Map.of("model", "qwen3.5:4b")
                        ))))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString());
        assertEquals("AI_OPT_VERSION_REQUIRED", missingOnPut.path("code").asText());
        assertEquals(tagsBefore, ollamaTagsCalls.get(), "Unversioned PUT must not probe external endpoints");

        JsonNode missingOnDelete = mapper.readTree(mvc.perform(delete("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString());
        assertEquals("AI_OPT_VERSION_REQUIRED", missingOnDelete.path("code").asText());

        // Step 1: Create initial override at revision 1 (Admin A loads revision 1)
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "ollama",
                                "verifyConnectivity", false,
                                "ollama", Map.of("model", "qwen3.5:4b")
                        ))))
                .andExpect(status().isOk());

        // Step 2: Admin B resets configuration (revision 1 -> revision 2 tombstone, SERVER_DEFAULT)
        JsonNode afterReset = mapper.readTree(mvc.perform(delete("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .param("optVersion", "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals(2L, afterReset.path("optVersion").asLong());
        assertEquals("SERVER_DEFAULT", afterReset.path("configSource").asText());

        // Step 3: Admin B creates a new override (revision 2 -> revision 3)
        JsonNode afterRecreate = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 2,
                                "provider", "ollama",
                                "verifyConnectivity", false,
                                "ollama", Map.of("model", "gemma4:12b")
                        ))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals(3L, afterRecreate.path("optVersion").asLong());

        // Step 4: Admin A submits original stale revision 1 (and stale revision 0) -> BOTH rejected with 409!
        for (long staleVer : List.of(0L, 1L)) {
            JsonNode putConflict = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                            .header("X-BDP-Environment", "default")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "optVersion", staleVer,
                                    "provider", "disabled",
                                    "verifyConnectivity", false
                            ))))
                    .andExpect(status().isConflict())
                    .andReturn().getResponse().getContentAsString());
            assertEquals("AI_CONFIG_CONFLICT", putConflict.path("code").asText());

            JsonNode delConflict = mapper.readTree(mvc.perform(delete("/api/v1/ai/config")
                            .header("X-BDP-Environment", "default")
                            .param("optVersion", String.valueOf(staleVer)))
                    .andExpect(status().isConflict())
                    .andReturn().getResponse().getContentAsString());
            assertEquals("AI_CONFIG_CONFLICT", delConflict.path("code").asText());
        }
    }

    @Test
    void concurrentUpdatesSerializeAndAllowExactlyOneWinner() throws Exception {
        // Seed revision 1 first
        AiModelConfigUpdateRequest seed = new AiModelConfigUpdateRequest();
        seed.setOptVersion(0L);
        seed.setProvider("ollama");
        seed.setVerifyConnectivity(false);
        AiModelConfigUpdateRequest.OllamaPatch seedPatch = new AiModelConfigUpdateRequest.OllamaPatch();
        seedPatch.setModel("qwen3.5:9b");
        seed.setOllama(seedPatch);

        EnvironmentContext ctx = new EnvironmentContext(1L, "default", true);
        EnvironmentContextHolder.set(ctx);
        try {
            assertEquals(1L, runtimeConfigService.prepareValidatedUpdate(seed).optVersion());
        } finally {
            EnvironmentContextHolder.clear();
        }

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Callable<String>> tasks = new ArrayList<>();
            for (String candidateModel : List.of("qwen3.5:4b", "gemma4:12b")) {
                tasks.add(() -> {
                    EnvironmentContextHolder.set(ctx);
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    try {
                        AiModelConfigUpdateRequest req = new AiModelConfigUpdateRequest();
                        req.setOptVersion(1L);
                        req.setProvider("ollama");
                        req.setVerifyConnectivity(false);
                        AiModelConfigUpdateRequest.OllamaPatch patch = new AiModelConfigUpdateRequest.OllamaPatch();
                        patch.setModel(candidateModel);
                        req.setOllama(patch);
                        var updated = runtimeConfigService.prepareValidatedUpdate(req);
                        return "OK:" + updated.optVersion() + ":" + updated.ollama().model();
                    } catch (BdpException ex) {
                        return "ERR:" + ex.getErrorCode() + ":" + ex.getHttpStatus();
                    } finally {
                        EnvironmentContextHolder.clear();
                    }
                });
            }
            Future<String> f1 = pool.submit(tasks.get(0));
            Future<String> f2 = pool.submit(tasks.get(1));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<String> outcomes = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            long winners = outcomes.stream().filter(s -> s.startsWith("OK:2:")).count();
            long conflicts = outcomes.stream().filter("ERR:AI_CONFIG_CONFLICT:409"::equals).count();
            assertEquals(1L, winners, "Expected exactly 1 concurrent winner: " + outcomes);
            assertEquals(1L, conflicts, "Expected exactly 1 409 conflict: " + outcomes);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void liveMysqlRepeatableReadConcurrentTransactionsAllowExactlyOneWinner() throws Exception {
        String mysqlUrl = System.getenv("BDP_TEST_MYSQL_URL");
        String mysqlUser = System.getenv("BDP_TEST_MYSQL_USER");
        String mysqlPassword = System.getenv("BDP_TEST_MYSQL_PASSWORD");
        Assumptions.assumeTrue(mysqlUrl != null && !mysqlUrl.isBlank(),
                "Set BDP_TEST_MYSQL_URL / BDP_TEST_MYSQL_USER / BDP_TEST_MYSQL_PASSWORD to run live MySQL REPEATABLE READ concurrency test");

        DriverManagerDataSource ds = new DriverManagerDataSource(mysqlUrl, mysqlUser, mysqlPassword);
        ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
        JdbcTemplate mysqlJdbc = new JdbcTemplate(ds);
        DataSourceTransactionManager txMgr = new DataSourceTransactionManager(ds);
        TransactionTemplate txTemplate = new TransactionTemplate(txMgr);
        txTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);

        String isolation = mysqlJdbc.queryForObject("SELECT @@transaction_isolation", String.class);
        assertEquals("REPEATABLE-READ", isolation);

        String tempEnvCode = "ut_ai_race_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        KeyHolder kh = new GeneratedKeyHolder();
        mysqlJdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO bdp_environment (env_code, env_name, status, is_default) VALUES (?, ?, 'ACTIVE', 0)",
                    Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, tempEnvCode);
            ps.setString(2, "Temp AI Concurrency Test");
            return ps;
        }, kh);
        long tempEnvId = kh.getKey().longValue();

        AiProperties props = new AiProperties();
        props.setProvider("ollama");
        props.getOllama().setBaseUrl("http://127.0.0.1:" + serverPort);
        props.getOllama().setAllowedHosts(List.of("127.0.0.1", "localhost"));
        props.getOllama().setModel("qwen3.5:9b");

        FeatureEnvironmentSupport envSupport = mock(FeatureEnvironmentSupport.class);
        EnvironmentContextResolver resolver = mock(EnvironmentContextResolver.class);
        FeatureActorContext adminActor = mock(FeatureActorContext.class);
        when(adminActor.isAdmin()).thenReturn(true);
        when(adminActor.currentUsername()).thenReturn("mysql-race-admin");

        AiRuntimeConfigService mysqlConfigSvc = new AiRuntimeConfigService(
                props,
                new SecretCipher("0123456789abcdef0123456789abcdef", false),
                envSupport,
                resolver,
                adminActor,
                mysqlJdbc,
                mapper,
                txMgr
        );

        EnvironmentContext tempCtx = new EnvironmentContext(tempEnvId, tempEnvCode, false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // Seed existing revision 1 in MySQL
            txTemplate.execute(st -> {
                EnvironmentContextHolder.set(tempCtx);
                try {
                    AiModelConfigUpdateRequest seed = new AiModelConfigUpdateRequest();
                    seed.setOptVersion(0L);
                    seed.setProvider("ollama");
                    AiModelConfigUpdateRequest.OllamaPatch p = new AiModelConfigUpdateRequest.OllamaPatch();
                    p.setModel("qwen3.5:9b");
                    seed.setOllama(p);
                    assertEquals(1L, mysqlConfigSvc.prepareValidatedUpdate(seed).optVersion());
                    return null;
                } finally {
                    EnvironmentContextHolder.clear();
                }
            });

            // Establish REPEATABLE READ MVCC snapshots in TWO independent MySQL transactions BEFORE either locks!
            CountDownLatch snapshotEstablished = new CountDownLatch(2);
            CountDownLatch enterUpdate = new CountDownLatch(1);
            List<Callable<String>> workers = new ArrayList<>();
            for (String targetModel : List.of("qwen3.5:4b", "gemma4:12b")) {
                workers.add(() -> txTemplate.execute(status -> {
                    EnvironmentContextHolder.set(tempCtx);
                    try {
                        // Nonlocking read establishes MySQL REPEATABLE READ MVCC snapshot at optVersion=1
                        String snap = mysqlJdbc.queryForObject(
                                "SELECT detail_json FROM bdp_system_state WHERE state_key = ?",
                                String.class, "AI_MODEL_CONFIG::" + tempEnvId);
                        assertTrue(snap.contains("\"optVersion\":1"));
                        snapshotEstablished.countDown();
                        assertTrue(enterUpdate.await(5, TimeUnit.SECONDS));

                        AiModelConfigUpdateRequest req = new AiModelConfigUpdateRequest();
                        req.setOptVersion(1L);
                        req.setProvider("ollama");
                        AiModelConfigUpdateRequest.OllamaPatch p = new AiModelConfigUpdateRequest.OllamaPatch();
                        p.setModel(targetModel);
                        req.setOllama(p);
                        var res = mysqlConfigSvc.prepareValidatedUpdate(req);
                        return "OK:" + res.optVersion() + ":" + res.ollama().model();
                    } catch (BdpException ex) {
                        status.setRollbackOnly();
                        return "ERR:" + ex.getErrorCode() + ":" + ex.getHttpStatus();
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ie);
                    } finally {
                        EnvironmentContextHolder.clear();
                    }
                }));
            }

            Future<String> f1 = pool.submit(workers.get(0));
            Future<String> f2 = pool.submit(workers.get(1));
            assertTrue(snapshotEstablished.await(5, TimeUnit.SECONDS));
            enterUpdate.countDown();

            List<String> results = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));
            assertEquals(1L, results.stream().filter(r -> r.startsWith("OK:2:")).count(),
                    "Live MySQL REPEATABLE READ must allow exactly 1 winner: " + results);
            assertEquals(1L, results.stream().filter("ERR:AI_CONFIG_CONFLICT:409"::equals).count(),
                    "Live MySQL REPEATABLE READ must reject second tx with 409: " + results);
        } finally {
            pool.shutdownNow();
            mysqlJdbc.update("DELETE FROM bdp_system_state WHERE state_key = ?", "AI_MODEL_CONFIG::" + tempEnvId);
            mysqlJdbc.update("DELETE FROM bdp_environment WHERE id = ?", tempEnvId);
        }
    }

    @Test
    void boundProviderSnapshotIsolatesInFlightInferenceFromConcurrentDisableOrSwitch() throws Exception {
        // 1. Activate ollama / qwen3.5:4b
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "ollama",
                                "verifyConnectivity", false,
                                "ollama", Map.of("model", "qwen3.5:4b")
                        ))))
                .andExpect(status().isOk());

        // 2. Bind immutable snapshot for in-flight operation
        FeatureLlmProviderRouter.BoundProvider inFlightBound = router.bindActiveProvider();
        assertEquals("ollama", inFlightBound.providerId());
        assertEquals("qwen3.5:4b", inFlightBound.modelName());

        // 3. Concurrently switch runtime configuration to disabled
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 1,
                                "provider", "disabled",
                                "verifyConnectivity", false
                        ))))
                .andExpect(status().isOk());

        // 4. Subsequent operations immediately observe disabled, while in-flight bound snapshot completes consistently
        LlmInvocationException disabledEx = assertThrows(LlmInvocationException.class, () ->
                router.bindActiveProvider().chatStructured(
                        List.of(new FeatureLlmProvider.LlmMessage("user", "hello")),
                        Map.of("type", "object")));
        assertEquals("LLM_PROVIDER_DISABLED", disabledEx.getErrorCode());

        FeatureLlmProvider.LlmChatResult completed = inFlightBound.chatStructured(
                List.of(new FeatureLlmProvider.LlmMessage("system", "JSON"),
                        new FeatureLlmProvider.LlmMessage("user", "finish turn")),
                Map.of("type", "object"));
        assertEquals("ollama", completed.providerId());
        assertEquals("qwen3.5:4b", completed.modelName());
        assertEquals("qwen3.5:4b", lastOllamaChatModel.get());
    }

    @Test
    void enforcesEndToEndBodyDeadlineAndSharedFallbackBudget() {
        // 1. Stalled response body after immediate 200 OK headers -> times out within ~1s budget
        AiRuntimeConfigService.OpenAiSettings stalledCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/stalled/v1",
                "deepseek-chat",
                "sk-live-secret-marker-999",
                1,
                1,
                0.0,
                512,
                "json_object",
                false,
                List.of("127.0.0.1")
        );
        long t0 = System.nanoTime();
        LlmInvocationException stalledEx = assertThrows(LlmInvocationException.class, () ->
                openAiProvider.chatStructuredWithSettings(
                        stalledCfg,
                        List.of(new FeatureLlmProvider.LlmMessage("system", "sys"),
                                new FeatureLlmProvider.LlmMessage("user", "hi")),
                        Map.of("type", "object")));
        long stalledElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertEquals("LLM_TIMEOUT", stalledEx.getErrorCode());
        assertEquals(504, stalledEx.getHttpStatus());
        assertTrue(stalledElapsedMs < 2_500L, "Stalled body must abort near 1s deadline, took " + stalledElapsedMs + "ms");

        // 2. 650ms 400 unsupported json_schema + stalled json_object fallback shares ONE 1s deadline (not 2x!)
        AiRuntimeConfigService.OpenAiSettings sharedBudgetCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/shared-budget/v1",
                "deepseek-chat",
                "sk-live-secret-marker-999",
                1,
                1,
                0.0,
                512,
                "json_schema",
                false,
                List.of("127.0.0.1")
        );
        long t1 = System.nanoTime();
        LlmInvocationException fallbackTimeout = assertThrows(LlmInvocationException.class, () ->
                openAiProvider.chatStructuredWithSettings(
                        sharedBudgetCfg,
                        List.of(new FeatureLlmProvider.LlmMessage("system", "sys"),
                                new FeatureLlmProvider.LlmMessage("user", "hi")),
                        Map.of("type", "object")));
        long sharedElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);
        assertEquals("LLM_TIMEOUT", fallbackTimeout.getErrorCode());
        assertTrue(sharedElapsedMs < 1_500L,
                "Primary (650ms) + fallback must share one 1000ms deadline (< 1500ms, never 2x ~1650ms+), took " + sharedElapsedMs + "ms");
    }

    @Test
    void enforces64CharModelNameLimitAndPersists64CharModelThroughSessionAndTurn() throws Exception {
        String model65 = MODEL_64_CHARS + "x";
        String model128 = MODEL_64_CHARS + MODEL_64_CHARS;
        assertEquals(65, model65.length());
        assertEquals(128, model128.length());

        for (String tooLong : List.of(model65, model128)) {
            JsonNode rejected = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                            .header("X-BDP-Environment", "default")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of(
                                    "optVersion", 0,
                                    "provider", "ollama",
                                    "verifyConnectivity", false,
                                    "ollama", Map.of("model", tooLong)
                            ))))
                    .andExpect(status().isBadRequest())
                    .andReturn().getResponse().getContentAsString());
            assertEquals("AI_MODEL_INVALID", rejected.path("code").asText());
        }

        // Exact 64-character model identifier succeeds AND persists through bdp_feature_ai_session & bdp_feature_ai_turn
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "ollama",
                                "verifyConnectivity", true,
                                "ollama", Map.of("model", MODEL_64_CHARS)
                        ))))
                .andExpect(status().isOk());

        JsonNode createdSession = mapper.readTree(mvc.perform(post("/api/v1/ai/sessions")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        String sessionId = createdSession.path("sessionId").asText();
        assertEquals(MODEL_64_CHARS, createdSession.path("modelName").asText());

        JsonNode turnResp = mapper.readTree(mvc.perform(post("/api/v1/ai/sessions/" + sessionId + "/turns")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("message", "請計算用戶累計出金金額"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertEquals(MODEL_64_CHARS, turnResp.path("modelName").asText());

        assertEquals(MODEL_64_CHARS, jdbc.queryForObject(
                "SELECT model_name FROM bdp_feature_ai_session WHERE session_id = ?", String.class, sessionId));
        assertEquals(MODEL_64_CHARS, jdbc.queryForObject(
                "SELECT model_name FROM bdp_feature_ai_turn WHERE session_id = ? AND turn_index = 1",
                String.class, sessionId));
    }

    @Test
    void handlesMissingEmptyMalformedAnd404ModelCatalogsAndPreservesEncodedPathsAndClearedKeys() throws Exception {
        // P2-01: Empty /models array, missing 'data' field, and invalid JSON -> reachable=true, modelAvailable=false
        for (String subPath : List.of("/empty-catalog/v1", "/missing-data/v1", "/malformed/v1")) {
            AiRuntimeConfigService.OpenAiSettings cfg = new AiRuntimeConfigService.OpenAiSettings(
                    "http://127.0.0.1:" + serverPort + subPath,
                    "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
            var outcome = openAiProvider.probeSettings(cfg, true);
            assertTrue(outcome.status().reachable(), "Expected reachable for " + subPath);
            assertFalse(outcome.status().modelAvailable(), "Expected modelAvailable=false for " + subPath);
        }

        // P2-01: /models returning 404 -> passive status does NOT spend completion tokens, explicit verify DOES probe
        AiRuntimeConfigService.OpenAiSettings gw404 = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/no-models-404/v1",
                "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        var passive404 = openAiProvider.probeSettings(gw404, false);
        assertTrue(passive404.status().reachable());
        assertFalse(passive404.status().modelAvailable());
        assertEquals(0, gateway404CompletionProbes.get(), "Passive probe must never spend /chat/completions tokens");

        var active404 = openAiProvider.probeSettings(gw404, true);
        assertTrue(active404.status().reachable());
        assertTrue(active404.status().modelAvailable());
        assertEquals(1, gateway404CompletionProbes.get(), "Active test probe must verify model via /chat/completions");

        // Malformed Ollama /api/tags missing 'models' array -> modelAvailable=false
        AiRuntimeConfigService.OllamaSettings badOllama = new AiRuntimeConfigService.OllamaSettings(
                "http://127.0.0.1:" + serverPort + "/bad-ollama",
                "qwen3.5:9b", 10, 2, 8192, 0.0, false, List.of("127.0.0.1"));
        var badOllamaOutcome = ollamaProvider.probeSettings(badOllama);
        assertTrue(badOllamaOutcome.status().reachable());
        assertFalse(badOllamaOutcome.status().modelAvailable());

        // P2-02: Malformed JSON schema 400 error MUST NOT trigger fallback retry
        AiRuntimeConfigService.OpenAiSettings schemaBugCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/schema-bug/v1",
                "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        LlmInvocationException schemaErr = assertThrows(LlmInvocationException.class, () ->
                openAiProvider.chatStructuredWithSettings(
                        schemaBugCfg,
                        List.of(new FeatureLlmProvider.LlmMessage("user", "hi")),
                        Map.of("type", "object")));
        assertEquals("LLM_HTTP_ERROR", schemaErr.getErrorCode());
        assertEquals(1, malformedSchemaCalls.get(), "Malformed schema HTTP 400 must not retry as json_object");

        // P2-03: Percent-encoded gateway path segments preserved intact
        URI encodedGateway = URI.create("https://gateway.example.com/team%20alpha/v1/");
        String resolvedApiBase = OpenAiCompatibleFeatureLlmProvider.resolveApiBase(encodedGateway);
        assertEquals("https://gateway.example.com/team%20alpha/v1", resolvedApiBase);
        assertDoesNotThrow(() -> URI.create(resolvedApiBase + "/chat/completions"));
        assertEquals("https://gateway.example.com/team%20alpha/v1",
                AiEndpointSecurityPolicy.sanitizeEndpoint("https://gateway.example.com/team%20alpha/v1/"));

        // P2-07: Explicitly cleared API key stays cleared in buildCandidateConfigForTest when server default has a key
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "openai-compatible",
                                "verifyConnectivity", false,
                                "openai", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort + "/empty-catalog/v1",
                                        "model", "deepseek-chat",
                                        "apiKey", ""
                                )
                        ))))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/ai/config/test")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 1,
                                "provider", "openai-compatible",
                                "openai", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort + "/empty-catalog/v1",
                                        "model", "deepseek-chat",
                                        "apiKey", "******"
                                )
                        ))))
                .andExpect(status().isOk());
        assertEquals("", lastTestAuthHeader.get(),
                "Candidate test must preserve openaiKeyCleared=true instead of resurrecting server-default API key");

        // R2-P2-03: /chat/completions returning {"choices":[{}]} or {"choices":[]} MUST NOT pass completion verification
        AiRuntimeConfigService.OpenAiSettings emptyChoiceCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/empty-choices-404/v1",
                "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        var emptyChoiceProbe = openAiProvider.probeSettings(emptyChoiceCfg, true);
        assertTrue(emptyChoiceProbe.status().reachable());
        assertFalse(emptyChoiceProbe.status().modelAvailable(), "Structurally empty completion choice must fail verification");

        // R2-P2-04: "Unknown keyword in response_format.json_schema" MUST NOT trigger json_object fallback
        malformedSchemaCalls.set(0);
        AiRuntimeConfigService.OpenAiSettings unknownKeywordCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/unknown-keyword-bug/v1",
                "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        LlmInvocationException kwErr = assertThrows(LlmInvocationException.class, () ->
                openAiProvider.chatStructuredWithSettings(
                        unknownKeywordCfg,
                        List.of(new FeatureLlmProvider.LlmMessage("user", "hi")),
                        Map.of("type", "object")));
        assertEquals("LLM_HTTP_ERROR", kwErr.getErrorCode());
        assertEquals(1, malformedSchemaCalls.get(), "Unknown keyword in json_schema must not trigger fallback retry");

        // R2-P2-05: Oversized 65-char server-default model identifier is NEVER silently truncated
        String oversizedDefault = MODEL_64_CHARS + "Z";
        AiRuntimeConfigService.OllamaSettings badDefaultOllama = new AiRuntimeConfigService.OllamaSettings(
                "http://127.0.0.1:" + serverPort, oversizedDefault, 10, 2, 8192, 0.0, false, List.of("127.0.0.1"));
        var badDefaultProbe = ollamaProvider.probeSettings(badDefaultOllama);
        assertFalse(badDefaultProbe.status().modelAvailable());
        assertEquals(65, badDefaultProbe.status().modelName().length(), "Must preserve exact 65-char identifier without silent truncation");
        LlmInvocationException badDefaultChat = assertThrows(LlmInvocationException.class, () ->
                ollamaProvider.chatStructuredWithSettings(
                        badDefaultOllama,
                        List.of(new FeatureLlmProvider.LlmMessage("user", "hi")),
                        Map.of("type", "object")));
        assertEquals("AI_MODEL_INVALID", badDefaultChat.getErrorCode());
    }

    @Test
    void concurrentDialogueTurnsRejectStaleSessionRevisionAndPersistPerTurnProviderAttribution() throws Exception {
        // Point active Ollama at /slow-ollama so two concurrent turns overlap in LLM inference at session optVersion=0
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "environmentId", 1,
                                "environmentCode", "default",
                                "optVersion", 0,
                                "provider", "ollama",
                                "verifyConnectivity", false,
                                "ollama", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort + "/slow-ollama",
                                        "model", "qwen3.5:9b"
                                )
                        ))))
                .andExpect(status().isOk());

        EnvironmentContext ctx = new EnvironmentContext(1L, "default", true);
        String ownerKey = "user:1";
        String sessionId;
        EnvironmentContextHolder.set(ctx);
        try {
            sessionId = dialogueService.createSession(ownerKey, null).getSessionId();
        } finally {
            EnvironmentContextHolder.clear();
        }

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<String> fastTurn = () -> {
                EnvironmentContextHolder.set(ctx);
                when(actor.currentUserId()).thenReturn(1L);
                ready.countDown();
                assertTrue(go.await(5, TimeUnit.SECONDS));
                try {
                    AiDialogueTurnRequest r = new AiDialogueTurnRequest();
                    r.setMessage("TURN_FAST_WINNER 請計算累計出金");
                    var resp = dialogueService.sendTurn(ownerKey, sessionId, r);
                    return "OK:" + resp.getTurnIndex() + ":" + resp.getProviderId() + ":" + resp.getConfigOptVersion();
                } catch (BdpException ex) {
                    return "ERR:" + ex.getErrorCode() + ":" + ex.getHttpStatus();
                } finally {
                    EnvironmentContextHolder.clear();
                }
            };
            Callable<String> slowStaleTurn = () -> {
                EnvironmentContextHolder.set(ctx);
                when(actor.currentUserId()).thenReturn(1L);
                ready.countDown();
                assertTrue(go.await(5, TimeUnit.SECONDS));
                try {
                    AiDialogueTurnRequest r = new AiDialogueTurnRequest();
                    r.setMessage("TURN_SLOW_STALE 請改為近7天");
                    var resp = dialogueService.sendTurn(ownerKey, sessionId, r);
                    return "OK:" + resp.getTurnIndex();
                } catch (BdpException ex) {
                    return "ERR:" + ex.getErrorCode() + ":" + ex.getHttpStatus();
                } finally {
                    EnvironmentContextHolder.clear();
                }
            };

            Future<String> fFast = pool.submit(fastTurn);
            Future<String> fSlow = pool.submit(slowStaleTurn);
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();

            String resFast = fFast.get(10, TimeUnit.SECONDS);
            String resSlow = fSlow.get(10, TimeUnit.SECONDS);
            assertEquals("OK:1:ollama:1", resFast);
            assertEquals("ERR:AI_SESSION_CONCURRENT_MODIFICATION:409", resSlow);
        } finally {
            pool.shutdownNow();
        }

        // R2-P2-08: Hot-switch provider to openai-compatible (optVersion=2) and send Turn 2 on SAME session ->
        // Turn 1 retains providerId='ollama' (v1), while Turn 2 records providerId='openai-compatible' (v2)!
        mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "environmentId", 1,
                                "environmentCode", "default",
                                "optVersion", 1,
                                "provider", "openai-compatible",
                                "verifyConnectivity", false,
                                "openai", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort + "/v1",
                                        "model", "deepseek-chat",
                                        "apiKey", "sk-live-secret-marker-999"
                                )
                        ))))
                .andExpect(status().isOk());

        EnvironmentContextHolder.set(ctx);
        try {
            AiDialogueTurnRequest r2 = new AiDialogueTurnRequest();
            r2.setMessage("歷史第二輪切換至 OpenAI 相容端點");
            var t2 = dialogueService.sendTurn(ownerKey, sessionId, r2);
            assertEquals(2, t2.getTurnIndex());
            assertEquals("openai-compatible", t2.getProviderId());
            assertEquals(2L, t2.getConfigOptVersion());

            var fullSession = dialogueService.getSession(ownerKey, sessionId);
            assertEquals(2, fullSession.getTurns().size());
            assertEquals("ollama", fullSession.getTurns().get(0).getProviderId());
            assertEquals("qwen3.5:9b", fullSession.getTurns().get(0).getModelName());
            assertEquals(1L, fullSession.getTurns().get(0).getConfigOptVersion());
            assertEquals("openai-compatible", fullSession.getTurns().get(1).getProviderId());
            assertEquals("deepseek-chat", fullSession.getTurns().get(1).getModelName());
            assertEquals(2L, fullSession.getTurns().get(1).getConfigOptVersion());
        } finally {
            EnvironmentContextHolder.clear();
        }
    }

    @Test
    void environmentIdentityAndActiveStatusRevalidatedOnPutAndDelete() throws Exception {
        // 1. Mismatched environmentId on PUT and DELETE is rejected with 400 ENV_CONTEXT_MISMATCH
        JsonNode mismatchPut = mapper.readTree(mvc.perform(put("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "environmentId", 999,
                                "optVersion", 0,
                                "provider", "disabled",
                                "verifyConnectivity", false
                        ))))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString());
        assertEquals("ENV_CONTEXT_MISMATCH", mismatchPut.path("code").asText());

        JsonNode mismatchDel = mapper.readTree(mvc.perform(delete("/api/v1/ai/config")
                        .header("X-BDP-Environment", "default")
                        .param("optVersion", "0")
                        .param("environmentId", "999"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString());
        assertEquals("ENV_CONTEXT_MISMATCH", mismatchDel.path("code").asText());

        // 2. Environment disabled concurrently before transactional lock -> rejected with 409 ENVIRONMENT_NOT_ACTIVE
        jdbc.update("INSERT INTO bdp_environment (id, env_code, env_name, status, is_default) VALUES (77, 'disabled_env', 'Disabled Env', 'DISABLED', 0)");
        EnvironmentContext disabledCtx = new EnvironmentContext(77L, "disabled_env", false);
        EnvironmentContextHolder.set(disabledCtx);
        try {
            AiModelConfigUpdateRequest req = new AiModelConfigUpdateRequest();
            req.setEnvironmentId(77L);
            req.setEnvironmentCode("disabled_env");
            req.setOptVersion(0L);
            req.setProvider("disabled");
            BdpException inactivePut = assertThrows(BdpException.class, () -> runtimeConfigService.prepareValidatedUpdate(req));
            assertEquals("ENVIRONMENT_NOT_ACTIVE", inactivePut.getErrorCode());
            assertEquals(409, inactivePut.getHttpStatus());

            BdpException inactiveDel = assertThrows(BdpException.class,
                    () -> runtimeConfigService.resetToServerDefaults(0L, 77L, "disabled_env", List.of("disabled")));
            assertEquals("ENVIRONMENT_NOT_ACTIVE", inactiveDel.getErrorCode());
        } finally {
            EnvironmentContextHolder.clear();
            jdbc.update("DELETE FROM bdp_system_state WHERE state_key = 'AI_MODEL_CONFIG::77'");
            jdbc.update("DELETE FROM bdp_environment WHERE id = 77");
        }
    }

    @Test
    void liveMysqlCrossEnvironmentInitialWritesSucceedWithoutDeadlock() throws Exception {
        String mysqlUrl = System.getenv("BDP_TEST_MYSQL_URL");
        String mysqlUser = System.getenv("BDP_TEST_MYSQL_USER");
        String mysqlPassword = System.getenv("BDP_TEST_MYSQL_PASSWORD");
        Assumptions.assumeTrue(mysqlUrl != null && !mysqlUrl.isBlank(),
                "Set BDP_TEST_MYSQL_URL to run live MySQL cross-environment initial-write deadlock regression test");

        DriverManagerDataSource ds = new DriverManagerDataSource(mysqlUrl, mysqlUser, mysqlPassword);
        ds.setDriverClassName("com.mysql.cj.jdbc.Driver");
        JdbcTemplate mysqlJdbc = new JdbcTemplate(ds);
        DataSourceTransactionManager txMgr = new DataSourceTransactionManager(ds);

        List<Long> tempEnvIds = new ArrayList<>();
        List<String> tempEnvCodes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String code = "ut_ai_xenv_" + i + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            KeyHolder kh = new GeneratedKeyHolder();
            mysqlJdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO bdp_environment (env_code, env_name, status, is_default) VALUES (?, ?, 'ACTIVE', 0)",
                        Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, code);
                ps.setString(2, "Temp Cross-Env " + code);
                return ps;
            }, kh);
            tempEnvIds.add(kh.getKey().longValue());
            tempEnvCodes.add(code);
        }

        AiProperties props = new AiProperties();
        props.setProvider("ollama");
        props.getOllama().setBaseUrl("http://127.0.0.1:" + serverPort);
        props.getOllama().setAllowedHosts(List.of("127.0.0.1", "localhost"));
        props.getOllama().setModel("qwen3.5:9b");

        FeatureEnvironmentSupport envSupport = mock(FeatureEnvironmentSupport.class);
        EnvironmentContextResolver resolver = mock(EnvironmentContextResolver.class);
        FeatureActorContext adminActor = mock(FeatureActorContext.class);
        when(adminActor.isAdmin()).thenReturn(true);
        when(adminActor.currentUsername()).thenReturn("mysql-xenv-admin");

        AiRuntimeConfigService mysqlConfigSvc = new AiRuntimeConfigService(
                props,
                new SecretCipher("0123456789abcdef0123456789abcdef", false),
                envSupport,
                resolver,
                adminActor,
                mysqlJdbc,
                mapper,
                txMgr
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Long>> futures = new ArrayList<>();
            for (int idx = 0; idx < 2; idx++) {
                final long envId = tempEnvIds.get(idx);
                final String envCode = tempEnvCodes.get(idx);
                final String model = idx == 0 ? "qwen3.5:4b" : "gemma4:12b";
                futures.add(pool.submit(() -> {
                    EnvironmentContextHolder.set(new EnvironmentContext(envId, envCode, false));
                    ready.countDown();
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    try {
                        AiModelConfigUpdateRequest req = new AiModelConfigUpdateRequest();
                        req.setEnvironmentId(envId);
                        req.setEnvironmentCode(envCode);
                        req.setOptVersion(0L);
                        req.setProvider("ollama");
                        AiModelConfigUpdateRequest.OllamaPatch patch = new AiModelConfigUpdateRequest.OllamaPatch();
                        patch.setModel(model);
                        req.setOllama(patch);
                        return mysqlConfigSvc.prepareValidatedUpdate(req).optVersion();
                    } finally {
                        EnvironmentContextHolder.clear();
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertEquals(1L, futures.get(0).get(10, TimeUnit.SECONDS));
            assertEquals(1L, futures.get(1).get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            for (Long id : tempEnvIds) {
                mysqlJdbc.update("DELETE FROM bdp_system_state WHERE state_key = ?", "AI_MODEL_CONFIG::" + id);
                mysqlJdbc.update("DELETE FROM bdp_environment WHERE id = ?", id);
            }
        }
    }

    @Test
    void interruptedHeaderWaitCancelsExchangeAndPreservesInterruptFlag() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + serverPort + "/hang-headers")).GET();

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> interruptPreserved = new AtomicReference<>(false);
        Thread worker = new Thread(() -> {
            try {
                AiEndpointSecurityPolicy.sendBoundedString(
                        client, builder, AiEndpointSecurityPolicy.computeDeadlineNanos(10));
            } catch (Throwable t) {
                thrown.set(t);
                interruptPreserved.set(Thread.currentThread().isInterrupted());
            }
        });
        long t0 = System.nanoTime();
        worker.start();
        Thread.sleep(100L);
        worker.interrupt();
        worker.join(2_000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertFalse(worker.isAlive(), "Interrupted HTTP header wait must terminate promptly");
        assertInstanceOf(InterruptedException.class, thrown.get());
        assertTrue(interruptPreserved.get(), "Thread interrupt flag must be preserved");
        assertTrue(elapsedMs < 1_500L, "Interrupted wait took too long: " + elapsedMs + "ms");
    }

    @Test
    void endpointSecurityPolicyBlocksSsrfMetadataAndCleartextRemoteHttp() {
        assertFalse(AiEndpointSecurityPolicy.validate(
                "http://169.254.169.254/latest/meta-data",
                List.of("169.254.169.254"), false, "allowed").allowed());
        assertFalse(AiEndpointSecurityPolicy.validate(
                "http://api.deepseek.com/v1",
                List.of("api.deepseek.com"), true, "allowed").allowed(),
                "Non-loopback OpenAI endpoint must enforce HTTPS when requireHttpsForRemote=true");
        assertTrue(AiEndpointSecurityPolicy.validate(
                "https://api.deepseek.com/v1",
                List.of("api.deepseek.com"), true, "allowed").allowed());
        assertFalse(AiEndpointSecurityPolicy.validate(
                "https://evil.example.com/v1",
                List.of("api.deepseek.com"), true, "allowed").allowed());
        assertFalse(AiEndpointSecurityPolicy.validate(
                "http://user:pass@127.0.0.1:11434",
                List.of("127.0.0.1"), false, "allowed").allowed());
    }

    @Test
    void round3RegressionsCoverMalformedMessagesSchemaKeywordsInactiveDefaultsLargeCatalogsAndSingleStatusProbe() throws Exception {
        // R3-P2-01: Malformed completion probe messages {"content":{}} and {"role":null} MUST fail verification
        for (String badPath : List.of("/object-content-404/v1", "/null-role-404/v1")) {
            AiRuntimeConfigService.OpenAiSettings badCompletionCfg = new AiRuntimeConfigService.OpenAiSettings(
                    "http://127.0.0.1:" + serverPort + badPath,
                    "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
            var probe = openAiProvider.probeSettings(badCompletionCfg, true);
            assertTrue(probe.status().reachable());
            assertFalse(probe.status().modelAvailable(), "Malformed completion payload must be rejected for " + badPath);
        }

        // R3-P2-02: "Unsupported keyword patternProperties in json_schema" MUST NOT trigger json_object fallback
        assertFalse(OpenAiCompatibleFeatureLlmProvider.isRecognizedUnsupportedJsonSchemaFormat("""
                {
                  "error": {
                    "code": "invalid_request_error",
                    "param": "response_format",
                    "message": "Unsupported keyword patternProperties in json_schema"
                  }
                }
                """));
        assertTrue(OpenAiCompatibleFeatureLlmProvider.isRecognizedUnsupportedJsonSchemaFormat(
                "{\"error\":{\"message\":\"response_format type json_schema is not supported\"}}"));

        // R3-P2-03: Invalid 65-character INACTIVE OpenAI default must NEVER block switching to Ollama or Disabled!
        AiProperties badInactiveProps = new AiProperties();
        badInactiveProps.setProvider("openai-compatible");
        badInactiveProps.getOllama().setBaseUrl("http://127.0.0.1:" + serverPort);
        badInactiveProps.getOllama().setAllowedHosts(List.of("127.0.0.1"));
        badInactiveProps.getOllama().setModel("qwen3.5:9b");
        badInactiveProps.getOpenai().setBaseUrl("http://127.0.0.1:" + serverPort + "/v1");
        badInactiveProps.getOpenai().setAllowedHosts(List.of("127.0.0.1"));
        badInactiveProps.getOpenai().setModel(MODEL_64_CHARS + "Z"); // 65 chars!

        FeatureEnvironmentSupport envSupport = mock(FeatureEnvironmentSupport.class);
        EnvironmentContextResolver resolver = mock(EnvironmentContextResolver.class);
        AiRuntimeConfigService isolatedSvc = new AiRuntimeConfigService(
                badInactiveProps,
                new SecretCipher("0123456789abcdef0123456789abcdef", false),
                envSupport,
                resolver,
                actor,
                jdbc,
                mapper
        );
        EnvironmentContextHolder.set(new EnvironmentContext(1L, "default", true));
        try {
            AiModelConfigUpdateRequest switchToOllama = new AiModelConfigUpdateRequest();
            switchToOllama.setEnvironmentId(1L);
            switchToOllama.setEnvironmentCode("default");
            switchToOllama.setOptVersion(0L);
            switchToOllama.setProvider("ollama");
            AiModelConfigUpdateRequest.OllamaPatch ol = new AiModelConfigUpdateRequest.OllamaPatch();
            ol.setModel("qwen3.5:4b");
            switchToOllama.setOllama(ol);
            var switched = isolatedSvc.prepareValidatedUpdate(switchToOllama);
            assertEquals("ollama", switched.provider());
            assertEquals("qwen3.5:4b", switched.ollama().model());

            AiModelConfigUpdateRequest switchToDisabled = new AiModelConfigUpdateRequest();
            switchToDisabled.setEnvironmentId(1L);
            switchToDisabled.setEnvironmentCode("default");
            switchToDisabled.setOptVersion(1L);
            switchToDisabled.setProvider("disabled");
            assertEquals("disabled", isolatedSvc.prepareValidatedUpdate(switchToDisabled).provider());
        } finally {
            EnvironmentContextHolder.clear();
            jdbc.update("DELETE FROM bdp_system_state WHERE state_key = 'AI_MODEL_CONFIG::1'");
        }

        // R3-P2-04, R3-P2-05, R3-P2-06:
        // - Endpoint with NO preset model ("") STILL discovers all 210 valid models (no 200-item truncation!)
        // - Unusable 65-char discovered model ID is filtered out of discovered catalog
        AiRuntimeConfigService.OpenAiSettings unconfiguredModelLargeCatalog = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/large-catalog/v1",
                "", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        var largeOutcome = openAiProvider.probeSettings(unconfiguredModelLargeCatalog, false);
        assertTrue(largeOutcome.status().reachable());
        assertFalse(largeOutcome.status().modelAvailable(), "Empty preset model must report modelAvailable=false");
        assertEquals(212, largeOutcome.discoveredModels().size(),
                "All 210 enterprise models + distinct Model-A & model-a must be discovered; 65-char and boolean/numeric IDs filtered out");
        assertTrue(largeOutcome.discoveredModels().stream().anyMatch(m -> "enterprise-model-210".equals(m.getName())));
        assertTrue(largeOutcome.discoveredModels().stream().anyMatch(m -> "Model-A".equals(m.getName())));
        assertTrue(largeOutcome.discoveredModels().stream().anyMatch(m -> "model-a".equals(m.getName())));
        assertTrue(largeOutcome.discoveredModels().stream().noneMatch(m -> "true".equals(m.getName()) || "12345".equals(m.getName())));

        // R4-P2-06: Case-sensitive readiness check ('MODEL-A' must NOT match 'Model-A' or 'model-a')
        AiRuntimeConfigService.OpenAiSettings wrongCaseModelCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/large-catalog/v1",
                "MODEL-A", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        assertFalse(openAiProvider.probeSettings(wrongCaseModelCfg, false).status().modelAvailable(),
                "Case-sensitive model ID mismatch must not report modelAvailable=true");

        // R4-P2-01: Legacy completion shape {"choices":[{"text":""}]} without chat message must fail verification
        AiRuntimeConfigService.OpenAiSettings legacyTextCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/legacy-text-404/v1",
                "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        assertFalse(openAiProvider.probeSettings(legacyTextCfg, true).status().modelAvailable());

        // R4-P2-02: "Unsupported response_format schema constraint: oneOf" must NOT trigger json_object fallback
        assertFalse(OpenAiCompatibleFeatureLlmProvider.isRecognizedUnsupportedJsonSchemaFormat(
                "{\"error\":{\"message\":\"Unsupported response_format schema constraint: oneOf\"}}"));

        // R4-P2-03: Candidate test endpoint (POST /api/v1/ai/config/test) with blank model="" succeeds and returns discovered catalog!
        JsonNode blankModelTestResp = mapper.readTree(mvc.perform(post("/api/v1/ai/config/test")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "openai-compatible",
                                "openai", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort + "/large-catalog/v1",
                                        "model", "",
                                        "apiKey", ""
                                )
                        ))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertTrue(blankModelTestResp.path("reachable").asBoolean());
        assertFalse(blankModelTestResp.path("modelAvailable").asBoolean());
        assertEquals(212, blankModelTestResp.path("installedModels").size());

        // R5-P2-01: Missing or non-assistant role in completion probe MUST fail verification
        for (String badRolePath : List.of("/missing-role-404/v1", "/bogus-role-404/v1")) {
            AiRuntimeConfigService.OpenAiSettings badRoleCfg = new AiRuntimeConfigService.OpenAiSettings(
                    "http://127.0.0.1:" + serverPort + badRolePath,
                    "deepseek-chat", "", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
            assertFalse(openAiProvider.probeSettings(badRoleCfg, true).status().modelAvailable(),
                    "Missing/bogus role must fail verification for " + badRolePath);
        }

        // R5-P2-02, R6-P2-01, R7-P2-01, R7-P2-02, R8-P2-01..03 & R9-P2-01..02: Schema-specific & non-response_format errors rejected; genuine format rejections matched
        for (String schemaConstraintError : List.of(
                "{\"error\":{\"param\":\"response_format\",\"message\":\"Unknown response_format schema property: minLength\"}}",
                "{\"error\":{\"message\":\"The 'enum' constraint in json_schema is not supported\"}}",
                "{\"error\":{\"message\":\"minItems in json_schema is not supported\"}}",
                "{\"error\":{\"message\":\"$defs within json_schema is not supported\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema.strict\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema['strict']\"}}",
                "{\"error\":{\"param\":\"json_schema['strict']\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"error\":{\"param\":\"response_format['json_schema']\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"param\":\"json_schema['strict']\",\"error\":{\"param\":\"response_format\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"code\":\"invalid_json_schema\",\"error\":{\"code\":\"invalid_request_error\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"code\":\"json_schema_validation_error\",\"error\":{\"code\":\"invalid_request_error\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"code\":\"invalid_request_error\",\"error\":{\"code\":\"invalid_json_schema_keyword\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"type\":\"json_schema_validation_error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"code\":4294967696,\"error\":{\"message\":\"Unsupported response_format type.\"}}",
                "{\"error\":{\"code\":4294967696,\"message\":\"Unsupported response_format type.\"}}",
                "{\"message\":\"Invalid message content\",\"error\":{\"message\":\"Unsupported response_format type.\"}}",
                "{\"error\":{\"param\":\"json_schema['strict']\",\"param\":\"response_format\",\"message\":\"Unsupported response_format type.\"}}",
                "{\"error\":{\"param\":\"messages[0].content\",\"message\":\"Invalid message content: expected text or json_object.\"}}",
                "{\"error\":{\"message\":\"Invalid message content: expected text or json_object.\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema properties with default values\"}}",
                "{\"error\":{\"message\":\"Unsupported response_format type: json_schema with default values\"}}",
                "{\"error\":{\"message\":\"Unsupported response_format type: xml\"}}",
                "{\"error\":{\"message\":\"response_format.type must be one of 'text', 'json_object', or 'json_schema'.\"}}")) {
            assertFalse(OpenAiCompatibleFeatureLlmProvider.isRecognizedUnsupportedJsonSchemaFormat(schemaConstraintError),
                    "Schema constraint or non-response_format error must not trigger json_object fallback: " + schemaConstraintError);
        }
        for (String genuineFormatUnsupported : List.of(
                "{\"error\":{\"message\":\"response_format type json_schema is not supported\"}}",
                "{\"error\":{\"message\":\"Invalid parameter: 'response_format' of type 'json_schema' is not supported with this model.\"}}",
                "{\"error\":{\"message\":\"json_schema is not supported by this model\"}}",
                "{\"error\":{\"message\":\"Invalid parameter: type 'json_schema' is not supported\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema.\"}}",
                "{\"error\":{\"message\":\"This model does not support json_schema. Please use json_object instead.\"}}",
                "{\"error\":{\"message\":\"Unsupported response_format type: json_schema.\"}}",
                "{\"error\":{\"message\":\"response_format.type must be one of 'text' or 'json_object'.\"}}",
                "{\"error\":{\"message\":\"response_format must be one of ['text', 'json_object']\"}}",
                "{\"error\":{\"param\":\"response_format.type\",\"message\":\"Expected 'text' or 'json_object'.\"}}",
                "{\"error\":{\"message\":\"Invalid value for 'response_format.type': expected 'text' or 'json_object'.\"}}")) {
            assertTrue(OpenAiCompatibleFeatureLlmProvider.isRecognizedUnsupportedJsonSchemaFormat(genuineFormatUnsupported),
                    "Genuine unsupported format error must trigger json_object fallback: " + genuineFormatUnsupported);
        }

        // R5-P2-03: Candidate test on Ollama with blank model="" preserves "" (modelAvailable=false, discovered catalog returned!)
        JsonNode blankOllamaTestResp = mapper.readTree(mvc.perform(post("/api/v1/ai/config/test")
                        .header("X-BDP-Environment", "default")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "optVersion", 0,
                                "provider", "ollama",
                                "ollama", Map.of(
                                        "baseUrl", "http://127.0.0.1:" + serverPort,
                                        "model", ""
                                )
                        ))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        assertTrue(blankOllamaTestResp.path("reachable").asBoolean());
        assertFalse(blankOllamaTestResp.path("modelAvailable").asBoolean(),
                "Blank Ollama model during candidate test must not silently inherit server default");
        assertEquals("", blankOllamaTestResp.path("modelName").asText());
        assertEquals(4, blankOllamaTestResp.path("installedModels").size());

        // R3-P2-05: HTTP 401 probe on OpenAI endpoint must NEVER reinsert configured model into usable catalog
        AiRuntimeConfigService.OpenAiSettings authFailCfg = new AiRuntimeConfigService.OpenAiSettings(
                "http://127.0.0.1:" + serverPort + "/v1",
                "deepseek-chat", "sk-wrong-key", 5, 2, 0.0, 512, "json_schema", false, List.of("127.0.0.1"));
        AiRuntimeConfigService.EffectiveAiConfig snapWithAuthFailOpenAi = new AiRuntimeConfigService.EffectiveAiConfig(
                1L, "default", "RUNTIME_OVERRIDE", 1L, "admin", "now", "ollama",
                new AiRuntimeConfigService.OllamaSettings("http://127.0.0.1:" + serverPort, "qwen3.5:9b",
                        10, 4, 8192, 0.0, false, List.of("127.0.0.1")),
                authFailCfg
        );
        var unifiedWithAuthFail = router.probeStatusAndAllUsableModels(snapWithAuthFailOpenAi);
        assertTrue(unifiedWithAuthFail.discoveredModels().stream()
                .noneMatch(m -> "openai-compatible".equals(m.getProviderId())),
                "401 OpenAI endpoint must not inject unusable configured model into unified catalog");

        // R3-P2-09: GET /api/v1/ai/status probes active Ollama endpoint ONCE (never twice!)
        ollamaTagsCalls.set(0);
        mvc.perform(get("/api/v1/ai/status")).andExpect(status().isOk());
        assertEquals(1, ollamaTagsCalls.get(), "Status discovery must not duplicate active-provider catalog requests");
    }
}
