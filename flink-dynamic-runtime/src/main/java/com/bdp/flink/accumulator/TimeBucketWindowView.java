package com.bdp.flink.accumulator;

import com.bdp.common.spi.accumulator.AccumulatorState;
import com.bdp.common.spi.script.WindowView;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.Map;

/**
 * Task 3.4: Time-bucketed WindowView implementation supporting:
 *   - LIFETIME stitching (baseValue + real-time delta)
 *   - ROLLING / TUMBLING multi-bucket merging via Chan's parallel Welford merge
 *   - PERIOD_COMPARE cross-bucket lookup for DoD (offset=1 day), MoM (offset=1 period), YoY (offset=12 periods)
 */
public class TimeBucketWindowView implements WindowView {

    private final BigDecimal baseValue;
    private final long historicalCount;
    private final AccumulatorState activeAggregate;
    private final Map<Long, AccumulatorState> allBuckets;
    private final long currentBucketEpochMs;
    private final long bucketDurationMs;

    public TimeBucketWindowView(BigDecimal baseValue,
                                AccumulatorState activeAggregate,
                                Map<Long, AccumulatorState> allBuckets,
                                long currentBucketEpochMs,
                                long bucketDurationMs) {
        this(baseValue, activeAggregate, allBuckets, currentBucketEpochMs, bucketDurationMs, 0L);
    }

    private TimeBucketWindowView(BigDecimal baseValue, AccumulatorState activeAggregate,
                                 Map<Long, AccumulatorState> allBuckets, long currentBucketEpochMs,
                                 long bucketDurationMs, long historicalCount) {
        this.historicalCount = historicalCount;
        this.baseValue = baseValue == null ? BigDecimal.ZERO : baseValue;
        this.activeAggregate = activeAggregate == null ? new AccumulatorState() : activeAggregate;
        this.allBuckets = allBuckets == null ? Collections.emptyMap() : allBuckets;
        this.currentBucketEpochMs = currentBucketEpochMs;
        this.bucketDurationMs = Math.max(1L, bucketDurationMs);
    }

    /**
     * Resolves bucket granularity based on windowType, metricType, and windowSizeSeconds:
     *   - LIFETIME: single bucket epoch = 0L
     *   - DOD: 1-day buckets (86,400,000 ms)
     *   - MOM / YOY: 30-day buckets (2,592,000,000 ms) so offsetBuckets=1 is MoM and offsetBuckets=12 is YoY
     *   - ROLLING: 1-hour buckets for <= 24h windows, 1-day buckets for > 24h windows (e.g., 7-day / 30-day rolling)
     *   - TUMBLING: windowSizeSeconds * 1000L
     */
    public static long resolveBucketDurationMs(String windowType, String metricType, Long windowSizeSeconds) {
        String wt = windowType == null ? "LIFETIME" : windowType.trim().toUpperCase();
        String mt = metricType == null ? "SUM" : metricType.trim().toUpperCase();
        long winSec = (windowSizeSeconds == null || windowSizeSeconds <= 0) ? 86400L : windowSizeSeconds;

        if ("LIFETIME".equals(wt)) {
            return 0L; // Special sentinel for single lifetime bucket
        }
        if ("DOD".equals(mt)) {
            return 86_400_000L;
        }
        if ("MOM".equals(mt) || "YOY".equals(mt)) {
            return 30L * 86_400_000L;
        }
        if ("TUMBLING".equals(wt)) {
            return winSec * 1000L;
        }
        // ROLLING window
        if (winSec <= 3600L) {
            return 60_000L; // 1-minute buckets for <= 1h rolling window
        }
        if (winSec <= 86400L) {
            return 3_600_000L; // 1-hour buckets for <= 1d rolling window
        }
        return 86_400_000L; // 1-day buckets for multi-day rolling window (e.g. 7d, 30d)
    }

    public static long computeBucketEpoch(long eventTimeMs, long bucketDurationMs) {
        if (bucketDurationMs <= 0L) {
            return 0L;
        }
        return Math.floorDiv(eventTimeMs, bucketDurationMs) * bucketDurationMs;
    }

