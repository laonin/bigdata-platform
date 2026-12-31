package com.bdp.feature.ai.cli;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Shared provider selection and fail-closed policy across both AI Feature Studio ({@code feature})
 * and SQL Script Assistant ({@code sql}).
 * Keeps {@code ollama} as the default and enforces machine gate, explicit consent, environment match,
 * permissions, and availability before allowing any local CLI provider.
 */
public final class LocalProviderPolicy {
    public static final String PROVIDER_OLLAMA = "ollama";
    public static final String PROVIDER_AGY = "agy";
    public static final String PROVIDER_CODEX_CLI = "codex-cli";
    public static final String PROVIDER_CLAUDE_CLI = "claude-cli";

    private static final Set<String> PROVIDERS = Set.of(
            PROVIDER_OLLAMA, PROVIDER_AGY, "codex", PROVIDER_CODEX_CLI, "claude", PROVIDER_CLAUDE_CLI);
    private static final Set<String> CLI_PROVIDERS = Set.of(
            PROVIDER_AGY, "codex", PROVIDER_CODEX_CLI, "claude", PROVIDER_CLAUDE_CLI);

    private LocalProviderPolicy() {}

    public record Context(
            long environmentId,
            long configuredEnvironmentId,
            String entry,
            boolean allowed,
            boolean cliEnabled,
            boolean consent,
            boolean synthetic,
            Set<String> enabled,
            Set<String> healthy
    ) {
        public Context {
            enabled = copySet(enabled);
            healthy = copySet(healthy);
        }
    }

    public record Decision(boolean allowed, String provider, String reason) {}

    public static Decision select(Context ctx, String requested) {
        if (ctx == null) {
            return deny("CONTEXT_MISSING");
        }
        if (ctx.environmentId() <= 0 || ctx.configuredEnvironmentId() <= 0
                || ctx.environmentId() != ctx.configuredEnvironmentId()) {
            return deny("ENVIRONMENT_INVALID");
        }
        if (!"feature".equals(ctx.entry()) && !"sql".equals(ctx.entry())) {
            return deny("ENTRY_INVALID");
        }
        if (!ctx.allowed()) {
            return deny("PERMISSION_DENIED");
        }
        if (ctx.enabled() == null || ctx.healthy() == null) {
            return deny("PROVIDER_SET_MISSING");
        }
        String provider = (requested == null || requested.isEmpty()) ? PROVIDER_OLLAMA : requested;
        if (!PROVIDERS.contains(provider)) {
            return deny("PROVIDER_INVALID");
        }
        if (CLI_PROVIDERS.contains(provider)) {
            if (!ctx.cliEnabled()) {
                return deny("CLI_DISABLED");
            }
            if (!ctx.consent()) {
                return deny("CONSENT_REQUIRED");
            }
            if (!ctx.synthetic()) {
                return deny("SYNTHETIC_REQUIRED");
            }
        }
        if (!containsProvider(ctx.enabled(), provider)) {
            return deny("PROVIDER_DISABLED");
        }
        if (!containsProvider(ctx.healthy(), provider)) {
            return deny("PROVIDER_UNHEALTHY");
        }
        return new Decision(true, provider, "");
    }

    public static boolean isCliProvider(String provider) {
        if (provider == null) {
            return false;
        }
        return CLI_PROVIDERS.contains(provider.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Maps both short CLI keys ({@code codex}, {@code claude}) and canonical product IDs
     * ({@code codex-cli}, {@code claude-cli}) to canonical product IDs.
     */
    public static String canonicalProviderId(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "ollama" -> PROVIDER_OLLAMA;
            case "agy" -> PROVIDER_AGY;
            case "codex", "codex-cli" -> PROVIDER_CODEX_CLI;
            case "claude", "claude-cli" -> PROVIDER_CLAUDE_CLI;
            default -> null;
        };
    }

    /**
     * Maps canonical or short CLI provider IDs to the short transport key ({@code agy}, {@code codex}, {@code claude}).
     */
    public static String cliKey(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "agy" -> "agy";
            case "codex", "codex-cli" -> "codex";
            case "claude", "claude-cli" -> "claude";
            default -> null;
        };
    }

    private static boolean containsProvider(Set<String> set, String provider) {
        if (set.contains(provider)) {
            return true;
        }
        String canonical = canonicalProviderId(provider);
        if (canonical != null && set.contains(canonical)) {
            return true;
        }
        String shortKey = cliKey(provider);
        return shortKey != null && set.contains(shortKey);
    }

    private static Decision deny(String reason) {
        return new Decision(false, "", reason);
    }

    private static Set<String> copySet(Set<String> source) {
        return source == null ? null : Collections.unmodifiableSet(new HashSet<>(source));
    }
}
