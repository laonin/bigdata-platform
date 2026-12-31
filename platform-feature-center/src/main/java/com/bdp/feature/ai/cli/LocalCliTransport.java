package com.bdp.feature.ai.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Isolated subprocess transport for controlled local CLI providers ({@code agy}, {@code codex-cli}, {@code claude-cli}).
 *
 * Security guarantees:
 * - Zero argv prompt injection: prompts are always streamed over stdin (NDJSON for agy, plain stdin for codex/claude).
 * - Runs inside an empty temporary directory outside the repository and deletes it after execution.
 * - Scrubs all BDP secrets, JDBC URLs, master keys, and tokens using a strict environment allowlist.
 * - Enforces hard timeout with full descendant process-tree termination ({@code ProcessHandle.descendants()}).
 * - Bounds concurrent CLI subprocesses via a non-queueing {@link Semaphore}.
 */
public final class LocalCliTransport {
    public static final int MAX_INPUT_BYTES = 32 * 1024;
    public static final int MAX_OUTPUT_BYTES = 64 * 1024;
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(75);
    public static final int DEFAULT_MAX_CONCURRENCY = 2;
    public static final String DEFAULT_AGY_MODEL = "gemini-4-neon-medium";

    private static final Set<String> ALLOWED_PROVIDERS = Set.of("agy", "codex", "claude");
    private static final String CODEX_LAST_MESSAGE_FILE = "last-message.txt";
    private static final List<String> SAFE_RUNTIME_ENV_KEYS = List.of(
            "SystemRoot", "WINDIR", "USERPROFILE", "HOME", "TEMP", "TMP", "TMPDIR",
            "APPDATA", "LOCALAPPDATA", "ProgramFiles", "ProgramFiles(x86)",
            "HOMEDRIVE", "HOMEPATH", "COMSPEC", "PATH", "Path", "USERNAME", "USER",
            "LANG", "LC_ALL", "XDG_CONFIG_HOME", "XDG_CACHE_HOME", "XDG_DATA_HOME"
    );

    public record Result(int exit, boolean timeout, String stdout) {}

    @FunctionalInterface
    public interface ProcessStarter {
        Process start(ProcessBuilder builder) throws IOException;
    }

    public enum ErrorCode {
        BUSY,
        TIMEOUT,
        INTERRUPTED,
        NON_ZERO_EXIT,
        OUTPUT_TOO_LARGE,
        INVALID_OUTPUT,
        IO_ERROR
    }

    public static final class TransportException extends RuntimeException {
        private final ErrorCode errorCode;

        public TransportException(String message) {
            this(ErrorCode.IO_ERROR, message);
        }

        public TransportException(ErrorCode errorCode, String message) {
            super(message);
            this.errorCode = errorCode == null ? ErrorCode.IO_ERROR : errorCode;
        }

        public ErrorCode errorCode() {
            return errorCode;
        }
    }

    private final Map<String, Path> executables;
    private final Map<String, String> envWhitelist;
    private final Duration timeout;
    private final ProcessStarter processStarter;
    private final Semaphore concurrencySlots;
    private final String agyModel;

    public LocalCliTransport(Map<String, Path> executables, Map<String, String> envWhitelist) {
        this(executables, envWhitelist, DEFAULT_TIMEOUT, ProcessBuilder::start, DEFAULT_MAX_CONCURRENCY, DEFAULT_AGY_MODEL);
    }

    public LocalCliTransport(
            Map<String, Path> executables,
            Map<String, String> envWhitelist,
            Duration timeout,
            ProcessStarter processStarter) {
        this(executables, envWhitelist, timeout, processStarter, DEFAULT_MAX_CONCURRENCY, DEFAULT_AGY_MODEL);
    }

