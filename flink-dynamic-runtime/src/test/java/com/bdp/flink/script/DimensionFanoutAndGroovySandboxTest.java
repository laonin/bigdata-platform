package com.bdp.flink.script;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.lookup.LookupContext;
import com.bdp.common.spi.script.CompiledFeatureScript;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.operator.DynamicDimensionFanoutFunction;
import com.bdp.flink.routing.CompositeKeyEncoder;
import com.bdp.flink.routing.RoutedFeatureEvent;
import org.apache.flink.api.common.state.BroadcastState;
import org.apache.flink.api.common.state.ReadOnlyBroadcastState;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 3.3 verification:
 *   1. Dynamic composite dimension fan-out routes ONE flat-JSON stream simultaneously to
 *      Feature A (["user_id"]) and Feature B (["user_id", "currency"]) with distinct routingKeys.
 *   2. Versioned GroovySandboxEngine enforces SecureASTCustomizer (blocks System.exit / File I/O),
 *      compiles & executes standardized 4-stage Groovy scripts, and closes/unloads old ClassLoader on v1 -> v2 upgrade.
 *   3. Per-feature try-catch circuit breaker trips ONLY a faulty feature after threshold errors while sibling
 *      features continue executing uninterrupted!
 */
class DimensionFanoutAndGroovySandboxTest {

    private static final String VALID_SCRIPT_V1 = """
            /**
             * @FeatureCode  user_withdraw_sum
             * @Dimensions   [user_id]
             * @Window       LIFETIME
             * @Formula      SUM(amount * fx_rate)
             */
            import com.bdp.common.spi.lookup.LookupContext
            import com.bdp.common.spi.script.EventRow
            import com.bdp.common.spi.script.WindowView
            import java.math.BigDecimal
            import java.math.RoundingMode

            boolean filter(EventRow row) {
                return row != null && 'fin_ledger'.equalsIgnoreCase(row.getTableName())
            }
            Map<String, Object> lookup(EventRow row, LookupContext ctx) {
                Map<String, Object> enriched = new LinkedHashMap<>()
                BigDecimal rate = ctx.lookupHBaseDecimal('dim_fx_rate', row.getStringOrDefault('currency', 'USD'), 'rate_usd', BigDecimal.ONE)
                enriched.put('fx_rate_usd', rate)
                return enriched
            }
            BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                BigDecimal amt = row.getDecimalOrDefault('amount', BigDecimal.ZERO)
                BigDecimal rate = (BigDecimal) enriched.get('fx_rate_usd')
                return amt.multiply(rate).setScale(8, RoundingMode.HALF_UP)
            }
            BigDecimal postCompute(WindowView window) {
                return window.getStitchedSum().setScale(8, RoundingMode.HALF_UP)
            }
            """;

    private static final String VALID_SCRIPT_V2 = VALID_SCRIPT_V1.replace(
            "return amt.multiply(rate).setScale(8, RoundingMode.HALF_UP)",
            "return amt.multiply(rate).multiply(new BigDecimal('2')).setScale(8, RoundingMode.HALF_UP)"
    );

    private static final String THROWING_SCRIPT = """
            import com.bdp.common.spi.lookup.LookupContext
            import com.bdp.common.spi.script.EventRow
            import com.bdp.common.spi.script.WindowView
            import java.math.BigDecimal

            boolean filter(EventRow row) { true }
            Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
            BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                throw new ArithmeticException("Simulated divide-by-zero in faulty feature")
            }
            BigDecimal postCompute(WindowView window) { BigDecimal.ZERO }
            """;

    @Test
    void compositeDimensionFanoutEmitsDistinctRoutingKeysForSingleEvent() {
        FeatureMetadataDto featA = new FeatureMetadataDto();
        featA.setId(101L);
        featA.setFeatureCode("feat_user_only");
        featA.setVersion(1);
        featA.setDatasourceId(10L);
        featA.setSourceTable("fin_ledger");
        featA.setDimensions(List.of("user_id"));

        FeatureMetadataDto featB = new FeatureMetadataDto();
        featB.setId(102L);
        featB.setFeatureCode("feat_user_currency");
        featB.setVersion(1);
        featB.setDatasourceId(10L);
        featB.setSourceTable("fin_ledger");
        featB.setDimensions(List.of("user_id", "currency"));

        UnifiedEvent event = new UnifiedEvent(
                10L, "fin_db", "fin_ledger", ChangeKind.INSERT, 1735000000000L,
                Map.of("user_id", "U1001", "currency", "BTC", "amount", "2.0"),
                Map.of()
        );

        CompositeKeyEncoder.EncodedKey keyA = CompositeKeyEncoder.encode(featA.getId(), featA.getDimensions(), event.getFields());
        CompositeKeyEncoder.EncodedKey keyB = CompositeKeyEncoder.encode(featB.getId(), featB.getDimensions(), event.getFields());

        assertNotNull(keyA);
        assertNotNull(keyB);
        assertEquals("user_id=U1001", keyA.compositeKey());
        assertEquals("101@user_id=U1001", keyA.routingKey());
        assertEquals("user_id=U1001#currency=BTC", keyB.compositeKey());
        assertEquals("102@user_id=U1001#currency=BTC", keyB.routingKey());

        // Missing dimension returns null safely
        CompositeKeyEncoder.EncodedKey missingKey = CompositeKeyEncoder.encode(
                103L, List.of("user_id", "channel"), event.getFields());
        assertNull(missingKey);
    }

