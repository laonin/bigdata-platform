package com.bdp.jobops.service;

import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.JobCutoverProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bdp.jobops.entity.*;
import com.bdp.jobops.repository.*;
import com.bdp.jobops.submitter.SubmissionResult;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

import java.time.Instant;
import java.util.*;

/** Owns short transactions; never performs remote I/O while holding the job lock. */
@Service
public class AttemptPersistenceService {
    public static final Set<String> ACTIVE =
            Set.of(
                    "SUBMITTING",
                    "REPLAYING",
                    "WARMING_UP",
                    "RUNNING",
                    "ONLINE",
                    "UNKNOWN",
                    "CANCEL_REQUESTED");
    static final Set<String> REMOTE = Set.of("RUNNING", "CANCELED", "FAILED", "FINISHED");
    private static final Set<String> TERMINAL = Set.of("CANCELED", "FAILED", "FINISHED");

    public record PreparedAttempt(
            BdpJobSubmissionAttemptEntity attempt,
            ServiceIdentityService.IssuedAttemptToken issuedToken) {}

    public record ReplayPlan(long cutoverTs, long offlineWatermarkMs, long lookbackMs, long startMs) {}

    private final BdpComputeJobRepository jobs;
    private final BdpJobSubmissionAttemptRepository attempts;
    private final ServiceIdentityService identities;

    private final Optional<JobCutoverProvider> cutovers;
    private final ObjectMapper mapper;

    public AttemptPersistenceService(
            Optional<JobCutoverProvider> cutovers, ObjectMapper mapper,
            BdpComputeJobRepository jobs,
            BdpJobSubmissionAttemptRepository attempts,
            ServiceIdentityService identities) {
        this.cutovers = cutovers;
        this.mapper = mapper;
        this.jobs = jobs;
        this.attempts = attempts;
        this.identities = identities;
    }

