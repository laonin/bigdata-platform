package com.bdp.jobops.service;

import com.bdp.cluster.context.*;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.service.*;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.spi.JobCutoverProvider;
import com.bdp.jobops.service.AttemptPersistenceService.ReplayPlan;
import com.bdp.common.dto.flink.*;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.*;
import com.bdp.datasource.dto.ResolvedDatasourceSpec;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.jobops.dto.*;
import com.bdp.jobops.entity.*;
import com.bdp.jobops.repository.*;
import com.bdp.jobops.submitter.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
public class ComputeJobService {
    @FunctionalInterface
    public interface RuntimeAccess {
        boolean canOverrideArtifacts();
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private RuntimeAccess runtimeAccess = () -> false;

    private static final Set<String> ARTIFACTS = Set.of("jarUri", "jarPath", "k8sContainerImage", "entryClass");

    private Map<String, Object> takeOverrides(ComputeJobLaunchRequest req, Map<String, Object> options) {
        var overrides = new LinkedHashMap<>(req.runtimeOverrides());
        for (String key : ARTIFACTS) {
            if (options.containsKey(key)) overrides.put(key, options.remove(key));
        }
        boolean customCallback = options.containsKey("platformCallbackUrl") && !runtimeArguments.isConfiguredCallback(options);
        if (customCallback) runtimeArguments.validateCallback(options);
        if (!runtimeAccess.canOverrideArtifacts() && (!overrides.isEmpty() || customCallback))
            throw error("CUSTOM_RUNTIME_ARTIFACT_REQUIRES_ADMIN", "Custom runtime settings require ADMIN", 403);
        overrides.forEach((key, value) -> {
            if (!(value instanceof String text) || text.isBlank() || text.startsWith("-")
                    || text.chars().anyMatch(Character::isISOControl))
                throw error(JobErrors.JOB_INVALID_CONFIG, "Invalid runtime artifact", 400);
        });
        return overrides;
    }

    private final BdpComputeJobRepository jobs;
    private final BdpJobSubmissionAttemptRepository attempts;
    private final DatasourceService datasources;
    private final ClusterService clusters;
    private final EnvironmentContextResolver environments;
    private final MaintenanceGateService gate;
    private final AttemptPersistenceService persistence;
    private final KafkaLaunchSnapshotService snapshots;
    private final RuntimeArguments runtimeArguments;
    private final Optional<JobCutoverProvider> cutovers;
    private AttemptFiles shared = new AttemptFiles("", "");

    @org.springframework.beans.factory.annotation.Autowired
    public void setAttemptFiles(AttemptFiles shared) {
        this.shared = shared;
    }

    private final ObjectMapper mapper;
    private final KeytabMaterializer files;
    private final Map<String, FlinkJobSubmitter> submitters = new HashMap<>();

    public ComputeJobService(
            BdpComputeJobRepository jobs,
            BdpJobSubmissionAttemptRepository attempts,
            DatasourceService datasources,
            ClusterService clusters,
            EnvironmentContextResolver environments,
            MaintenanceGateService gate,
            AttemptPersistenceService persistence,
            KafkaLaunchSnapshotService snapshots,
            ObjectMapper mapper,
            KeytabMaterializer files,
            RuntimeArguments runtimeArguments,
            Optional<JobCutoverProvider> cutovers,
            List<FlinkJobSubmitter> submitters) {
        this.cutovers = cutovers;
        this.jobs = jobs;
        this.attempts = attempts;
        this.datasources = datasources;
        this.clusters = clusters;
        this.environments = environments;
        this.gate = gate;
        this.persistence = persistence;
        this.snapshots = snapshots;
        this.mapper = mapper;
        this.files = files;
        this.runtimeArguments = runtimeArguments;
        for (var s : submitters)
            if (this.submitters.putIfAbsent(s.supportedMode(), s) != null)
                throw new IllegalStateException("Duplicate Flink submission mode");
    }