    /**
     * Builds a WindowView by merging buckets in the active window (or using current bucket for PERIOD_COMPARE/TUMBLING).
     */
    public static TimeBucketWindowView build(String windowType,
                                             String metricType,
                                             Long windowSizeSeconds,
                                             BigDecimal baseValue,
                                             Map<Long, AccumulatorState> buckets,
                                             long currentEventTimeMs) {
        long bucketDurMs = resolveBucketDurationMs(windowType, metricType, windowSizeSeconds);
        long currentBucket = computeBucketEpoch(currentEventTimeMs, bucketDurMs);
        String wt = windowType == null ? "LIFETIME" : windowType.trim().toUpperCase();

        AccumulatorState aggregate;
        if ("LIFETIME".equals(wt)) {
            aggregate = buckets.getOrDefault(0L, new AccumulatorState());
        } else if ("PERIOD_COMPARE".equals(wt) || "TUMBLING".equals(wt)) {
            aggregate = buckets.getOrDefault(currentBucket, new AccumulatorState());
        } else {
            // ROLLING: merge all buckets within [currentBucket - windowDuration + bucketDurMs, currentBucket]
            long winMs = ((windowSizeSeconds == null || windowSizeSeconds <= 0) ? 86400L : windowSizeSeconds) * 1000L;
            long minBucket = currentBucket - Math.max(0L, winMs - bucketDurMs);
            AccumulatorState merged = new AccumulatorState();
            for (Map.Entry<Long, AccumulatorState> e : buckets.entrySet()) {
                long b = e.getKey();
                if (b >= minBucket && b <= currentBucket) {
                    merged = BuiltInAccumulators.mergeStates(merged, e.getValue());
                }
            }
            aggregate = merged;
        }

        long historicalCount = "LIFETIME".equals(wt) && "COUNT".equalsIgnoreCase(metricType) && baseValue != null
                ? baseValue.longValueExact() : 0L;
        // COUNT consumes its scalar baseline here. Expose only the remaining baseline to scripts:
        // both legacy getCurrentCount() and base + getCurrentCount() templates then stitch once.
        BigDecimal remainingBase = "COUNT".equalsIgnoreCase(metricType) ? BigDecimal.ZERO : baseValue;
        return new TimeBucketWindowView(remainingBase, aggregate, buckets, currentBucket, bucketDurMs, historicalCount);
    }

    @Override
    public BigDecimal getBaseValue() {
        return baseValue;
    }

    @Override
    public BigDecimal getCurrentSum() {
        return activeAggregate.getSum();
    }

    @Override
    public long getCurrentCount() {
        return Math.addExact(historicalCount, getRealtimeCount());
    }

    public long getRealtimeCount() {
        return activeAggregate.getCount();
    }

    @Override
    public BigDecimal getCurrentMin() {
        return activeAggregate.getMin();
    }

    @Override
    public BigDecimal getCurrentMax() {
        return activeAggregate.getMax();
    }

    @Override
    public BigDecimal getMean() {
        if (activeAggregate.getCount() <= 0) {
            return BigDecimal.ZERO.setScale(BuiltInAccumulators.OUTPUT_SCALE, RoundingMode.HALF_UP);
        }
        return activeAggregate.getMean().setScale(BuiltInAccumulators.OUTPUT_SCALE, RoundingMode.HALF_UP);
    }

    @Override
    public BigDecimal getVariance() {
        return BuiltInAccumulators.computePopulationVariance(activeAggregate);
    }

    @Override
    public BigDecimal getStdDev() {
        return BuiltInAccumulators.computePopulationStdDev(activeAggregate);
    }

    @Override
    public BigDecimal getBucketSum(int offsetBuckets) {
        if (offsetBuckets <= 0) {
            return getCurrentSum();
        }
        long targetEpoch = currentBucketEpochMs - (long) offsetBuckets * bucketDurationMs;
        AccumulatorState prev = allBuckets.get(targetEpoch);
        return prev == null ? BigDecimal.ZERO : prev.getSum();
    }
}
