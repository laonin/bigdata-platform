package com.bdp.flink.operator;

import com.bdp.common.domain.ChangeKind;
import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.accumulator.AccumulatorPlugin;
import com.bdp.common.spi.accumulator.AccumulatorRegistry;
import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.flink.accumulator.BuiltInAccumulators;
import com.bdp.flink.control.ControlBroadcastEvent;
import com.bdp.flink.routing.RoutedFeatureEvent;
import com.bdp.flink.state.BaselineLoader;
import org.apache.flink.api.common.eventtime.WatermarkStrategy;
import org.apache.flink.streaming.api.datastream.BroadcastStream;
import org.apache.flink.streaming.api.datastream.DataStream;
import org.apache.flink.streaming.api.environment.StreamExecutionEnvironment;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 3.4 Flink 2.3.1 MiniCluster & AccumulatorRegistry verification:
 *   1. Verifies all built-in AccumulatorRegistry plugins (SUM, COUNT, AVG, MIN, MAX, LAST_VALUE,
 *      Welford VARIANCE & STDDEV) including +I/-U/+U/-D retractions & Chan's parallel merge.
 *   2. Executes full Flink 2.3.1 MiniCluster pipeline verifying:
 *      - LIFETIME T0 cutoff stitching (events <= T0 strictly ignored; events > T0 stitched onto base_val; zero double counting)
 *      - Canal UPDATE retraction (-U + +U) accurate adjustment
 *      - Welford STDDEV & VARIANCE high-precision computation inside Flink keyed MapState
 *      - Rolling 7-day window bucket eviction
 *      - Cross-time-bucket DoD (Day-over-Day) growth rate
 */
class StatefulAccumulatorAndT0StitchingMiniClusterTest {

    private static final long DAY_MS = 86_400_000L;

    @Test
    void builtInAccumulatorsAndWelfordMathVerifyPrecisionAndRetraction() {
        AccumulatorRegistry reg = BuiltInAccumulators.createDefaultRegistry();
        AccumulatorPlugin sum = reg.requirePlugin("SUM");
        AccumulatorPlugin count = reg.requirePlugin("COUNT");
        AccumulatorPlugin avg = reg.requirePlugin("AVG");
        AccumulatorPlugin min = reg.requirePlugin("MIN");
        AccumulatorPlugin max = reg.requirePlugin("MAX");
        AccumulatorPlugin last = reg.requirePlugin("LAST_VALUE");
        AccumulatorPlugin variance = reg.requirePlugin("VARIANCE");
        AccumulatorPlugin stddev = reg.requirePlugin("STDDEV");

        // Dataset: [10, 20, 30, 40] -> mean=25, var_pop=125, stddev_pop=sqrt(125)=11.18033989
        AccumulatorState s = stddev.createInitial();
        s = stddev.add(s, new BigDecimal("10"), 1000L);
        s = stddev.add(s, new BigDecimal("20"), 2000L);
        s = stddev.add(s, new BigDecimal("30"), 3000L);
        s = stddev.add(s, new BigDecimal("40"), 4000L);

        assertEquals(new BigDecimal("100"), sum.getResult(s));
        assertEquals(new BigDecimal("4"), count.getResult(s));
        assertEquals(new BigDecimal("25.00000000"), avg.getResult(s));
        assertEquals(new BigDecimal("10"), min.getResult(s));
        assertEquals(new BigDecimal("40"), max.getResult(s));
        assertEquals(new BigDecimal("40"), last.getResult(s));
        assertEquals(new BigDecimal("125.00000000"), variance.getResult(s));
        assertEquals(new BigDecimal("11.18033989"), stddev.getResult(s));

        // Retract 40 -> dataset becomes [10, 20, 30] -> mean=20, var_pop=200/3=66.66666667, max=30
        s = stddev.retract(s, new BigDecimal("40"), 4000L);
        assertEquals(new BigDecimal("60"), sum.getResult(s));
        assertEquals(new BigDecimal("3"), count.getResult(s));
        assertEquals(new BigDecimal("20.00000000"), avg.getResult(s));
        assertEquals(new BigDecimal("30"), max.getResult(s));
        assertEquals(new BigDecimal("66.66666667"), variance.getResult(s));

        // Verify Chan's parallel merge: merge([10, 20], [30, 40]) == [10, 20, 30, 40]
        AccumulatorState left = stddev.add(stddev.add(stddev.createInitial(), new BigDecimal("10"), 1L), new BigDecimal("20"), 2L);
        AccumulatorState right = stddev.add(stddev.add(stddev.createInitial(), new BigDecimal("30"), 3L), new BigDecimal("40"), 4L);
        AccumulatorState merged = stddev.merge(left, right);
        assertEquals(new BigDecimal("125.00000000"), variance.getResult(merged));
        assertEquals(new BigDecimal("11.18033989"), stddev.getResult(merged));
    }

