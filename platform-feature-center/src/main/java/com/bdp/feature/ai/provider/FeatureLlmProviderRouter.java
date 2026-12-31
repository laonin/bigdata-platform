package com.bdp.feature.ai.provider;

import com.bdp.feature.ai.cli.LocalProviderPolicy;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiDiscoveredModelDto;
import com.bdp.feature.ai.service.AiRuntimeConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Resolves and binds an immutable per-operation {@link BoundProvider} snapshot so provider selection,
 * model identification, and HTTP inference execution always use one consistent configuration revision.
 */
@Component
public class FeatureLlmProviderRouter {

    /**
     * Immutable execution handle bound to a single resolved configuration snapshot.
     * Any concurrent runtime provider/model update takes effect on subsequent bound operations
     * without tearing an in-flight operation across mixed revisions.
     */
    public interface BoundProvider {
        String providerId();
        String modelName();
        FeatureLlmProvider.LlmChatResult chatStructured(
                List<FeatureLlmProvider.LlmMessage> messages,
                Map<String, Object> jsonSchema);
    }

    public record ProbeOutcome(
            FeatureLlmProvider.LlmProviderStatus status,
            List<AiDiscoveredModelDto> discoveredModels
    ) {}

    private final AiProperties properties;
    private final AiRuntimeConfigService runtimeConfigService;
    private final Map<String, FeatureLlmProvider> providersById = new LinkedHashMap<>();

    public FeatureLlmProviderRouter(AiProperties properties, List<FeatureLlmProvider> providers) {
        this(properties, null, providers);
    }

    @Autowired
    public FeatureLlmProviderRouter(AiProperties properties,
                                    @Autowired(required = false) AiRuntimeConfigService runtimeConfigService,
                                    List<FeatureLlmProvider> providers) {
        this.properties = properties;
        this.runtimeConfigService = runtimeConfigService;
        for (FeatureLlmProvider p : providers) {
            providersById.put(p.providerId().toLowerCase(Locale.ROOT), p);
        }
    }

    public BoundProvider bindActiveProvider() {
        if (runtimeConfigService != null) {
            return bindSnapshot(runtimeConfigService.resolveEffectiveConfig());
        }
        String configured = properties.getProvider() == null
                ? "disabled"
                : properties.getProvider().trim().toLowerCase(Locale.ROOT);
        FeatureLlmProvider p = providerById(configured);
        return new BoundProvider() {
            @Override public String providerId() { return p.providerId(); }
            @Override public String modelName() { return p.modelName(); }
            @Override public FeatureLlmProvider.LlmChatResult chatStructured(
                    List<FeatureLlmProvider.LlmMessage> messages, Map<String, Object> jsonSchema) {
                return p.chatStructured(messages, jsonSchema);
            }
        };
    }

    public enum Destination { DISABLED, LOOPBACK, LOCAL_ONLY, MAY_LEAVE, UNKNOWN }

    // Inspect the actual adapter and the same immutable settings used for inference.
    // No DNS or provider probe. A loopback first hop says nothing about forwarding.
    // Local CLI binaries invoke cloud-hosted models and are ALWAYS classified as MAY_LEAVE.
    public Destination destination(AiRuntimeConfigService.EffectiveAiConfig snapshot) {
        FeatureLlmProvider adapter = providerById(snapshot.provider());
        if (adapter instanceof LocalCliFeatureLlmProvider) return Destination.MAY_LEAVE;
        if (adapter instanceof OllamaFeatureLlmProvider) return classifyEndpoint(snapshot.ollama().baseUrl());
        if (adapter instanceof OpenAiCompatibleFeatureLlmProvider) return classifyEndpoint(snapshot.openai().baseUrl());
        if (adapter instanceof DisabledFeatureLlmProvider) return Destination.DISABLED;
        return adapter.isLocalOnly() ? Destination.LOCAL_ONLY : Destination.UNKNOWN;
    }

