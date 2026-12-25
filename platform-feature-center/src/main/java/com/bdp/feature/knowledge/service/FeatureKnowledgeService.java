package com.bdp.feature.knowledge.service;

import com.bdp.common.exception.BdpException;
import com.bdp.datasource.dto.DatasourceResponse;
import com.bdp.datasource.service.DatasourceService;
import com.bdp.feature.ai.service.AiLocalizedTextBuilder;
import com.bdp.feature.dto.CoreLogicSummary;
import com.bdp.feature.entity.BdpFeatureKnowledgeEntity;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeItem;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeRebuildResponse;
import com.bdp.feature.repository.BdpFeatureKnowledgeRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * MySQL-backed Feature Knowledge Base service:
 * - Idempotently syncs ONLY confirmed features from bdp_feature_meta into bdp_feature_knowledge.
 * - Supports full rebuild without duplicates or draft pollution.
 * - Never stores or sends credentials, connection strings, raw Groovy/Python scripts, or raw business rows.
 * - Powers both the UI Knowledge Base search/detail tab and grounded AI existing-feature Q&A.
 */
@Service
public class FeatureKnowledgeService {

    private static final Logger LOG = LoggerFactory.getLogger(FeatureKnowledgeService.class);

    private static final Pattern LIST_FEATURES_PATTERN = Pattern.compile(
            "(有哪些特徵|有哪些特征|已有特徵|已有特征|現有特徵|现有特征|已上線特徵|已上线特征|特徵清單|特征清单|特徵列表|特征列表|查詢特徵|查询特征|查一下特徵|查一下特征|"
                    + "どんな特徴量|既存の特徴量|特徴量一覧|特徴量を教えて|"
                    + "what\\s+features\\s+(exist|are\\s+online|do\\s+we\\s+have)|list\\s+(all\\s+)?(existing\\s+|online\\s+)?features|show\\s+(all\\s+)?existing\\s+features)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern DETAIL_QUERY_HINT = Pattern.compile(
            "(口徑|口径|定義|定义|詳情|详情|公式|怎麼算|怎么算|如何計算|如何计算|查看|查詢|查询|說明|说明|介紹|介绍|"
                    + "詳細|仕様|計算式|教えて|describe|explain|detail|definition|formula|lookup|check\\s+feature)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern FEATURE_CODE_CANDIDATE = Pattern.compile("\\b([a-z][a-z0-9]*(?:_[a-z0-9]+){1,8})\\b");

    private final BdpFeatureKnowledgeRepository knowledgeRepository;
    private final BdpFeatureMetaRepository featureMetaRepository;
    private final DatasourceService datasourceService;
    private final ObjectMapper objectMapper;
    private final boolean syncOnStartup;

    public record KnowledgeAnswerResult(
            String answerText,
            List<FeatureKnowledgeItem> matchedItems
    ) {
    }

    private final com.bdp.feature.service.FeatureEnvironmentSupport environment;

    public FeatureKnowledgeService(BdpFeatureKnowledgeRepository knowledgeRepository,
                                   BdpFeatureMetaRepository featureMetaRepository,
                                   DatasourceService datasourceService,
                                   ObjectMapper objectMapper,
                                   @Value("${bdp.knowledge.sync-on-startup:true}") boolean syncOnStartup,
            com.bdp.feature.service.FeatureEnvironmentSupport environment) {
        this.knowledgeRepository = knowledgeRepository;
        this.featureMetaRepository = featureMetaRepository;
        this.datasourceService = datasourceService;
        this.objectMapper = objectMapper;
        this.syncOnStartup = syncOnStartup;
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!syncOnStartup || environment.locked()) {
            return;
        }
        try {
            for (Long envId : environment.activeEnvironmentIds()) {
            FeatureKnowledgeRebuildResponse res = environment.inEnvironment(envId, this::rebuildAll);
            LOG.info("Feature Knowledge Base startup sync completed: confirmed={}, upserted={}, removedOrphans={}",
                    res.getTotalConfirmedFeatures(), res.getUpsertedCount(), res.getRemovedOrphanCount());
            }
        } catch (Exception ex) {
            LOG.warn("FEATURE_KNOWLEDGE_STARTUP_SYNC_FAILED");
        }
    }

