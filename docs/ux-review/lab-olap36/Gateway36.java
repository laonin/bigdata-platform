import com.bdp.offline.WorkerGateway;
import com.bdp.server.config.OfflineWorkerConfiguration;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Real configuration bean with one lab-only endpoint. All dispatches use the product gateway. */
public final class Gateway36 {
    private final WorkerGateway gateway;
    private final Map<String,Object> source;
    private static final String WORKER = "doris36";

    private Gateway36(WorkerGateway gateway, String id) {
        this.gateway = gateway;
        source = Map.of("environmentId", 36, "datasourceId", 1, "database", "olap36",
                        "physicalClusterId", "doris-cluster-" + id);
    }

    private static void check(boolean condition, String step) {
        if (!condition) throw new IllegalStateException(step);
    }

    private JsonNode call(String action, Map<String,Object> fields) {
        var body = new HashMap<>(fields);
        body.put("action", action);
        body.put("workerId", WORKER);
        JsonNode result = gateway.call(body);
        if (!action.equals("probe")) {
            check(WORKER.equals(result.path("workerId").asText()) && result.path("capacity").asInt() == 1,
                  "wrong worker");
        }
        return result;
    }

    private void probe() {
        var response = call("probe", Map.of("type", "DORIS_SQL", "datasource", source));
        check("SUCCESS".equals(response.path("status").asText()), "probe");
        System.out.println("probe SUCCESS");
    }

    private JsonNode submit(String id, String script) {
        return call("submit", Map.of("type", "DORIS_SQL", "datasource", source, "dispatchId", id,
                                     "timeoutSeconds", 35, "script", script));
    }

    private JsonNode await(String id, String expected) throws InterruptedException {
        long until = System.nanoTime() + 40_000_000_000L;
        while (System.nanoTime() < until) {
            var result = call("status", Map.of("dispatchId", id));
            String status = result.path("status").asText();
            if (status.equals("RUNNING") || status.equals("CANCEL_REQUESTED")) {
                Thread.sleep(200);
                continue;
            }
            System.out.printf("status %s %s affected=%d logs=%d%n", id, status,
                    result.path("affectedRows").asInt(-1), result.path("logs").size());
            check(expected.equals(status), "unexpected terminal status");
            return result;
        }
        throw new IllegalStateException("status deadline");
    }

    private void exercise(BufferedReader input) throws Exception {
        call("heartbeat", Map.of());
        System.out.println("heartbeat doris36 capacity=1");
        probe();
        String sql = "INSERT INTO events36 VALUES (1,14),(2,22); SELECT SUM(n) FROM events36;";
        check("RUNNING".equals(submit("write36", sql).path("status").asText()), "submit write");
        System.out.println("submit write36 RUNNING");
        var done = await("write36", "SUCCESS");
        check(done.path("affectedRows").asInt(-1) == 2 && done.path("logs").size() == 2,
              "write result");
        var page = call("status", Map.of("dispatchId", "write36", "after", 1));
        check(page.path("logs").size() == 1 && page.at("/logs/0/seq").asInt() == 2
                && !page.path("hasMore").asBoolean(), "log cursor");
        check("SUCCESS".equals(submit("write36", sql).path("status").asText()), "replay");
        System.out.println("after=1 seq=2 replay=SUCCESS");
        System.out.println("READBACK");
        check("verified".equals(input.readLine()), "independent readback");

        var ordinary = submit("missing39", "SELECT n FROM absent39; INSERT INTO events36 VALUES (4,98);");
        check("RUNNING".equals(ordinary.path("status").asText()), "submit missing table");
        var failed = await("missing39", "FAILED");
        boolean ordinaryOk = classified(failed, "SQL_EXECUTION_FAILED", "SQL_EXECUTION_FAILED");
        System.out.println("ordinary classification " + (ordinaryOk ? "PASS" : "FAIL"));

        var pending = submit("pause36", "SELECT SLEEP(8) AS pause36 FROM events36 LIMIT 1; "
                + "INSERT INTO events36 VALUES (3,99);");
        check("RUNNING".equals(pending.path("status").asText()), "submit pause");
        System.out.println("OBSERVE");
        check("active".equals(input.readLine()), "no live FE query");
        var ack = call("cancel", Map.of("dispatchId", "pause36"));
        check("CANCEL_REQUESTED".equals(ack.path("status").asText()), "cancel");
        System.out.println("cancel pause36 CANCEL_REQUESTED");
        var killed = await("pause36", "KILLED");
        boolean cancelOk = classified(killed, "KILLED", "QUERY_CANCELLED", "SQL_CANCEL_CONFIRMED");
        System.out.println("cancel classification " + (cancelOk ? "PASS" : "FAIL"));
        probe();
        // Let the observer finish audit, readback and cleanup before failing the lab.
        System.out.println(ordinaryOk && cancelOk ? "R39_PASS" : "R39_FAIL");
    }

    private static boolean classified(JsonNode result, String code, String... expected) {
        var messages = result.path("logs");
        String error = result.path("errorCode").asText("");
        System.out.println("errorCode=" + error);
        for (var item : messages) {
            String message = item.path("message").asText();
            System.out.println("worker log " + item.path("seq").asInt() + "="
                    + (message.matches("[A-Z_]{1,64}") ? message : "[unexpected]"));
        }
        if (!code.equals(error) || result.path("affectedRows").asInt(-1) != 0
                || messages.size() != expected.length || result.path("hasMore").asBoolean(true)) return false;
        for (int i = 0; i < expected.length; i++) {
            if (messages.get(i).path("seq").asInt() != i + 1
                    || !expected[i].equals(messages.get(i).path("message").asText())) return false;
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        check("1".equals(System.getenv("LAB36")) && Path.of("keys/client.crt").toFile().isFile(),
              "use run.sh");
        var input = new BufferedReader(new InputStreamReader(System.in));
        String id = input.readLine();
        check(id.matches("[0-9]+"), "FE identity");
        String prefix = "bdp.backfill.worker.";
        Map<String,Object> props = Map.of(
                prefix + "url", "https://127.0.0.1:34636",
                prefix + "shared-secret", input.readLine(),
                prefix + "ca-cert-path", "keys/worker-ca.crt",
                prefix + "client-cert-path", "keys/client.crt",
                prefix + "client-key-path", "keys/client.key");
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("lab36", props));
            context.registerBean("objectMapper", ObjectMapper.class, () -> new ObjectMapper());
            context.register(OfflineWorkerConfiguration.class);
            context.refresh();
            WorkerGateway gateway = context.getBean("offlineWorkerGateway", WorkerGateway.class);
            System.out.println("Spring OfflineWorkerConfiguration.offlineWorkerGateway ready");
            new Gateway36(gateway, id).exercise(input);
        }
    }
}
