package com.bdp.offline;

import com.bdp.offline.lineage.Dag;
import com.bdp.server.config.GlobalExceptionHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real V1..V6 Flyway metadata with synthetic scheduler history. No Spring application or execution gateway. */
class Upgrade145Test {
    private static final LocalDate DAY = LocalDate.of(2024,3,1);
    private static final long ZERO = Instant.parse("2024-03-01T00:00:00Z").toEpochMilli();
    private static final long HOUR = 3_600_000L, TEN = ZERO+10*HOUR, AT = TEN+900_000L;
    private static final String HOURLY = "0 0 * * * *", DAILY = "0 0 0 * * *", LATE = "0 15 10 * * *";
    private static final String WAIT = "WAITING_DEPENDENCY", UNVERIFIED = "UPSTREAM_PLAN_UNVERIFIED";
    private static final long CLOCK = Instant.parse("2100-01-01T00:00:00Z").toEpochMilli();
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private DriverManagerDataSource source;
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private TaskStore store;
    private TaskService tasks;
    private BatchService batches;
    private RunStore runs;
    private SlotPlanner planner;
    private MockMvc api;
    private Task parent, orphan, ordinary, producer, consumer;
    private long batch, legacy;
    private String engine;

    private final OfflineAccess actor = new OfflineAccess() {
        public long environment() { return 1; }
        public String username() { return "synthetic145"; }
        public void require(String permission) {
            assertTrue(Set.of("scheduler:lineage:manage","scheduler:instance:rerun","scheduler:instance:cascade").contains(permission),permission);
        }
    };

    DriverManagerDataSource database() throws Exception {
        return new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+
                ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
    }

    @AfterEach void close() {
        if (db != null && "H2".equals(engine)) db.execute("SHUTDOWN");
    }

    private Flyway migration(String target) {
        return Flyway.configure().dataSource(source).target(target).cleanDisabled(true).load();
    }