    @Test
    void groovySandboxBlocksUnsafeCodeAndUnloadsOldClassLoaderOnUpgrade() {
        GroovySandboxEngine engine = new GroovySandboxEngine();

        String malicious = """
                import com.bdp.common.spi.script.EventRow
                boolean filter(EventRow row) { System.exit(1); return true }
                """;
        assertFalse(engine.validate(malicious).isValid());
        assertThrows(SecurityException.class, () -> engine.compile("bad_feat", 1, malicious));

        // Compile v1 and upgrade to v2 via FeatureScriptManager
        try (FeatureScriptManager manager = new FeatureScriptManager(engine, 3, null)) {
            FeatureMetadataDto v1Meta = new FeatureMetadataDto();
            v1Meta.setId(201L);
            v1Meta.setFeatureCode("user_withdraw_sum");
            v1Meta.setVersion(1);
            v1Meta.setGroovyScript(VALID_SCRIPT_V1);

            assertTrue(manager.loadOrUpgrade(v1Meta).success());
            GroovySandboxEngine.GroovyCompiledFeatureScript compiledV1 =
                    (GroovySandboxEngine.GroovyCompiledFeatureScript) manager.getActiveScript(201L);
            assertNotNull(compiledV1);
            assertFalse(compiledV1.isClosed());

            LookupContext mockCtx = (table, key) -> "BTC".equals(key) ? Map.of("rate_usd", "50000") : Map.of("rate_usd", "1");
            UnifiedEventRow row = new UnifiedEventRow(new UnifiedEvent(
                    1L, "db", "fin_ledger", ChangeKind.INSERT, 1000L,
                    Map.of("user_id", "U1", "currency", "BTC", "amount", "2"), Map.of()));

            assertEquals(Boolean.TRUE, manager.safeFilter(201L, row).orElse(false));
            Map<String, Object> enriched = manager.safeLookup(201L, row, mockCtx).orElseThrow();
            BigDecimal metricV1 = manager.safeExtractMetric(201L, row, enriched).orElseThrow();
            assertEquals(new BigDecimal("100000.00000000"), metricV1);

            // Upgrade v1 -> v2 (hot-reload)
            FeatureMetadataDto v2Meta = new FeatureMetadataDto();
            v2Meta.setId(201L);
            v2Meta.setFeatureCode("user_withdraw_sum");
            v2Meta.setVersion(2);
            v2Meta.setGroovyScript(VALID_SCRIPT_V2);

            assertTrue(manager.loadOrUpgrade(v2Meta).success());
            assertTrue(compiledV1.isClosed(), "Old v1 GroovyClassLoader must be closed/unloaded on v2 upgrade");

            GroovySandboxEngine.GroovyCompiledFeatureScript compiledV2 =
                    (GroovySandboxEngine.GroovyCompiledFeatureScript) manager.getActiveScript(201L);
            assertNotSame(compiledV1.getClassLoader(), compiledV2.getClassLoader());

            BigDecimal metricV2 = manager.safeExtractMetric(201L, row, enriched).orElseThrow();
            assertEquals(new BigDecimal("200000.00000000"), metricV2);
        }
    }

    @Test
    void circuitBreakerIsolatesFaultyFeatureWhileSiblingFeatureContinues() {
        AtomicInteger callbackTrips = new AtomicInteger(0);
        List<Long> trippedFeatureIds = new ArrayList<>();

        try (FeatureScriptManager manager = new FeatureScriptManager(
                new GroovySandboxEngine(),
                3,
                (meta, err) -> {
                    callbackTrips.incrementAndGet();
                    trippedFeatureIds.add(meta.getId());
                })) {

            FeatureMetadataDto healthy = new FeatureMetadataDto();
            healthy.setId(301L);
            healthy.setFeatureCode("healthy_feat");
            healthy.setVersion(1);
            healthy.setGroovyScript(VALID_SCRIPT_V1);

            FeatureMetadataDto faulty = new FeatureMetadataDto();
            faulty.setId(302L);
            faulty.setFeatureCode("faulty_feat");
            faulty.setVersion(1);
            faulty.setGroovyScript(THROWING_SCRIPT);

            assertTrue(manager.loadOrUpgrade(healthy).success());
            assertTrue(manager.loadOrUpgrade(faulty).success());

            UnifiedEventRow row = new UnifiedEventRow(new UnifiedEvent(
                    1L, "db", "fin_ledger", ChangeKind.INSERT, 1000L,
                    Map.of("user_id", "U1", "currency", "USD", "amount", "10"), Map.of()));
            LookupContext ctx = (t, k) -> Map.of("rate_usd", "1");

            // Trigger 3 consecutive errors on faulty feature 302
            for (int i = 0; i < 3; i++) {
                assertTrue(manager.safeExtractMetric(302L, row, Map.of()).isEmpty());
            }

            assertTrue(manager.isCircuitBroken(302L), "Faulty feature 302 must be circuit-broken after 3 errors");
            assertEquals(1, callbackTrips.get());
            assertEquals(List.of(302L), trippedFeatureIds);

            // Sibling feature 301 remains completely healthy and unaffected!
            assertFalse(manager.isCircuitBroken(301L));
            Map<String, Object> enriched = manager.safeLookup(301L, row, ctx).orElseThrow();
            assertEquals(new BigDecimal("10.00000000"),
                    manager.safeExtractMetric(301L, row, enriched).orElseThrow());
        }
    }
}
