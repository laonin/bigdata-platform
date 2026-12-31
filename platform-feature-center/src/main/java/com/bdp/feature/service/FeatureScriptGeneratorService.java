package com.bdp.feature.service;

import com.bdp.feature.ai.service.AiLocalizedTextBuilder;

import com.bdp.common.exception.BdpException;
import com.bdp.feature.ai.dto.StructuredFeatureIntent;
import com.bdp.feature.dto.CoreLogicSummary;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Task 2.2: High-standardization, high-readability dual-script generator.
 *
 * <p><b>Implementation Status (Truthful Capability Disclosure):</b>
 * Currently implemented as a deterministic <b>keyword-rule and template engine</b>
 * ({@value #GENERATOR_MODE}) without real LLM API integration. Real LLM-backed
 * authoring with structured schema grounding remains a tracked TODO item.
 *
 * Produces:
 *   1. Four-stage Groovy real-time feature script (Docblock + filter + lookup + extractMetric + postCompute)
 *   2. Three-stage Python Doris offline backfill script (CONFIG_HEADER + build_baseline_sql + execute_and_write_target)
 *   3. Structured CoreLogicSummary for the mandatory user Code Review gate.
 */
@Service
public class FeatureScriptGeneratorService {

    public static final String GENERATOR_MODE = "RULE_TEMPLATE_ENGINE";
    public static final String GENERATOR_MODE_NOTICE =
            "當前為手動關鍵字規則與標準化模板引擎（非大模型推論；多輪自然語言請使用本地 AI 對話工作台）";
    public static final String AI_COMPILER_MODE = "AI_STRUCTURED_COMPILER";

    public record AiTraceabilityMeta(
            String providerId,
            String modelName,
            String skillVersion,
            String sessionId,
            int turnIndex
    ) {
    }

    public record GeneratedFeatureBundle(
            Long datasourceId,
            List<Long> lookupDatasourceIds,
            CoreLogicSummary summary,
            String groovyScript,
            String pythonScript,
            long windowSizeSeconds
    ) {
    }

    /**
     * Deterministic compiler entry point driven strictly by server-validated StructuredFeatureIntent.
     * The LLM never emits executable Groovy/Python/SQL directly; all scripts are synthesized here.
     */
    public GeneratedFeatureBundle compileFromStructuredIntent(StructuredFeatureIntent intent,
                                                              CrossSourceMetadataContext metadata,
                                                              CrossSourceMetadataContext.KafkaSourceSchema kafka,
                                                              CrossSourceMetadataContext.HBaseLookupSchema lookup,
                                                              AiTraceabilityMeta trace) {
        String sourceTable = intent.getSourceTable();
        List<String> dimensions = List.copyOf(intent.getDimensions());
        String metricType = intent.getMetricType();
        String accumulatorType = mapAccumulatorType(metricType);
        String windowType = intent.getWindowType();
        long windowSizeSeconds = intent.getWindowSizeSeconds() == null ? 0L : intent.getWindowSizeSeconds();
        boolean requiresBackfill = "LIFETIME".equals(windowType);
        if (requiresBackfill && !Set.of("SUM", "COUNT").contains(metricType))
            throw new BdpException("UNSUPPORTED_LIFETIME_METRIC", "Lifetime baselines support only SUM and COUNT", 400);

        List<CrossSourceMetadataContext.HBaseLookupSchema> lookups = lookup != null ? List.of(lookup) : List.of();
        List<Long> lookupIds = lookups.stream().map(CrossSourceMetadataContext.HBaseLookupSchema::getDatasourceId).toList();

        String amountField = intent.getAmountField();
        String filterTypeVal = (intent.getFilterBizType() == null || intent.getFilterBizType().isBlank())
                ? null : intent.getFilterBizType().trim().toUpperCase(Locale.ROOT);
        String storageType = (intent.getStorageType() == null || intent.getStorageType().isBlank())
                ? "HBASE" : intent.getStorageType().trim().toUpperCase(Locale.ROOT);
        String targetTable = requireTarget(intent.getSinkDatasourceId(), intent.getTargetTable());

        String windowCodeSuffix = buildWindowCodeSuffix(windowType, windowSizeSeconds);
        String featureCode = deriveFeatureCode(dimensions, metricType, !lookups.isEmpty(), filterTypeVal) + windowCodeSuffix;
        String featureName = (intent.getFeatureName() != null && !intent.getFeatureName().isBlank())
                ? intent.getFeatureName().trim()
                : deriveFeatureName(dimensions, metricType, windowType, !lookups.isEmpty(), amountField, filterTypeVal);

        var offlineSource = resolveOfflineSource(metadata, kafka, sourceTable, requiresBackfill);
        String dorisDb = offlineSource == null ? "" : offlineSource.getDatabase();
        String dorisOfflineTable = offlineSource == null ? sourceTable : offlineSource.getTableName();

        CoreLogicSummary summary = new CoreLogicSummary();
        recordInputs(summary, amountField, filterTypeVal, dimensions, offlineSource, lookups, null);
        summary.setFeatureCode(featureCode);
        summary.setFeatureName(featureName);
        summary.setSourceDatasourceCode(kafka.getDatasourceCode());
        summary.setSourceTable(sourceTable);
        summary.setDimensions(dimensions);
        List<String> filters = new ArrayList<>();
        filters.add("row.tableName == '" + sourceTable + "'");
        if (filterTypeVal != null) {
            filters.add("biz_type == '" + filterTypeVal + "'");
        }
        filters.add(amountField + " != null && " + amountField + " > 0");
        summary.setFilterConditions(filters);
        summary.setHbaseLookups(lookups.stream()
                .map(h -> h.getDatasourceCode() + " (table=" + h.getTableName()
                        + ", rowKey=" + h.getRowKeyRule() + ", cf=" + h.getColumnFamily()
                        + ", qualifier=" + summary.getFxQualifier() + ")")
                .toList());
        summary.setMetricType(metricType);
        summary.setAccumulatorType(accumulatorType);
        summary.setWindowType(windowType);
        summary.setWindowSizeSeconds(windowSizeSeconds > 0 ? windowSizeSeconds : null);
        summary.setWindowDescription(buildWindowDescription(windowType, windowSizeSeconds));
        summary.setFormulaDescription(buildFormulaDescription(metricType, amountField, lookups, summary.getFxQualifier()));
        summary.setCutoffStrategy(requiresBackfill
                ? "Unified cutoff_ts (T0): Doris offline baseline (event_time <= T0) + Flink real-time delta (event_time > T0)"
                : ("ROLLING".equals(windowType)
                ? "Pure streaming rolling window (" + buildWindowDescription(windowType, windowSizeSeconds)
                + "; Python SQL includes rolling lower bound for offline verification)"
                : "Pure streaming window (no offline baseline required)"));
        summary.setRequiresOfflineBackfill(requiresBackfill);
        summary.setTargetStorage(storageType);
        summary.setTargetTable(targetTable);
        summary.setGenerationMode(AI_COMPILER_MODE);
        String template = intent.getFeatureName() == null || intent.getFeatureName().isBlank() ? "DEFAULT" : null;
        // Only the deterministic withdrawal rule owns this localized business title.
        if ("platform-rule".equals(trace.providerId()) && "MAX".equals(metricType)
                && "WITHDRAW".equals(filterTypeVal) && windowSizeSeconds % 86400 == 0
                && dimensions.equals(List.of("user_id")) && !lookups.isEmpty()) {
            for (String locale : List.of("zh-TW", "zh-CN", "ja", "en")) {
                if (featureName.equals(AiLocalizedTextBuilder.withdrawalName(locale, windowSizeSeconds / 86400, metricType)))
                    template = locale;
            }
        }
        summary.setNaming(new CoreLogicSummary.Naming(template, true, null));
        summary.setGenerationModeNotice("platform-rule".equals(trace.providerId())
                ? "平台規則直接解析並編譯，未呼叫模型。需人工確認後方可上線。"
                : "由本地模型 (" + trace.modelName() + ") 透過版本化 Skill ("
                + trace.skillVersion() + ") 解析結構化意圖，並由確定性編譯器生成腳本（需人工確認後方可上線）");
        summary.setProviderId(trace.providerId());
        summary.setModelName(trace.modelName());
        summary.setSkillVersion(trace.skillVersion());
        summary.setDialogueSessionId(trace.sessionId());
        summary.setDialogueTurnIndex(trace.turnIndex());

        String groovyScript = renderGroovyScript(summary, kafka, amountField, filterTypeVal, lookups, windowSizeSeconds);
        String pythonScript = renderPythonBackfillScript(summary, dorisDb, dorisOfflineTable, amountField, filterTypeVal, lookups, windowSizeSeconds, 1);

        return new GeneratedFeatureBundle(kafka.getDatasourceId(), lookupIds, summary, groovyScript, pythonScript, windowSizeSeconds);
    }

    public GeneratedFeatureBundle generate(FeatureDraftRequest req, CrossSourceMetadataContext metadata) {
        return generate(req, metadata, 1);
    }

    GeneratedFeatureBundle generate(FeatureDraftRequest req, CrossSourceMetadataContext metadata, int version) {
        if (metadata.getKafkaSources().isEmpty()) {
            throw new BdpException("NO_KAFKA_DATASOURCE",
                    "No ACTIVE Kafka datasource found in bdp_datasource. Register a Kafka source first.", 400);
        }

        String prompt = req.getPrompt() == null ? "" : req.getPrompt();
        String lowerPrompt = prompt.toLowerCase(Locale.ROOT);

        // 1. Resolve primary Kafka source & source table
        CrossSourceMetadataContext.KafkaSourceSchema kafka = resolveKafkaSource(req, metadata);
        String sourceTable = resolveSourceTable(req, kafka);

        // 2. Resolve & strictly validate combinable dimensions against candidate whitelist
        List<String> dimensions = resolveAndValidateDimensions(req, kafka, lowerPrompt);

        // 3. Resolve metricType, accumulatorType, windowType, and backfill requirement
        String metricType = resolveMetricType(req.getMetricType(), lowerPrompt);
        String accumulatorType = mapAccumulatorType(metricType);
        String windowType = resolveWindowType(req.getWindowType(), metricType, lowerPrompt);
        long windowSizeSeconds = resolveWindowSizeSeconds(req.getWindowSizeSeconds(), windowType, metricType, lowerPrompt);
        // Only LIFETIME features stitch Doris T0 base_val + Flink rt_delta into total_val;
        // PERIOD_COMPARE (DoD/MoM/YoY) outputs growth rates rather than cumulative sums, so running
        // raw-SUM baseline backfill would pollute total_val in target storage.
        boolean requiresBackfill = "LIFETIME".equals(windowType);
        if (requiresBackfill && !Set.of("SUM", "COUNT").contains(metricType))
            throw new BdpException("UNSUPPORTED_LIFETIME_METRIC", "Lifetime baselines support only SUM and COUNT", 400);

        // 4. Resolve HBase hot-lookup tables (e.g., dim_fx_rate for USD conversion)
        List<CrossSourceMetadataContext.HBaseLookupSchema> lookups = resolveHBaseLookups(req, metadata, lowerPrompt);
        List<Long> lookupIds = lookups.stream().map(CrossSourceMetadataContext.HBaseLookupSchema::getDatasourceId).toList();

        // 5. Resolve field names, filters, target storage & feature identifiers
        String amountField = req.getAmountField() != null && !req.getAmountField().isBlank()
                ? req.getAmountField().trim() : detectAmountField(kafka);
        String filterTypeVal = resolveFilterTypeValue(req.getFilterTypeValue(), lowerPrompt);
        String storageType = (req.getStorageType() == null || req.getStorageType().isBlank())
                ? "DORIS" : req.getStorageType().trim().toUpperCase(Locale.ROOT);

        String featureCode = (req.getFeatureCode() != null && !req.getFeatureCode().isBlank())
                ? req.getFeatureCode().trim()
                : deriveFeatureCode(dimensions, metricType, !lookups.isEmpty(), filterTypeVal);
        if (com.bdp.common.domain.BaselineNamespace.reservedCode(featureCode))
            throw new BdpException("INVALID_FEATURE_CODE", "Feature code conflicts with reserved storage keys", 400);
        String featureName = (req.getFeatureName() != null && !req.getFeatureName().isBlank())
                ? req.getFeatureName().trim()
                : deriveFeatureName(dimensions, metricType, windowType, !lookups.isEmpty(), amountField, filterTypeVal);
        String targetTable = requireTarget(req.getSinkDatasourceId(), req.getTargetTable());

        // Resolve Doris offline source database & table
        var offlineSource = resolveOfflineSource(metadata, kafka, sourceTable, requiresBackfill);
        String dorisDb = offlineSource == null ? "" : offlineSource.getDatabase();
        String dorisOfflineTable = offlineSource == null ? sourceTable : offlineSource.getTableName();

        // 6. Build structured CoreLogicSummary (Review Sheet)
        CoreLogicSummary summary = new CoreLogicSummary();
        recordInputs(summary, amountField, filterTypeVal, dimensions, offlineSource, lookups, req.getFxQualifier());
        summary.setFeatureCode(featureCode);
        summary.setFeatureName(featureName);
        summary.setSourceDatasourceCode(kafka.getDatasourceCode());
        summary.setSourceTable(sourceTable);
        summary.setDimensions(dimensions);
        List<String> filters = new ArrayList<>();
        filters.add("row.tableName == '" + sourceTable + "'");
        if (filterTypeVal != null) {
            filters.add("biz_type == '" + filterTypeVal + "'");
        }
        filters.add(amountField + " != null && " + amountField + " > 0");
        summary.setFilterConditions(filters);
        summary.setHbaseLookups(lookups.stream()
                .map(h -> h.getDatasourceCode() + " (table=" + h.getTableName()
                        + ", rowKey=" + h.getRowKeyRule() + ", cf=" + h.getColumnFamily()
                        + ", qualifier=" + summary.getFxQualifier() + ")")
                .toList());
        summary.setMetricType(metricType);
        summary.setAccumulatorType(accumulatorType);
        summary.setWindowType(windowType);
        summary.setWindowSizeSeconds(windowSizeSeconds > 0 ? windowSizeSeconds : null);
        summary.setWindowDescription(buildWindowDescription(windowType, windowSizeSeconds));
        summary.setFormulaDescription(buildFormulaDescription(metricType, amountField, lookups, summary.getFxQualifier()));
        summary.setCutoffStrategy(requiresBackfill
                ? "Unified cutoff_ts (T0): Doris offline baseline (event_time <= T0) + Flink real-time delta (event_time > T0)"
                : ("ROLLING".equals(windowType)
                ? "Pure streaming rolling window (" + buildWindowDescription(windowType, windowSizeSeconds)
                + "; Python SQL includes rolling lower bound for offline verification)"
                : "Pure streaming window (no offline baseline required)"));
        summary.setRequiresOfflineBackfill(requiresBackfill);
        summary.setTargetStorage(storageType);
        summary.setTargetTable(targetTable);
        summary.setGenerationMode(GENERATOR_MODE);
        summary.setNaming(new CoreLogicSummary.Naming(
                req.getFeatureName() == null || req.getFeatureName().isBlank() ? "DEFAULT" : null,
                req.getFeatureCode() == null || req.getFeatureCode().isBlank(), null));
        summary.setGenerationModeNotice(GENERATOR_MODE_NOTICE);

        // 7. Render high-standardization 4-stage Groovy script & 3-stage Python script
        String groovyScript = renderGroovyScript(summary, kafka, amountField, filterTypeVal, lookups, windowSizeSeconds);
        String pythonScript = renderPythonBackfillScript(summary, dorisDb, dorisOfflineTable, amountField, filterTypeVal, lookups, windowSizeSeconds, version);

        return new GeneratedFeatureBundle(kafka.getDatasourceId(), lookupIds, summary, groovyScript, pythonScript, windowSizeSeconds);
    }

    // Re-render the saved contract without reading today's catalogue or executing either script.
    // The stored template digest covers Python only. A Groovy-only edit can retain that digest.
    boolean matchesFxTemplate(CoreLogicSummary summary, String script) {
        if (summary == null || summary.getMetricType() == null || summary.getAmountField() == null
                || summary.getSourceDatasourceCode() == null || summary.getFxQualifier() == null
                || summary.getFxTable() == null || summary.getDimensions() == null || summary.getDimensions().isEmpty()
                || summary.getHbaseLookups() == null || summary.getHbaseLookups().size() != 1) return false;
        String binding = summary.getHbaseLookups().get(0);
        if (binding == null || !binding.endsWith(", qualifier=" + summary.getFxQualifier() + ")")) return false;
        int separator = binding.indexOf(" (table=" + summary.getFxTable() + ", rowKey=");
        if (separator <= 0) return false;
        var lookup = new CrossSourceMetadataContext.HBaseLookupSchema();
        lookup.setDatasourceCode(binding.substring(0, separator));
        var source = new CrossSourceMetadataContext.KafkaSourceSchema();
        source.setDatasourceCode(summary.getSourceDatasourceCode());
        return buildFormulaDescription(summary.getMetricType(), summary.getAmountField(), List.of(lookup),
                summary.getFxQualifier()).equals(summary.getFormulaDescription())
                && renderGroovyScript(summary, source, summary.getAmountField(), summary.getFilterBizType(),
                List.of(lookup), Objects.requireNonNullElse(summary.getWindowSizeSeconds(), 0L)).equals(script);
    }

    // No catalogue lookups or script execution. A historical or inconsistent template gets no example.
    Long reviewedBucketMs(CoreLogicSummary summary, String groovy, String python, boolean verifiedFx) {
        if (summary == null || !AI_COMPILER_MODE.equals(summary.getGenerationMode())
                || !"ROLLING".equals(summary.getWindowType()) || summary.isRequiresOfflineBackfill()
                || summary.getWindowSizeSeconds() == null || python == null || groovy == null) return null;
        long seconds = summary.getWindowSizeSeconds();
        if (seconds < 60 || seconds > 365L * 86400) return null;
        long bucket = resolveRollingBucketDurationMs("ROLLING", seconds);
        if (bucket <= 0 || seconds * 1000 % bucket != 0) return null;
        String header = "    \"window_type\": \"ROLLING\",\n"
                + "    \"window_size_seconds\": " + seconds + ",\n"
                + "    \"bucket_duration_ms\": " + bucket + ",\n";
        if (!python.replace("\r\n", "\n").contains(header)) return null;
        if (!verifiedFx) {
            if (summary.getFxTable() != null || summary.getFxQualifier() != null
                    || summary.getHbaseLookups() != null && !summary.getHbaseLookups().isEmpty()
                    || summary.getSourceDatasourceCode() == null || summary.getMetricType() == null
                    || summary.getAmountField() == null || summary.getDimensions() == null
                    || summary.getDimensions().isEmpty()) return null;
            var source = new CrossSourceMetadataContext.KafkaSourceSchema();
            source.setDatasourceCode(summary.getSourceDatasourceCode());
            if (!renderGroovyScript(summary, source, summary.getAmountField(), summary.getFilterBizType(),
                    List.of(), seconds).equals(groovy)) return null;
        }
        return bucket;
    }

    private String renderGroovyScript(CoreLogicSummary summary,
                                      CrossSourceMetadataContext.KafkaSourceSchema kafka,
                                      String amountField,
                                      String filterTypeVal,
                                      List<CrossSourceMetadataContext.HBaseLookupSchema> lookups,
                                      long windowSizeSeconds) {
        String dimsFormatted = summary.getDimensions().stream().collect(Collectors.joining(", "));
        String lookupsFormatted = lookups.isEmpty()
                ? "NONE"
                : lookups.stream().map(CrossSourceMetadataContext.HBaseLookupSchema::getDatasourceCode)
                  .collect(Collectors.joining(", "));

        StringBuilder sb = new StringBuilder();
        // Standard Header Docblock
        sb.append("/**\n");
        sb.append(" * @FeatureCode  ").append(summary.getFeatureCode()).append("\n");
        sb.append(" * @FeatureName  ").append(summary.getFeatureName()).append("\n");
        sb.append(" * @Datasource   ").append(kafka.getDatasourceCode()).append(" (table=").append(summary.getSourceTable()).append(")\n");
        sb.append(" * @Dimensions   [").append(dimsFormatted).append("]\n");
        sb.append(" * @Window       ").append(summary.getWindowType()).append(" (").append(summary.getWindowDescription()).append(")\n");
        sb.append(" * @HBaseLookups ").append(lookupsFormatted).append("\n");
        sb.append(" * @Accumulators ").append(summary.getAccumulatorType()).append("\n");
        sb.append(" * @Formula      ").append(summary.getFormulaDescription()).append("\n");
        if ("COUNT".equals(summary.getMetricType()))
            sb.append(" * @CountRule    ").append(countRule(summary)).append("\n");
        sb.append(" */\n");
        sb.append("import com.bdp.common.spi.lookup.LookupContext\n");
        sb.append("import com.bdp.common.spi.script.EventRow\n");
        sb.append("import com.bdp.common.spi.script.WindowView\n");
        sb.append("import java.math.BigDecimal\n");
        sb.append("import java.math.RoundingMode\n\n");

        // Stage 1: filter
        sb.append(DimensionKeys.groovyPredicate());
        sb.append("// ==================== Stage 1: Row-Level Filter ====================\n");
        sb.append("boolean filter(EventRow row) {\n");
        sb.append("    if (row == null) {\n");
        sb.append("        return false\n");
        sb.append("    }\n");
        sb.append("    if (!'").append(summary.getSourceTable()).append("'.equalsIgnoreCase(row.getTableName())) {\n");
        sb.append("        return false\n");
        sb.append("    }\n");
        for (String dim : summary.getDimensions()) {
            sb.append("    if (missingDimension(row.getString('").append(dim).append("'))) {\n");
            sb.append("        return false\n");
            sb.append("    }\n");
        }
        if (filterTypeVal != null) {
            // The validated direction is bound to biz_type in both SQL paths. Never infer an alias.
            sb.append("    String bizType = row.getString('biz_type')\n");
            sb.append("    if (!'").append(filterTypeVal).append("'.equalsIgnoreCase(bizType)) {\n");
            sb.append("        return false\n");
            sb.append("    }\n");
        }
        sb.append("    BigDecimal rawAmount = row.getDecimal('").append(amountField).append("')\n");
        sb.append("    return rawAmount != null && rawAmount.compareTo(BigDecimal.ZERO) > 0\n");
        sb.append("}\n\n");

        // Stage 2: lookup
        sb.append("// ==================== Stage 2: Sandboxed External Lookup ===========\n");
        sb.append("Map<String, Object> lookup(EventRow row, LookupContext ctx) {\n");
        sb.append("    Map<String, Object> enriched = new LinkedHashMap<>()\n");
        if (!lookups.isEmpty()) {
            CrossSourceMetadataContext.HBaseLookupSchema fx = lookups.get(0);
            String qualifier = summary.getFxQualifier();
            sb.append("    String currency = (row.getString('currency') ?: '').trim().toUpperCase()\n");
            sb.append("    if (missingDimension(currency)) {\n");
            sb.append("        enriched.put('fx_rate_usd', BigDecimal.ZERO)\n");
            sb.append("    } else if ('USD'.equals(currency) || 'USDT'.equals(currency)) {\n");
            sb.append("        enriched.put('fx_rate_usd', BigDecimal.ONE)\n");
            sb.append("    } else {\n");
            sb.append("        BigDecimal rateUsd = ctx.lookupHBaseDecimal('")
                    .append(fx.getDatasourceCode()).append("', currency, '")
                    .append(qualifier).append("', BigDecimal.ZERO)\n");
            sb.append("        enriched.put('fx_rate_usd', rateUsd)\n");
            sb.append("    }\n");
        } else {
            sb.append("    // No external dimension lookup required for this feature\n");
        }
        sb.append("    return enriched\n");
        sb.append("}\n\n");

        // Stage 3: extractMetric
        sb.append("// ==================== Stage 3: High-Precision Metric Extraction ====\n");
        sb.append("BigDecimal extractMetric(EventRow row, Map<String, Object> enriched) {\n");
        sb.append("    BigDecimal rawAmount = row.getDecimalOrDefault('").append(amountField).append("', BigDecimal.ZERO)\n");
        if ("COUNT".equals(summary.getMetricType())) {
            sb.append("    return BigDecimal.ONE.setScale(8, RoundingMode.HALF_UP)\n");
        } else if (!lookups.isEmpty()) {
            sb.append("    BigDecimal fxRate = (enriched != null && enriched.get('fx_rate_usd') instanceof BigDecimal)\n");
            sb.append("            ? (BigDecimal) enriched.get('fx_rate_usd')\n");
            sb.append("            : BigDecimal.ZERO\n");
            sb.append("    return rawAmount.multiply(fxRate).setScale(8, RoundingMode.HALF_UP)\n");
        } else {
            sb.append("    return rawAmount.setScale(8, RoundingMode.HALF_UP)\n");
        }
        sb.append("}\n\n");

        // Stage 4: postCompute
        sb.append("// ==================== Stage 4: Stateful Post-Aggregation ===========\n");
        sb.append("BigDecimal postCompute(WindowView window) {\n");
        sb.append("    if (window == null) {\n");
        sb.append("        return BigDecimal.ZERO.setScale(8, RoundingMode.HALF_UP)\n");
        sb.append("    }\n");
        switch (summary.getMetricType()) {
            case "STDDEV" -> sb.append("    return window.getStdDev().setScale(8, RoundingMode.HALF_UP)\n");
            case "VARIANCE" -> sb.append("    return window.getVariance().setScale(8, RoundingMode.HALF_UP)\n");
            case "COUNT" -> {
                sb.append("    BigDecimal count = BigDecimal.valueOf(window.getCurrentCount())\n");
                if ("LIFETIME".equals(summary.getWindowType())) {
                    sb.append("    BigDecimal baseline = window.getBaseValue() ?: BigDecimal.ZERO\n");
                    sb.append("    count = baseline.add(count)\n");
                }
                sb.append("    return count.setScale(0, RoundingMode.HALF_UP)\n");
            }
            case "MIN" -> sb.append("    return (window.getCurrentMin() == null ? BigDecimal.ZERO : window.getCurrentMin()).setScale(8, RoundingMode.HALF_UP)\n");
            case "MAX" -> sb.append("    return (window.getCurrentMax() == null ? BigDecimal.ZERO : window.getCurrentMax()).setScale(8, RoundingMode.HALF_UP)\n");
            case "DOD" -> {
                sb.append("    BigDecimal currentBucket = window.getCurrentSum()\n");
                sb.append("    BigDecimal previousDayBucket = window.getBucketSum(1)\n");
                sb.append("    return window.safeGrowthRate(currentBucket, previousDayBucket, 6)\n");
            }
            case "MOM" -> {
                sb.append("    BigDecimal currentBucket = window.getCurrentSum()\n");
                sb.append("    BigDecimal previousMonthBucket = window.getBucketSum(1)\n");
                sb.append("    return window.safeGrowthRate(currentBucket, previousMonthBucket, 6)\n");
            }
            case "YOY" -> {
                sb.append("    BigDecimal currentBucket = window.getCurrentSum()\n");
                sb.append("    BigDecimal previousYearBucket = window.getBucketSum(12)\n");
                sb.append("    return window.safeGrowthRate(currentBucket, previousYearBucket, 6)\n");
            }
            default -> {
                if ("LIFETIME".equals(summary.getWindowType())) {
                    sb.append("    // Lifetime stitching: Doris offline baseline (<= T0) + Flink real-time delta (> T0)\n");
                    sb.append("    return window.getStitchedSum().setScale(8, RoundingMode.HALF_UP)\n");
                } else {
                    sb.append("    return window.getCurrentSum().setScale(8, RoundingMode.HALF_UP)\n");
                }
            }
        }
        sb.append("}\n");
        return sb.toString();
    }

    private String renderPythonBackfillScript(CoreLogicSummary summary,
                                              String dorisDb,
                                              String dorisOfflineTable,
                                              String amountField,
                                              String filterTypeVal,
                                              List<CrossSourceMetadataContext.HBaseLookupSchema> lookups,
                                              long windowSizeSeconds, int featureVersion) {
        String dimsPyList = summary.getDimensions().stream()
                .map(d -> "\"" + d + "\"")
                .collect(Collectors.joining(", "));
        String fxTable = lookups.isEmpty() ? "" : summary.getOfflineFxTable();
        String fxQualifier = lookups.isEmpty() ? "" : summary.getFxQualifier();

        String aggExpr;
        if (!lookups.isEmpty()) {
            // Unified FX rule matching Groovy Stage 2/3: USD/USDT = 1.0, missing non-USD FX rate = 0.0 (never 1.0)
            String usdMul = FxSql.amount(amountField);
            aggExpr = switch (summary.getMetricType()) {
                case "STDDEV" -> "STDDEV_POP(" + usdMul + ")";
                case "VARIANCE" -> "VAR_POP(" + usdMul + ")";
                case "COUNT" -> "COUNT(1)";
                case "MIN" -> "MIN(" + usdMul + ")";
                case "MAX" -> "MAX(" + usdMul + ")";
                default -> "SUM(" + usdMul + ")";
            };
        } else {
            aggExpr = switch (summary.getMetricType()) {
                case "STDDEV" -> "STDDEV_POP(CAST(t." + amountField + " AS DECIMAL(38, 8)))";
                case "VARIANCE" -> "VAR_POP(CAST(t." + amountField + " AS DECIMAL(38, 8)))";
                case "COUNT" -> "COUNT(1)";
                case "MIN" -> "MIN(CAST(t." + amountField + " AS DECIMAL(38, 8)))";
                case "MAX" -> "MAX(CAST(t." + amountField + " AS DECIMAL(38, 8)))";
                default -> "SUM(CAST(t." + amountField + " AS DECIMAL(38, 8)))";
            };
        }

        long bucketDurMs = "TUMBLING".equals(summary.getWindowType()) ? Math.multiplyExact(windowSizeSeconds, 1000L)
                : resolveRollingBucketDurationMs(summary.getWindowType(), windowSizeSeconds);

        StringBuilder sb = new StringBuilder();
        sb.append("\"\"\"\n");
        sb.append("Standardized 3-Stage Doris Offline Backfill Script\n");
        sb.append("@FeatureCode:  ").append(summary.getFeatureCode()).append("\n");
        sb.append("@FeatureName:  ").append(summary.getFeatureName()).append("\n");
        sb.append("@Dimensions:   [").append(String.join(", ", summary.getDimensions())).append("]\n");
        sb.append("@MetricType:   ").append(summary.getMetricType()).append("\n");
        if ("COUNT".equals(summary.getMetricType()))
            sb.append("@CountRule:    ").append(countRule(summary)).append("\n");
        sb.append("@WindowType:   ").append(summary.getWindowType()).append("\n");
        sb.append("@TargetTable:  ").append(summary.getTargetTable()).append(" (").append(summary.getTargetStorage()).append(")\n");
        sb.append("\"\"\"\n");
        sb.append("from decimal import Context, Decimal, InvalidOperation, ROUND_HALF_UP\n");
        sb.append("from typing import Any, Dict, List\n\n");

        // Stage 1: CONFIG_HEADER
        sb.append("# ==================== Stage 1: CONFIG_HEADER ====================\n");
        sb.append("CONFIG_HEADER: Dict[str, Any] = {\n");
        sb.append("    \"feature_code\": \"").append(summary.getFeatureCode()).append("\",\n");
        sb.append("    \"feature_version\": ").append(featureVersion).append(",\n");
        sb.append("    \"source_database\": \"").append(dorisDb).append("\",\n");
        sb.append("    \"source_table\": \"").append(dorisOfflineTable).append("\",\n");
        sb.append("    \"target_storage\": \"").append(summary.getTargetStorage()).append("\",\n");
        sb.append("    \"target_table\": \"").append(summary.getTargetTable()).append("\",\n");
        sb.append("    \"dimensions\": [").append(dimsPyList).append("],\n");
        sb.append("    \"metric_type\": \"").append(summary.getMetricType()).append("\",\n");
        sb.append("    \"window_type\": \"").append(summary.getWindowType()).append("\",\n");
        sb.append("    \"window_size_seconds\": ").append(Math.max(0L, windowSizeSeconds)).append(",\n");
        sb.append("    \"bucket_duration_ms\": ").append(bucketDurMs).append(",\n");
        sb.append("    \"fx_lookup_table\": \"").append(fxTable).append("\",\n");
        sb.append("    \"fx_qualifier\": \"").append(fxQualifier).append("\",\n");
        sb.append("}\n\n");

        // Stage 2: BUILD_BASELINE_SQL
        sb.append("# ==================== Stage 2: BUILD_BASELINE_SQL ===============\n");
        sb.append("def build_baseline_sql(cutoff_ts: int, dimensions: List[str] | None = None) -> str:\n");
        sb.append("    \"\"\"Build explicit-column Doris SQL aligned with Flink TimeBucketWindowView bucket bounds & FX rules.\"\"\"\n");
        sb.append("    active_dims = dimensions if dimensions else CONFIG_HEADER[\"dimensions\"]\n");
        sb.append("    if not active_dims:\n");
        sb.append("        raise ValueError(\"dimensions must not be empty\")\n");
        var source = FxSql.source("{CONFIG_HEADER['source_database']}", "{CONFIG_HEADER['source_table']}",
                summary.getDimensions(), amountField, filterTypeVal != null, !lookups.isEmpty());
        String aliases = source.keys().entrySet().stream()
                .map(e -> "'" + e.getKey() + "': '" + e.getValue() + "'")
                .collect(Collectors.joining(", "));
        sb.append("    source = f\"").append(source.sql()).append("\"\n");
        sb.append("    aliases = {").append(aliases).append("}\n");
        sb.append("    dim_select_clause = \", \".join([f\"CAST(t.{aliases[d]} AS STRING) AS {d}\" for d in active_dims])\n");
        sb.append("    dim_group_clause = \", \".join([f\"t.{aliases[d]}\" for d in active_dims])\n");
        sb.append("    dim_not_null_clause = \"\\n          \".join([f\"AND t.{d} IS NOT NULL AND CAST(t.{d} AS STRING) <> ''\" for d in (aliases[k] for k in active_dims)])\n");
        sb.append("    parts = [f\"CONCAT('{d}=', CAST(t.{aliases[d]} AS STRING))\" for d in active_dims]\n");
        sb.append("    composite_key_expr = parts[0] if len(parts) == 1 else \"CONCAT_WS('#', \" + \", \".join(parts) + \")\"\n");
        if (bucketDurMs > 0) {
            sb.append("    bucket_ms = int(CONFIG_HEADER[\"bucket_duration_ms\"])\n");
            sb.append("    win_ms = int(CONFIG_HEADER[\"window_size_seconds\"]) * 1000\n");
            sb.append("    curr_bucket = (int(cutoff_ts) // bucket_ms) * bucket_ms\n");
            sb.append("    min_bucket = curr_bucket - max(0, win_ms - bucket_ms)\n");
        }
        sb.append("    sql = f\"\"\"\n");
        sb.append("        ").append(FxSql.select(!lookups.isEmpty(), summary.getMetricType()).stripTrailing()).append("\n");
        sb.append("            '{CONFIG_HEADER['feature_code']}' AS feature_code,\n");
        String conflict = lookups.isEmpty() ? null : "MAX(fx.rate_conflict) = 1";
        sb.append("            ").append(FxSql.checkedKey("{composite_key_expr}", conflict)).append(" AS composite_key,\n");
        sb.append("            {dim_select_clause},\n");
        sb.append("            CAST(").append(FxSql.checkedValue(aggExpr, conflict)).append(" AS DECIMAL(38, 8)) AS base_val,\n");
        sb.append("            CAST(0 AS DECIMAL(38, 8)) AS rt_delta,\n");
        sb.append("            {int(cutoff_ts)} AS cutoff_ts\n");
        sb.append("        FROM {source} AS t\n");
        if (!lookups.isEmpty()) {
            sb.append("        ").append(FxSql.join("{CONFIG_HEADER['source_database']}", fxTable, fxQualifier)).append("\n");
        }
        sb.append("        WHERE t.event_time <= {int(cutoff_ts)}\n");
        if (bucketDurMs > 0) {
            sb.append("          AND t.event_time >= {min_bucket}\n");
        }
        sb.append("          {dim_not_null_clause}\n");
        if (filterTypeVal != null) {
            sb.append("          AND UPPER(t.biz_type) = '").append(filterTypeVal.toUpperCase(Locale.ROOT)).append("'\n");
        }
        sb.append("          AND t.").append(amountField).append(" IS NOT NULL\n");
        sb.append("          AND t.").append(amountField).append(" > 0\n");
        sb.append("        GROUP BY {dim_group_clause}\n");
        sb.append("    \"\"\"\n");
        sb.append("    return sql.strip()\n\n");

        // Stage 3: EXECUTE_AND_WRITE_TARGET
        sb.append("# ==================== Stage 3: EXECUTE_AND_WRITE_TARGET =========\n");
        sb.append("def execute_and_write_target(doris_cursor: Any, cutoff_ts: int, dry_run: bool = False) -> Dict[str, Any]:\n");
        sb.append("    \"\"\"Execute Doris baseline query up to cutoff_ts (T0); return rows for the authoritative sink writer.\"\"\"\n");
        sb.append("    baseline_sql = build_baseline_sql(cutoff_ts=cutoff_ts, dimensions=CONFIG_HEADER[\"dimensions\"])\n");
        sb.append("    if doris_cursor is None and not dry_run:\n");
        sb.append("        raise ValueError(\"Doris connection is required for real backfill\")\n");
        sb.append("    if dry_run:\n");
        sb.append("        return {\n");
        sb.append("            \"backfill_status\": \"DRY_RUN_COMPLETED\",\n");
        sb.append("            \"feature_code\": CONFIG_HEADER[\"feature_code\"],\n");
        sb.append("            \"cutoff_ts\": int(cutoff_ts),\n");
        sb.append("            \"rows_written\": 0,\n");
        sb.append("            \"dry_run\": True,\n");
        sb.append("            \"sql\": baseline_sql,\n");
        sb.append("        }\n");
        sb.append("    doris_cursor.execute(baseline_sql)\n");
        sb.append("    rows = doris_cursor.fetchall()\n");
        sb.append("    dims = CONFIG_HEADER[\"dimensions\"]\n");
        sb.append("    target_storage = CONFIG_HEADER[\"target_storage\"].upper()\n");
        sb.append("    target_table = CONFIG_HEADER[\"target_table\"]\n");
        sb.append("    source_db = CONFIG_HEADER[\"source_database\"]\n");
        sb.append("    baseline_rows: List[Dict[str, Any]] = []\n");
        sb.append("    # Match SQL DECIMAL(38, 8) without changing the caller's decimal context.\n");
        sb.append("    base_context = Context(prec=38, rounding=ROUND_HALF_UP, traps=[InvalidOperation])\n");
        sb.append("    base_limit = Decimal('9' * 30 + '.' + '9' * 8)\n");
        sb.append("    base_unit = Decimal('0.00000001')\n");
        sb.append("    written = 0\n");
        sb.append("    for row in rows:\n");
        sb.append("        feature_code = str(row[0])\n");
        sb.append("        composite_key = str(row[1])\n");
        if (!lookups.isEmpty()) {
            sb.append("        if composite_key == '").append(FxSql.CONFLICT).append("':\n");
            sb.append("            raise ValueError('").append(FxSql.CONFLICT).append("')\n");
        }
        sb.append("        dim_values = {dims[i]: str(row[2 + i]) for i in range(len(dims))}\n");
        sb.append("        try:\n");
        sb.append("            base_val = Decimal(str(row[-3]), context=base_context)\n");
        sb.append("        except InvalidOperation:\n");
        sb.append("            raise ValueError('INVALID_BASE_VAL') from None\n");
        sb.append("        if not base_val.is_finite():\n");
        sb.append("            raise ValueError('INVALID_BASE_VAL')\n");
        sb.append("        if base_val.copy_abs() > base_limit:\n");
        sb.append("            raise ValueError('BASE_VAL_OUT_OF_RANGE')\n");
        sb.append("        base_val = base_context.quantize(base_val, base_unit)\n");
        sb.append("        row_entry = {\n");
        sb.append("            \"feature_code\": feature_code,\n");
        sb.append("            \"feature_version\": CONFIG_HEADER[\"feature_version\"],\n");
        sb.append("            \"composite_key\": composite_key,\n");
        sb.append("            \"dimensions\": dim_values,\n");
        sb.append("            \"base_val\": str(base_val),\n");
        sb.append("            \"cutoff_ts\": int(cutoff_ts),\n");
        sb.append("        }\n");
        sb.append("        baseline_rows.append(row_entry)\n");
        sb.append("        written += 1\n");
        sb.append("    return {\n");
        sb.append("        \"status\": \"READY\",\n");
        sb.append("        \"feature_code\": CONFIG_HEADER[\"feature_code\"],\n");
        sb.append("        # The dispatcher replaces this feature at the verified sink, including empty batches.\n");
        sb.append("        \"feature_version\": CONFIG_HEADER[\"feature_version\"],\n");
        sb.append("        \"target_storage\": target_storage,\n");
        sb.append("        \"target_table\": target_table,\n");
        sb.append("        \"cutoff_ts\": int(cutoff_ts),\n");
        sb.append("        \"rows_written\": written,\n");
        sb.append("        \"baseline_rows\": baseline_rows,\n");
        sb.append("        \"dry_run\": False,\n");
        sb.append("    }\n");
        return sb.toString();
    }

    private CrossSourceMetadataContext.KafkaSourceSchema resolveKafkaSource(FeatureDraftRequest req,
                                                                            CrossSourceMetadataContext metadata) {
        if (req.getDatasourceId() != null) {
            return metadata.getKafkaSources().stream()
                    .filter(k -> req.getDatasourceId().equals(k.getDatasourceId()))
                    .findFirst()
                    .orElseThrow(() -> new BdpException("DATASOURCE_NOT_FOUND",
                            "Kafka datasource not found: " + req.getDatasourceId(), 404));
        }
        return metadata.getKafkaSources().get(0);
    }

    private String resolveSourceTable(FeatureDraftRequest req, CrossSourceMetadataContext.KafkaSourceSchema kafka) {
        if (req.getSourceTable() != null && !req.getSourceTable().isBlank()) {
            return req.getSourceTable().trim();
        }
        Object tableName = kafka.getTableSchemas().get("tableName");
        if (tableName != null && !String.valueOf(tableName).isBlank()) {
            return String.valueOf(tableName).trim();
        }
        Object tables = kafka.getTableSchemas().get("tables");
        if (tables instanceof Map<?, ?> m && !m.isEmpty()) {
            return String.valueOf(m.keySet().iterator().next());
        }
        return kafka.getDatasourceCode();
    }

    private List<String> resolveAndValidateDimensions(FeatureDraftRequest req,
                                                      CrossSourceMetadataContext.KafkaSourceSchema kafka,
                                                      String lowerPrompt) {
        List<String> whitelist = kafka.getCandidateDimensions();
        Set<String> whitelistSet = new LinkedHashSet<>(whitelist);

        List<String> selected = new ArrayList<>();
        if (req.getDimensions() != null && !req.getDimensions().isEmpty()) {
            for (String dim : req.getDimensions()) {
                if (!whitelistSet.contains(dim)) {
                    throw new BdpException("INVALID_DIMENSION",
                            "Dimension '" + dim + "' is not in candidateDimensions whitelist " + whitelist, 400);
                }
                if (!selected.contains(dim)) {
                    selected.add(dim);
                }
            }
            return selected;
        }

        // Auto-infer dimensions mentioned in natural language prompt from candidate whitelist
        for (String candidate : whitelist) {
            String lc = candidate.toLowerCase(Locale.ROOT);
            if (lowerPrompt.contains(lc)
                    || (lc.equals("user_id") && (lowerPrompt.contains("用戶") || lowerPrompt.contains("用户") || lowerPrompt.contains("user")))
                    || (lc.equals("currency") && (lowerPrompt.contains("幣種") || lowerPrompt.contains("币种") || lowerPrompt.contains("currency") || lowerPrompt.contains("多維")))
                    || (lc.equals("channel") && (lowerPrompt.contains("渠道") || lowerPrompt.contains("通道") || lowerPrompt.contains("channel")))) {
                if (!selected.contains(candidate)) {
                    selected.add(candidate);
                }
            }
        }
        if (selected.isEmpty() && !whitelist.isEmpty()) {
            selected.add(whitelist.get(0));
        }
        return selected;
    }

    private List<CrossSourceMetadataContext.HBaseLookupSchema> resolveHBaseLookups(FeatureDraftRequest req,
                                                                                   CrossSourceMetadataContext metadata,
                                                                                   String lowerPrompt) {
        if (req.getLookupDatasourceIds() != null && !req.getLookupDatasourceIds().isEmpty()) {
            Set<Long> requested = new HashSet<>(req.getLookupDatasourceIds());
            var matches = metadata.getHbaseLookups().stream()
                    .filter(h -> requested.contains(h.getDatasourceId())).toList();
            if (matches.size() != requested.size())
                throw new BdpException("LOOKUP_DATASOURCE_REQUIRED", "Requested lookup unavailable", 400);
            return matches;
        }
        boolean needsFx = lowerPrompt.contains("usd") || lowerPrompt.contains("美金") || lowerPrompt.contains("美元")
                || lowerPrompt.contains("匯率") || lowerPrompt.contains("汇率") || lowerPrompt.contains("幣價")
                || lowerPrompt.contains("币价") || lowerPrompt.contains("hbase") || lowerPrompt.contains("fx");
        if (needsFx && metadata.getHbaseLookups().isEmpty())
            throw new BdpException("LOOKUP_DATASOURCE_REQUIRED", "No verified FX lookup available", 400);
        if (needsFx) {
            return List.of(metadata.getHbaseLookups().get(0));
        }
        return List.of();
    }

    private String resolveMetricType(String explicit, String lowerPrompt) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim().toUpperCase(Locale.ROOT);
        }
        if (lowerPrompt.contains("標準差") || lowerPrompt.contains("标准差") || lowerPrompt.contains("stddev")) {
            return "STDDEV";
        }
        if (lowerPrompt.contains("方差") || lowerPrompt.contains("variance")) {
            return "VARIANCE";
        }
        if (lowerPrompt.contains("同比") || lowerPrompt.contains("yoy")) {
            return "YOY";
        }
        if (lowerPrompt.contains("月環比") || lowerPrompt.contains("月环比") || lowerPrompt.contains("mom")) {
            return "MOM";
        }
        if (lowerPrompt.contains("環比") || lowerPrompt.contains("环比") || lowerPrompt.contains("dod") || lowerPrompt.contains("日環比")) {
            return "DOD";
        }
        if (lowerPrompt.contains("次數") || lowerPrompt.contains("次数") || lowerPrompt.contains("筆數") || lowerPrompt.contains("count")) {
            return "COUNT";
        }
        if (lowerPrompt.contains("最大") || lowerPrompt.contains("max")) {
            return "MAX";
        }
        if (lowerPrompt.contains("最小") || lowerPrompt.contains("min")) {
            return "MIN";
        }
        return "SUM";
    }

    private String mapAccumulatorType(String metricType) {
        return switch (metricType) {
            case "STDDEV", "VARIANCE" -> "WELFORD_STATS";
            case "YOY", "MOM", "DOD" -> "TIME_BUCKET_SUM";
            default -> metricType;
        };
    }

    private String resolveWindowType(String explicit, String metricType, String lowerPrompt) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim().toUpperCase(Locale.ROOT);
        }
        if ("YOY".equals(metricType) || "MOM".equals(metricType) || "DOD".equals(metricType)) {
            return "PERIOD_COMPARE";
        }
        if (lowerPrompt.contains("歷史至今") || lowerPrompt.contains("历史至今") || lowerPrompt.contains("累計")
                || lowerPrompt.contains("累计") || lowerPrompt.contains("lifetime")) {
            return "LIFETIME";
        }
        if (lowerPrompt.contains("近7天") || lowerPrompt.contains("7天") || lowerPrompt.contains("30天")
                || lowerPrompt.contains("滑動") || lowerPrompt.contains("rolling") || lowerPrompt.contains("小時")) {
            return "ROLLING";
        }
        return "LIFETIME";
    }

    private long resolveWindowSizeSeconds(Long explicit, String windowType, String metricType, String lowerPrompt) {
        if (explicit != null && explicit > 0) {
            return explicit;
        }
        if ("LIFETIME".equals(windowType)) {
            return 0L;
        }
        if ("YOY".equals(metricType)) {
            return 365L * 86400L;
        }
        if ("MOM".equals(metricType) || lowerPrompt.contains("30天")) {
            return 30L * 86400L;
        }
        if (lowerPrompt.contains("7天")) {
            return 7L * 86400L;
        }
        if (lowerPrompt.contains("1小時") || lowerPrompt.contains("1小时")) {
            return 3600L;
        }
        return 86400L;
    }

    private String detectAmountField(CrossSourceMetadataContext.KafkaSourceSchema kafka) {
        String raw = String.valueOf(kafka.getTableSchemas()).toLowerCase(Locale.ROOT);
        if (raw.contains("amount")) {
            return "amount";
        }
        if (raw.contains("volume")) {
            return "volume";
        }
        return "amount";
    }

    private String resolveFilterTypeValue(String explicit, String lowerPrompt) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        if (lowerPrompt.contains("出金") || lowerPrompt.contains("提現") || lowerPrompt.contains("withdraw")) {
            return "WITHDRAW";
        }
        if (lowerPrompt.contains("入金") || lowerPrompt.contains("充值") || lowerPrompt.contains("deposit")) {
            return "DEPOSIT";
        }
        return null;
    }

    private static String countRule(CoreLogicSummary summary) {
        return "COUNT(1) per matching event after " + summary.getAmountField() + " > 0"
                + (summary.getFilterBizType() == null ? "" : " and biz_type = " + summary.getFilterBizType())
                + (summary.getDimensions().contains("currency") ? " and nonblank currency" : "")
                + (summary.getFxQualifier() == null ? "" : ". Rate does not weight counts. "
                + "Offline checks reject conflicting rates for " + summary.getFxQualifier());
    }

    static String alignedCode(CoreLogicSummary summary, String metric) {
        var naming = summary.getNaming();
        if (naming == null || !naming.automaticCode()) return summary.getFeatureCode();
        String suffix = AI_COMPILER_MODE.equals(summary.getGenerationMode())
                ? buildWindowCodeSuffix(summary.getWindowType(), Objects.requireNonNullElse(summary.getWindowSizeSeconds(), 0L)) : "";
        return deriveFeatureCode(summary.getDimensions(), metric, !summary.getHbaseLookups().isEmpty(), summary.getFilterBizType()) + suffix;
    }

    static String alignedName(CoreLogicSummary summary, String metric) {
        var naming = summary.getNaming();
        if (naming == null || naming.nameTemplate() == null) return summary.getFeatureName();
        return switch (naming.nameTemplate()) {
            case "DEFAULT" -> deriveFeatureName(summary.getDimensions(), metric, summary.getWindowType(),
                    !summary.getHbaseLookups().isEmpty(), summary.getAmountField(), summary.getFilterBizType());
            case "zh-TW", "zh-CN", "en", "ja" -> AiLocalizedTextBuilder.withdrawalName(
                    naming.nameTemplate(), summary.getWindowSizeSeconds() / 86400, metric);
            default -> summary.getFeatureName();
        };
    }

    private static String deriveFeatureCode(List<String> dims, String metricType, boolean hasFx, String filterType) {
        String dimPart = String.join("_", dims).toLowerCase(Locale.ROOT);
        String fxPart = hasFx ? "_usd" : "";
        String bizPart = filterType != null ? "_" + filterType.toLowerCase(Locale.ROOT) : "_tx";
        return dimPart + fxPart + bizPart + "_" + metricType.toLowerCase(Locale.ROOT);
    }

    private static String deriveFeatureName(List<String> dims, String metricType, String windowType, boolean hasFx,
                                     String amountField, String filterType) {
        if ("COUNT".equals(metricType)) {
            String label = "COUNT(1) · " + (filterType == null ? "" : filterType + " · ") + amountField + " > 0 · ["
                    + String.join("+", dims) + "] · " + windowType;
            // Keep long identifiers intact in the review, even if the display name must be shorter.
            return label.length() <= 128 ? label : "COUNT(1) · " + windowType;
        }
        return "按 [" + String.join("+", dims) + "] " + windowType + (hasFx ? " USD折算" : "") + " " + metricType + " 特徵";
    }

    private static String buildWindowCodeSuffix(String windowType, long seconds) {
        if ("LIFETIME".equals(windowType)) {
            return "_lifetime";
        }
        if (seconds <= 0) {
            return "";
        }
        if (seconds % 86400L == 0) {
            return "_" + (seconds / 86400L) + "d";
        }
        if (seconds % 3600L == 0) {
            return "_" + (seconds / 3600L) + "h";
        }
        return "_" + seconds + "s";
    }

    public static long resolveRollingBucketDurationMs(String windowType, long windowSizeSeconds) {
        if (!"ROLLING".equalsIgnoreCase(windowType) || windowSizeSeconds <= 0) {
            return 0L;
        }
        if (windowSizeSeconds <= 3600L) {
            return 60_000L;
        }
        if (windowSizeSeconds <= 86400L) {
            return 3_600_000L;
        }
        return 86_400_000L;
    }

    private String buildWindowDescription(String windowType, long seconds) {
        if ("LIFETIME".equals(windowType)) {
            return "Historical lifetime with T0 cutoff stitching";
        }
        if ("PERIOD_COMPARE".equals(windowType)) {
            return "Time-bucketed period comparison (" + seconds + "s)";
        }
        if ("ROLLING".equals(windowType) && seconds > 0) {
            long bucketMs = resolveRollingBucketDurationMs(windowType, seconds);
            if (seconds % 86400L == 0 && bucketMs == 86_400_000L) {
                long days = seconds / 86400L;
                return "ROLLING " + days + "d (" + seconds + "s; daily-bucket aligned: [floor(T0/86400000)*86400000 - "
                        + Math.max(0L, days - 1L) + "d, T0])";
            }
            if (seconds % 3600L == 0 && bucketMs == 3_600_000L) {
                long hrs = seconds / 3600L;
                return "ROLLING " + hrs + "h (" + seconds + "s; hourly-bucket aligned: [floor(T0/3600000)*3600000 - "
                        + Math.max(0L, hrs - 1L) + "h, T0])";
            }
            return "ROLLING (" + seconds + "s; bucket=" + (bucketMs / 1000L) + "s inclusive)";
        }
        return windowType + " window (" + seconds + "s)";
    }

    private String buildFormulaDescription(String metricType,
                                           String amountField,
                                           List<CrossSourceMetadataContext.HBaseLookupSchema> lookups,
                                           String fxQualifier) {
        String baseMetric = lookups.isEmpty()
                ? "BigDecimal(" + amountField + ")"
                : "BigDecimal(" + amountField + ") * HBase[" + lookups.get(0).getDatasourceCode() + "]." + fxQualifier;
        String fxNote = lookups.isEmpty()
                ? ""
                : " [USD/USDT=1; missing non-USD FX rate=0]";
        return switch (metricType) {
            case "STDDEV" -> "Welford Online StdDev(" + baseMetric + ")" + fxNote;
            case "VARIANCE" -> "Welford Online Variance(" + baseMetric + ")" + fxNote;
            case "DOD" -> "(CurrentDaySum - PrevDaySum) / PrevDaySum over " + baseMetric + " (zero-guarded)" + fxNote;
            case "MOM" -> "(CurrentMonthSum - PrevMonthSum) / PrevMonthSum over " + baseMetric + " (zero-guarded)" + fxNote;
            case "YOY" -> "(CurrentBucketSum - PrevYearBucketSum) / PrevYearBucketSum over " + baseMetric + " (zero-guarded)" + fxNote;
            case "COUNT" -> "COUNT(1)";
            case "MIN" -> "MIN(" + baseMetric + ")" + fxNote;
            case "MAX" -> "MAX(" + baseMetric + ")" + fxNote;
            default -> "SUM(" + baseMetric + ") with BigDecimal HALF_UP precision" + fxNote;
        };
    }
    private static String requireTarget(Long id, String table) {
        if (id == null || table == null || table.isBlank())
            throw new BdpException("SINK_DATASOURCE_REQUIRED", "A verified sink is required", 400);
        return table.trim();
    }

    private static void recordInputs(CoreLogicSummary summary, String field, String filter, List<String> dimensions,
                                     CrossSourceMetadataContext.DorisTableSchema offline,
                                     List<CrossSourceMetadataContext.HBaseLookupSchema> lookups,
                                     String requestedQualifier) {
        summary.setAmountField(FeatureBindings.identifier(field));
        dimensions.forEach(FeatureBindings::identifier);
        if (filter != null && !filter.matches("[A-Za-z0-9_ -]+"))
            throw new BdpException("INVALID_FEATURE_FILTER", "Unsupported business type", 400);
        summary.setFilterBizType(filter);
        if (offline != null) {
            summary.setOfflineDatasourceId(offline.getDatasourceId());
            summary.setOfflineDatabase(FeatureBindings.identifier(offline.getDatabase()));
            summary.setOfflineTable(FeatureBindings.identifier(offline.getTableName()));
        }
        boolean specified = requestedQualifier != null && !requestedQualifier.isBlank();
        if (lookups.isEmpty()) {
            if (specified)
                throw new BdpException("INVALID_FX_QUALIFIER", "fxQualifier requires a lookup datasource", 400);
            return;
        }
        if (lookups.size() != 1)
            throw new BdpException("INVALID_FX_LOOKUP", "A single FX lookup is required", 400);
        var lookup = lookups.get(0);
        var choices = FeatureBindings.fxQualifiers(lookup);
        if (specified && !choices.contains(requestedQualifier))
            throw new BdpException("INVALID_FX_QUALIFIER", "Select a registered fxQualifier on the chosen lookup", 400);
        if (choices.isEmpty())
            throw new BdpException("INVALID_FX_LOOKUP", "A registered FX qualifier is required", 400);
        if (!specified && choices.size() > 1)
            throw new BdpException("FX_QUALIFIER_REQUIRED", "Select fxQualifier in manual mode for a multi-column FX lookup", 400);
        summary.setFxTable(lookup.getTableName());
        summary.setOfflineFxTable(FeatureBindings.offlineLookup(lookup.getTableName(), lookup.getOfflineTable()));
        summary.setFxQualifier(specified ? requestedQualifier : choices.get(0));
    }

    private CrossSourceMetadataContext.DorisTableSchema resolveOfflineSource(CrossSourceMetadataContext metadata,
            CrossSourceMetadataContext.KafkaSourceSchema kafka, String table, boolean required) {
        Object bound = kafka.getStorageBinding().get("offlineDatasourceId");
        var matches = metadata.getDorisSources().stream().filter(d -> bound != null
                ? bound.toString().equals(String.valueOf(d.getDatasourceId()))
                : Objects.equals(table, d.getTableName()) || Objects.equals("dwd_" + table, d.getTableName())).toList();
        if (matches.size() == 1) return matches.get(0);
        if (required || bound != null) throw new BdpException("OFFLINE_DATASOURCE_REQUIRED", "Bind a unique offline Doris source for this table", 400);
        return null;
    }
}