    // Deliberately nontransactional: the attempt transaction must commit before ANY Flink
    // submission.
    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ComputeJobResponse launchJob(ComputeJobLaunchRequest req, String headerEnv) {
        if (req == null) throw error(JobErrors.JOB_INVALID_REQUEST, "Request required", 400);
        var options = new LinkedHashMap<>(req.getJobConfig());
        var overrides = takeOverrides(req, options);
        var ctx = environments.resolveForMutation(headerEnv, req.getEnvironmentCode());
        gate.assertReadyForMutation();
        if (req.getEnvironmentId() != null)
            environments.requireSameEnvironment(
                    ctx.environmentId(), req.getEnvironmentId(), "JOB", req.getJobCode());
        if (req.getJobCode() == null
                || !req.getJobCode().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
                || req.getJobName() == null
                || req.getJobName().isBlank()
                || req.getJobName().length() > 128)
            throw error(JobErrors.JOB_INVALID_REQUEST, "Valid jobCode and jobName required", 400);
        if (req.getParallelism() == null || req.getParallelism() < 1)
            throw error(JobErrors.JOB_INVALID_REQUEST, "Positive parallelism required", 400);
        var existing = jobs.findByEnvironmentIdAndJobCode(ctx.environmentId(), req.getJobCode());
        if (req.isCreateOnly() && existing.isPresent()) throw jobCodeAlreadyExists();
        if (existing.isPresent()
                && attempts.existsByJobIdAndStatusIn(
                        existing.get().getId(), AttemptPersistenceService.ACTIVE))
            throw error(
                    JobErrors.JOB_ACTIVE_ATTEMPT_EXISTS,
                    "Reconcile the active attempt before submitting again",
                    409);
        var selections = resolveBindings(ctx.environmentId(), req.getDatasourceIds(), req.getSinkIds());
        // Legacy relaunches without either field retain their previous contract. Never ignore a partial review.
        if (req.isCreateOnly() || req.getExpectedSourceVersions() != null || req.getExpectedSinkVersions() != null) {
            requireReviewedVersions(req.getExpectedSourceVersions(), selections.sources());
            requireReviewedVersions(req.getExpectedSinkVersions(), selections.sinks());
        }
        var sources = selections.sources();
        var cluster = resolveFlinkCluster(req, ctx.environmentId());
        String mode = mode(cluster);
        var submitter = requireSubmitter(mode);
        if (overrides.containsKey("jarUri") && overrides.containsKey("jarPath"))
            throw error(JobErrors.JOB_INVALID_CONFIG, "Select one runtime JAR", 400);
        if (overrides.containsKey("k8sContainerImage") && !"KUBERNETES_APPLICATION".equals(mode))
            throw error(JobErrors.JOB_INVALID_CONFIG, "Container images require Kubernetes application mode", 400);
        if (overrides.containsKey("jarPath") && !"SESSION_REST".equals(mode))
            throw error(JobErrors.JOB_INVALID_CONFIG, "Local JAR paths require Session REST", 400);
        if ("SESSION_REST".equals(mode) && overrides.containsKey("jarUri")) {
            try {
                java.nio.file.Path.of(java.net.URI.create(overrides.get("jarUri").toString()));
            } catch (IllegalArgumentException | java.nio.file.FileSystemNotFoundException invalid) {
                throw error(JobErrors.JOB_INVALID_CONFIG, "Session REST requires a local file URI", 400);
            }
        }
        submitter.validateCluster(cluster);
        Map<String, Object> config = validatedConfig(options);
        runtimeArguments.validateCallback(config);
        long skew = number(config, "maxOutOfOrdernessMs", 900000);
        var bindings = sources.stream().map(ResolvedDatasourceSpec::sourceBinding).toList();
        long horizon = existing.isPresent() && cutovers.isPresent()
                ? cutovers.get().validateSources(ctx.environmentId(), existing.get().getId(), bindings) : 0L;
        ReplayPlan replay = null;
        boolean windowOnly = false;
        if (config.containsKey("cutoverTs")) {
            var job = existing.orElseThrow(ComputeJobService::missingEvidence);
            long requested = number(config, "cutoverTs", 0);
            var proof = cutovers.orElseThrow(ComputeJobService::missingEvidence)
                    .verify(ctx.environmentId(), job.getId(), requested);
            replay = verifiedReplay(proof, requested, config, skew);
            windowOnly = proof.windowOnly();
        } else if (existing.isPresent() && cutovers.isPresent()) {
            long launchTs = System.currentTimeMillis();
            var proof = cutovers.get().automaticReplay(ctx.environmentId(), existing.get().getId(), launchTs);
            if (proof.isPresent()) {
                replay = verifiedReplay(proof.get(), launchTs, config, skew);
                windowOnly = proof.get().windowOnly();
            }
        }
        long required = JobCutoverProvider.requiredStateTtlDays(Math.max(horizon, replay == null ? 0L : replay.lookbackMs()));
        long ttl = number(config, "stateTtlDays", required);
        if (ttl < required)
            throw error("STATE_TTL_TOO_SHORT", "stateTtlDays must be at least " + required, 400);
        if (ttl > Long.MAX_VALUE / 86_400_000L)
            throw error(JobErrors.JOB_INVALID_CONFIG, "State TTL exceeds supported duration", 400);
        config.put("stateTtlDays", ttl);
        var connection = sources.get(0).connectionConfig();
        if ("GSSAPI"
                .equalsIgnoreCase(
                        Objects.toString(
                                        connection.getOrDefault(
                                                "saslMechanism", connection.get("sasl.mechanism")),
                                        "")
                                .trim())) {
            try {
                shared.requireMount();
            } catch (SubmissionFailure ex) {
                throw error(
                        JobErrors.KAFKA_KEYTAB_DELIVERY_REQUIRED,
                        "Configure the runtime keytab mount before submission",
                        409);
            }
        }
        var snapshot =
                snapshots.capture(sources, replay == null ? null : replay.startMs());
        validateOffsets(sources, snapshot.endOffsets());
        // Capture can take seconds. Do not create an attempt from a stale input or destination.
        recheckBindings(ctx.environmentId(), selections, cluster);
        if (snapshot.retentionInsufficient()) {
            if (!windowOnly || replay == null || replay.lookbackMs() <= 0 || existing.isEmpty())
                throw error("KAFKA_RETENTION_INSUFFICIENT",
                        "Kafka replay coverage is insufficient or unproven. Restore coverage and check the baseline.", 409);
            if (!req.acceptsWindowWarmupFor(existing.get().getId()))
                throw error("KAFKA_WARMUP_CONFIRMATION_REQUIRED",
                        "Kafka history may be incomplete. Restore coverage, or explicitly confirm WARMING_UP "
                                + "with confirmWindowWarmupForJobId set to this job ID. Results may be incomplete until ONLINE.", 409);
        }
        config.put("retentionInsufficient", snapshot.retentionInsufficient());
        var job = prepareJob(req, existing, ctx.environmentId(), cluster.id(), config, selections);
        AttemptPersistenceService.PreparedAttempt prepared;
        try {
            prepared =
                    persistence.createLaunchAttemptInNewTx(
                            job, mode, replay, skew, json(snapshot.endOffsets()),
                            new JobCutoverProvider.Subscription(bindings, ttl, snapshot.retentionInsufficient()));
        } catch (DataIntegrityViolationException ex) {
            // A concurrent insert may win after our lookup. The REQUIRES_NEW transaction
            // has rolled back here. Never retry as an update or mask unrelated constraints.
            if (req.isCreateOnly()) {
                if (isJobCodeDuplicate(ex)) throw jobCodeAlreadyExists();
                throw ex;
            }
            throw error(
                    JobErrors.JOB_ACTIVE_ATTEMPT_EXISTS,
                    "Concurrent launch exists; reload job",
                    409);
        }
        // Runtime artifacts are scoped to this submission and never persisted in job_config_json.
        config.putAll(overrides);
        return submitPrepared(prepared, submitter, cluster, config, selections);
    }

