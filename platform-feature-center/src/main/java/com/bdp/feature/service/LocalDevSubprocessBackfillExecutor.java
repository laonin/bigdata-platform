package com.bdp.feature.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public class LocalDevSubprocessBackfillExecutor implements BackfillExecutor {
    public static final Set<String> ENV_WHITELIST = Set.of("PATH", "SYSTEMROOT", "TEMP", "TMP", "HOME", "LANG", "PYTHONIOENCODING", "BDP_MYSQL_CLI", "BDP_DORIS_PASSWORD");
    private final ObjectMapper mapper;
    private FeatureActorContext actor;

    @org.springframework.beans.factory.annotation.Autowired
    void setActor(FeatureActorContext actor) { this.actor = actor; }

    private final String executable, runner;
    private final long timeout;
    public LocalDevSubprocessBackfillExecutor(boolean devMode, ObjectMapper mapper, String executable, String runner, long timeout) {
        if (!devMode) throw new IllegalStateException("LOCAL_DEV_SUBPROCESS requires bdp.security.dev-mode=true");
        this.mapper = mapper; this.executable = executable; this.runner = runner; this.timeout = Math.max(1, timeout);
    }
    public static Map<String, String> childEnvironment(Map<String, String> parent, String password) {
        Map<String, String> result = new HashMap<>();
        parent.forEach((k, v) -> { String key = k.toUpperCase(Locale.ROOT); if (ENV_WHITELIST.contains(key) && !key.equals("BDP_DORIS_PASSWORD")) result.put(key, v); });
        result.putIfAbsent("LANG", "C.UTF-8");
        result.put("PYTHONIOENCODING", "utf-8"); result.put("BDP_DORIS_PASSWORD", password == null ? "" : password);
        return result;
    }
    public static String resolveExecutable(String configured) {
        String value = configured == null || configured.isBlank() ? "python3" : configured;
        Path path = Path.of(value);
        if (path.isAbsolute() || value.contains("/") || value.contains("\\")) {
            if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Python executable does not exist");
            return path.toAbsolutePath().toString();
        }
        // ProcessBuilder resolves bare executables through PATH on both Windows and Unix.
        return value;
    }
    @Override
    public String mode() {
        return "LOCAL_DEV_SUBPROCESS";
    }

    @Override
    public Map<String, Object> execute(Map<String, Object> payload) throws Exception {
        ScriptAuthorization.checkPayload(payload, actor);
        Path script = Files.createTempFile("bdp-backfill-", ".py");
        Process process = null;
        ExecutorService reader = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "backfill-output"); t.setDaemon(true); return t; });
        try {
            Files.writeString(script, String.valueOf(payload.get("pythonScript")), StandardCharsets.UTF_8);
            Path runnerPath = Path.of(runner);
            if (!Files.isRegularFile(runnerPath)) runnerPath = Path.of("..").resolve(runner);
            if (!Files.isRegularFile(runnerPath)) throw new IOException("Backfill runner not found");
            List<String> args = new ArrayList<>(List.of(resolveExecutable(executable), runnerPath.toAbsolutePath().toString(),
                    "--script-file", script.toString(), "--cutoff-ts", String.valueOf(payload.get("cutoffTs")),
                    "--doris-host", String.valueOf(payload.get("dorisHost")), "--doris-port", String.valueOf(payload.get("dorisPort")),
                    "--doris-user", String.valueOf(payload.get("dorisUser"))));
            var version = BackfillExecutor.featureVersion(payload);
            if (version != null) args.addAll(List.of("--feature-version", version.toString()));
            if (Boolean.TRUE.equals(payload.get("dryRun"))) args.add("--dry-run");
            if (Boolean.TRUE.equals(payload.get("dorisTls"))) args.add("--doris-tls");
            if (payload.get("dorisCaCert") instanceof String ca && !ca.isBlank()) {
                if (ca.contains("-----BEGIN") || ca.contains("\n") || ca.contains("\r") || !Files.isRegularFile(Path.of(ca)))
                    throw new IllegalArgumentException("Doris CA certificate must be a file path");
                args.add("--doris-ca-cert");
                args.add(ca);
            }
            ProcessBuilder builder = new ProcessBuilder(args).redirectErrorStream(true);
            var childEnv = childEnvironment(builder.environment(), String.valueOf(payload.getOrDefault("dorisPassword", "")));
            builder.environment().clear(); builder.environment().putAll(childEnv);
            process = builder.start();
            Process running = process;
            Future<String> output = reader.submit(() -> {
                String last = "";
                try (BufferedReader in = new BufferedReader(new InputStreamReader(running.getInputStream(), StandardCharsets.UTF_8))) {
                    String line; while ((line = in.readLine()) != null) { if (!line.isBlank()) last = line; }
                }
                return last;
            });
            if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
                kill(process); return Map.of("status", "FAILED", "error", "Backfill subprocess timed out");
            }
            if (process.exitValue() != 0) return Map.of("status", "FAILED", "error", "Backfill subprocess failed with exit code " + process.exitValue());
            return mapper.readValue(output.get(2, TimeUnit.SECONDS), new TypeReference<>() {});
        } finally {
            if (process != null && process.isAlive()) kill(process);
            reader.shutdownNow(); Files.deleteIfExists(script);
        }
    }
    static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try { process.waitFor(2, TimeUnit.SECONDS); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
    }
}
