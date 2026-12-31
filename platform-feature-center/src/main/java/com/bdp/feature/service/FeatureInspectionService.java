package com.bdp.feature.service;

import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.exception.BdpException;
import static com.bdp.common.domain.BaselineNamespace.SENTINEL_KEY;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.dto.*;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.entity.BdpFeatureVerifyLogEntity;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.repository.BdpFeatureVerifyLogRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Task 4.1: Online Feature Value Inspection (Single & Composite Dimension Lookup)
 * and Independent Doris Offline Recalculation Reconciliation Service.
 */
@Service
public class FeatureInspectionService {

    private final BdpFeatureMetaRepository featureMetaRepository;
    private final BdpFeatureVerifyLogRepository verifyLogRepository;
    private final DatasourceService datasourceService;
    private final FeatureStorageAccessor storageAccessor;
    private final ObjectMapper objectMapper;
    private final OfflineDatasourceResolver offline;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final BaselineEvidence baselines;

    private final com.bdp.feature.service.FeatureEnvironmentSupport environment;

    public FeatureInspectionService(BdpFeatureMetaRepository featureMetaRepository,
                                    BdpFeatureVerifyLogRepository verifyLogRepository,
                                    DatasourceService datasourceService,
                                    FeatureStorageAccessor storageAccessor,
                                    ObjectMapper objectMapper,
            com.bdp.feature.service.FeatureEnvironmentSupport environment, OfflineDatasourceResolver offline,
            org.springframework.jdbc.core.JdbcTemplate jdbc, BaselineEvidence baselines) {
        this.jdbc = jdbc;
        this.baselines = baselines;
        this.environment = environment; this.offline = offline;
        this.featureMetaRepository = featureMetaRepository;
        this.verifyLogRepository = verifyLogRepository;
        this.datasourceService = datasourceService;
        this.storageAccessor = storageAccessor;
        this.objectMapper = objectMapper;
    }

    /**
     * Live multi-dimension feature value lookup matching Flink CompositeKeyEncoder format:
     *   dim1=val1#dim2=val2 (ordered strictly according to feature.dimensions).
     */
    public FeatureValueQueryResponse queryLiveValue(Long featureId, FeatureValueQueryRequest req) {
        BdpFeatureMetaEntity entity = featureMetaRepository.findById(featureId)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found: " + featureId, 404));
        environment.check(entity.getEnvironmentId(), "FEATURE", featureId);

        List<String> dims = readStringList(entity.getDimensionsJson());
        String compositeKey;
        Map<String, String> resolvedDims = new LinkedHashMap<>();

        if (req != null && req.getCompositeKey() != null && !req.getCompositeKey().isBlank()) {
            compositeKey = req.getCompositeKey().trim();
            for (String part : compositeKey.split("#")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    resolvedDims.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                }
            }
        } else {
            Map<String, String> supplied = (req == null || req.getDimensions() == null)
                    ? Collections.emptyMap() : req.getDimensions();
            compositeKey = encodeCompositeKey(dims, supplied, resolvedDims);
        }

        var sink = new FeatureSinkResolver(datasourceService).resolve(entity.getEnvironmentId(), entity.getSinkDatasourceId(), null, null);
        Optional<FeatureStorageAccessor.StoredFeatureValue> storedOpt = SENTINEL_KEY.equals(compositeKey)
                ? Optional.empty() : storageAccessor.readOnlineValue(
                entity.getEnvironmentId(), entity.getSinkDatasourceId(), entity.getFeatureCode(), compositeKey);

        FeatureValueQueryResponse resp = new FeatureValueQueryResponse();
        resp.setFeatureId(entity.getId());
        resp.setFeatureCode(entity.getFeatureCode());
        resp.setFeatureName(entity.getFeatureName());
        resp.setStatus(entity.getStatus());
        resp.setStorageType("HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS");
        resp.setTargetTable(sink.getTableName());
        resp.setCompositeKey(compositeKey);
        resp.setDimensions(resolvedDims);
        resp.setCutoffTs(entity.getCutoffTs());

