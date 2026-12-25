package com.bdp.common.spi.accumulator;

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Serializable accumulator state designed for Flink MapState time-bucket storage.
 * Supports SUM, COUNT, MIN, MAX, LAST_VALUE, and Welford online VARIANCE/STDDEV in O(1) space per bucket.
 */
public class AccumulatorState implements Serializable {
    private static final long serialVersionUID = 1L;

    private long count;
    private BigDecimal sum = BigDecimal.ZERO;
    private BigDecimal min;
    private BigDecimal max;
    private BigDecimal mean = BigDecimal.ZERO;
    private BigDecimal m2 = BigDecimal.ZERO;
    private BigDecimal lastValue;
    private long lastEventTimeMs;
    private Map<String, Object> extensions = new LinkedHashMap<>();

    public long getCount() {
        return count;
    }

    public void setCount(long count) {
        this.count = count;
    }

    public BigDecimal getSum() {
        return sum;
    }

    public void setSum(BigDecimal sum) {
        this.sum = sum == null ? BigDecimal.ZERO : sum;
    }

    public BigDecimal getMin() {
        return min;
    }

    public void setMin(BigDecimal min) {
        this.min = min;
    }

    public BigDecimal getMax() {
        return max;
    }

    public void setMax(BigDecimal max) {
        this.max = max;
    }

    public BigDecimal getMean() {
        return mean;
    }

    public void setMean(BigDecimal mean) {
        this.mean = mean == null ? BigDecimal.ZERO : mean;
    }

    public BigDecimal getM2() {
        return m2;
    }

    public void setM2(BigDecimal m2) {
        this.m2 = m2 == null ? BigDecimal.ZERO : m2;
    }

    public BigDecimal getLastValue() {
        return lastValue;
    }

    public void setLastValue(BigDecimal lastValue) {
        this.lastValue = lastValue;
    }

    public long getLastEventTimeMs() {
        return lastEventTimeMs;
    }

    public void setLastEventTimeMs(long lastEventTimeMs) {
        this.lastEventTimeMs = lastEventTimeMs;
    }

    public Map<String, Object> getExtensions() {
        return extensions;
    }

    public void setExtensions(Map<String, Object> extensions) {
        this.extensions = extensions == null ? new LinkedHashMap<>() : new LinkedHashMap<>(extensions);
    }
}
