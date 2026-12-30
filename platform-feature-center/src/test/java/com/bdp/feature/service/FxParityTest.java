package com.bdp.feature.service;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.script.GroovySandboxEngine;
import com.bdp.flink.script.UnifiedEventRow;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.dto.FeatureVerifyRequest;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.service.FeatureScriptGeneratorService.GeneratedFeatureBundle;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.DriverManager;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FxParityTest {
    private static final String PYTHON = System.getProperty("os.name").startsWith("Windows") ? "python" : "python3";
    private static final long T0 = 1700000000000L;
    private final ObjectMapper mapper = new ObjectMapper();
    private final BdpFeatureMetaEntity feature = new BdpFeatureMetaEntity();
    private final FeatureStorageAccessor storage = mock(FeatureStorageAccessor.class);
    private final OfflineDatasourceResolver resolver = mock(OfflineDatasourceResolver.class);
    private final BdpFeatureMetaRepository features = mock(BdpFeatureMetaRepository.class);
    private final DatasourceService catalog = mock(DatasourceService.class);
    private final FeatureInspectionService inspection = new FeatureInspectionService(features, null, catalog,
            storage, mapper, mock(FeatureEnvironmentSupport.class), resolver, null, null);

    private GeneratedFeatureBundle generate(String metric, String window, List<String> dims) throws Exception {
        var metadata = new CrossSourceMetadataContext();
        var kafka = new CrossSourceMetadataContext.KafkaSourceSchema();
        kafka.setDatasourceId(1L);
        kafka.setDatasourceCode("orders");
        kafka.setCandidateDimensions(List.of("user_id", "currency"));
        metadata.setKafkaSources(List.of(kafka));
        var history = new CrossSourceMetadataContext.DorisTableSchema();
        history.setDatasourceId(2L);
        history.setDatabase("lab");
        history.setTableName("dwd_orders");
        metadata.setDorisSources(List.of(history));
        var fx = new CrossSourceMetadataContext.HBaseLookupSchema();
        fx.setDatasourceId(3L);
        fx.setDatasourceCode("rates");
        fx.setTableName("rates");
        fx.setQualifiers(List.of("usd_rate"));
        metadata.setHbaseLookups(List.of(fx));

        var req = new FeatureDraftRequest();
        req.setSourceTable("orders");
        req.setDatasourceId(1L);
        req.setDimensions(dims);
        req.setLookupDatasourceIds(List.of(3L));
        req.setMetricType(metric);
        req.setWindowType(window);
        if (!window.equals("LIFETIME")) req.setWindowSizeSeconds(3600L);
        req.setAmountField("amount");
        req.setStorageType("HBASE");
        req.setTargetTable("metrics");
        req.setSinkDatasourceId(4L);
        var bundle = new FeatureScriptGeneratorService().generate(req, metadata);
        feature.setEnvironmentId(5L);
        feature.setSinkDatasourceId(4L);
        feature.setCoreLogicSummary(mapper.writeValueAsString(bundle.summary()));
        feature.setDimensionsJson(mapper.writeValueAsString(dims));
        feature.setMetricType(metric);
        feature.setWindowType(window);
        feature.setWindowSizeSeconds(bundle.windowSizeSeconds());
        when(resolver.resolve(feature)).thenReturn(new ResolvedStorageSpecDto(2L, "history", "DORIS",
                "lab", "DORIS", 1, "dwd_orders", Map.of("database", "lab"), Map.of()));
        return bundle;
    }

    private String inspect(GeneratedFeatureBundle b) {
        return inspection.buildIndependentOfflineRecalcSql(feature, b.summary().getDimensions(), "lab", T0);
    }

    private String python(GeneratedFeatureBundle b, String body) throws Exception {
        var pb = new ProcessBuilder(PYTHON, "-I", "-B", "-X", "utf8", "-").redirectErrorStream(true);
        pb.environment().keySet().removeIf(k -> !Set.of("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP")
                .contains(k.toUpperCase(Locale.ROOT)));
        var child = pb.start();
        try (var in = child.getOutputStream()) {
            in.write((b.pythonScript() + "\nt0=" + T0 + "\n" + body).getBytes(UTF_8));
        }
        String text = new String(child.getInputStream().readAllBytes(), UTF_8).strip();
        assertEquals(0, child.waitFor(), text);
        return text;
    }

    private String preview(GeneratedFeatureBundle b) throws Exception {
        return python(b, "print(execute_and_write_target(None, t0, dry_run=True)['sql'])");
    }

    private record Result(String key, BigDecimal amount, List<String> row) {}

    private Result query(String sql, String rates, String... currencies) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL"); var stmt = db.createStatement()) {
            stmt.execute("CREATE DOMAIN IF NOT EXISTS STRING AS VARCHAR");
            stmt.execute("CREATE SCHEMA lab");
            stmt.execute("CREATE TABLE lab.dwd_orders(user_id varchar, currency varchar, amount decimal(38,8), event_time bigint)");
            stmt.execute("CREATE TABLE lab.rates(currency varchar, usd_rate decimal(38,8))");
            stmt.execute("INSERT INTO lab.rates VALUES " + rates);
            try (var insert = db.prepareStatement("INSERT INTO lab.dwd_orders VALUES ('A', ?, 12.50, 1699999999999)")) {
                for (String c : currencies) {
                    insert.setString(1, c);
                    insert.executeUpdate();
                }
            }
            try (var rs = stmt.executeQuery(sql)) {
                if (!rs.next()) return null;
                List<String> row = new ArrayList<>();
                for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) row.add(rs.getString(i));
                var result = new Result(rs.getString("composite_key"),
                        rs.getBigDecimal(sql.contains(" AS base_val") ? "base_val" : "expected_val"), row);
                assertFalse(rs.next(), "Unexpected extra group");
                return result;
            }
        }
    }

    @Test void streamingTrimsBeforeLookupAndCountsEventsRatherThanAmounts() throws Exception {
        for (String metric : List.of("COUNT", "SUM")) {
            var b = generate(metric, "LIFETIME", List.of("user_id"));
            var event = new UnifiedEvent();
            event.setTableName("orders");
            try (var script = new GroovySandboxEngine().compile(b.summary().getFeatureCode(), 1, b.groovyScript())) {
                for (String currency : List.of(" eur ", "\t", "USD ", "AUD")) {
                    event.setFields(Map.of("currency", currency, "amount", "12.50", "user_id", "A"));
                    var row = new UnifiedEventRow(event);
                    var enriched = script.lookup(row, (table, key) -> {
                        assertTrue(Set.of("EUR", "AUD").contains(key));
                        return "EUR".equals(key) ? Map.of("usd_rate", "1.20") : Map.of();
                    });
                    String expected = switch (currency) {
                        case " eur " -> "15";
                        case "USD " -> "12.50";
                        default -> "0";
                    };
                    BigDecimal value = script.extractMetric(row, enriched);
                    assertEquals(0, new BigDecimal("COUNT".equals(metric) ? "1" : expected).compareTo(value));
                }
            }
        }
    }

    @Test void maximumUsesConvertedAmountPerEventBeforeAggregation() throws Exception {
        var bundle = generate("MAX", "ROLLING", List.of("user_id"));
        var event = new UnifiedEvent();
        event.setTableName("orders");
        try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(), 1, bundle.groovyScript())) {
            BigDecimal max = BigDecimal.ZERO;
            for (String c : List.of("USD","USDT","EUR","JPY","AUD")) {
                String amount = switch(c) {
                    case "EUR" -> "30";
                    case "JPY" -> "1000";
                    case "AUD" -> "5000";
                    default -> "33";
                };
                event.setFields(Map.of("currency", c, "amount", amount, "user_id", "A"));
                var row = new UnifiedEventRow(event);
                var enriched = script.lookup(row, (table, key) -> switch (key) {
                    case "EUR" -> Map.of("usd_rate","1.20");
                    case "JPY" -> Map.of("usd_rate","0.01");
                    default -> Map.of();
                });
                max = max.max(script.extractMetric(row, enriched));
            }
            assertEquals(0, new BigDecimal("36").compareTo(max));
        }
        for (String sql : List.of(preview(bundle), inspect(bundle))) {
            try (var db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL"); var stmt = db.createStatement()) {
                stmt.execute("CREATE DOMAIN IF NOT EXISTS STRING AS VARCHAR");
                stmt.execute("CREATE SCHEMA lab");
                stmt.execute("CREATE TABLE lab.dwd_orders(user_id varchar,currency varchar,amount decimal(38,8),event_time bigint)");
                stmt.execute("CREATE TABLE lab.rates(currency varchar,usd_rate decimal(38,8))");
                stmt.execute("INSERT INTO lab.rates VALUES ('EUR',1.2),('JPY',0.01)");
                stmt.execute("INSERT INTO lab.dwd_orders VALUES ('A','EUR',30,1699999999999),('A','JPY',1000,1699999999999),"
                        + "('A','USD',33,1699999999999),('A','USDT',33,1699999999999),('A','AUD',5000,1699999999999)");
                try(var rs=stmt.executeQuery(sql)) {
                    assertTrue(rs.next());
                    assertEquals(0,new BigDecimal("36").compareTo(rs.getBigDecimal(sql.contains(" AS base_val")?"base_val":"expected_val")));
                    assertFalse(rs.next());
                }
            }
        }
    }

    @Test void normalizedCurrencyControlsLookupGroupKeyAndReturnedDimension() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id", "currency"));
        var preflight = new ScriptPreFlightValidator(mapper, PYTHON).validateDualScripts(b.groovyScript(), b.pythonScript());
        assertTrue(preflight.isValid(), () -> preflight.getViolations().toString());
        assertTrue(b.pythonScript().contains("UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(1.0 AS DECIMAL(38, 8))"));
        assertTrue(b.pythonScript().contains("COALESCE(CAST(fx.usd_rate AS DECIMAL(38, 8)), CAST(0.0 AS DECIMAL(38, 8)))"));
        for (String sql : List.of(preview(b), inspect(b))) {
            String rates = "('EUR',1.2),(' eur ',1.20),('EUR',1.2)";
            var value = query(sql, rates, " EUR ", "\tEUR", "", " \t ", null);
            assertEquals("user_id=A#currency=EUR", value.key());
            assertEquals(0, new BigDecimal("30").compareTo(value.amount()));
            if (sql.contains(" AS base_val")) assertEquals("EUR", value.row().get(3));
            assertNull(query(sql, rates, " ", "", "\t", null));
            assertEquals("user_id=A#currency=eur", query(sql, rates, " eur ").key());
        }
    }

    @Test void currencyEdgesTrimSeparatelyAndKeepInternalAndNonAsciiSpaces() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id", "currency"));
        for (String sql : List.of(preview(b), inspect(b))) {
            assertTrue(sql.contains("REGEXP_REPLACE(REGEXP_REPLACE(CAST(src.currency"));
            assertTrue(sql.contains("REGEXP_REPLACE(REGEXP_REPLACE(CAST(fx.currency"));
            String padded = " \tEUR\t ";
            var value = query(sql, "('\teur \t',1.2)", padded, "\0EUR\037");
            assertEquals("user_id=A#currency=EUR", value.key());
            assertEquals(0, new BigDecimal("30").compareTo(value.amount()));
            assertEquals("FX_RATE_CONFLICT", query(sql, "('eur',1.2),(' EUR ',1.5)", padded).key());
            assertEquals("user_id=A#currency=E UR", query(sql, "('EUR',1.2)", " E UR ").key());
            assertEquals("user_id=A#currency=\u00a0EUR\u00a0", query(sql, "('EUR',1.2)", "\u00a0EUR\u00a0").key());
        }
    }

    @Test void preservesFactMultiplicityForCountAndConstantRates() throws Exception {
        for (String metric : List.of("COUNT", "SUM")) {
            var b = generate(metric, "LIFETIME", List.of("user_id"));
            for (String sql : List.of(preview(b), inspect(b))) {
                var value = query(sql, "('USD',1),(' usd ',1),('USDT',1),('usdt',1),(' ',4)",
                        " USD ", "usd", " USDT ", null, "", "\t", "AUD");
                assertEquals(0, new BigDecimal(metric.equals("COUNT") ? "7" : "37.50").compareTo(value.amount()));
                assertEquals("FX_RATE_CONFLICT", query(sql, "('EUR',NULL),('eur',1.2)", "EUR").key());
            }
        }
    }

    @Test void conflictsRejectTheWholeBackfillAndStopVerificationBeforeSampling() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id"));
        String rates = "('EUR',1.2),(' eur ',1.3)";
        var conflict = query(preview(b), rates, "EUR");
        assertEquals("FX_RATE_CONFLICT", conflict.key());
        assertNull(conflict.amount());
        String fixture = "import json\nrow = json.loads(" + mapper.writeValueAsString(mapper.writeValueAsString(conflict.row())) + ")\n";
        assertEquals("FX_RATE_CONFLICT", python(b, fixture + """
                class Cursor:
                    def execute(self, sql): pass
                    def fetchall(self): return [row]
                try:
                    execute_and_write_target(Cursor(), t0)
                except ValueError as error:
                    print(error)
                """));
        var check = query(inspect(b), rates, "EUR");
        assertNull(check.amount());
        assertEquals("FX_RATE_CONFLICT", check.key());
        when(features.findByIdForUpdate(6L)).thenReturn(Optional.of(feature));
        when(catalog.requireActiveVerifiedDatasource(5L, 4L)).thenReturn(new ResolvedStorageSpecDto(
                4L, "sink", "HBASE_SINK", "lab", "HBASE", 1, "metrics", Map.of(), Map.of()));
        when(storage.runDorisOfflineRecalculation(eq(5L), eq(2L), anyString()))
                .thenReturn(Collections.singletonMap(check.key(), check.amount()));
        var request = new FeatureVerifyRequest();
        request.setDiagnosticOnly(true);
        var error = assertThrows(BdpException.class, () -> inspection.verifyFeature(6L, request));
        assertEquals("FX_RATE_CONFLICT", error.getErrorCode());
        assertEquals(409, error.getHttpStatus());
    }

    @Test void conflictDetectionIsScopedToMatchedRatesAndActiveWindows() throws Exception {
        for (String window : List.of("LIFETIME", "ROLLING", "TUMBLING", "PERIOD_COMPARE")) {
            String metric = window.equals("PERIOD_COMPARE") ? "DOD" : "SUM";
            var b = generate(metric, window, List.of("user_id"));
            var sql = inspect(b);
            String rates = "('EUR',1.2),('eur',1.3),('USD',1.0)";
            assertEquals("FX_RATE_CONFLICT", query(sql, rates, "EUR").key(), window);
            assertEquals("user_id=A", query(sql, rates, "USD").key(), window);
        }
    }
}
