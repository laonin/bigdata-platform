package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import com.bdp.offline.Tasks.*;
import com.bdp.offline.lineage.Dag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Acceptance #33 verification:
 * 1) Deterministic read-only reconciliation for editor runs (GET /{id}/editor-runs/reconcile?requestId=UUID)
 *    before enqueue (NOT_ACCEPTED) and after enqueue (ACCEPTED with instanceId & instanceState), even while Worker is down.
 * 2) Deterministic read-only reconciliation for whole-script trials (GET /{id}/testrun-reconcile?requestId=UUID)
 *    before enqueue (NOT_ACCEPTED) and after enqueue (ACCEPTED with instanceId & instanceState).
 * 3) Formal dependency isolation proof against SlotPlanner: version_no = 0 (TRIAL and EDITOR runs), even in state = SUCCESS
 *    at the exact target biz_time, NEVER satisfy formal downstream CRON or BACKFILL dependencies.
 */
class EditorThreeStateReconcileAndTrialIsolationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OfflineAccess actor = mock(OfflineAccess.class);
    private final AtomicInteger probes = new AtomicInteger();
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private TaskStore store;
    private SourceCatalog sources;
    private TaskGraph graph;
    private TaskService taskService;
    private TaskController taskController;
    private EditorRunService editorRunService;
    private EditorRunController editorRunController;
    private String probeStatus = "SUCCESS";

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
        db.update("insert into bdp_environment values(1,'ACTIVE'),(2,'ACTIVE')");
        new ResourceDatabasePopulator(
                new FileSystemResource("../platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"),
                new FileSystemResource("../platform-server/src/main/resources/db/migration/V7__offline_dependency_versions.sql")
        ).execute(ds);

        when(actor.environment()).thenReturn(1L);
        when(actor.username()).thenReturn("qa_editor");

        store = new TaskStore(db, json);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("worker", (WorkerGateway) this::worker);
        sources = new SourceCatalog(db, beans.getBeanProvider(WorkerGateway.class));
        sources.setSources(Map.of(1L, List.of(new Source(3, "doris_main", "DORIS_SQL", "dw", "cluster_a"))));
        graph = new TaskGraph(db, sources);
        taskService = new TaskService(store, graph, sources, actor, false);
        taskController = new TaskController(taskService, store, actor, sources, graph);
        editorRunService = new EditorRunService(store, sources, actor, tx);
        editorRunController = new EditorRunController(editorRunService);
    }

    @AfterEach
    void tearDown() {
        if (db != null) db.execute("SHUTDOWN");
    }

    private JsonNode worker(Map<String, Object> payload) {
        if ("probe".equals(payload.get("action"))) {
            probes.incrementAndGet();
            if ("UNAVAILABLE".equals(probeStatus)) {
                throw new BdpException("WORKER_UNAVAILABLE", "worker down", 503);
            }
            return json.createObjectNode().put("workerId", "w1").put("status", probeStatus);
        }
        return json.createObjectNode().put("workerId", "w1").put("capacity", 2);
    }

    private Draft draft(String sql, List<Dag.Edge> edges) {
        return new Draft("demo_task", 0, "qa_editor", "DORIS_SQL", 3L, sql, "0 0 0 * * *", "UTC",
                5, 60, 0, 10, false, 1, true, Map.of(), "", "", edges, true);
    }

    private Task createTask(String code, String sql, List<Dag.Edge> edges) {
        return tx.execute(s -> taskService.save(0, new Edit(code, 0, draft(sql, edges))));
    }

    @Test
    void editorRunReconcileDistinguishesBeforeAndAfterEnqueueWithoutWorkerProbe() throws Exception {
        var method = EditorRunController.class.getMethod("reconcile", long.class, String.class);
        assertEquals("scheduler:task:testrun", method.getAnnotation(RequirePermission.class).value());

        Task task = createTask("editor_reconcile", "SELECT 1", List.of());
        String requestId = UUID.randomUUID().toString();
        var mvc = MockMvcBuilders.standaloneSetup(editorRunController).build();

        // 1. Disconnect BEFORE enqueue: reconcile returns NOT_ACCEPTED, zero probes, zero instances
        var beforeResp = mvc.perform(get("/api/v1/offline-tasks/{id}/editor-runs/reconcile", task.id())
                        .param("requestId", requestId))
                .andReturn().getResponse();
        assertEquals(200, beforeResp.getStatus());
        JsonNode beforeJson = json.readTree(beforeResp.getContentAsByteArray()).path("data");
        assertEquals("NOT_ACCEPTED", beforeJson.path("status").asText());
        assertEquals(task.id(), beforeJson.path("taskId").asLong());
        assertEquals(requestId, beforeJson.path("requestId").asText());
        assertTrue(beforeJson.path("instanceId").isNull());
        assertTrue(beforeJson.path("instanceState").isNull());
        assertEquals(0, probes.get());
        assertEquals(0, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));

        // 2. Enqueue succeeds on server, then client disconnects before receiving response
        ObjectNode body = json.createObjectNode()
                .put("revision", task.revision())
                .put("engine", "DORIS_SQL")
                .put("datasourceId", 3)
                .put("script", "SELECT 42")
                .put("requestId", requestId)
                .put("confirmWrite", false);
        long instanceId = editorRunController.run(task.id(), body).getData();
        assertEquals(1, probes.get());

        // Worker goes offline; read-only reconcile must STILL succeed and report ACCEPTED
        probeStatus = "UNAVAILABLE";
        var afterResp = mvc.perform(get("/api/v1/offline-tasks/{id}/editor-runs/reconcile", task.id())
                        .param("requestId", requestId.toUpperCase(Locale.ROOT)))
                .andReturn().getResponse();
        assertEquals(200, afterResp.getStatus());
        JsonNode afterJson = json.readTree(afterResp.getContentAsByteArray()).path("data");
        assertEquals("ACCEPTED", afterJson.path("status").asText());
        assertEquals(task.id(), afterJson.path("taskId").asLong());
        assertEquals(requestId, afterJson.path("requestId").asText());
        assertEquals(instanceId, afterJson.path("instanceId").asLong());
        assertEquals("QUEUED", afterJson.path("instanceState").asText());
        assertEquals(1, probes.get(), "Reconcile must be strictly read-only and never probe Worker");
        assertEquals(1, db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class));

        // State progression is reflected accurately
        db.update("update bdp_offline_task_instance set state='SUCCESS' where id=?", instanceId);
        var done = editorRunController.reconcile(task.id(), requestId).getData();
        assertEquals("ACCEPTED", done.status());
        assertEquals("SUCCESS", done.instanceState());

        // 3. Actor, task, environment, and UUID validation boundaries
        when(actor.username()).thenReturn("other_user");
        assertEquals("NOT_ACCEPTED", editorRunController.reconcile(task.id(), requestId).getData().status());
        when(actor.username()).thenReturn("qa_editor");

        Task anotherTask = createTask("editor_other", "SELECT 2", List.of());
        assertEquals("NOT_ACCEPTED", editorRunController.reconcile(anotherTask.id(), requestId).getData().status());

        when(actor.environment()).thenReturn(2L);
        BdpException crossEnv = assertThrows(BdpException.class, () -> editorRunController.reconcile(task.id(), requestId));
        assertEquals(403, crossEnv.getHttpStatus());
        when(actor.environment()).thenReturn(1L);

        for (String bad : Arrays.asList(null, "", "not-a-uuid", "1-2-3-4-5")) {
            BdpException invalid = assertThrows(BdpException.class, () -> editorRunController.reconcile(task.id(), bad));
            assertEquals(400, invalid.getHttpStatus());
            assertEquals("INVALID_EDITOR_RUN", invalid.getErrorCode());
        }
    }

    @Test
    void wholeScriptTestrunReconcileDistinguishesBeforeAndAfterEnqueue() throws Exception {
        var method = TaskController.class.getDeclaredMethod("reconcileTrial", long.class, String.class);
        assertEquals("scheduler:task:testrun", method.getAnnotation(RequirePermission.class).value());

        Task task = createTask("trial_reconcile", "SELECT 1", List.of());
        String requestId = UUID.randomUUID().toString();
        var mvc = MockMvcBuilders.standaloneSetup(taskController).build();

        // 1. Disconnect BEFORE enqueue -> NOT_ACCEPTED, zero probes
        var beforeResp = mvc.perform(get("/api/v1/offline-tasks/{id}/testrun-reconcile", task.id())
                        .param("requestId", requestId))
                .andReturn().getResponse();
        assertEquals(200, beforeResp.getStatus());
        JsonNode beforeJson = json.readTree(beforeResp.getContentAsByteArray()).path("data");
        assertEquals("NOT_ACCEPTED", beforeJson.path("status").asText());
        assertEquals(task.id(), beforeJson.path("taskId").asLong());
        assertEquals(requestId, beforeJson.path("requestId").asText());
        assertTrue(beforeJson.path("instanceId").isNull());
        assertTrue(beforeJson.path("instanceState").isNull());
        assertEquals(0, probes.get());

        // 2. Enqueue succeeds on server, client disconnects before ACK
        long instanceId = taskController.trial(task.id(), task.revision(), requestId).getData();
        assertEquals(1, probes.get());

        // Worker goes offline; read-only reconcile still returns ACCEPTED with exact instanceId and state
        probeStatus = "UNAVAILABLE";
        var afterResp = mvc.perform(get("/api/v1/offline-tasks/{id}/testrun-reconcile", task.id())
                        .param("requestId", requestId.toUpperCase(Locale.ROOT)))
                .andReturn().getResponse();
        assertEquals(200, afterResp.getStatus());
        JsonNode afterJson = json.readTree(afterResp.getContentAsByteArray()).path("data");
        assertEquals("ACCEPTED", afterJson.path("status").asText());
        assertEquals(instanceId, afterJson.path("instanceId").asLong());
        assertEquals("QUEUED", afterJson.path("instanceState").asText());
        assertEquals(1, probes.get());

        // 3. Cross-environment & invalid UUID checks
        when(actor.environment()).thenReturn(2L);
        assertEquals(403, assertThrows(BdpException.class,
                () -> taskController.reconcileTrial(task.id(), requestId)).getHttpStatus());
        when(actor.environment()).thenReturn(1L);
        assertEquals("INVALID_TRIAL_REQUEST", assertThrows(BdpException.class,
                () -> taskController.reconcileTrial(task.id(), "bad-uuid")).getErrorCode());
    }

    @Test
    void trialAndEditorSuccessInstancesNeverSatisfyFormalCronOrBackfillDependencies() {
        Task upDraft = createTask("formal_up", "SELECT 1", List.of());
        Task upstream = tx.execute(s -> taskService.publish(upDraft.id(), upDraft.revision()));
        Task downDraft = createTask("formal_down", "SELECT 2",
                List.of(new Dag.Edge(upstream.id(), 0, "MANUAL_PINNED")));
        Task downstream = tx.execute(s -> taskService.publish(downDraft.id(), downDraft.revision()));

        long t0 = Instant.parse("2026-06-01T00:00:00Z").toEpochMilli();
        RunStore runStore = new RunStore(store);
        BatchService batchService = new BatchService(store, actor, false);
        SlotPlanner planner = new SlotPlanner(runStore, batchService);

        // 1. Upstream runs BOTH a whole-script trial (version_no=0, slot=T...) AND an editor run (version_no=0, slot=E...)
        long trialId = taskController.trial(upstream.id(), upstream.revision(), UUID.randomUUID().toString()).getData();
        ObjectNode editorReq = json.createObjectNode()
                .put("revision", upstream.revision())
                .put("engine", "DORIS_SQL")
                .put("datasourceId", 3)
                .put("script", "SELECT 1")
                .put("requestId", UUID.randomUUID().toString())
                .put("confirmWrite", false);
        long editorId = editorRunController.run(upstream.id(), editorReq).getData();

        // Force both version_no=0 instances to SUCCESS at the exact formal biz_time t0!
        db.update("update bdp_offline_task_instance set biz_time=?, state='SUCCESS' where id in (?,?)", t0, trialId, editorId);
        assertEquals(2, db.queryForObject(
                "select count(*) from bdp_offline_task_instance where task_id=? and version_no=0 and biz_time=? and state='SUCCESS'",
                Integer.class, upstream.id(), t0));

        // 2. Materialize formal CRON downstream instance at t0
        db.update("update bdp_offline_task set next_fire=? where id=?", t0, downstream.id());
        tx.executeWithoutResult(s -> {
            planner.materialize(t0);
            planner.release(t0);
        });
        String cronDownState = db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and slot='CRON' and biz_time=?",
                String.class, downstream.id(), t0);
        assertEquals("WAITING_DEPENDENCY", cronDownState,
                "version_no=0 trial/editor SUCCESS must NEVER release formal CRON downstream");

        // 3. Submit formal BACKFILL batch for downstream at t0 (2026-06-01)
        var planReq = new BatchService.Request(downstream.id(), LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1),
                false, List.of(), 1, false, null, null);
        var preview = batchService.preview(planReq);
        var submitted = batchService.submit(new BatchService.Request(downstream.id(), LocalDate.of(2026, 6, 1),
                LocalDate.of(2026, 6, 1), false, List.of(), 1, false, null, preview.fingerprint()));
        long batchId = submitted.id();
        long releaseNow = System.currentTimeMillis() + 1000L;
        tx.executeWithoutResult(s -> {
            batchService.materialize();
            planner.release(releaseNow);
        });
        String backfillDownState = db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and batch_id=? and biz_time=?",
                String.class, downstream.id(), batchId, t0);
        assertEquals("WAITING_DEPENDENCY", backfillDownState,
                "version_no=0 trial/editor SUCCESS must NEVER release formal BACKFILL downstream");

        // 4. Only once an official formal CRON upstream instance (version_no=1) succeeds do CRON & BACKFILL release!
        db.update("""
                insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                attempt_no,ready_at,created_at,updated_at) values(?,1,'CRON',?,5,'SUCCESS',1,0,0,0)
                """, upstream.id(), t0);
        tx.executeWithoutResult(s -> planner.release(releaseNow));

        assertEquals("QUEUED", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and slot='CRON' and biz_time=?",
                String.class, downstream.id(), t0));
        assertEquals("QUEUED", db.queryForObject(
                "select state from bdp_offline_task_instance where task_id=? and batch_id=? and biz_time=?",
                String.class, downstream.id(), batchId, t0));
    }
}
