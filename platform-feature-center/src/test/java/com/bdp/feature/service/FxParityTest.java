package com.bdp.feature.service;

import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.flink.accumulator.BuiltInAccumulators;
import com.bdp.flink.accumulator.TimeBucketWindowView;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.flink.routing.CompositeKeyEncoder;
import com.bdp.flink.script.GroovySandboxEngine;
import com.bdp.flink.script.UnifiedEventRow;
import com.bdp.common.exception.BdpException;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.dto.FeatureVerifyRequest;
import com.bdp.feature.dto.FeatureValueQueryRequest;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.service.FeatureScriptGeneratorService.GeneratedFeatureBundle;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.file.Path;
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
        return generate(metric, window, dims, null, 3600L);
    }

    private GeneratedFeatureBundle generate(String metric, String window, List<String> dims,
                                             String filter, long seconds) throws Exception {
        return generate(metric,window,dims,filter,seconds,true);
    }

    private GeneratedFeatureBundle generate(String metric, String window, List<String> dims,
                                             String filter, long seconds, boolean fxEnabled) throws Exception {
        var metadata = new CrossSourceMetadataContext();
        var kafka = new CrossSourceMetadataContext.KafkaSourceSchema();
        kafka.setDatasourceId(1L);
        kafka.setDatasourceCode("orders");
        kafka.setCandidateDimensions(List.of("user_id", "currency", "channel", "biz_type"));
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
        req.setLookupDatasourceIds(fxEnabled ? List.of(3L) : List.of());
        req.setMetricType(metric);
        req.setWindowType(window);
        if (!window.equals("LIFETIME")) req.setWindowSizeSeconds(seconds);
        req.setAmountField("amount");
        req.setFilterTypeValue(filter);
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

    private static final String BASELINE_CURSOR = """
            class Cursor:
                def __init__(self, *values):
                    self.values = values
                def execute(self, sql):
                    assert sql == build_baseline_sql(t0) and sql.startswith('SELECT ')
                def fetchall(self):
                    return [('test', 'user_id=A', 'A', v, 0, t0) for v in self.values]
            """;

    @Test void pythonBaselinePreservesDecimal38AsJsonText() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id"));
        var preflight = new ScriptPreFlightValidator(mapper, PYTHON).validateDualScripts(b.groovyScript(), b.pythonScript());
        assertTrue(preflight.isValid(), () -> preflight.getViolations().toString());
        var result = mapper.readTree(python(b, BASELINE_CURSOR + """
                import json
                from decimal import getcontext
                limit = Decimal('9' * 30 + '.99999999')
                cursor = Cursor(limit, limit.copy_negate(), '1E+20', '1E-8', 0, '0.000000005', '-0.000000005')
                dry = execute_and_write_target(None, t0, dry_run=True)
                assert dry['rows_written'] == 0 and 'baseline_rows' not in dry
                result = execute_and_write_target(cursor, t0)
                getcontext().prec = 6
                assert execute_and_write_target(cursor, t0) == result
                assert getcontext().prec == 6
                print(json.dumps(result))
                """));
        var limit = "9".repeat(30) + ".99999999";
        var expected = List.of(limit, "-" + limit, "100000000000000000000.00000000",
                "0.00000001", "0.00000000", "0.00000001", "-0.00000001");
        assertEquals("READY", result.path("status").asText());
        assertEquals("HBASE", result.path("target_storage").asText());
        assertEquals("metrics", result.path("target_table").asText());
        var rows = result.path("baseline_rows");
        assertEquals(expected.size(), rows.size());
        for (int i = 0; i < expected.size(); i++) {
            var value = rows.get(i).path("base_val");
            assertTrue(value.isTextual());
            assertEquals(new BigDecimal(expected.get(i)), new BigDecimal(value.asText()));
        }
    }

    @Test void pythonBaselineRejectsAnInvalidSecondRowWithoutReturningAPartialBatch() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id"));
        assertEquals("rejected", python(b, BASELINE_CURSOR + """
                from decimal import getcontext, InvalidOperation
                getcontext().prec = 64
                getcontext().traps[InvalidOperation] = False
                for code, values in [
                    ('BASE_VAL_OUT_OF_RANGE', ['1E30', '-1E30', '9' * 30 + '.999999995', '-' + '9' * 30 + '.999999991']),
                    ('INVALID_BASE_VAL', [None, 'invalid', 'NaN', 'sNaN', 'Infinity', '-Infinity'])
                ]:
                    for value in values:
                        try:
                            execute_and_write_target(Cursor(1, value), t0)
                        except ValueError as error:
                            assert str(error) == code, str(error)
                        else:
                            raise AssertionError('invalid row accepted')
                class Conflict(Cursor):
                    def fetchall(self):
                        return [('test', 'FX_RATE_CONFLICT', 'A', None, 0, t0)]
                try:
                    execute_and_write_target(Conflict(), t0)
                except ValueError as error:
                    assert str(error) == 'FX_RATE_CONFLICT'
                else:
                    raise AssertionError('conflict accepted')
                assert getcontext().prec == 64 and not getcontext().traps[InvalidOperation]
                print('rejected')
                """));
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

    private record Event(String user, String channel, String currency, String biz, String alternate, int amount) {}

    // Synthetic events at one timestamp. Check routing, generated Groovy, Python dry-run SQL
    // and the independent verification query against the same expected composite keys.
    private void comparePaths(GeneratedFeatureBundle bundle, List<Event> events,
                              Map<String, String> expected) throws Exception {
        var dims = bundle.summary().getDimensions();
        var stream = new TreeMap<String,BigDecimal>();
        try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript());
             var db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL"); var sql = db.createStatement()) {
            sql.execute("CREATE DOMAIN STRING AS VARCHAR");
            sql.execute("CREATE SCHEMA lab");
            sql.execute("CREATE TABLE lab.dwd_orders(user_id varchar, channel varchar, currency varchar, "
                    + "biz_type varchar, tx_type varchar, amount decimal(38,8), event_time bigint)");
            sql.execute("CREATE TABLE lab.rates(currency varchar,usd_rate decimal(38,8))");
            sql.execute("INSERT INTO lab.rates VALUES ('BTC',20)");
            try (var insert = db.prepareStatement("INSERT INTO lab.dwd_orders VALUES(?,?,?,?,?,?,?)")) {
                for (var event : events) {
                    insert.setString(1,event.user());
                    insert.setString(2,event.channel());
                    insert.setString(3,event.currency());
                    insert.setString(4,event.biz());
                    insert.setString(5,event.alternate());
                    insert.setInt(6,event.amount());
                    insert.setLong(7,T0);
                    insert.executeUpdate();
                    var fields = new HashMap<String,Object>();
                    fields.put("user_id",event.user());
                    fields.put("channel",event.channel());
                    fields.put("currency",event.currency());
                    fields.put("biz_type",event.biz());
                    fields.put("tx_type",event.alternate());
                    fields.put("amount",event.amount());
                    var key = CompositeKeyEncoder.encode(1L, dims, fields);
                    if (key == null) continue;
                    var e = new UnifiedEvent();
                    e.setEventTimeMs(T0);
                    e.setTableName("orders");
                    e.setFields(fields);
                    var row = new UnifiedEventRow(e);
                    if (!script.filter(row)) continue;
                    var enriched = script.lookup(row, (table, code) ->
                            "BTC".equals(code) ? Map.of("usd_rate","20") : Map.of());
                    var metric = script.extractMetric(row, enriched);
                    stream.merge(key.compositeKey().substring("user_id=".length()), metric,
                            "MAX".equals(bundle.summary().getMetricType()) ? BigDecimal::max : BigDecimal::add);
                }
            }
            var values = new TreeMap<String,String>();
            stream.forEach((k,v) -> values.put(k,v.toPlainString()));
            String baseline = preview(bundle);
            var batch = decimalResults(sql, baseline,"base_val");
            try (var rows = sql.executeQuery(baseline)) {
                while (rows.next()) {
                    var parts = new StringJoiner("#");
                    for (String dim : dims) parts.add(dim + "=" + rows.getString(dim));
                    assertEquals(rows.getString("composite_key"), parts.toString());
                }
            }
            var audit = decimalResults(sql, inspect(bundle),"expected_val");
            assertAll(() -> assertEquals(expected, values, "stream"),
                    () -> assertEquals(expected, batch, "batch"), () -> assertEquals(expected, audit, "audit"));
        }
    }

    @Test void directionUsesOnlyTheDeclaredField() throws Exception {
        for (String direction : List.of("WITHDRAW", "DEPOSIT")) {
            String other = direction.equals("WITHDRAW") ? "DEPOSIT" : "WITHDRAW";
            var bundle = generate("MAX", "ROLLING", List.of("user_id"), direction, 259200L);
            comparePaths(bundle, List.of(
                    new Event("A",null,"BTC",null,direction,3),
                    new Event("A",null,"BTC","",direction,4),
                    new Event("A",null,"BTC"," \t",direction,5),
                    new Event("A",null,"BTC"," "+direction+" ",direction,6),
                    new Event("A",null,"BTC",other,direction,7),
                    new Event("A",null,"USD",direction.toLowerCase(Locale.ROOT),other,2),
                    new Event("B",null,"BTC",direction,null,3)),
                    Map.of("A","2.00000000","B","60.00000000"));
            assertFalse(bundle.groovyScript().contains("tx_type"));
            try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript())) {
                var e = new UnifiedEvent();
                e.setTableName("orders");
                e.setFields(Map.of("user_id","A","tx_type",direction,"amount",5));
                assertFalse(script.filter(new UnifiedEventRow(e)));
            }
        }
    }

    @Test void keysFollowStreamTrimBeforeGroupingAndReturningEachDimension() throws Exception {
        var events = List.of(
                new Event(" A"," APP "," BTC ","WITHDRAW",null,9),
                new Event("\tA\0","APP","BTC","WITHDRAW",null,2),
                new Event("A","web","btc","WITHDRAW",null,4),
                new Event("A B","APP","USD","WITHDRAW",null,1),
                new Event("\u00a0A","APP","USD","WITHDRAW",null,7),
                new Event(" ","APP","USD","WITHDRAW",null,100),
                new Event("\000\037","APP","USD","WITHDRAW",null,100),
                new Event(null,"APP","USD","WITHDRAW",null,100));
        comparePaths(generate("SUM","LIFETIME",List.of("user_id"),"WITHDRAW",0),
                events, Map.of("A","300.00000000","A B","1.00000000","\u00a0A","7.00000000"));
        comparePaths(generate("SUM","ROLLING",List.of("user_id","currency"),"WITHDRAW",259200L,false),
                events, Map.of("A#currency=BTC","11.00000000","A#currency=btc","4.00000000",
                        "A B#currency=USD","1.00000000","\u00a0A#currency=USD","7.00000000"));
        comparePaths(generate("COUNT","ROLLING",List.of("user_id","channel"),"WITHDRAW",259200L,false),
                events, Map.of("A#channel=APP","2.00000000","A#channel=web","1.00000000",
                        "A B#channel=APP","1.00000000","\u00a0A#channel=APP","1.00000000"));
    }

    // Unicode White_Space, independently enumerated so a platform-specific \s cannot pass.
    private static final String WHITE_SPACE = "\t\n\013\f\r \u0085\u00a0\u1680"
            + "\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a"
            + "\u2028\u2029\u202f\u205f\u3000";

    @Test void rejectPureWhitespaceInAnyDimensionButNeverFoldNonemptyKeys() throws Exception {
        var dims = List.of("user_id","channel","currency");
        var bundle = generate("SUM","ROLLING",dims,"WITHDRAW",259200L,false);
        var events = new ArrayList<Event>();
        for (char ch : WHITE_SPACE.toCharArray()) {
            String space = String.valueOf(ch);
            events.add(new Event("A","APP",space,"WITHDRAW",null,9));
            events.add(new Event(space,"APP","BTC","WITHDRAW",null,7));
            events.add(new Event("A",space,"BTC","WITHDRAW",null,6));
        }
        events.add(new Event("A","APP"," \u2003\t\u00a0\u3000 ","WITHDRAW",null,8));
        events.add(new Event("A","APP",null,"WITHDRAW",null,8));
        events.add(new Event("A","APP","B TC","WITHDRAW",null,3));
        events.add(new Event("A","APP"," BTC ","WITHDRAW",null,2));
        events.add(new Event("A","APP","BTC","WITHDRAW",null,3));
        events.add(new Event("A","APP","\u00a0BTC","WITHDRAW",null,4));
        events.add(new Event("A","APP","BTC \u2028","WITHDRAW",null,6));
        events.add(new Event("A","\u3000APP","btc","WITHDRAW",null,1));
        comparePaths(bundle,events,Map.of("A#channel=APP#currency=B TC","3.00000000",
                "A#channel=APP#currency=BTC","5.00000000",
                "A#channel=APP#currency=\u00a0BTC","4.00000000",
                "A#channel=APP#currency=BTC \u2028","6.00000000",
                "A#channel=\u3000APP#currency=btc","1.00000000"));
    }

    @Test void sampleKeysRejectPureWhitespaceWithoutChangingLegacyRouting() {
        var dims = List.of("user_id","channel");
        for (String value : List.of(" A", "\tA\0", "A B", "\u00a0BTC", "\u2003A", "A\u3000", "A \u2028")) {
            var routed = CompositeKeyEncoder.encode(1L, dims, Map.of("user_id",value,"channel"," APP "));
            var resolved = new LinkedHashMap<String,String>();
            assertEquals(routed.compositeKey(), FeatureInspectionService.encodeCompositeKey(
                    dims, Map.of("user_id",value,"channel"," APP "), resolved));
            assertEquals(routed.dimensions(),resolved);
        }
        // Existing encoded keys remain addressable. The new policy applies to field inputs only.
        for (String old : List.of("\u00a0","\u2003","\u3000")) {
            assertEquals("user_id=A#channel=" + old, CompositeKeyEncoder.encode(
                    1L,dims,Map.of("user_id","A","channel",old)).compositeKey());
        }
        var invalid = new ArrayList<>(List.of("", " ", "\t", "\000\037", WHITE_SPACE, "\u3000 \u00a0"));
        WHITE_SPACE.chars().forEach(ch -> invalid.add(String.valueOf((char) ch)));
        for (String value : invalid) {
            var error = assertThrows(BdpException.class, () -> FeatureInspectionService.encodeCompositeKey(
                    dims, Map.of("user_id","A","channel",value), null));
            assertEquals("MISSING_DIMENSION_VALUE",error.getErrorCode());
        }
    }

    @Test void liveLookupRejectsEmptyFieldsButStillAcceptsAnExplicitLegacyKey() throws Exception {
        generate("SUM","ROLLING",List.of("user_id","currency"),"WITHDRAW",259200L,false);
        feature.setId(6L);
        feature.setFeatureCode("historical");
        feature.setStatus(1);
        when(features.findById(6L)).thenReturn(Optional.of(feature));
        when(catalog.requireActiveVerifiedDatasource(5L, 4L)).thenReturn(new ResolvedStorageSpecDto(
                4L,"sink","HBASE_SINK","lab","HBASE",1,"metrics",Map.of(),Map.of()));
        var request = new FeatureValueQueryRequest();
        request.setDimensions(Map.of("user_id","A","currency","\u2003"));
        var error = assertThrows(BdpException.class, () -> inspection.queryLiveValue(6L,request));
        assertEquals("MISSING_DIMENSION_VALUE",error.getErrorCode());
        verifyNoInteractions(storage);
        String original = "user_id=A#currency=\u2003";
        request.setCompositeKey(original);
        assertEquals(original,inspection.queryLiveValue(6L,request).getCompositeKey());
        verify(storage).readOnlineValue(5L,4L,"historical",original);
        request.setCompositeKey(null);
        request.setDimensions(Map.of("user_id"," A ","currency","\u00a0BTC"));
        String preserved = "user_id=A#currency=\u00a0BTC";
        assertEquals(preserved,inspection.queryLiveValue(6L,request).getCompositeKey());
        verify(storage).readOnlineValue(5L,4L,"historical",preserved);
    }

    @Test void whitespaceRateCannotOverrideMissingCurrencyZero() throws Exception {
        var bundle = generate("SUM","LIFETIME",List.of("user_id"));
        var event = new UnifiedEvent();
        event.setTableName("orders");
        event.setFields(Map.of("user_id","A","currency","\u2003","amount","12.50"));
        var row = new UnifiedEventRow(event);
        try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript())) {
            assertTrue(script.filter(row));
            var enriched = script.lookup(row, (table,key) -> fail("Blank currency must not request a rate"));
            assertEquals(0,script.extractMetric(row,enriched).signum());
        }
        for (String sql : List.of(preview(bundle),inspect(bundle))) {
            var missing = query(sql,"('\u2003',9),('\u2003',8)","\u2003");
            assertEquals("user_id=A",missing.key());
            assertEquals(0,missing.amount().signum());
            var nativeRate = query(sql,"('BTC',20),('\u00a0BTC',4)","\u00a0BTC");
            assertEquals(0,new BigDecimal("50").compareTo(nativeRate.amount()));
        }
    }

    @Test void groupingByDirectionDoesNotTrimTheValueUsedForTheDirectionFilter() throws Exception {
        var b = generate("COUNT","ROLLING",List.of("user_id","biz_type"),"WITHDRAW",259200L,false);
        assertFalse(b.summary().getDimensions().contains("currency"));
        assertTrue(b.lookupDatasourceIds().isEmpty());
        comparePaths(b,List.of(new Event("A",null,null,"WITHDRAW",null,1),
                new Event("A",null,null," WITHDRAW ",null,2),
                new Event(" A",null,null,"withdraw",null,3)),
                Map.of("A#biz_type=WITHDRAW","1.00000000","A#biz_type=withdraw","1.00000000"));
    }

    @Test void withdrawalDaysEndAtEachKeysLatestEligibleEvent() throws Exception {
        long day = 86_400_000L, midnight = Math.floorDiv(T0, day) * day;
        var bundle = generate("MAX", "ROLLING", List.of("user_id"), "WITHDRAW", 259200L);
        record Tx(String user, long time, int amount, String currency, String type) {}
        var rows = new ArrayList<Tx>();
        // Same first three eligible events. "idle" has no eligible withdrawal on the query date.
        for (String user : List.of("active", "idle")) {
            rows.add(new Tx(user, midnight-3*day, 777, "USD", "WITHDRAW"));
            rows.add(new Tx(user, midnight-2*day, 20, "EUR", "WITHDRAW"));
            rows.add(new Tx(user, midnight-1, 30, "USD", "WITHDRAW"));
        }
        rows.add(new Tx("active", midnight, 1000, "USD", "WITHDRAW"));
        rows.add(new Tx("idle", midnight, 1000, "USD", "DEPOSIT"));
        rows.add(new Tx("idle", T0, 0, "USD", "WITHDRAW"));
        // An out-of-order event inside 72 hours but one millisecond outside the three UTC buckets.
        rows.add(new Tx("edge", midnight, 1, "USD", "WITHDRAW"));
        rows.add(new Tx("edge", midnight-2*day, 7, "USD", "WITHDRAW"));
        rows.add(new Tx("edge", midnight-2*day-1, 999, "USD", "WITHDRAW"));

        var plugin = new BuiltInAccumulators.MaxPlugin();
        var ends = new HashMap<String,Long>();
        var buckets = new HashMap<String,Map<Long,AccumulatorState>>();
        var stream = new TreeMap<String,String>();
        try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(),1,bundle.groovyScript());
             var db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL"); var sql = db.createStatement()) {
            sql.execute("CREATE DOMAIN STRING AS VARCHAR");
            sql.execute("CREATE SCHEMA lab");
            sql.execute("CREATE TABLE lab.dwd_orders(user_id varchar,currency varchar,amount decimal(38,8),event_time bigint,biz_type varchar)");
            sql.execute("CREATE TABLE lab.rates(currency varchar,usd_rate decimal(38,8))");
            sql.execute("INSERT INTO lab.rates VALUES ('EUR',2)");
            for (var tx : rows) {
                sql.execute("INSERT INTO lab.dwd_orders VALUES ('"+tx.user()+"','"+tx.currency()+"',"+tx.amount()+","+tx.time()+",'"+tx.type()+"')");
                var event = new UnifiedEvent();
                event.setTableName("orders");
                event.setEventTimeMs(tx.time());
                event.setFields(Map.of("user_id",tx.user(),"currency",tx.currency(),"amount",tx.amount(),"biz_type",tx.type()));
                var row = new UnifiedEventRow(event);
                if (!script.filter(row)) continue;
                var enriched = script.lookup(row,(table,key)->Map.of("usd_rate","2"));
                var value = script.extractMetric(row,enriched);
                // Model the operator's monotone per-key event-time upper bound. Use the runtime's actual bucket merge.
                long end = ends.merge(tx.user(),tx.time(),Math::max);
                var state = buckets.computeIfAbsent(tx.user(),ignored->new HashMap<>());
                long epoch = TimeBucketWindowView.computeBucketEpoch(tx.time(),day);
                state.put(epoch,plugin.add(state.getOrDefault(epoch,plugin.createInitial()),value,tx.time()));
                var view = TimeBucketWindowView.build("ROLLING","MAX",259200L,BigDecimal.ZERO,state,end);
                stream.put(tx.user(),script.postCompute(view).setScale(8).toPlainString());
            }
            assertEquals(midnight-1,ends.get("idle"));
            assertEquals(midnight,ends.get("edge"));
            assertEquals(Map.of("idle","777.00000000","active","1000.00000000","edge","7.00000000"),stream);
            assertEquals(stream,decimalResults(sql,inspect(bundle),"expected_val"));
            assertEquals(Map.of("idle","40.00000000","active","1000.00000000","edge","7.00000000"),
                    decimalResults(sql,preview(bundle),"base_val"));
        }
    }

    @Test void rollingMaxKeepsSubCentRates() throws Exception {
        checkDecimalEvents("MAX", "ROLLING");
    }

    @Test void lifetimeSumRoundsEachProduct() throws Exception {
        checkDecimalEvents("SUM", "LIFETIME");
    }

    @Test void rollingSumRoundsEachProduct() throws Exception {
        checkDecimalEvents("SUM", "ROLLING");
    }

    private record Payment(String user, String currency, String amount, String type) {
        Payment(String user, String currency, String amount) { this(user, currency, amount, "WITHDRAW"); }
    }

    private void checkDecimalEvents(String metric, String window) throws Exception {
        var bundle = generate(metric, window, List.of("user_id"), "WITHDRAW", 259200L);
        var rates = Map.of("TINY", "0.000000004", "BIG", "100000000", "MINI", "0.000000000001",
                "USD", "7", "USDT", "9",
                "HALF", "0.5", "NEG", "-0.5", "ZERO", "0", "UP", "0.000000006", "TIE", "0.000000005");
        var payments = List.of(
                new Payment("F4", " tiny ", "100000000"), new Payment("F4", "USD", "0.20"),
                new Payment("F4", "USD", "500", "DEPOSIT"),
                new Payment("reverse", "BIG", "0.000000004"),
                new Payment("small", "MINI", "1000000000000"),
                new Payment("large", "TINY", "99999999999999999999999999"),
                new Payment("fixed", "USDT", "1.234567895"),
                new Payment("below", "TINY", "1"), new Payment("tie", "TIE", "1"),
                new Payment("above", "UP", "1"),
                new Payment("twice", "HALF", "0.00000001"), new Payment("twice", "HALF", "0.00000001"),
                new Payment("negative", "NEG", "0.00000001"),
                new Payment("missing", "AUD", "5000"), new Payment("nullRate", "NUL", "5"),
                new Payment("zero", "ZERO", "5"), new Payment("nullCode", null, "5"),
                new Payment("ignored", "USD", "-2"), new Payment("ignored", "USD", null),
                new Payment("ignored", "USD", "0"));
        boolean max = metric.equals("MAX");
        var expected = new TreeMap<String, String>();
        expected.put("F4", max ? "0.40000000" : "0.60000000");
        expected.put("reverse", "0.40000000");
        expected.put("small", "1.00000000");
        expected.put("large", "400000000000000000.00000000");
        expected.put("fixed", "1.23456790");
        for (String key : List.of("below", "missing", "nullRate", "zero", "nullCode"))
            expected.put(key, "0.00000000");
        expected.put("tie", "0.00000001");
        expected.put("above", "0.00000001");
        expected.put("twice", max ? "0.00000001" : "0.00000002");
        expected.put("negative", "-0.00000001");

        var stream = new TreeMap<String, String>();
        var event = new UnifiedEvent();
        event.setTableName("orders");
        try (var script = new GroovySandboxEngine().compile(bundle.summary().getFeatureCode(), 1, bundle.groovyScript())) {
            var groups = new TreeMap<String, BigDecimal>();
            for (var payment : payments) {
                var fields = new HashMap<String, Object>();
                fields.put("user_id", payment.user());
                fields.put("currency", payment.currency());
                fields.put("amount", payment.amount());
                fields.put("biz_type", payment.type());
                event.setFields(fields);
                var row = new UnifiedEventRow(event);
                if (!script.filter(row)) continue;
                var enriched = script.lookup(row, (table, code) -> {
                    assertFalse(Set.of("USD", "USDT").contains(code));
                    if ("NUL".equals(code)) return Collections.singletonMap("usd_rate", null);
                    return rates.containsKey(code) ? Map.of("usd_rate", rates.get(code)) : Map.of();
                });
                groups.merge(payment.user(), script.extractMetric(row, enriched), max ? BigDecimal::max : BigDecimal::add);
            }
            groups.forEach((key, value) -> stream.put(key, value.toPlainString()));
        }
        String preview = preview(bundle), audit = inspect(bundle);
        if (Boolean.getBoolean("r73.export")) {
            mapper.writeValue(Path.of("target", "r73-" + metric + "-" + window + ".json").toFile(),
                    Map.of("payments", payments, "rates", rates, "expected", expected, "preview", preview, "audit", audit));
        }
        try (var db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL"); var stmt = db.createStatement()) {
            stmt.execute("CREATE DOMAIN IF NOT EXISTS STRING AS VARCHAR");
            stmt.execute("CREATE SCHEMA lab");
            stmt.execute("CREATE TABLE lab.dwd_orders(user_id varchar,currency varchar,amount decimal(38,12),"
                    + "event_time bigint,biz_type varchar)");
            stmt.execute("CREATE TABLE lab.rates(currency varchar,usd_rate decimal(38,12))");
            stmt.execute("INSERT INTO lab.rates VALUES ('NUL',NULL),(' tiny ',0.000000004)");
            try (var insert = db.prepareStatement("INSERT INTO lab.rates VALUES (?,?)")) {
                for (var rate : rates.entrySet()) {
                    insert.setString(1, rate.getKey());
                    insert.setBigDecimal(2, new BigDecimal(rate.getValue()));
                    insert.executeUpdate();
                }
            }
            try (var insert = db.prepareStatement("INSERT INTO lab.dwd_orders VALUES (?,?,?,?,?)")) {
                for (var p : payments) {
                    insert.setString(1, p.user());
                    insert.setString(2, p.currency());
                    insert.setBigDecimal(3, p.amount() == null ? null : new BigDecimal(p.amount()));
                    insert.setLong(4, T0 - 1);
                    insert.setString(5, p.type());
                    insert.executeUpdate();
                }
            }
            var base = decimalResults(stmt, preview, "base_val");
            var check = decimalResults(stmt, audit, "expected_val");
            assertAll(() -> assertEquals(expected, stream), () -> assertEquals(expected, base),
                    () -> assertEquals(expected, check));

            // H2 ignores hints. Lock in the Doris query scope separately from the arithmetic.
            stmt.execute("INSERT INTO lab.rates VALUES ('tiny',0.000000003)");
            for (var sql : List.of(preview, audit)) {
                assertTrue(sql.contains("SELECT /*+ SET_VAR(enable_decimal256=true, enable_strict_cast=true) */"));
                int conflicts = 0;
                try (var rs = stmt.executeQuery(sql)) {
                    while (rs.next()) {
                        if (FxSql.CONFLICT.equals(rs.getString("composite_key"))) {
                            assertNull(rs.getBigDecimal(sql.equals(preview) ? "base_val" : "expected_val"));
                            conflicts++;
                        }
                    }
                }
                assertEquals(3, conflicts, "F4, large, below");
            }
            stmt.execute("INSERT INTO lab.dwd_orders VALUES ('overflow','BIG',100000000000000000000000,"
                    + "1699999999999,'WITHDRAW')");
            for (var sql : List.of(preview, audit)) {
                var error = assertThrows(java.sql.SQLException.class, () -> stmt.executeQuery(sql));
                assertTrue(error.getSQLState().startsWith("22"), error::getMessage);
            }
        }
    }

    private Map<String, String> decimalResults(java.sql.Statement stmt, String sql, String column) throws Exception {
        var values = new TreeMap<String, String>();
        try (var rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                var key = rs.getString("composite_key");
                assertTrue(key.startsWith("user_id="), key);
                assertNull(values.put(key.substring(8), rs.getBigDecimal(column).toPlainString()));
            }
        }
        return values;
    }

    @Test void normalizedCurrencyControlsLookupGroupKeyAndReturnedDimension() throws Exception {
        var b = generate("SUM", "LIFETIME", List.of("user_id", "currency"));
        var preflight = new ScriptPreFlightValidator(mapper, PYTHON).validateDualScripts(b.groovyScript(), b.pythonScript());
        assertTrue(preflight.isValid(), () -> preflight.getViolations().toString());
        assertTrue(b.pythonScript().contains("UPPER(t.currency) IN ('USD', 'USDT') THEN CAST(t.amount AS DECIMAL(38, 8))"));
        assertTrue(b.pythonScript().contains("WHEN fx.rate_usd IS NULL THEN CAST(0 AS DECIMAL(38, 8))"));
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