    @Transactional
    public FeatureKnowledgeItem syncFeature(BdpFeatureMetaEntity meta) {
        environment.mutation();
        if (meta == null || meta.getId() == null) {
            throw new BdpException("KNOWLEDGE_INVALID_FEATURE", "Cannot sync unsaved feature into knowledge base", 400);
        }
        environment.check(meta.getEnvironmentId(), "FEATURE", meta.getId());
        BdpFeatureKnowledgeEntity entry = knowledgeRepository.findByEnvironmentIdAndFeatureId(meta.getEnvironmentId(), meta.getId())
                .or(() -> knowledgeRepository.findByEnvironmentIdAndFeatureCodeIgnoreCase(meta.getEnvironmentId(), meta.getFeatureCode()))
                .orElseGet(BdpFeatureKnowledgeEntity::new);

        CoreLogicSummary summary = parseSummary(meta.getCoreLogicSummary());
        List<String> dims = readStringList(meta.getDimensionsJson());
        String sourceDsCode = resolveDatasourceCode(meta, summary);
        List<String> lookups = summary != null && summary.getHbaseLookups() != null
                ? summary.getHbaseLookups() : List.of();
        List<String> filters = summary != null && summary.getFilterConditions() != null
                ? summary.getFilterConditions() : List.of();
        String accumulator = summary != null && summary.getAccumulatorType() != null
                ? summary.getAccumulatorType() : meta.getMetricType();
        String windowDesc = summary != null && summary.getWindowDescription() != null
                ? summary.getWindowDescription() : buildFallbackWindowDesc(meta);
        String formulaDesc = summary != null && summary.getFormulaDescription() != null
                ? summary.getFormulaDescription() : (meta.getMetricType() + " over " + meta.getSourceTable());
        String cutoffStrategy = summary != null ? summary.getCutoffStrategy() : null;

        entry.setEnvironmentId(meta.getEnvironmentId());
        entry.setFeatureId(meta.getId());
        entry.setFeatureCode(meta.getFeatureCode());
        entry.setFeatureName(meta.getFeatureName());
        entry.setFeatureVersion(meta.getVersion() == null ? 1 : meta.getVersion());
        entry.setFeatureStatus(meta.getStatus() == null ? 0 : meta.getStatus());
        entry.setBackfillStatus(meta.getBackfillStatus() == null ? "NONE" : meta.getBackfillStatus());
        entry.setSourceDatasourceCode(sourceDsCode);
        entry.setSourceTable(meta.getSourceTable());
        entry.setDimensionsJson(writeJson(dims));
        entry.setHbaseLookupsJson(writeJson(lookups));
        entry.setMetricType(meta.getMetricType());
        entry.setAccumulatorType(accumulator);
        entry.setWindowType(meta.getWindowType());
        entry.setWindowSizeSeconds(meta.getWindowSizeSeconds());
        entry.setWindowDescription(truncate(windowDesc, 250));
        entry.setFormulaDescription(formulaDesc);
        entry.setFilterConditionsJson(writeJson(filters));
        entry.setCutoffStrategy(cutoffStrategy);
        entry.setStorageType(meta.getStorageType());
        entry.setTargetTable(meta.getTargetTable());
        entry.setFeatureCreatedAt(meta.getCreatedAt());
        entry.setFeatureUpdatedAt(meta.getUpdatedAt());
        entry.setSyncedAt(Instant.now());

        String summaryText = buildSafeSummaryText(entry, dims, lookups, filters);
        entry.setSummaryText(summaryText);
        entry.setSearchTokens(buildSearchTokens(entry, dims, lookups, filters));

        entry = knowledgeRepository.save(entry);
        return toDto(entry);
    }