    static Destination classifyEndpoint(String url) {
        if (url == null || url.isBlank()) return Destination.UNKNOWN;
        try {
            var uri = java.net.URI.create(url.trim());
            if (uri.getHost() == null || uri.getUserInfo() != null ||
                    !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
                return Destination.UNKNOWN;
            return AiEndpointSecurityPolicy.isLoopbackUrl(url) ? Destination.LOOPBACK : Destination.MAY_LEAVE;
        } catch (IllegalArgumentException invalid) {
            return Destination.UNKNOWN;
        }
    }

    public BoundProvider bindSnapshot(AiRuntimeConfigService.EffectiveAiConfig snapshot) {
        FeatureLlmProvider p = providerById(snapshot.provider());
        if (p instanceof OllamaFeatureLlmProvider ollamaProvider) {
            final AiRuntimeConfigService.OllamaSettings pinned = snapshot.ollama();
            return new BoundProvider() {
                @Override public String providerId() { return ollamaProvider.providerId(); }
                @Override public String modelName() { return pinned.model(); }
                @Override public FeatureLlmProvider.LlmChatResult chatStructured(
                        List<FeatureLlmProvider.LlmMessage> messages, Map<String, Object> jsonSchema) {
                    return ollamaProvider.chatStructuredWithSettings(pinned, messages, jsonSchema);
                }
            };
        }
        if (p instanceof OpenAiCompatibleFeatureLlmProvider openAiProvider) {
            final AiRuntimeConfigService.OpenAiSettings pinned = snapshot.openai();
            return new BoundProvider() {
                @Override public String providerId() { return openAiProvider.providerId(); }
                @Override public String modelName() { return pinned.model(); }
                @Override public FeatureLlmProvider.LlmChatResult chatStructured(
                        List<FeatureLlmProvider.LlmMessage> messages, Map<String, Object> jsonSchema) {
                    return openAiProvider.chatStructuredWithSettings(pinned, messages, jsonSchema);
                }
            };
        }
        if (p instanceof LocalCliFeatureLlmProvider cliProvider) {
            final String pinnedModel = resolveCliModel(snapshot, cliProvider);
            return new BoundProvider() {
                @Override public String providerId() { return cliProvider.providerId(); }
                @Override public String modelName() { return pinnedModel; }
                @Override public FeatureLlmProvider.LlmChatResult chatStructured(
                        List<FeatureLlmProvider.LlmMessage> messages, Map<String, Object> jsonSchema) {
                    return cliProvider.chatStructuredWithModel(pinnedModel, messages, jsonSchema);
                }
            };
        }
        final String pinnedId = p.providerId();
        final String pinnedModel = p.modelName();
        return new BoundProvider() {
            @Override public String providerId() { return pinnedId; }
            @Override public String modelName() { return pinnedModel; }
            @Override public FeatureLlmProvider.LlmChatResult chatStructured(
                    List<FeatureLlmProvider.LlmMessage> messages, Map<String, Object> jsonSchema) {
                return p.chatStructured(messages, jsonSchema);
            }
        };
    }

    public FeatureLlmProvider activeProvider() {
        String configured;
        if (runtimeConfigService != null) {
            configured = runtimeConfigService.resolveEffectiveConfig().provider();
        } else {
            configured = properties.getProvider() == null
                    ? "disabled"
                    : properties.getProvider().trim().toLowerCase(Locale.ROOT);
        }
        return providerById(configured);
    }

    public FeatureLlmProvider providerById(String providerId) {
        String key = providerId == null ? "disabled" : providerId.trim().toLowerCase(Locale.ROOT);
        FeatureLlmProvider provider = providersById.get(key);
        if (provider == null) {
            throw new LlmInvocationException(
                    "LLM_UNKNOWN_PROVIDER",
                    "Configured AI provider '" + key + "' is not registered. Available providers: "
                            + providersById.keySet(),
                    503
            );
        }
        return provider;
    }

    public ProbeOutcome probeCandidate(AiRuntimeConfigService.EffectiveAiConfig candidate) {
        return probeCandidate(candidate, false);
    }

    public ProbeOutcome probeCandidate(AiRuntimeConfigService.EffectiveAiConfig candidate,
                                       boolean allowCompletionProbe) {
        FeatureLlmProvider p = providerById(candidate.provider());
        if (p instanceof OllamaFeatureLlmProvider ollamaProvider) {
            return ollamaProvider.probeSettings(candidate.ollama());
        }
        if (p instanceof OpenAiCompatibleFeatureLlmProvider openAiProvider) {
            return openAiProvider.probeSettings(candidate.openai(), allowCompletionProbe);
        }
        if (p instanceof LocalCliFeatureLlmProvider cliProvider) {
            String activeModel = resolveCliModel(candidate, cliProvider);
            return new ProbeOutcome(
                    cliProvider.checkStatus(activeModel),
                    normalizeActiveFlags(cliProvider.listModels(), true, activeModel));
        }
        return new ProbeOutcome(p.checkStatus(), p.listModels());
    }

    public List<AiDiscoveredModelDto> listModelsForSnapshot(AiRuntimeConfigService.EffectiveAiConfig snapshot,
                                                            String requestedProviderId) {
        if (requestedProviderId == null || requestedProviderId.isBlank()
                || "all".equalsIgnoreCase(requestedProviderId.trim())) {
            return probeStatusAndAllUsableModels(snapshot).discoveredModels();
        }
        String targetId = requestedProviderId.trim().toLowerCase(Locale.ROOT);
        FeatureLlmProvider p = providerById(targetId);
        long deadlineNanos = computeSharedDiscoveryDeadline(snapshot);
        if (p instanceof OllamaFeatureLlmProvider ollamaProvider) {
            return normalizeActiveFlags(
                    ollamaProvider.probeSettings(snapshot.ollama(), deadlineNanos).discoveredModels(),
                    "ollama".equals(snapshot.provider()),
                    snapshot.ollama().model());
        }
        if (p instanceof OpenAiCompatibleFeatureLlmProvider openAiProvider) {
            return normalizeActiveFlags(
                    openAiProvider.probeSettings(snapshot.openai(), false, deadlineNanos).discoveredModels(),
                    "openai-compatible".equals(snapshot.provider()),
                    snapshot.openai().model());
        }
        if (p instanceof LocalCliFeatureLlmProvider cliProvider) {
            String activeModel = resolveCliModel(snapshot, cliProvider);
            return normalizeActiveFlags(
                    cliProvider.listModels(),
                    cliProvider.providerId().equals(snapshot.provider()),
                    activeModel);
        }
        return p.listModels();
    }

    /**
     * Probes the active provider ONCE for readiness + catalog AND probes any secondary configured
     * provider ONCE within a single shared discovery deadline so {@code GET /api/v1/ai/status} and
     * {@code GET /api/v1/ai/models} never duplicate active-provider HTTP requests or exceed one budget.
     */
    public ProbeOutcome probeStatusAndAllUsableModels(AiRuntimeConfigService.EffectiveAiConfig snapshot) {
        long sharedDeadlineNanos = computeSharedDiscoveryDeadline(snapshot);
        String activeProviderId = snapshot.provider();

        FeatureLlmProvider.LlmProviderStatus activeStatus = null;
        java.util.LinkedHashMap<String, AiDiscoveredModelDto> dedup = new java.util.LinkedHashMap<>();

        // 1. Probe active provider first so its readiness always gets priority within the shared deadline
        FeatureLlmProvider activeProvider = providerById(activeProviderId);
        if (activeProvider instanceof OllamaFeatureLlmProvider ollamaActive) {
            ProbeOutcome olOutcome = ollamaActive.probeSettings(snapshot.ollama(), sharedDeadlineNanos);
            activeStatus = olOutcome.status();
            appendCatalogEntries(dedup, normalizeActiveFlags(
                    olOutcome.discoveredModels(), true, snapshot.ollama().model()));
        } else if (activeProvider instanceof OpenAiCompatibleFeatureLlmProvider openAiActive) {
            ProbeOutcome oaOutcome = openAiActive.probeSettings(snapshot.openai(), false, sharedDeadlineNanos);
            activeStatus = oaOutcome.status();
            appendCatalogEntries(dedup, normalizeActiveFlags(
                    oaOutcome.discoveredModels(), true, snapshot.openai().model()));
        } else if (activeProvider instanceof LocalCliFeatureLlmProvider cliActive) {
            String activeModel = resolveCliModel(snapshot, cliActive);
            activeStatus = cliActive.checkStatus(activeModel);
            appendCatalogEntries(dedup, normalizeActiveFlags(
                    cliActive.listModels(), true, activeModel));
        } else {
            activeStatus = activeProvider.checkStatus();
        }

        // 2. Probe non-active configured providers using remaining time from the SAME shared deadline
        if (!"ollama".equals(activeProviderId) && System.nanoTime() < sharedDeadlineNanos) {
            FeatureLlmProvider ollama = providersById.get("ollama");
            if (ollama instanceof OllamaFeatureLlmProvider ollamaSecondary
                    && snapshot.ollama() != null
                    && snapshot.ollama().baseUrl() != null && !snapshot.ollama().baseUrl().isBlank()) {
                ProbeOutcome olSecondary = ollamaSecondary.probeSettings(snapshot.ollama(), sharedDeadlineNanos);
                appendCatalogEntries(dedup, normalizeActiveFlags(
                        olSecondary.discoveredModels(), false, snapshot.ollama().model()));
            }
        }
        if (!"openai-compatible".equals(activeProviderId) && System.nanoTime() < sharedDeadlineNanos) {
            FeatureLlmProvider openAi = providersById.get("openai-compatible");
            if (openAi instanceof OpenAiCompatibleFeatureLlmProvider openAiSecondary
                    && snapshot.openai() != null
                    && snapshot.openai().baseUrl() != null && !snapshot.openai().baseUrl().isBlank()) {
                ProbeOutcome oaSecondary = openAiSecondary.probeSettings(snapshot.openai(), false, sharedDeadlineNanos);
                appendCatalogEntries(dedup, normalizeActiveFlags(
                        oaSecondary.discoveredModels(), false, snapshot.openai().model()));
            }
        }
        if (properties.getLocalCli() != null && properties.getLocalCli().isEnabled()) {
            for (FeatureLlmProvider p : providersById.values()) {
                if (p instanceof LocalCliFeatureLlmProvider cliProvider
                        && !cliProvider.providerId().equals(activeProviderId)) {
                    String secondaryModel = resolveCliModel(snapshot, cliProvider);
                    appendCatalogEntries(dedup, normalizeActiveFlags(
                            cliProvider.listModels(), false, secondaryModel));
                }
            }
        }

        return new ProbeOutcome(activeStatus, List.copyOf(dedup.values()));
    }

    private static String resolveCliModel(AiRuntimeConfigService.EffectiveAiConfig snapshot,
                                          LocalCliFeatureLlmProvider cliProvider) {
        String configured = snapshot == null ? "" : snapshot.cliModelFor(cliProvider.providerId());
        return (configured == null || configured.isBlank()) ? cliProvider.modelName() : configured.trim();
    }

    private static long computeSharedDiscoveryDeadline(AiRuntimeConfigService.EffectiveAiConfig snapshot) {
        int ollamaConnect = snapshot.ollama() == null ? 5 : Math.max(4, snapshot.ollama().connectTimeoutSeconds());
        int openAiBudget = snapshot.openai() == null ? 8 : Math.max(4, Math.min(snapshot.openai().timeoutSeconds(),
                Math.max(8, snapshot.openai().connectTimeoutSeconds() * 2)));
        return AiEndpointSecurityPolicy.computeDeadlineNanos(Math.max(ollamaConnect, openAiBudget));
    }

    private static void appendCatalogEntries(java.util.LinkedHashMap<String, AiDiscoveredModelDto> dedup,
                                             List<AiDiscoveredModelDto> entries) {
        for (AiDiscoveredModelDto m : entries) {
            if (!AiRuntimeConfigService.isValidModelIdentifier(m.getName())) {
                continue;
            }
            dedup.putIfAbsent(m.getProviderId() + "::" + m.getName(), m);
        }
    }

    private static List<AiDiscoveredModelDto> normalizeActiveFlags(List<AiDiscoveredModelDto> models,
                                                                   boolean providerIsActive,
                                                                   String activeModelName) {
        if (models == null || models.isEmpty()) {
            return List.of();
        }
        java.util.ArrayList<AiDiscoveredModelDto> out = new java.util.ArrayList<>(models.size());
        for (AiDiscoveredModelDto m : models) {
            boolean isActive = providerIsActive
                    && activeModelName != null
                    && activeModelName.trim().equals(m.getName());
            out.add(new AiDiscoveredModelDto(
                    m.getName(),
                    m.getProviderId(),
                    m.getFamily(),
                    m.getParameterSize(),
                    m.getQuantizationLevel(),
                    m.getSizeBytes(),
                    m.getModifiedAt(),
                    isActive
            ));
        }
        return List.copyOf(out);
    }

    public List<String> availableProviderIds() {
        boolean cliEnabled = properties.getLocalCli() != null && properties.getLocalCli().isEnabled();
        List<String> out = new ArrayList<>();
        for (String id : providersById.keySet()) {
            if (LocalProviderPolicy.isCliProvider(id) && !cliEnabled) {
                continue;
            }
            out.add(id);
        }
        return List.copyOf(out);
    }
}