    private static void requireReviewedVersions(com.fasterxml.jackson.databind.JsonNode versions,
                                                List<ResolvedDatasourceSpec> assets) {
        if (versions == null || !versions.isObject() || versions.size() != assets.size())
            throw incompleteReview();
        Set<Long> reviewed = new HashSet<>();
        for (var asset : assets) {
            var version = versions.path(asset.id().toString());
            if (!reviewed.add(asset.id()) || !version.isIntegralNumber()
                    || !version.canConvertToInt() || version.intValue() < 1)
                throw incompleteReview();
            if (version.intValue() != asset.version())
                throw error("JOB_BINDING_CHANGED", "An asset changed. Refresh and review inputs and outputs again.", 409);
        }
    }

    private static BdpException incompleteReview() {
        return error("JOB_BINDING_REQUIRED", "Review all selected inputs and outputs before submitting.", 400);
    }

    private record LaunchBindings(List<ResolvedDatasourceSpec> sources, List<ResolvedDatasourceSpec> sinks) {}

    // Compare resolved values, including mapping changes, in memory only. Never serialize the resolved
    // configuration or put it into an exception. Snapshot capture and remote submit run outside a DB lock.
    private void recheckBindings(Long environmentId, LaunchBindings captured, ResolvedClusterConfig flink) {
        environments.resolveActiveById(environmentId);
        for (var source : captured.sources()) {
            var current = verified(environmentId, source.id());
            if (!source.equals(current) || !source.sourceBinding().equals(current.sourceBinding()))
                throw error("ATTEMPT_SOURCE_MISMATCH",
                        "Kafka source changed. Refresh sources, review the topic and parser, and submit again.", 409);
        }
        for (var sink : captured.sinks()) {
            if (!sink.equals(verified(environmentId, sink.id())))
                throw error("ATTEMPT_SINK_MISMATCH",
                        "Output changed. Refresh the destinations and verify the selected output before submitting.", 409);
        }
        if (!flink.equals(clusters.requireActiveVerifiedCluster(environmentId, flink.id())))
            throw error(JobErrors.JOB_CLUSTER_MISMATCH, "Flink configuration changed. Review the cluster.", 409);
    }

    private static BdpException jobCodeAlreadyExists() {
        return error(JobErrors.JOB_CODE_ALREADY_EXISTS,
                "Job code already exists in this environment. Choose a different code.", 409);
    }

    private static boolean isJobCodeDuplicate(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (!(cause instanceof ConstraintViolationException violation)) continue;
            String name = violation.getConstraintName();
            if (name == null) return false;
            // MySQL can qualify the key with the table. H2 reports its backing index.
            String key = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            if ("23505".equals(violation.getSQLState()))
                return key.matches("uk_bdp_env_compute_job_code(_index_[0-9a-f]+)?");
            return "23000".equals(violation.getSQLState()) && violation.getErrorCode() == 1062
                    && "uk_bdp_env_compute_job_code".equals(key);
        }
        return false;
    }

    private ReplayPlan verifiedReplay(JobCutoverProvider.Evidence evidence, long requested,
                                      Map<String, Object> config, long skew) {
        if (evidence == null || evidence.requiredLookbackMs() < 0) throw missingEvidence();
        long boundary = Math.min(requested, evidence.offlineWatermarkMs());
        long lookback = number(config, "maxWindowLookbackMs", evidence.requiredLookbackMs());
        if (lookback < evidence.requiredLookbackMs() || lookback >= boundary || skew >= boundary - lookback)
            throw missingEvidence();
        config.put("cutoverTs", boundary);
        config.put("maxWindowLookbackMs", lookback);
        return new ReplayPlan(boundary, evidence.offlineWatermarkMs(), lookback, boundary - lookback - skew);
    }

    private static void validateOffsets(List<ResolvedDatasourceSpec> sources, Map<String, Long> offsets) {
        int seen = 0;
        for (var source : sources) {
            String prefix = source.connectionConfig().get("topic") + ":";
            int partition = 0;
            while (offsets.containsKey(prefix + partition)) {
                Long end = offsets.get(prefix + partition++);
                if (end == null || end < 0) throw missingEvidence();
                seen++;
            }
            if (partition == 0) throw missingEvidence();
        }
        if (seen != offsets.size()) throw missingEvidence();
    }

