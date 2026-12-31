package com.bdp.offline;

import com.bdp.common.exception.BdpException;
import com.bdp.offline.lineage.Dag;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static com.bdp.offline.Tasks.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * End-to-end backend tests for Gap #52:
 * 1) Decoupled save & publish: 503 WORKER_UNAVAILABLE during preflight preserves draft revision so direct retry publishes without re-saving.
 * 2) Idempotent publish & deterministic reconciliation after lost response / server restart (zero duplicate published versions).
 * 3) SSRF-hardened QualityAlertDispatcher external webhook delivery, audit persistence, outage handling, and recovery redelivery.
 */
class PublishReconcileAndQualityWebhookTest {

    private DriverManagerDataSource ds;
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private TaskStore store;
    private SourceCatalog sources;
    private TaskGraph graph;
    private OfflineAccess actor;
    private TaskService service;
    private TaskController controller;
    private WorkerGateway gateway;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setup() {
        ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.execute("create table bdp_environment(id bigint primary key,status varchar(12))");
        db.update("insert into bdp_environment values(1,'ACTIVE')");
        db.execute("""
                create table bdp_audit_log (
                    id bigint auto_increment primary key,
                    request_id varchar(64) not null,
                    environment_code varchar(64),
                    actor_username varchar(64) not null,
                    actor_role varchar(32),
                    action varchar(64) not null,
                    resource_type varchar(64) not null,
                    resource_id varchar(128),
                    outcome varchar(32) not null,
                    changed_fields_json text,
                    client_ip varchar(64),
                    detail_message varchar(1024),
                    created_at timestamp not null default current_timestamp
                )
                """);
        var v6 = new org.springframework.core.io.FileSystemResource(
                "../platform-server/src/main/resources/db/migration/V6__offline_scheduler.sql");
        var v7 = new org.springframework.core.io.FileSystemResource(
                "../platform-server/src/main/resources/db/migration/V7__offline_dependency_versions.sql");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(v6, v7).execute(ds);

        actor = mock(OfflineAccess.class);
        when(actor.environment()).thenReturn(1L);
        when(actor.username()).thenReturn("qa_operator");

        gateway = mock(WorkerGateway.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<WorkerGateway> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(gateway);

        store = new TaskStore(db, mapper);
        sources = new SourceCatalog(db, provider);
        sources.setSources(Map.of(1L, List.of(new Source(3, "Doris", "DORIS_SQL", "dw", "test"))));
        graph = new TaskGraph(db, sources);
        service = new TaskService(store, graph, sources, actor, false);
        controller = new TaskController(service, store, actor, sources, graph);
    }

    @AfterEach
    void tearDown() {
        if (db != null) db.execute("SHUTDOWN");
    }

    private Draft sampleDraft(String sql, QualityRule rule) {
        return new Draft("QualityTask", 0, "qa_operator", "DORIS_SQL", 3L, sql,
                "0 0 * * * *", "UTC", 5, 60, 0, 5, false, 1, true,
                Map.of(), "", "", List.of(), true, rule);
    }

    @Test
    void publish503LeavesDraftIntactForDirectRetryWithoutResavingAndIdempotentReconcilePreventsDuplicates() {
        Task created = tx.execute(s -> service.save(0, new Edit("task_decoupled", 0, sampleDraft("SELECT 1", QualityRule.AFFECTED_BLOCK))));
        assertEquals(1L, created.revision());
        assertEquals(0, created.publishedNo());

        String requestId = UUID.randomUUID().toString();
        AtomicInteger probeCalls = new AtomicInteger();
        when(gateway.call(any())).thenAnswer(inv -> {
            if (probeCalls.incrementAndGet() == 1) {
                throw new BdpException("WORKER_UNAVAILABLE", "執行節點無法提供服務", 503);
            }
            return mapper.createObjectNode().put("status", "SUCCESS");
        });

        // 1. First publish fails with 503 WORKER_UNAVAILABLE during preflight
        BdpException firstErr = assertThrows(BdpException.class,
                () -> controller.publish(created.id(), created.revision(), requestId, null));
        assertEquals(503, firstErr.getHttpStatus());
        assertEquals("WORKER_UNAVAILABLE", firstErr.getErrorCode());

        // Saved draft revision 1 must remain completely intact (NOT mutated, NOT published)
        Task afterFailure = store.task(1L, created.id());
        assertEquals(1L, afterFailure.revision());
        assertEquals(0, afterFailure.publishedNo());
        assertEquals("DRAFT", afterFailure.state());
        assertTrue(store.versions(1L, created.id()).isEmpty());

        // 2. Reconcile before retry confirms NOT_PUBLISHED -> safe to retry directly without re-saving
        var beforeRetry = service.reconcilePublish(created.id(), 1L, requestId);
        assertEquals("NOT_PUBLISHED", beforeRetry.status());
        assertNull(beforeRetry.publishedVersion());

        // 3. Direct Retry Publish with SAME revision=1 & SAME requestId succeeds WITHOUT re-saving (no PUT!)
        var publishedResp = controller.publish(created.id(), 1L, requestId, null);
        Task published = (Task) publishedResp.getData();
        assertEquals(1, published.publishedNo());
        assertEquals(2L, published.revision());
        assertEquals("ACTIVE", published.state());
        assertEquals(1, store.versions(1L, created.id()).size());

        // 4. Duplicate retry (simulating lost HTTP response after commit) returns existing v1 with ZERO duplicate versions!
        var idempotentRetry = controller.publish(created.id(), 1L, requestId, null);
        Task retriedTask = (Task) idempotentRetry.getData();
        assertEquals(1, retriedTask.publishedNo());
        assertEquals(1, store.versions(1L, created.id()).size());
        assertEquals(2, probeCalls.get(), "Idempotent hit must not even re-probe the worker");

        // 5. Reusing same requestId for a different revision is rejected with 409 PUBLISH_REQUEST_CONFLICT
        BdpException keyConflict = assertThrows(BdpException.class,
                () -> service.findPublished(created.id(), 2L, requestId));
        assertEquals(409, keyConflict.getHttpStatus());
        assertEquals("PUBLISH_REQUEST_CONFLICT", keyConflict.getErrorCode());

        // 6. Cross-restart cryptographic reconcile (fresh TaskService with empty receipt cache!)
        TaskService restartedService = new TaskService(store, graph, sources, actor, false);
        var reconciledAfterRestart = restartedService.reconcilePublish(created.id(), 1L, UUID.randomUUID().toString());
        assertEquals("PUBLISHED", reconciledAfterRestart.status());
        assertEquals(1, reconciledAfterRestart.publishedVersion());
        assertEquals(1, store.versions(1L, created.id()).size());
    }

    @Test
    void qualityAlertWebhookEnforcesSsrfDeliversSignedAlertAndRecoversAfterOutage() throws Exception {
        // 1. SSRF protections: block cloud metadata, plaintext non-loopback, and loopback when allowLoopback=false
        assertEquals("ALERT_WEBHOOK_SSRF_BLOCKED", assertThrows(BdpException.class,
                () -> QualityAlertDispatcher.validateEndpoint("https://169.254.169.254/latest/meta-data", true)).getErrorCode());
        assertEquals("INVALID_ALERT_WEBHOOK", assertThrows(BdpException.class,
                () -> QualityAlertDispatcher.validateEndpoint("http://example.com/hook", false)).getErrorCode());
        assertEquals("INVALID_ALERT_WEBHOOK", assertThrows(BdpException.class,
                () -> QualityAlertDispatcher.validateEndpoint("http://127.0.0.1:18080/hook", false)).getErrorCode());
        assertEquals("ALERT_WEBHOOK_SSRF_BLOCKED", assertThrows(BdpException.class,
                () -> QualityAlertDispatcher.validateEndpoint("https://127.0.0.1:18080/hook", false)).getErrorCode());

        // Disabled by default when webhook URL is empty
        QualityAlertDispatcher disabled = new QualityAlertDispatcher(db, mapper, "", false, "", 2000, 1, 5L);
        assertFalse(disabled.isEnabled());

        // 2. Start ephemeral loopback HTTP receiver on port 0
        List<String> receivedBodies = Collections.synchronizedList(new ArrayList<>());
        List<String> receivedSignatures = Collections.synchronizedList(new ArrayList<>());
        List<String> receivedKeys = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger failCount = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/quality-hook", exchange -> {
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            if (failCount.get() > 0) {
                failCount.decrementAndGet();
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
                return;
            }
            receivedBodies.add(new String(bytes, StandardCharsets.UTF_8));
            receivedSignatures.add(exchange.getRequestHeaders().getFirst("X-BDP-Alert-Signature"));
            receivedKeys.add(exchange.getRequestHeaders().getFirst("X-BDP-Alert-Key"));
            byte[] ok = "{\"accepted\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, ok.length);
            exchange.getResponseBody().write(ok);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/quality-hook";
            String secret = "webhook-test-secret-r229";
            QualityAlertDispatcher dispatcher = new QualityAlertDispatcher(db, mapper, url, true, secret, 2000, 1, 10L);
            assertTrue(dispatcher.isEnabled());

            // Wire into DispatchLedger & run a real quality-blocked task completion
            RunStore runs = new RunStore(store);
            BatchService batches = new BatchService(store, actor, false);
            DispatchLedger ledger = new DispatchLedger(runs, batches);
            ledger.attachQualityAlerts(dispatcher);
            SlotPlanner planner = new SlotPlanner(runs, batches);

            Task upstream = tx.execute(s -> {
                Task t = service.save(0, new Edit("q_src", 0, sampleDraft("INSERT INTO t SELECT 1 WHERE 1=0", QualityRule.AFFECTED_BLOCK)));
                return service.publish(t.id(), t.revision());
            });
            long now = 3_600_000L;
            db.update("update bdp_offline_task set next_fire=?", now);
            tx.executeWithoutResult(s -> {
                planner.materialize(now);
                planner.release(now);
                ledger.claim("worker-loopback", 2, now);
            });
            var attempt = ledger.outstanding().get(0);

            // Simulate receiver completely down during initial delivery (2 failures > maxRetries=1) -> FAILED recorded in bdp_audit_log
            failCount.set(2);
            var reply = mapper.createObjectNode()
                    .put("status", "SUCCESS")
                    .put("workerId", attempt.worker())
                    .put("dispatchId", attempt.dispatchId())
                    .put("affectedRows", 0);
            reply.putObject("stats").put("version", 1).put("resultSet", "NONE").put("affectedRows", 0);

            tx.executeWithoutResult(s -> ledger.accept(attempt, reply, now + 10));

            String alertKey = QualityAlertDispatcher.alertKey(attempt.run());
            var failedRec = dispatcher.latestDelivery(alertKey).orElseThrow();
            assertEquals("FAILED", failedRec.status());
            assertEquals(503, failedRec.httpStatus());
            assertEquals(2, failedRec.attempts());
            assertEquals(0, receivedBodies.size());
            assertEquals(1, db.queryForObject(
                    "select count(*) from bdp_audit_log where action='OFFLINE_QUALITY_ALERT_DELIVERY' and outcome='FAILED'",
                    Integer.class));

            // 3. Receiver recovers (failCount == 0) -> redeliver delivers signed payload and persists SUCCESS!
            var recovered = dispatcher.redeliver(alertKey);
            assertNotNull(recovered);
            assertEquals("SUCCESS", recovered.status());
            assertEquals(200, recovered.httpStatus());
            assertEquals(1, receivedBodies.size());
            assertEquals(alertKey, receivedKeys.get(0));

            String body = receivedBodies.get(0);
            String expectedSig = "sha256=" + QualityAlertDispatcher.hmacSha256(secret, body.getBytes(StandardCharsets.UTF_8));
            assertEquals(expectedSig, receivedSignatures.get(0));

            JsonNode alertJson = mapper.readTree(body);
            assertEquals("OFFLINE_QUALITY_ALERT", alertJson.path("eventType").asText());
            assertEquals("AFFECTED_BLOCK", alertJson.path("rule").asText());
            assertEquals("ZERO", alertJson.path("outcome").asText());
            assertTrue(alertJson.path("blocked").asBoolean());
            assertEquals(upstream.id(), alertJson.path("taskId").asLong());

            assertEquals(1, db.queryForObject(
                    "select count(*) from bdp_audit_log where action='OFFLINE_QUALITY_ALERT_DELIVERY' and outcome='SUCCESS'",
                    Integer.class));
        } finally {
            server.stop(0);
        }
    }
}
