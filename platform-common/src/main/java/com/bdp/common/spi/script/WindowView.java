package com.bdp.common.spi.script;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Standardized stateful statistical window view passed into Groovy postCompute(WindowView) stage.
 * Backed by Flink time-bucketed MapState + AccumulatorRegistry in Phase 3.
 */
public interface WindowView {

    BigDecimal getBaseValue();

    BigDecimal getCurrentSum();

    long getCurrentCount();

    BigDecimal getCurrentMin();

    BigDecimal getCurrentMax();

    BigDecimal getMean();

    /**
     * Online sample/population variance computed via Welford's algorithm.
     */
    BigDecimal getVariance();

    /**
     * Online standard deviation computed via Welford's algorithm.
     */
    BigDecimal getStdDev();

    /**
     * Returns aggregated sum for a historical offset bucket (e.g. previous day, previous month, previous year).
     * offsetBuckets = 1 means previous bucket (DoD/MoM), offsetBuckets = 365/12 means YoY depending on bucket granularity.
     */
    BigDecimal getBucketSum(int offsetBuckets);

    /**
     * Safe growth rate calculation: (current - previous) / previous with zero-division guard.
     */
    default BigDecimal safeGrowthRate(BigDecimal current, BigDecimal previous, int scale) {
        BigDecimal cur = current == null ? BigDecimal.ZERO : current;
        if (previous == null || previous.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        }
        return cur.subtract(previous).divide(previous, scale, RoundingMode.HALF_UP);
    }

    /**
     * Stitched lifetime value: offline baseline (<= T0) + real-time delta (> T0).
     */
    default BigDecimal getStitchedSum() {
        BigDecimal base = getBaseValue() == null ? BigDecimal.ZERO : getBaseValue();
        BigDecimal rt = getCurrentSum() == null ? BigDecimal.ZERO : getCurrentSum();
        return base.add(rt);
    }
}
