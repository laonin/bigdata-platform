package com.bdp.jobops.submitter;

import com.bdp.common.security.KafkaClientPropertiesFactory;
import com.bdp.common.security.KeytabMaterializer;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Publish owner-only files on a persistent volume. Only the runtime mount name travels to Flink.
 */
@Component
public class AttemptFiles {
    private final Path local;
    private final String remote;
    private static final Pattern FILE =
            Pattern.compile("attempt-([0-9]+)\\.(token|[0-9]+-[0-9]+\\.keytab)");

    public AttemptFiles(
            @Value("${bdp.flink.shared-dir:}") String local,
            @Value("${bdp.flink.runtime-dir:}") String remote) {
        this.local = local.isBlank() ? null : Path.of(local).normalize();
        this.remote = remote.replace('\\', '/').replaceAll("/+$", "");
    }

    public void requireMount() {
        if (local == null
                || !local.isAbsolute()
                || !Files.isDirectory(local, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(
                        local.resolve(".bdp-flink-share"), LinkOption.NOFOLLOW_LINKS)
                || !remote.matches("(?:[A-Za-z]:)?/[A-Za-z0-9_./-]+")
                || remote.contains("..")) {
            throw new SubmissionFailure(
                    false, "Protected Flink credential volume is not configured");
        }
    }

    public String token(long attemptId, String token) {
        return publish("attempt-" + attemptId + ".token", token.getBytes(StandardCharsets.UTF_8));
    }

    public void remapKeytab(
            long attemptId,
            long clusterId,
            int version,
            KafkaClientPropertiesFactory.BuiltKafkaConfig config,
            Map<String, String> properties) {
        if (!"GSSAPI".equals(properties.get("sasl.mechanism"))) return;
        if (config.getLeases().size() != 1) throw unavailable();
        Path source = config.getLeases().get(0).getPath();
        String jaas = properties.get("sasl.jaas.config");
        String key =
                "keyTab=\""
                        + KafkaClientPropertiesFactory.escapeJaasValue(
                                source.toAbsolutePath().toString())
                        + "\"";
        if (jaas == null || !jaas.contains(key)) throw unavailable();
        try {
            String path =
                    publish(
                            "attempt-" + attemptId + "." + clusterId + "-" + version + ".keytab",
                            Files.readAllBytes(source));
            properties.put("sasl.jaas.config", jaas.replace(key, "keyTab=\"" + path + "\""));
        } catch (IOException ex) {
            throw unavailable();
        }
    }

    private synchronized String publish(String name, byte[] bytes) {
        try {
            requireMount();
            Path target = local.resolve(name);
            // Materializer enforces 0700/0600 or owner-only ACL before writing. Moving the
            // file detaches it from JVM shutdown cleanup, so a restarted TM can still read it.
            try (var staging = new KeytabMaterializer(local);
                    var lease = staging.acquire("staging", 1, bytes, ".part")) {
                Files.move(
                        lease.getPath(),
                        target,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            }
            return remote + "/" + name;
        } catch (IOException | RuntimeException ex) {
            throw unavailable();
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    public synchronized void sweep(java.util.function.LongPredicate revoked) throws IOException {
        if (local == null) return;
        requireMount();
        // A hard process crash can interrupt publication between staging and atomic rename.
        var cutoff = java.time.Instant.now().minus(java.time.Duration.ofHours(1));
        try (var partials = Files.newDirectoryStream(local, "staging-v1-*.part")) {
            for (Path partial : partials) {
                if (Files.getLastModifiedTime(partial, LinkOption.NOFOLLOW_LINKS)
                        .toInstant()
                        .isBefore(cutoff)) Files.deleteIfExists(partial);
            }
        }
        try (var paths = Files.newDirectoryStream(local, "attempt-*")) {
            for (Path path : paths) {
                var match = FILE.matcher(path.getFileName().toString());
                if (match.matches() && revoked.test(Long.parseLong(match.group(1))))
                    Files.deleteIfExists(path);
            }
        }
    }

    private static SubmissionFailure unavailable() {
        return new SubmissionFailure(false, "Protected Flink credential delivery failed");
    }
}
