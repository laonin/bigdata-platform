package com.bdp.jobops;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.ops.*;
import com.bdp.common.spi.JobCutoverProvider;
import com.bdp.common.spi.plugin.ComponentPluginDescriptor;
import com.bdp.common.spi.plugin.ComponentPluginRegistry;
import com.bdp.cluster.plugin.PluginCapabilities;
import com.bdp.datasource.dto.ResolvedDatasourceSpec;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.jobops.dto.*;
import com.bdp.jobops.entity.*;
import com.bdp.jobops.repository.*;
import com.bdp.jobops.service.*;
import com.bdp.jobops.submitter.*;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.SessionFactory;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

@SpringBootTest(
        classes = {JobOpsTestApplication.class, JobOpsIntegrationTest.Config.class},
        properties = {
            "spring.jpa.hibernate.ddl-auto=validate",
            "spring.jpa.properties.hibernate.generate_statistics=true",
            "logging.level.org.hibernate.engine.internal.StatisticalLoggingSessionEventListener=OFF",
            "spring.jpa.open-in-view=false",
            "bdp.platform.public-url=https://platform.example",
            "bdp.security.dev-mode=true",
            "bdp.upgrade.runner.enabled=false",
            "bdp.security.secrets-temp-dir=target/test-secrets-${random.uuid}"
        })
@AutoConfigureMockMvc
class JobOpsIntegrationTest {
    @TestConfiguration
    static class Config {
        @Bean
        ControlledSubmitter controlledSubmitter(JdbcTemplate jdbc) {
            return new ControlledSubmitter(jdbc);
        }

        @Bean
        @Primary
        ClusterPhysicalProber prober(ComponentOpsRegistry registry) {
            return (code, type, version, conn, sec) -> {
                var h =
                        registry.requireProvider(type)
                                .checkHealth(
                                        new ComponentInstanceSpec(
                                                code, type, code, null, version, conn, sec));
                return new ClusterPhysicalProber.ProbeOutcome(
                        true,
                        h.getStatus(),
                        h.getPhysicalClusterId(),
                        h.getVersion(),
                        h.getMessage(),
                        1,
                        h.getMetrics());
            };
        }
    }

    static class ControlledSubmitter implements FlinkJobSubmitter {
        final JdbcTemplate jdbc;
        boolean timeout, fail, cancel;
        String token;
        long attemptId;
        boolean committed;

        ControlledSubmitter(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public String supportedMode() {
            return "SESSION_REST";
        }

        public boolean isExperimental() {
            return false;
        }

        final AtomicInteger submissions = new AtomicInteger();

        public SubmissionResult submit(SubmissionContext c) throws Exception {
            submissions.incrementAndGet();
            token = c.attemptToken();
            attemptId = c.attempt().getId();
            // A separate thread/connection must observe both rows before the remote side effect.
            committed =
                    CompletableFuture.supplyAsync(
                                    () ->
                                            jdbc.queryForObject(
                                                            "select count(*) from"
                                                                + " bdp_job_submission_attempt a"
                                                                + " join bdp_service_identity s on"
                                                                + " s.attempt_id=a.id where a.id=?"
                                                                + " and a.status='SUBMITTING' and"
                                                                + " s.status='ACTIVE'",
                                                            Integer.class,
                                                            attemptId)
                                                    == 1)
                            .get(5, TimeUnit.SECONDS);
            if (timeout)
                throw new java.net.http.HttpTimeoutException("remote may have accepted SECRET");
            if (fail) throw new SubmissionFailure(false, "pre-start failure");
            return new SubmissionResult(
                    "0123456789abcdef0123456789abcdef", null, "https://flink.example", "RUNNING");
        }

        public String queryStatus(SubmissionContext c) {
            return "RUNNING";
        }

        public boolean cancel(SubmissionContext c) throws Exception {
            if (!cancel) throw new java.net.http.HttpTimeoutException("cancel timeout SECRET");
            return true;
        }
    }

    @Autowired com.bdp.common.security.KeytabMaterializer tokenFiles;
    @Autowired JdbcTemplate jdbc;
    @Autowired ComputeJobService service;
    @Autowired com.bdp.cluster.service.ClusterService clusterService;
    @Autowired AttemptPersistenceService persistence;
    @Autowired ServiceIdentityService identities;
    @Autowired BdpComputeJobRepository jobs;
    @Autowired BdpJobSubmissionAttemptRepository attempts;
    @Autowired ControlledSubmitter remote;
    @Autowired MockMvc mvc;
    @Autowired ComponentOpsRegistry registry;
    @Autowired ComponentPluginRegistry plugins;
    @Autowired EntityManagerFactory emf;
    @Autowired PlatformTransactionManager tx;
    @Autowired ObjectMapper mapper;
    @MockBean DatasourceService datasources;
    @MockBean KafkaLaunchSnapshotService snapshots;
    @MockBean JobCutoverProvider cutovers;
    long env, flink, kafka;
    final AtomicInteger probes = new AtomicInteger();