    private static BdpException missingEvidence() {
        return new BdpException("CUTOVER_EVIDENCE_REQUIRED",
                "Verified baseline, sufficient replay horizon and complete launch offsets required", 409);
    }

    private ResolvedClusterConfig resolveFlinkCluster(
            ComputeJobLaunchRequest req, Long environmentId) {
        Long clusterId = req.getFlinkClusterId();
        if (clusterId == null && req.getFlinkClusterCode() != null)
            clusterId = clusters.getClusterByCode(environmentId, req.getFlinkClusterCode()).getId();
        if (clusterId == null)
            clusterId =
                    clusters.findDefaultDecryptedCluster(environmentId, "FLINK")
                            .orElseThrow(
                                    () ->
                                            error(
                                                    JobErrors.JOB_FLINK_CLUSTER_REQUIRED,
                                                    "Select a verified Flink cluster",
                                                    400))
                            .id();
        var cluster = clusters.requireActiveVerifiedCluster(environmentId, clusterId);
        if (!"FLINK".equals(cluster.clusterType()))
            throw error(JobErrors.JOB_INVALID_FLINK_CLUSTER, "Expected a Flink cluster", 400);
        String mode = mode(cluster);
        if (req.getFlinkClusterCode() != null
                && !req.getFlinkClusterCode().equals(cluster.clusterCode()))
            throw error(JobErrors.JOB_CLUSTER_MISMATCH, "Flink cluster selectors disagree", 400);
        if ((req.getDeploymentMode() != null && !req.getDeploymentMode().equals(mode))
                || (req.getSubmissionMode() != null && !req.getSubmissionMode().equals(mode)))
            throw error(
                    JobErrors.JOB_DEPLOYMENT_MODE_MISMATCH,
                    "Submission mode is owned by the selected cluster",
                    400);
        return cluster;
    }

    private ComputeJobResponse submitPrepared(
            AttemptPersistenceService.PreparedAttempt prepared,
            FlinkJobSubmitter submitter,
            ResolvedClusterConfig cluster,
            Map<String, Object> config,
            LaunchBindings captured) {
        var a = prepared.attempt();
        var job = jobs.findById(a.getJobId()).orElseThrow();
        // A concurrent edit during the attempt transaction must not start Flink either.
        try {
            recheckBindings(a.getEnvironmentId(), captured, cluster);
        } catch (RuntimeException changed) {
            persistence.transitionInNewTx(a.getId(), "FAILED", null, "Review sources, outputs and Flink cluster before submission");
            throw changed;
        }
        var context =
                new SubmissionContext(job, a, cluster, config, prepared.issuedToken().token());
        SubmissionResult result;
        try {
            result = submitter.submit(context);
        } catch (SubmissionFailure ex) {
            persistence.transitionInNewTx(
                    a.getId(),
                    ex.isAmbiguous() ? "UNKNOWN" : "FAILED",
                    null,
                    ex.isAmbiguous()
                            ? "Submission outcome unknown; reconcile remotely"
                            : "Submission failed before execution");
            return reload(job.getId());
        } catch (BdpException ex) {
            persistence.transitionInNewTx(
                    a.getId(), "FAILED", null, "Submission configuration rejected");
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
            persistence.transitionInNewTx(
                    a.getId(), "UNKNOWN", null, "Submission outcome unknown; reconcile remotely");
            return reload(job.getId());
        }
        persistence.transitionInNewTx(a.getId(), result.status(), result, null);
        return reload(job.getId());
    }

    private BdpComputeJobEntity prepareJob(
            ComputeJobLaunchRequest req,
            Optional<BdpComputeJobEntity> existing,
            Long environmentId,
            Long clusterId,
            Map<String, Object> config,
            LaunchBindings selections) {
        var job = new BdpComputeJobEntity();
        job.setId(existing.map(BdpComputeJobEntity::getId).orElse(null));
        job.setEnvironmentId(environmentId);
        job.setFlinkClusterId(clusterId);
        job.setJobCode(req.getJobCode());
        job.setJobName(req.getJobName().trim());
        job.setParallelism(req.getParallelism());
        job.setDatasourceIdsJson(json(selections.sources().stream().map(ResolvedDatasourceSpec::id).toList()));
        job.setSinkIdsJson(json(selections.sinks().stream().map(ResolvedDatasourceSpec::id).toList()));
        job.setJobConfigJson(json(config));
        return job;
    }

    public List<ResolvedDatasourceSpec> validateBindings(
            Long environmentId, List<Long> sourceIds, List<Long> sinkIds) {
        return resolveBindings(environmentId, sourceIds, sinkIds).sources();
    }

