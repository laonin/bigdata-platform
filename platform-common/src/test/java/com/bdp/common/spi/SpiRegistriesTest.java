package com.bdp.common.spi;

import com.bdp.common.domain.ComponentType;
import com.bdp.common.domain.UnifiedEvent;
import com.bdp.common.spi.accumulator.AccumulatorPlugin;
import com.bdp.common.spi.accumulator.AccumulatorRegistry;
import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.common.spi.lookup.DimensionLookupProvider;
import com.bdp.common.spi.lookup.DimensionLookupRegistry;
import com.bdp.common.spi.ops.ComponentHealthReport;
import com.bdp.common.spi.ops.ComponentInstanceSpec;
import com.bdp.common.spi.ops.ComponentOpsProvider;
import com.bdp.common.spi.ops.ComponentOpsRegistry;
import com.bdp.common.spi.parser.EventFormatParser;
import com.bdp.common.spi.parser.EventFormatParserRegistry;
import com.bdp.common.spi.script.CompiledFeatureScript;
import com.bdp.common.spi.script.ScriptEngineAdapter;
import com.bdp.common.spi.script.ScriptEngineRegistry;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.common.spi.storage.FeatureOutputRecord;
import com.bdp.common.spi.storage.FeatureStorageSink;
import com.bdp.common.spi.storage.FeatureStorageSinkRegistry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class SpiRegistriesTest {

    @Test
    void allSixSpiRegistriesSupportPluginRegistrationAndResolution() {
        // 1. ComponentOpsRegistry
        ComponentOpsRegistry opsRegistry = new ComponentOpsRegistry();
        opsRegistry.register(new ComponentOpsProvider() {
            @Override
            public ComponentType supportedType() {
                return ComponentType.KAFKA;
            }

            @Override
            public ComponentHealthReport checkHealth(ComponentInstanceSpec spec) {
                ComponentHealthReport r = new ComponentHealthReport();
                r.setStatus("UP");
                return r;
            }
        });
        assertEquals("UP", opsRegistry.requireProvider(ComponentType.KAFKA).checkHealth(new ComponentInstanceSpec()).getStatus());

        // 2. EventFormatParserRegistry
        EventFormatParserRegistry parserRegistry = new EventFormatParserRegistry();
        parserRegistry.register(new EventFormatParser() {
            @Override
            public String formatName() {
                return "flat-json";
            }

            @Override
            public List<UnifiedEvent> parse(long datasourceId, byte[] payload, Map<String, Object> parserConfig) {
                return List.of();
            }
        });
        assertTrue(parserRegistry.getParser("FLAT_JSON").isPresent());

        // 3. DimensionLookupRegistry
        DimensionLookupRegistry lookupRegistry = new DimensionLookupRegistry();
        lookupRegistry.registerProvider(new DimensionLookupProvider() {
            @Override
            public String providerType() {
                return "HBASE_LOOKUP";
            }

            @Override
            public void registerOrUpdate(long datasourceId, String datasourceCode, int version, Map<String, Object> config) {
            }

            @Override
            public Optional<Map<String, Object>> lookup(String tableOrCode, String lookupKey) {
                return Optional.of(Map.of("rate_usd", "65000.50"));
            }

            @Override
            public boolean supportsTable(String tableOrCode) {
                return true;
            }

            @Override
            public void close() {
            }
        });
        assertEquals(new BigDecimal("65000.50"),
                lookupRegistry.lookupHBaseDecimal("dim_fx_rate", "BTC", "rate_usd", BigDecimal.ZERO));

        // 4. ScriptEngineRegistry
        ScriptEngineRegistry scriptRegistry = new ScriptEngineRegistry();
        scriptRegistry.register(new ScriptEngineAdapter() {
            @Override
            public String engineType() {
                return "GROOVY";
            }

            @Override
            public ScriptValidationResult validate(String sourceCode) {
                return ScriptValidationResult.passed();
            }

            @Override
            public CompiledFeatureScript compile(String featureCode, int version, String sourceCode) {
                return null;
            }
        });
        assertTrue(scriptRegistry.requireAdapter("groovy").validate("").isValid());

        // 5. AccumulatorRegistry
        AccumulatorRegistry accRegistry = new AccumulatorRegistry();
        accRegistry.register(new AccumulatorPlugin() {
            @Override
            public String type() {
                return "SUM";
            }

            @Override
            public AccumulatorState createInitial() {
                return new AccumulatorState();
            }

            @Override
            public AccumulatorState add(AccumulatorState state, BigDecimal value, long eventTimeMs) {
                state.setSum(state.getSum().add(value));
                return state;
            }

            @Override
            public AccumulatorState retract(AccumulatorState state, BigDecimal value, long eventTimeMs) {
                state.setSum(state.getSum().subtract(value));
                return state;
            }

            @Override
            public BigDecimal getResult(AccumulatorState state) {
                return state.getSum();
            }

            @Override
            public AccumulatorState merge(AccumulatorState left, AccumulatorState right) {
                left.setSum(left.getSum().add(right.getSum()));
                return left;
            }
        });
        AccumulatorPlugin sum = accRegistry.requirePlugin("sum");
        AccumulatorState state = sum.add(sum.createInitial(), new BigDecimal("12.34"), 1L);
        assertEquals(new BigDecimal("12.34"), sum.getResult(state));

        // 6. FeatureStorageSinkRegistry
        FeatureStorageSinkRegistry sinkRegistry = new FeatureStorageSinkRegistry();
        sinkRegistry.register(new FeatureStorageSink() {
            @Override
            public String storageType() {
                return "DORIS";
            }

            @Override
            public void open(Map<String, Object> sinkConfig) {
            }

            @Override
            public void writeFeature(FeatureOutputRecord record) {
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        assertTrue(sinkRegistry.getSink("doris").isPresent());
    }
}
