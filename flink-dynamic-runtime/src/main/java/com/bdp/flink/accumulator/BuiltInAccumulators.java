package com.bdp.flink.accumulator;

import com.bdp.common.spi.accumulator.AccumulatorPlugin;
import com.bdp.common.spi.accumulator.AccumulatorRegistry;
import com.bdp.common.spi.accumulator.AccumulatorState;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.*;

/**
 * Task 3.4: Built-in pluggable statistical AccumulatorPlugin suite registered into AccumulatorRegistry.
 *
 * Includes:
 *   - SUM, COUNT, AVG, MIN, MAX, LAST_VALUE (all supporting +I/-U/+U/-D retractions)
 *   - Welford online VARIANCE & STDDEV (and WELFORD_STATS) using high-precision BigDecimal (count, mean, m2)
 *     with Chan's parallel merge algorithm and exact reverse-Welford retraction!
 *   - Unified CompositeAccumulatorHelper updating all statistics in O(1) space per time bucket.
 */
public final class BuiltInAccumulators {

    public static final int INTERNAL_SCALE = 16;
    public static final int OUTPUT_SCALE = 8;
    public static final MathContext SQRT_MC = MathContext.DECIMAL128;

    private BuiltInAccumulators() {
    }

    public static AccumulatorRegistry createDefaultRegistry() {
        AccumulatorRegistry registry = new AccumulatorRegistry();
        registry.register(new SumPlugin());
        registry.register(new CountPlugin());
        registry.register(new AvgPlugin());
        registry.register(new MinPlugin());
        registry.register(new MaxPlugin());
        registry.register(new LastValuePlugin());
        registry.register(new WelfordVariancePlugin("VARIANCE"));
        registry.register(new WelfordStdDevPlugin("STDDEV"));
        registry.register(new WelfordStdDevPlugin("WELFORD_STATS"));
        registry.register(new SumPlugin("TIME_BUCKET_SUM"));
        registry.register(new SumPlugin("DOD"));
        registry.register(new SumPlugin("MOM"));
        registry.register(new SumPlugin("YOY"));
        return registry;
    }

    /**
     * Updates ALL core stats on an AccumulatorState (count, sum, min, max, lastValue, Welford mean & m2)
     * so Groovy scripts and WindowView have consistent access to every metric in O(1) space.
     */
    public static AccumulatorState applyAdd(AccumulatorState state, BigDecimal rawValue, long eventTimeMs) {
        AccumulatorState s = state == null ? new AccumulatorState() : state;
        BigDecimal x = rawValue == null ? BigDecimal.ZERO : rawValue;

        long prevN = s.getCount();
        long nextN = prevN + 1L;
        s.setCount(nextN);
        s.setSum(s.getSum().add(x));

        // Min / Max tracking (with bounded value-count tracking for exact retract when needed)
        if (s.getMin() == null || x.compareTo(s.getMin()) < 0) {
            s.setMin(x);
        }
        if (s.getMax() == null || x.compareTo(s.getMax()) > 0) {
            s.setMax(x);
        }
        incrementValueFreq(s, x);

        // Last value by eventTimeMs
        if (eventTimeMs >= s.getLastEventTimeMs() || s.getLastValue() == null) {
            s.setLastValue(x);
            s.setLastEventTimeMs(eventTimeMs);
        }

        // High-precision Welford online update:
        //   delta = x - mean
        //   mean' = mean + delta / n'
        //   delta2 = x - mean'
        //   m2' = m2 + delta * delta2
        BigDecimal prevMean = prevN == 0 ? BigDecimal.ZERO : s.getMean();
        BigDecimal delta = x.subtract(prevMean);
        BigDecimal nextMean = prevMean.add(delta.divide(BigDecimal.valueOf(nextN), INTERNAL_SCALE, RoundingMode.HALF_UP));
        BigDecimal delta2 = x.subtract(nextMean);
        BigDecimal nextM2 = s.getM2().add(delta.multiply(delta2));
        if (nextM2.compareTo(BigDecimal.ZERO) < 0) {
            nextM2 = BigDecimal.ZERO;
        }
        s.setMean(nextMean);
        s.setM2(nextM2);
        return s;
    }