    @BeforeEach void seed() throws Exception {
        source = database();
        try (var c=source.getConnection()) {
            engine=c.getMetaData().getDatabaseProductName();
            System.out.println("R145 engine="+engine+" version="+c.getMetaData().getDatabaseProductVersion());
        }
        db = new JdbcTemplate(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        Flyway v6 = migration("6");
        assertEquals(6,v6.migrate().migrationsExecuted);
        v6.validate();
        assertEquals("6",v6.info().current().getVersion().getVersion());
        String schema=db.queryForObject("H2".equals(engine)?"select current_schema":"select database()",String.class);
        assertEquals(0,db.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema=? and lower(table_name)='bdp_offline_dependency_version'
                """,Integer.class,schema));
        store = new TaskStore(db,json);
        var catalog = new SourceCatalog(db,null);
        catalog.setSources(Map.of(1L,List.of(new Source(3,"synthetic","DORIS_SQL","lab145","synthetic145"))));
        tasks = new TaskService(store,new TaskGraph(db,catalog),catalog,actor,false);
        parent = publish(null,"hourly",HOURLY);
        orphan = publish(null,"legacy_wait",LATE,edge(parent,-1));
        ordinary = publish(null,"ordinary",LATE);
        producer = publish(null,"batch_parent",HOURLY);
        consumer = publish(null,"batch_child",DAILY,edge(producer,0),edge(producer,-1));

        cron(parent,ZERO,"SUCCESS");
        long running = cron(parent,TEN,"RUNNING");
        db.update("update bdp_offline_task_instance set attempt_no=1 where id=?",running);
        db.update("""
                insert into bdp_offline_task_attempt(dispatch_id,instance_id,attempt_no,worker_id,started_at,heartbeat)
                values('synthetic-parent',?,1,'fixture',?,?)
                """,running,TEN,TEN);
        db.update("insert into bdp_offline_task_log(dispatch_id,seq,message) values('synthetic-parent',1,'started')");
        legacy = cron(orphan,AT,WAIT);
        cron(ordinary,AT,WAIT);
        seedV6Batch();
        // Both schedules include midnight (the T edge). Only the historical edge changes.
        producer = publish(producer,producer.code(),DAILY);
        assertEquals(2,producer.publishedNo());
        assertEquals(1,attempts());
    }

    private Dag.Edge edge(Task task,int offset) { return new Dag.Edge(task.id(),offset,"MANUAL_PINNED"); }

    private Task publish(Task old,String code,String cron,Dag.Edge... edges) {
        var draft = new Draft(code,0,"tester","DORIS_SQL",3L,"select 1",cron,"UTC",5,60,0,0,false,2,
                true,Map.of(),"","",List.of(edges),true);
        var edit = new Edit(code,old==null?0:old.revision(),draft);
        var saved = tx.execute(s->tasks.save(old==null?0:old.id(),edit));
        return tx.execute(s->tasks.publish(saved.id(),saved.revision()));
    }

    private long cron(Task task,long at,String state) {
        return store.insert("""
                insert into bdp_offline_task_instance(task_id,version_no,slot,biz_time,priority,state,
                    attempt_no,ready_at,created_at,updated_at) values(?,?,'CRON',?,5,?,0,?,?,?)
                """,task.id(),task.publishedNo(),at,state,at,at,at);
    }

    private int attempts() {
        return db.queryForObject("select count(*) from bdp_offline_task_attempt",Integer.class);
    }

    private void seedV6Batch() throws Exception {
        // Captured after a real preview and submit with the pre-R138 BatchService (861e849).
        assertEquals(4,producer.id());
        assertEquals(5,consumer.id());
        try (var stream=getClass().getResourceAsStream("/r145/confirmed-v6.json")) {
            String plan=new String(Objects.requireNonNull(stream).readAllBytes(),StandardCharsets.UTF_8).strip();
            assertFalse(plan.contains("history"));
            batch=store.insert("""
                    insert into bdp_offline_backfill_batch(environment_id,plan,max_parallel,cursor_no,state,created_at)
                    values(1,?,2,0,'ACTIVE',?)
                    """,plan,AT);
        }
    }

    private void restart() {
        store = new TaskStore(db,json);
        runs = new RunStore(store);
        var factory = new ProxyFactory(new BatchService(store,actor,false));
        factory.setProxyTargetClass(true);
        factory.addAdvice(new TransactionInterceptor(tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));
        batches = (BatchService)factory.getProxy();
        planner = new SlotPlanner(runs,batches);
        api = MockMvcBuilders.standaloneSetup(new BatchController(batches,actor))
                .setControllerAdvice(new GlobalExceptionHandler(json)).build();
    }

    // Compare all columns, including nullable values, byte-for-byte JSON text, version digests and cursors.
    private List<List<String>> rows(String table) {
        return db.query("select * from "+table+" order by 1,2,3", (rs,i)->{
            List<String> values = new ArrayList<>();
            for (int n=1; n<=rs.getMetaData().getColumnCount(); n++) values.add(rs.getString(n));
            return values;
        });
    }

    private Map<String,List<List<String>>> history() {
        var snapshot = new TreeMap<String,List<List<String>>>();
        for (String table : List.of("task","task_version","task_dependency","task_lineage","task_instance",
                "task_attempt","task_log","backfill_batch")) {
            snapshot.put(table,rows("bdp_offline_"+table));
        }
        return snapshot;
    }

    private void upgrade() {
        var before=history();
        var v7=migration("7");
        assertEquals(1,v7.migrate().migrationsExecuted);
        assertEquals("7",v7.info().current().getVersion().getVersion());
        v7.validate();
        assertEquals(before,history());
        assertEquals(0,migration("7").migrate().migrationsExecuted);
        assertEquals(before,history());
        assertTrue(rows("bdp_offline_dependency_version").isEmpty());
        System.out.printf("R145 %s V6->7 migrations=1,0 unchanged=true versions=%d instances=%d batches=%d attempts=%d%n",
                engine,before.get("task_version").size(),before.get("task_instance").size(),
                before.get("backfill_batch").size(),before.get("task_attempt").size());
        restart();
    }

    @Test void conflictingV7TableDoesNotDestroyV6Rows() {
        var before = history();
        db.execute("create table bdp_offline_dependency_version(marker bigint primary key)");
        db.update("insert into bdp_offline_dependency_version values(145)");
        var error=assertThrows(FlywayException.class,()->migration("7").migrate());
        assertTrue(error.getMessage().contains("V7__offline_dependency_versions.sql"),error::getMessage);
        assertEquals(before,history());
        assertEquals(145,db.queryForObject("select marker from bdp_offline_dependency_version",Integer.class));
        System.out.println("R145 "+engine+" history="+db.queryForList(
                "select type,version,success from flyway_schema_history order by installed_rank"));
        int succeeded=db.queryForObject("select count(*) from flyway_schema_history where type='SQL' and success=true",Integer.class);
        int failed=db.queryForObject("select count(*) from flyway_schema_history where success=false",Integer.class);
        assertEquals(6,succeeded);
        assertEquals(List.of("1","2","3","4","5","6"),db.queryForList(
                "select version from flyway_schema_history where type='SQL' and success=true order by installed_rank",
                String.class));
        assertThrows(FlywayException.class,()->migration("7").migrate());
        assertEquals(before,history());
        System.out.printf("R145 %s conflict retries=2 rejected=2 preserved=true successfulMigrations=%d failedHistory=%d%n",
                engine,succeeded,failed);
    }

    private JsonNode postBatch(String path, Long rerunId, String fingerprint, int expected) throws Exception {
        var input = new BatchService.Request(orphan.id(),DAY,DAY,false,List.of(),1,true,rerunId,fingerprint);
        var response = api.perform(post("/api/v1/offline-tasks/batches"+path)
                        .contentType("application/json").content(json.writeValueAsBytes(input)))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private void release() { tx.executeWithoutResult(s->planner.release(CLOCK)); }

    private void expect(Task task,String slot,long time,String state) {
        assertEquals(state,db.queryForObject("""
                select state from bdp_offline_task_instance where task_id=? and slot=? and biz_time=?
                """,String.class,task.id(),slot,time),task.code()+" "+slot+" "+time);
    }

    private void checkOriginalBatch() {
        String slot="B"+batch;
        tx.executeWithoutResult(s->batches.materialize());
        assertEquals(50,db.queryForObject("select count(*) from bdp_offline_task_instance where batch_id=? and version_no=1",
                Integer.class,batch));
        // Simulate reported producer outcomes. Leave only the planned T-1 unresolved.
        assertEquals(47,db.update("""
                update bdp_offline_task_instance set state='SUCCESS' where batch_id=? and task_id=? and biz_time<>?
                """,batch,producer.id(),ZERO-HOUR));
        release();
        expect(consumer,slot,ZERO,WAIT);
        expect(producer,slot,ZERO-HOUR,"QUEUED");
        assertEquals(1,db.update("""
                update bdp_offline_task_instance set state='SUCCESS' where batch_id=? and task_id=? and biz_time=?
                """,batch,producer.id(),ZERO-HOUR));
        restart();
        release();
        expect(consumer,slot,ZERO,"QUEUED");
        System.out.printf("R145 %s V6 batch slots=50 upstreamNow=v2/day frozen=v1/hour T-1=23:00 WAIT->QUEUED%n",engine);
    }

    @Test void upgradeHistoryAndRecoverThroughBatchEndpoints() throws Exception {
        var originalVersions=rows("bdp_offline_task_version");
        upgrade();
        release();
        expect(parent,"CRON",ZERO,"SUCCESS");
        expect(parent,"CRON",TEN,"RUNNING");
        expect(orphan,"CRON",AT,"SKIPPED");
        assertEquals(UNVERIFIED,runs.get(1,legacy).reason());
        expect(ordinary,"CRON",AT,"QUEUED");
        checkOriginalBatch();
        assertEquals(originalVersions,rows("bdp_offline_task_version"));
        assertEquals(1,attempts());

        // Exact replay cannot manufacture a historical binding. New date-scoped preview is distinct.
        var blocked=history();
        assertEquals(UNVERIFIED,postBatch("/preview",legacy,null,409).path("code").asText());
        assertEquals(UNVERIFIED,postBatch("",legacy,"untrusted",409).path("code").asText());
        assertEquals(blocked,history());
        var old=postBatch("/preview",null,null,200).path("data");
        assertEquals(1,old.path("count").asInt());
        assertEquals(1,old.path("versions").path(Long.toString(orphan.id())).asInt());
        orphan=publish(orphan,orphan.code(),LATE,edge(parent,-1));
        var changed=history();
        assertEquals("BATCH_PREVIEW_CHANGED",postBatch("",null,old.path("fingerprint").asText(),409).path("code").asText());
        assertEquals(changed,history());
        var fresh=postBatch("/preview",null,null,200).path("data");
        assertEquals(2,fresh.path("versions").path(Long.toString(orphan.id())).asInt());
        assertEquals(1,fresh.path("count").asInt());
        String fingerprint=fresh.path("fingerprint").asText();
        assertNotEquals(old.path("fingerprint").asText(),fingerprint);
        long recovered=postBatch("",null,fingerprint,200).path("data").path("id").asLong();
        assertTrue(recovered>batch);
        var accepted=history();
        assertEquals("BATCH_OVERLAP",postBatch("",null,fingerprint,409).path("code").asText());
        assertEquals(accepted,history());
        tx.executeWithoutResult(s->batches.materialize());
        release();
        String slot="B"+recovered;
        expect(orphan,slot,AT,WAIT);
        var ledger=new DispatchLedger(runs,batches);
        var open=ledger.outstanding();
        assertEquals(1,open.size());
        assertEquals("synthetic-parent",open.get(0).dispatchId());
        tx.executeWithoutResult(s->ledger.finish(open.get(0),com.bdp.offline.engine.InstanceState.SUCCESS,"done",CLOCK));
        restart();
        release();
        expect(orphan,slot,AT,"QUEUED");
        assertEquals(2,db.queryForObject("select version_no from bdp_offline_task_instance where batch_id=?",Integer.class,recovered));
        System.out.printf("R145 %s replay=409 preview=v1 stale=409 fresh=v2 slots=1 duplicate=409 parent=RUNNING->SUCCESS recovery=WAIT->QUEUED%n",engine);

        long tomorrow=AT+24*HOUR;
        cron(parent,TEN+24*HOUR,"SUCCESS");
        db.update("update bdp_offline_task set next_fire=? where id=?",tomorrow,orphan.id());
        for (int i=0;i<2;i++) {
            restart();
            tx.executeWithoutResult(s->planner.materialize(tomorrow));
            release();
            tx.executeWithoutResult(s->new DispatchLedger(runs,batches).claim("synthetic-ledger",16,CLOCK));
        }
        expect(orphan,"CRON",tomorrow,"DISPATCHED");
        expect(orphan,slot,AT,"DISPATCHED");
        expect(ordinary,"CRON",AT,"DISPATCHED");
        expect(consumer,"B"+batch,ZERO,"DISPATCHED");
        expect(orphan,"CRON",AT,"SKIPPED");
        assertEquals(1,runs.get(1,legacy).versionNo());
        assertEquals(UNVERIFIED,runs.get(1,legacy).reason());
        assertEquals(0,db.queryForObject("select count(*) from bdp_offline_task_attempt where instance_id=?",Integer.class,legacy));
        assertEquals(1,db.queryForObject("""
                select count(*) from bdp_offline_dependency_version p join bdp_offline_task_instance i on i.id=p.instance_id
                where p.version_no=1 and p.upstream_id=? and i.task_id=? and i.biz_time=? and i.version_no=2
                """,Integer.class,parent.id(),orphan.id(),tomorrow));
        assertEquals(5,attempts());
        assertEquals(5,db.queryForObject("select count(distinct instance_id) from bdp_offline_task_attempt",Integer.class));
        assertTrue(rows("bdp_offline_task_version").containsAll(originalVersions));
        assertEquals(0,migration("7").migrate().migrationsExecuted);
        assertEquals(5,attempts());
        System.out.printf("R145 %s old=SKIPPED reason=%s legacyAttempts=0 initialAttempts=1 newClaims=4 distinctInstances=5%n",
                engine,UNVERIFIED);
    }
}