    private LaunchBindings resolveBindings(Long environmentId, List<Long> sourceIds, List<Long> sinkIds) {
        if (sourceIds == null || sourceIds.isEmpty())
            throw error(
                    JobErrors.JOB_INVALID_REQUEST, "At least one Kafka datasource required", 400);
        List<ResolvedDatasourceSpec> sources = new ArrayList<>();
        Set<Long> kafkaClusters = new HashSet<>();
        Set<String> topics = new HashSet<>();
        for (Long id : sourceIds) {
            var ds = verified(environmentId, id);
            if (ds.datasourceType() != DatasourceType.KAFKA || !"KAFKA".equals(ds.clusterType()))
                throw error(JobErrors.JOB_INVALID_SOURCE, "Source must be KAFKA", 400);
            kafkaClusters.add(ds.clusterId());
            if (kafkaClusters.size() > 1)
                throw error(
                        JobErrors.JOB_MULTI_KAFKA_CLUSTER_UNSUPPORTED,
                        "A job can bind only one Kafka cluster",
                        400);
            String topic = Objects.toString(ds.connectionConfig().get("topic"), "").trim();
            if (topic.isBlank())
                throw error(JobErrors.JOB_INVALID_SOURCE, "Kafka topic is required", 400);
            if (!topics.add(topic))
                throw error(
                        JobErrors.JOB_DUPLICATE_KAFKA_TOPIC,
                        "Kafka topic bindings must be unique",
                        400);
            sources.add(ds);
        }
        List<ResolvedDatasourceSpec> sinks = new ArrayList<>();
        for (Long id : sinkIds == null ? List.<Long>of() : sinkIds) {
            var ds = verified(environmentId, id);
            if (ds.datasourceType() != DatasourceType.HBASE_SINK
                    && ds.datasourceType() != DatasourceType.DORIS_SINK)
                throw error(
                        JobErrors.JOB_INVALID_SINK,
                        "Only HBASE_SINK and DORIS_SINK are supported",
                        400);
            String expected = ds.datasourceType() == DatasourceType.HBASE_SINK ? "HBASE" : "DORIS";
            if (!expected.equals(ds.clusterType()))
                throw error(
                        JobErrors.JOB_INVALID_SINK,
                        "Sink cluster does not provide the required storage capability",
                        400);
            sinks.add(ds);
        }
        return new LaunchBindings(List.copyOf(sources), List.copyOf(sinks));
    }

    private ResolvedDatasourceSpec verified(Long env, Long id) {
        var ds = datasources.resolveDatasourceFullSpec(env, id);
        environments.requireSameEnvironment(env, ds.environmentId(), "DATASOURCE", id);
        if (!Objects.equals(id, ds.id()))
            throw error("KAFKA".equals(ds.clusterType()) ? "ATTEMPT_SOURCE_MISMATCH" : "ATTEMPT_SINK_MISMATCH",
                    "The selected asset no longer matches. Refresh the catalogue.", 409);
        if (!"ACTIVE".equals(ds.status()) || !ds.physicalVerified() || ds.clusterId() == null)
            throw error(
                    JobErrors.DATASOURCE_VERIFICATION_REQUIRED,
                    "Datasource must be ACTIVE and physically verified",
                    409);
        clusters.requireActiveVerifiedCluster(env, ds.clusterId());
        return ds;
    }

    @Transactional(readOnly = true)
    public List<ComputeJobResponse> listJobs(String h, String q) {
        return jobs
                .findByEnvironmentIdOrderByIdAsc(environments.resolveForRead(h, q).environmentId())
                .stream()
                .map(this::response)
                .toList();
    }

    @Transactional(readOnly = true)
    public ComputeJobResponse getJob(Long id, String h, String q) {
        return response(scoped(id, environments.resolveForRead(h, q).environmentId()));
    }