    /**
     * Applies changelog retraction (-U / -D) cleanly across count, sum, min, max, and reverse-Welford (mean, m2).
     */
    public static AccumulatorState applyRetract(AccumulatorState state, BigDecimal rawValue, long eventTimeMs) {
        if (state == null || state.getCount() <= 0) {
            return state == null ? new AccumulatorState() : state;
        }
        BigDecimal x = rawValue == null ? BigDecimal.ZERO : rawValue;
        long prevN = state.getCount();
        long nextN = prevN - 1L;

        decrementValueFreq(state, x);

        if (nextN <= 0) {
            state.setCount(0L);
            state.setSum(BigDecimal.ZERO);
            state.setMin(null);
            state.setMax(null);
            state.setMean(BigDecimal.ZERO);
            state.setM2(BigDecimal.ZERO);
            state.setLastValue(null);
            return state;
        }

        state.setCount(nextN);
        state.setSum(state.getSum().subtract(x));

        // Reverse Welford update:
        //   mean' = (n * mean - x) / (n - 1)
        //   m2'   = max(0, m2 - (x - mean) * (x - mean'))
        BigDecimal oldMean = state.getMean();
        BigDecimal newMean = oldMean.multiply(BigDecimal.valueOf(prevN))
                .subtract(x)
                .divide(BigDecimal.valueOf(nextN), INTERNAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal deltaOld = x.subtract(oldMean);
        BigDecimal deltaNew = x.subtract(newMean);
        BigDecimal newM2 = state.getM2().subtract(deltaOld.multiply(deltaNew));
        if (newM2.compareTo(BigDecimal.ZERO) < 0) {
            newM2 = BigDecimal.ZERO;
        }
        state.setMean(newMean);
        state.setM2(newM2);

        recomputeMinMaxFromFreq(state);
        return state;
    }

    /**
     * Merges two AccumulatorStates using Chan's parallel variance merge algorithm (exact for multi-bucket rolling windows).
     */
    public static AccumulatorState mergeStates(AccumulatorState a, AccumulatorState b) {
        if (a == null || a.getCount() == 0) {
            return b == null ? new AccumulatorState() : copyState(b);
        }
        if (b == null || b.getCount() == 0) {
            return copyState(a);
        }

        AccumulatorState merged = new AccumulatorState();
        long nA = a.getCount();
        long nB = b.getCount();
        long totalN = nA + nB;

        merged.setCount(totalN);
        merged.setSum(a.getSum().add(b.getSum()));

        if (a.getMin() == null) {
            merged.setMin(b.getMin());
        } else if (b.getMin() == null) {
            merged.setMin(a.getMin());
        } else {
            merged.setMin(a.getMin().min(b.getMin()));
        }

        if (a.getMax() == null) {
            merged.setMax(b.getMax());
        } else if (b.getMax() == null) {
            merged.setMax(a.getMax());
        } else {
            merged.setMax(a.getMax().max(b.getMax()));
        }

        if (b.getLastEventTimeMs() >= a.getLastEventTimeMs() && b.getLastValue() != null) {
            merged.setLastValue(b.getLastValue());
            merged.setLastEventTimeMs(b.getLastEventTimeMs());
        } else {
            merged.setLastValue(a.getLastValue());
            merged.setLastEventTimeMs(a.getLastEventTimeMs());
        }

        // Chan's parallel Welford merge:
        //   delta = meanB - meanA
        //   mean  = meanA + delta * (nB / totalN)
        //   m2    = m2A + m2B + delta^2 * (nA * nB / totalN)
        BigDecimal delta = b.getMean().subtract(a.getMean());
        BigDecimal nBDec = BigDecimal.valueOf(nB);
        BigDecimal nADec = BigDecimal.valueOf(nA);
        BigDecimal totalDec = BigDecimal.valueOf(totalN);

        BigDecimal mergedMean = a.getMean().add(
                delta.multiply(nBDec).divide(totalDec, INTERNAL_SCALE, RoundingMode.HALF_UP));
        BigDecimal crossTerm = delta.multiply(delta)
                .multiply(nADec)
                .multiply(nBDec)
                .divide(totalDec, INTERNAL_SCALE, RoundingMode.HALF_UP);
        BigDecimal mergedM2 = a.getM2().add(b.getM2()).add(crossTerm);
        if (mergedM2.compareTo(BigDecimal.ZERO) < 0) {
            mergedM2 = BigDecimal.ZERO;
        }
        merged.setMean(mergedMean);
        merged.setM2(mergedM2);
        return merged;
    }

    /**
     * Population variance (M2 / N) matching Doris VAR_POP semantics.
     */
    public static BigDecimal computePopulationVariance(AccumulatorState s) {
        if (s == null || s.getCount() <= 0) {
            return BigDecimal.ZERO.setScale(OUTPUT_SCALE, RoundingMode.HALF_UP);
        }
        BigDecimal m2 = s.getM2().compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : s.getM2();
        return m2.divide(BigDecimal.valueOf(s.getCount()), OUTPUT_SCALE, RoundingMode.HALF_UP);
    }

    /**
     * Population standard deviation (sqrt(M2 / N)) matching Doris STDDEV_POP semantics.
     */
    public static BigDecimal computePopulationStdDev(AccumulatorState s) {
        if (s == null || s.getCount() <= 0) {
            return BigDecimal.ZERO.setScale(OUTPUT_SCALE, RoundingMode.HALF_UP);
        }
        BigDecimal m2 = s.getM2().compareTo(BigDecimal.ZERO) < 0 ? BigDecimal.ZERO : s.getM2();
        BigDecimal varianceHighPrec = m2.divide(BigDecimal.valueOf(s.getCount()), INTERNAL_SCALE, RoundingMode.HALF_UP);
        if (varianceHighPrec.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO.setScale(OUTPUT_SCALE, RoundingMode.HALF_UP);
        }
        return varianceHighPrec.sqrt(SQRT_MC).setScale(OUTPUT_SCALE, RoundingMode.HALF_UP);
    }

    private static AccumulatorState copyState(AccumulatorState src) {
        AccumulatorState copy = new AccumulatorState();
        copy.setCount(src.getCount());
        copy.setSum(src.getSum());
        copy.setMin(src.getMin());
        copy.setMax(src.getMax());
        copy.setMean(src.getMean());
        copy.setM2(src.getM2());
        copy.setLastValue(src.getLastValue());
        copy.setLastEventTimeMs(src.getLastEventTimeMs());
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static void incrementValueFreq(AccumulatorState state, BigDecimal val) {
        Map<String, Long> freq = (Map<String, Long>) state.getExtensions()
                .computeIfAbsent("_freq", k -> new LinkedHashMap<String, Long>());
        if (freq.size() <= 4096) {
            String key = val.stripTrailingZeros().toPlainString();
            freq.merge(key, 1L, Long::sum);
        }
    }

    @SuppressWarnings("unchecked")
    private static void decrementValueFreq(AccumulatorState state, BigDecimal val) {
        Object raw = state.getExtensions().get("_freq");
        if (raw instanceof Map<?, ?> m) {
            Map<String, Long> freq = (Map<String, Long>) m;
            String key = val.stripTrailingZeros().toPlainString();
            Long c = freq.get(key);
            if (c != null) {
                if (c <= 1L) {
                    freq.remove(key);
                } else {
                    freq.put(key, c - 1L);
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void recomputeMinMaxFromFreq(AccumulatorState state) {
        Object raw = state.getExtensions().get("_freq");
        if (raw instanceof Map<?, ?> m && !m.isEmpty()) {
            BigDecimal min = null;
            BigDecimal max = null;
            for (Object k : m.keySet()) {
                BigDecimal v = new BigDecimal(String.valueOf(k));
                if (min == null || v.compareTo(min) < 0) min = v;
                if (max == null || v.compareTo(max) > 0) max = v;
            }
            state.setMin(min);
            state.setMax(max);
        }
    }

    // ==================== Built-in Plugin Implementations ====================

    private abstract static class BasePlugin implements AccumulatorPlugin {
        private static final long serialVersionUID = 1L;
        private final String pluginType;

        BasePlugin(String pluginType) {
            this.pluginType = pluginType;
        }

        @Override
        public String type() { return pluginType; }

        @Override
        public AccumulatorState createInitial() { return new AccumulatorState(); }

        @Override
        public AccumulatorState add(AccumulatorState state, BigDecimal value, long eventTimeMs) {
            return applyAdd(state, value, eventTimeMs);
        }

        @Override
        public AccumulatorState retract(AccumulatorState state, BigDecimal value, long eventTimeMs) {
            return applyRetract(state, value, eventTimeMs);
        }

        @Override
        public AccumulatorState merge(AccumulatorState left, AccumulatorState right) {
            return mergeStates(left, right);
        }
    }

    public static class SumPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public SumPlugin() { super("SUM"); }
        public SumPlugin(String alias) { super(alias); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return state == null ? BigDecimal.ZERO : state.getSum();
        }
    }

    public static class CountPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public CountPlugin() { super("COUNT"); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return state == null ? BigDecimal.ZERO : BigDecimal.valueOf(state.getCount());
        }
    }

    public static class AvgPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public AvgPlugin() { super("AVG"); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            if (state == null || state.getCount() <= 0) {
                return BigDecimal.ZERO.setScale(OUTPUT_SCALE, RoundingMode.HALF_UP);
            }
            return state.getSum().divide(BigDecimal.valueOf(state.getCount()), OUTPUT_SCALE, RoundingMode.HALF_UP);
        }
    }

    public static class MinPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public MinPlugin() { super("MIN"); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return (state == null || state.getMin() == null) ? BigDecimal.ZERO : state.getMin();
        }
    }

    public static class MaxPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public MaxPlugin() { super("MAX"); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return (state == null || state.getMax() == null) ? BigDecimal.ZERO : state.getMax();
        }
    }

    public static class LastValuePlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public LastValuePlugin() { super("LAST_VALUE"); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return (state == null || state.getLastValue() == null) ? BigDecimal.ZERO : state.getLastValue();
        }
    }

    public static class WelfordVariancePlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public WelfordVariancePlugin(String name) { super(name); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return computePopulationVariance(state);
        }
    }

    public static class WelfordStdDevPlugin extends BasePlugin {
        private static final long serialVersionUID = 1L;
        public WelfordStdDevPlugin(String name) { super(name); }

        @Override
        public BigDecimal getResult(AccumulatorState state) {
            return computePopulationStdDev(state);
        }
    }
}
