package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import com.bdp.offline.Tasks.*;
import com.bdp.offline.engine.InstanceState;
import com.bdp.offline.engine.LeaderLease;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

class EditorRunTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OfflineAccess actor = mock(OfflineAccess.class);
    private final AtomicInteger probes = new AtomicInteger();
    private final String uuid = UUID.randomUUID().toString();
    private final List<String> submitted = new ArrayList<>();
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private TaskStore store;
    private TaskService tasks;
    private Task task;
    private SourceCatalog sources;
    private EditorRunController controller;
    private Runnable onProbe = () -> {};
    private String probeStatus = "SUCCESS";

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
        db.update("insert into bdp_environment values(1,'ACTIVE'),(2,'ACTIVE')");
        new ResourceDatabasePopulator(new FileSystemResource(
                "../platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql")).execute(ds);
        when(actor.environment()).thenReturn(1L);
        when(actor.username()).thenReturn("tester");
        store = new TaskStore(db, json);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("worker", (WorkerGateway) this::worker);
        sources = new SourceCatalog(db, beans.getBeanProvider(WorkerGateway.class));
        sources.setSources(Map.of(1L, List.of(new Source(3, "test", "DORIS_SQL", "dw", "cluster"))));
        tasks = new TaskService(store, new TaskGraph(db, sources), sources, actor, false);
        var saved = new Draft("demo", 0, "tester", "DORIS_SQL", 3L, "select 1", "0 0 * * * *", "UTC",
                5, 60, 3, 10, true, 1, true, Map.of(), "", "", List.of(), true);
        task = tx.execute(status -> tasks.save(0, new Edit("demo", 0, saved)));
        controller = new EditorRunController(new EditorRunService(store, sources, actor, tx));
    }

    @AfterEach
    void closeDatabase() {
        db.execute("shutdown");
    }

    private JsonNode worker(Map<String,Object> payload) {
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
        var result = json.createObjectNode().put("workerId", "local");
        return switch ((String) payload.get("action")) {
            case "probe" -> {
                assertEquals(Map.of("action", "probe", "type", "DORIS_SQL",
                        "datasource", Map.of("environmentId", 1L, "datasourceId", 3L,
                                "physicalClusterId", "cluster", "database", "dw")), payload);
                probes.incrementAndGet();
                onProbe.run();
                yield result.put("status", probeStatus);
            }
            case "heartbeat" -> result.put("capacity", 1);
            case "submit" -> {
                submitted.add((String) payload.get("script"));
                yield result.put("dispatchId", (String) payload.get("dispatchId"))
                        .put("status", "FAILED").put("errorCode", "SQL_EXECUTION_FAILED");
            }
            default -> throw new AssertionError("unexpected worker action");
        };
    }

    private static final String WINDOW = "SELECT user_id,UPPER(TRIM(currency)),MAX(amount) FROM bdp_demo.fin_ledger WHERE event_time >= CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000-259200000 AND event_time < CAST(DATEDIFF('${yyyy-MM-dd}', '1970-01-01') AS BIGINT)*86400000-28800000 GROUP BY user_id,UPPER(TRIM(currency))";
    private static final long BIZ = java.time.Instant.parse("2026-12-30T16:30:00Z").toEpochMilli();
    private ObjectNode previewRequest(String sql) {
        var input=json.createObjectNode().put("revision",task.revision()).put("engine","DORIS_SQL").put("datasourceId",3);
        input.putObject("context").put("template",sql).put("bizTime",BIZ).put("database","dw")
                .put("physicalClusterId","cluster").put("zone","UTC");
        return input;
    }
    private ObjectNode frozen(String sql,String expanded) {
        return request(expanded).set("context",previewRequest(sql).get("context"));
    }
    @Test
    void scheduledSelectionUsesSavedZoneAndValidatesStaticStatement() {
        denied(request(WINDOW),400,"EDITOR_PREVIEW_REQUIRED");
        var p=controller.preview(task.id(),previewRequest(WINDOW)).getData();
        assertEquals(WINDOW.replace("${yyyy-MM-dd}","2026-12-30"),p.script());
        assertFalse(p.write());assertFalse(p.limited());assertFalse(p.mysqlCast());
        assertEquals("bdp_demo",p.otherDatabase());
        assertEquals(0,probes.get());assertEquals(0,count());
        denied(frozen(WINDOW,"SELECT 2"),400,"EDITOR_PREVIEW_CHANGED");
        var changed=frozen(WINDOW,p.script());
        ((ObjectNode)changed.get("context")).put("physicalClusterId","changed");
        denied(changed,400,"EDITOR_PREVIEW_CHANGED");
        ((ObjectNode)changed.get("context")).put("physicalClusterId","cluster").put("zone","Asia/Taipei");
        denied(changed,400,"EDITOR_PREVIEW_CHANGED");
        assertEquals(0,probes.get());
        var body=frozen(WINDOW,p.script());
        long id=submit(body);
        assertEquals(id,submit(body));
        var runs=new RunStore(store);
        assertEquals(BIZ,runs.get(1,id).bizTime());
        assertEquals(p.script(),runs.draft(runs.get(1,id)).script());
        assertEquals(1,count());assertEquals(1,probes.get());
    }
    @Test
    void scheduledWriteRequiresExplicitConfirmationAndFilter() {
        String raw="DELETE FROM events WHERE occurred='${yyyy-MM-dd}'";
        var p=controller.preview(task.id(),previewRequest(raw)).getData();
        assertTrue(p.write());
        denied(frozen(raw,p.script()),400,"WRITE_CONFIRMATION_REQUIRED");
        for(String bad:List.of("DELETE FROM events","SELECT '${bizdate}'; DELETE FROM x","SELECT '${missing}'","SELECT '${hh'")){
            var error=assertThrows(BdpException.class,()->controller.preview(task.id(),previewRequest(bad)));
            assertEquals(400,error.getHttpStatus());
        }
        assertEquals(0,probes.get());assertEquals(0,count());
        submit(frozen(raw,p.script()).put("confirmWrite",true));
        assertEquals(1,count());
    }

    @Test
    void scratchReadRequiresExactVisibleMappingPermissionsAndOnePlainQuery() {
        var service=new EditorRunService(store,sources,actor,tx);
        String sql="SELECT 1+1";
        assertThrows(BdpException.class,()->service.scratchTarget(3,"dw","cluster",sql));
        var assets=mock(SourceCatalog.Assets.class);
        when(assets.readable(1)).thenReturn(true);
        when(assets.read(1)).thenReturn(List.of(new SourceCatalog.Asset(3,"qa","DORIS_SQL","dw","cluster","qa-doris",true)));
        sources.attach(assets);
        assertEquals(new EditorRunService.ReadTarget(1,"qa-doris","dw","cluster"),service.scratchTarget(3,"dw","cluster",sql));
        for(String invalid:List.of("SELECT 1; SELECT 2","SELECT * FROM other.events","INSERT INTO a VALUES (1)",
                "UPDATE a SET b=2 WHERE id=1","DELETE FROM a WHERE id=1","CREATE TABLE x (id int)",WINDOW))
            assertThrows(BdpException.class,()->service.scratchTarget(3,"dw","cluster",invalid));
        assertThrows(BdpException.class,()->service.scratchTarget(3,"dw","different",sql));
        assertThrows(BdpException.class,()->service.scratchTarget(3,"different","cluster",sql));
        assertThrows(BdpException.class,()->service.scratchTarget(4,"dw","cluster",sql));
        when(assets.readable(1)).thenReturn(false);
        assertThrows(BdpException.class,()->service.scratchTarget(3,"dw","cluster",sql));
        when(assets.readable(1)).thenReturn(true);
        doThrow(new BdpException("FORBIDDEN","denied",403)).when(actor).require("explorer:doris:sql");
        assertThrows(BdpException.class,()->service.scratchTarget(3,"dw","cluster",sql));
        assertEquals(0,count());assertEquals(0,probes.get());
    }
    @Test
    void queryTargetRequiresExactRegisteredAssetAndNeverQueuesOrProbes() {
        var service=new EditorRunService(store,sources,actor,tx);
        var body=previewRequest(WINDOW);
        var input=EditorRunController.input(body,false);
        String expanded=service.preview(task.id(),input).script();
        // A static Worker registration alone cannot identify an Explorer cluster.
        assertThrows(BdpException.class,()->service.queryTarget(task.id(),input,expanded));
        var assets=mock(SourceCatalog.Assets.class);
        when(assets.readable(1)).thenReturn(true);
        when(assets.read(1)).thenReturn(List.of(new SourceCatalog.Asset(3,"qa","DORIS_SQL","dw","cluster","qa-doris",true)));
        sources.attach(assets);
        var target=service.queryTarget(task.id(),input,expanded);
        assertEquals("qa-doris",target.cluster());assertEquals("cluster",target.physicalClusterId());
        assertThrows(BdpException.class,()->service.queryTarget(task.id(),input,expanded+" "));
        String dml="DELETE FROM events WHERE id=1";
        assertThrows(BdpException.class,()->service.queryTarget(task.id(),EditorRunController.input(previewRequest(dml),false),dml));
        doThrow(new BdpException("FORBIDDEN","denied",403)).when(actor).require("explorer:doris:sql");
        assertThrows(BdpException.class,()->service.queryTarget(task.id(),input,expanded));
        assertEquals(0,count());assertEquals(0,probes.get());
    }
    @Test
    void dialectAndCatalogAreIndependentOfStringsAliasesAndIdenticallyNamedTables() {
        var query=com.bdp.offline.lineage.EditorSql.review(WINDOW.replace("${yyyy-MM-dd}","2026-12-31"),"MYSQL_SQL","lab64");
        assertTrue(query.mysqlCast());assertEquals("bdp_demo",query.otherDatabase());
        for (String example:List.of("SELECT bdp_demo.id FROM lab64.fin_ledger AS bdp_demo",
                "SELECT 'CAST(x AS BIGINT) FROM bdp_demo.fin_ledger' FROM fin_ledger",
                "SELECT * FROM `lab64`.`fin_ledger` -- FROM bdp_demo.fin_ledger")){
            var ok=com.bdp.offline.lineage.EditorSql.review(example,"MYSQL_SQL","lab64");
            assertFalse(ok.mysqlCast());assertNull(ok.otherDatabase());
        }
        var limit=new SourceCatalog.DatabaseLimit(1,3,"DORIS_SQL","dw");
        sources.setEditorDatabaseLimits(List.of(limit));
        assertTrue(controller.preview(task.id(),previewRequest(WINDOW)).getData().limited());
        denied(request("SELECT * FROM other_db.orders"),400,"EDITOR_DATABASE_LIMIT");
        assertFalse(sources.editorDatabaseOnly(2,new Source(3,"test","DORIS_SQL","dw","cluster")));
        assertEquals(0,count());assertEquals(0,probes.get());
    }

    @Test
    void suggestOnlyAnUnambiguousDatabaseForRecovery() {
        assertEquals("bdp_demo",controller.preview(task.id(),previewRequest(WINDOW)).getData().targetDatabase());
        for(String example:List.of("SELECT 1", "SELECT * FROM a.items x JOIN b.items y ON x.id=y.id",
                "SELECT * FROM a.items x JOIN items y ON x.id=y.id",
                "SELECT * FROM a.items x JOIN A.other y ON x.id=y.id")) {
            assertNull(controller.preview(task.id(),previewRequest(example)).getData().targetDatabase(),example);
        }
        var same=controller.preview(task.id(),previewRequest(
                "SELECT 'b.table' FROM `a`.`items` x JOIN a.other y ON x.id=y.id")).getData();
        assertEquals("a",same.targetDatabase());
        assertEquals(0,count());assertEquals(0,probes.get());
    }

    private ObjectNode request(String script) {
        return json.createObjectNode().put("revision", task.revision()).put("engine", "DORIS_SQL")
                .put("datasourceId", 3).put("script", script).put("requestId", uuid).put("confirmWrite", false);
    }

    private long submit(JsonNode body) {
        var response = controller.run(task.id(), body);
        assertTrue(response.isSuccess());
        return response.getData();
    }

    private void denied(JsonNode body, int status, String code) {
        var failure = assertThrows(BdpException.class, () -> submit(body));
        assertEquals(status, failure.getHttpStatus());
        assertEquals(code, failure.getErrorCode());
    }

    private int count() {
        return db.queryForObject("select count(*) from bdp_offline_task_instance", Integer.class);
    }

    @Test
    void httpReturnsInstanceIdForUnsavedBufferEvenWhenSavedScriptIsEmpty() throws Exception {
        var blank = new Draft("demo", 0, "tester", "DORIS_SQL", 3L, "", "0 0 * * * *", "UTC",
                5, 60, 3, 10, true, 1, true, Map.of(), "", "", List.of(), true);
        task = tx.execute(status -> tasks.save(task.id(), new Edit(task.code(), task.revision(), blank)));
        String sql = " SELECT '選取內容;原文' AS note; \r\n";
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        var response = mvc.perform(post("/api/v1/offline-tasks/{id}/editor-runs", task.id())
                        .contentType("application/json").content(json.writeValueAsBytes(request(sql))))
                .andReturn().getResponse();
        assertEquals(200, response.getStatus());
        var body = json.readTree(response.getContentAsByteArray());
        assertEquals("OK", body.path("code").textValue());
        assertTrue(body.path("data").isIntegralNumber());
        var runs = new RunStore(store);
        assertEquals(sql, runs.draft(runs.get(1, body.get("data").longValue())).script());
        assertEquals(task, store.task(1, task.id()));
    }

    @Test
    void exactTrialDispatchedOnceWithoutSavingOrRetrying() {
        task = tx.execute(status -> tasks.publish(task.id(), task.revision()));
        var versions = store.versions(1, task.id());
        String sql = "  UPDATE orders SET note='a;b' WHERE id = 5;\n";
        long before = System.currentTimeMillis();
        long id = submit(request(sql).put("confirmWrite", true));
        var runs = new RunStore(store);
        var run = runs.get(1, id);
        assertEquals(InstanceState.QUEUED, run.state());
        assertEquals(0, run.versionNo());
        assertEquals(0, run.attemptNo());
        assertEquals(run.createdAt(), run.bizTime());
        assertTrue(run.bizTime() >= before && run.bizTime() <= System.currentTimeMillis());
        assertEquals(sql, runs.draft(run).script());
        assertEquals(0, runs.draft(run).maxRetries());
        assertFalse(runs.draft(run).idempotent());
        assertEquals(task, store.task(1, task.id()));
        assertEquals(versions, store.versions(1, task.id()));

        // 提交後另存草稿，真實排程器仍須讀取原試跑快照。只替換租約與 Worker 通道。
        tx.executeWithoutResult(status -> tasks.save(task.id(), new Edit(task.code(), task.revision(), task.draft())));
        var batches = new BatchService(store, actor, false);
        var lease = mock(LeaderLease.class);
        when(lease.tryAcquire()).thenReturn(OptionalLong.of(1));
        var master = new SchedulerMaster(new SlotPlanner(runs, batches), new DispatchLedger(runs, batches),
                runs, sources, this::worker, lease, batches, tx, 1, false);
        master.tick();
        master.tick();
        assertEquals(List.of(sql), submitted);
        assertEquals(InstanceState.FAILED, runs.get(1, id).state());
        assertEquals(1, runs.get(1, id).attemptNo());
        assertEquals(1, probes.get());
    }

    @Test
    void instanceListSeparatesInitialWaitFromLatestAttemptWithoutMixingEnvironments() {
        long id = submit(request("SELECT 42"));
        var runs = new RunStore(store);
        var queued = runs.list(1, id + 1).get(0);
        assertNull(queued.firstDispatchAt());
        assertNull(queued.attemptStartedAt());
        assertNull(queued.attemptFinishedAt());
        long first = queued.createdAt() + 500;
        db.update("update bdp_offline_task_instance set attempt_no=2 where id=?",id);
        for (int n : List.of(1, 2)) {
            db.update("""
                    insert into bdp_offline_task_attempt(dispatch_id,instance_id,attempt_no,worker_id,started_at,heartbeat)
                    values(?,?,?,'fixture',?,?)
                    """, "test-" + n, id, n, first + (n-1)*900, first + n*900);
        }
        db.update("update bdp_offline_task_attempt set finished_at=? where attempt_no=1",first+200);
        assertTrue(runs.list(2, id+1).isEmpty());
        assertTrue(runs.list(1, id).isEmpty());
        var rows = runs.list(1, id+1);
        assertEquals(1, rows.size());
        assertEquals(first, rows.get(0).firstDispatchAt());
        assertEquals(first+900, rows.get(0).attemptStartedAt());
        assertNull(rows.get(0).attemptFinishedAt());
        db.update("update bdp_offline_task_attempt set finished_at=? where attempt_no=2",first+1025);
        assertEquals(first+1025, runs.list(1,id+1).get(0).attemptFinishedAt());
    }

    @Test
    void wholeScriptReplayDoesNotDispatchAgainOrDependOnASecondProbe() throws Exception {
        var api=new TaskController(tasks, store, actor, sources, null);
        var method=TaskController.class.getDeclaredMethod("trial",long.class,long.class,String.class);
        assertEquals("scheduler:task:testrun",method.getAnnotation(RequirePermission.class).value());
        for(String bad:Arrays.asList(null,"","bad","0-0-0-0-0"))
            assertThrows(BdpException.class,()->api.trial(task.id(),task.revision(),bad));
        assertEquals(0,probes.get());
        long first=api.trial(task.id(),task.revision(),uuid).getData();
        probeStatus="FAILED";
        assertEquals(first,api.trial(task.id(),task.revision(),uuid.toUpperCase(Locale.ROOT)).getData());
        assertEquals(1,probes.get());
        probeStatus="SUCCESS";
        assertNotEquals(first,api.trial(task.id(),task.revision(),UUID.randomUUID().toString()).getData());
        when(actor.username()).thenReturn("other");
        assertNotEquals(first,api.trial(task.id(),task.revision(),uuid).getData());
        when(actor.username()).thenReturn("tester");
        var changed=tx.execute(s->tasks.save(task.id(),new Edit(task.code(),task.revision(),task.draft())));
        assertThrows(BdpException.class,()->api.trial(task.id(),task.revision(),uuid));
        assertThrows(BdpException.class,()->api.trial(task.id(),changed.revision(),uuid));
        assertEquals(3,new RunStore(store).list(1,Long.MAX_VALUE).size());
    }

    @Test
    void concurrentWholeScriptSubmissionsSerializeAfterProbe() throws Exception {
        UUID key=UUID.fromString(uuid);
        var ready=new CyclicBarrier(2);
        Callable<Long> submit=()->{
            assertNull(tasks.findTrial(task.id(),task.revision(),key));
            tasks.preflight(task.id(),task.revision());
            ready.await(5,TimeUnit.SECONDS);
            return tx.execute(s->tasks.trial(task.id(),task.revision(),key));
        };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(submit);
            var b=pool.submit(submit);
            assertEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
            assertEquals(1,new RunStore(store).list(1,Long.MAX_VALUE).size());
        } finally { pool.shutdownNow(); }
    }

    @Test
    void doubleClickReplaysButChangesConflictAndStaleRevisionAlwaysLoses() {
        var body = request("select 2");
        long id = submit(body);
        assertEquals(id, submit(body.deepCopy().put("requestId", uuid.toUpperCase(Locale.ROOT))));
        assertEquals(1, probes.get());
        for (var changed : List.of(request("select 2 "), request("select 2").put("confirmWrite", true),
                request("select 2").put("engine", "HIVE_SQL"), request("select 2").put("datasourceId", 4)))
            denied(changed, 409, "EDITOR_REQUEST_CONFLICT");
        task = tx.execute(status -> tasks.save(task.id(), new Edit(task.code(), task.revision(), task.draft())));
        denied(body, 409, "STALE_REVISION");
        denied(request("select 2"), 409, "EDITOR_REQUEST_CONFLICT");
        assertEquals(1, count());
    }

    @Test
    void sameUuidScopedToActorAndTask() {
        var body = request("select 2");
        long first = submit(body);
        when(actor.username()).thenReturn("other");
        assertNotEquals(first, submit(body));
        when(actor.username()).thenReturn("tester");
        task = tx.execute(status -> tasks.save(0, new Edit("other", 0, task.draft())));
        assertNotEquals(first, submit(body));
        assertEquals(3, count());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentDoubleClickSerializesAfterBothProbes(boolean differentSql) throws Exception {
        var gate = new CyclicBarrier(2);
        onProbe = () -> {
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = request("insert into dst values (2)").put("confirmWrite", true);
            var second = differentSql ? first.deepCopy().put("script", "insert into dst values (3)") : first;
            var futures = pool.invokeAll(List.<Callable<String>>of(() -> outcome(first), () -> outcome(second)),
                    10, TimeUnit.SECONDS);
            String id = db.queryForObject("select id from bdp_offline_task_instance", Long.class).toString();
            var outcomes = List.of(futures.get(0).get(), futures.get(1).get());
            assertTrue(outcomes.contains(id));
            if (differentSql) assertTrue(outcomes.contains("EDITOR_REQUEST_CONFLICT"));
            else assertEquals(List.of(id, id), outcomes);
            assertEquals(2, probes.get());
            assertEquals(1, count());
        } finally {
            pool.shutdownNow();
        }
    }

    private String outcome(JsonNode body) {
        try {
            return Long.toString(submit(body));
        } catch (BdpException failure) {
            assertEquals(409, failure.getHttpStatus());
            return failure.getErrorCode();
        }
    }

    @Test
    void changesDuringPreflightCannotQueue() {
        onProbe = () -> tx.executeWithoutResult(status ->
                tasks.save(task.id(), new Edit(task.code(), task.revision(), task.draft())));
        denied(request("select 2"), 409, "STALE_REVISION");
        assertEquals(1, probes.get());
        assertEquals(0, count());
    }

    @Test
    void failedProbeLeavesTheRequestAvailableForResubmission() {
        probeStatus = "FAILED";
        denied(request("select 3"), 400, "SOURCE_NOT_VERIFIED");
        assertEquals(0, count());
        probeStatus = "SUCCESS";
        assertTrue(submit(request("select 3")) > 0);
        assertEquals(2, probes.get());
        assertEquals(1, count());
    }

    @Test
    void assetMustBeVisibleAndMapped() {
        var assets = mock(SourceCatalog.Assets.class);
        sources.attach(assets);
        when(assets.read(1)).thenReturn(List.of(
                new SourceCatalog.Asset(3, "test", "DORIS_SQL", "dw", "cluster", "local", true)));
        denied(request("select 3"), 403, "INVALID_SOURCE");
        when(assets.readable(1)).thenReturn(true);
        sources.setSources(Map.of());
        denied(request("select 3"), 400, "SOURCE_UNMAPPED");
        assertEquals(0, probes.get());
        assertEquals(0, count());
    }

    @Test
    void deletedTaskCannotReplayAnEarlierRequest() {
        var body = request("select 3");
        submit(body);
        tx.executeWithoutResult(status -> tasks.change(task.id(), task.revision(), "DELETED"));
        denied(body, 403, "FORBIDDEN");
        assertEquals(1, probes.get());
        assertEquals(1, count());
    }

    @Test
    void noQueueIfSourceDisappearsAfterProbe() {
        onProbe = () -> sources.setSources(Map.of());
        denied(request("select 2"), 403, "INVALID_SOURCE");
        assertEquals(0, count());
    }

    @Test
    void malformedOrUnsafeRequestsNeverProbe() {
        var write = request("delete from orders where id=1");
        denied(write, 400, "WRITE_CONFIRMATION_REQUIRED");
        denied(write.put("confirmWrite", "true"), 400, "INVALID_EDITOR_RUN");
        denied(write.put("confirmWrite", 1), 400, "INVALID_EDITOR_RUN");
        denied(request("select 1").put("revision", 1.5), 400, "INVALID_EDITOR_RUN");
        denied(request("select 1").put("requestId", "1-1-1-1-1"), 400, "INVALID_EDITOR_RUN");
        denied(request("select 1").put("datasourceId", 4), 400, "INVALID_SOURCE");
        denied(request("select 1").put("engine", "MYSQL_SQL"), 400, "INVALID_SOURCE");
        denied(request("delete from orders").put("confirmWrite", true), 400, "WRITE_FILTER_REQUIRED");
        denied(request("select 'password=synthetic'"), 400, "SECRET_IN_SNAPSHOT");
        denied(request("select 1").put("revision", 2), 409, "STALE_REVISION");
        when(actor.environment()).thenReturn(2L);
        denied(request("select 1"), 403, "FORBIDDEN");
        assertEquals(0, probes.get());
        assertEquals(0, count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"scheduler:task:testrun", "scheduler:task:edit", "scheduler:instance:view"})
    void allPermissionsRequired(String permission) throws Exception {
        var method = EditorRunController.class.getMethod("run", long.class, JsonNode.class);
        assertEquals("scheduler:task:testrun", method.getAnnotation(RequirePermission.class).value());
        doThrow(new BdpException("FORBIDDEN", "denied", 403)).when(actor).require(permission);
        denied(request("select 1"), 403, "FORBIDDEN");
        assertEquals(0, probes.get());
        assertEquals(0, count());
    }
}