    @Transactional
    public FeatureKnowledgeRebuildResponse rebuildAll() {
        environment.mutation();
        List<BdpFeatureMetaEntity> allConfirmed = featureMetaRepository.findByEnvironmentIdOrderByIdAsc(environment.id());
        Set<Long> validIds = new HashSet<>();
        int upserted = 0;
        for (BdpFeatureMetaEntity meta : allConfirmed) {
            if (meta.getId() != null) {
                validIds.add(meta.getId());
                syncFeature(meta);
                upserted++;
            }
        }
        int removed = 0;
        for (BdpFeatureKnowledgeEntity existing : knowledgeRepository.findByEnvironmentIdOrderByFeatureIdAsc(environment.id())) {
            if (!validIds.contains(existing.getFeatureId())) {
                knowledgeRepository.delete(existing);
                removed++;
            }
        }
        FeatureKnowledgeRebuildResponse resp = new FeatureKnowledgeRebuildResponse();
        resp.setTotalConfirmedFeatures(allConfirmed.size());
        resp.setUpsertedCount(upserted);
        resp.setRemovedOrphanCount(removed);
        resp.setRebuiltAt(Instant.now());
        return resp;
    }

    @Transactional(readOnly = true)
    public List<FeatureKnowledgeItem> search(String query, Integer status, int limit) {
        int cappedLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        String[] terms = q.isBlank() ? new String[0] : q.split("\\s+");

        return knowledgeRepository.findByEnvironmentIdOrderByFeatureIdAsc(environment.id()).stream()
                .filter(e -> status == null || status.equals(e.getFeatureStatus()))
                .filter(e -> {
                    if (terms.length == 0) return true;
                    String haystack = (e.getSearchTokens() == null ? "" : e.getSearchTokens()).toLowerCase(Locale.ROOT);
                    for (String term : terms) {
                        if (!haystack.contains(term)) return false;
                    }
                    return true;
                })
                .limit(cappedLimit)
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public FeatureKnowledgeItem getByCode(String featureCode) {
        if (featureCode == null || featureCode.isBlank()) {
            throw new BdpException("KNOWLEDGE_NOT_FOUND", "Feature code is required", 404);
        }
        BdpFeatureKnowledgeEntity entity = knowledgeRepository.findByEnvironmentIdAndFeatureCodeIgnoreCase(environment.id(), featureCode.trim())
                .orElseThrow(() -> new BdpException("KNOWLEDGE_NOT_FOUND",
                        "Confirmed feature not found in knowledge base: " + featureCode, 404));
        return toDto(entity);
    }

    /**
     * Grounded AI knowledge-base lookup:
     * Detects when the user asks about existing features or a specific feature code's definition/formula,
     * answering strictly from persisted bdp_feature_knowledge records without hallucination or draft creation.
     */
    @Transactional(readOnly = true)
    public Optional<KnowledgeAnswerResult> tryAnswerKnowledgeQuestion(String userMessage, String locale) {
        if (userMessage == null || userMessage.isBlank()) {
            return Optional.empty();
        }
        String text = userMessage.trim();
        String loc = AiLocalizedTextBuilder.resolveLocale(locale, text);
        List<FeatureKnowledgeItem> allItems = search(null, null, 100);

        // 1. Check if user mentions a specific existing feature_code directly (with or without detail keyword)
        List<FeatureKnowledgeItem> exactCodeMatches = new ArrayList<>();
        String lowerText = text.toLowerCase(Locale.ROOT);
        for (FeatureKnowledgeItem item : allItems) {
            if (item.getFeatureCode() != null && lowerText.contains(item.getFeatureCode().toLowerCase(Locale.ROOT))) {
                exactCodeMatches.add(item);
            }
        }
        if (!exactCodeMatches.isEmpty() && (DETAIL_QUERY_HINT.matcher(text).find() || text.length() <= 80)) {
            return Optional.of(new KnowledgeAnswerResult(formatDetailAnswer(loc, exactCodeMatches), exactCodeMatches));
        }

        // 2. Check if user asks to view a specific snake_case feature code that does NOT exist
        if (DETAIL_QUERY_HINT.matcher(text).find()) {
            Matcher m = FEATURE_CODE_CANDIDATE.matcher(text);
            while (m.find()) {
                String candidate = m.group(1);
                if (!Set.of("user_id", "biz_type", "event_time", "dim_fx_rate", "usd_rate", "rate_usd",
                        "fin_ledger", "order_status", "tx_status", "is_success", "kafka_fin_ledger_rt").contains(candidate)) {
                    String notFound = AiLocalizedTextBuilder.msg(loc,
                            "特徵知識庫中查無編碼為 " + candidate + " 的已確認特徵（目前共有 " + allItems.size() + " 筆已確認特徵）。",
                            "特征知识库中未找到编码为 " + candidate + " 的已确认特征（当前共有 " + allItems.size() + " 条已确认特征）。",
                            "特徴量ナレッジベースにコード " + candidate + " の確定済み特徴量は見つかりませんでした（現在 " + allItems.size() + " 件）。",
                            "No confirmed feature with code '" + candidate + "' exists in the knowledge base (" + allItems.size() + " confirmed features currently indexed).");
                    return Optional.of(new KnowledgeAnswerResult(notFound, List.of()));
                }
            }
        }

        // 3. Check if user asks to list existing features
        if (LIST_FEATURES_PATTERN.matcher(text).find()) {
            return Optional.of(new KnowledgeAnswerResult(formatListAnswer(loc, allItems), allItems));
        }

        return Optional.empty();
    }

    /**
     * Compact safe catalog (codes & names only, zero scripts/credentials) for grounding AI creation prompts.
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> buildCompactPromptCatalog(int limit) {
        return search(null, null, limit).stream().map(item -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("featureCode", item.getFeatureCode());
            m.put("featureName", item.getFeatureName());
            m.put("dimensions", item.getDimensions());
            m.put("metricType", item.getMetricType());
            m.put("windowType", item.getWindowType());
            m.put("status", statusCodeLabel(item.getFeatureStatus()));
            return m;
        }).toList();
    }

    private String formatListAnswer(String loc, List<FeatureKnowledgeItem> items) {
        if (items.isEmpty()) {
            return AiLocalizedTextBuilder.msg(loc,
                    "目前特徵知識庫中尚無已確認的特徵記錄。",
                    "当前特征知识库中尚无已确认的特征记录。",
                    "現在、特徴量ナレッジベースに確定済みの特徴量はありません。",
                    "There are currently no confirmed features in the feature knowledge base.");
        }
        String joined = items.stream()
                .map(i -> i.getFeatureCode() + "（" + i.getFeatureName() + "，" + statusLabel(loc, i.getFeatureStatus())
                        + "，維度 [" + String.join(", ", i.getDimensions()) + "]，" + i.getMetricType() + " / " + i.getWindowType() + "）")
                .collect(Collectors.joining("；"));
        if ("en".equals(loc)) {
            joined = items.stream()
                    .map(i -> i.getFeatureCode() + " (" + i.getFeatureName() + ", " + statusLabel(loc, i.getFeatureStatus())
                            + ", dims=[" + String.join(",", i.getDimensions()) + "], " + i.getMetricType() + "/" + i.getWindowType() + ")")
                    .collect(Collectors.joining("; "));
            return "Found " + items.size() + " confirmed feature(s) in the knowledge base: " + joined + ".";
        }
        if ("ja".equals(loc)) {
            joined = items.stream()
                    .map(i -> i.getFeatureCode() + "（" + i.getFeatureName() + "、" + statusLabel(loc, i.getFeatureStatus())
                            + "、[" + String.join(",", i.getDimensions()) + "]、" + i.getMetricType() + "/" + i.getWindowType() + "）")
                    .collect(Collectors.joining("；"));
            return "特徴量ナレッジベースに確定済み特徴量が " + items.size() + " 件あります：" + joined + "。";
        }
        if ("zh-CN".equals(loc)) {
            return "当前特征知识库共有 " + items.size() + " 条已确认特征：" + joined.replace("維度", "维度") + "。可指定特征编码查看完整口径。";
        }
        return "目前特徵知識庫共有 " + items.size() + " 筆已確認特徵：" + joined + "。可輸入特徵編碼查看完整口徑。";
    }

    private String formatDetailAnswer(String loc, List<FeatureKnowledgeItem> items) {
        FeatureKnowledgeItem i = items.get(0);
        String dims = String.join(", ", i.getDimensions());
        String filters = i.getFilterConditions().isEmpty() ? "-" : String.join(" && ", i.getFilterConditions());
        String lookups = i.getHbaseLookups().isEmpty() ? "-" : String.join(", ", i.getHbaseLookups());
        return switch (loc) {
            case "en" -> "Feature " + i.getFeatureCode() + " (" + i.getFeatureName() + ", v" + i.getFeatureVersion()
                    + ", " + statusLabel(loc, i.getFeatureStatus()) + "): source=" + i.getSourceDatasourceCode()
                    + "." + i.getSourceTable() + ", dims=[" + dims + "], metric=" + i.getMetricType()
                    + ", formula=" + i.getFormulaDescription() + ", window=" + i.getWindowDescription()
                    + ", filters=" + filters + ", lookups=" + lookups + ", target=" + i.getStorageType() + ":" + i.getTargetTable() + ".";
            case "ja" -> "特徴量 " + i.getFeatureCode() + "（" + i.getFeatureName() + "、v" + i.getFeatureVersion()
                    + "、" + statusLabel(loc, i.getFeatureStatus()) + "）：ソース " + i.getSourceDatasourceCode()
                    + "." + i.getSourceTable() + "、ディメンション [" + dims + "]、指標 " + i.getMetricType()
                    + "、計算式 " + i.getFormulaDescription() + "、ウィンドウ " + i.getWindowDescription()
                    + "、抽出条件 " + filters + "、参照 " + lookups + "、出力先 " + i.getStorageType() + ":" + i.getTargetTable() + "。";
            case "zh-CN" -> "特征 " + i.getFeatureCode() + "（" + i.getFeatureName() + "，v" + i.getFeatureVersion()
                    + "，" + statusLabel(loc, i.getFeatureStatus()) + "）：来源 " + i.getSourceDatasourceCode()
                    + "." + i.getSourceTable() + "，维度 [" + dims + "]，指标 " + i.getMetricType()
                    + "，公式 " + i.getFormulaDescription() + "，窗口 " + i.getWindowDescription()
                    + "，过滤 " + filters + "，维表 " + lookups + "，存储 " + i.getStorageType() + ":" + i.getTargetTable() + "。";
            default -> "特徵 " + i.getFeatureCode() + "（" + i.getFeatureName() + "，v" + i.getFeatureVersion()
                    + "，" + statusLabel(loc, i.getFeatureStatus()) + "）：來源 " + i.getSourceDatasourceCode()
                    + "." + i.getSourceTable() + "，維度 [" + dims + "]，指標 " + i.getMetricType()
                    + "，公式 " + i.getFormulaDescription() + "，視窗 " + i.getWindowDescription()
                    + "，過濾 " + filters + "，維表 " + lookups + "，儲存 " + i.getStorageType() + ":" + i.getTargetTable() + "。";
        };
    }

    private String statusLabel(String loc, Integer status) {
        int s = status == null ? 0 : status;
        return switch (s) {
            case 1 -> AiLocalizedTextBuilder.msg(loc, "已上線", "已上线", "稼働中", "ONLINE");
            case 2 -> AiLocalizedTextBuilder.msg(loc, "失敗", "失败", "失敗", "FAILED");
            case 3 -> AiLocalizedTextBuilder.msg(loc, "已停用", "已停用", "無効", "DISABLED");
            default -> AiLocalizedTextBuilder.msg(loc, "待加載", "待加载", "読込待ち", "PENDING_LOAD");
        };
    }

    private String statusCodeLabel(Integer status) {
        int s = status == null ? 0 : status;
        return switch (s) {
            case 1 -> "ONLINE";
            case 2 -> "FAILED";
            case 3 -> "DISABLED";
            default -> "PENDING_LOAD";
        };
    }

    private String resolveDatasourceCode(BdpFeatureMetaEntity meta, CoreLogicSummary summary) {
        if (summary != null && summary.getSourceDatasourceCode() != null && !summary.getSourceDatasourceCode().isBlank()) {
            return summary.getSourceDatasourceCode().trim();
        }
        if (meta.getDatasourceId() != null) {
            try {
                DatasourceResponse ds = datasourceService.getById(meta.getEnvironmentId(), meta.getDatasourceId());
                if (ds != null && ds.getDatasourceCode() != null) {
                    return ds.getDatasourceCode();
                }
            } catch (Exception ignored) {
            }
        }
        return "ds#" + meta.getDatasourceId();
    }

    private String buildFallbackWindowDesc(BdpFeatureMetaEntity meta) {
        if ("LIFETIME".equalsIgnoreCase(meta.getWindowType())) {
            return "Historical lifetime with T0 cutoff stitching";
        }
        long sec = meta.getWindowSizeSeconds() == null ? 0L : meta.getWindowSizeSeconds();
        return meta.getWindowType() + (sec > 0 ? " (" + sec + "s)" : "");
    }

    private String buildSafeSummaryText(BdpFeatureKnowledgeEntity e, List<String> dims, List<String> lookups, List<String> filters) {
        return e.getFeatureCode() + " | " + e.getFeatureName()
                + " | source=" + e.getSourceDatasourceCode() + "." + e.getSourceTable()
                + " | dims=" + dims
                + " | metric=" + e.getMetricType()
                + " | window=" + e.getWindowDescription()
                + " | formula=" + e.getFormulaDescription()
                + (filters.isEmpty() ? "" : " | filters=" + filters)
                + (lookups.isEmpty() ? "" : " | lookups=" + lookups)
                + " | target=" + e.getStorageType() + ":" + e.getTargetTable();
    }

    private String buildSearchTokens(BdpFeatureKnowledgeEntity e, List<String> dims, List<String> lookups, List<String> filters) {
        return String.join(" ",
                safe(e.getFeatureCode()),
                safe(e.getFeatureName()),
                safe(e.getSourceDatasourceCode()),
                safe(e.getSourceTable()),
                String.join(" ", dims),
                String.join(" ", lookups),
                String.join(" ", filters),
                safe(e.getMetricType()),
                safe(e.getWindowType()),
                safe(e.getWindowDescription()),
                safe(e.getFormulaDescription()),
                safe(e.getStorageType()),
                safe(e.getTargetTable()),
                statusCodeLabel(e.getFeatureStatus())
        ).toLowerCase(Locale.ROOT);
    }

    private FeatureKnowledgeItem toDto(BdpFeatureKnowledgeEntity e) {
        FeatureKnowledgeItem dto = new FeatureKnowledgeItem();
        dto.setId(e.getId());
        dto.setFeatureId(e.getFeatureId());
        dto.setFeatureCode(e.getFeatureCode());
        dto.setFeatureName(e.getFeatureName());
        dto.setFeatureVersion(e.getFeatureVersion());
        dto.setFeatureStatus(e.getFeatureStatus());
        dto.setBackfillStatus(e.getBackfillStatus());
        dto.setSourceDatasourceCode(e.getSourceDatasourceCode());
        dto.setSourceTable(e.getSourceTable());
        dto.setDimensions(readStringList(e.getDimensionsJson()));
        dto.setHbaseLookups(readStringList(e.getHbaseLookupsJson()));
        dto.setMetricType(e.getMetricType());
        dto.setAccumulatorType(e.getAccumulatorType());
        dto.setWindowType(e.getWindowType());
        dto.setWindowSizeSeconds(e.getWindowSizeSeconds());
        dto.setWindowDescription(e.getWindowDescription());
        dto.setFormulaDescription(e.getFormulaDescription());
        dto.setFilterConditions(readStringList(e.getFilterConditionsJson()));
        dto.setCutoffStrategy(e.getCutoffStrategy());
        dto.setStorageType(e.getStorageType());
        dto.setTargetTable(e.getTargetTable());
        dto.setSummaryText(e.getSummaryText());
        dto.setFeatureCreatedAt(e.getFeatureCreatedAt());
        dto.setFeatureUpdatedAt(e.getFeatureUpdatedAt());
        dto.setSyncedAt(e.getSyncedAt());
        return dto;
    }

    private CoreLogicSummary parseSummary(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, CoreLogicSummary.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private String safe(String s) {
        return s == null ? "" : s;
    }

    private String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }

    @Transactional
    public FeatureKnowledgeRebuildResponse rebuildAll(Long environmentId) {
        return environment.inEnvironment(environmentId, () -> rebuildAll());
    }
    @Transactional(readOnly = true)
    public List<FeatureKnowledgeItem> search(Long environmentId, String query, Integer status, int limit) {
        return environment.inEnvironment(environmentId, () -> search(query, status, limit));
    }
    @Transactional(readOnly = true)
    public FeatureKnowledgeItem getByCode(Long environmentId, String code) {
        return environment.inEnvironment(environmentId, () -> getByCode(code));
    }
}
