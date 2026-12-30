package com.bdp.offline;

import com.bdp.offline.engine.LeaderLease;
import com.bdp.server.config.OfflineWorkerConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Isolated V6 scheduler exercise. No automatic timer and no fake WorkerGateway. */
public class Gateway44 {
    @Configuration(proxyBeanMethods=false)
    @EnableTransactionManagement(proxyTargetClass=true)
    static class Transactions {}

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private final BufferedReader input;
    private final JdbcTemplate db;
    private final TaskService tasks;
    private final RunStore runs;
    private final SchedulerMaster master;

    Gateway44(AnnotationConfigApplicationContext c, BufferedReader input, String cluster) {
        this.input = input;
        db = c.getBean(JdbcTemplate.class);
        tasks = c.getBean(TaskService.class);
        runs = c.getBean(RunStore.class);
        var catalog = c.getBean(SourceCatalog.class);
        catalog.setSources(Map.of(44L, List.of(new Tasks.Source(
            1L, "Hive44", "HIVE_SQL", "hs44", cluster))));
        var lease = c.getBean(LeaderLease.class);
        var batch = c.getBean(BatchService.class);
        var gateway = c.getBean(WorkerGateway.class);
        check(gateway == c.getBean("offlineWorkerGateway"), "gateway bean");
        check(AopUtils.isAopProxy(lease) && AopUtils.isAopProxy(tasks)
              && AopUtils.isAopProxy(batch), "transaction proxies");
        master = new SchedulerMaster(c.getBean(SlotPlanner.class), c.getBean(DispatchLedger.class),
            runs, catalog, gateway, lease, batch, c.getBean(TransactionTemplate.class), 1, false);
        System.out.println("V6 tx proxies active, offlineWorkerGateway, capacity 1");
    }

    void readback(String stage) throws IOException {
        System.out.println("READBACK " + stage);
        check("verified".equals(input.readLine()), "readback");
    }

