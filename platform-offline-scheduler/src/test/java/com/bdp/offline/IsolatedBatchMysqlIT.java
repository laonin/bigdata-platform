package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Only invoked by docs/ux-review/r89/isolated_batch.py, with a new schema for every case. */
@EnabledIfEnvironmentVariable(named="R89_DIR", matches=".+")
class IsolatedBatchMysqlIT extends BatchTest {
    private static final AtomicInteger schema = new AtomicInteger();

    @Override
    DriverManagerDataSource testSource() throws Exception {
        Path root=Path.of("..","target").toRealPath();
        Path dir=Path.of(System.getenv("R89_DIR")).toRealPath();
        assertEquals(root,dir.getParent());
        assertTrue(dir.getFileName().toString().startsWith("qa89-"));
        long pid=Long.parseLong(System.getenv("R89_PID"));
        assertEquals(pid,Long.parseLong(Files.readString(dir.resolve("db.pid")).trim()));
        assertTrue(ProcessHandle.of(pid).orElseThrow().isAlive());
        int port=Integer.parseInt(System.getenv("R89_PORT"));
        assertTrue(port>=20000 && port<=65535);
        String database="qa89x"+schema.getAndIncrement();
        var source=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:"+port+"/"+database+
                "?sslMode=VERIFY_CA&trustCertificateKeyStoreType=PKCS12&fallbackToSystemTrustStore=false"+
                "&trustCertificateKeyStoreUrl="+dir.resolve("trust.p12").toUri()+
                "&trustCertificateKeyStorePassword=publicca&connectTimeout=3000&socketTimeout=15000&rewriteBatchedStatements=true",
                "qa89", System.getenv("R89_PASSWORD"));
        var jdbc=new JdbcTemplate(source);
        var identity=jdbc.queryForMap("SELECT @@port p,@@datadir d,DATABASE() db,CURRENT_USER() u,VERSION() v");
        assertEquals(port,((Number)identity.get("p")).intValue());
        assertEquals(dir.resolve("data").toRealPath(),Path.of((String)identity.get("d")).toRealPath());
        assertEquals(database,identity.get("db"));
        assertEquals("qa89@127.0.0.1",identity.get("u"));
        assertTrue(identity.get("v").toString().startsWith("9.7.1"));
        return source;
    }

    @Test
    void boundedScanDistinguishesExactLimitFromAnUnverifiedExtraSlot() {
        var plan=request(false,false,1);
        long midnight=plan.from().atStartOfDay(java.time.ZoneId.of("Asia/Taipei")).toInstant().toEpochMilli();
        // A different schedule occupies seconds 1..4097. None are this version's midnight slot.
        String insert="""
            INSERT INTO bdp_offline_task_instance(task_id,version_no,slot,batch_id,biz_time,
                priority,state,attempt_no,ready_at,created_at,updated_at)
            VALUES (1,2,'B23',23,?,1,'QUEUED',0,0,0,0)
            """;
        db.batchUpdate(insert,java.util.stream.LongStream.rangeClosed(1,4096)
                .mapToObj(i->new Object[]{midnight+i*1000}).toList());
        var confirmed=confirm(plan);
        db.update(insert,midnight+4097000);
        assertEquals("BATCH_OVERLAP_UNVERIFIED",assertThrows(BdpException.class,
                ()->tx.execute(status->service.submit(confirmed))).getErrorCode());
        assertTrue(service.list().isEmpty());
        db.update("UPDATE bdp_offline_task_instance SET state='SUCCESS' WHERE biz_time=?",midnight+4097000);
        assertEquals(1,service.preview(plan).count());
    }

    @Test
    void separateConnectionsTakePriorSnapshotsThenCompeteInsideSpringTransactions() throws Exception {
        var barrier=new CyclicBarrier(2);
        Set<Long> ids=ConcurrentHashMap.newKeySet();
        var raced=new BatchService(store,new OfflineAccess(){
            public String username(){return "synthetic";}
            public void require(String permission){throw new AssertionError(permission);}
            public long environment(){
                ids.add(db.queryForObject("SELECT CONNECTION_ID()",Long.class));
                assertEquals("READ-COMMITTED",db.queryForObject("SELECT @@transaction_isolation",String.class));
                assertEquals(0,db.queryForObject("SELECT COUNT(*) FROM bdp_offline_backfill_batch",Integer.class));
                try {barrier.await(8,TimeUnit.SECONDS);}
                catch(Exception e){throw new AssertionError(e);}
                return 1;
            }
        },false);
        ProxyFactory factory=new ProxyFactory(raced);
        factory.addAdvice(new TransactionInterceptor(tx.getTransactionManager(),new AnnotationTransactionAttributeSource()));
        var proxy=(BatchService)factory.getProxy();
        var reviewed=confirm(request(false,false,1));
        Callable<String> create=()->{
            try {proxy.submit(reviewed);return "CREATED";}
            catch(BdpException e){return e.getErrorCode();}
        };
        var pool=Executors.newFixedThreadPool(2);
        try {
            var a=pool.submit(create);
            var b=pool.submit(create);
            var outcomes=List.of(a.get(15,TimeUnit.SECONDS),b.get(15,TimeUnit.SECONDS));
            assertEquals(2,ids.size());
            assertEquals(Set.of("BATCH_OVERLAP","CREATED"),Set.copyOf(outcomes));
            assertEquals(1,service.list().size());
            assertEquals(1,service.preview(new BatchService.Request(2,reviewed.from(),reviewed.to(),
                    false,List.of(),1,false,null,null)).count());
            System.out.println("R89 Spring two connections="+ids+" outcomes="+outcomes+" other task accepted");
        } finally {
            pool.shutdownNow();
        }
    }
}
