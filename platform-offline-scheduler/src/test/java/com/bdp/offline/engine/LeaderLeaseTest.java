package com.bdp.offline.engine;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** 使用真實 V6 建表。兩個節點透過不同 JDBC 連線競爭，過期由測試庫精確控制，不倚賴休眠。 */
class LeaderLeaseTest {
    @Test
    void isolatedH2Competition() throws Exception {
        exercise(new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", ""));
    }

    /** 僅在指定本機隔離埠後執行；所有識別符由測試產生，不接受外部庫名。 */
    @TestFactory
    Stream<DynamicTest> mysqlCompetition() {
        String port = System.getenv("BDP_OFFLINE_TEST_PORT");
        if (port == null) return Stream.empty();
        return Stream.of(DynamicTest.dynamicTest("MySQL 租約競爭、續租及過期接管", () -> {
            String schema = "bdp_lease_" + UUID.randomUUID().toString().replace("-", "");
            String url = "jdbc:mysql://127.0.0.1:" + Integer.parseInt(port) + "/";
            String user = System.getenv("BDP_OFFLINE_TEST_USER");
            String secret = System.getenv("BDP_OFFLINE_TEST_PASSWORD");
            JdbcTemplate master = new JdbcTemplate(new DriverManagerDataSource(url, user, secret));
            master.execute("create database " + schema + " character set utf8mb4");
            try {
                exercise(new DriverManagerDataSource(url + schema, user, secret));
            } finally {
                master.execute("drop database " + schema);
            }
        }));
    }

    private static void exercise(DataSource source) throws Exception {
        Path root = Files.isDirectory(Path.of("platform-server")) ? Path.of(".") : Path.of("..");
        var migration = new FileSystemResource(root.resolve(
                "platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql"));
        new ResourceDatabasePopulator(false, false, "UTF-8", migration).execute(source);
        var db = new JdbcTemplate(source);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var first = new LeaderLease(db, 30);
        var second = new LeaderLease(db, 30);
        assertThrows(IllegalStateException.class, () -> first.require(1));
        var pool = Executors.newFixedThreadPool(2);
        try {
            var barrier = new CyclicBarrier(2);
            var a = pool.submit(() -> acquire(first, tx, barrier));
            var b = pool.submit(() -> acquire(second, tx, barrier));
            var left = a.get(15, TimeUnit.SECONDS);
            var right = b.get(15, TimeUnit.SECONDS);
            assertNotEquals(left.isPresent(), right.isPresent());
            var winner = left.isPresent() ? first : second;
            var standby = left.isPresent() ? second : first;
            long initial = left.isPresent() ? left.getAsLong() : right.getAsLong();
            assertEquals(1, initial);
            assertEquals(OptionalLong.of(initial), tx.execute(status -> winner.tryAcquire()));
            assertEquals(OptionalLong.empty(), tx.execute(status -> standby.tryAcquire()));
            tx.executeWithoutResult(status -> winner.require(initial));
            assertStale(standby, initial, tx, db);

            expire(db);
            assertStale(winner, initial, tx, db);
            assertEquals(OptionalLong.of(initial + 1), tx.execute(status -> standby.tryAcquire()));
            assertStale(winner, initial, tx, db);
            assertStale(winner, initial + 1, tx, db);
            tx.executeWithoutResult(status -> standby.require(initial + 1));

            expire(db);
            assertEquals(OptionalLong.of(initial + 2), tx.execute(status -> standby.tryAcquire()));
            assertStale(standby, initial + 1, tx, db);
            tx.executeWithoutResult(status -> standby.require(initial + 2));
        } finally {
            pool.shutdownNow();
        }
    }

    private static OptionalLong acquire(LeaderLease lease, TransactionTemplate tx, CyclicBarrier barrier)
            throws Exception {
        barrier.await(10, TimeUnit.SECONDS);
        return tx.execute(status -> lease.tryAcquire());
    }

    private static void expire(JdbcTemplate db) {
        assertEquals(1, db.update("""
                UPDATE bdp_scheduler_leader_lock SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP(3))
                WHERE id=1
                """));
    }

    private static void assertStale(LeaderLease stale, long epoch, TransactionTemplate tx, JdbcTemplate db) {
        BdpException denied = assertThrows(BdpException.class, () -> tx.executeWithoutResult(status -> {
            db.update("INSERT INTO bdp_scheduler_worker(worker_id,heartbeat,capacity) VALUES ('rollback',0,1)");
            stale.require(epoch);
        }));
        assertEquals("STALE_LEADER", denied.getErrorCode());
        assertEquals(409, denied.getHttpStatus());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM bdp_scheduler_worker", Integer.class));
    }
}
