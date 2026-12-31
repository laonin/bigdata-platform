package com.bdp.feature.ai.cli;

import com.bdp.feature.ai.config.AiProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Fixed, non-user-editable binary discovery for allowlisted local CLI assistants
 * ({@code agy}, {@code codex-cli}, {@code claude-cli}).
 *
 * Security invariants:
 * - Never accepts user-supplied executable paths or shell scripts (.bat/.cmd/.ps1/.sh).
 * - Never reads or exposes user login credentials, OAuth tokens, or auth files.
 * - Never modifies user CLI login state or invokes external processes during discovery.
 * - Handles Claude's npm wrapper pointing to a missing outer bin by locating the inner native executable.
 */
@Component
public class LocalCliBinaryDiscovery {

    public static final String CLOUD_DISCLOSURE =
            "Invoked via local CLI binary, but prompts are processed by cloud-hosted models and may incur network transmission and quota/billing.";

    public record DetectedCli(
            String providerId,
            String cliKey,
            String displayName,
            String defaultModel,
            boolean available,
            Path executablePath,
            String endpointSummary,
            String disclosure,
            List<String> models
    ) {
        public DetectedCli {
            models = models == null ? List.of() : List.copyOf(models);
        }

        public DetectedCli(
                String providerId,
                String cliKey,
                String displayName,
                String defaultModel,
                boolean available,
                Path executablePath,
                String endpointSummary,
                String disclosure
        ) {
            this(providerId, cliKey, displayName, defaultModel, available, executablePath, endpointSummary, disclosure,
                    (defaultModel == null || defaultModel.isBlank()) ? List.of() : List.of(defaultModel));
        }
    }

    private static final int MAX_SCAN_SUBDIRS = 32;

    private final AiProperties properties;
    private final boolean windows;
    private final Function<String, String> envLookup;
    private final Predicate<Path> executableChecker;

    @Autowired
    public LocalCliBinaryDiscovery(AiProperties properties) {
        this(properties,
                System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"),
                System::getenv,
                LocalCliBinaryDiscovery::isRegularExecutable);
    }

