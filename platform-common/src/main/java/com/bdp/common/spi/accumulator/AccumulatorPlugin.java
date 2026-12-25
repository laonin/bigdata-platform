package com.bdp.common.spi.accumulator;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * SPI #5: Pluggable stateful statistical accumulator plugin
 * (SUM, COUNT, MIN, MAX, LAST_VALUE, VARIANCE, STDDEV, extensible to HyperLogLog/Quantile/Bitmap).
 */
public interface AccumulatorPlugin extends Serializable {

    /**
     * Metric / accumulator type identifier, e.g. "SUM", "VARIANCE", "STDDEV".
     */
    String type();

    AccumulatorState createInitial();

    AccumulatorState add(AccumulatorState state, BigDecimal value, long eventTimeMs);

    /**
     * Applies changelog retraction (-U / -D) when supported by the accumulator.
     */
    AccumulatorState retract(AccumulatorState state, BigDecimal value, long eventTimeMs);

    BigDecimal getResult(AccumulatorState state);

    AccumulatorState merge(AccumulatorState left, AccumulatorState right);
}
