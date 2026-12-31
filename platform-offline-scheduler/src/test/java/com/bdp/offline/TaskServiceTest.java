package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.engine.Schedule;
import com.bdp.offline.lineage.*;
import com.fasterxml.jackson.databind.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

import static com.bdp.offline.Tasks.*;

import org.junit.jupiter.api.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 每個案例獨佔資料庫，實際執行遷移約束、交易、鎖及快照序列化。 */
class TaskServiceTest {
    JdbcTemplate db;
    TransactionTemplate tx;
    TaskStore store;
    TaskService service;
    SourceCatalog sources;
    OfflineAccess actor;
    TaskGraph graph;

    @BeforeEach
    void setup() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+
                ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        setup(ds);
    }

    void setup(DriverManagerDataSource ds) {
        db=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
        db.update("insert into bdp_environment values(1,'ACTIVE'),(2,'ACTIVE')");
        var file=new org.springframework.core.io.FileSystemResource(
                "../platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(file, new org.springframework.core.io.FileSystemResource(
                "../platform-server/src/main/resources/db/migration/V7__offline_dependency_versions.sql")).execute(ds);
        actor=mock(OfflineAccess.class);
        when(actor.environment()).thenReturn(1L);
        when(actor.username()).thenReturn("tester");
        store=new TaskStore(db,new ObjectMapper());
        sources=new SourceCatalog(db,null);
        sources.setSources(Map.of(1L,List.of(new Source(3,"Doris","DORIS_SQL","dw","test"))));
        graph=new TaskGraph(db,sources);
        service=new TaskService(store,graph,sources,actor,false);
    }

    Draft draft(String script,long folder,List<Dag.Edge> edges) {
        return new Draft("示範",folder,"tester","DORIS_SQL",3L,script,"0 0 * * * *","UTC",
                5,60,1,5,true,1,true,Map.of(),"","",edges,true);
    }

    @Test
    void developmentDoesNotGrantExecution() {
        var platform=mock(SourceCatalog.Assets.class);
        sources.attach(platform);
        var asset=new SourceCatalog.Asset(3,"ledger","DORIS_SQL","dw","test","local",true);
        when(platform.read(1)).thenReturn(List.of(asset));
        assertTrue(sources.visible(1).isEmpty());
        assertThrows(BdpException.class,()->create("denied"));
        when(platform.readable(1)).thenReturn(true);
        assertEquals("MAPPED",sources.visible(1).get(0).availability());
        sources.setSources(Map.of());
        var task=create("draft");
        assertEquals("UNMAPPED",sources.visible(1).get(0).availability());
        assertNotNull(graph.analyze(1,task.id(),task.draft()));
        assertThrows(BdpException.class,()->sources.probe(1,task.draft()));
        assertThrows(BdpException.class,()->publish(task));
        assertThrows(BdpException.class,()->sources.execution(2,task.draft()));
        sources.setSources(Map.of(1L,List.of(new Source(3,"wrong","DORIS_SQL","elsewhere","test"))));
        assertEquals("CONFLICT",sources.visible(1).get(0).availability());
        assertThrows(BdpException.class,()->create("collision"));
        when(platform.read(1)).thenReturn(List.of(new SourceCatalog.Asset(3,"sink","","dw","test","local",true)));
        assertTrue(sources.visible(1).isEmpty());
        assertThrows(BdpException.class,()->sources.execution(1,task.draft()));
    }

    Task create(String code) {
        return tx.execute(s -> service.save(0,new Edit(code,0,draft("select 1",0,List.of()))));
    }

    Task publish(Task task) {
        return tx.execute(s -> service.publish(task.id(),task.revision()));
    }

    @Test
    void olderWindowCannotSaveOrPublishAcrossAnotherEditorsSave() {
        var initial=create("two_windows");
        var old=store.task(1,initial.id());
        var fresh=tx.execute(s->service.save(initial.id(),
                new Edit(initial.code(),initial.revision(),draft("select 10",0,List.of()))));
        assertEquals(old.revision()+1,fresh.revision());
        var rejected=assertThrows(BdpException.class,()->tx.execute(s->service.save(old.id(),
                new Edit(old.code(),old.revision(),draft("select 11",0,List.of())))));
        assertEquals("STALE_REVISION",rejected.getErrorCode());
        assertEquals("STALE_REVISION",assertThrows(BdpException.class,()->service.preflight(old.id(),old.revision())).getErrorCode());
        assertEquals("STALE_REVISION",assertThrows(BdpException.class,()->publish(old)).getErrorCode());
        assertEquals("select 10",store.task(1,old.id()).draft().script());
        assertTrue(store.versions(1,old.id()).isEmpty());
        assertEquals(1,publish(fresh).publishedNo());
        assertEquals(1,store.versions(1,old.id()).size());
        assertEquals("select 10",store.snapshot(old.id(),1).script());
    }

    @Test
    void draftsAndTrialsDoNotMutateProduction() {
        var folder=store.folder(1,new Folder(0,0,"DWD"));
        long nested=store.folder(1,new Folder(0,folder.id(),"子目錄")).id();
        var first=publish(create("t"));
        var changed=draft("select 2",nested,List.of());
        var copy=tx.execute(s -> service.save(0,new Edit("copy",0,changed)));
        assertThrows(BdpException.class,()->tx.execute(s -> service.save(first.id(),new Edit("renamed",first.revision(),changed))));
        var moved=tx.execute(s -> service.save(first.id(),new Edit("t",first.revision(),changed)));
        assertEquals(2,store.list(1).size());
        assertEquals(nested,moved.draft().folderId());
        assertThrows(BdpException.class,()->publish(first));
        assertThrows(BdpException.class,()->store.task(2,copy.id()));
        tx.executeWithoutResult(s -> service.trial(moved.id(),moved.revision()));
        assertEquals(0,db.queryForObject("select version_no from bdp_offline_task_instance",Integer.class));
        assertEquals("select 1",store.snapshot(first.id(),1).script());
        assertEquals("select 2",publish(moved).draft().script());
        assertEquals(2,store.versions(1,first.id()).size());
        tx.executeWithoutResult(s -> service.change(copy.id(),copy.revision(),"DELETED"));
        assertEquals(1,store.list(1).size());
        assertEquals("select 1",store.snapshot(first.id(),1).script());
    }

    @Test
    void publicationAndLineageDecisions() {
        var writer=tx.execute(s->service.save(0,new Edit("producer",0,
                draft("insert into output_table select * from raw_table",0,List.of()))));
        publish(writer);
        var read=draft("select * from output_table",0,List.of());
        assertEquals("AUTO_CONFIRMED",graph.analyze(1,0,read).edges().get(0).decision());
        var excluded=new Dag.Edge(writer.id(),0,"MANUAL_EXCLUDED");
        assertEquals(List.of(excluded),graph.analyze(1,0,draft(read.script(),0,List.of(excluded))).edges());
        assertThrows(BdpException.class,()->sources.resolve(2,read));
    }

    @Test
    void concurrentOppositeEdgesCannotBothCommit() throws Exception {
        var a=publish(create("a"));
        var b=publish(create("b"));
        var workers=Executors.newFixedThreadPool(2);
        try {
            var gate=new CyclicBarrier(2);
            var results=workers.invokeAll(List.of(connect(gate,a,b),connect(gate,b,a)));
            var values=List.of(results.get(0).get(),results.get(1).get());
            assertTrue(values.contains("OK") && values.contains("DAG_CYCLE_DETECTED"));
            assertEquals(1,db.queryForObject("select count(*) from bdp_offline_task_dependency where version_no=2",Integer.class));
        } finally {
            workers.shutdownNow();
        }
    }

    private Callable<String> connect(CyclicBarrier gate,Task from,Task to) {
        return () -> {
            gate.await(5,TimeUnit.SECONDS);
            try {
                var updated=tx.execute(s->service.save(from.id(),new Edit(from.code(),from.revision(),
                        draft("select 1",0,List.of(new Dag.Edge(to.id(),0,"MANUAL_PINNED"))))));
                publish(updated);
                return "OK";
            } catch (BdpException e) {
                return e.getErrorCode();
            }
        };
    }
}
