package com.bdp.server;

import com.bdp.cluster.connectivity.ClusterPhysicalProber;
import com.bdp.cluster.connectivity.DorisJdbcFactory;
import com.bdp.common.domain.DatasourceType;
import com.bdp.datasource.dto.DatasourceRequest;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.service.BackfillExecutor;
import com.bdp.feature.service.FeatureStorageAccessor;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.DriverManager;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

/** Isolated H2 coordinates for deterministic service tests. Live probes have their own context. */
abstract class FeatureTestAssets {
    @Autowired JdbcTemplate jdbc;
    @Autowired DatasourceService assets;
    @MockBean ClusterPhysicalProber physicalProber;
    @MockBean DorisJdbcFactory dorisJdbc;
    Long hbaseSinkId;
    Long dorisSinkId;
    Long offlineId;

    @BeforeEach
    void verifiedClusters() {
        jdbc.update("DELETE FROM bdp_storage_coordinate_ref");
        jdbc.update("DELETE FROM bdp_storage_coordinate_lock");
        jdbc.update("DELETE FROM bdp_cluster");
        cluster("KAFKA", """
                {"bootstrapServers":"127.0.0.1:9092"}
                """);
        cluster("HBASE", """
                {"zkQuorum":"127.0.0.1","zkPort":2181}
                """);
        cluster("DORIS", """
                {"feHost":"127.0.0.1","queryPort":9030,"username":"test"}
                """);
        // Replace only the external transport. The real identity comparison and LIMIT 0
        // projection run for each registered source. Closing the connection drops this private DB.
        when(physicalProber.probe(eq("test-DORIS"), eq("DORIS"), anyInt(), anyMap(), anyMap()))
                .thenReturn(new ClusterPhysicalProber.ProbeOutcome(true, "UP", "physical-DORIS",
                        "fixture", "OK", 1, Map.of()));
        when(dorisJdbc.openConnection(eq("test-DORIS"), anyInt(), anyMap(), anyMap()))
                .thenAnswer(ignored -> DriverManager.getConnection(
                        "jdbc:h2:mem:;MODE=MySQL;DATABASE_TO_LOWER=TRUE;INIT="
                        + "CREATE SCHEMA bdp_demo\\;CREATE SCHEMA bdp_dw\\;"
                        + "CREATE TABLE bdp_demo.fin_ledger(user_id VARCHAR, currency VARCHAR, channel VARCHAR,"
                        + " amount DECIMAL(20,4), biz_type VARCHAR, event_time BIGINT)\\;"
                        + "CREATE TABLE bdp_dw.dwd_fin_ledger AS SELECT * FROM bdp_demo.fin_ledger"));
    }

    private void cluster(String type, String config) {
        jdbc.update("""
                INSERT INTO bdp_cluster(environment_id,cluster_code,cluster_name,cluster_type,
                    connection_config,physical_cluster_id,status,is_default)
                VALUES (1,?,?,?,?,?,'ACTIVE',1)
                """, "test-" + type, type, type, config, "physical-" + type);
    }

    Long storage(DatasourceType type, String table) {
        return storage(type, table, type == DatasourceType.DORIS);
    }

    Long storage(DatasourceType type, String table, boolean verifyRead) {
        var request = new DatasourceRequest();
        request.setDatasourceCode("test_" + table);
        request.setDatasourceName(table);
        request.setDatasourceType(type);
        request.setTableName(table);
        request.setVerifyConnectivity(verifyRead);
        request.setConnectionConfig(type == DatasourceType.HBASE_SINK
                ? Map.of("columnFamily", "cf") : Map.of("database", "bdp_demo"));
        return assets.create(1L, request).getId();
    }
}

abstract class BackfillTestAssets extends FeatureTestAssets {
    @MockBean FeatureStorageAccessor storageAccessor;
    @MockBean BackfillExecutor executor;
    @Autowired com.bdp.jobops.service.AttemptPersistenceService attemptPersistence;
    @Autowired com.bdp.jobops.repository.BdpComputeJobRepository jobRepository;
    @Autowired com.bdp.feature.service.FeatureOnboardingService featureService;

