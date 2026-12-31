package com.bdp.feature.ai.cli;

import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiCliProviderDto;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/**
 * Shared runtime executor wiring {@link LocalProviderPolicy}, {@link AssistantRoute},
 * {@link AssistantCliPort}, {@link LocalCliTransport}, and {@link LocalCliBinaryDiscovery}
 * for both AI Feature Studio ({@code feature}) and SQL Script Assistant ({@code sql}).
 */
@Component
public class LocalCliAssistantExecutor {

    private final AiProperties properties;
    private final LocalCliBinaryDiscovery discovery;
    private final LocalCliTransport.ProcessStarter processStarter;
    private final Map<String, String> safeEnv;
    private final Semaphore sharedSlots;

    @Autowired
    public LocalCliAssistantExecutor(AiProperties properties, LocalCliBinaryDiscovery discovery) {
        this(properties, discovery, ProcessBuilder::start, LocalCliTransport.safeRuntimeEnv(System.getenv()));
    }

    public LocalCliAssistantExecutor(AiProperties properties,
                                     LocalCliBinaryDiscovery discovery,
                                     LocalCliTransport.ProcessStarter processStarter,
                                     Map<String, String> safeEnv) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.discovery = Objects.requireNonNull(discovery, "discovery");
        this.processStarter = Objects.requireNonNull(processStarter, "processStarter");
        this.safeEnv = safeEnv == null ? Map.of() : Map.copyOf(safeEnv);
        int maxConc = properties.getLocalCli() == null ? LocalCliTransport.DEFAULT_MAX_CONCURRENCY
                : Math.max(1, Math.min(32, properties.getLocalCli().getMaxConcurrency()));
        this.sharedSlots = new Semaphore(maxConc);
    }

    public boolean isMachineGateEnabled() {
        return discovery.isMachineGateEnabled();
    }

    public LocalCliBinaryDiscovery.DetectedCli detect(String providerId) {
        return discovery.detect(providerId);
    }

    public List<AiCliProviderDto> listCliProviders() {
        return listCliProviders(null);
    }

    public List<AiCliProviderDto> listCliProviders(Function<String, String> effectiveModelResolver) {
        boolean gateEnabled = discovery.isMachineGateEnabled();
        List<AiCliProviderDto> out = new ArrayList<>();
        for (LocalCliBinaryDiscovery.DetectedCli cli : discovery.detectAll()) {
            boolean provEnabled = gateEnabled && discovery.isProviderFlagEnabled(cli.providerId());
            String resolvedModel = cli.defaultModel();
            if (effectiveModelResolver != null) {
                String overridden = effectiveModelResolver.apply(cli.providerId());
                if (overridden != null && !overridden.isBlank()) {
                    resolvedModel = overridden.trim();
                }
            }
            List<String> models = cli.models();
            if (LocalCliBinaryDiscovery.isValidCliModelToken(resolvedModel) && !models.contains(resolvedModel)) {
                List<String> extended = new ArrayList<>(models);
                extended.add(resolvedModel);
                models = List.copyOf(extended);
            }
            out.add(new AiCliProviderDto(
                    cli.providerId(),
                    cli.displayName(),
                    resolvedModel,
                    provEnabled,
                    cli.available(),
                    false,
                    "MAY_LEAVE",
                    cli.endpointSummary(),
                    cli.disclosure(),
                    models
            ));
        }
        return List.copyOf(out);
    }

    public AssistantRoute.Outcome executeCli(long environmentId,
                                             long configuredEnvironmentId,
                                             String entry,
                                             String providerId,
                                             boolean allowed,
                                             boolean consent,
                                             boolean approvedForCliEgress,
                                             String prompt) {
        return executeCli(environmentId, configuredEnvironmentId, entry, providerId, null,
                allowed, consent, approvedForCliEgress, prompt);
    }

    public AssistantRoute.Outcome executeCli(long environmentId,
                                             long configuredEnvironmentId,
                                             String entry,
                                             String providerId,
                                             String requestedModel,
                                             boolean allowed,
                                             boolean consent,
                                             boolean approvedForCliEgress,
                                             String prompt) {
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null || LocalProviderPolicy.PROVIDER_OLLAMA.equals(canonical)) {
            return new AssistantRoute.Outcome(false, "", "", "PROVIDER_INVALID");
        }
        String effectiveModel = (requestedModel != null && !requestedModel.isBlank())
                ? requestedModel.trim()
                : discovery.defaultModelFor(canonical);
        if (!LocalCliBinaryDiscovery.isValidCliModelToken(effectiveModel)) {
            return new AssistantRoute.Outcome(false, "", "", "MODEL_INVALID");
        }
        boolean gateEnabled = discovery.isMachineGateEnabled();
        Set<String> enabled = new LinkedHashSet<>();
        Set<String> healthy = new LinkedHashSet<>();
        Map<String, Path> resolvedExes = discovery.resolvedExecutables();
        for (LocalCliBinaryDiscovery.DetectedCli cli : discovery.detectAll()) {
            if (gateEnabled && discovery.isProviderFlagEnabled(cli.providerId())) {
                enabled.add(cli.providerId());
                enabled.add(cli.cliKey());
            }
            if (cli.available() && cli.executablePath() != null) {
                healthy.add(cli.providerId());
                healthy.add(cli.cliKey());
            }
        }
        LocalProviderPolicy.Context ctx = new LocalProviderPolicy.Context(
                environmentId,
                configuredEnvironmentId,
                entry,
                allowed,
                gateEnabled,
                consent,
                approvedForCliEgress,
                enabled,
                healthy
        );
        LocalProviderPolicy.Decision decision = LocalProviderPolicy.select(ctx, canonical);
        if (!decision.allowed()) {
            return new AssistantRoute.Outcome(false, "", "", decision.reason());
        }
        if (resolvedExes.isEmpty()) {
            return new AssistantRoute.Outcome(false, "", "", "PROVIDER_UNHEALTHY");
        }
        if (!sharedSlots.tryAcquire()) {
            return new AssistantRoute.Outcome(false, "", "", "CLI_BUSY");
        }
        try {
            int timeoutSec = properties.getLocalCli() == null ? 75
                    : Math.max(5, Math.min(300, properties.getLocalCli().getTimeoutSeconds()));
            String agyModel = discovery.defaultModelFor(LocalProviderPolicy.PROVIDER_AGY);
            LocalCliTransport transport = new LocalCliTransport(
                    resolvedExes,
                    safeEnv,
                    Duration.ofSeconds(timeoutSec),
                    processStarter,
                    1,
                    agyModel
            );
            AssistantRoute route = new AssistantRoute(
                    (p, e, pr) -> { throw new IllegalStateException("Silent fallback to native provider is forbidden"); },
                    new AssistantCliPort(transport, effectiveModel)
            );
            return route.dispatch(ctx, canonical, prompt);
        } finally {
            sharedSlots.release();
        }
    }
}
