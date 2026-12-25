package com.bdp.jobops.service;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.jobops.entity.*;
import com.bdp.jobops.repository.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;

@Service
public class ServiceIdentityService {
    public record IssuedAttemptToken(String tokenId, String token) {
        @Override
        public String toString() {
            return "IssuedAttemptToken[tokenId=" + tokenId + ", token=REDACTED]";
        }
    }

    public record AuthenticatedAttemptIdentity(
            Long environmentId, Long jobId, Long attemptId, String tokenId) {}

    private final BdpServiceIdentityRepository repository;
    private final BdpJobSubmissionAttemptRepository attempts;
    private final JdbcTemplate jdbc;
    private final KeytabMaterializer files;
    private AttemptCleanup cleanup;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCleanup(AttemptCleanup cleanup) {
        this.cleanup = cleanup;
    }

    private final SecureRandom random = new SecureRandom();

    public ServiceIdentityService(
            BdpServiceIdentityRepository repository,
            BdpJobSubmissionAttemptRepository attempts,
            JdbcTemplate jdbc,
            KeytabMaterializer files) {
        this.repository = repository;
        this.attempts = attempts;
        this.jdbc = jdbc;
        this.files = files;
    }

    @Transactional
    public IssuedAttemptToken issueAttemptToken(Long environmentId, Long jobId, Long attemptId) {
        var a = attempts.findById(attemptId).orElseThrow(ServiceIdentityService::unauthorized);
        if (!Objects.equals(environmentId, a.getEnvironmentId())
                || !Objects.equals(jobId, a.getJobId())
                || !AttemptPersistenceService.ACTIVE.contains(a.getStatus())) throw unauthorized();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String id = UUID.randomUUID().toString().replace("-", "");
        String token =
                "bdp_att_"
                        + id
                        + "_"
                        + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var e = new BdpServiceIdentityEntity();
        e.setTokenId(id);
        e.setTokenHash(hash(token));
        e.setIdentityType("FLINK_ATTEMPT");
        e.setEnvironmentId(environmentId);
        e.setJobId(jobId);
        e.setAttemptId(attemptId);
        e.setStatus("ACTIVE");
        repository.saveAndFlush(e);
        return new IssuedAttemptToken(id, token);
    }

    @Transactional
    public AuthenticatedAttemptIdentity authenticateAttemptToken(String bearerToken) {
        if (bearerToken == null) throw unauthorized();
        String token = bearerToken.startsWith("Bearer ") ? bearerToken.substring(7) : bearerToken;
        if (!token.matches("bdp_att_[a-f0-9]{32}_[A-Za-z0-9_-]{43}")) throw unauthorized();
        var s =
                repository
                        .findByTokenHash(hash(token))
                        .orElseThrow(ServiceIdentityService::unauthorized);
        Instant now = Instant.now();
        if (!"ACTIVE".equals(s.getStatus())
                || !"FLINK_ATTEMPT".equals(s.getIdentityType())
                || (s.getExpiresAt() != null && !s.getExpiresAt().isAfter(now)))
            throw unauthorized();
        var a =
                attempts.findById(s.getAttemptId())
                        .orElseThrow(ServiceIdentityService::unauthorized);
        if (!Objects.equals(a.getEnvironmentId(), s.getEnvironmentId())
                || !Objects.equals(a.getJobId(), s.getJobId())
                || !AttemptPersistenceService.ACTIVE.contains(a.getStatus())) throw unauthorized();
        // Match the cluster registry's environment-wide collision fence. No secret is loaded here.
        Integer activeJob =
                jdbc.queryForObject(
                        "select count(*) from bdp_compute_job where id=? and environment_id=? and"
                                + " active_attempt_id=?",
                        Integer.class,
                        s.getJobId(),
                        s.getEnvironmentId(),
                        s.getAttemptId());
        if (activeJob == null || activeJob != 1) throw unauthorized();
        Integer fenced =
                jdbc.queryForObject(
                        "select count(*) from bdp_cluster where id=? and status='FENCED_COLLISION'",
                        Integer.class,
                        a.getClusterId());
        Integer envFenced =
                jdbc.queryForObject(
                        "select count(*) from bdp_cluster where environment_id=? and"
                                + " status='FENCED_COLLISION'",
                        Integer.class,
                        s.getEnvironmentId());
        if ((fenced != null && fenced > 0) || (envFenced != null && envFenced > 0))
            throw unauthorized();
        if (repository.touchActive(s.getId(), now) != 1) throw unauthorized();
        return new AuthenticatedAttemptIdentity(
                s.getEnvironmentId(), s.getJobId(), s.getAttemptId(), s.getTokenId());
    }

    @Transactional
    public void revokeTokensForAttempt(Long attemptId) {
        repository.revokeAttempt(attemptId, Instant.now());
        retireAfterCommit(attemptId);
    }

    @Transactional
    public void revokeTokensForJob(Long jobId) {
        var ids =
                jdbc.queryForList(
                        "select distinct attempt_id from bdp_service_identity where job_id=?",
                        Long.class,
                        jobId);
        repository.revokeJob(jobId, Instant.now());
        ids.forEach(this::retireAfterCommit);
    }

    private void retireAfterCommit(Long id) {
        Runnable retire =
                () -> {
                    files.retireAllForKey("attempt-" + id);
                    if (cleanup != null) cleanup.afterRevocation();
                };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            retire.run();
                        }
                    });
        } else retire.run();
    }

    private static String hash(String token) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static BdpException unauthorized() {
        return new BdpException(
                "ATTEMPT_TOKEN_UNAUTHORIZED", "Attempt identity is invalid or revoked", 401);
    }
}
