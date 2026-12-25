package com.bdp.feature;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.provider.OllamaFeatureLlmProvider;
import com.bdp.feature.ai.provider.LlmInvocationException;
import com.bdp.feature.service.FeatureActorConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class FeaturePolicyTest {
    @Test void ollamaHostAllowlistBlocksUnapprovedHostsAndUserInfo() {
        var properties = new AiProperties();
        assertTrue(properties.getOllama().getAllowedHosts().isEmpty());
        assertTrue(properties.getOllama().getBaseUrl().isBlank());
        var provider = new OllamaFeatureLlmProvider(properties,new ObjectMapper());
        properties.getOllama().setBaseUrl("http://not-allowed.invalid:11434");
        assertFalse(provider.checkStatus().reachable());
        assertEquals("OLLAMA_HOST_NOT_ALLOWED",assertThrows(LlmInvocationException.class,
                () -> provider.chatStructured(List.of(),Map.of())).getErrorCode());
        properties.getOllama().setBaseUrl("http://user:password@localhost:11434");
        assertFalse(provider.checkStatus().reachable());
        properties.getOllama().setBaseUrl("http://localhost:11434");
        properties.getOllama().setAllowedHosts(List.of("internal-ollama.example"));
        assertFalse(provider.checkStatus().reachable());
    }
    @Test void actorFallbackGrantsAdminOnlyWhenSecurityIsDisabled() {
        var configuration = new FeatureActorConfiguration();
        assertTrue(configuration.featureActorContext(false).isAdmin());
        assertFalse(configuration.featureActorContext(true).isAdmin());
        assertNull(configuration.featureActorContext(true).currentUserId());
    }

    @Test void llmResponseBodyAndParserDetailsAreNeverDisclosed() throws Exception {
        var mapper = new ObjectMapper();
        var validator = new com.bdp.feature.ai.service.StructuredIntentValidator(mapper);
        var malformed = assertThrows(LlmInvocationException.class,
                () -> validator.parseStrictJson("{\"action\":\"private-marker\"}","test","model"));
        assertFalse(malformed.getMessage().contains("private-marker"));
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost",0),0);
        server.createContext("/api/chat", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"error\":\"private-marker\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(500,body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getOllama().setAllowedHosts(List.of("localhost"));
            properties.getOllama().setBaseUrl("http://localhost:" + server.getAddress().getPort());
            var provider = new OllamaFeatureLlmProvider(properties,mapper);
            var ex = assertThrows(LlmInvocationException.class,() -> provider.chatStructured(List.of(),Map.of()));
            assertEquals("LLM_HTTP_ERROR",ex.getErrorCode());
            assertFalse(ex.getMessage().contains("private-marker"));
        } finally { server.stop(0); }
    }
}