    @Test
    void flinkMiniClusterExecutesT0StitchingWelfordStdDevRollingAndDoD() throws Exception {
        long day0 = 20_000L * DAY_MS; // exact UTC day boundary
        long cutoffT0 = day0 + 1000L;

        FeatureMetadataDto lifetimeFeat = buildFeature(
                101L, "feat_lifetime_t0", List.of("user_id"), "SUM", "LIFETIME", 0L, cutoffT0,
                """
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal
                import java.math.RoundingMode
                boolean filter(EventRow row) { 'fin_ledger'.equalsIgnoreCase(row.getTableName()) }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    return row.getDecimalOrDefault('amount', BigDecimal.ZERO).setScale(8, RoundingMode.HALF_UP)
                }
                BigDecimal postCompute(WindowView window) {
                    return window.getStitchedSum().setScale(8, RoundingMode.HALF_UP)
                }
                """
        );

        FeatureMetadataDto stddevFeat = buildFeature(
                102L, "feat_user_currency_stddev", List.of("user_id", "currency"), "STDDEV", "ROLLING", 7L * 86400L, null,
                """
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal
                import java.math.RoundingMode
                boolean filter(EventRow row) { 'fin_ledger'.equalsIgnoreCase(row.getTableName()) }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    return row.getDecimalOrDefault('amount', BigDecimal.ZERO).setScale(8, RoundingMode.HALF_UP)
                }
                BigDecimal postCompute(WindowView window) {
                    return window.getStdDev().setScale(8, RoundingMode.HALF_UP)
                }
                """
        );

        FeatureMetadataDto dodFeat = buildFeature(
                103L, "feat_user_dod", List.of("user_id"), "DOD", "PERIOD_COMPARE", 86400L, null,
                """
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal
                import java.math.RoundingMode
                boolean filter(EventRow row) { 'fin_ledger'.equalsIgnoreCase(row.getTableName()) }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    return row.getDecimalOrDefault('amount', BigDecimal.ZERO).setScale(8, RoundingMode.HALF_UP)
                }
                BigDecimal postCompute(WindowView window) {
                    return window.safeGrowthRate(window.getCurrentSum(), window.getBucketSum(1), 6)
                }
                """
        );

        FeatureMetadataDto rolling7dFeat = buildFeature(
                104L, "feat_rolling_7d_sum", List.of("user_id"), "SUM", "ROLLING", 7L * 86400L, null,
                """
                import com.bdp.common.spi.lookup.LookupContext
                import com.bdp.common.spi.script.EventRow
                import com.bdp.common.spi.script.WindowView
                import java.math.BigDecimal
                import java.math.RoundingMode
                boolean filter(EventRow row) { 'fin_ledger'.equalsIgnoreCase(row.getTableName()) }
                Map<String, Object> lookup(EventRow row, LookupContext ctx) { [:] }
                BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {
                    return row.getDecimalOrDefault('amount', BigDecimal.ZERO).setScale(8, RoundingMode.HALF_UP)
                }
                BigDecimal postCompute(WindowView window) {
                    return window.getCurrentSum().setScale(8, RoundingMode.HALF_UP)
                }
                """
        );

        // Build deterministic Flink 2.3.1 MiniCluster job (parallelism 1 so broadcast precedes data deterministically)
        StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
        env.setParallelism(1);

        List<ControlBroadcastEvent> controls = List.of(
                ControlBroadcastEvent.featureUpsert(1L, 1L, lifetimeFeat),
                ControlBroadcastEvent.featureUpsert(2L, 1L, stddevFeat),
                ControlBroadcastEvent.featureUpsert(3L, 1L, dodFeat),
                ControlBroadcastEvent.featureUpsert(4L, 1L, rolling7dFeat)
        );

        // Delayed data events so BroadcastState is populated before main elements arrive in MiniCluster
        List<UnifiedEvent> events = List.of(
                // 1) Before T0 (day0 + 500ms) -> MUST BE IGNORED by lifetimeFeat, included in Day 0 bucket for DoD/rolling
                ledgerEvent("U1", "BTC", "100", day0 + 500L, ChangeKind.INSERT),
                // 2) Exactly at T0 (day0 + 1000ms) -> MUST BE IGNORED by lifetimeFeat!
                ledgerEvent("U1", "BTC", "50", cutoffT0, ChangeKind.INSERT),
                // 3) After T0 on Day 0 (day0 + 2000ms): +10 -> lifetime rt_delta=10
                ledgerEvent("U1", "BTC", "10", day0 + 2000L, ChangeKind.INSERT),
                // 4) Canal UPDATE on Day 0: -10 then +30 -> net lifetime rt_delta=30, Day 0 sum=180
                ledgerEvent("U1", "BTC", "10", day0 + 2000L, ChangeKind.UPDATE_BEFORE),
                ledgerEvent("U1", "BTC", "30", day0 + 2000L, ChangeKind.UPDATE_AFTER),
                // 5) Day 1 (+1 day): +270 -> Day 1 sum=270 vs Day 0 sum=180 -> DoD = (270 - 180) / 180 = 0.500000!
                ledgerEvent("U1", "BTC", "270", day0 + DAY_MS + 1000L, ChangeKind.INSERT),
                // 6) Day 8 (+8 days): +50 -> Day 0 falls OUTSIDE 7-day rolling window [Day 2..Day 8],
                //    so rolling7dSum = 50 (only Day 8 is inside [Day 2..Day 8]; Day 1 is 7 days earlier -> excluded!)
                ledgerEvent("U1", "BTC", "50", day0 + 8L * DAY_MS + 1000L, ChangeKind.INSERT)
        );

        // Note: For deterministic MiniCluster testing where broadcast must land before data, we feed
        // pre-seeded Broadcast + slow data source via FLIP-27 or delay map!
        DataStream<ControlBroadcastEvent> controlStream = env.fromData(controls);
        DataStream<UnifiedEvent> delayedDataStream = env.fromData(events)
                .map(ev -> {
                    Thread.sleep(60L);
                    return ev;
                })
                .assignTimestampsAndWatermarks(WatermarkStrategy.noWatermarks());

        BroadcastStream<ControlBroadcastEvent> broadcastControl = controlStream.broadcast(
                BroadcastStateDescriptors.FEATURE_META_STATE,
                BroadcastStateDescriptors.DATASOURCE_META_STATE
        );

        DataStream<RoutedFeatureEvent> routed = delayedDataStream
                .connect(broadcastControl)
                .process(new DynamicDimensionFanoutFunction());

        BaselineLoader testBaseline = BaselineLoader.inMemory(Map.of(
                "feat_lifetime_t0|user_id=U1", new BigDecimal("1000.00000000")
        ));

        DataStream<FeatureOutputRecord> resultsStream = routed
                .keyBy(RoutedFeatureEvent::getRoutingKey)
                .connect(broadcastControl)
                .process(new DynamicFeatureComputeFunction("minicluster-test-job", 3, 30L, testBaseline, null));

        List<FeatureOutputRecord> outputs = new ArrayList<>();
        try (var iter = resultsStream.executeAndCollect()) {
            while (iter.hasNext()) {
                outputs.add(iter.next());
            }
        }

        // Group outputs by featureCode in arrival order
        Map<String, List<FeatureOutputRecord>> byFeature = new LinkedHashMap<>();
        for (FeatureOutputRecord rec : outputs) {
            byFeature.computeIfAbsent(rec.getFeatureCode(), k -> new ArrayList<>()).add(rec);
        }

        // 1) Verify LIFETIME T0 cutoff stitching:
        //    Baseline = 1000. Ignored: 100 (< T0), 50 (== T0).
        //    Accepted (> T0): +10, -10, +30, +270, +50 -> rtDelta = 350, finalVal = 1350.00000000!
        List<FeatureOutputRecord> lifetimeOuts = byFeature.get("feat_lifetime_t0");
        assertNotNull(lifetimeOuts);
        assertEquals(5, lifetimeOuts.size(), "Events <= T0 must be strictly ignored (only 5 post-T0 events)");
        FeatureOutputRecord lastLifetime = lifetimeOuts.get(lifetimeOuts.size() - 1);
        assertEquals("user_id=U1", lastLifetime.getCompositeKey());
        assertEquals(0, new BigDecimal("1000.00000000").compareTo(lastLifetime.getBaseVal()));
        assertEquals(0, new BigDecimal("350.00000000").compareTo(lastLifetime.getRtDelta()));
        assertEquals(0, new BigDecimal("1350.00000000").compareTo(lastLifetime.getFinalVal()));

        // 2) Verify DoD cross-time-bucket comparison on Day 1 (6th event in stream):
        //    Day 0 sum = 100 + 50 + 10 - 10 + 30 = 180; Day 1 sum = 270 -> DoD = (270 - 180) / 180 = 0.500000
        List<FeatureOutputRecord> dodOuts = byFeature.get("feat_user_dod");
        assertNotNull(dodOuts);
        FeatureOutputRecord day1Dod = dodOuts.get(5);
        assertEquals(new BigDecimal("0.500000"), day1Dod.getFinalVal());

        // 3) Verify 7-day rolling window eviction on Day 8:
        //    Active window on Day 8 is [Day 2 .. Day 8]; Day 0 & Day 1 buckets are outside -> sum = 50.00000000!
        List<FeatureOutputRecord> rollingOuts = byFeature.get("feat_rolling_7d_sum");
        assertNotNull(rollingOuts);
        // On Day 1 (index 5), both Day 0 (180) and Day 1 (270) are inside 7-day rolling window -> 450
        assertEquals(0, new BigDecimal("450.00000000").compareTo(rollingOuts.get(5).getFinalVal()));
        // On Day 8 (index 6), Day 0 and Day 1 rolled out -> 50
        assertEquals(0, new BigDecimal("50.00000000").compareTo(rollingOuts.get(6).getFinalVal()));

        // 4) Verify Welford STDDEV on composite dimension ["user_id", "currency"] on Day 1:
        //    Values in [Day 0..Day 1] after retract: [100, 50, 30, 270]
        //    Mean = 112.5, Var_pop = ((100-112.5)^2 + (50-112.5)^2 + (30-112.5)^2 + (270-112.5)^2) / 4
        //                          = (156.25 + 3906.25 + 6806.25 + 24806.25) / 4 = 35675 / 4 = 8918.75
        //    StdDev_pop = sqrt(8918.75) = 94.43913384
        List<FeatureOutputRecord> stddevOuts = byFeature.get("feat_user_currency_stddev");
        assertNotNull(stddevOuts);
        FeatureOutputRecord day1Std = stddevOuts.get(5);
        assertEquals("user_id=U1#currency=BTC", day1Std.getCompositeKey());
        BigDecimal expectedStd = new BigDecimal("8918.75").sqrt(BuiltInAccumulators.SQRT_MC)
                .setScale(8, RoundingMode.HALF_UP);
        assertEquals(0, expectedStd.compareTo(day1Std.getFinalVal()),
                "Expected Welford stddev=" + expectedStd + ", actual=" + day1Std.getFinalVal());
    }