    long relaunchWithReplay() throws Exception {
        var job = jobRepository.findById(10L).orElseThrow();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='CANCELED' WHERE id=?", job.getActiveAttemptId());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var plan = mapper.readValue(jdbc.queryForObject(
                "SELECT source_bindings_json FROM bdp_job_submission_attempt WHERE id=?",String.class,job.getActiveAttemptId()),
                com.bdp.common.spi.JobCutoverProvider.Subscription.class);
        var proof = featureService.automaticReplay(1L,10L,System.currentTimeMillis()).orElseThrow();
        long cutoff = proof.offlineWatermarkMs();
        var replay = new com.bdp.jobops.service.AttemptPersistenceService.ReplayPlan(cutoff,cutoff,
                proof.requiredLookbackMs(),cutoff - proof.requiredLookbackMs() - 900000L);
        var offsets = new java.util.LinkedHashMap<String,Long>();
        plan.sources().forEach(source -> offsets.put(source.topic() + ":0",12L));
        var next = attemptPersistence.createLaunchAttemptInNewTx(job,"SESSION_REST",replay,900000L,
                mapper.writeValueAsString(offsets),plan).attempt();
        jdbc.update("UPDATE bdp_job_submission_attempt SET status='RUNNING' WHERE id=?",next.getId());
        return next.getId();
    }

    void activeAttempt(int parallelism, String remoteId) throws Exception {
        jdbc.update("DELETE FROM bdp_job_submission_attempt");
        jdbc.update("DELETE FROM bdp_compute_job");
        jdbc.update("""
                INSERT INTO bdp_compute_job(id,environment_id,job_code,job_name,datasource_ids_json,
                    active_attempt_id,parallelism,status) VALUES (10,1,'job','Job','[]',100,?,'RUNNING')
                """, parallelism);
        jdbc.update("""
                INSERT INTO bdp_job_submission_attempt(id,environment_id,job_id,flink_job_id,submission_mode,
                    idempotency_key,correlation_id,parallelism,status,end_offsets_json)
                VALUES (100,1,10,?,'SESSION_REST','test','test',?,'RUNNING','{}')
                """, remoteId, parallelism);
        var sources = assets.list(1L, DatasourceType.KAFKA).stream()
                .map(ds -> assets.resolveDatasourceFullSpec(1L, ds.getId()).sourceBinding()).toList();
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var plan = new com.bdp.common.spi.JobCutoverProvider.Subscription(sources,405,false);
        jdbc.update("UPDATE bdp_compute_job SET datasource_ids_json=? WHERE id=10",
                mapper.writeValueAsString(sources.stream().map(s -> s.datasourceId()).toList()));
        jdbc.update("UPDATE bdp_job_submission_attempt SET source_bindings_json=? WHERE id=100",
                mapper.writeValueAsString(plan));
        when(storageAccessor.resolveCutover(eq(1L), argThat(ds -> ds.getDatasourceId() == offlineId), anyLong()))
                .thenAnswer(call -> call.getArgument(2));
        when(executor.execute(anyMap())).thenAnswer(call -> {
            Map<String, Object> payload = call.getArgument(0);
            if (Boolean.TRUE.equals(payload.get("dryRun")))
                return Map.of("dry_run", true, "status", "DRY_RUN_COMPLETED");
            var row = Map.of("feature_code", payload.get("featureCode"), "cutoff_ts", payload.get("cutoffTs"),
                    "composite_key", "user_id=U1001", "base_val", "100", "feature_version", payload.get("featureVersion"));
            return Map.of("dry_run", false, "status", "READY", "cutoff_ts", payload.get("cutoffTs"),
                    "baseline_rows", List.of(row), "rows_written", 1, "feature_version", payload.get("featureVersion"));
        });
        when(storageAccessor.writeHBaseBaselines(eq(1L), eq(hbaseSinkId), org.mockito.ArgumentMatchers.anyString(), anyInt(), anyList(), any(Runnable.class))).thenReturn(1);
        when(storageAccessor.writeDorisBaselines(eq(1L), eq(dorisSinkId), org.mockito.ArgumentMatchers.anyString(), anyInt(), anyList(), any(Runnable.class))).thenReturn(1);
    }
}
