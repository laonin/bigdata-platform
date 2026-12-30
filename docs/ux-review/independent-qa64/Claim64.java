package com.bdp.offline;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/** No application context or Worker. Only synthetic CRON instances, one in-memory DB per case. */
public final class Claim64 {
    private static final long NOW = 1_800_000_000_000L;
    private static final String INSTANCE = """
        insert into bdp_offline_task_instance
        (id,task_id,version_no,slot,biz_time,priority,state,attempt_no,ready_at,created_at,updated_at)
        values(?,?,1,'CRON',?,5,?,?,0,0,0)
        """;

    static boolean check(int n, Path migration) throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:qa64_" + n + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE");
        // Keep only this connection open across transactions. Last close destroys the DB.
        try (var anchor = ds.getConnection()) {
            var db = new JdbcTemplate(ds);
            db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
            db.update("insert into bdp_environment values(1,'ACTIVE')");
            var ddl = new ResourceDatabasePopulator(new FileSystemResource(migration));
            ddl.setSqlScriptEncoding("UTF-8");
            ddl.execute(ds);
            var store = new TaskStore(db,new ObjectMapper());
            var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            // No batch rows, so no BatchService or external component is necessary.
            var ledger = new DispatchLedger(new RunStore(store),null);
            for (int id : List.of(1,2)) {
                var draft = new Tasks.Draft("qa"+id,0,"qa","DORIS_SQL",3L,"select 1",
                    "0 0 * * * *","UTC",5,60,0,5,false,1,true,Map.of(),"","",List.of(),true);
                String snapshot = store.json(draft);
                db.update("insert into bdp_offline_task values(?,1,?,1,?,1,'ACTIVE',null)",id,"qa"+id,snapshot);
                db.update("insert into bdp_offline_task_version values(?,1,?,'qa','qa',0)",id,snapshot);
                if (store.snapshot(id,1).maxParallel()!=1) throw new AssertionError("fixture");
            }
            db.update(INSTANCE,1,1,0,"RUNNING",1);
            db.update("insert into bdp_offline_task_attempt values('synthetic',1,1,'qa',?,?,null,null)",NOW,NOW);
            for (int i=1;i<=n;i++) db.update(INSTANCE,i+1,1,i*3600000L,"QUEUED",0);
            db.update(INSTANCE,n+2,2,3600000L,"QUEUED",0);
            boolean ok=true;
            for (int round=1;round<=3;round++) {
                long at=NOW+3000L*round;
                tx.executeWithoutResult(s->ledger.claim("qa",2,at));
                var b=db.queryForObject("select state from bdp_offline_task_instance where task_id=2",String.class);
                int count=db.queryForObject("select count(*) from bdp_offline_task_attempt where instance_id=?",Integer.class,n+2);
                int active=db.queryForObject("select count(*) from bdp_offline_task_instance where state in "+RunStore.ACTIVE,Integer.class);
                int queued=db.queryForObject("select count(*) from bdp_offline_task_instance where task_id=1 and state='QUEUED'",Integer.class);
                System.out.printf("S2 A.queued=%d B.position=%d round=%d B=%s B.attempts=%d active=%d/2%n",
                    queued,n+1,round,b,count,active);
                ok &= queued==n && active==2 && count==1 && "DISPATCHED".equals(b);
            }
            return ok;
        }
    }
    public static void main(String[] args) throws Exception {
        Path migration=Path.of("platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql");
        var failed=new ArrayList<Integer>();
        for(int n : List.of(255,256,257)) if(!check(n,migration)) failed.add(n);
        if(!failed.isEmpty()) throw new AssertionError("S2 expected one B dispatch at all rounds, failed A backlog "+failed);
    }
}
