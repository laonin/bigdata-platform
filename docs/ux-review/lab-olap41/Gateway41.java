package com.bdp.offline;

import com.bdp.offline.engine.LeaderLease;
import com.bdp.common.exception.BdpException;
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
public class Gateway41 {
    private static final boolean STARROCKS = "starrocks".equals(System.getenv("engine"));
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

    Gateway41(AnnotationConfigApplicationContext c, BufferedReader input, String cluster) {
        this.input = input;
        db = c.getBean(JdbcTemplate.class);
        tasks = c.getBean(TaskService.class);
        runs = c.getBean(RunStore.class);
        var catalog = c.getBean(SourceCatalog.class);
        String engine = STARROCKS ? "starrocks" : "doris";
        catalog.setSources(Map.of(41L, List.of(new Tasks.Source(
            1L, engine + "41", STARROCKS ? "STARROCKS_SQL" : "DORIS_SQL", "olap41",
            engine + "-cluster-" + cluster))));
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

    // A real catalog and signed mTLS request. The fixture user has table access only.
    void restrictedPreflight() throws Exception {
        var draft = new Tasks.Draft("reader", 0, "lab41", "STARROCKS_SQL", 1L,
            "SELECT n FROM events41;", "0 0 0 * * *", "UTC", 5, 35, 1, 2, false, 1, true,
            Map.of(), "", "", List.of(), true);
        var task = tasks.save(0, new Tasks.Edit("reader", 0, draft));
        for (int i = 1; i <= 2; i++) {
            try {
                tasks.preflight(task.id(), task.revision());
                throw new AssertionError("unexpected verification success");
            } catch (BdpException e) {
                System.out.println("restricted preflight " + i + " http=" + e.getHttpStatus()
                    + " code=" + e.getErrorCode());
                check(e.getHttpStatus() == 403 && "CLUSTER_IDENTITY_UNAVAILABLE".equals(e.getErrorCode()),
                    "unexpected error");
            }
        }
        for (String table : List.of("version", "instance", "attempt")) {
            int count = db.queryForObject("SELECT COUNT(*) FROM bdp_offline_task_" + table, Integer.class);
            check(count == 0, table + " created after rejection");
        }
        System.out.println("restricted versions=0 instances=0 attempts=0");
    }

    void exercise(String name, String script) throws Exception {
        // Intentionally declare retry eligibility even for the duplicate-key canary.
        var draft = new Tasks.Draft(name, 0, "lab41", "DORIS_SQL", 1L, script, "0 0 0 * * *",
            "UTC", 5, 35, 1, 2, false, 1, true, Map.of(), "", "", List.of(), true);
        var task = tasks.save(0, new Tasks.Edit(name, 0, draft));
        tasks.preflight(task.id(), task.revision());
        var published = tasks.publish(task.id(), task.revision());
        check(published.publishedNo() == 1, "publish");
        System.out.println(name + " preflight OK published v1 task=" + task.id());
        check(db.update("update bdp_offline_task set next_fire=? where id=?",
            System.currentTimeMillis(), task.id()) == 1, "due");
        String previous = "";
        boolean first = true;
        boolean retried = false;
        long deadline = System.nanoTime() + 45_000_000_000L;
        while (System.nanoTime() < deadline) {
            master.tick();
            var list = runs.list(41, Long.MAX_VALUE).stream().filter(r -> r.taskId() == task.id()).toList();
            check(list.size() == 1, "one scheduled instance");
            var run = list.get(0);
            check(run.versionNo() == 1 && "CRON".equals(run.slot()), "formal version");
            String state = run.state().name();
            String key = state + "/" + run.attemptNo();
            if (!previous.equals(key)) {
                long epoch = db.queryForObject("select epoch from bdp_scheduler_leader_lock where id=1", Long.class);
                check(epoch > 0, "lease");
                System.out.println(name + " epoch=" + epoch + " instance=" + run.id() + " slot=" + run.slot()
                    + " " + key + " reason=" + run.reason());
                previous = key;
            }
            boolean terminal = Set.of("FAILED","SUCCESS","TIMEOUT","LOST","KILLED","SKIPPED").contains(state);
            if ((first && state.equals("RETRY_WAIT")) || terminal) {
                var attempts = db.queryForList("""
                    select attempt_no, dispatch_id, worker_id, summary, started_at, finished_at
                    from bdp_offline_task_attempt where instance_id=? order by attempt_no
                    """, run.id());
                check(attempts.size() == run.attemptNo(), "attempt count");
                var a = attempts.get(attempts.size()-1);
                check("doris41".equals(a.get("worker_id")) && a.get("finished_at") != null, "worker finish");
                var logs = runs.logs(41, run.id(), run.attemptNo(), 0);
                System.out.println(name + " " + a + " logs=" + logs);
                check(run.reason().equals(a.get("summary")), "summary mismatch");
                if (state.equals("RETRY_WAIT")) {
                    long ready = db.queryForObject("select ready_at from bdp_offline_task_instance where id=?",
                        Long.class, run.id());
                    check(run.attemptNo() == 1 && ready - run.updatedAt() == 2000, "retry timer");
                    retried = true;
                }
                if (first && name.equals("partial")) readback("partial-first");
                first = false;
                if (terminal) {
                    if (name.equals("success")) {
                        check(state.equals("SUCCESS") && run.attemptNo() == 1
                            && "affectedRows=2".equals(run.reason()), "success");
                        readback("success");
                    } else {
                        check(state.equals("FAILED"), "expected SQL failure");
                        if (run.attemptNo() == 1) {
                            Thread.sleep(2300);
                            master.tick();
                            check(runs.list(41, Long.MAX_VALUE).contains(run), "terminal changed");
                        }
                        readback(name + "-final");
                    }
                    boolean control = name.equals("control");
                    check(retried == control && run.attemptNo() == (control ? 2 : 1), "retry decision");
                    if (!name.equals("success")) {
                        String failure = "SQL_EXECUTION_FAILED";
                        String expected = control ? failure : "SQL_PARTIAL_EXECUTION:" + failure;
                        check(expected.equals(run.reason()), "failure reason");
                        var messages = logs.stream().map(RunStore.Log::message).toList();
                        check(messages.equals(control ? List.of(failure) : List.of(
                            "statement 1 affected " + (name.equals("partial") ? 1 : 0), failure)), "events");
                        if (control) {
                            long delay = (Long)a.get("started_at") - (Long)attempts.get(0).get("finished_at");
                            System.out.println("control retry delay ms=" + delay);
                            check(delay >= 2000 && failure.equals(attempts.get(0).get("summary"))
                                && !a.get("dispatch_id").equals(attempts.get(0).get("dispatch_id")), "retry");
                        }
                    }
                    return;
                }
            }
            Thread.sleep(300);
        }
        throw new AssertionError("tick deadline " + name);
    }

    public static void main(String[] args) throws Exception {
        check("1".equals(System.getenv("LAB41")) && Path.of("keys/client.crt").toFile().isFile(),
              "use run.sh");
        var input = new BufferedReader(new InputStreamReader(System.in));
        String id = input.readLine();
        check(id.matches("[0-9]+"), "FE identity");
        String prefix = "bdp.backfill.worker.";
        Map<String,Object> props = Map.of(
                prefix + "url", "https://127.0.0.1:34641",
                prefix + "shared-secret", input.readLine(),
                prefix + "ca-cert-path", "keys/worker-ca.crt",
                prefix + "client-cert-path", "keys/client.crt",
                prefix + "client-key-path", "keys/client.key");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lab41", props));
            context.registerBean("objectMapper", ObjectMapper.class, () -> new ObjectMapper());
            var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
            var jdbc = new JdbcTemplate(ds);
            jdbc.execute("create table bdp_environment(id bigint primary key, status varchar(12))");
            jdbc.update("insert into bdp_environment values (41,'ACTIVE')");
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
                public long environment() { return 41; }
                public String username() { return "lab41"; }
                public void require(String code) { throw new IllegalStateException(code); }
            });
            context.register(Transactions.class, OfflineWorkerConfiguration.class, LeaderLease.class,
                TaskStore.class, TaskGraph.class, TaskService.class, SourceCatalog.class, RunStore.class,
                BatchService.class, SlotPlanner.class, DispatchLedger.class, TableReadiness.class);
            context.refresh();
            var lab = new Gateway41(context, input, id);
            if (STARROCKS) {
                lab.restrictedPreflight();
                jdbc.execute("SHUTDOWN");
                System.out.println("H2 shutdown");
                return;
            }
            lab.exercise("success", "INSERT INTO events41 VALUES (1,14),(2,27); SELECT n FROM events41;");
            lab.exercise("partial", "INSERT INTO events41 VALUES (3,99); SELECT n FROM absent41;"
                + " INSERT INTO events41 VALUES (4,98);");
            lab.exercise("zero", "SELECT n FROM events41 WHERE id=0; SELECT n FROM absent41;");
            lab.exercise("control", "SELECT n FROM absent41;");
            check(jdbc.queryForObject("select count(*) from bdp_offline_task_attempt", Integer.class) == 5,
                "total attempts");
            for (String dispatch : jdbc.queryForList(
                    "SELECT dispatch_id FROM bdp_offline_task_attempt", String.class)) {
                System.out.println("LEDGER " + dispatch);
            }
            jdbc.execute("SHUTDOWN");
            System.out.println("H2 shutdown");
        }
    }
}
