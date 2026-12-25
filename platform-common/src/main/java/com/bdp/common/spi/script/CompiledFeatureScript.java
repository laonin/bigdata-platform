package com.bdp.common.spi.script;

import com.bdp.common.spi.lookup.LookupContext;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Standard four-stage contract implemented by every compiled Groovy feature script.
 */
public interface CompiledFeatureScript extends AutoCloseable {

    String getFeatureCode();

    int getVersion();

    /**
     * Stage 1: Row-level predicate filter.
     */
    boolean filter(EventRow row);

    /**
     * Stage 2: Sandboxed external dimension enrichment via LookupContext (e.g. HBase cached hot-lookup).
     */
    Map<String, Object> lookup(EventRow row, LookupContext ctx);

    /**
     * Stage 3: High-precision metric extraction using BigDecimal and explicit RoundingMode.
     */
    BigDecimal extractMetric(EventRow row, Map<String, Object> enriched);

    /**
     * Stage 4: Post-aggregation calculation over stateful accumulators and time buckets.
     */
    BigDecimal postCompute(WindowView window);

    @Override
    default void close() {
        // Subclasses with dedicated ClassLoaders override to release resources
    }
}