    // Deliberately mark an append retryable. A second execution would be visible.
    void exercise(String name, String script, int timeout) throws Exception {
        var draft = new Tasks.Draft(name, 0, "lab44", "HIVE_SQL", 1L, script, "0 0 0 * * *",
            "UTC", 5, timeout, 1, 2, false, 1, true, Map.of(), "", "", List.of(), true);
        var task = tasks.save(0, new Tasks.Edit(name, 0, draft));
        tasks.preflight(task.id(), task.revision());
        var published = tasks.publish(task.id(), task.revision());
        check(published.publishedNo() == 1, "publish");
        System.out.println(name + " preflight OK v1 task=" + task.id() + " timeout=" + timeout);
        check(db.update("update bdp_offline_task set next_fire=? where id=?",
            System.currentTimeMillis(), task.id()) == 1, "due");

        String previous = "";
        boolean slow = name.equals("slow");
        boolean control = name.equals("control") || slow;
        boolean retried = false;
        long deadline = System.nanoTime() + (timeout + 40L) * 1_000_000_000L;
        while (System.nanoTime() < deadline) {
            master.tick();
            var list = runs.list(44, Long.MAX_VALUE).stream().filter(r -> r.taskId()==task.id()).toList();
            check(list.size() == 1, "one scheduled instance");
            var run = list.get(0);
            check(run.versionNo() == 1 && "CRON".equals(run.slot()), "formal version");
            String state = run.state().name();
            String key = state + "/" + run.attemptNo();
            if (!previous.equals(key)) {
                long epoch = db.queryForObject("select epoch from bdp_scheduler_leader_lock where id=1", Long.class);
                check(epoch > 0, "lease");
                System.out.println(name + " epoch=" + epoch + " instance=" + run.id() + " CRON "
                    + key + " reason=" + run.reason());
                previous = key;
            }
            boolean terminal = Set.of("FAILED","SUCCESS","TIMEOUT","LOST","KILLED","SKIPPED").contains(state);
            if ((!retried && state.equals("RETRY_WAIT")) || terminal) {
                var attempts = db.queryForList("""
                    select attempt_no,dispatch_id,worker_id,summary,started_at,finished_at
                    from bdp_offline_task_attempt where instance_id=? order by attempt_no
                    """, run.id());
                check(attempts.size() == run.attemptNo(), "attempt count");
                var a = attempts.get(attempts.size()-1);
                check("hs44".equals(a.get("worker_id")) && a.get("finished_at") != null, "worker finish");
                var lines = runs.logs(44,run.id(),run.attemptNo(),0).stream().map(RunStore.Log::message).toList();
                check(run.reason().equals(a.get("summary")), "summary mismatch");
                var evidence = Map.of("name",name, "no",run.attemptNo(), "dispatch",a.get("dispatch_id"),
                    "state",state,"reason",run.reason(),"logs",lines,"ms",(Long)a.get("finished_at")-(Long)a.get("started_at"));
                System.out.println("LEDGER " + new ObjectMapper().writeValueAsString(evidence));
                if (!terminal) {
                    long ready = db.queryForObject("select ready_at from bdp_offline_task_instance where id=?",
                        Long.class, run.id());
                    check(run.attemptNo()==1 && ready-run.updatedAt()==2000, "retry timer");
                    retried = true;
                    if (!control) readback(name+"-first");
                } else {
                    readback(name+"-first-terminal");
                    if (!control || !retried) {
                        // Keep ticking past the configured retry delay.
                        long until = System.nanoTime()+2_500_000_000L;
                        do {
                            Thread.sleep(350);
                            master.tick();
                            check(run.equals(runs.get(44,run.id())), "terminal changed");
                        } while (System.nanoTime()<until);
                        int count = db.queryForObject("select count(*) from bdp_offline_task_attempt where instance_id=?",
                            Integer.class,run.id());
                        check(count==1 && !retried, "unexpected replay");
                        System.out.println(name+" past retry delay, attempts="+count);
                    }
                    readback(name+"-final");
                    String fail = "SQL_EXECUTION_FAILED";
                    if (slow && !retried) {
                        check("TIMEOUT".equals(state) && "SQL_CANCEL_UNCONFIRMED".equals(run.reason())
                            && lines.contains("SQL_CANCEL_UNCONFIRMED"), "missing timeout retry");
                    } else if (control) {
                        check(retried && attempts.size()==2, "single-statement retry");
                        long delay = (Long)a.get("started_at") - (Long)attempts.get(0).get("finished_at");
                        check(delay>=2000 && !a.get("dispatch_id").equals(attempts.get(0).get("dispatch_id")),
                              "new dispatch with backoff");
                        if (slow) {
                            check("TIMEOUT".equals(state) && "TIMEOUT".equals(attempts.get(0).get("summary"))
                                && ("TIMEOUT".equals(run.reason()) || "SQL_CANCEL_UNCONFIRMED".equals(run.reason())),
                                "single timeout");
                        } else {
                            check("FAILED".equals(state) && fail.equals(run.reason())
                                && fail.equals(attempts.get(0).get("summary"))
                                && lines.equals(List.of(fail)), "single failure");
                        }
                        System.out.println(name+" retry delay ms="+delay);
                    } else if (name.equals("success")) {
                        check(state.equals("SUCCESS") && "affectedRows=0".equals(run.reason()), "HS2 success");
                        check(lines.equals(List.of("statement 1 affected 0","statement 2 affected 0",
                            "statement 3 affected 0")), "successful DDL/DML/SELECT");
                    } else {
                        check(lines.get(0).equals("statement 1 affected 0"), "completed first statement");
                        if (name.equals("partial")) {
                            check("FAILED".equals(state) && ("SQL_PARTIAL_EXECUTION:"+fail).equals(run.reason())
                                  && lines.equals(List.of("statement 1 affected 0",fail)), "ordinary partial failure");
                        } else {
                            boolean uncertain = lines.contains("SQL_CANCEL_UNCONFIRMED");
                            boolean confirmed = lines.equals(List.of("statement 1 affected 0",
                                "QUERY_CANCELLED","SQL_CANCEL_CONFIRMED"));
                            check("TIMEOUT".equals(state) && (uncertain || confirmed), "timeout evidence");
                            check(("SQL_PARTIAL_EXECUTION:"+(uncertain?"SQL_CANCEL_UNCONFIRMED":"TIMEOUT"))
                                  .equals(run.reason()), "timeout reason");
                        }
                    }
                    return;
                }
            }
            Thread.sleep(300);
        }
        throw new AssertionError("tick deadline "+name);
    }

