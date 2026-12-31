package com.bdp.server.scriptassistant;

import com.bdp.feature.ai.provider.AiEndpointSecurityPolicy;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import com.bdp.feature.ai.service.AiRuntimeConfigService.OllamaSettings;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.bdp.server.scriptassistant.LocalScriptAssistant.JSON;
import static com.bdp.server.scriptassistant.LocalScriptAssistant.invalidOutput;
import static com.bdp.server.scriptassistant.LocalScriptAssistant.localOnly;

@Component
class LocalOllamaClient {
    private final Map<Integer, HttpClient> clients = new ConcurrentHashMap<>();

    JsonNode chat(OllamaSettings settings, Map<String, ?> input) throws IOException, InterruptedException {
        URI base = endpoint(settings);
        int connectSeconds = Math.min(5, Math.max(1, settings.connectTimeoutSeconds()));
        HttpClient http = clients.computeIfAbsent(connectSeconds, seconds -> HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(seconds))
                .proxy(HttpClient.Builder.NO_PROXY)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build());
        long deadline = AiEndpointSecurityPolicy.computeDeadlineNanos(Math.min(60, settings.timeoutSeconds()));
        String model = settings.model().trim();

        // A loopback daemon may have remote model aliases. Verify local metadata before sending user text.
        JsonNode info = post(http, base.resolve("/api/show"), Map.of("model", model), deadline);
        if (info.has("remote_host") || info.has("remote_model") || !info.path("model_info").isObject()
                || info.path("model_info").isEmpty()) {
            throw localOnly();
        }
        Map<String, Object> payload = new HashMap<>(input);
        payload.put("model", model);
        return post(http, base.resolve("/api/chat"), payload, deadline);
    }

    private static URI endpoint(OllamaSettings settings) {
        var check = AiEndpointSecurityPolicy.validate(settings.baseUrl(), settings.allowedHosts(),
                true, "bdp.ai.ollama.allowed-hosts");
        if (!check.allowed() || !check.loopback()
                || !AiRuntimeConfigService.isValidModelIdentifier(settings.model())
                || !settings.model().trim().matches("[a-zA-Z0-9_][a-zA-Z0-9._-]*(/[a-zA-Z0-9._-]+)*(:[a-zA-Z0-9._-]+)?")
                || settings.model().trim().matches("(?i).*(?:-cloud|:cloud)(?:$|:.*)")) {
            throw localOnly();
        }
        URI base = check.normalizedUri();
        if (!base.getPath().isEmpty() && !"/".equals(base.getPath())) throw localOnly();
        if (!"localhost".equalsIgnoreCase(base.getHost())) return base;

        // Keep localhost on IPv4 even when the JVM prefers IPv6. No host lookup or reverse DNS.
        try {
            InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
            return new URI(base.getScheme(), null, loopback.getHostAddress(), base.getPort(), null, null, null);
        } catch (UnknownHostException | URISyntaxException invalidEndpoint) {
            throw localOnly();
        }
    }

    private JsonNode post(HttpClient http, URI uri, Map<String, ?> payload, long deadline)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(payload)));
        var result = send(http, request, deadline);
        if (result.statusCode() == 404) throw localOnly();
        if (result.statusCode() != 200) throw new IOException();
        if (result.body().length() > 128 * 1024) throw invalidOutput();
        try {
            JsonNode response = JSON.readTree(result.body());
            if (response == null || !response.isObject() || response.has("error")) throw invalidOutput();
            return response;
        } catch (JsonProcessingException ignored) {
            throw invalidOutput();
        }
    }

    AiEndpointSecurityPolicy.BoundedHttpResponse send(HttpClient http, HttpRequest.Builder request, long deadline)
            throws IOException, InterruptedException {
        return AiEndpointSecurityPolicy.sendBoundedString(http, request, deadline);
    }
}