    @BeforeEach
    void setup() {
        for (String table :
                List.of(
                        "bdp_service_identity",
                        "bdp_job_submission_attempt",
                        "bdp_compute_job",
                        "bdp_storage_coordinate_lock",
                        "bdp_datasource",
                        "bdp_cluster",
                        "bdp_component_instance",
                        "bdp_system_state")) jdbc.update("delete from " + table);
        jdbc.update("insert into bdp_system_state(state_key,state_value) values('UPGRADE_MAINTENANCE_GATE','READY')");
        if (!plugins.isRegistered("STARROCKS")) {
            plugins.registerDescriptor(ComponentPluginDescriptor.builder()
                    .typeCode("STARROCKS").displayName("StarRocks").category("OLAP")
                    .capabilities(Set.of(PluginCapabilities.OPS_HEALTH))
                    .connectionSchema(Map.of("type", "object")).build());
        }
        env =
                jdbc.queryForObject(
                        "select id from bdp_environment where env_code='default'", Long.class);
        flink = cluster("flink", "FLINK", env);
        kafka = cluster("kafka", "KAFKA", env);
        remote.timeout = false;
        remote.fail = false;
        remote.cancel = false;
        remote.submissions.set(0);
        remote.token = null;
        remote.committed = false;
        when(datasources.resolveDatasourceFullSpec(env, 11L))
                .thenReturn(source(11, kafka, "events", true));
        when(snapshots.capture(anyList(), any()))
                .thenReturn(
                        new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), false));
        if (registry.getProvider("STARROCKS").isEmpty())
            registry.register(
                    new ComponentOpsProvider() {
                        public String supportedTypeCode() {
                            return "STARROCKS";
                        }

                        public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
                            probes.incrementAndGet();
                            var h = new ComponentHealthReport();
                            h.setComponentType("STARROCKS");
                            h.setPhysicalClusterId("star-physical");
                            h.setStatus("UP");
                            return h;
                        }
                    });
    }

    long cluster(String code, String type, long e) {
        jdbc.update(
                "insert into"
                    + " bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,deployment_mode,connection_config,secret_config,physical_cluster_id,status,health_status)"
                    + " values(?,?,?,?,?,?,null,?,'ACTIVE','UNKNOWN')",
                e,
                code,
                code,
                type,
                "SESSION_REST",
                switch (type) {
                    case "FLINK" -> "{\"deploymentMode\":\"SESSION_REST\",\"restUrl\":\"http://localhost:8081\"}";
                    case "KAFKA" -> "{\"bootstrapServers\":\"localhost:9092\"}";
                    case "HBASE" -> "{\"zkQuorum\":\"localhost\",\"zkPort\":2181}";
                    default -> "{}";
                },
                "physical-" + code);
        return jdbc.queryForObject(
                "select id from bdp_cluster where cluster_code=?", Long.class, code);
    }

    ResolvedDatasourceSpec source(long id, long cluster, String topic, boolean verified) {
        return new ResolvedDatasourceSpec(
                id,
                env,
                "default",
                cluster,
                "kafka",
                "KAFKA",
                "physical-kafka",
                1,
                "source" + id,
                "source",
                DatasourceType.KAFKA,
                "flat-json",
                "table_name",
                topic,
                verified,
                1,
                verified ? "ACTIVE" : "PENDING_VERIFICATION",
                Map.of("topic", topic, "bootstrapServers", "localhost:9092"),
                Map.of(),
                Map.of(),
                List.of(),
                Map.of());
    }

    ComputeJobLaunchRequest request(String code) {
        var r = new ComputeJobLaunchRequest();
        r.setJobCode(code);
        r.setJobName(code);
        r.setFlinkClusterId(flink);
        r.setDatasourceIds(List.of(11L));
        return r;
    }

    void assertError(String code, int status, Runnable action) {
        var e = assertThrows(BdpException.class, action::run);
        assertEquals(code, e.getErrorCode());
        assertEquals(status, e.getHttpStatus());
    }

    @Test
    void pluginProbeAndCachedGetHaveZeroWrites() throws Exception {
        jdbc.update("delete from bdp_cluster");
        cluster("star-a", "STARROCKS", env);
        cluster("star-b", "STARROCKS", env);
        mvc.perform(
                        post("/api/v1/ops/components/star-a/probe")
                                .header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.componentType").value("STARROCKS"));
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        int before = probes.get();
        var rows = jdbc.queryForList("select * from bdp_cluster order by id");
        mvc.perform(get("/api/v1/ops/components"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].componentType").value("STARROCKS"))
                .andExpect(jsonPath("$.data[1].instanceCode").value("star-b"));
        mvc.perform(get("/api/v1/ops/components/star-a/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UP"));
        assertEquals(before, probes.get());
        assertEquals(0, stats.getEntityInsertCount());
        assertEquals(0, stats.getEntityUpdateCount());
        assertEquals(0, stats.getEntityDeleteCount());
        assertEquals(rows, jdbc.queryForList("select * from bdp_cluster order by id"));
    }

    @Test
    void legacyFallbackDoesNotProbeOrWrite() throws Exception {
        jdbc.update("delete from bdp_cluster");
        jdbc.update(
                "insert into"
                    + " bdp_component_instance(instance_code,component_type,display_name,endpoint_config,status,last_health_json)"
                    + " values('legacy','STARROCKS','Legacy','{}','UP','{\"message\":\"cached\"}')");
        var before = jdbc.queryForList("select * from bdp_component_instance");
        mvc.perform(get("/api/v1/ops/components"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].message").value("cached"));
        assertEquals(before, jdbc.queryForList("select * from bdp_component_instance"));
    }

    @Test
    void activeProbeRejectsForeignEnvironmentAndMissingHeader() throws Exception {
        jdbc.update(
                "insert into bdp_environment(env_code,env_name,status,is_default)"
                        + " values('other','Other','ACTIVE',false)");
        long other =
                jdbc.queryForObject(
                        "select id from bdp_environment where env_code='other'", Long.class);
        cluster("foreign", "STARROCKS", other);
        mvc.perform(
                        post("/api/v1/ops/components/foreign/probe")
                                .header("X-BDP-Environment", "default"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));
        mvc.perform(post("/api/v1/ops/components/probe")).andExpect(status().isBadRequest());
    }

    @Test
    void timeoutCommitsAttemptThenBlocksDuplicateAndKeepsToken() {
        remote.timeout = true;
        var r = service.launchJob(request("timeout"), "default");
        assertTrue(remote.committed);
        assertEquals("UNKNOWN", r.getAttemptStatus());
        assertError(
                "JOB_ACTIVE_ATTEMPT_EXISTS",
                409,
                () -> service.launchJob(request("timeout"), "default"));
        assertEquals(
                r.getActiveAttemptId(),
                identities.authenticateAttemptToken(remote.token).attemptId());
        String stored =
                jdbc.queryForObject(
                        "select token_hash from bdp_service_identity where attempt_id=?",
                        String.class,
                        r.getActiveAttemptId());
        assertEquals(64, stored.length());
        assertFalse(stored.contains(remote.token));
        assertFalse(
                jobs.findById(r.getId()).orElseThrow().getJobConfigJson().contains(remote.token));
    }

    @Test
    void cancelTimeoutStaysRequestedAndConfirmedCancelRevokes() {
        var r = service.launchJob(request("cancel"), "default");
        String token = remote.token;
        assertEquals(
                "CANCEL_REQUESTED", service.cancelJob(r.getId(), "default").getAttemptStatus());
        identities.authenticateAttemptToken(token);
        assertError(
                "JOB_ACTIVE_ATTEMPT_EXISTS",
                409,
                () -> service.launchJob(request("cancel"), "default"));
        java.nio.file.Path path;
        try (var lease =
                tokenFiles.acquire(
                        "attempt-" + r.getActiveAttemptId(), 1, token.getBytes(), ".token")) {
            path = lease.getPath();
        }
        assertTrue(java.nio.file.Files.exists(path));
        remote.cancel = true;
        assertEquals("CANCELED", service.cancelJob(r.getId(), "default").getAttemptStatus());
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken(token));
        assertFalse(java.nio.file.Files.exists(path));
        assertNotNull(
                jdbc.queryForObject(
                        "select revoked_at from bdp_service_identity where attempt_id=?",
                        java.sql.Timestamp.class,
                        r.getActiveAttemptId()));
    }

    @Test
    void definitiveFailureRevokesAndAllowsNextAttempt() {
        remote.fail = true;
        var r = service.launchJob(request("failed"), "default");
        String token = remote.token;
        assertEquals("FAILED", r.getAttemptStatus());
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken(token));
        remote.fail = false;
        var next = service.launchJob(request("failed"), "default");
        assertEquals(r.getId(), next.getId());
        assertNotEquals(r.getActiveAttemptId(), next.getActiveAttemptId());
    }

    @Test
    void expiryFencingAndJobRevocationDenyAuthentication() {
        var r = service.launchJob(request("identities"), "default");
        String token = remote.token;
        jdbc.update(
                "update bdp_service_identity set expires_at=? where attempt_id=?",
                java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(1)),
                r.getActiveAttemptId());
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken(token));
        jdbc.update("update bdp_service_identity set expires_at=null");
        jdbc.update("update bdp_cluster set status='FENCED_COLLISION' where id=?", flink);
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken(token));
        jdbc.update("update bdp_cluster set status='ACTIVE' where id=?", flink);
        identities.revokeTokensForJob(r.getId());
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken(token));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {
                "SUBMITTING",
                "REPLAYING",
                "WARMING_UP",
                "RUNNING",
                "ONLINE",
                "UNKNOWN",
                "CANCEL_REQUESTED"
            })
    void everyUnresolvedStateBlocksRelaunch(String state) {
        var r = service.launchJob(request("guard"), "default");
        jdbc.update(
                "update bdp_job_submission_attempt set status=? where id=?",
                state,
                r.getActiveAttemptId());
        assertError(
                "JOB_ACTIVE_ATTEMPT_EXISTS",
                409,
                () -> service.launchJob(request("guard"), "default"));
    }

    @Test
    void malformedAndMissingTokensAreUnauthorized() {
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED", 401, () -> identities.authenticateAttemptToken(null));
        assertError(
                "ATTEMPT_TOKEN_UNAUTHORIZED",
                401,
                () -> identities.authenticateAttemptToken("Bearer invalid"));
    }

    @Test
    void healthOnlyPluginCannotMasqueradeAsBuiltinSink() {
        long star = cluster("star-sink", "STARROCKS", env);
        when(datasources.resolveDatasourceFullSpec(env, 13L))
                .thenReturn(
                        new ResolvedDatasourceSpec(
                                13L,
                                env,
                                "default",
                                star,
                                "star-sink",
                                "STARROCKS",
                                "physical",
                                1,
                                "sink",
                                "Sink",
                                DatasourceType.DORIS_SINK,
                                null,
                                null,
                                "target",
                                true,
                                1,
                                "ACTIVE",
                                Map.of(),
                                Map.of(),
                                Map.of(),
                                List.of(),
                                Map.of()));
        var req = request("invalid-sink");
        req.setSinkIds(List.of(13L));
        assertError("JOB_INVALID_SINK", 400, () -> service.launchJob(req, "default"));
        assertEquals(0, attempts.count());
    }

    @Test
    void maintenanceStopsActiveProbesButAllowsCachedReads() throws Exception {
        jdbc.update(
                "update bdp_system_state set state_value='LOCKED' where state_key='UPGRADE_MAINTENANCE_GATE'");
        mvc.perform(get("/api/v1/ops/components")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/ops/components/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isServiceUnavailable());
        assertError(
                "UPGRADE_MAINTENANCE_LOCKED",
                503,
                () -> service.launchJob(request("locked"), "default"));
    }

    @Test
    void callbackCredentialsNeverReachDatabase() {
        var req = request("callback-secret");
        req.setJobConfig(Map.of("platformCallbackUrl", "https://user:secret@platform.example"));
        assertError("INSECURE_CALLBACK_URL", 400, () -> service.launchJob(req, "default"));
        assertEquals(0, jobs.count());
    }

    @Test
    void multiClusterDuplicateTopicAndUnverifiedAreRejected() {
        long second = cluster("kafka-other", "KAFKA", env);
        when(datasources.resolveDatasourceFullSpec(env, 12L))
                .thenReturn(source(12, second, "elsewhere", true));
        var r = request("validation");
        r.setDatasourceIds(List.of(11L, 12L));
        assertError(
                "JOB_MULTI_KAFKA_CLUSTER_UNSUPPORTED", 400, () -> service.launchJob(r, "default"));
        when(datasources.resolveDatasourceFullSpec(env, 12L))
                .thenReturn(source(12, kafka, "events", true));
        assertError("JOB_DUPLICATE_KAFKA_TOPIC", 400, () -> service.launchJob(r, "default"));
        when(datasources.resolveDatasourceFullSpec(env, 12L))
                .thenReturn(source(12, kafka, "different", false));
        assertError("DATASOURCE_VERIFICATION_REQUIRED", 409, () -> service.launchJob(r, "default"));
        assertEquals(0, attempts.count());
    }

    private Long existingJob(String code) {
        var job = new BdpComputeJobEntity();
        job.setEnvironmentId(env);
        job.setFlinkClusterId(flink);
        job.setJobCode(code);
        job.setJobName(code);
        job.setDatasourceIdsJson("[11]");
        job.setSinkIdsJson("[]");
        return jobs.saveAndFlush(job).getId();
    }

    @Test
    void legacyAttemptIdentifiersFitBothMappings() throws Exception {
        for (String field : List.of("idempotencyKey", "correlationId")) {
            var column = BdpJobSubmissionAttemptEntity.class.getDeclaredField(field)
                    .getAnnotation(jakarta.persistence.Column.class);
            assertEquals(144, column.length());
            assertEquals(column.length(), jdbc.queryForObject(
                    "select character_maximum_length from information_schema.columns "
                            + "where lower(table_name)='bdp_job_submission_attempt' and lower(column_name)=?",
                    Integer.class, column.name()));
        }
    }

    @Test
    void cutoverNeedsExistingJobProofSufficientWindowPositiveStartAndCompleteOffsets() {
        var req = request("unsafe");
        req.setJobConfig(Map.of("cutoverTs", 2000000L, "maxWindowLookbackMs", 60000L));
        assertError("CUTOVER_EVIDENCE_REQUIRED", 409, () -> service.launchJob(req, "default"));
        var id = existingJob("unsafe");
        var job = jobs.findById(id).orElseThrow();
        assertError("CUTOVER_EVIDENCE_REQUIRED", 409,
                () -> persistence.createSubmittingAttemptInNewTx(job, "SESSION_REST", 2000000L, 900000L, "{}"));
        when(cutovers.verify(env, id, 2000000L)).thenReturn(null,
                new JobCutoverProvider.Evidence(2000000, 60001),
                new JobCutoverProvider.Evidence(960000, 60000),
                new JobCutoverProvider.Evidence(2000000, 60000));
        for (int i = 0; i < 3; i++)
            assertError("CUTOVER_EVIDENCE_REQUIRED", 409, () -> service.launchJob(req, "default"));
        verifyNoInteractions(snapshots);
        when(snapshots.capture(anyList(), any())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:1", 12L), false));
        assertError("CUTOVER_EVIDENCE_REQUIRED", 409, () -> service.launchJob(req, "default"));
        assertEquals(0, attempts.count());
        assertFalse(remote.committed);
    }

    @Test
    void retentionGapRejectsNewJobBeforeAttemptOrSubmission() throws Exception {
        when(snapshots.capture(anyList(), any())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), true));
        var req = request("newjob");
        req.setCreateOnly(true);
        req.setExpectedSourceVersions(mapper.valueToTree(Map.of("11", 1)));
        req.setExpectedSinkVersions(mapper.createObjectNode());
        mvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType("application/json").content(mapper.writeValueAsBytes(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("KAFKA_RETENTION_INSUFFICIENT"));
        assertEquals(0, jobs.count());
        assertNoLaunch();
    }

    @Test
    void retentionGapRequiresExplicitAgreementBeforeWindowRelaunch() {
        var id = existingJob("windowgap");
        when(cutovers.automaticReplay(eq(env), eq(id), anyLong())).thenAnswer(call ->
                Optional.of(new JobCutoverProvider.Evidence(call.getArgument(2), 60_000L, true)));
        when(snapshots.capture(anyList(), anyLong())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), true));
        var req = request("windowgap");
        req.setJobName("do not persist");
        assertError("KAFKA_WARMUP_CONFIRMATION_REQUIRED", 409, () -> service.launchJob(req, "default"));
        assertEquals("windowgap", jobs.findById(id).orElseThrow().getJobName());
        assertNoLaunch();
    }

    @Test
    void changedTopicDuringOffsetSnapshotNeverReachesSubmitter() {
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            when(datasources.resolveDatasourceFullSpec(env, 11L))
                    .thenReturn(source(11, kafka, "changed79", true));
            return new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), false);
        });
        assertError("ATTEMPT_SOURCE_MISMATCH", 409, () -> service.launchJob(request("drift"), "default"));
        assertEquals(0, jobs.count());
        assertNoLaunch();
    }

    @Test
    void warmupOptInCannotBeInheritedFromConfigOrApplyToOtherJobsOrLifetime() throws Exception {
        var id = existingJob("explicit");
        when(cutovers.automaticReplay(eq(env), eq(id), anyLong())).thenAnswer(call ->
                Optional.of(new JobCutoverProvider.Evidence(call.getArgument(2), 60_000L, true)));
        when(snapshots.capture(anyList(), anyLong())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), true));
        var req = request("explicit");
        req.setJobConfig(Map.of("confirmWindowWarmupForJobId", id));
        assertError("JOB_INVALID_CONFIG", 400, () -> service.launchJob(req, "default"));
        req.setJobConfig(Map.of());
        for (var wrong : List.of(id + 1, id.toString(), id + 0.2, true)) {
            req.setConfirmWindowWarmupForJobId(mapper.valueToTree(wrong));
            assertError("KAFKA_WARMUP_CONFIRMATION_REQUIRED", 409, () -> service.launchJob(req, "default"));
        }
        req.setConfirmWindowWarmupForJobId(mapper.valueToTree(id));
        when(cutovers.automaticReplay(eq(env), eq(id), anyLong())).thenReturn(
                Optional.of(new JobCutoverProvider.Evidence(2000000L, 60000L)));
        assertError("KAFKA_RETENTION_INSUFFICIENT", 409, () -> service.launchJob(req, "default"));
        req.setJobConfig(Map.of("cutoverTs", 2000000L));
        when(cutovers.verify(env, id, 2000000L)).thenReturn(new JobCutoverProvider.Evidence(2000000L, 0L));
        assertError("KAFKA_RETENTION_INSUFFICIENT", 409, () -> service.launchJob(req, "default"));
        assertNoLaunch();
    }

    @Test
    void snapshotBindsEverySourceAndVersionEvenIfTopicIsUnchanged() {
        var req = request("version");
        req.setDatasourceIds(List.of(11L, 12L));
        var second = source(12, kafka, "events2", true);
        var revised = new ResolvedDatasourceSpec(second.id(), env, "default", kafka, "kafka", "KAFKA",
                "physical-kafka", 1, "source12", "source", DatasourceType.KAFKA, "flat-json", "table_name",
                "events2", true, 2, "ACTIVE", second.connectionConfig(), Map.of(), Map.of(), List.of(), Map.of());
        when(datasources.resolveDatasourceFullSpec(env, 12L)).thenReturn(second, revised);
        when(snapshots.capture(anyList(), any())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L, "events2:0", 13L), false));
        assertError("ATTEMPT_SOURCE_MISMATCH", 409, () -> service.launchJob(req, "default"));
        assertNoLaunch();
        assertEquals(0, jobs.count());
        assertEquals("RUNNING", service.launchJob(req, "default").getAttemptStatus());
        assertTrue(remote.committed);
    }

    @Test
    void sourceChangingDuringAttemptCommitRevokesIdentityBeforeSubmit() {
        var original = source(11, kafka, "events", true);
        when(datasources.resolveDatasourceFullSpec(env, 11L))
                .thenReturn(original, original, source(11, kafka, "other", true));
        assertError("ATTEMPT_SOURCE_MISMATCH", 409, () -> service.launchJob(request("late"), "default"));
        assertNull(remote.token);
        assertEquals(1, attempts.count());
        assertEquals("FAILED", attempts.findAll().get(0).getStatus());
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_service_identity where status='ACTIVE'", Integer.class));
    }

    private ResolvedDatasourceSpec output(long id, long environment, long clusterId, int version,
                                          int configVersion, String state) {
        return new ResolvedDatasourceSpec(id, environment, "default", clusterId, "out", "HBASE",
                "physical-out", configVersion, "results" + id, "results", DatasourceType.HBASE_SINK,
                null, null, "test_results", true, version, state, Map.of(), Map.of(), Map.of(), List.of(), Map.of());
    }

    private ComputeJobLaunchRequest reviewed(String code, String versions) throws Exception {
        var req = mapper.readValue("{\"createOnly\":true," + versions + "}", ComputeJobLaunchRequest.class);
        req.setJobCode(code);
        req.setJobName(code);
        req.setFlinkClusterId(flink);
        req.setDatasourceIds(List.of(11L));
        req.setSinkIds(List.of(72L));
        return req;
    }

    @Test
    void httpRequiresNewReviewOnRefreshAndPreservesCreateOnly() throws Exception {
        var req = request("review-http");
        req.setCreateOnly(true);
        mvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType("application/json").content(mapper.writeValueAsBytes(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("JOB_BINDING_REQUIRED"));
        req.setExpectedSourceVersions(mapper.valueToTree(Map.of("11", 3)));
        req.setExpectedSinkVersions(mapper.createObjectNode());
        mvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType("application/json").content(mapper.writeValueAsBytes(req)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("JOB_BINDING_CHANGED"));
        verifyNoInteractions(snapshots);
        assertNoLaunch();
        req.setExpectedSourceVersions(mapper.valueToTree(Map.of("11", 1)));
        mvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType("application/json").content(mapper.writeValueAsBytes(req)))
                .andExpect(status().isOk());
        assertEquals(1, remote.submissions.get());
        assertEquals(1, attempts.count());
    }

    @Test
    void incompleteOrMalformedReviewCannotStartOrDowngrade() throws Exception {
        var out = cluster("out", "HBASE", env);
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(output(72, env, out, 1, 1, "ACTIVE"));
        var req = reviewed("incomplete", "\"expectedSinkVersions\":{\"72\":1}");
        for (String value : List.of("null", "{}", "[]", "{\"11\":true}", "{\"11\":\"1\"}", "{\"11\":1.5}",
                "{\"11\":0}", "{\"11\":-1}", "{\"11\":2147483648}", "{\"11\":1,\"12\":2}", "{\"72\":1}")) {
            req.setExpectedSourceVersions(mapper.readTree(value));
            assertError("JOB_BINDING_REQUIRED", 400, () -> service.launchJob(req, "default"));
        }
        req.setExpectedSourceVersions(null);
        req.setCreateOnly(false);
        assertError("JOB_BINDING_REQUIRED", 400, () -> service.launchJob(req, "default"));
        req.setCreateOnly(true);
        req.setExpectedSinkVersions(null);
        assertError("JOB_BINDING_REQUIRED", 400, () -> service.launchJob(req, "default"));
        req.setExpectedSourceVersions(mapper.valueToTree(Map.of("11", 1)));
        assertError("JOB_BINDING_REQUIRED", 400, () -> service.launchJob(req, "default"));
        assertEquals(0, jobs.count());
        verifyNoInteractions(snapshots);
        assertNoLaunch();
    }

    @Test
    void reviewedAssetsAreKeyedByIdAndRemainGuardedDuringSnapshot() throws Exception {
        var out = cluster("out", "HBASE", env);
        when(datasources.resolveDatasourceFullSpec(env, 12L)).thenReturn(source(12, kafka, "additional", true));
        when(datasources.resolveDatasourceFullSpec(env, 71L)).thenReturn(output(71, env, out, 4, 1, "ACTIVE"));
        var current = new AtomicReference<>(output(72, env, out, 3, 1, "ACTIVE"));
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenAnswer(call -> current.get());
        var req = reviewed("multiple", """
                "expectedSourceVersions":{"11":1,"12":1},"expectedSinkVersions":{"71":3,"72":4}
                """);
        req.setDatasourceIds(List.of(12L,11L));
        req.setSinkIds(List.of(72L,71L));
        assertError("JOB_BINDING_CHANGED", 409, () -> service.launchJob(req, "default"));
        req.setSinkIds(List.of(72L,72L));
        req.setExpectedSinkVersions(mapper.valueToTree(Map.of("71",4,"72",3)));
        assertError("JOB_BINDING_REQUIRED", 400, () -> service.launchJob(req, "default"));
        verifyNoInteractions(snapshots);
        req.setSinkIds(List.of(72L,71L));
        var offsets = new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L, "additional:0", 13L), false);
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            current.set(output(72, env, out, 5, 1, "ACTIVE"));
            return offsets;
        });
        assertError("ATTEMPT_SINK_MISMATCH",409,()->service.launchJob(req,"default"));
        assertError("JOB_BINDING_CHANGED",409,()->service.launchJob(req,"default"));
        verify(snapshots,times(1)).capture(anyList(),any());
        assertNoLaunch();
        req.setExpectedSinkVersions(mapper.valueToTree(Map.of("71",4,"72",5)));
        assertEquals("RUNNING", service.launchJob(req, "default").getAttemptStatus());
        assertEquals(1, remote.submissions.get());
    }

    @Test
    void reviewedSourcesAndOutputsMustMatchTheFirstRead() throws Exception {
        var out = cluster("out", "HBASE", env);
        var first = source(11, kafka, "events", true);
        var upgraded = new ResolvedDatasourceSpec(11L, env, "default", kafka, "kafka", "KAFKA",
                "physical-kafka", 1, "source11", "source", DatasourceType.KAFKA, "flat-json", "table_name",
                "events", true, 2, "ACTIVE", first.connectionConfig(), Map.of(),
                Map.of("region", "LONG"), List.of(), Map.of());
        when(datasources.resolveDatasourceFullSpec(env, 11L)).thenReturn(upgraded);
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(output(72, env, out, 1, 1, "ACTIVE"));
        var old = reviewed("last-review", """
                "expectedSourceVersions":{"11":1},"expectedSinkVersions":{"72":1}
                """);
        assertError("JOB_BINDING_CHANGED", 409, () -> service.launchJob(old, "default"));
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(output(72, env, out, 2, 1, "ACTIVE"));
        var staleOutput = reviewed("last-review", """
                "expectedSourceVersions":{"11":2},"expectedSinkVersions":{"72":1}
                """);
        assertError("JOB_BINDING_CHANGED", 409, () -> service.launchJob(staleOutput, "default"));
        staleOutput.setCreateOnly(false);
        assertError("JOB_BINDING_CHANGED", 409, () -> service.launchJob(staleOutput, "default"));
        assertEquals(0, jobs.count());
        verifyNoInteractions(snapshots);
        assertNoLaunch();
        var current = reviewed("last-review", """
                "expectedSourceVersions":{"11":2},"expectedSinkVersions":{"72":2}
                """);
        assertEquals("RUNNING", service.launchJob(current, "default").getAttemptStatus());
        assertError("JOB_CODE_ALREADY_EXISTS", 409, () -> service.launchJob(current, "default"));
        assertEquals(1, remote.submissions.get());
        assertEquals(1, attempts.count());
    }

    @Test
    void outputDisabledBeforeSnapshotIsNotCaptured() {
        var req = request("disabled-before");
        req.setSinkIds(List.of(72L));
        var out = cluster("out", "HBASE", env);
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(output(72, env, out, 1, 1, "DISABLED"));
        assertError("DATASOURCE_VERIFICATION_REQUIRED", 409, () -> service.launchJob(req, "default"));
        verifyNoInteractions(snapshots);
        assertNoLaunch();
    }

    @Test
    void outputDisabledInsideCaptureCannotReachFlink() {
        var req = request("disabled-during");
        req.setSinkIds(List.of(71L, 72L));
        var out = cluster("out", "HBASE", env);
        var current = new AtomicReference<>(output(72, env, out, 1, 1, "ACTIVE"));
        when(datasources.resolveDatasourceFullSpec(env, 71L)).thenReturn(output(71, env, out, 1, 1, "ACTIVE"));
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenAnswer(call -> current.get());
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            current.set(output(72, env, out, 2, 1, "DISABLED"));
            return new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), false);
        });
        assertError("DATASOURCE_VERIFICATION_REQUIRED", 409, () -> service.launchJob(req, "default"));
        verify(snapshots).capture(anyList(), any());
        assertNoLaunch();
    }

    @Test
    void outputDriftDoesNotSubmitEvenIfStillActive() {
        var req = request("changed-output");
        req.setSinkIds(List.of(72L));
        var out = cluster("out", "HBASE", env);
        var original = output(72, env, out, 1, 1, "ACTIVE");
        for (var changed : List.of(output(72, env, out, 2, 1, "ACTIVE"),
                output(72, env, out, 1, 2, "ACTIVE"), output(73, env, out, 1, 1, "ACTIVE"),
                output(72, env, cluster("other", "HBASE", env), 1, 1, "ACTIVE"))) {
            when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(original, changed);
            assertError("ATTEMPT_SINK_MISMATCH", 409, () -> service.launchJob(req, "default"));
            assertNoLaunch();
        }
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(original, output(72, env+1, out, 1, 1, "ACTIVE"));
        assertError("CROSS_ENV_REFERENCE_DENIED", 400, () -> service.launchJob(req, "default"));
        assertNoLaunch();
    }

    @Test
    void outputChangedDuringCommitRetiresAttemptAndIdentityThenExplicitLaunchWorks() {
        var req = request("changed-late");
        req.setSinkIds(List.of(72L));
        var out = cluster("out", "HBASE", env);
        var original = output(72, env, out, 1, 1, "ACTIVE");
        var changed = output(72, env, out, 2, 1, "ACTIVE");
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(original, original, changed);
        assertError("ATTEMPT_SINK_MISMATCH", 409, () -> service.launchJob(req, "default"));
        assertNull(remote.token);
        assertFalse(remote.committed);
        assertEquals(1, attempts.count());
        assertEquals("FAILED", attempts.findAll().get(0).getStatus());
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_service_identity where status='ACTIVE'", Integer.class));
        assertEquals(0, remote.submissions.get());
        var latest = service.launchJob(req, "default");
        assertEquals(1, remote.submissions.get());
        assertEquals("RUNNING", latest.getAttemptStatus());
        assertTrue(remote.committed);
        assertEquals(2, attempts.count());
        when(datasources.resolveDatasourceFullSpec(env, 72L)).thenReturn(output(72, env, out, 3, 1, "DISABLED"));
        assertError("DATASOURCE_VERIFICATION_REQUIRED",409,()->service.buildBootstrapSpec(latest.getActiveAttemptId()));
    }

    @Test
    void sourceSchemaChangedWithoutRevisionDoesNotSubmit() {
        var first = source(11, kafka, "events", true);
        var changed = new ResolvedDatasourceSpec(11L, env, "default", kafka, "kafka", "KAFKA",
                "physical-kafka", 1, "source11", "source", DatasourceType.KAFKA, "flat-json", "table_name",
                "events", true, 1, "ACTIVE", first.connectionConfig(), Map.of(),
                Map.of("region", "LONG"), List.of(), Map.of());
        when(datasources.resolveDatasourceFullSpec(env, 11L)).thenReturn(first, changed);
        assertError("ATTEMPT_SOURCE_MISMATCH",409,()->service.launchJob(request("schema"), "default"));
        assertNoLaunch();
    }

    @Test
    void flinkConfigurationChangedDuringCaptureRequiresReview() {
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            jdbc.update("update bdp_cluster set config_version=config_version+1 where id=?", flink);
            return new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), false);
        });
        assertError("JOB_CLUSTER_MISMATCH",409,()->service.launchJob(request("cluster"), "default"));
        assertNoLaunch();
    }

    @Test
    void disabledEnvironmentDuringCaptureIsRejected() {
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            jdbc.update("update bdp_environment set status='DISABLED' where id=?", env);
            return new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 12L), false);
        });
        try {
            assertError("ENVIRONMENT_DISABLED",400,()->service.launchJob(request("environment"), "default"));
            assertNoLaunch();
        } finally {
            jdbc.update("update bdp_environment set status='ACTIVE' where id=?", env);
        }
    }

    private void assertNoLaunch() {
        assertEquals(0, remote.submissions.get());
        assertEquals(0, attempts.count());
        assertEquals(0, jdbc.queryForObject("select count(*) from bdp_service_identity", Integer.class));
        assertNull(remote.token);
        assertFalse(remote.committed);
    }

    @Test
    void windowOnlyRelaunchChecksRetentionAgainstLaunchTime() throws Exception {
        var id = existingJob("windowonly");
        var req = request("windowonly");
        req.setJobConfig(Map.of("pollIntervalMs",5000));
        when(cutovers.automaticReplay(eq(env),eq(id),anyLong())).thenAnswer(call ->
                Optional.of(new JobCutoverProvider.Evidence(call.getArgument(2),60_000L,true)));
        when(snapshots.capture(anyList(),anyLong())).thenReturn(
                new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0",12L),true));
        // The production API requires a fresh per-request acknowledgement for this specific job.
        var body = mapper.valueToTree(req);
        ((com.fasterxml.jackson.databind.node.ObjectNode) body).put("confirmWindowWarmupForJobId", id.longValue());
        long earliest = System.currentTimeMillis();
        mvc.perform(post("/api/v1/jobs").header("X-BDP-Environment", "default")
                        .contentType("application/json").content(mapper.writeValueAsBytes(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(id))
                .andExpect(jsonPath("$.data.jobConfig.retentionInsufficient").value(true))
                .andExpect(jsonPath("$.data.jobConfig.confirmWindowWarmupForJobId").doesNotExist());
        assertTrue(remote.committed);
        assertEquals(1, attempts.count());
        var boot = service.buildBootstrapSpec(remote.attemptId);
        assertTrue(boot.getCutoverTs() >= earliest && boot.getCutoverTs() <= System.currentTimeMillis());
        assertEquals(boot.getCutoverTs() - 960_000L,boot.getReplayStartTimestampMs());
        verify(snapshots).capture(anyList(),eq(boot.getReplayStartTimestampMs()));
        assertTrue(boot.isRetentionInsufficient());
    }

    @Test
    void minimalRelaunchUsesVerifiedMixedReplayAndRejectsInvalidBaseline() {
        var id = existingJob("mixed");
        var req = request("mixed");
        req.setJobConfig(Map.of("pollIntervalMs", 5000));
        when(cutovers.automaticReplay(eq(env),eq(id),anyLong()))
                .thenThrow(new BdpException("OFFLINE_CUTOVER_MISMATCH","Rebackfill required",409))
                .thenReturn(Optional.of(new JobCutoverProvider.Evidence(2000000L,60000L)));
        assertError("OFFLINE_CUTOVER_MISMATCH",409,() -> service.launchJob(req,"default"));
        verifyNoInteractions(snapshots);
        assertEquals(0,attempts.count());
        var bootstrap = service.buildBootstrapSpec(service.launchJob(req,"default").getActiveAttemptId());
        assertEquals(2000000L,bootstrap.getCutoverTs());
        assertEquals(2000000L,bootstrap.getOfflineWatermarkMs());
        assertEquals(60000L,bootstrap.getMaxWindowLookbackMs());
        assertEquals(1040000L,bootstrap.getReplayStartTimestampMs());
        assertEquals(Map.of("events:0",12L),bootstrap.getEndOffsetsAtLaunch());
        assertFalse(bootstrap.isRetentionInsufficient());
        verify(snapshots).capture(anyList(),eq(1040000L));
    }

    @Test
    void bootstrapBuildsTopicBindingsAndCutoverSnapshot() {
        var id = existingJob("bootstrap");
        when(cutovers.verify(env, id, 2100000L))
                .thenReturn(new JobCutoverProvider.Evidence(2000000L, 60000L));
        var req = request("bootstrap");
        req.setJobConfig(
                Map.of(
                        "cutoverTs",
                        2100000L,
                        "maxOutOfOrdernessMs",
                        900000));
        var r = service.launchJob(req, "default");
        // Editing the job later cannot move an already captured replay boundary.
        jdbc.update("UPDATE bdp_compute_job SET job_config_json=? WHERE id=?",
                "{\"cutoverTs\":42,\"maxWindowLookbackMs\":1,\"maxOutOfOrdernessMs\":1}", id);
        var b = service.buildBootstrapSpec(r.getActiveAttemptId());
        verify(snapshots).capture(anyList(), eq(1040000L));
        assertEquals(2000000L, b.getCutoverTs());
        assertEquals(2000000L, b.getOfflineWatermarkMs());
        assertEquals(60000L, b.getMaxWindowLookbackMs());
        assertEquals(1040000L, b.getReplayStartTimestampMs());
        assertEquals(12L, b.getEndOffsetsAtLaunch().get("events:0"));
        assertEquals(11, b.getTopicBindings().get(0).getDatasourceId());
        assertEquals("localhost:9092", b.getKafkaClientProperties().get("bootstrap.servers"));
    }

    @Test
    void secretsAndArbitraryProgramArgsNeverPersist() {
        var req = request("secret");
        req.setJobConfig(Map.of("programArgsList", List.of("--mysql-password", "secret")));
        assertError("JOB_INVALID_CONFIG", 400, () -> service.launchJob(req, "default"));
        assertEquals(0, jobs.count());
    }

    @Test
    void requiresNewSurvivesOuterRollback() {
        var j = new BdpComputeJobEntity();
        j.setEnvironmentId(env);
        j.setFlinkClusterId(flink);
        j.setJobCode("newtx");
        j.setJobName("newtx");
        j.setDatasourceIdsJson("[11]");
        j.setSinkIdsJson("[]");
        j = jobs.saveAndFlush(j);
        var job = j;
        var template = new TransactionTemplate(tx);
        AtomicLong id = new AtomicLong();
        template.executeWithoutResult(
                s -> {
                    var p =
                            persistence.createSubmittingAttemptInNewTx(
                                    job, "SESSION_REST", null, 900000L, "{}");
                    id.set(p.attempt().getId());
                    s.setRollbackOnly();
                });
        assertTrue(attempts.findById(id.get()).isPresent());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "select count(*) from bdp_service_identity where attempt_id=?",
                        Integer.class,
                        id.get()));
    }

    @Test
    void concurrentAttemptCreationHasOneWinner() throws Exception {
        var j = new BdpComputeJobEntity();
        j.setEnvironmentId(env);
        j.setFlinkClusterId(flink);
        j.setJobCode("concurrent");
        j.setJobName("concurrent");
        j.setDatasourceIdsJson("[11]");
        j.setSinkIdsJson("[]");
        var job = jobs.saveAndFlush(j);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<String> work =
                    () -> {
                        start.await();
                        try {
                            persistence.createSubmittingAttemptInNewTx(
                                    job, "SESSION_REST", null, 900000L, "{}");
                            return "OK";
                        } catch (BdpException ex) {
                            return ex.getErrorCode();
                        }
                    };
            var a = pool.submit(work);
            var b = pool.submit(work);
            start.countDown();
            assertEquals(
                    Set.of("OK", "JOB_ACTIVE_ATTEMPT_EXISTS"),
                    Set.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)));
            assertEquals(1, attempts.countByJobId(job.getId()));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void uiLaunchContractAndLegacyOptions() {
        var req = request("from-ui");
        req.setJobConfig(Map.of("pollIntervalMs", 5000));
        assertEquals(
                5000L,
                service.launchJob(req, "default").getJobConfig().get("pollIntervalMs")
                                instanceof Number n
                        ? n.longValue()
                        : 0L);
        for (String key : List.of("autoUploadJar", "defaultStorageType")) {
            var invalid = request(key);
            invalid.setJobConfig(Map.of(key, true));
            assertError("JOB_INVALID_CONFIG", 400, () -> service.launchJob(invalid, "default"));
        }
    }

    @Test
    void manualReconciliationRejectsStaleAttemptsAndUnrelatedApplications() {
        var job = service.launchJob(request("reconcile"), "default");
        assertError(
                "ATTEMPT_IDENTITY_CONFLICT",
                409,
                () ->
                        service.reconcileApplication(
                                job.getId(), "default", job.getActiveAttemptId() + 1, "app"));
        assertError(
                "ATTEMPT_IDENTITY_CONFLICT",
                409,
                () ->
                        service.reconcileApplication(
                                job.getId(), "default", job.getActiveAttemptId(), "app"));
        assertError(
                "JOB_INVALID_REQUEST",
                400,
                () ->
                        service.reconcileApplication(
                                job.getId(),
                                "default",
                                job.getActiveAttemptId(),
                                "https://untrusted"));
    }

    @Test
    void bootstrapGssapiRemapsKeytabAndReleasesControlLease() throws Exception {
        var launch = service.launchJob(request("gssapi"), "default");
        var id = launch.getActiveAttemptId();
        var share =
                java.nio.file.Files.createTempDirectory(java.nio.file.Path.of("target"), "mount-")
                        .toAbsolutePath();
        java.nio.file.Files.createFile(share.resolve(".bdp-flink-share"));
        var volume = new AttemptFiles(share.toString(), "/mnt/flink");
        service.setAttemptFiles(volume);
        when(datasources.resolveDatasourceFullSpec(env, 11L))
                .thenReturn(
                        new ResolvedDatasourceSpec(
                                11L,
                                env,
                                "default",
                                kafka,
                                "kafka",
                                "KAFKA",
                                "physical-kafka",
                                1,
                                "source",
                                "source",
                                DatasourceType.KAFKA,
                                "flat-json",
                                "table_name",
                                "events",
                                true,
                                1,
                                "ACTIVE",
                                Map.of(
                                        "topic",
                                        "events",
                                        "bootstrapServers",
                                        "localhost:9092",
                                        "securityProtocol",
                                        "SASL_PLAINTEXT",
                                        "saslMechanism",
                                        "GSSAPI",
                                        "kerberosPrincipal",
                                        "flink@EXAMPLE.ORG"),
                                Map.of("keytabBase64", "AQID"),
                                Map.of(),
                                List.of(),
                                Map.of()));
        try {
            String name = "attempt-" + id + "." + kafka + "-1.keytab";
            String jaas =
                    service.buildBootstrapSpec(id)
                            .getKafkaClientProperties()
                            .get("sasl.jaas.config");
            assertTrue(jaas.contains("keyTab=\"/mnt/flink/" + name + "\""));
            assertFalse(jaas.contains(tokenFiles.getBaseDirectory().toString()));
            assertArrayEquals(
                    new byte[] {1, 2, 3}, java.nio.file.Files.readAllBytes(share.resolve(name)));
            assertEquals(0, tokenFiles.activeRefCount("bootstrap-" + id + "-" + kafka, 1));
            assertFalse(tokenFiles.isVersionTracked("bootstrap-" + id + "-" + kafka, 1));
            service.setAttemptFiles(new AttemptFiles("", ""));
            assertError("KAFKA_BOOTSTRAP_FAILED", 409, () -> service.buildBootstrapSpec(id));
            assertFalse(tokenFiles.isVersionTracked("bootstrap-" + id + "-" + kafka, 1));
            assertError(
                    "KAFKA_KEYTAB_DELIVERY_REQUIRED",
                    409,
                    () -> service.launchJob(request("no-volume"), "default"));
            volume.sweep(attempt -> attempt == id);
            assertFalse(java.nio.file.Files.exists(share.resolve(name)));
        } finally {
            service.setAttemptFiles(new AttemptFiles("", ""));
        }
    }

    @Test
    void revokedKubernetesSecretsAreRetriedWithOriginalNamespace() throws Exception {
        var launch = service.launchJob(request("k8scleanup"), "default");
        var id = launch.getActiveAttemptId();
        String key = attempts.findById(id).orElseThrow().getCorrelationId();
        jdbc.update(
                "update bdp_job_submission_attempt set submission_mode='KUBERNETES_APPLICATION'"
                        + " where id=?",
                id);
        var runner = mock(CliProcessRunner.class);
        var gate = mock(com.bdp.cluster.service.MaintenanceGateService.class);
        var cleanup = new AttemptCleanup(jdbc, new AttemptFiles("", ""), runner, gate, clusterService);
        jdbc.update("UPDATE bdp_cluster SET deployment_mode='KUBERNETES_APPLICATION',"
                        + "physical_cluster_id='k8s-namespace-uid',connection_config=? WHERE id=?", """
                {"deploymentMode":"KUBERNETES_APPLICATION","k8sApiUrl":"https://kube.example:6443",
                 "flinkHome":"/opt/flink","jarUri":"local:///app.jar","providedConnectorsVerified":true,
                 "k8sNamespace":"analytics","k8sClusterId":"test","k8sServiceAccount":"flink","k8sContainerImage":"test:1"}
                """,flink);
        cleanup.register(key, "analytics", "k8s-namespace-uid");
        cleanup.sweep();
        verifyNoInteractions(runner);
        jdbc.update("update bdp_service_identity set status='REVOKED' where attempt_id=?", id);
        var command =
                List.of(
                        "kubectl",
                        "delete",
                        "secret",
                        "bdp-attempt-" + key,
                        "--ignore-not-found=true",
                        "--wait=false",
                        "--server=https://kube.example:6443",
                        "--namespace=analytics",
                        "--insecure-skip-tls-verify=false");
        when(runner.run(argThat(cmd -> cmd != null && cmd.contains("get")),anyMap(),isNull(),any()))
                .thenReturn(new CliProcessRunner.Result(0,"uid"));
        when(runner.run(eq(command), anyMap(), isNull(), any()))
                .thenReturn(new CliProcessRunner.Result(1, ""), new CliProcessRunner.Result(0, ""));
        cleanup.sweep();
        cleanup.sweep();
        cleanup.sweep();
        verify(runner, times(2)).run(eq(command), anyMap(), isNull(), any());
        cleanup.stop();
    }

    @Test
    void manualReconciliationPersistsOnlyRemoteConfirmedIdentity() throws Exception {
        remote.timeout = true;
        var job = service.launchJob(request("recover"), "default");
        Long attemptId = job.getActiveAttemptId();
        String correlation = attempts.findById(attemptId).orElseThrow().getCorrelationId();
        var server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext(
                "/jobs/" + correlation,
                exchange -> {
                    byte[] response =
                            ("{\"jid\":\"" + correlation + "\",\"state\":\"RUNNING\"}")
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                    exchange.close();
                });
        server.start();
        try {
            jdbc.update(
                    "update bdp_job_submission_attempt set submission_mode='KUBERNETES_APPLICATION'"
                            + ", resolved_rest_url=? where id=?",
                    endpoint, attemptId);
            jdbc.update(
                    "update bdp_cluster set"
                            + " deployment_mode='KUBERNETES_APPLICATION',connection_config=? where"
                            + " id=?",
                    mapper.writeValueAsString(
                            Map.of(
                                    "deploymentMode", "KUBERNETES_APPLICATION",
                                    "flinkHome", "/opt/flink",
                                    "jarUri", "local:///runtime.jar",
                                    "providedConnectorsVerified", true,
                                    "k8sServiceAccount", "runtime",
                                    "k8sContainerImage", "runtime:1",
                                    "k8sApiUrl",
                                    "https://k8s-platform.example",
                                    "k8sClusterId",
                                    "stream",
                                    "k8sNamespace",
                                    "runtime")),
                    flink);
            assertError(
                    "ATTEMPT_IDENTITY_UNCONFIRMED",
                    409,
                    () ->
                            service.reconcileApplication(
                                    job.getId(), "default", attemptId, "unrelated"));
            assertNull(attempts.findById(attemptId).orElseThrow().getExternalAppId());
            mvc.perform(
                            post("/api/v1/jobs/" + job.getId() + "/reconcile")
                                    .header("X-BDP-Environment", "default")
                                    .contentType("application/json")
                                    .content(
                                            mapper.writeValueAsBytes(
                                                    Map.of(
                                                            "attemptId",
                                                            attemptId,
                                                            "externalAppId",
                                                            "stream-" + attemptId))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.flinkRestUrl").value(endpoint))
                    .andExpect(jsonPath("$.data.flinkJobId").value(correlation))
                    .andExpect(jsonPath("$.data.externalAppId").value("stream-" + attemptId))
                    .andExpect(jsonPath("$.data.attemptStatus").value("RUNNING"));
            assertEquals(1, attempts.countByJobId(job.getId()));
        } finally {
            server.stop(0);
        }
    }
    @Test
    void derivesTtlRejectsShortExplicitOverrideAndFencesSourceDrift() {
        var job = existingJob("long-window");
        var req = request("long-window");
        when(cutovers.validateSources(eq(env),eq(job),anyList())).thenReturn(390L * 86_400_000);
        req.setJobConfig(Map.of("stateTtlDays",404));
        assertError("STATE_TTL_TOO_SHORT",400,() -> service.launchJob(req,"default"));
        assertEquals(0,attempts.count());
        req.setJobConfig(Map.of());
        var launched = service.launchJob(req,"default");
        assertEquals(405,((Number)launched.getJobConfig().get("stateTtlDays")).intValue());
        var attempt = attempts.findById(launched.getActiveAttemptId()).orElseThrow();
        assertTrue(attempt.getSourceBindingsJson().contains("flat-json"));
        assertFalse(attempt.getSourceBindingsJson().contains("bootstrapServers"));
        when(datasources.resolveDatasourceFullSpec(env,11L)).thenReturn(source(11,kafka,"replacement",true));
        assertError("ATTEMPT_SOURCE_MISMATCH",409,() -> service.buildBootstrapSpec(attempt.getId()));
    }

    @Test
    void batchProbeRunsConcurrentlyWithoutSlowClusterBlockingFastClustersAndIsolatesFailure() throws Exception {
        jdbc.update("delete from bdp_cluster");
        if (!plugins.isRegistered("BENCH_PROBE")) {
            plugins.registerDescriptor(ComponentPluginDescriptor.builder()
                    .typeCode("BENCH_PROBE").displayName("BenchProbe").category("OLAP")
                    .capabilities(Set.of(PluginCapabilities.OPS_HEALTH))
                    .connectionSchema(Map.of("type", "object")).build());
        }
        AtomicInteger callCount = new AtomicInteger();
        Map<String, Long> finishNanos = new ConcurrentHashMap<>();
        Map<String, Long> observedEnvIds = new ConcurrentHashMap<>();
        registry.register(new ComponentOpsProvider() {
            public String supportedTypeCode() { return "BENCH_PROBE"; }
            public ComponentHealthReport checkHealth(ComponentInstanceSpec s) {
                callCount.incrementAndGet();
                String code = s.getInstanceCode();
                var bound = com.bdp.cluster.context.EnvironmentContextHolder.get();
                if (bound != null) observedEnvIds.put(code, bound.environmentId());
                if ("broken-cluster".equals(code)) {
                    finishNanos.put(code, System.nanoTime());
                    throw new IllegalStateException("simulated provider crash");
                }
                long delayMs = code.startsWith("slow-") ? 800L : 10L;
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                finishNanos.put(code, System.nanoTime());
                var h = new ComponentHealthReport();
                h.setComponentType("BENCH_PROBE");
                h.setPhysicalClusterId("physical-" + code);
                h.setStatus("UP");
                h.setMessage("ok-" + code);
                return h;
            }
        });

        long slow1 = cluster("slow-1", "BENCH_PROBE", env);
        cluster("fast-1", "BENCH_PROBE", env);
        cluster("fast-2", "BENCH_PROBE", env);
        cluster("fast-3", "BENCH_PROBE", env);
        cluster("broken-cluster", "BENCH_PROBE", env);
        cluster("slow-2", "BENCH_PROBE", env);
        jdbc.update("update bdp_cluster set is_default = true where id = ?", slow1);

        long startedAt = System.nanoTime();
        var batchRes = mvc.perform(post("/api/v1/ops/components/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(6))
                .andExpect(jsonPath("$.data[0].instanceCode").value("slow-1"))
                .andExpect(jsonPath("$.data[0].status").value("UP"))
                .andExpect(jsonPath("$.data[1].instanceCode").value("fast-1"))
                .andExpect(jsonPath("$.data[1].status").value("UP"))
                .andExpect(jsonPath("$.data[2].instanceCode").value("fast-2"))
                .andExpect(jsonPath("$.data[2].status").value("UP"))
                .andExpect(jsonPath("$.data[3].instanceCode").value("fast-3"))
                .andExpect(jsonPath("$.data[3].status").value("UP"))
                .andExpect(jsonPath("$.data[4].instanceCode").value("broken-cluster"))
                .andExpect(jsonPath("$.data[4].status").value("DOWN"))
                .andExpect(jsonPath("$.data[5].instanceCode").value("slow-2"))
                .andExpect(jsonPath("$.data[5].status").value("UP"))
                .andReturn();
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        // Two 800ms slow clusters ran concurrently (~800ms), NOT serially (>=1600ms).
        assertTrue(elapsedMs < 1500, "Expected bounded parallel batch probe < 1500ms, got " + elapsedMs + "ms");
        // Fast clusters must finish before slow-1 finishes (zero head-of-line blocking).
        for (String fast : List.of("fast-1", "fast-2", "fast-3")) {
            assertTrue(finishNanos.get(fast) < finishNanos.get("slow-1"),
                    fast + " should finish before slow-1 without head-of-line blocking");
            assertEquals(env, observedEnvIds.get(fast), "EnvironmentContext must propagate to worker thread");
        }
        assertEquals(env, observedEnvIds.get("slow-1"));
        assertNull(com.bdp.cluster.context.EnvironmentContextHolder.get());
        assertFalse(batchRes.getResponse().getContentAsString().contains("simulated provider crash"));

        // Single-cluster retry updates ONLY fast-1 without touching sibling timestamps/hashes.
        var fast2Before = jdbc.queryForMap("select last_checked_at, last_health_json from bdp_cluster where cluster_code='fast-2'");
        var fast3Before = jdbc.queryForMap("select last_checked_at, last_health_json from bdp_cluster where cluster_code='fast-3'");
        Thread.sleep(25);
        mvc.perform(post("/api/v1/ops/components/fast-1/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.instanceCode").value("fast-1"))
                .andExpect(jsonPath("$.data.status").value("UP"));
        assertEquals(fast2Before, jdbc.queryForMap("select last_checked_at, last_health_json from bdp_cluster where cluster_code='fast-2'"));
        assertEquals(fast3Before, jdbc.queryForMap("select last_checked_at, last_health_json from bdp_cluster where cluster_code='fast-3'"));

        // Read-only GET reads cache only with zero outbound calls.
        int callsBeforeRead = callCount.get();
        mvc.perform(get("/api/v1/ops/components")).andExpect(status().isOk());
        assertEquals(callsBeforeRead, callCount.get());

        // Maintenance mode immediately rejects single & batch probes (503) with zero outbound calls.
        jdbc.update("update bdp_system_state set state_value='LOCKED' where state_key='UPGRADE_MAINTENANCE_GATE'");
        mvc.perform(post("/api/v1/ops/components/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPGRADE_MAINTENANCE_LOCKED"));
        mvc.perform(post("/api/v1/ops/components/fast-1/probe").header("X-BDP-Environment", "default"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPGRADE_MAINTENANCE_LOCKED"));
        assertEquals(callsBeforeRead, callCount.get());
    }

    @Test
    void attemptLogProvenanceAndCrossSegmentSearchSupportCjkAndFallback() throws Exception {
        remote.fail = true;
        var failed = service.launchJob(request("log-provenance"), "default");
        long jobId = failed.getId();
        long attemptId = failed.getActiveAttemptId();

        StringBuilder multiline = new StringBuilder();
        for (int i = 1; i <= 48; i++) {
            if (i > 1) multiline.append('\n');
            if (i == 5) multiline.append("WARN 訂單初始化檢查");
            else if (i == 27) multiline.append("A115 " + "0123456789abcdef".repeat(20) + " エラー：訂單轉換失敗");
            else if (i == 44) multiline.append("ERROR 訂單重試超限");
            else multiline.append("trace line ").append(i);
        }
        jdbc.update("update bdp_job_submission_attempt set error_message=? where id=?", multiline.toString(), attemptId);

        // Job list/get carries explicit attempt provenance (attemptNo, errorAttemptId, errorSource=ATTEMPT).
        mvc.perform(get("/api/v1/jobs/" + jobId).header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeAttemptId").value(attemptId))
                .andExpect(jsonPath("$.data.attemptNo").value(1))
                .andExpect(jsonPath("$.data.errorAttemptId").value(attemptId))
                .andExpect(jsonPath("$.data.errorSource").value("ATTEMPT"));

        // Cross-segment substring search across all 48 lines (segments 1, 2, 3).
        mvc.perform(get("/api/v1/jobs/" + jobId + "/attempts/" + attemptId + "/logs")
                        .param("q", "訂單")
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.attemptId").value(attemptId))
                .andExpect(jsonPath("$.data.attemptNo").value(1))
                .andExpect(jsonPath("$.data.errorSource").value("ATTEMPT"))
                .andExpect(jsonPath("$.data.totalLines").value(48))
                .andExpect(jsonPath("$.data.matchedLineNumbers[0]").value(5))
                .andExpect(jsonPath("$.data.matchedLineNumbers[1]").value(27))
                .andExpect(jsonPath("$.data.matchedLineNumbers[2]").value(44));

        // Japanese substring match in segment 2.
        mvc.perform(get("/api/v1/jobs/" + jobId + "/attempts/" + attemptId + "/logs")
                        .param("q", "エラー")
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.matchedLineNumbers.length()").value(1))
                .andExpect(jsonPath("$.data.matchedLineNumbers[0]").value(27));

        // Fallback to JOB_SUMMARY when attempt error_message is null but job-level error_message exists.
        jdbc.update("update bdp_job_submission_attempt set error_message=null where id=?", attemptId);
        jdbc.update("update bdp_compute_job set error_message='job-level fallback error' where id=?", jobId);
        mvc.perform(get("/api/v1/jobs/" + jobId).header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.errorSource").value("JOB_SUMMARY"))
                .andExpect(jsonPath("$.data.errorAttemptId").isEmpty());
        mvc.perform(get("/api/v1/jobs/" + jobId + "/attempts/" + attemptId + "/logs")
                        .param("q", "fallback")
                        .header("X-BDP-Environment", "default"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.errorSource").value("JOB_SUMMARY"))
                .andExpect(jsonPath("$.data.matchedLineNumbers[0]").value(1));

        // Cross-environment isolation rejects access to another environment's attempt logs.
        jdbc.update("insert into bdp_environment(env_code,env_name,status,is_default) values('log_other','Log Other','ACTIVE',false)");
        mvc.perform(get("/api/v1/jobs/" + jobId + "/attempts/" + attemptId + "/logs")
                        .header("X-BDP-Environment", "log_other"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CROSS_ENV_REFERENCE_DENIED"));
    }
}
