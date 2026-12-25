package com.bdp.flink.script;

import com.bdp.common.domain.FeatureMetadataDto;
import com.bdp.common.spi.lookup.LookupContext;
import com.bdp.common.spi.script.CompiledFeatureScript;
import com.bdp.common.spi.script.EventRow;
import com.bdp.common.spi.script.ScriptEngineAdapter;
import com.bdp.common.spi.script.WindowView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * Task 3.3: Per-subtask versioned script lifecycle & circuit-breaker manager.
 *
 * Guarantees:
 *   - Hot-compiles new feature versions in isolated GroovyClassLoaders and immediately unloads/closes old ClassLoaders.
 *   - Isolates every feature execution in a try-catch circuit breaker: a faulty or throwing script trips ONLY its
 *     own featureId after `failureThreshold` consecutive errors (or immediately on compilation error) and fires
 *     the failure callback without affecting sibling features in the same Flink TaskManager!
 */
public class FeatureScriptManager implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(FeatureScriptManager.class);

    public record ActivationResult(boolean success, String message) {
    }

    private static class ManagedFeature {
        final FeatureMetadataDto metadata;
        final CompiledFeatureScript script;
        final AtomicInteger consecutiveFailures = new AtomicInteger(0);
        volatile boolean circuitBroken;
        volatile String lastError;

        ManagedFeature(FeatureMetadataDto metadata, CompiledFeatureScript script) {
            this.metadata = metadata;
            this.script = script;
        }
    }

    private final ScriptEngineAdapter engine;
    private final int failureThreshold;
    private final BiConsumer<FeatureMetadataDto, String> failureListener;
    private final Map<Long, ManagedFeature> activeFeatures = new ConcurrentHashMap<>();
    private final Map<Long, String> trippedErrors = new ConcurrentHashMap<>();

    public FeatureScriptManager(ScriptEngineAdapter engine,
                                int failureThreshold,
                                BiConsumer<FeatureMetadataDto, String> failureListener) {
        this.engine = Objects.requireNonNull(engine, "engine is required");
        this.failureThreshold = Math.max(1, failureThreshold);
        this.failureListener = failureListener;
    }

    public FeatureScriptManager(int failureThreshold) {
        this(new GroovySandboxEngine(), failureThreshold, null);
    }

    public ActivationResult loadOrUpgrade(FeatureMetadataDto meta) {
        if (meta == null || meta.getId() == null) {
            return new ActivationResult(false, "Feature metadata or id is null");
        }
        long featureId = meta.getId();
        ManagedFeature existing = activeFeatures.get(featureId);
        if (existing != null && existing.metadata.getVersion() == meta.getVersion()
                && Objects.equals(existing.metadata.getGroovyScript(), meta.getGroovyScript())
                && !existing.circuitBroken) {
            return new ActivationResult(true, "Already active at version " + meta.getVersion());
        }

        try {
            CompiledFeatureScript compiled = engine.compile(
                    meta.getFeatureCode(), meta.getVersion(), meta.getGroovyScript());
            ManagedFeature next = new ManagedFeature(meta, compiled);
            ManagedFeature prev = activeFeatures.put(featureId, next);
            trippedErrors.remove(featureId);

            // Immediately unload previous version's ClassLoader
            if (prev != null && prev.script != null) {
                prev.script.close();
                LOG.info("Unloaded previous script version for featureId={} ({} v{} -> v{})",
                        featureId, meta.getFeatureCode(), prev.metadata.getVersion(), meta.getVersion());
            }
            return new ActivationResult(true, "Activated " + meta.getFeatureCode() + " v" + meta.getVersion());
        } catch (Throwable ex) {
            String err = "Compilation failed for " + meta.getFeatureCode() + " v" + meta.getVersion();
            LOG.error("Isolating faulty featureId={}: {}", featureId, err);
            ManagedFeature prev = activeFeatures.remove(featureId);
            if (prev != null && prev.script != null) {
                prev.script.close();
            }
            trippedErrors.put(featureId, err);
            if (failureListener != null) {
                failureListener.accept(meta, err);
            }
            return new ActivationResult(false, err);
        }
    }

    public void unload(long featureId) {
        ManagedFeature prev = activeFeatures.remove(featureId);
        trippedErrors.remove(featureId);
        if (prev != null && prev.script != null) {
            prev.script.close();
        }
    }

    public boolean isCircuitBroken(long featureId) {
        if (trippedErrors.containsKey(featureId)) {
            return true;
        }
        ManagedFeature mf = activeFeatures.get(featureId);
        return mf != null && mf.circuitBroken;
    }

    public String getTrippedError(long featureId) {
        String err = trippedErrors.get(featureId);
        if (err != null) {
            return err;
        }
        ManagedFeature mf = activeFeatures.get(featureId);
        return mf == null ? null : mf.lastError;
    }

    public CompiledFeatureScript getActiveScript(long featureId) {
        ManagedFeature mf = activeFeatures.get(featureId);
        return (mf == null || mf.circuitBroken) ? null : mf.script;
    }

    public FeatureMetadataDto getMetadata(long featureId) {
        ManagedFeature mf = activeFeatures.get(featureId);
        return mf == null ? null : mf.metadata;
    }

    public Optional<Boolean> safeFilter(long featureId, EventRow row) {
        ManagedFeature mf = activeFeatures.get(featureId);
        if (mf == null || mf.circuitBroken) {
            return Optional.empty();
        }
        try {
            boolean matched = mf.script.filter(row);
            mf.consecutiveFailures.set(0);
            return Optional.of(matched);
        } catch (Throwable ex) {
            recordFailure(featureId, mf, "filter", ex);
            return Optional.empty();
        }
    }

    public Optional<Map<String, Object>> safeLookup(long featureId, EventRow row, LookupContext ctx) {
        ManagedFeature mf = activeFeatures.get(featureId);
        if (mf == null || mf.circuitBroken) {
            return Optional.empty();
        }
        try {
            Map<String, Object> enriched = mf.script.lookup(row, ctx);
            mf.consecutiveFailures.set(0);
            return Optional.of(enriched == null ? Collections.emptyMap() : enriched);
        } catch (Throwable ex) {
            recordFailure(featureId, mf, "lookup", ex);
            return Optional.empty();
        }
    }

    public Optional<BigDecimal> safeExtractMetric(long featureId, EventRow row, Map<String, Object> enriched) {
        ManagedFeature mf = activeFeatures.get(featureId);
        if (mf == null || mf.circuitBroken) {
            return Optional.empty();
        }
        try {
            BigDecimal metric = mf.script.extractMetric(row, enriched);
            mf.consecutiveFailures.set(0);
            return Optional.ofNullable(metric);
        } catch (Throwable ex) {
            recordFailure(featureId, mf, "extractMetric", ex);
            return Optional.empty();
        }
    }

    public Optional<BigDecimal> safePostCompute(long featureId, WindowView windowView) {
        ManagedFeature mf = activeFeatures.get(featureId);
        if (mf == null || mf.circuitBroken) {
            return Optional.empty();
        }
        try {
            BigDecimal result = mf.script.postCompute(windowView);
            mf.consecutiveFailures.set(0);
            return Optional.ofNullable(result);
        } catch (Throwable ex) {
            recordFailure(featureId, mf, "postCompute", ex);
            return Optional.empty();
        }
    }

    private void recordFailure(long featureId, ManagedFeature mf, String stage, Throwable ex) {
        int count = mf.consecutiveFailures.incrementAndGet();
        String err = "Runtime error in stage '" + stage + "' for " + mf.metadata.getFeatureCode()
                + " v" + mf.metadata.getVersion() + " (" + count + "/" + failureThreshold + "): "
                + ex.getClass().getSimpleName();
        mf.lastError = err;
        LOG.warn(err);
        if (count >= failureThreshold && !mf.circuitBroken) {
            mf.circuitBroken = true;
            trippedErrors.put(featureId, err);
            LOG.error("Circuit breaker TRIPPED for featureId={} ({}); sibling features continue unaffected.",
                    featureId, mf.metadata.getFeatureCode());
            if (failureListener != null) {
                failureListener.accept(mf.metadata, err);
            }
        }
    }

    @Override
    public void close() {
        for (ManagedFeature mf : activeFeatures.values()) {
            if (mf.script != null) {
                mf.script.close();
            }
        }
        activeFeatures.clear();
        trippedErrors.clear();
    }
}