    @Test
    void verifiesStdDevAndDoDEdgeCasesIncludingSingleSampleIdenticalValuesRetractZeroPrevAndDayGap() {
        AccumulatorRegistry reg = BuiltInAccumulators.createDefaultRegistry();
        AccumulatorPlugin stddev = reg.requirePlugin("STDDEV");

        // Edge 1: Empty state -> 0
        AccumulatorState empty = stddev.createInitial();
        assertEquals(0, BigDecimal.ZERO.compareTo(stddev.getResult(empty)));

        // Edge 2: Single sample -> STDDEV_POP = 0
        AccumulatorState single = stddev.add(stddev.createInitial(), new BigDecimal("25000.00"), 1_000L);
        assertEquals(0, BigDecimal.ZERO.compareTo(stddev.getResult(single)));

        // Edge 3: Identical values [100, 100, 100] -> STDDEV_POP = 0
        AccumulatorState identical = stddev.createInitial();
        identical = stddev.add(identical, new BigDecimal("100"), 1_000L);
        identical = stddev.add(identical, new BigDecimal("100"), 2_000L);
        identical = stddev.add(identical, new BigDecimal("100"), 3_000L);
        assertEquals(0, BigDecimal.ZERO.compareTo(stddev.getResult(identical)));

        // Edge 4: Exact match against Doris STDDEV_POP on live-like dataset [100000, 4000, 50000, 8000]
        // Mean = 40500; sum((x - 40500)^2) = 59500^2 + (-36500)^2 + 9500^2 + (-32500)^2 = 6019000000
        // Var_pop = 1504750000; StdDev_pop = 38791.10722833... wait: let's compute exact BigDecimal!
        AccumulatorState liveLike = stddev.createInitial();
        liveLike = stddev.add(liveLike, new BigDecimal("100000"), 1_000L);
        liveLike = stddev.add(liveLike, new BigDecimal("4000"), 2_000L);
        liveLike = stddev.add(liveLike, new BigDecimal("50000"), 3_000L);
        liveLike = stddev.add(liveLike, new BigDecimal("8000"), 4_000L);
        BigDecimal mean = new BigDecimal("40500");
        BigDecimal expectedVar = new BigDecimal("100000").subtract(mean).pow(2)
                .add(new BigDecimal("4000").subtract(mean).pow(2))
                .add(new BigDecimal("50000").subtract(mean).pow(2))
                .add(new BigDecimal("8000").subtract(mean).pow(2))
                .divide(BigDecimal.valueOf(4), BuiltInAccumulators.INTERNAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal expectedStd = expectedVar.sqrt(BuiltInAccumulators.SQRT_MC).setScale(8, RoundingMode.HALF_UP);
        assertEquals(0, expectedStd.compareTo(stddev.getResult(liveLike)));

        // Edge 5: Retract down to 1 element -> 0; retract down to 0 elements -> 0
        AccumulatorState two = stddev.add(stddev.add(stddev.createInitial(), new BigDecimal("10"), 1L), new BigDecimal("30"), 2L);
        assertEquals(0, new BigDecimal("10.00000000").compareTo(stddev.getResult(two)));
        two = stddev.retract(two, new BigDecimal("30"), 2L);
        assertEquals(0, BigDecimal.ZERO.compareTo(stddev.getResult(two)));
        two = stddev.retract(two, new BigDecimal("10"), 1L);
        assertEquals(0, BigDecimal.ZERO.compareTo(stddev.getResult(two)));

        // Edge 6: DoD cross-day bucket edge cases (prev=0 zero-guard, positive growth, negative growth, drop-to-zero, day gap)
        long day0 = 20_000L * DAY_MS;
        Map<Long, AccumulatorState> buckets = new LinkedHashMap<>();
        buckets.put(day0, stddev.add(stddev.createInitial(), new BigDecimal("200"), day0 + 100L));

        // 6a: No prior day (Day -1 = 0) -> safeGrowthRate = 0.000000
        var viewDay0 = com.bdp.flink.accumulator.TimeBucketWindowView.build(
                "PERIOD_COMPARE", "DOD", 86400L, BigDecimal.ZERO, buckets, day0 + 100L);
        assertEquals(new BigDecimal("0.000000"), viewDay0.safeGrowthRate(viewDay0.getCurrentSum(), viewDay0.getBucketSum(1), 6));

        // 6b: Negative growth on Day 1 (curr=100, prev=200) -> -0.500000
        buckets.put(day0 + DAY_MS, stddev.add(stddev.createInitial(), new BigDecimal("100"), day0 + DAY_MS + 100L));
        var viewDay1 = com.bdp.flink.accumulator.TimeBucketWindowView.build(
                "PERIOD_COMPARE", "DOD", 86400L, BigDecimal.ZERO, buckets, day0 + DAY_MS + 100L);
        assertEquals(new BigDecimal("-0.500000"), viewDay1.safeGrowthRate(viewDay1.getCurrentSum(), viewDay1.getBucketSum(1), 6));

        // 6c: Drop to zero on Day 2 (curr=0 after retraction, prev=100) -> -1.000000
        AccumulatorState day2Retracted = stddev.retract(
                stddev.add(stddev.createInitial(), new BigDecimal("50"), day0 + 2 * DAY_MS + 10L),
                new BigDecimal("50"), day0 + 2 * DAY_MS + 20L);
        buckets.put(day0 + 2 * DAY_MS, day2Retracted);
        var viewDay2 = com.bdp.flink.accumulator.TimeBucketWindowView.build(
                "PERIOD_COMPARE", "DOD", 86400L, BigDecimal.ZERO, buckets, day0 + 2 * DAY_MS + 20L);
        assertEquals(new BigDecimal("-1.000000"), viewDay2.safeGrowthRate(viewDay2.getCurrentSum(), viewDay2.getBucketSum(1), 6));

        // 6d: Day gap on Day 4 (Day 3 missing -> prev=0, curr=300) -> 0.000000 (zero-division guarded)
        buckets.put(day0 + 4 * DAY_MS, stddev.add(stddev.createInitial(), new BigDecimal("300"), day0 + 4 * DAY_MS + 10L));
        var viewDay4 = com.bdp.flink.accumulator.TimeBucketWindowView.build(
                "PERIOD_COMPARE", "DOD", 86400L, BigDecimal.ZERO, buckets, day0 + 4 * DAY_MS + 10L);
        assertEquals(new BigDecimal("0.000000"), viewDay4.safeGrowthRate(viewDay4.getCurrentSum(), viewDay4.getBucketSum(1), 6));
    }

    private FeatureMetadataDto buildFeature(long id,
                                            String code,
                                            List<String> dims,
                                            String metricType,
                                            String windowType,
                                            Long winSec,
                                            Long cutoffTs,
                                            String script) {
        FeatureMetadataDto dto = new FeatureMetadataDto();
        dto.setId(id);
        dto.setFeatureCode(code);
        dto.setFeatureName(code);
        dto.setVersion(1);
        dto.setDatasourceId(10L);
        dto.setSourceTable("fin_ledger");
        dto.setDimensions(dims);
        dto.setMetricType(metricType);
        dto.setWindowType(windowType);
        dto.setWindowSizeSeconds(winSec);
        dto.setCutoffTs(cutoffTs);
        dto.setStorageType("DORIS");
        dto.setTargetTable("ads_bdp_feature_result");
        dto.setGroovyScript(script);
        dto.setStatus(0);
        dto.setBackfillStatus("READY");
        return dto;
    }

    private UnifiedEvent ledgerEvent(String userId, String currency, String amount, long eventTimeMs, ChangeKind kind) {
        return new UnifiedEvent(
                10L, "fin_db", "fin_ledger", kind, eventTimeMs,
                Map.of("user_id", userId, "currency", currency, "amount", amount),
                Map.of()
        );
    }
}
