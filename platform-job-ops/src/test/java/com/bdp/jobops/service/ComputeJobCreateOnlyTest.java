package com.bdp.jobops.service;

import com.bdp.cluster.context.EnvironmentContext;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.cluster.dto.ClusterResponse;
import com.bdp.cluster.dto.ResolvedClusterConfig;
import com.bdp.cluster.service.ClusterService;
import com.bdp.cluster.service.MaintenanceGateService;
import com.bdp.common.domain.DatasourceType;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.KeytabMaterializer;
import com.bdp.datasource.dto.ResolvedDatasourceSpec;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.jobops.dto.ComputeJobLaunchRequest;
import com.bdp.jobops.repository.BdpComputeJobRepository;
import com.bdp.jobops.repository.BdpJobSubmissionAttemptRepository;
import com.bdp.jobops.submitter.FlinkJobSubmitter;
import com.bdp.jobops.submitter.RuntimeArguments;
import com.bdp.jobops.submitter.SubmissionResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercise the real REQUIRES_NEW boundary and the environment/code unique key, without remote I/O. */
@SpringJUnitConfig(ComputeJobCreateOnlyTest.Config.class)
class ComputeJobCreateOnlyTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = BdpComputeJobRepository.class)
    @Import(AttemptPersistenceService.class)
    static class Config {
        @Bean DataSource dataSource() {
            return new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "fixture", UUID.randomUUID().toString());
        }

        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(ds);
            factory.setPackagesToScan("com.bdp.jobops.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
            return factory;
        }

        @Bean JpaTransactionManager transactionManager(EntityManagerFactory emf) {
            return new JpaTransactionManager(emf);
        }

        @Bean AttemptCleanup cleanup() { return mock(AttemptCleanup.class); }
        @Bean ServiceIdentityService identities() { return mock(ServiceIdentityService.class); }
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
    }

    @Autowired BdpComputeJobRepository jobs;
    @Autowired BdpJobSubmissionAttemptRepository attempts;
    @Autowired AttemptPersistenceService persistence;
    @Autowired ServiceIdentityService identities;
    @Autowired ObjectMapper mapper;
    @Autowired DataSource db;
    private final FlinkJobSubmitter submitter = mock(FlinkJobSubmitter.class);
    private final DatasourceService datasources = mock(DatasourceService.class);
    private final ClusterService clusters = mock(ClusterService.class);
    private final EnvironmentContextResolver environments = mock(EnvironmentContextResolver.class);
    private final KafkaLaunchSnapshotService snapshots = mock(KafkaLaunchSnapshotService.class);
    private final KafkaLaunchSnapshotService.Snapshot snapshot =
            new KafkaLaunchSnapshotService.Snapshot(Map.of("events:0", 5L), false);
    private ComputeJobService service;

    @BeforeEach void setUp() throws Exception {
        reset(identities);
        when(identities.issueAttemptToken(anyLong(), anyLong(), anyLong()))
                .thenReturn(mock(ServiceIdentityService.IssuedAttemptToken.class));
        when(submitter.supportedMode()).thenReturn("SESSION_REST");
        when(submitter.submit(any())).thenReturn(new SubmissionResult(null, null, null, "FAILED"));
        when(snapshots.capture(anyList(), any())).thenReturn(snapshot);
        for (long env : List.of(59L, 60L)) {
            var ctx = new EnvironmentContext(env, "env" + env, false);
            when(environments.resolveForMutation(ctx.envCode(), null)).thenReturn(ctx);
            when(environments.resolveActiveById(env)).thenReturn(ctx);
            when(clusters.requireActiveVerifiedCluster(env, 2L)).thenReturn(new ResolvedClusterConfig(
                    2L, env, "flink", "Flink", "FLINK", null, "SESSION_REST", "local", false,
                    "ACTIVE", 1, Map.of(), Map.of()));
            when(clusters.getCluster(env, 2L)).thenReturn(mock(ClusterResponse.class));
            when(datasources.resolveDatasourceFullSpec(env, 1L)).thenReturn(new ResolvedDatasourceSpec(
                    1L, env, ctx.envCode(), 3L, "input", "KAFKA", "local-input", 1, "events", "events",
                    DatasourceType.KAFKA, "flat-json", "table_name", "events", true, 1, "ACTIVE",
                    Map.of("topic", "events"), Map.of(), Map.of(), List.of(), Map.of()));
        }
        service = serviceWith(persistence);
    }

    private ComputeJobService serviceWith(AttemptPersistenceService store) {
        return new ComputeJobService(jobs, attempts, datasources, clusters, environments,
                mock(MaintenanceGateService.class), store, snapshots, mapper, mock(KeytabMaterializer.class),
                mock(RuntimeArguments.class), Optional.empty(), List.of(submitter));
    }

    private ComputeJobLaunchRequest request(String code) {
        var r = new ComputeJobLaunchRequest();
        r.setJobCode(code);
        r.setJobName("original");
        r.setDatasourceIds(List.of(1L));
        r.setFlinkClusterId(2L);
        return r;
    }

    @Test void absentFlagRelaunchesInactiveJob() throws Exception {
        var r = request("legacy");
        var first = service.launchJob(r, "env59");
        assertEquals("FAILED", first.getAttemptStatus());
        r.setJobName("replacement");
        r.setParallelism(7);
        var second = service.launchJob(r, "env59");
        assertEquals(first.getId(), second.getId());
        assertNotEquals(first.getActiveAttemptId(), second.getActiveAttemptId());
        assertEquals("replacement", second.getJobName());
        assertEquals(7, second.getParallelism());
        assertEquals(2, attempts.countByJobId(first.getId()));
        verify(submitter, times(2)).submit(any());
    }

    private ComputeJobLaunchRequest create(String code) throws Exception {
        var r = mapper.readValue("""
                {"createOnly":true,"expectedSourceVersions":{"1":1},"expectedSinkVersions":{}}
                """, ComputeJobLaunchRequest.class);
        r.setJobCode(code);
        r.setJobName("new job");
        r.setParallelism(9);
        r.setDatasourceIds(List.of(1L));
        r.setFlinkClusterId(2L);
        return r;
    }

    private static void conflict(String code, Runnable launch) {
        var error = assertThrows(BdpException.class, launch::run);
        assertEquals(409, error.getHttpStatus());
        assertEquals(code, error.getErrorCode());
    }

    @Test void createOnlyDoesNotChangeAnInactiveJobOrSubmitAgain() throws Exception {
        var first = service.launchJob(request("inactive"), "env59");
        var sql = new JdbcTemplate(db);
        String row = "select * from bdp_compute_job where id=?";
        var before = sql.queryForMap(row, first.getId());
        var duplicate = create("inactive");
        duplicate.setJobConfig(Map.of("pollIntervalMs", 5000));
        clearInvocations(identities, snapshots, submitter, datasources);
        conflict("JOB_CODE_ALREADY_EXISTS", () -> service.launchJob(duplicate, "env59"));
        assertEquals(before, sql.queryForMap(row, first.getId()));
        assertEquals(1, attempts.countByJobId(first.getId()));
        verifyNoInteractions(identities, snapshots, submitter, datasources);

        duplicate.setCreateOnly(false);
        var restart = service.launchJob(duplicate, "env59");
        assertEquals(first.getId(), restart.getId());
        assertNotEquals(first.getActiveAttemptId(), restart.getActiveAttemptId());
        assertEquals(9, restart.getParallelism());
        verify(submitter).submit(any());
    }

    @Test void activeCollisionUsesTheOptedInCodeOnly() throws Exception {
        when(submitter.submit(any())).thenReturn(new SubmissionResult("mock-id", null, null, "RUNNING"));
        var active = service.launchJob(create("active"), "env59");
        assertEquals("RUNNING", active.getAttemptStatus());
        var other = create("active");
        conflict("JOB_CODE_ALREADY_EXISTS", () -> service.launchJob(other, "env59"));
        conflict("JOB_ACTIVE_ATTEMPT_EXISTS", () -> service.launchJob(request("active"), "env59"));
        assertEquals(1, attempts.countByJobId(active.getId()));
        verify(submitter).submit(any());
    }

    @Test void sameCodeInDifferentResolvedEnvironmentsIsAllowed() throws Exception {
        var a = service.launchJob(create("scope"), "env59");
        var b = service.launchJob(create("scope"), "env60");
        assertNotEquals(a.getId(), b.getId());
        assertEquals(59L, a.getEnvironmentId());
        assertEquals(60L, b.getEnvironmentId());
        verify(submitter, times(2)).submit(any());
    }

    @Test void concurrentFirstCreationHasOneSubmissionAndOneConflict() throws Exception {
        // Both lookups must miss before either transaction may insert.
        var barrier = new CyclicBarrier(2);
        when(snapshots.capture(anyList(), any())).thenAnswer(call -> {
            barrier.await(10, TimeUnit.SECONDS);
            return snapshot;
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (String name : List.of("one", "two")) {
                results.add(pool.submit(() -> {
                    var r = create("racing");
                    r.setJobName(name);
                    try {
                        service.launchJob(r, "env59");
                        return name;
                    } catch (BdpException ex) {
                        assertEquals(409, ex.getHttpStatus());
                        assertEquals("JOB_CODE_ALREADY_EXISTS", ex.getErrorCode());
                        return "conflict";
                    }
                }));
            }
            String left = results.get(0).get(20, TimeUnit.SECONDS);
            String right = results.get(1).get(20, TimeUnit.SECONDS);
            var winner = jobs.findByEnvironmentIdAndJobCode(59L, "racing").orElseThrow();
            assertEquals(Set.of("conflict", winner.getJobName()), Set.of(left, right));
            assertEquals(1, attempts.countByJobId(winner.getId()));
            verify(identities).issueAttemptToken(eq(59L), eq(winner.getId()), anyLong());
            verify(submitter).submit(any());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void onlyTheNamedUniqueKeyMapsToCodeConflict() throws Exception {
        var store = mock(AttemptPersistenceService.class);
        var svc = serviceWith(store);
        var r = create("collision");
        var other = duplicate("uk_bdp_attempt_idemp");
        var unrelated = new DataIntegrityViolationException("not a unique key");
        when(store.createLaunchAttemptInNewTx(any(), anyString(), isNull(), anyLong(), anyString(), any()))
                .thenThrow(duplicate("bdp_compute_job.uk_bdp_env_compute_job_code"))
                .thenThrow(other)
                .thenThrow(unrelated);
        conflict("JOB_CODE_ALREADY_EXISTS", () -> svc.launchJob(r, "env59"));
        assertSame(other, assertThrows(DataIntegrityViolationException.class, () -> svc.launchJob(r, "env59")));
        assertSame(unrelated, assertThrows(DataIntegrityViolationException.class, () -> svc.launchJob(r, "env59")));
        verify(submitter, never()).submit(any());
    }

    private static DataIntegrityViolationException duplicate(String constraint) {
        var cause = new java.sql.SQLIntegrityConstraintViolationException("duplicate", "23000", 1062);
        return new DataIntegrityViolationException("insert",
                new org.hibernate.exception.ConstraintViolationException("insert", cause, constraint));
    }
}
