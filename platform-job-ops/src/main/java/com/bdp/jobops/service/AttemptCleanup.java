package com.bdp.jobops.service;

import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.jobops.submitter.AttemptFiles;
import com.bdp.jobops.submitter.CliProcessRunner;
import com.bdp.jobops.submitter.SubmissionFailure;

import jakarta.annotation.PreDestroy;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/**
 * Revocation commits before any remote delete. Retry interrupted cleanup on startup and
 * periodically.
 */
@Component
public class AttemptCleanup {
    private static final String PREFIX = "bdp-k8s-";
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(AttemptCleanup.class);
    private final JdbcTemplate jdbc;
    private final AttemptFiles files;
    private final CliProcessRunner runner;
    private final MaintenanceGateService gate;
    private final com.bdp.cluster.service.ClusterService clusters;
    private final ScheduledExecutorService executor =
            Executors.newSingleThreadScheduledExecutor(
                    task -> {
                        Thread thread = new Thread(task, "bdp-attempt-cleanup");
                        thread.setDaemon(true);
                        return thread;
                    });

    public AttemptCleanup(
            JdbcTemplate jdbc,
            AttemptFiles files,
            CliProcessRunner runner,
            MaintenanceGateService gate,
            com.bdp.cluster.service.ClusterService clusters) {
        this.clusters = clusters;
        this.jdbc = jdbc;
        this.files = files;
        this.runner = runner;
        this.gate = gate;
    }

    // Never delete by namespace alone. A replacement namespace has a new UID.
    public void register(String correlation, String namespace, String physicalId) {
        try {
            jdbc.update(
                    "insert into bdp_system_state(state_key,state_value) values(?,?)",
                    PREFIX + correlation,
                    namespace + "|" + physicalId);
        } catch (RuntimeException ex) {
            throw new SubmissionFailure(false, "Cannot register attempt Secret cleanup");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        executor.scheduleWithFixedDelay(this::sweep, 0, 60, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() {
        executor.shutdownNow();
    }

    public void afterRevocation() {
        executor.execute(this::sweep);
    }

    private boolean revoked(long attemptId) {
        return Integer.valueOf(0)
                .equals(
                        jdbc.queryForObject(
                                """
            select count(*) from bdp_service_identity where attempt_id=? and status='ACTIVE'
              and (expires_at is null or expires_at>current_timestamp)
            """,
                                Integer.class,
                                attemptId));
    }

    public void sweep() {
        try {
            if (gate.isLocked()) return;
            var pending =
                    jdbc.queryForList(
                            """
                select a.id, a.correlation_id, a.environment_id, a.cluster_id, s.state_value from bdp_job_submission_attempt a
                join bdp_system_state s on s.state_key=concat('bdp-k8s-',a.correlation_id)
                where a.submission_mode='KUBERNETES_APPLICATION'
                """);
            for (var row : pending) {
                if (revoked(((Number) row.get("id")).longValue())) {
                    removeSecret(
                            (String) row.get("correlation_id"), (String) row.get("state_value"),
                            ((Number)row.get("environment_id")).longValue(), ((Number)row.get("cluster_id")).longValue());
                }
            }
            files.sweep(this::revoked);
        } catch (Exception ex) {
            LOG.warn("Attempt credential cleanup incomplete, will retry");
        }
    }

    private void removeSecret(String correlation, String binding, long environmentId, long clusterId) {
        String[] parts = binding.split("[|]", -1);
        if (parts.length != 2 || !correlation.matches("[a-f0-9]{32}")
                || !parts[0].matches("[a-z0-9][-a-z0-9]{0,62}") || !parts[1].matches("k8s-namespace-[a-zA-Z0-9-]{1,100}"))
            return;
        java.nio.file.Path ca = null;
        try {
            var cluster = clusters.requireActiveVerifiedCluster(environmentId, clusterId);
            if (!parts[1].equals(cluster.physicalClusterId())) return;
            String server = (String) cluster.connectionConfig().get("k8sApiUrl");
            if (server == null || server.isBlank()) return;
            var flags = new ArrayList<>(List.of("--server=" + server, "--namespace=" + parts[0],
                    "--insecure-skip-tls-verify=false"));
            if (cluster.secretConfig().get("truststorePem") instanceof String pem && !pem.isBlank()) {
                ca = java.nio.file.Files.createTempFile("bdp-cleanup-ca-", ".pem");
                java.nio.file.Files.writeString(ca, pem);
                flags.add("--certificate-authority=" + ca);
            }
            var check = new ArrayList<>(List.of("kubectl", "get", "namespace", parts[0], "-o", "jsonpath={.metadata.uid}"));
            check.addAll(flags);
            var uid = runner.run(check, Map.of(), null, Duration.ofSeconds(15));
            if (uid.exitCode() != 0 || !parts[1].equals("k8s-namespace-" + uid.output().trim())) return;
            var command = new ArrayList<>(List.of("kubectl", "delete", "secret", "bdp-attempt-" + correlation,
                    "--ignore-not-found=true", "--wait=false"));
            command.addAll(flags);
            var deleted = runner.run(command, Map.of(), null, Duration.ofSeconds(30));
            if (deleted.exitCode() == 0) {
                jdbc.update("delete from bdp_system_state where state_key=?", PREFIX + correlation);
                return;
            }
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            if (ca != null) {
                try { java.nio.file.Files.deleteIfExists(ca); }
                catch (java.io.IOException ignored) { LOG.warn("Cannot remove temporary Kubernetes CA file"); }
            }
        }
        LOG.warn("Kubernetes Secret cleanup pending, will retry");
    }
}