    @Transactional(readOnly = true)
    public AttemptLogResponse getAttemptLogs(Long jobId, Long attemptId, String query, String headerEnv, String queryEnv) {
        Long envId = environments.resolveForRead(headerEnv, queryEnv).environmentId();
        var job = scoped(jobId, envId);
        var attempt = attempts.findById(attemptId)
                .filter(a -> Objects.equals(a.getJobId(), job.getId()) && Objects.equals(a.getEnvironmentId(), envId))
                .orElseThrow(() -> error(JobErrors.ATTEMPT_NOT_FOUND, "Attempt not found", 404));
        String errorSource;
        String content;
        if (attempt.getErrorMessage() != null && !attempt.getErrorMessage().isBlank()) {
            errorSource = "ATTEMPT";
            content = attempt.getErrorMessage();
        } else if (Objects.equals(job.getActiveAttemptId(), attempt.getId())
                && job.getErrorMessage() != null && !job.getErrorMessage().isBlank()) {
            errorSource = "JOB_SUMMARY";
            content = job.getErrorMessage();
        } else {
            errorSource = "ATTEMPT";
            content = "";
        }
        String[] lines = content.isEmpty() ? new String[0] : content.split("\\r\\n?|\\n", -1);
        String needle = query == null ? "" : query;
        List<Integer> matched = new ArrayList<>();
        if (!needle.isEmpty()) {
            String lowerNeedle = needle.toLowerCase(Locale.ROOT);
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].toLowerCase(Locale.ROOT).contains(lowerNeedle)) {
                    matched.add(i + 1);
                }
            }
        }
        return new AttemptLogResponse(
                job.getId(),
                job.getJobCode(),
                attempt.getId(),
                attempt.getAttemptNo(),
                attempt.getStatus(),
                errorSource,
                content,
                lines.length,
                needle,
                matched);
    }

    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ComputeJobResponse cancelJob(Long id, String h) {
        var ctx = environments.resolveForMutation(h, null);
        gate.assertReadyForMutation();
        var job = scoped(id, ctx.environmentId());
        var a = active(job);
        if (!AttemptPersistenceService.ACTIVE.contains(a.getStatus())) return response(job);
        a = persistence.transitionInNewTx(a.getId(), "CANCEL_REQUESTED", null, null);
        if (!AttemptPersistenceService.ACTIVE.contains(a.getStatus())) return reload(id);
        boolean confirmed = false;
        try {
            var submitter = requireSubmitter(a.getSubmissionMode());
            if (submitter.isExperimental()
                    && (a.getFlinkJobId() == null || a.getResolvedRestUrl() == null)) {
                a = refreshIdentity(job, a, submitter, false);
                if (!AttemptPersistenceService.ACTIVE.contains(a.getStatus())) return reload(id);
            }
            confirmed = submitter.cancel(context(job, a));
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        persistence.transitionInNewTx(
                a.getId(),
                confirmed ? "CANCELED" : "CANCEL_REQUESTED",
                null,
                confirmed ? null : "Cancellation not confirmed; reconcile remotely");
        return reload(id);
    }

    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ComputeJobResponse syncStatus(Long id, String h) {
        return reconcile(id, h, null, null);
    }

    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public ComputeJobResponse reconcileApplication(
            Long id, String header, Long attemptId, String externalAppId) {
        if (attemptId == null
                || externalAppId == null
                || !externalAppId.matches("[A-Za-z0-9_-]{1,128}"))
            throw error(
                    JobErrors.JOB_INVALID_REQUEST,
                    "Attempt and application identifiers required",
                    400);
        return reconcile(id, header, attemptId, externalAppId);
    }

    private ComputeJobResponse reconcile(Long id, String header, Long expected, String external) {
        var env = environments.resolveForMutation(header, null);
        gate.assertReadyForMutation();
        var job = scoped(id, env.environmentId());
        var attempt = active(job);
        if (expected == null && !AttemptPersistenceService.ACTIVE.contains(attempt.getStatus()))
            return response(job);
        var submitter = requireSubmitter(attempt.getSubmissionMode());
        if (expected != null) {
            if (!expected.equals(attempt.getId())
                    || !submitter.isExperimental()
                    || !AttemptPersistenceService.ACTIVE.contains(attempt.getStatus())
                    || (attempt.getExternalAppId() != null
                            && !external.equals(attempt.getExternalAppId())))
                throw error(
                        JobErrors.ATTEMPT_IDENTITY_CONFLICT,
                        "Application does not match active attempt",
                        409);
            if (attempt.getExternalAppId() == null)
                submitter.validateExternalId(context(job, attempt), external);
            attempt.setExternalAppId(external);
        }
        if (AttemptPersistenceService.ACTIVE.contains(attempt.getStatus()))
            refreshIdentity(job, attempt, submitter, expected != null);
        return reload(id);
    }

    private BdpJobSubmissionAttemptEntity refreshIdentity(
            BdpComputeJobEntity job,
            BdpJobSubmissionAttemptEntity attempt,
            FlinkJobSubmitter submitter,
            boolean manual) {
        SubmissionResult seen = null;
        try {
            seen = submitter.observe(context(job, attempt));
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        if (seen == null || seen.flinkJobId() == null || "UNKNOWN".equals(seen.status())) {
            if (manual)
                throw error(
                        JobErrors.ATTEMPT_IDENTITY_UNCONFIRMED,
                        "Remote JobID could not be confirmed",
                        409);
            return attempt;
        }
        String state =
                AttemptPersistenceService.REMOTE.contains(seen.status())
                        ? seen.status()
                        : attempt.getStatus();
        return persistence.transitionInNewTx(attempt.getId(), state, seen, null);
    }

    private ComputeJobResponse reload(Long id) {
        return response(jobs.findById(id).orElseThrow());
    }

    /**
     * Internal authenticated endpoint only: this DTO contains decrypted Kafka client properties.
     */
    @Transactional(readOnly = true)
    public FlinkBootstrapSpecDto buildBootstrapSpec(Long attemptId) {
        var a =
                attempts.findById(attemptId)
                        .orElseThrow(
                                () -> error(JobErrors.ATTEMPT_NOT_FOUND, "Attempt not found", 404));
        var job = scoped(a.getJobId(), a.getEnvironmentId());
        if (!Objects.equals(job.getActiveAttemptId(), attemptId)
                || !AttemptPersistenceService.ACTIVE.contains(a.getStatus()))
            throw error(JobErrors.ATTEMPT_TOKEN_UNAUTHORIZED, "Attempt is no longer active", 401);
        var sources =
                validateBindings(
                        a.getEnvironmentId(),
                        ids(job.getDatasourceIdsJson()),
                        ids(job.getSinkIdsJson()));
        JobCutoverProvider.Subscription subscription;
        try {
            subscription = mapper.readValue(a.getSourceBindingsJson(), JobCutoverProvider.Subscription.class);
            if (!subscription.sources().equals(sources.stream().map(ResolvedDatasourceSpec::sourceBinding).toList()))
                throw new IllegalStateException();
        } catch (Exception ex) {
            throw error("ATTEMPT_SOURCE_MISMATCH", "Kafka subscription changed. Redeploy the job", 409);
        }
        var ds = sources.get(0);
        var cfg = map(job.getJobConfigJson());
        var dto = new FlinkBootstrapSpecDto();
        dto.setAttemptId(attemptId);
        dto.setJobId(job.getId());
        dto.setFlinkJobName(job.getJobName());
        dto.setEnvironmentCode(environments.resolveActiveById(a.getEnvironmentId()).envCode());
        dto.setKafkaClusterCode(ds.clusterCode());
        dto.setKafkaConfigVersion(ds.configVersion());
        dto.setKafkaClientProperties(bootstrapProperties(ds, attemptId, job.getId()));
        dto.setTopicBindings(
                sources.stream()
                        .map(
                                s ->
                                        new TopicSourceBindingDto(
                                                String.valueOf(s.connectionConfig().get("topic")),
                                                s.id(),
                                                s.datasourceCode(),
                                                s.eventFormat(),
                                                s.discriminatorField()))
                        .toList());
        applyLaunchSnapshot(dto, a, cfg);
        dto.setRetentionInsufficient(subscription.retentionInsufficient());
        return dto;
    }

    private void applyLaunchSnapshot(
            FlinkBootstrapSpecDto dto, BdpJobSubmissionAttemptEntity a, Map<String, Object> cfg) {
        dto.setCutoverTs(a.getCutoverTs());
        dto.setMaxOutOfOrdernessMs(
                a.getMaxOutOfOrdernessMs() == null ? 900000 : a.getMaxOutOfOrdernessMs());
        if (a.getCutoverTs() != null) {
            if (a.getOfflineWatermarkMs() == null || a.getOfflineWatermarkMs() < a.getCutoverTs()
                    || a.getMaxWindowLookbackMs() == null || a.getReplayStartTimestampMs() == null)
                throw missingEvidence();
            dto.setMaxWindowLookbackMs(a.getMaxWindowLookbackMs());
            dto.setReplayStartTimestampMs(a.getReplayStartTimestampMs());
            dto.setOfflineWatermarkMs(a.getOfflineWatermarkMs());
        } else {
            dto.setMaxWindowLookbackMs(number(cfg, "maxWindowLookbackMs", 0));
        }
        try {
            dto.setEndOffsetsAtLaunch(
                    mapper.readValue(
                            a.getEndOffsetsJson(), new TypeReference<Map<String, Long>>() {}));
        } catch (Exception ex) {
            throw error(
                    JobErrors.ATTEMPT_SNAPSHOT_INVALID, "Persisted Kafka snapshot is invalid", 409);
        }
        dto.setRetentionInsufficient(Boolean.TRUE.equals(cfg.get("retentionInsufficient")));
        dto.setMaxMetadataStaleSeconds(
                Math.toIntExact(number(cfg, "maxMetadataStaleSeconds", 300)));
        dto.setPollIntervalMs(number(cfg, "pollIntervalMs", 5000));
    }

    private Map<String, String> bootstrapProperties(
            ResolvedDatasourceSpec ds, Long attemptId, Long jobId) {
        String key = "bootstrap-" + attemptId + "-" + ds.clusterId();
        try (var built =
                KafkaClientPropertiesFactory.buildConfig(
                        ds.connectionConfig(), ds.secretConfig(), files, key, ds.configVersion())) {
            var properties = new LinkedHashMap<>(built.getProperties());
            shared.remapKeytab(attemptId, ds.clusterId(), ds.configVersion(), built, properties);
            properties.put("group.id", "bdp-job-" + jobId);
            return properties;
        } catch (RuntimeException ex) {
            throw error(
                    JobErrors.KAFKA_BOOTSTRAP_FAILED,
                    "Unable to prepare runtime Kafka configuration",
                    409);
        } finally {
            files.retireVersion(key, ds.configVersion());
        }
    }

    private SubmissionContext context(BdpComputeJobEntity job, BdpJobSubmissionAttemptEntity a) {
        return new SubmissionContext(
                job,
                a,
                clusters.resolveDecryptedCluster(a.getClusterId()),
                map(job.getJobConfigJson()),
                null);
    }

    private BdpComputeJobEntity scoped(Long id, Long env) {
        var j =
                jobs.findById(id)
                        .orElseThrow(() -> error(JobErrors.JOB_NOT_FOUND, "Job not found", 404));
        environments.requireSameEnvironment(env, j.getEnvironmentId(), "JOB", id);
        return j;
    }

    private BdpJobSubmissionAttemptEntity active(BdpComputeJobEntity j) {
        if (j.getActiveAttemptId() == null)
            throw error(JobErrors.ATTEMPT_NOT_FOUND, "No active attempt", 409);
        return attempts.findById(j.getActiveAttemptId()).orElseThrow();
    }

    private FlinkJobSubmitter requireSubmitter(String mode) {
        var s = submitters.get(mode);
        if (s == null)
            throw error(
                    JobErrors.FLINK_UNSUPPORTED_DEPLOYMENT_MODE,
                    "No submitter for selected deployment mode",
                    400);
        return s;
    }

    private String mode(ResolvedClusterConfig c) {
        String m = c.deploymentMode() == null ? "SESSION_REST" : c.deploymentMode();
        return "K8S_APPLICATION".equals(m) ? "KUBERNETES_APPLICATION" : m;
    }

    private ComputeJobResponse response(BdpComputeJobEntity j) {
        var r = new ComputeJobResponse();
        r.setId(j.getId());
        r.setJobCode(j.getJobCode());
        r.setJobName(j.getJobName());
        r.setEngineType(j.getEngineType());
        r.setEnvironmentId(j.getEnvironmentId());
        r.setEnvironmentCode(environments.resolveActiveById(j.getEnvironmentId()).envCode());
        r.setFlinkClusterId(j.getFlinkClusterId());
        if (j.getFlinkClusterId() != null) {
            var c = clusters.getCluster(j.getEnvironmentId(), j.getFlinkClusterId());
            r.setFlinkClusterCode(c.getClusterCode());
            r.setDeploymentMode(c.getDeploymentMode());
        }
        r.setActiveAttemptId(j.getActiveAttemptId());
        r.setStatus(j.getStatus());
        r.setFlinkJobId(j.getFlinkJobId());
        r.setFlinkRestUrl(j.getFlinkRestUrl());
        r.setDatasourceIds(ids(j.getDatasourceIdsJson()));
        r.setSinkIds(ids(j.getSinkIdsJson()));
        r.setParallelism(j.getParallelism());
        r.setJobConfig(publicConfig(map(j.getJobConfigJson())));
        r.setErrorMessage(j.getErrorMessage());
        r.setCreatedAt(j.getCreatedAt());
        r.setUpdatedAt(j.getUpdatedAt());
        if (j.getActiveAttemptId() != null)
            attempts.findById(j.getActiveAttemptId())
                    .ifPresent(
                            a -> {
                                r.setAttemptNo(a.getAttemptNo());
                                r.setSubmissionMode(a.getSubmissionMode());
                                r.setAttemptStatus(a.getStatus());
                                r.setCatchupCompleted(a.getCatchupCompleted());
                                r.setPostCatchupCheckpointId(a.getPostCatchupCheckpointId());
                                r.setExternalAppId(a.getExternalAppId());
                                r.setExperimental(!"SESSION_REST".equals(a.getSubmissionMode()));
                                if (a.getErrorMessage() != null && !a.getErrorMessage().isBlank()) {
                                    r.setErrorMessage(a.getErrorMessage());
                                    r.setErrorAttemptId(a.getId());
                                    r.setErrorSource("ATTEMPT");
                                }
                            });
        if (r.getErrorSource() == null && r.getErrorMessage() != null && !r.getErrorMessage().isBlank()) {
            r.setErrorSource("JOB_SUMMARY");
        }
        return r;
    }

    private static final Set<String> NUMERIC =
            Set.of(
                    "cutoverTs",
                    "maxOutOfOrdernessMs",
                    "maxWindowLookbackMs",
                    "maxMetadataStaleSeconds",
                    "pollIntervalMs",
                    "checkpointIntervalMs",
                    "checkpointTimeoutMs",
                    "stateTtlDays",
                    "checkpointMinPauseMs");

    private Map<String, Object> validatedConfig(Map<String, Object> input) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (input != null)
            input.forEach(
                    (k, v) -> {
                        if (NUMERIC.contains(k)) {
                            if ("stateTtlDays".equals(k) && v instanceof Number ttl && ttl.doubleValue() < 35)
                                throw error("STATE_TTL_TOO_SHORT", "stateTtlDays must be at least 35", 400);
                            if (!(v instanceof Number) || ((Number) v).longValue() < 0
                                    || ("stateTtlDays".equals(k) && !(v instanceof Integer || v instanceof Long)))
                                throw error(
                                        JobErrors.JOB_INVALID_CONFIG,
                                        "Nonnegative numeric job setting required",
                                        400);
                            safe.put(k, ((Number) v).longValue());
                        } else if ("platformCallbackUrl".equals(k) && v instanceof String) {
                            safe.put(k, v);
                        } else
                            throw error(
                                    JobErrors.JOB_INVALID_CONFIG,
                                    "Unsupported job setting; credentials and runtime overrides are"
                                            + " forbidden",
                                    400);
                    });
        return safe;
    }

    private Map<String, Object> publicConfig(Map<String, Object> cfg) {
        Map<String, Object> safe = new LinkedHashMap<>();
        cfg.forEach(
                (k, v) -> {
                    if (NUMERIC.contains(k) && v instanceof Number) safe.put(k, v);
                    if ("retentionInsufficient".equals(k) && v instanceof Boolean) safe.put(k, v);
                });
        return safe;
    }

    private long number(Map<String, Object> m, String k, long d) {
        Object v = m.get(k);
        return v instanceof Number n ? n.longValue() : d;
    }

    private String json(Object o) {
        try {
            return mapper.writeValueAsString(o);
        } catch (Exception ex) {
            throw error(JobErrors.JOB_INVALID_CONFIG, "Invalid job configuration", 400);
        }
    }

    private Map<String, Object> map(String s) {
        try {
            return s == null
                    ? new LinkedHashMap<>()
                    : mapper.readValue(s, new TypeReference<>() {});
        } catch (Exception ex) {
            throw error(JobErrors.JOB_INVALID_CONFIG, "Invalid persisted configuration", 409);
        }
    }

    private List<Long> ids(String s) {
        try {
            return s == null ? List.of() : mapper.readValue(s, new TypeReference<>() {});
        } catch (Exception ex) {
            throw error(JobErrors.JOB_INVALID_CONFIG, "Invalid datasource bindings", 409);
        }
    }

    private static BdpException error(String c, String m, int status) {
        return new BdpException(c, m, status);
    }
}