    public LocalCliBinaryDiscovery(AiProperties properties,
                                   boolean windows,
                                   Function<String, String> envLookup,
                                   Predicate<Path> executableChecker) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.windows = windows;
        this.envLookup = Objects.requireNonNull(envLookup, "envLookup");
        this.executableChecker = Objects.requireNonNull(executableChecker, "executableChecker");
    }

    public boolean isMachineGateEnabled() {
        return properties.getLocalCli() != null && properties.getLocalCli().isEnabled();
    }

    public boolean isProviderFlagEnabled(String providerId) {
        if (!isMachineGateEnabled()) {
            return false;
        }
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null) {
            return false;
        }
        AiProperties.LocalCliConfig cfg = properties.getLocalCli();
        return switch (canonical) {
            case LocalProviderPolicy.PROVIDER_AGY -> cfg.isAgyEnabled();
            case LocalProviderPolicy.PROVIDER_CODEX_CLI -> cfg.isCodexEnabled();
            case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> cfg.isClaudeEnabled();
            default -> false;
        };
    }

    public static boolean isValidCliModelToken(String model) {
        if (model == null) {
            return false;
        }
        String trimmed = model.trim();
        return !trimmed.isEmpty()
                && !trimmed.startsWith("-")
                && trimmed.matches("[a-zA-Z0-9._-]{1,64}");
    }

    public List<String> supportedModelsFor(String providerId) {
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null || LocalProviderPolicy.PROVIDER_OLLAMA.equals(canonical)) {
            return List.of();
        }
        List<String> fastFirst = switch (canonical) {
            case LocalProviderPolicy.PROVIDER_AGY -> List.of(
                    "gemini-4-neon-low",
                    "gemini-helium-low",
                    "gemini-4-hydrogen-low",
                    "claude-sonnet-5-5-low",
                    "gemini-4-neon-medium"
            );
            case LocalProviderPolicy.PROVIDER_CODEX_CLI -> List.of(
                    "codex-cli",
                    "gpt-5.1-codex-mini",
                    "o4-mini"
            );
            case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> List.of(
                    "haiku",
                    "sonnet",
                    "claude-cli"
            );
            default -> List.of();
        };
        LinkedHashSet<String> dedup = new LinkedHashSet<>(fastFirst);
        String defaultModel = defaultModelFor(canonical);
        if (isValidCliModelToken(defaultModel)) {
            dedup.add(defaultModel.trim());
        }
        return List.copyOf(dedup);
    }

    public String defaultModelFor(String providerId) {
        AiProperties.LocalCliConfig cfg = properties.getLocalCli();
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null) {
            return "";
        }
        return switch (canonical) {
            case LocalProviderPolicy.PROVIDER_AGY -> cleanOrDefault(cfg.getAgyModel(), "gemini-4-neon-medium");
            case LocalProviderPolicy.PROVIDER_CODEX_CLI -> cleanOrDefault(cfg.getCodexModel(), "codex-cli");
            case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> cleanOrDefault(cfg.getClaudeModel(), "claude-cli");
            default -> "";
        };
    }

    public List<DetectedCli> detectAll() {
        return List.of(
                detect(LocalProviderPolicy.PROVIDER_AGY),
                detect(LocalProviderPolicy.PROVIDER_CODEX_CLI),
                detect(LocalProviderPolicy.PROVIDER_CLAUDE_CLI)
        );
    }

    public DetectedCli detect(String providerId) {
        String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
        if (canonical == null || LocalProviderPolicy.PROVIDER_OLLAMA.equals(canonical)) {
            throw new IllegalArgumentException("Unsupported CLI provider: " + providerId);
        }
        String cliKey = LocalProviderPolicy.cliKey(canonical);
        String displayName = switch (canonical) {
            case LocalProviderPolicy.PROVIDER_AGY -> "agy";
            case LocalProviderPolicy.PROVIDER_CODEX_CLI -> "Codex CLI";
            case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> "Claude CLI";
            default -> canonical;
        };
        String model = defaultModelFor(canonical);
        List<String> models = supportedModelsFor(canonical);
        if (!isMachineGateEnabled()) {
            return new DetectedCli(
                    canonical, cliKey, displayName, model, false, null,
                    "local-cli://" + canonical + " (disabled by machine policy)",
                    CLOUD_DISCLOSURE,
                    models
            );
        }
        if (!isProviderFlagEnabled(canonical)) {
            return new DetectedCli(
                    canonical, cliKey, displayName, model, false, null,
                    "local-cli://" + canonical + " (disabled)",
                    CLOUD_DISCLOSURE,
                    models
            );
        }
        Optional<Path> found = findFirstValidExecutable(candidatePaths(canonical));
        if (found.isPresent()) {
            return new DetectedCli(
                    canonical, cliKey, displayName, model, true, found.get(),
                    "local-cli://" + canonical + " (cloud-backed)",
                    CLOUD_DISCLOSURE,
                    models
            );
        }
        return new DetectedCli(
                canonical, cliKey, displayName, model, false, null,
                "local-cli://" + canonical + " (not installed)",
                CLOUD_DISCLOSURE,
                models
        );
    }

    public Map<String, Path> resolvedExecutables() {
        Map<String, Path> map = new LinkedHashMap<>();
        if (!isMachineGateEnabled()) {
            return Map.of();
        }
        for (DetectedCli cli : detectAll()) {
            if (cli.available() && cli.executablePath() != null) {
                map.put(cli.cliKey(), cli.executablePath());
            }
        }
        return Map.copyOf(map);
    }

    List<Path> candidatePaths(String canonicalProviderId) {
        List<Path> candidates = new ArrayList<>();
        String userHome = firstNonBlank(envLookup.apply("USERPROFILE"), envLookup.apply("HOME"), System.getProperty("user.home"));
        String localAppData = firstNonBlank(envLookup.apply("LOCALAPPDATA"),
                userHome != null ? userHome + "\\AppData\\Local" : null);
        String appData = firstNonBlank(envLookup.apply("APPDATA"),
                userHome != null ? userHome + "\\AppData\\Roaming" : null);

        if (windows) {
            switch (canonicalProviderId) {
                case LocalProviderPolicy.PROVIDER_AGY -> {
                    addIfPresent(candidates, localAppData, "agy", "bin", "agy.exe");
                    addIfPresent(candidates, userHome, "AppData", "Local", "agy", "bin", "agy.exe");
                    addIfPresent(candidates, userHome, ".local", "bin", "agy.exe");
                    addPathMatches(candidates, "agy.exe");
                }
                case LocalProviderPolicy.PROVIDER_CODEX_CLI -> {
                    addIfPresent(candidates, localAppData, "Programs", "codex", "codex.exe");
                    if (localAppData != null && !localAppData.isBlank()) {
                        addBoundedNestedExecutables(
                                candidates, Path.of(localAppData, "OpenAI", "Codex", "bin"), 1, "codex.exe");
                    }
                    addIfPresent(candidates, userHome, ".local", "bin", "codex.exe");
                    addIfPresent(candidates, appData, "npm", "node_modules", "@openai", "codex",
                            "vendor", "x86_64-pc-windows-msvc", "codex", "codex.exe");
                    addIfPresent(candidates, appData, "npm", "node_modules", "@openai", "codex",
                            "vendor", "aarch64-pc-windows-msvc", "codex", "codex.exe");
                    addIfPresent(candidates, appData, "npm", "node_modules", "@openai", "codex", "bin", "codex.exe");
                    addPathMatches(candidates, "codex.exe");
                }
                case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> {
                    addIfPresent(candidates, userHome, ".local", "bin", "claude.exe");
                    addIfPresent(candidates, localAppData, "Programs", "claude", "claude.exe");
                    // Inner native binary when npm's outer wrapper points to missing bin/claude.exe
                    addIfPresent(candidates, appData, "npm", "node_modules", "@anthropic-ai", "claude-code",
                            "node_modules", "@anthropic-ai", "claude-code-win32-x64", "claude.exe");
                    addIfPresent(candidates, appData, "npm", "node_modules", "@anthropic-ai", "claude-code",
                            "node_modules", "@anthropic-ai", "claude-code-win32-arm64", "claude.exe");
                    addIfPresent(candidates, appData, "npm", "node_modules", "@anthropic-ai", "claude-code",
                            "bin", "claude.exe");
                    if (localAppData != null && !localAppData.isBlank()) {
                        addBoundedNestedExecutables(
                                candidates, Path.of(localAppData, "Claude-3p", "claude-code"), 2, "claude.exe");
                    }
                    addPathMatches(candidates, "claude.exe");
                }
                default -> {}
            }
        } else {
            String binName = LocalProviderPolicy.cliKey(canonicalProviderId);
            if (binName != null) {
                addIfPresent(candidates, userHome, ".local", "bin", binName);
                candidates.add(Path.of("/usr/local/bin", binName));
                candidates.add(Path.of("/opt/homebrew/bin", binName));
                candidates.add(Path.of("/usr/bin", binName));
                addPathMatches(candidates, binName);
            }
        }
        return candidates;
    }

    private Optional<Path> findFirstValidExecutable(List<Path> candidates) {
        for (Path candidate : candidates) {
            if (candidate == null) {
                continue;
            }
            Path normalized = candidate.toAbsolutePath().normalize();
            if (!isAllowedBinaryFilename(normalized)) {
                continue;
            }
            if (executableChecker.test(normalized)) {
                return Optional.of(normalized);
            }
        }
        return Optional.empty();
    }

    private boolean isAllowedBinaryFilename(Path path) {
        Path fn = path.getFileName();
        if (fn == null) {
            return false;
        }
        String name = fn.toString().toLowerCase(Locale.ROOT);
        if (windows) {
            return name.endsWith(".exe");
        }
        return !name.isEmpty() && !name.endsWith(".sh") && !name.endsWith(".bat")
                && !name.endsWith(".cmd") && !name.endsWith(".ps1");
    }

    private void addPathMatches(List<Path> target, String exactFileName) {
        String pathEnv = firstNonBlank(envLookup.apply("PATH"), envLookup.apply("Path"));
        if (pathEnv == null || pathEnv.isBlank()) {
            return;
        }
        String sep = windows ? ";" : ":";
        for (String rawDir : pathEnv.split(java.util.regex.Pattern.quote(sep))) {
            String dir = rawDir == null ? "" : rawDir.trim().replace("\"", "");
            if (dir.isEmpty()) {
                continue;
            }
            try {
                Path resolved = Path.of(dir, exactFileName);
                if (!target.contains(resolved)) {
                    target.add(resolved);
                }
            } catch (Exception ignored) {
                // Skip malformed PATH entries safely
            }
        }
    }

    private static void addBoundedNestedExecutables(List<Path> target,
                                                    Path baseDir,
                                                    int depth,
                                                    String exactFileName) {
        if (baseDir == null || depth <= 0 || depth > 2) {
            return;
        }
        try {
            if (!Files.isDirectory(baseDir, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            List<Path> level1 = listBoundedSubdirsDescending(baseDir, MAX_SCAN_SUBDIRS);
            int added = 0;
            for (Path sub1 : level1) {
                if (added >= MAX_SCAN_SUBDIRS) {
                    break;
                }
                if (depth == 1) {
                    Path exe = sub1.resolve(exactFileName);
                    if (!target.contains(exe)) {
                        target.add(exe);
                        added++;
                    }
                } else {
                    List<Path> level2 = listBoundedSubdirsDescending(sub1, MAX_SCAN_SUBDIRS - added);
                    for (Path sub2 : level2) {
                        if (added >= MAX_SCAN_SUBDIRS) {
                            break;
                        }
                        Path exe = sub2.resolve(exactFileName);
                        if (!target.contains(exe)) {
                            target.add(exe);
                            added++;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Safely ignore unreadable or absent directories
        }
    }

    private static List<Path> listBoundedSubdirsDescending(Path parent, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(parent)) {
            return stream
                    .filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator
                            .comparing(LocalCliBinaryDiscovery::safeLastModifiedTime, Comparator.reverseOrder())
                            .thenComparing(p -> p.getFileName() == null ? "" : p.getFileName().toString(),
                                    Comparator.reverseOrder()))
                    .limit(limit)
                    .toList();
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static FileTime safeLastModifiedTime(Path path) {
        try {
            return Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS);
        } catch (Exception ignored) {
            return FileTime.fromMillis(0L);
        }
    }

    private static void addIfPresent(List<Path> target, String base, String... more) {
        if (base == null || base.isBlank()) {
            return;
        }
        try {
            Path p = Path.of(base, more);
            if (!target.contains(p)) {
                target.add(p);
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean isRegularExecutable(Path path) {
        try {
            if (!Files.exists(path)) {
                return false;
            }
            // Follow symlinks only if target is a regular file (e.g. Homebrew symlinks), never directories.
            return Files.isRegularFile(path) && Files.isExecutable(path);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static String cleanOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }
}