    public static void main(String[] args) throws Exception {
        check("1".equals(System.getenv("LAB44")) && Path.of("keys/client.crt").toFile().isFile(),
              "use run.sh");
        var input = new BufferedReader(new InputStreamReader(System.in));
        String id = input.readLine();
        check(UUID.fromString(id).toString().equals(id), "lab source");
        String prefix = "bdp.backfill.worker.";
        Map<String,Object> props = Map.of(
                prefix + "url", "https://127.0.0.1:18444",
                prefix + "shared-secret", input.readLine(),
                prefix + "ca-cert-path", "keys/worker-ca.crt",
                prefix + "client-cert-path", "keys/client.crt",
                prefix + "client-key-path", "keys/client.key");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lab44", props));
            context.registerBean("objectMapper", ObjectMapper.class, () -> new ObjectMapper());
            var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "lab44", UUID.randomUUID().toString());
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("create table bdp_environment(id bigint primary key, status varchar(12))");
            jdbc.update("insert into bdp_environment values (44,'ACTIVE')");
            // V3 prerequisite for TableReadiness. No external watermarks are configured.
            jdbc.execute("""
                create table bdp_system_state(state_key varchar(64) primary key,
                  state_value varchar(256) not null, detail_json text,
                  updated_at timestamp not null default current_timestamp)
                """);
            new ResourceDatabasePopulator(false, false, "UTF-8",
                new FileSystemResource(System.getenv("V6"))).execute(ds);
            var tx = new DataSourceTransactionManager(ds);
            context.registerBean(JdbcTemplate.class, () -> jdbc);
            context.registerBean(DataSourceTransactionManager.class, () -> tx);
            context.registerBean(TransactionTemplate.class, () -> new TransactionTemplate(tx));
            context.registerBean(OfflineAccess.class, () -> new OfflineAccess() {
                public long environment() { return 44; }
                public String username() { return "lab44"; }
                public void require(String code) { throw new IllegalStateException(code); }
            });
            context.register(Transactions.class, OfflineWorkerConfiguration.class, LeaderLease.class,
                TaskStore.class, TaskGraph.class, TaskService.class, SourceCatalog.class, RunStore.class,
                BatchService.class, SlotPlanner.class, DispatchLedger.class, TableReadiness.class);
            context.refresh();
            var lab = new Gateway44(context, input, id);
            lab.exercise("success", "CREATE TABLE events44 (id INT, n INT) STORED AS PARQUET;"
                + " INSERT INTO events44 VALUES (1,14),(2,27); SELECT sum(n) FROM events44;", 60);
            lab.exercise("partial", "INSERT INTO events44 VALUES (3,99); SELECT n FROM absent44;"
                + " INSERT INTO events44 VALUES (30,98);", 40);
            lab.exercise("control", "SELECT n FROM absent44;", 40);
            String slow = "SELECT sum(length(sha2(cast(id AS STRING),256))) FROM range(0,12000000,1,8);";
            lab.exercise("timed", "INSERT INTO events44 VALUES (4,77);" + slow
                + " INSERT INTO events44 VALUES (40,76);", 5);
            lab.exercise("slow", slow, 5);
            int total = jdbc.queryForObject("select count(*) from bdp_offline_task_attempt", Integer.class);
            check(total==6 || total==7, "total attempts");
            check(jdbc.queryForObject("select count(*) from bdp_offline_task_instance",Integer.class)==5,
                  "total CRON instances");
            jdbc.execute("SHUTDOWN");
            System.out.println("H2 shutdown");
        }
    }
}