        if (storedOpt.isPresent()) {
            FeatureStorageAccessor.StoredFeatureValue v = storedOpt.get();
            resp.setFound(true);
            resp.setBaseVal(v.baseVal() == null ? BigDecimal.ZERO : v.baseVal());
            resp.setRtDelta(v.rtDelta() == null ? BigDecimal.ZERO : v.rtDelta());
            resp.setTotalVal(v.totalVal() == null ? BigDecimal.ZERO : v.totalVal());
            resp.setVersion(v.version());
            resp.setCutoffTs(v.cutoffTs());
            resp.setUpdatedAt(v.updatedAt());
            resp.setMessage("Live value retrieved from " + resp.getStorageType() + " (" + resp.getTargetTable() + ")");
        } else {
            resp.setFound(false);
            resp.setBaseVal(BigDecimal.ZERO);
            resp.setRtDelta(BigDecimal.ZERO);
            resp.setTotalVal(BigDecimal.ZERO);
            resp.setVersion(entity.getVersion());
            resp.setMessage("No record found in " + entity.getStorageType() + " for key '" + compositeKey + "'");
        }
        return resp;
    }

    private static BdpException notReady() {
        return new BdpException("FEATURE_NOT_READY_FOR_VERIFICATION",
                "Acceptance requires an online feature and a checkpoint for its current version and active attempt", 409);
    }

    private void requireAcceptance(BdpFeatureMetaEntity f) {
        if (f.getStatus() != 1 || !"ONLINE".equals(f.getLifecycleStage()) || f.getJobId() == null
                || f.getLoadAttemptId() == null || !f.getVersion().equals(f.getLoadFeatureVersion())
                || f.getReadyCheckpointId() == null || f.getReadyCheckpointId() <= 0
                || ("LIFETIME".equals(f.getWindowType()) && !baselines.valid(f))) throw notReady();
        var evidence = jdbc.queryForList("""
                SELECT a.id FROM bdp_job_submission_attempt a
                JOIN bdp_compute_job j ON j.id=a.job_id AND j.environment_id=a.environment_id AND j.active_attempt_id=a.id
                WHERE a.job_id=? AND a.environment_id=? AND a.id=? AND a.status IN ('RUNNING','ONLINE','REPLAYING')
                  AND a.catchup_completed=1 AND a.post_catchup_checkpoint_id>=?
                FOR UPDATE
                """, f.getJobId(), f.getEnvironmentId(), f.getLoadAttemptId(), f.getReadyCheckpointId());
        if (evidence.size() != 1) throw notReady();
    }

    /**
     * Reconcile online stored feature values (HBase or Doris) against an independent Doris SQL offline recalculation.
     * Persists the full comparison report to bdp_feature_verify_log.
     */
    @Transactional
    public FeatureVerifyResponse verifyFeature(Long featureId, FeatureVerifyRequest req) {
        environment.mutation();
        boolean diagnostic = req != null && Boolean.TRUE.equals(req.getDiagnosticOnly());
        if (!diagnostic) {
            jdbc.queryForList("SELECT id FROM bdp_compute_job WHERE environment_id=? AND id="
                    + "(SELECT job_id FROM bdp_feature_meta WHERE id=?) FOR UPDATE", environment.id(), featureId);
        }
        BdpFeatureMetaEntity entity = featureMetaRepository.findByIdForUpdate(featureId)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found: " + featureId, 404));
        environment.check(entity.getEnvironmentId(), "FEATURE", featureId);

        FeatureVerifyRequest effectiveReq = req == null ? new FeatureVerifyRequest() : req;
        if (!diagnostic) requireAcceptance(entity);
        long asOf = effectiveReq.getAsOfTs() == null ? System.currentTimeMillis() : effectiveReq.getAsOfTs();
        if (asOf <= 0) throw new BdpException("INVALID_VERIFICATION_TIME", "Positive asOfTs required", 400);
        BigDecimal tolerance = !diagnostic ? BigDecimal.ZERO : effectiveReq.getTolerance() == null
                ? new BigDecimal("0.001")
                : effectiveReq.getTolerance().abs();
        int sampleLimit = (effectiveReq.getSampleLimit() == null || effectiveReq.getSampleLimit() <= 0)
                ? 20 : Math.min(effectiveReq.getSampleLimit(), 200);

        List<String> dims = readStringList(entity.getDimensionsJson());
        if (effectiveReq.getCustomOfflineSql() != null && !effectiveReq.getCustomOfflineSql().isBlank())
            throw new BdpException("CUSTOM_OFFLINE_SQL_NOT_ALLOWED", "Verification uses the compiled feature definition", 400);
        new FeatureSinkResolver(datasourceService).resolve(entity.getEnvironmentId(), entity.getSinkDatasourceId(), null, null);
        var source = offline.resolve(entity);

        // 1. Collect explicit target composite keys (if user provided any)
        Set<String> targetKeys = new LinkedHashSet<>();
        if (effectiveReq.getCompositeKeys() != null) {
            for (String ck : effectiveReq.getCompositeKeys()) {
                if (ck != null && !ck.isBlank()) {
                    targetKeys.add(ck.trim());
                }
            }
        }
        if (effectiveReq.getSampleKeys() != null) {
            for (Map<String, String> sampleMap : effectiveReq.getSampleKeys()) {
                if (sampleMap != null && !sampleMap.isEmpty()) {
                    targetKeys.add(encodeCompositeKey(dims, sampleMap, new LinkedHashMap<>()));
                }
            }
        }

        // 2. Build and execute independent Doris offline recalculation SQL
        String offlineSql = buildSql(entity, dims, source, asOf);
        Map<String, BigDecimal> offlineMap = storageAccessor.runDorisOfflineRecalculation(
                entity.getEnvironmentId(), source.getDatasourceId(), offlineSql);

        if (offlineMap.containsKey(FxSql.CONFLICT))
            throw new BdpException(FxSql.CONFLICT, "Conflicting exchange rates for a matched currency", 409);

        // 3. Auto-discover online sample keys if caller did not restrict to explicit keys
        Map<String, FeatureStorageAccessor.StoredFeatureValue> onlineCache = new LinkedHashMap<>();
        if (targetKeys.isEmpty()) {
            List<FeatureStorageAccessor.StoredFeatureValue> onlineSamples = storageAccessor.listOnlineValues(
                    entity.getEnvironmentId(), entity.getSinkDatasourceId(), entity.getFeatureCode(), sampleLimit);
            for (FeatureStorageAccessor.StoredFeatureValue v : onlineSamples) {
                if (v.compositeKey() != null && !v.compositeKey().isBlank() && !SENTINEL_KEY.equals(v.compositeKey())) {
                    targetKeys.add(v.compositeKey());
                    onlineCache.put(v.compositeKey(), v);
                }
            }
            // Include any offline keys not yet seen up to sampleLimit
            for (String offlineKey : offlineMap.keySet()) {
                if (targetKeys.size() >= sampleLimit) {
                    break;
                }
                if (!SENTINEL_KEY.equals(offlineKey)) targetKeys.add(offlineKey);
            }
        }

        // 4. Compare online value vs offline recalculation per composite key within tolerance
        List<FeatureVerifyItem> items = new ArrayList<>();
        int mismatchCount = 0;

        targetKeys.remove(SENTINEL_KEY);
        for (String compositeKey : targetKeys) {
            FeatureStorageAccessor.StoredFeatureValue onlineVal = onlineCache.get(compositeKey);
            if (onlineVal == null) {
                onlineVal = storageAccessor.readOnlineValue(
                        entity.getEnvironmentId(), entity.getSinkDatasourceId(), entity.getFeatureCode(), compositeKey)
                        .orElse(null);
            }
            BigDecimal onlineTotal = onlineVal != null && onlineVal.totalVal() != null ? onlineVal.totalVal() : null;
            BigDecimal offlineExpected = offlineMap.get(compositeKey);

            FeatureVerifyItem item = new FeatureVerifyItem();
            item.setCompositeKey(compositeKey);
            item.setOnlineValue(onlineTotal);
            item.setOfflineExpectedValue(offlineExpected);
            item.setBaseVal(onlineVal != null ? onlineVal.baseVal() : null);
            item.setRtDelta(onlineVal != null ? onlineVal.rtDelta() : null);

            if (onlineTotal == null && offlineExpected == null) {
                item.setDelta(BigDecimal.ZERO);
                item.setPassed(false);
                item.setNote("Key not found in either online storage or Doris offline source");
                mismatchCount++;
            } else if (onlineTotal == null) {
                item.setDelta(offlineExpected.abs().setScale(8, RoundingMode.HALF_UP));
                item.setPassed(false);
                item.setNote("Missing in online " + entity.getStorageType() + " storage");
                mismatchCount++;
            } else if (offlineExpected == null) {
                item.setDelta(onlineTotal.abs().setScale(8, RoundingMode.HALF_UP));
                item.setPassed(false);
                item.setNote("Missing in Doris offline recalculation");
                mismatchCount++;
            } else {
                BigDecimal delta = onlineTotal.subtract(offlineExpected).abs();
                boolean current = diagnostic || (Objects.equals(onlineVal.version(), entity.getVersion())
                        && (!"LIFETIME".equals(entity.getWindowType()) || Objects.equals(onlineVal.cutoffTs(), entity.getCutoffTs())));
                boolean within = current && delta.compareTo(tolerance) <= 0;
                item.setDelta(delta);
                item.setPassed(within);
                item.setNote(!current ? "Online feature version or cutoff does not match" : within
                        ? "Matched within tolerance <= " + tolerance.toPlainString()
                        : "EXCEEDED tolerance " + tolerance.toPlainString() + " (delta=" + delta.toPlainString() + ")");
                if (!within) {
                    mismatchCount++;
                }
            }
            items.add(item);
        }

        String verifyStatus = (!items.isEmpty() && mismatchCount == 0) ? "PASSED" : "FAILED";
        Instant now = Instant.now();

        Map<String, Object> detailsPayload = new LinkedHashMap<>();
        detailsPayload.put("compiledSql", true);
        detailsPayload.put("offlineSql", offlineSql);
        detailsPayload.put("items", items);

        BdpFeatureVerifyLogEntity logEntity = new BdpFeatureVerifyLogEntity();
        logEntity.setFeatureId(entity.getId());
        logEntity.setVerificationMode(diagnostic ? "DIAGNOSTIC" : "CUTOVER_ACCEPTANCE");
        logEntity.setAttemptId(entity.getLoadAttemptId());
        logEntity.setFeatureVersion(entity.getVersion());
        logEntity.setCheckpointId(entity.getReadyCheckpointId());
        logEntity.setAsOfTs(asOf);
        logEntity.setFeatureCode(entity.getFeatureCode());
        logEntity.setStorageType(entity.getStorageType());
        logEntity.setTolerance(tolerance.setScale(8, RoundingMode.HALF_UP));
        logEntity.setSampleCount(items.size());
        logEntity.setMismatchCount(mismatchCount);
        logEntity.setVerifyStatus(verifyStatus);
        logEntity.setDetailsJson(writeJson(detailsPayload));
        logEntity.setVerifiedAt(now);
        logEntity = verifyLogRepository.save(logEntity);

        return toVerifyResponse(logEntity, offlineSql, items);
    }

    public List<FeatureVerifyResponse> listVerifyLogs(Long featureId) {
        var feature = featureMetaRepository.findById(featureId).orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found", 404));
        environment.check(feature.getEnvironmentId(), "FEATURE", featureId);
        return verifyLogRepository.findByFeatureIdOrderByVerifiedAtDesc(featureId).stream()
                .map(this::fromLogEntity)
                .toList();
    }

    /**
     * Deterministically encodes composite dimension key matching Flink CompositeKeyEncoder:
     *   dim1=val1#dim2=val2
     */
    public static String encodeCompositeKey(List<String> orderedDimensions,
                                            Map<String, String> suppliedValues,
                                            Map<String, String> outResolved) {
        if (orderedDimensions == null || orderedDimensions.isEmpty()) {
            throw new BdpException("INVALID_DIMENSIONS", "Feature has no configured dimension keys", 400);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < orderedDimensions.size(); i++) {
            String dim = orderedDimensions.get(i);
            String val = suppliedValues == null ? null : suppliedValues.get(dim);
            String trimmed = val == null ? "" : val.trim();
            if (DimensionKeys.isEmpty(trimmed)) {
                throw new BdpException("MISSING_DIMENSION_VALUE",
                        "Missing required dimension value for key '" + dim + "'. Required dimensions: " + orderedDimensions, 400);
            }
            if (outResolved != null) {
                outResolved.put(dim, trimmed);
            }
            if (i > 0) {
                sb.append('#');
            }
            sb.append(dim).append('=').append(trimmed);
        }
        return sb.toString();
    }

    /**
     * Builds independent Doris offline recalculation SQL for full ground-truth verification.
     */
    public String buildIndependentOfflineRecalcSql(BdpFeatureMetaEntity entity,
                                                   List<String> dims,
                                                   String dorisDb,
                                                   Long asOfTs) {
        var source = offline.resolve(entity);
        if (!Objects.equals(dorisDb, source.getConnectionConfig().get("database"))
                || !Objects.equals(dims, readStringList(entity.getDimensionsJson())))
            throw new BdpException("INVALID_VERIFICATION_OVERRIDE", "Verification inputs differ from compiled feature", 400);
        return buildSql(entity, dims, source, asOfTs);
    }

    private String buildSql(BdpFeatureMetaEntity entity, List<String> dims, ResolvedStorageSpecDto source, Long asOfTs) {
        CoreLogicSummary summary = readSummary(entity.getCoreLogicSummary());
        if (summary == null || summary.getAmountField() == null || dims.isEmpty() || !dims.equals(summary.getDimensions()))
            throw new BdpException("FEATURE_RECOMPILE_REQUIRED", "Recompile the feature before verification", 409);
        dims.forEach(FeatureBindings::identifier);
        String dorisDb = FeatureBindings.identifier((String) source.getConnectionConfig().get("database"));
        String offlineTable = FeatureBindings.identifier(source.getTableName());
        String amountField = FeatureBindings.identifier(summary.getAmountField());
        String filterBizType = summary.getFilterBizType();
        if (filterBizType != null && !filterBizType.matches("[A-Za-z0-9_ -]+"))
            throw new BdpException("INVALID_FEATURE_FILTER", "Invalid compiled filter", 400);

        // The offline resolver has verified the compiled lookup ID, table and qualifier.
        boolean hasFxLookup = summary.getFxTable() != null;
        String fxTable = hasFxLookup ? FeatureBindings.offlineLookup(summary.getFxTable(), summary.getOfflineFxTable()) : null;
        String fxQualifier = hasFxLookup ? FeatureBindings.identifier(summary.getFxQualifier()) : null;

        String valueExpr = hasFxLookup
                ? FxSql.amount(amountField)
                : "CAST(t." + amountField + " AS DECIMAL(38, 8))";

        String metric = entity.getMetricType() == null ? "SUM" : entity.getMetricType().toUpperCase(Locale.ROOT);
        String windowType = entity.getWindowType() == null ? "LIFETIME" : entity.getWindowType().toUpperCase(Locale.ROOT);

        var projection = FxSql.source(dorisDb, offlineTable, dims, amountField, filterBizType != null, hasFxLookup);
        String sourceTable = projection.sql();
        String parts = dims.stream().map(d -> "CONCAT('" + d + "=', CAST(t." + projection.keys().get(d) + " AS STRING))")
                .collect(Collectors.joining(", "));
        String compositeKeyExpr = dims.size() == 1 ? parts : "CONCAT_WS('#', " + parts + ")";

        StringBuilder whereClause = new StringBuilder();
        whereClause.append("WHERE t.").append(amountField).append(" IS NOT NULL AND t.").append(amountField).append(" > 0 ");
        for (String d : projection.keys().values()) {
            whereClause.append("AND t.").append(d).append(" IS NOT NULL AND CAST(t.").append(d).append(" AS STRING) <> '' ");
        }
        if (filterBizType != null && !filterBizType.isBlank()) {
            whereClause.append("AND UPPER(t.biz_type) = '").append(filterBizType.toUpperCase(Locale.ROOT)).append("' ");
        }
        if (asOfTs != null && asOfTs > 0) {
            whereClause.append("AND t.event_time <= ").append(asOfTs).append(" ");
        }

        String joinClause = hasFxLookup ? FxSql.join(dorisDb, fxTable, fxQualifier) : "";
        String select = FxSql.select(hasFxLookup, metric);
        String conflictColumn = hasFxLookup ? "fx.rate_conflict AS rate_conflict, " : "";

        // Period-over-period growth rate reconciliation (DoD / MoM / YoY) matching TimeBucketWindowView + safeGrowthRate
        if ("DOD".equals(metric) || "MOM".equals(metric) || "YOY".equals(metric)) {
            long bucketDurMs = "DOD".equals(metric) ? 86_400_000L : 30L * 86_400_000L;
            long offsetBuckets = "YOY".equals(metric) ? 12L : 1L;
            long offsetMs = bucketDurMs * offsetBuckets;
            String conflict = hasFxLookup ? "c.rate_conflict = 1 OR p.rate_conflict = 1" : null;
            String growth = "CASE WHEN COALESCE(p.bucket_sum, 0) = 0 THEN 0.000000 "
                    + "ELSE ROUND((c.bucket_sum - p.bucket_sum) / p.bucket_sum, 6) END";
            return "WITH filtered AS ("
                    + "SELECT " + compositeKeyExpr + " AS composite_key, " + conflictColumn
                    + "FLOOR(t.event_time / " + bucketDurMs + ") * " + bucketDurMs + " AS bucket_epoch, "
                    + valueExpr + " AS metric_val "
                    + "FROM " + sourceTable + " AS t "
                    + joinClause
                    + whereClause
                    + "), "
                    + "bucketed AS ("
                    + "SELECT composite_key, bucket_epoch, "
                    + (hasFxLookup ? "MAX(rate_conflict) AS rate_conflict, " : "")
                    + "SUM(metric_val) AS bucket_sum "
                    + "FROM filtered GROUP BY composite_key, bucket_epoch"
                    + "), "
                    + "key_latest AS ("
                    + "SELECT composite_key, MAX(bucket_epoch) AS curr_bucket "
                    + "FROM bucketed GROUP BY composite_key"
                    + ") "
                    + select + FxSql.checkedKey("l.composite_key", conflict) + " AS composite_key, "
                    + "CAST(" + FxSql.checkedValue(growth, conflict) + " AS DECIMAL(38, 8)) AS expected_val "
                    + "FROM key_latest AS l "
                    + "INNER JOIN bucketed AS c ON l.composite_key = c.composite_key AND l.curr_bucket = c.bucket_epoch "
                    + "LEFT JOIN bucketed AS p ON l.composite_key = p.composite_key AND (l.curr_bucket - " + offsetMs + ") = p.bucket_epoch";
        }

        // Flink anchors each key at its latest eligible event. Tumbling uses exactly that bucket.
        if ("ROLLING".equals(windowType) || "TUMBLING".equals(windowType)) {
            Long winSec = entity.getWindowSizeSeconds();
            if (winSec == null || winSec <= 0 || winSec > Long.MAX_VALUE / 1000)
                throw new BdpException("INVALID_FEATURE_WINDOW", "Invalid window duration", 400);
            long bucketDurMs = "TUMBLING".equals(windowType) ? winSec * 1000L
                    : winSec <= 3600L ? 60_000L : (winSec <= 86400L ? 3_600_000L : 86_400_000L);
            long winSpanMinusBucketMs = Math.max(0L, winSec * 1000L - bucketDurMs);
            String conflict = hasFxLookup ? "MAX(f.rate_conflict) = 1" : null;
            String rollingAggExpr = switch (metric) {
                case "STDDEV" -> "COALESCE(STDDEV_POP(f.metric_val), 0)";
                case "VARIANCE" -> "COALESCE(VAR_POP(f.metric_val), 0)";
                case "COUNT" -> "COUNT(1)";
                case "MIN" -> "MIN(f.metric_val)";
                case "MAX" -> "MAX(f.metric_val)";
                default -> "SUM(f.metric_val)";
            };
            return "WITH filtered AS ("
                    + "SELECT " + compositeKeyExpr + " AS composite_key, " + conflictColumn
                    + valueExpr + " AS metric_val, "
                    + "FLOOR(t.event_time / " + bucketDurMs + ") * " + bucketDurMs + " AS bucket_epoch "
                    + "FROM " + sourceTable + " AS t "
                    + joinClause
                    + whereClause
                    + "), "
                    + "key_anchors AS ("
                    + "SELECT composite_key, MAX(bucket_epoch) AS curr_bucket "
                    + "FROM filtered GROUP BY composite_key"
                    + ") "
                    + select + FxSql.checkedKey("f.composite_key", conflict) + " AS composite_key, "
                    + "CAST(" + FxSql.checkedValue(rollingAggExpr, conflict) + " AS DECIMAL(38, 8)) AS expected_val "
                    + "FROM filtered AS f "
                    + "INNER JOIN key_anchors AS a ON f.composite_key = a.composite_key "
                    + "WHERE f.bucket_epoch >= a.curr_bucket - " + winSpanMinusBucketMs + " "
                    + "AND f.bucket_epoch <= a.curr_bucket "
                    + "GROUP BY f.composite_key";
        }

        String aggExpr = switch (metric) {
            case "STDDEV" -> "COALESCE(STDDEV_POP(" + valueExpr + "), 0)";
            case "VARIANCE" -> "COALESCE(VAR_POP(" + valueExpr + "), 0)";
            case "COUNT" -> "COUNT(1)";
            case "MIN" -> "MIN(" + valueExpr + ")";
            case "MAX" -> "MAX(" + valueExpr + ")";
            default -> "SUM(" + valueExpr + ")";
        };

        String conflict = hasFxLookup ? "MAX(fx.rate_conflict) = 1" : null;
        String groupByClause = projection.keys().values().stream().map(d -> "t." + d).collect(Collectors.joining(", "));

        StringBuilder sql = new StringBuilder();
        sql.append(select)
                .append(FxSql.checkedKey(compositeKeyExpr, conflict)).append(" AS composite_key, ")
                .append("CAST(").append(FxSql.checkedValue(aggExpr, conflict)).append(" AS DECIMAL(38, 8)) AS expected_val ")
                .append("FROM ").append(sourceTable).append(" AS t ")
                .append(joinClause)
                .append(whereClause)
                .append("GROUP BY ").append(groupByClause);
        return sql.toString();
    }

    private FeatureVerifyResponse fromLogEntity(BdpFeatureVerifyLogEntity log) {
        String offlineSql = null;
        List<FeatureVerifyItem> items = new ArrayList<>();
        if (log.getDetailsJson() != null && !log.getDetailsJson().isBlank()) {
            try {
                Map<String, Object> parsed = objectMapper.readValue(log.getDetailsJson(), new TypeReference<>() {
                });
                if (Boolean.TRUE.equals(parsed.get("compiledSql")) && parsed.get("offlineSql") instanceof String sql)
                    offlineSql = sql;
                if (parsed.get("items") != null) {
                    items = objectMapper.convertValue(parsed.get("items"), new TypeReference<>() {
                    });
                }
            } catch (Exception ignored) {
            }
        }
        return toVerifyResponse(log, offlineSql, items);
    }

    private FeatureVerifyResponse toVerifyResponse(BdpFeatureVerifyLogEntity log,
                                                   String offlineSql,
                                                   List<FeatureVerifyItem> items) {
        FeatureVerifyResponse resp = new FeatureVerifyResponse();
        resp.setLogId(log.getId());
        resp.setVerificationMode(log.getVerificationMode());
        resp.setAttemptId(log.getAttemptId());
        resp.setFeatureVersion(log.getFeatureVersion());
        resp.setCheckpointId(log.getCheckpointId());
        resp.setAsOfTs(log.getAsOfTs());
        resp.setFeatureId(log.getFeatureId());
        resp.setFeatureCode(log.getFeatureCode());
        resp.setStorageType(log.getStorageType());
        resp.setVerifyStatus(log.getVerifyStatus());
        resp.setTolerance(log.getTolerance());
        resp.setSampleCount(log.getSampleCount());
        resp.setMismatchCount(log.getMismatchCount());
        resp.setVerifiedAt(log.getVerifiedAt());
        resp.setOfflineSql(offlineSql);
        resp.setItems(items);
        return resp;
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }

    private CoreLogicSummary readSummary(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, CoreLogicSummary.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    @Transactional(readOnly = true)
    public FeatureValueQueryResponse queryLiveValue(Long environmentId, Long id, FeatureValueQueryRequest request) {
        return environment.inEnvironment(environmentId, () -> queryLiveValue(id, request));
    }
    @Transactional
    public FeatureVerifyResponse verifyFeature(Long environmentId, Long id, FeatureVerifyRequest request) {
        return environment.inEnvironment(environmentId, () -> verifyFeature(id, request));
    }
    @Transactional(readOnly = true)
    public List<FeatureVerifyResponse> listVerifyLogs(Long environmentId, Long id) {
        return environment.inEnvironment(environmentId, () -> listVerifyLogs(id));
    }
}
