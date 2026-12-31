package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.common.security.RequirePermission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class TaskFoldersTest {
    private final TaskServiceTest fixture=new TaskServiceTest();
    private TaskService svc;
    private TaskStore store;

    @BeforeEach void init(){
        fixture.setup();
        svc=fixture.service;
        store=fixture.store;
    }
    private <T> T tx(Supplier<T> work){return fixture.tx.execute(s->work.get());}
    private long folder(long parent,String name){
        return tx(()->svc.createFolder(new Folder(0,parent,name))).id();
    }
    private Folder move(long id,long from,long target,long parent){
        return tx(()->svc.moveFolder(id,new FolderMove(from,target,parent)));
    }
    private void delete(long id,long parent){
        fixture.tx.executeWithoutResult(s->svc.deleteFolder(id,parent));
    }
    private void fails(String code,Runnable call){
        assertEquals(code,assertThrows(BdpException.class,call::run).getErrorCode());
    }

    @Test void permissionsAndTransactionBoundaries() throws Exception {
        var create=TaskController.class.getDeclaredMethod("folder",Folder.class);
        var move=TaskController.class.getDeclaredMethod("moveFolder",long.class,FolderMove.class);
        var remove=TaskController.class.getDeclaredMethod("deleteFolder",long.class,long.class);
        assertEquals("scheduler:task:create",create.getAnnotation(RequirePermission.class).value());
        assertEquals("scheduler:task:edit",move.getAnnotation(RequirePermission.class).value());
        assertEquals("scheduler:task:delete",remove.getAnnotation(RequirePermission.class).value());
        for(var m:List.of(TaskService.class.getMethod("createFolder",Folder.class),
                TaskService.class.getMethod("moveFolder",long.class,FolderMove.class),
                TaskService.class.getMethod("deleteFolder",long.class,long.class)))
            assertEquals(org.springframework.transaction.annotation.Isolation.READ_COMMITTED,
                    m.getAnnotation(Transactional.class).isolation());
    }

    @Test void movingPreservesDescendantsRevisionAndPublishedSnapshot(){
        long a=folder(0,"A"),b=folder(a,"B"),c=folder(0,"C");
        var task=fixture.publish(tx(()->svc.save(0,new Edit("summary",0,fixture.draft("select 1",b,List.of())))));
        var history=store.versions(1,task.id());
        assertEquals(new Folder(a,c,"A"),move(a,0,c,0));
        assertTrue(store.folders(1).contains(new Folder(b,a,"B")));
        assertEquals(task,store.task(1,task.id()));
        fails("FOLDER_NOT_EMPTY",()->delete(a,c));
        fails("FOLDER_NOT_EMPTY",()->delete(b,a));
        move(a,c,0,0);
        var moved=tx(()->svc.save(task.id(),new Edit(task.code(),task.revision(),fixture.draft("select 2",c,List.of()))));
        delete(b,a);
        delete(a,0);
        assertEquals(history,store.versions(1,task.id()));
        assertEquals(moved,store.task(1,task.id()));
        assertEquals(List.of(new Folder(c,0,"C")),store.folders(1));
    }

    @Test void noCyclesNoDuplicateNoStaleOrCrossEnvironmentWrites(){
        long a=folder(0,"A"),b=folder(a,"B"),c=folder(b,"C"),d=folder(0,"D");
        folder(d,"A");
        when(fixture.actor.environment()).thenReturn(2L);
        long foreign=folder(0,"A");
        fails("FOLDER_CHANGED",()->move(a,0,foreign,0));
        fails("FOLDER_CHANGED",()->move(foreign,0,b,a));
        fails("FOLDER_CHANGED",()->delete(c,b));
        fails("INVALID_FOLDER",()->folder(a,"bad"));
        when(fixture.actor.environment()).thenReturn(1L);
        var before=store.folders(1);
        fails("INVALID_FOLDER",()->delete(0,0));
        fails("INVALID_FOLDER",()->move(0,0,a,0));
        fails("INVALID_FOLDER",()->tx(()->svc.moveFolder(d,new FolderMove(null,a,0L))));
        fails("INVALID_FOLDER",()->move(b,a,a,0));
        fails("FOLDER_CYCLE",()->move(a,0,a,0));
        fails("FOLDER_CYCLE",()->move(a,0,c,b));
        fails("FOLDER_EXISTS",()->move(a,0,d,0));
        fails("FOLDER_EXISTS",()->folder(d," A "));
        fails("FOLDER_CHANGED",()->move(b,0,d,0));
        fails("FOLDER_CHANGED",()->delete(c,0));
        assertEquals(before,store.folders(1));
        move(b,a,d,0);
        fails("FOLDER_CHANGED",()->move(a,0,b,a));
        delete(c,b);
        fails("FOLDER_CHANGED",()->move(a,0,c,b));
        fails("INVALID_FOLDER",()->folder(c,"gone"));
        assertEquals(List.of(new Folder(foreign,0,"A")),store.folders(2));
    }

    @Test void onlyLiveDraftReferencesCountAcrossMultiplePages(){
        long a=folder(0,"A");
        for(int i=0;i<33;i++)fixture.create("x"+i);
        var last=tx(()->svc.save(0,new Edit("last",0,fixture.draft("select 1",a,List.of()))));
        fails("FOLDER_NOT_EMPTY",()->delete(a,0));
        fixture.tx.executeWithoutResult(s->svc.change(last.id(),last.revision(),"DELETED"));
        delete(a,0);
        fails("INVALID_FOLDER",()->tx(()->svc.save(0,new Edit("late",0,fixture.draft("select 2",a,List.of())))));
        assertEquals(33,store.list(1).size());
    }

    @Test void corruptDraftCannotAuthorizeDeletion(){
        long a=folder(0,"A");
        var invalid=fixture.create("invalid");
        fixture.db.update("update bdp_offline_task set draft=? where id=?","{",invalid.id());
        fails("SNAPSHOT_CORRUPT",()->delete(a,0));
        assertEquals(1,store.folders(1).size());
    }

    @Test void concurrentWritersCannotOrphanTasksOrCreateCycles() throws Exception {
        var pool=Executors.newFixedThreadPool(2);
        try{
            long a=folder(0,"A"),b=folder(0,"B");
            assertOne(pool,()->move(a,0,b,0),()->move(b,0,a,0));
            long c=folder(0,"C");
            assertOne(pool,()->folder(c,"child"),()->delete(c,0));
            long d=folder(0,"D");
            assertOne(pool,()->tx(()->svc.save(0,new Edit("race",0,fixture.draft("select 1",d,List.of())))),()->delete(d,0));
            var ids=store.folders(1).stream().map(Folder::id).toList();
            for(var f:store.folders(1))assertTrue(f.parentId()==0||ids.contains(f.parentId()));
            for(var t:store.list(1))assertTrue(ids.contains(t.draft().folderId()));
        }finally{pool.shutdownNow();}
    }
    private void assertOne(ExecutorService pool,Runnable left,Runnable right) throws Exception {
        var ready=new CyclicBarrier(2);
        var outcomes=List.of(left,right).stream().map(work->pool.submit(()->{
            ready.await(5,TimeUnit.SECONDS);
            try{work.run();return true;}
            catch(BdpException ex){
                assertTrue(List.of("FOLDER_CHANGED","FOLDER_NOT_EMPTY","INVALID_FOLDER","FOLDER_CYCLE").contains(ex.getErrorCode()));
                return false;
            }
        })).toList();
        assertNotEquals(outcomes.get(0).get(10,TimeUnit.SECONDS),outcomes.get(1).get(10,TimeUnit.SECONDS));
    }
}