    public LocalCliTransport(
            Map<String, Path> executables,
            Map<String, String> envWhitelist,
            Duration timeout,
            ProcessStarter processStarter,
            int maxConcurrency,
            String agyModel) {
        this.executables = validateExecutables(executables);
        this.envWhitelist = validateEnvWhitelist(envWhitelist);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Timeout must be positive");
        }
        if (processStarter == null) {
            throw new IllegalArgumentException("ProcessStarter must not be null");
        }
        if (maxConcurrency <= 0 || maxConcurrency > 32) {
            throw new IllegalArgumentException("maxConcurrency must be between 1 and 32");
        }
        this.timeout = timeout;
        this.processStarter = processStarter;
        this.concurrencySlots = new Semaphore(maxConcurrency);
        this.agyModel = LocalCliBinaryDiscovery.isValidCliModelToken(agyModel)
                ? agyModel.trim() : DEFAULT_AGY_MODEL;
    }

    /**
     * Builds a scrubbed OS-only environment whitelist from the host environment,
     * stripping all {@code BDP_*}, secret, token, password, master-key, API-key, and JDBC/DB variables.
     */
    public static Map<String, String> safeRuntimeEnv(Map<String, String> hostEnv) {
        if (hostEnv == null || hostEnv.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : SAFE_RUNTIME_ENV_KEYS) {
            String value = hostEnv.get(key);
            if (value != null && !isSensitiveEnvKey(key)) {
                out.put(key, value);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    public static boolean isSensitiveEnvKey(String key) {
        if (key == null || key.isBlank()) {
            return true;
        }
        String upper = key.toUpperCase(Locale.ROOT);
        return upper.startsWith("BDP_")
                || upper.contains("SECRET")
                || upper.contains("TOKEN")
                || upper.contains("PASSWORD")
                || upper.contains("PASSWD")
                || upper.contains("MASTER_KEY")
                || upper.contains("API_KEY")
                || upper.contains("JDBC")
                || upper.contains("MYSQL")
                || upper.contains("DATABASE")
                || upper.contains("CREDENTIAL")
                || upper.contains("PRIVATE_KEY");
    }

    public Result execute(String provider, String prompt) {
        return execute(provider, prompt, null);
    }

    public Result execute(String provider, String prompt, String requestedModel) {
        String cliKey = LocalProviderPolicy.cliKey(provider);
        if (cliKey == null || !ALLOWED_PROVIDERS.contains(cliKey)) {
            throw new IllegalArgumentException("Unsupported provider");
        }
        Path executable = executables.get(cliKey);
        if (executable == null) {
            throw new IllegalArgumentException("Provider not configured");
        }
        if (prompt == null || prompt.isEmpty()) {
            throw new IllegalArgumentException("Prompt must not be empty");
        }
        String normalizedModel = null;
        if (requestedModel != null && !requestedModel.isBlank()) {
            if (!LocalCliBinaryDiscovery.isValidCliModelToken(requestedModel)) {
                throw new IllegalArgumentException("Invalid CLI model identifier");
            }
            normalizedModel = requestedModel.trim();
        }
        byte[] inputBytes = prompt.getBytes(StandardCharsets.UTF_8);
        if (inputBytes.length > MAX_INPUT_BYTES) {
            throw new IllegalArgumentException("Input exceeds 32KiB limit");
        }
        if (!concurrencySlots.tryAcquire()) {
            throw new TransportException(ErrorCode.BUSY, "Local CLI capacity is busy");
        }

        Path workDir = null;
        Process process = null;
        Thread writerThread = null;
        Thread readerThread = null;
        try {
            workDir = Files.createTempDirectory("bdp-local-cli-");
            Path codexOutFile = workDir.resolve(CODEX_LAST_MESSAGE_FILE).normalize();
            List<String> command = buildFixedCommand(cliKey, executable, workDir, codexOutFile, normalizedModel);

            ProcessBuilder pb = new ProcessBuilder(command);
            pb.directory(workDir.toFile());
            pb.redirectError(ProcessBuilder.Redirect.DISCARD);
            Map<String, String> env = pb.environment();
            env.clear();
            env.putAll(envWhitelist);

            long deadlineNanos = System.nanoTime() + timeout.toNanos();
            process = processStarter.start(pb);
            final Process proc = process;

            AtomicReference<IOException> writerError = new AtomicReference<>();
            AtomicReference<IOException> readerError = new AtomicReference<>();
            AtomicBoolean outputTooLarge = new AtomicBoolean(false);
            ByteArrayOutputStream stdoutBuffer = new ByteArrayOutputStream();
            boolean isCodex = "codex".equals(cliKey);

            writerThread = new Thread(() -> {
                try (OutputStream os = proc.getOutputStream()) {
                    os.write("agy".equals(cliKey) ? AgyStream.request(prompt) : inputBytes);
                    os.flush();
                } catch (IOException e) {
                    writerError.set(e);
                }
            }, "local-cli-stdin");
            writerThread.setDaemon(true);

            readerThread = new Thread(() -> {
                try (InputStream is = proc.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int total = 0;
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        if (!isCodex) {
                            total += n;
                            if (total > MAX_OUTPUT_BYTES) {
                                outputTooLarge.set(true);
                                destroyProcessTree(proc);
                                return;
                            }
                            stdoutBuffer.write(buf, 0, n);
                        }
                    }
                } catch (IOException e) {
                    if (!outputTooLarge.get()) {
                        readerError.set(e);
                    }
                }
            }, "local-cli-stdout");
            readerThread.setDaemon(true);

            writerThread.start();
            readerThread.start();

            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0 || !proc.waitFor(remaining, TimeUnit.NANOSECONDS)) {
                destroyProcessTree(proc);
                interruptQuietly(writerThread);
                interruptQuietly(readerThread);
                throw new TransportException(ErrorCode.TIMEOUT, "CLI execution timed out");
            }

            if (!joinUntil(writerThread, deadlineNanos) || !joinUntil(readerThread, deadlineNanos)) {
                destroyProcessTree(proc);
                interruptQuietly(writerThread);
                interruptQuietly(readerThread);
                throw new TransportException(ErrorCode.TIMEOUT, "CLI execution timed out");
            }

            if (outputTooLarge.get()) {
                throw new TransportException(ErrorCode.OUTPUT_TOO_LARGE, "CLI output exceeds 64KiB limit");
            }

            int exitCode = proc.exitValue();
            if (exitCode != 0) {
                throw new TransportException(ErrorCode.NON_ZERO_EXIT, "CLI exited with non-zero code: " + exitCode);
            }
            if (writerError.get() != null) {
                throw new TransportException(ErrorCode.IO_ERROR, "Failed to write prompt to CLI");
            }
            if (readerError.get() != null) {
                throw new TransportException(ErrorCode.IO_ERROR, "Failed to read CLI output");
            }

            String output;
            if (isCodex) {
                byte[] fileBytes = readCodexLastMessage(workDir, codexOutFile);
                output = decodeStrictUtf8(fileBytes);
                if (output.isBlank()) {
                    throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid CLI output format");
                }
            } else {
                output = decodeStrictUtf8(stdoutBuffer.toByteArray());
                if ("agy".equals(cliKey)) {
                    try {
                        output = AgyStream.result(output);
                    } catch (IllegalArgumentException invalid) {
                        throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid agy stream output");
                    }
                } else if (!JsonValidator.isValidJsonObject(output)) {
                    throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid CLI JSON output");
                }
            }
            return new Result(0, false, output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            interruptQuietly(writerThread);
            interruptQuietly(readerThread);
            throw new TransportException(ErrorCode.INTERRUPTED, "CLI execution interrupted");
        } catch (IOException e) {
            destroyProcessTree(process);
            throw new TransportException(ErrorCode.IO_ERROR, "CLI process I/O failure");
        } finally {
            if (process != null && process.isAlive()) {
                destroyProcessTree(process);
            }
            interruptQuietly(writerThread);
            interruptQuietly(readerThread);
            awaitBriefTermination(process);
            deleteRecursively(workDir);
            concurrencySlots.release();
        }
    }

    private List<String> buildFixedCommand(String cliKey,
                                           Path executable,
                                           Path workDir,
                                           Path codexOutFile,
                                           String requestedModel) {
        String exe = executable.toString();
        long printTimeoutSec = Math.max(5L, Math.min(300L, Math.max(1L, timeout.toSeconds() - 10L)));
        return switch (cliKey) {
            case "agy" -> {
                String resolvedModel = (requestedModel != null && !requestedModel.isBlank())
                        ? requestedModel.trim() : agyModel;
                yield List.of(
                        exe,
                        "--no-server",
                        "--sandbox",
                        "--mode", "plan",
                        "--disable-slash-commands",
                        "--model", resolvedModel,
                        "--input-format", "stream-json",
                        "--output-format", "stream-json",
                        "--print-timeout", printTimeoutSec + "s",
                        "--print=");
            }
            case "codex" -> {
                List<String> cmd = new ArrayList<>();
                cmd.add(exe);
                cmd.add("exec");
                cmd.add("--ephemeral");
                cmd.add("--ignore-user-config");
                cmd.add("-s");
                cmd.add("read-only");
                cmd.add("-C");
                cmd.add(workDir.toAbsolutePath().normalize().toString());
                cmd.add("--skip-git-repo-check");
                if (requestedModel != null && !requestedModel.isBlank()
                        && !"codex-cli".equalsIgnoreCase(requestedModel.trim())) {
                    cmd.add("-m");
                    cmd.add(requestedModel.trim());
                }
                cmd.add("--output-last-message");
                cmd.add(codexOutFile.toString());
                cmd.add("-");
                yield List.copyOf(cmd);
            }
            case "claude" -> {
                List<String> cmd = new ArrayList<>();
                cmd.add(exe);
                cmd.add("-p");
                cmd.add("--output-format");
                cmd.add("json");
                cmd.add("--no-session-persistence");
                cmd.add("--disable-slash-commands");
                cmd.add("--strict-mcp-config");
                cmd.add("--tools");
                cmd.add("");
                if (requestedModel != null && !requestedModel.isBlank()
                        && !"claude-cli".equalsIgnoreCase(requestedModel.trim())) {
                    cmd.add("--model");
                    cmd.add(requestedModel.trim());
                }
                yield List.copyOf(cmd);
            }
            default -> throw new IllegalArgumentException("Unsupported provider");
        };
    }

    private static byte[] readCodexLastMessage(Path workDir, Path codexOutFile) {
        Path normDir = workDir.toAbsolutePath().normalize();
        Path normFile = codexOutFile.toAbsolutePath().normalize();
        if (!normFile.getParent().equals(normDir)) {
            throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid output file path");
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    normFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
                throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid output file type");
            }
            if (attrs.size() > MAX_OUTPUT_BYTES) {
                throw new TransportException(ErrorCode.OUTPUT_TOO_LARGE, "CLI output exceeds 64KiB limit");
            }
            try (InputStream is = Files.newInputStream(normFile, LinkOption.NOFOLLOW_LINKS)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int total = 0;
                int n;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_OUTPUT_BYTES) {
                        throw new TransportException(ErrorCode.OUTPUT_TOO_LARGE, "CLI output exceeds 64KiB limit");
                    }
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } catch (TransportException e) {
            throw e;
        } catch (IOException e) {
            throw new TransportException(ErrorCode.INVALID_OUTPUT, "Failed to read codex last message");
        }
    }

    private static String decodeStrictUtf8(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new TransportException(ErrorCode.INVALID_OUTPUT, "Invalid UTF-8 CLI output");
        }
    }

    private static Map<String, Path> validateExecutables(Map<String, Path> raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("Trusted executable configuration is required");
        }
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Map<String, Path> copy = new HashMap<>();
        for (Map.Entry<String, Path> entry : raw.entrySet()) {
            String key = LocalProviderPolicy.cliKey(entry.getKey());
            Path path = entry.getValue();
            if (key == null || !ALLOWED_PROVIDERS.contains(key)) {
                throw new IllegalArgumentException("Invalid provider in configuration");
            }
            if (path == null || !path.isAbsolute()) {
                throw new IllegalArgumentException("Executable path must be absolute");
            }
            Path fileName = path.getFileName();
            if (fileName == null) {
                throw new IllegalArgumentException("Executable filename is required");
            }
            String lower = fileName.toString().toLowerCase(Locale.ROOT);
            if (isWindows && !lower.endsWith(".exe")) {
                throw new IllegalArgumentException("Executable must be a .exe file");
            }
            if (lower.endsWith(".bat") || lower.endsWith(".cmd") || lower.endsWith(".ps1") || lower.endsWith(".sh")) {
                throw new IllegalArgumentException("Shell wrapper scripts are not allowed");
            }
            copy.put(key, path.normalize());
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, String> validateEnvWhitelist(Map<String, String> raw) {
        if (raw == null) {
            throw new IllegalArgumentException("Environment whitelist is required");
        }
        Map<String, String> copy = new HashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (k == null || k.isEmpty() || k.indexOf('=') >= 0 || k.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Invalid environment key");
            }
            if (isSensitiveEnvKey(k)) {
                throw new IllegalArgumentException("Sensitive environment variable not allowed: " + k);
            }
            if (v == null || v.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Invalid environment value");
            }
            copy.put(k, v);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static boolean joinUntil(Thread t, long deadlineNanos) throws InterruptedException {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
            return !t.isAlive();
        }
        long ms = remainingNanos / 1_000_000L;
        int ns = (int) (remainingNanos % 1_000_000L);
        t.join(ms, ns);
        return !t.isAlive();
    }

    private static void interruptQuietly(Thread t) {
        if (t != null && t.isAlive()) {
            t.interrupt();
        }
    }

    private static void destroyProcessTree(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.toHandle().descendants().forEach(h -> {
                try {
                    h.destroyForcibly();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
        try {
            process.destroyForcibly();
        } catch (Throwable ignored) {
        }
    }

    private static void awaitBriefTermination(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.waitFor(200, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable ignored) {
        }
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    try {
                        Files.deleteIfExists(dir);
                    } catch (IOException ignored) {
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
        }
    }

    private static final class JsonValidator {
        private final String s;
        private final int len;
        private int pos;

        private JsonValidator(String s) {
            this.s = s;
            this.len = s.length();
        }

        static boolean isValidJsonObject(String input) {
            if (input == null || input.isEmpty()) {
                return false;
            }
            JsonValidator v = new JsonValidator(input);
            v.skipWs();
            if (v.pos >= v.len || v.s.charAt(v.pos) != '{') {
                return false;
            }
            if (!v.parseObject(0)) {
                return false;
            }
            v.skipWs();
            return v.pos == v.len;
        }

        private void skipWs() {
            while (pos < len) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean parseValue(int depth) {
            if (depth > 64) {
                return false;
            }
            skipWs();
            if (pos >= len) {
                return false;
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> matchLiteral("true");
                case 'f' -> matchLiteral("false");
                case 'n' -> matchLiteral("null");
                default -> (c == '-' || (c >= '0' && c <= '9')) && parseNumber();
            };
        }

        private boolean parseObject(int depth) {
            pos++;
            skipWs();
            if (pos < len && s.charAt(pos) == '}') {
                pos++;
                return true;
            }
            while (true) {
                skipWs();
                if (!parseString()) {
                    return false;
                }
                skipWs();
                if (pos >= len || s.charAt(pos) != ':') {
                    return false;
                }
                pos++;
                if (!parseValue(depth)) {
                    return false;
                }
                skipWs();
                if (pos >= len) {
                    return false;
                }
                char c = s.charAt(pos++);
                if (c == '}') {
                    return true;
                }
                if (c != ',') {
                    return false;
                }
            }
        }

        private boolean parseArray(int depth) {
            pos++;
            skipWs();
            if (pos < len && s.charAt(pos) == ']') {
                pos++;
                return true;
            }
            while (true) {
                if (!parseValue(depth)) {
                    return false;
                }
                skipWs();
                if (pos >= len) {
                    return false;
                }
                char c = s.charAt(pos++);
                if (c == ']') {
                    return true;
                }
                if (c != ',') {
                    return false;
                }
            }
        }

        private boolean parseString() {
            if (pos >= len || s.charAt(pos) != '"') {
                return false;
            }
            pos++;
            while (pos < len) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return true;
                }
                if (c < 0x20) {
                    return false;
                }
                if (c == '\\') {
                    if (pos >= len) {
                        return false;
                    }
                    char e = s.charAt(pos++);
                    if (e == '"' || e == '\\' || e == '/' || e == 'b' || e == 'f' || e == 'n' || e == 'r' || e == 't') {
                        continue;
                    }
                    if (e == 'u') {
                        if (pos + 4 > len) {
                            return false;
                        }
                        for (int i = 0; i < 4; i++) {
                            char h = s.charAt(pos++);
                            boolean hex = (h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F');
                            if (!hex) {
                                return false;
                            }
                        }
                    } else {
                        return false;
                    }
                }
            }
            return false;
        }

        private boolean matchLiteral(String lit) {
            if (s.startsWith(lit, pos)) {
                pos += lit.length();
                return true;
            }
            return false;
        }

        private boolean parseNumber() {
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= len) {
                return false;
            }
            char c = s.charAt(pos);
            if (c == '0') {
                pos++;
            } else if (c >= '1' && c <= '9') {
                while (pos < len && isDigit(s.charAt(pos))) {
                    pos++;
                }
            } else {
                return false;
            }
            if (pos < len && s.charAt(pos) == '.') {
                pos++;
                if (pos >= len || !isDigit(s.charAt(pos))) {
                    return false;
                }
                while (pos < len && isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < len && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < len && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= len || !isDigit(s.charAt(pos))) {
                    return false;
                }
                while (pos < len && isDigit(s.charAt(pos))) {
                    pos++;
                }
            }
            return true;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