    /** Preserve non-cutover callers. A bare timestamp cannot authorize a replay. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PreparedAttempt createSubmittingAttemptInNewTx(
            BdpComputeJobEntity desired, String mode, Long cutoverTs, Long skew, String endOffsetsJson) {
        if (cutoverTs != null)
            throw new BdpException("CUTOVER_EVIDENCE_REQUIRED", "Verified replay plan required", 409);
        return createLaunchAttemptInNewTx(desired, mode, null, skew, endOffsetsJson);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PreparedAttempt createLaunchAttemptInNewTx(
            BdpComputeJobEntity desired,
            String mode,
            ReplayPlan replay,
            Long skew,
            String endOffsetsJson) {
        return createLaunchAttemptInNewTx(desired, mode, replay, skew, endOffsetsJson, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PreparedAttempt createLaunchAttemptInNewTx(
            BdpComputeJobEntity desired, String mode, ReplayPlan replay, Long skew,
            String endOffsetsJson, JobCutoverProvider.Subscription subscription) {
        BdpComputeJobEntity job =
                desired.getId() == null
                        ? jobs.saveAndFlush(desired)
                        : jobs.findByIdForUpdate(desired.getId())
                                .orElseThrow(
                                        () ->
                                                new BdpException(
                                                        JobErrors.JOB_NOT_FOUND,
                                                        "Job not found",
                                                        404));
        if (attempts.existsByJobIdAndStatusIn(job.getId(), ACTIVE))
            throw new BdpException(
                    JobErrors.JOB_ACTIVE_ATTEMPT_EXISTS,
                    "Reconcile the active attempt before submitting again",
                    409);
        if (job != desired) copyLaunchSettings(desired, job);
        var a = new BdpJobSubmissionAttemptEntity();
        a.setEnvironmentId(job.getEnvironmentId());
        a.setJobId(job.getId());
        a.setClusterId(job.getFlinkClusterId());
        a.setAttemptNo(Math.toIntExact(attempts.countByJobId(job.getId()) + 1));
        a.setSubmissionMode(mode);
        a.setIdempotencyKey(UUID.randomUUID().toString());
        a.setCorrelationId(UUID.randomUUID().toString().replace("-", ""));
        a.setStatus("SUBMITTING");
        a.setParallelism(job.getParallelism());
        if (replay != null) {
            a.setCutoverTs(replay.cutoverTs());
            a.setOfflineWatermarkMs(replay.offlineWatermarkMs());
            a.setMaxWindowLookbackMs(replay.lookbackMs());
            a.setReplayStartTimestampMs(replay.startMs());
        }
        a.setMaxOutOfOrdernessMs(skew);
        a.setEndOffsetsJson(endOffsetsJson);
        if (subscription != null) {
            try {
                a.setSourceBindingsJson(mapper.writeValueAsString(subscription));
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Cannot serialize Kafka bindings", ex);
            }
        }
        a = attempts.saveAndFlush(a);
        if (cutovers.isPresent())
            cutovers.get().initializeAttempt(job.getEnvironmentId(), job.getId(), a.getId(),
                    subscription, a.getCutoverTs(), a.getMaxWindowLookbackMs());
        job.setActiveAttemptId(a.getId());
        job.setStatus("SUBMITTING");
        job.setFlinkJobId(null);
        job.setFlinkRestUrl(null);
        job.setErrorMessage(null);
        jobs.saveAndFlush(job);
        return new PreparedAttempt(
                a, identities.issueAttemptToken(a.getEnvironmentId(), job.getId(), a.getId()));
    }

    private static void copyLaunchSettings(BdpComputeJobEntity desired, BdpComputeJobEntity job) {
        job.setJobName(desired.getJobName());
        job.setFlinkClusterId(desired.getFlinkClusterId());
        job.setDatasourceIdsJson(desired.getDatasourceIdsJson());
        job.setSinkIdsJson(desired.getSinkIdsJson());
        job.setJobConfigJson(desired.getJobConfigJson());
        job.setParallelism(desired.getParallelism());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public BdpJobSubmissionAttemptEntity transitionInNewTx(
            Long id, String state, SubmissionResult result, String safeError) {
        var jobId =
                attempts.findJobId(id)
                        .orElseThrow(
                                () ->
                                        new BdpException(
                                                JobErrors.ATTEMPT_NOT_FOUND,
                                                "Attempt not found",
                                                404));
        var job = jobs.findByIdForUpdate(jobId).orElseThrow();
        var a = attempts.findByIdForUpdate(id).orElseThrow();
        if (!Objects.equals(job.getActiveAttemptId(), id) || TERMINAL.contains(a.getStatus()))
            return a;
        state = nextState(a, state);
        mergeRemoteIdentity(a, result);
        if ("RUNNING".equals(state) && (a.getFlinkJobId() == null || a.getFlinkJobId().isBlank()))
            throw new BdpException(
                    JobErrors.ATTEMPT_IDENTITY_UNCONFIRMED,
                    "RUNNING requires a confirmed remote JobID",
                    409);
        a.setStatus(state);
        a.setErrorMessage(safeError);
        a.setUpdatedAt(Instant.now());
        if (TERMINAL.contains(state)) a.setEndedAt(Instant.now());
        job.setStatus(state);
        job.setFlinkJobId(a.getFlinkJobId());
        job.setFlinkRestUrl(a.getResolvedRestUrl());
        job.setErrorMessage(safeError);
        jobs.saveAndFlush(job);
        attempts.saveAndFlush(a);
        if (TERMINAL.contains(state)) identities.revokeTokensForAttempt(id);
        return a;
    }

    private static final Map<String, Set<String>> TRANSITIONS =
            Map.of(
                    "SUBMITTING", ACTIVE,
                    "UNKNOWN",
                            Set.of(
                                    "RUNNING",
                                    "CANCEL_REQUESTED",
                                    "REPLAYING",
                                    "WARMING_UP",
                                    "ONLINE"),
                    "RUNNING", Set.of("CANCEL_REQUESTED", "REPLAYING", "WARMING_UP", "ONLINE"),
                    "REPLAYING", Set.of("CANCEL_REQUESTED", "WARMING_UP", "ONLINE"),
                    "WARMING_UP", Set.of("CANCEL_REQUESTED", "ONLINE"),
                    "ONLINE", Set.of("CANCEL_REQUESTED"),
                    "CANCEL_REQUESTED", Set.of());

    static String nextState(BdpJobSubmissionAttemptEntity attempt, String requested) {
        String current = attempt.getStatus();
        if (!ACTIVE.contains(current)) return current;
        if (TERMINAL.contains(requested)) return requested;
        if (!ACTIVE.contains(requested))
            throw new BdpException(
                    JobErrors.ATTEMPT_INVALID_STATE, "Unsupported attempt state", 409);
        if (!TRANSITIONS.get(current).contains(requested)) return current;
        if ("ONLINE".equals(requested)
                && (!Boolean.TRUE.equals(attempt.getCatchupCompleted())
                        || attempt.getPostCatchupCheckpointId() == null))
            throw new BdpException(
                    JobErrors.ATTEMPT_CATCHUP_REQUIRED,
                    "ONLINE requires catch-up and a subsequent checkpoint",
                    409);
        return requested;
    }

    private static void mergeRemoteIdentity(
            BdpJobSubmissionAttemptEntity a, SubmissionResult result) {
        if (result == null) return;
        a.setFlinkJobId(mergeId(a.getFlinkJobId(), result.flinkJobId()));
        a.setExternalAppId(mergeId(a.getExternalAppId(), result.externalAppId()));
        if (result.resolvedRestUrl() != null) a.setResolvedRestUrl(result.resolvedRestUrl());
    }

    private static String mergeId(String stored, String observed) {
        if (observed == null) return stored;
        if (stored != null && !stored.equals(observed))
            throw new BdpException(
                    JobErrors.ATTEMPT_IDENTITY_CONFLICT, "Remote identity changed", 409);
        return observed;
    }
}
