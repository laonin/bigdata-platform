package com.bdp.feature.service;

import com.bdp.common.domain.BackfillStatus;
import com.bdp.common.domain.FeatureWindowLookback;
import com.bdp.common.spi.JobCutoverProvider;
import com.bdp.common.dto.flink.ResolvedStorageSpecDto;
import com.bdp.common.domain.FeatureStatus;
import com.bdp.common.exception.BdpException;
import com.bdp.common.spi.script.ScriptValidationResult;
import com.bdp.feature.dto.*;
import com.bdp.feature.entity.BdpFeatureDraftEntity;
import com.bdp.feature.entity.BdpFeatureLoadAckEntity;
import com.bdp.feature.entity.BdpFeatureMetaEntity;
import com.bdp.feature.entity.BdpFeatureVerifyLogEntity;
import com.bdp.feature.knowledge.service.FeatureKnowledgeService;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.repository.BdpFeatureLoadAckRepository;
import com.bdp.feature.repository.BdpFeatureMetaRepository;
import com.bdp.feature.repository.BdpFeatureVerifyLogRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import jakarta.persistence.EntityManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Two-Stage Mandatory User Core Logic & Code Review Gate + Durable Draft Snapshots (bdp_feature_draft)
 * + Auto Backfill + Idempotent Flink ACK Callback + Feature Knowledge Base Sync.
 *
 * Stage 1 (DRAFT_REVIEW): Persisted in bdp_feature_draft ONLY — NEVER writes status = 0 into bdp_feature_meta
 *                         and NEVER pollutes bdp_feature_knowledge. Survives Spring Boot restarts.
 * Stage 2 (CONFIRMED):    Only after explicit user confirmation -> writes bdp_feature_meta (status = 0),
 *                         locks cutoff_ts (T0), dispatches backfill, and idempotently syncs bdp_feature_knowledge.
 */
@Service
public class FeatureOnboardingService implements JobCutoverProvider {

    private static final String LOAD_FAILED = "FEATURE_LOAD_FAILED";
    private static final String BACKFILL_FAILED = "BACKFILL_FAILED";
    public static final String VERSION_SNAPSHOT_STAGE = "FEATURE_VERSION_SNAPSHOT";
    private static final String VERSION_STATE_KEY_PREFIX = "FEAT_VER::";
    private static final String VERSION_STATE_GROUP_PREFIX = "FEATURE_VERSION::";
    private static final String GZIP_PAYLOAD_PREFIX = "gz:";
    private static final int MAX_ROLLBACK_REASON_LENGTH = 500;
    private final CrossSourceMetadataRetriever metadataRetriever;
    private final FeatureScriptGeneratorService scriptGenerator;
    private final ScriptPreFlightValidator preFlightValidator;
    private final OfflineBackfillDispatcher backfillDispatcher;
    private final BdpFeatureDraftRepository draftRepository;
    private final BdpFeatureMetaRepository featureMetaRepository;
    private final BdpFeatureLoadAckRepository loadAckRepository;
    private final BdpFeatureVerifyLogRepository verifyLogRepository;
    private final FeatureKnowledgeService knowledgeService;
    private final ObjectMapper objectMapper;

    private final com.bdp.feature.service.FeatureEnvironmentSupport environment;

    private final FeatureSinkResolver sinks;
    private final BaselineEvidence baselines;
    private final TransactionTemplate publicationTx;
    private final EntityManager entityManager;
    private final String runtimeOwnerId = UUID.randomUUID().toString();
    private final ConcurrentMap<UUID, RunningLease> activeBackfillBatches = new ConcurrentHashMap<>();
    private final BackfillWriterGuard writerGuard;

    private final FeatureActorContext actor;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final com.bdp.datasource.service.DatasourceService datasources;

    public FeatureOnboardingService(CrossSourceMetadataRetriever metadataRetriever,
                                    FeatureScriptGeneratorService scriptGenerator,
                                    ScriptPreFlightValidator preFlightValidator,
                                    OfflineBackfillDispatcher backfillDispatcher,
                                    BdpFeatureDraftRepository draftRepository,
                                    BdpFeatureMetaRepository featureMetaRepository,
                                    BdpFeatureLoadAckRepository loadAckRepository,
                                    BdpFeatureVerifyLogRepository verifyLogRepository,
                                    FeatureKnowledgeService knowledgeService,
                                    ObjectMapper objectMapper,
            com.bdp.feature.service.FeatureEnvironmentSupport environment,
            FeatureSinkResolver sinks, BaselineEvidence baselines,
            FeatureActorContext actor,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            com.bdp.datasource.service.DatasourceService datasources,
            PlatformTransactionManager transactions, EntityManager entityManager) {
        this.entityManager = entityManager;
        publicationTx = new TransactionTemplate(transactions);
        publicationTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        publicationTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.datasources = datasources;
        this.jdbc = jdbc;
        this.writerGuard = new BackfillWriterGuard(jdbc);
        this.actor = actor;
        this.sinks = sinks;
        this.baselines = baselines;
        this.environment = environment;
        this.metadataRetriever = metadataRetriever;
        this.scriptGenerator = scriptGenerator;
        this.preFlightValidator = preFlightValidator;
        this.backfillDispatcher = backfillDispatcher;
        this.draftRepository = draftRepository;
        this.featureMetaRepository = featureMetaRepository;
        this.loadAckRepository = loadAckRepository;
        this.verifyLogRepository = verifyLogRepository;
        this.knowledgeService = knowledgeService;
        this.objectMapper = objectMapper;
    }

    /**
     * Stage 1 (Manual Rule Template Engine): Generate standardized scripts + Core Logic Review Sheet in DRAFT_REVIEW.
     * NEVER writes to bdp_feature_meta!
     */
    @Transactional
    public FeatureDraftResponse createDraft(FeatureDraftRequest request) {
        if (request == null) {
            throw new BdpException("DRAFT_INVALID_REQUEST", "Feature draft request is required", 400);
        }
        validateRequest(request);
        CrossSourceMetadataContext metadata = metadataRetriever.retrieve(
                request.getPrompt(), request.getDatasourceId(), request.getLookupDatasourceIds());
        FeatureScriptGeneratorService.GeneratedFeatureBundle bundle = scriptGenerator.generate(request, metadata);

        validateCompiled(bundle);
        ScriptValidationResult validation = preFlightValidator.validateDualScripts(
                bundle.groovyScript(), bundle.pythonScript());
        if (!validation.isValid()) {
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED",
                    "Generated scripts failed AST/readability pre-flight validation", 400, validation);
        }

        String draftId = "draft-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        BdpFeatureDraftEntity entity = new BdpFeatureDraftEntity();
        entity.setDraftId(draftId);
        entity.setOwnerKey(null);
        entity.setSessionId(null);
        entity.setStage("DRAFT_REVIEW");
        entity.setRevision(1);
        entity.setDatasourceId(bundle.datasourceId());
        entity.setJobId(request.getJobId());
        entity.setSinkDatasourceId(request.getSinkDatasourceId());
        entity.setLookupDatasourceIdsJson(writeJson(bundle.lookupDatasourceIds()));
        entity.setRequestSnapshotJson(writeJson(snapshotRequest(request, bundle.lookupDatasourceIds(), bundle.summary())));
        entity.setCoreLogicSummaryJson(writeJson(bundle.summary()));
        entity.setGroovyScript(bundle.groovyScript());
        entity.setPythonScript(bundle.pythonScript());
        entity.setEnvironmentId(environment.id());
        entity.setTemplateDigest(ScriptDigestHelper.sha256Normalized(bundle.pythonScript()));
        entity.setScriptOrigin("COMPILER_TEMPLATE");
        entity.setValidationResultJson(writeJson(validation));
        entity = draftRepository.save(entity);

        return toDraftResponse(entity, metadata);
    }

    /**
     * Stage 1 (AI Dialogue Compiler): Persists or updates a deterministically compiled draft in bdp_feature_draft.
     * Enforces ScriptPreFlightValidator before storing and NEVER writes raw metadata/credentials or bdp_feature_meta.
     */
    @Transactional
    public FeatureDraftResponse registerCompiledDraft(String existingDraftId,
                                                      String ownerKey,
                                                      String sessionId,
                                                      FeatureDraftRequest compiledRequest,
                                                      FeatureScriptGeneratorService.GeneratedFeatureBundle bundle,
                                                      CrossSourceMetadataContext metadata) {
        validateRequest(compiledRequest);
        if (!Objects.equals(bundle.summary().getTargetTable(), compiledRequest.getTargetTable())
                || !Objects.equals(bundle.summary().getTargetStorage(), compiledRequest.getStorageType()))
            throw new BdpException("INVALID_TARGET_TABLE_OVERRIDE", "Compiled target differs from sink", 400);
        validateCompiled(bundle);
        ScriptValidationResult validation = preFlightValidator.validateDualScripts(
                bundle.groovyScript(), bundle.pythonScript());
        if (!validation.isValid()) {
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED",
                    "Deterministically compiled scripts failed AST/readability pre-flight validation", 400, validation);
        }

        BdpFeatureDraftEntity entity = existingDraftId != null
                ? draftRepository.findByIdForUpdate(existingDraftId).orElse(null)
                : null;
        if (entity != null) environment.check(entity.getEnvironmentId(), "DRAFT", existingDraftId);
        if (entity != null && "DRAFT_REVIEW".equals(entity.getStage())
                && !VERSION_SNAPSHOT_STAGE.equals(entity.getStage())
                && Objects.equals(entity.getOwnerKey(), ownerKey)) {
            entity.setRevision(entity.getRevision() + 1);
        } else {
            entity = new BdpFeatureDraftEntity();
            entity.setDraftId("draft-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
            entity.setOwnerKey(ownerKey);
            entity.setSessionId(sessionId);
            entity.setStage("DRAFT_REVIEW");
            entity.setRevision(1);
        }
        entity.setDatasourceId(bundle.datasourceId());
        entity.setJobId(compiledRequest.getJobId());
        entity.setSinkDatasourceId(compiledRequest.getSinkDatasourceId());
        entity.setLookupDatasourceIdsJson(writeJson(bundle.lookupDatasourceIds()));
        entity.setRequestSnapshotJson(writeJson(snapshotRequest(compiledRequest, bundle.lookupDatasourceIds(), bundle.summary())));
        entity.setCoreLogicSummaryJson(writeJson(bundle.summary()));
        entity.setGroovyScript(bundle.groovyScript());
        entity.setPythonScript(bundle.pythonScript());
        entity.setEnvironmentId(environment.id());
        entity.setTemplateDigest(ScriptDigestHelper.sha256Normalized(bundle.pythonScript()));
        entity.setScriptOrigin("COMPILER_TEMPLATE");
        entity.setValidationResultJson(writeJson(validation));
        entity = draftRepository.save(entity);
        return toDraftResponse(entity, metadata);
    }

    /**
     * Discards an unconfirmed draft from bdp_feature_draft so stale drafts cannot be mistakenly confirmed.
     */
    @Transactional
    public boolean discardUnconfirmedDraft(String draftId) {
        environment.mutation();
        if (draftId == null || draftId.isBlank()) {
            return false;
        }
        Optional<BdpFeatureDraftEntity> opt = draftRepository.findByIdForUpdate(draftId);
        opt.ifPresent(d -> environment.check(d.getEnvironmentId(), "DRAFT", draftId));
        if (opt.isPresent() && !"CONFIRMED".equals(opt.get().getStage())
                && !VERSION_SNAPSHOT_STAGE.equals(opt.get().getStage())) {
            draftRepository.delete(opt.get());
            return true;
        }
        return false;
    }

    @Transactional(readOnly = true)
    public long getActiveDraftCount() {
        return draftRepository.countByEnvironmentIdAndStage(environment.id(), "DRAFT_REVIEW");
    }

    @Transactional(readOnly = true)
    public FeatureDraftResponse getDraft(String draftId) {
        return getDraft(draftId, null);
    }

    @Transactional(readOnly = true)
    public FeatureDraftResponse getDraft(String draftId, String requesterOwnerKey) {
        BdpFeatureDraftEntity entity = requireDraftForOwner(draftId, requesterOwnerKey, false);
        var response = toDraftResponse(entity, null);
        if ("DRAFT_REVIEW".equals(entity.getStage())) {
            try {
                verifyDraftFx(readDraftRequest(entity.getRequestSnapshotJson()), response.getLookupDatasourceIds(),
                        response.getCoreLogicSummary());
            } catch (BdpException unavailable) {
                // Keep the original review readable without disclosing registry diagnostics.
                response.setFxReviewRequired(true);
            }
        }
        return response;
    }

    @Transactional
    public FeatureDraftResponse reviseDraft(String draftId, FeatureDraftUpdateRequest update) {
        return reviseDraft(draftId, update, null);
    }

    @Transactional
    public FeatureDraftResponse reviseDraft(String draftId, FeatureDraftUpdateRequest update, String requesterOwnerKey) {
        environment.mutation();
        if (update == null) throw new BdpException("DRAFT_INVALID_REQUEST", "Draft update is required", 400);
        BdpFeatureDraftEntity entity = requireDraftForOwner(draftId, requesterOwnerKey, true);
        if ("CONFIRMED".equals(entity.getStage())) {
            throw new BdpException("DRAFT_ALREADY_CONFIRMED", "Draft is already confirmed: " + draftId, 409);
        }

        boolean admin = actor.isAdmin();
        ScriptAuthorization.authorize(entity.getPythonScript(), entity.getTemplateDigest(), entity.getScriptOrigin(), admin);
        requireRevision(update.getExpectedRevision(), entity);
        FeatureDraftRequest originalRequest = readDraftRequest(entity.getRequestSnapshotJson());
        if (update.getSinkDatasourceId() == null) validateRequest(originalRequest);
        String nextGroovy = entity.getGroovyScript();
        String nextPython = entity.getPythonScript();
        CoreLogicSummary nextSummary = readSummary(entity.getCoreLogicSummaryJson());
        CrossSourceMetadataContext nextMeta = null;
        Long nextDatasourceId = entity.getDatasourceId();
        List<Long> nextLookupIds = readList(entity.getLookupDatasourceIdsJson(), new TypeReference<>() {});

        verifyDraftFx(originalRequest, nextLookupIds, nextSummary);
        boolean regenerateRequested = update.getWindowSizeSeconds() != null || update.getSinkDatasourceId() != null || update.getTargetTable() != null || update.getStorageType() != null || (update.getPromptAdjustment() != null && !update.getPromptAdjustment().isBlank())
                || (update.getDimensions() != null && !update.getDimensions().isEmpty())
                || (update.getMetricType() != null && !update.getMetricType().isBlank())
                || (update.getWindowType() != null && !update.getWindowType().isBlank());

        if (regenerateRequested) {
            FeatureDraftRequest merged = snapshotRequest(originalRequest, nextLookupIds, nextSummary);
            if (update.getSinkDatasourceId() != null) {
                merged.setSinkDatasourceId(update.getSinkDatasourceId());
                merged.setTargetTable(null); merged.setStorageType(null);
            }
            if (update.getTargetTable() != null) merged.setTargetTable(update.getTargetTable());
            if (update.getStorageType() != null) merged.setStorageType(update.getStorageType());
            if (update.getPromptAdjustment() != null && !update.getPromptAdjustment().isBlank()) {
                merged.setPrompt((merged.getPrompt() == null ? "" : merged.getPrompt() + " ; ") + update.getPromptAdjustment());
            }
            if (update.getDimensions() != null && !update.getDimensions().isEmpty()) {
                merged.setDimensions(update.getDimensions());
            }
            if (update.getMetricType() != null && !update.getMetricType().isBlank()) {
                merged.setMetricType(update.getMetricType());
            }
            if (update.getWindowType() != null && !update.getWindowType().isBlank()) {
                merged.setWindowType(update.getWindowType());
            }
            if (update.getWindowSizeSeconds() != null) {
                merged.setWindowSizeSeconds(update.getWindowSizeSeconds());
            }
            validateRequest(merged);
            nextMeta = metadataRetriever.retrieve(merged.getPrompt(), merged.getDatasourceId(), merged.getLookupDatasourceIds());
            FeatureScriptGeneratorService.GeneratedFeatureBundle bundle = scriptGenerator.generate(merged, nextMeta);
            validateCompiled(bundle);
            nextGroovy = bundle.groovyScript();
            nextPython = bundle.pythonScript();
            entity.setTemplateDigest(ScriptDigestHelper.sha256Normalized(nextPython));
            entity.setScriptOrigin("COMPILER_TEMPLATE");
            entity.setSinkDatasourceId(merged.getSinkDatasourceId());
            nextSummary = bundle.summary();
            nextDatasourceId = bundle.datasourceId();
            nextLookupIds = bundle.lookupDatasourceIds();
            originalRequest = merged;
        }

        if (update.getEditedGroovyScript() != null && !update.getEditedGroovyScript().isBlank()) {
            nextGroovy = update.getEditedGroovyScript();
        }
        if (update.getEditedPythonScript() != null) {
            nextPython = update.getEditedPythonScript();
        }
        String origin = update.getEditedPythonScript() == null ? entity.getScriptOrigin() : "COMPILER_TEMPLATE";
        entity.setScriptOrigin(ScriptAuthorization.authorize(nextPython, entity.getTemplateDigest(), origin, admin));
        validateInputs(nextDatasourceId, nextLookupIds);
        validateDraftDimensions(nextDatasourceId, nextSummary);
        validateOffline(nextSummary);

        ScriptValidationResult validation = preFlightValidator.validateDualScripts(nextGroovy, nextPython);
        if (!validation.isValid()) {
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED",
                    "Revised script failed AST/readability pre-flight checks", 400, validation);
        }

        if (update.getAlignAggregation() != null) {
            if (!admin) throw ScriptAuthorization.denied();
            var review = DraftAggregation.inspect(nextSummary, nextGroovy, nextPython);
            if (regenerateRequested || !Objects.equals(nextGroovy,entity.getGroovyScript())
                    || !Objects.equals(nextPython,entity.getPythonScript())
                    || review == null || !review.canAlign() || !update.getAlignAggregation().equals(review.realtime())) {
                throw new BdpException("DRAFT_AGGREGATION_CONFLICT", "Check the saved scripts and metric before revising", 409);
            }
            // Runtime accumulator selection uses the metadata, not the script comments.
            String formula = nextSummary.getFormulaDescription().substring(review.declared().length())
                    .replace(" with BigDecimal HALF_UP precision", "");
            nextSummary.setFormulaDescription(review.realtime() + formula
                    + ("SUM".equals(review.realtime()) ? " with BigDecimal HALF_UP precision" : ""));
            nextSummary.setMetricType(review.realtime());
            nextSummary.setAccumulatorType(review.realtime());
            originalRequest.setMetricType(review.realtime());
            var naming = nextSummary.getNaming();
            nextSummary.setNaming(new CoreLogicSummary.Naming(naming == null ? null : naming.nameTemplate(),
                    naming != null && naming.automaticCode(), review.declared()));
            nextSummary.setFeatureName(review.suggestedName());
            nextSummary.setFeatureCode(review.suggestedCode());
            // AI requests carry the compiled identity. Blank manual fields must stay automatic on regeneration.
            if (originalRequest.getFeatureName() != null && !originalRequest.getFeatureName().isBlank())
                originalRequest.setFeatureName(review.suggestedName());
            if (originalRequest.getFeatureCode() != null && !originalRequest.getFeatureCode().isBlank())
                originalRequest.setFeatureCode(review.suggestedCode());
        }
        entity.setRevision(entity.getRevision() + 1);
        entity.setDatasourceId(nextDatasourceId);
        entity.setLookupDatasourceIdsJson(writeJson(nextLookupIds));
        entity.setRequestSnapshotJson(writeJson(snapshotRequest(originalRequest, nextLookupIds, nextSummary)));
        entity.setCoreLogicSummaryJson(writeJson(nextSummary));
        entity.setGroovyScript(nextGroovy);
        entity.setPythonScript(nextPython);
        entity.setValidationResultJson(writeJson(validation));
        entity = draftRepository.save(entity);
        return toDraftResponse(entity, nextMeta);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FeatureMetaResponse confirmDraft(String draftId, FeatureConfirmRequest confirmReq) {
        return confirmDraft(draftId, confirmReq, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FeatureMetaResponse confirmDraft(String draftId, FeatureConfirmRequest confirmReq, String requesterOwnerKey) {
        return publish(batch -> prepareDraft(draftId, confirmReq, requesterOwnerKey, batch));
    }

    private Publication prepareDraft(String draftId, FeatureConfirmRequest confirmReq, String requesterOwnerKey,
                                     UUID batch) {
        environment.mutation();
        lockBindings();
        BdpFeatureDraftEntity draftEntity = requireDraftForOwner(draftId, requesterOwnerKey, true);
        if ("CONFIRMED".equals(draftEntity.getStage())) {
            throw new BdpException("DRAFT_ALREADY_CONFIRMED", "Draft is already confirmed: " + draftId, 409);
        }

        String origin = ScriptAuthorization.authorize(draftEntity.getPythonScript(), draftEntity.getTemplateDigest(),
                draftEntity.getScriptOrigin(), actor.isAdmin());
        requireRevision(confirmReq == null ? null : confirmReq.getExpectedRevision(), draftEntity);
        ScriptValidationResult validation = preFlightValidator.validateDualScripts(
                draftEntity.getGroovyScript(), draftEntity.getPythonScript());
        if (!validation.isValid()) {
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED",
                    "Cannot confirm draft with script validation violations", 400, validation);
        }

        CoreLogicSummary summary = readSummary(draftEntity.getCoreLogicSummaryJson());
        FeatureDraftRequest originalRequest = readDraftRequest(draftEntity.getRequestSnapshotJson());
        validateRequest(originalRequest);
        if (summary == null || summary.getFeatureCode() == null || summary.getFeatureCode().isBlank()) {
            throw new BdpException("DRAFT_CORRUPTED", "Draft core logic summary is missing featureCode", 400);
        }
        var aggregation = DraftAggregation.inspect(summary, draftEntity.getGroovyScript(), draftEntity.getPythonScript());
        if (aggregation != null && aggregation.conflict()) {
            throw new BdpException("DRAFT_AGGREGATION_CONFLICT",
                    "Saved aggregation differs from the draft metric. Review both scripts before confirming.", 409);
        }
        Long sinkId = draftEntity.getSinkDatasourceId();
        if (!Objects.equals(sinkId, originalRequest.getSinkDatasourceId())
                || (confirmReq != null && confirmReq.getSinkDatasourceId() != null && !sinkId.equals(confirmReq.getSinkDatasourceId())))
            throw new BdpException("INVALID_TARGET_TABLE_OVERRIDE", "Sink must match the reviewed draft", 400);
        if (confirmReq != null)
            sinks.resolve(environment.id(), sinkId, confirmReq.getStorageType(), confirmReq.getTargetTable());
        List<Long> lookupIds = readList(draftEntity.getLookupDatasourceIdsJson(), new TypeReference<>() {});
        validateInputs(draftEntity.getDatasourceId(), lookupIds);
        validateDraftDimensions(draftEntity.getDatasourceId(), summary);
        verifyDraftFx(originalRequest, lookupIds, summary);
        validateOffline(summary);
        if ("LIFETIME".equals(summary.getWindowType()) != summary.isRequiresOfflineBackfill())
            throw new BdpException("DRAFT_CORRUPTED", "Recompile inconsistent backfill settings", 409);
        assertUniqueFeatureIdentity(environment.id(), summary.getFeatureCode(), summary.getFeatureName());

        long cutoffTs = (confirmReq != null && confirmReq.getCutoffTs() != null && confirmReq.getCutoffTs() > 0)
                ? confirmReq.getCutoffTs()
                : System.currentTimeMillis();
        boolean dryRun = confirmReq != null && confirmReq.isDryRunBackfill();

        BdpFeatureMetaEntity entity = new BdpFeatureMetaEntity();
        entity.setEnvironmentId(environment.id());
        entity.setSinkDatasourceId(draftEntity.getSinkDatasourceId());
        entity.setTemplateDigest(draftEntity.getTemplateDigest());
        entity.setScriptOrigin(origin);
        entity.setFeatureCode(summary.getFeatureCode());
        entity.setFeatureName(summary.getFeatureName());
        entity.setVersion(1);
        entity.setDatasourceId(draftEntity.getDatasourceId());
        entity.setJobId(draftEntity.getJobId());
        entity.setSourceTable(summary.getSourceTable());
        entity.setDimensionsJson(writeJson(summary.getDimensions()));
        entity.setLookupDatasourceIds(draftEntity.getLookupDatasourceIdsJson());
        entity.setMetricType(summary.getMetricType());
        entity.setWindowType(summary.getWindowType());
        Long resolvedWinSec = summary.getWindowSizeSeconds() != null && summary.getWindowSizeSeconds() > 0
                ? summary.getWindowSizeSeconds()
                : originalRequest.getWindowSizeSeconds();
        entity.setWindowSizeSeconds(resolvedWinSec);
        entity.setCutoffTs(cutoffTs);
        entity.setStorageType(originalRequest.getStorageType());
        entity.setTargetTable(originalRequest.getTargetTable());
        entity.setCoreLogicSummary(writeJson(summary));
        entity.setGroovyScript(draftEntity.getGroovyScript());
        entity.setPythonScript(draftEntity.getPythonScript());
        entity.setStatus(FeatureStatus.PENDING_LOAD.getCode());

        if (dryRun) return Publication.complete(preview(entity, summary.isRequiresOfflineBackfill()));

        entity.setJobId(confirmedJob(entity.getJobId(), confirmReq));
        var active = lockJob(entity);
        if (active != null) {
            checkSource(entity, subscription(active).sources());
            // LIFETIME commits this reservation before dispatch. Reject a known bad attempt now.
            requireAttachableAttempt(active);
        }
        // Reserve the code and consume the draft in the same commit as the fence.
        // A failed first publication is retried through the persisted feature ID.
        draftEntity.setStage("CONFIRMED");
        draftEntity.setScriptOrigin(origin);
        draftRepository.save(draftEntity);
        return preparePublication(entity, summary, active, batch,
                new VersionAudit("INITIAL_PUBLISH", null, null, currentActorName()), null);
    }

    private void lockBindings() {
        jdbc.queryForObject("SELECT id FROM bdp_environment WHERE id=? FOR UPDATE", Long.class, environment.id());
    }

    static String normalizeFeatureCode(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Enforces atomic per-environment NFKC/case-normalized uniqueness on {@code feature_code}
     * (throwing {@code 409 FEATURE_DUPLICATE_CODE}), while intentionally permitting same-name /
     * different-code ({@code 同名異碼}) registrations per #21 and compiler day-variant drafts.
     */
    private void assertUniqueFeatureIdentity(Long envId, String featureCode, String featureName) {
        String normalizedCode = normalizeFeatureCode(featureCode);
        if (normalizedCode.isEmpty()) return;
        record ExistingIdentity(long id, String code) {}
        List<ExistingIdentity> existing = jdbc.query(
                "SELECT id, feature_code FROM bdp_feature_meta WHERE environment_id = ?",
                (rs, idx) -> new ExistingIdentity(rs.getLong(1), rs.getString(2)),
                envId);
        for (ExistingIdentity row : existing) {
            if (normalizedCode.equals(normalizeFeatureCode(row.code()))) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("conflictField", "featureCode");
                details.put("featureCode", featureCode);
                details.put("existingFeatureId", row.id());
                throw new BdpException("FEATURE_DUPLICATE_CODE",
                        "Feature code already exists in bdp_feature_meta: " + featureCode, 409, details);
            }
        }
    }

    private Long confirmedJob(Long bound, FeatureConfirmRequest req) {
        return confirmedJobId(bound, req == null ? null : req.getJobId());
    }

    private Long confirmedJobId(Long bound, Long supplied) {
        if (bound != null && supplied != null && !bound.equals(supplied))
            throw new BdpException("FEATURE_JOB_MISMATCH", "Job differs from the reviewed binding", 400);
        Long job = bound == null ? supplied : bound;
        if (job == null) throw new BdpException("FEATURE_JOB_REQUIRED", "Select a job before publishing", 400);
        environment.job(environment.id(), job);
        return job;
    }

    private Map<String,Object> lockJob(BdpFeatureMetaEntity f) {
        Long id = jdbc.queryForObject("SELECT active_attempt_id FROM bdp_compute_job WHERE environment_id=? AND id=? FOR UPDATE",
                Long.class, f.getEnvironmentId(), f.getJobId());
        if (id == null) return null;
        var rows = jdbc.queryForList("SELECT * FROM bdp_job_submission_attempt WHERE id=? AND job_id=? AND environment_id=? FOR UPDATE",
                id, f.getJobId(), f.getEnvironmentId());
        if (rows.isEmpty()) throw staleAck();
        return Set.of("CANCELED","FINISHED","FAILED","LEGACY_MIGRATED").contains(rows.get(0).get("status")) ? null : rows.get(0);
    }

    private record VersionAudit(String operation, Integer restoredFromVersion, String reason, String actor) {}

    private record PersistedVersionSnapshot(
            String snapshotId,
            Long environmentId,
            Long featureId,
            int version,
            String operation,
            Integer restoredFromVersion,
            String reason,
            Long cutoffTs,
            String templateDigest,
            String scriptOrigin,
            Long sinkDatasourceId,
            String targetTable,
            String storageType,
            String coreLogicSummaryJson,
            String groovyScript,
            String pythonScript,
            String actor,
            Instant createdAt) {}

    private record PreRollbackState(
            Long featureId,
            int version,
            Long jobId,
            Long cutoffTs,
            String groovyScript,
            String pythonScript,
            String templateDigest,
            String scriptOrigin,
            String coreLogicSummary,
            String storageType,
            String targetTable,
            Integer status,
            String lifecycleStage,
            String backfillStatus,
            String backfillMessage,
            String baselineProofJson,
            String errorMessage,
            Long loadAttemptId,
            Integer loadFeatureVersion,
            boolean activatedAfterBootstrap,
            Long checkpointFloor,
            Long readyCheckpointId,
            Long lateDroppedEvents) {}

    private record Publication(BdpFeatureMetaEntity snapshot, BaselineEvidence.Proof expected,
                               FeatureMetaResponse response, VersionAudit versionAudit,
                               PreRollbackState preRollback) {
        static Publication complete(FeatureMetaResponse response) {
            return new Publication(null, null, response, null, null);
        }
    }

    private Publication preparePublication(BdpFeatureMetaEntity feature, CoreLogicSummary summary,
                                           Map<String,Object> active, UUID batch,
                                           VersionAudit versionAudit, PreRollbackState preRollback) {
        resetLoad(feature, null, 0, "PENDING_LOAD");
        feature.setBaselineProofJson(null);
        feature.setBackfillMessage(null);
        summary.setVerifiedCutoverTs(null);
        if (versionAudit != null) {
            summary.setVersionOperation(versionAudit.operation());
            summary.setRestoredFromVersion(versionAudit.restoredFromVersion());
            summary.setRollbackReason(versionAudit.reason());
        }
        feature.setCoreLogicSummary(writeJson(summary));
        if (!summary.isRequiresOfflineBackfill()) {
            feature.setBackfillStatus(BackfillStatus.NONE.name());
            return Publication.complete(finishPublication(feature, active, versionAudit));
        }
        feature.setBackfillStatus(BackfillStatus.RUNNING.name());
        long heartbeat = System.currentTimeMillis();
        feature.setBackfillMessage(RunningLease.prefix(runtimeOwnerId, batch) + heartbeat);
        featureMetaRepository.saveAndFlush(feature);
        activeBackfillBatches.put(batch, new RunningLease(feature.getId(), runtimeOwnerId, batch, heartbeat));
        var expected = baselines.capture(feature, batch);
        lockCoordinates(feature.getEnvironmentId(), expected);
        // Even with OpenEntityManagerInView the dispatcher must only mutate a detached snapshot.
        entityManager.detach(feature);
        return new Publication(feature, expected, null, versionAudit, preRollback);
    }

    private void lockCoordinates(Long env, BaselineEvidence.Proof expected) {
        var locked = jdbc.queryForList("""
                SELECT d.id, d.version, c.physical_cluster_id FROM bdp_cluster c JOIN bdp_datasource d ON d.cluster_id=c.id
                WHERE c.environment_id=? AND d.environment_id=c.environment_id AND d.id IN (?,?)
                ORDER BY c.id, d.id FOR UPDATE
                """, env, expected.offline().datasourceId(), expected.sink().datasourceId());
        for (var coordinate : List.of(expected.offline(), expected.sink())) {
            if (locked.stream().noneMatch(row -> Objects.equals(row.get("id"), coordinate.datasourceId())
                    && Objects.equals(row.get("version"), coordinate.datasourceVersion())
                    && coordinate.physicalClusterId().equals(row.get("physical_cluster_id")))) throw cutoverMismatch();
        }
    }

    private FeatureMetaResponse publish(Function<UUID, Publication> prepare) {
        UUID batch = UUID.randomUUID();
        try {
            var publication = publicationTx.execute(tx -> prepare.apply(batch));
            return finishBackfill(publication);
        } catch (DataIntegrityViolationException conflict) {
            throw translateFeatureConflict(conflict);
        } finally {
            // Also covers phase-one commit failure and a failed compensation transaction.
            activeBackfillBatches.remove(batch);
        }
    }

    private static BdpException translateFeatureConflict(DataIntegrityViolationException ex) {
        return new BdpException("FEATURE_DUPLICATE_CODE",
                "Feature code already exists in this environment", 409,
                Map.of("conflictField", "featureCode"));
    }

    // RUNNING and proof revocation are durable before the dispatcher can touch either store.
    private FeatureMetaResponse finishBackfill(Publication publication) {
        if (publication.response() != null) return publication.response();
        var snapshot = publication.snapshot();
        var expected = publication.expected();
        var preRollback = publication.preRollback();
        try {
            var lease = activeBackfillBatches.get(expected.batchId());
            String dispatchTaskId = "bf-" + expected.batchId();
            var result = writerGuard.execute(lease,
                    check -> backfillDispatcher.execute(snapshot, false, check, dispatchTaskId));
            FeatureMetaResponse completed = publicationTx.execute(tx -> {
                entityManager.clear();
                var active = lockJob(snapshot);
                var feature = featureMetaRepository.findByIdForUpdate(expected.featureId()).orElseThrow();
                if (!ownsBatch(feature, expected)
                        || !Objects.equals(feature.getJobId(), snapshot.getJobId())
                        || !Objects.equals(feature.getEnvironmentId(), snapshot.getEnvironmentId())
                        || feature.getCutoffTs() != expected.verifiedCutoverTs()) throw cutoverMismatch();
                if (!result.success() || !"READY".equals(result.status())
                        || !dispatchTaskId.equals(result.taskId())
                        || result.executorMode() == null || result.executorMode().isBlank()) {
                    if (preRollback != null) {
                        applyPreRollbackState(feature, preRollback);
                        featureMetaRepository.saveAndFlush(feature);
                        knowledgeService.syncFeature(feature);
                        return null;
                    }
                    failBackfill(feature);
                    return finishPublication(feature, null, null);
                }
                lockCoordinates(feature.getEnvironmentId(), expected);
                // The dispatcher may have capped the requested cutoff at the verified watermark.
                feature.setCutoffTs(snapshot.getCutoffTs());
                var proof = baselines.capture(feature, expected.batchId(), result.taskId(), result.executorMode());
                if (!expected.sink().equals(proof.sink()) || !expected.offline().equals(proof.offline()))
                    throw cutoverMismatch();
                feature.setBaselineProofJson(writeJson(proof));
                feature.setBackfillStatus("READY");
                var summary = readSummary(feature.getCoreLogicSummary());
                summary.setVerifiedCutoverTs(feature.getCutoffTs());
                feature.setCoreLogicSummary(writeJson(summary));
                feature.setBackfillMessage("Offline backfill completed");
                return finishPublication(feature, active, publication.versionAudit());
            });
            if (completed == null && preRollback != null) {
                throw rollbackBackfillFailed(preRollback, publication.versionAudit(), null);
            }
            return completed;
        } catch (RuntimeException | Error failure) {
            // Includes flush, knowledge synchronization and commit failures. If the DB itself
            // is unavailable, the already committed RUNNING fence still blocks launch.
            if (preRollback != null) {
                if (failure instanceof BdpException bdp && "ROLLBACK_BACKFILL_FAILED".equals(bdp.getErrorCode())) {
                    throw bdp;
                }
                try {
                    restorePreRollbackInNewTx(expected, preRollback);
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw rollbackBackfillFailed(preRollback, publication.versionAudit(), failure);
            }
            try {
                markBackfillFailed(expected);
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private FeatureMetaResponse finishPublication(BdpFeatureMetaEntity feature, Map<String,Object> active,
                                                  VersionAudit versionAudit) {
        if (active != null) attachDynamicFeature(feature, active);
        featureMetaRepository.saveAndFlush(feature);
        if (versionAudit != null && !"FAILED".equals(feature.getBackfillStatus())) {
            saveVersionSnapshotIfAbsent(feature, versionAudit, Instant.now());
        }
        knowledgeService.syncFeature(feature);
        return toMetaResponse(feature);
    }

    private void restorePreRollbackInNewTx(BaselineEvidence.Proof expected, PreRollbackState preRollback) {
        publicationTx.executeWithoutResult(tx -> {
            entityManager.clear();
            var feature = featureMetaRepository.findByIdForUpdate(expected.featureId()).orElseThrow();
            if (!ownsBatch(feature, expected)) return;
            applyPreRollbackState(feature, preRollback);
            featureMetaRepository.saveAndFlush(feature);
            knowledgeService.syncFeature(feature);
        });
    }

    private static BdpException rollbackBackfillFailed(PreRollbackState preRollback, VersionAudit audit, Throwable cause) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("featureId", preRollback.featureId());
        details.put("restoredPreviousVersion", preRollback.version());
        details.put("revertedToPrevious", true);
        if (audit != null && audit.restoredFromVersion() != null) {
            details.put("attemptedTargetVersion", audit.restoredFromVersion());
        }
        String targetLabel = (audit != null && audit.restoredFromVersion() != null)
                ? "v" + audit.restoredFromVersion() : "target";
        BdpException ex = new BdpException("ROLLBACK_BACKFILL_FAILED",
                "Rollback to " + targetLabel + " failed during offline backfill; preserved prior v"
                        + preRollback.version() + " state cleanly", 502, details);
        if (cause != null) ex.initCause(cause);
        return ex;
    }

    private void markBackfillFailed(BaselineEvidence.Proof expected) {
        publicationTx.executeWithoutResult(tx -> {
            entityManager.clear();
            var feature = featureMetaRepository.findByIdForUpdate(expected.featureId()).orElseThrow();
            if (!ownsBatch(feature, expected)) return;
            failBackfill(feature);
            featureMetaRepository.saveAndFlush(feature);
        });
    }

    private boolean ownsBatch(BdpFeatureMetaEntity feature, BaselineEvidence.Proof expected) {
        var lease = activeBackfillBatches.get(expected.batchId());
        return lease != null && feature.getVersion() == expected.featureVersion()
                && "RUNNING".equals(feature.getBackfillStatus())
                && feature.getBackfillMessage() != null && feature.getBackfillMessage().startsWith(lease.prefix());
    }

    @Scheduled(fixedDelay = RunningLease.HEARTBEAT_MS)
    public void renewBackfillLeases() {
        for (var lease : activeBackfillBatches.values()) {
            jdbc.update(RunningLease.RENEW_SQL, lease.prefix() + System.currentTimeMillis(),
                    lease.featureId(), lease.prefix() + "%");
        }
    }

    private boolean isRunningBatchStillAlive(BdpFeatureMetaEntity feature) {
        if (!"RUNNING".equals(feature.getBackfillStatus())) return false;
        RunningLease lease;
        try {
            lease = RunningLease.parse(feature.getId(), feature.getBackfillMessage());
        } catch (IllegalArgumentException malformed) {
            // An unreadable marker is not evidence that its writer stopped.
            return true;
        }
        if (lease == null) return false; // Legacy RUNNING, before owned publication.
        if (runtimeOwnerId.equals(lease.ownerId())) return activeBackfillBatches.containsKey(lease.batchId());
        return lease.heartbeatMs() >= System.currentTimeMillis() - RunningLease.EXPIRY_MS
                || writerGuard.isHeld(lease);
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelay = RunningLease.EXPIRY_MS, initialDelay = RunningLease.EXPIRY_MS)
    public void recoverOrphanedRunningBackfills() {
        // A restarted node can initially see a fresh heartbeat. Revisit it after the grace interval.
        for (long id : featureMetaRepository.findRunningBackfillIds()) {
            publicationTx.executeWithoutResult(tx -> {
                entityManager.clear();
                var feature = featureMetaRepository.findByIdForUpdate(id).orElse(null);
                if (feature == null || !"RUNNING".equals(feature.getBackfillStatus())
                        || isRunningBatchStillAlive(feature)) return;
                failBackfill(feature);
                featureMetaRepository.saveAndFlush(feature);
            });
        }
    }

    private static void failBackfill(BdpFeatureMetaEntity feature) {
        feature.setBaselineProofJson(null);
        feature.setBackfillStatus(BackfillStatus.FAILED.name());
        feature.setStatus(FeatureStatus.FAILED.getCode());
        feature.setLifecycleStage("FAILED");
        feature.setErrorMessage(BACKFILL_FAILED);
        feature.setBackfillMessage(BACKFILL_FAILED);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FeatureMetaResponse rebackfill(Long id, FeatureConfirmRequest req) {
        return publish(batch -> prepareRebackfill(id, req, batch));
    }

    private Publication prepareRebackfill(Long id, FeatureConfirmRequest req, UUID batch) {
        environment.mutation();
        if (req == null || req.isDryRunBackfill() || req.getCutoffTs() == null || req.getCutoffTs() <= 0)
            throw new BdpException("INVALID_REBACKFILL", "A positive cutoffTs and a formal run are required", 400);
        lockBindings();
        jdbc.queryForList("SELECT id FROM bdp_compute_job WHERE environment_id=? AND id="
                + "(SELECT COALESCE(job_id,?) FROM bdp_feature_meta WHERE id=?) FOR UPDATE", environment.id(), req.getJobId(), id);
        var f = featureMetaRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found", 404));
        environment.check(f.getEnvironmentId(), "FEATURE", id);
        // Authorize the locked, persisted version before recovering a lease or replacing any baseline.
        ScriptAuthorization.authorize(f.getPythonScript(), f.getTemplateDigest(), f.getScriptOrigin(), actor.isAdmin());
        if (req.getExpectedVersion() == null || req.getExpectedVersion() < 1)
            throw new BdpException("FEATURE_VERSION_REQUIRED", "Review the feature and supply expectedVersion", 400);
        if (!req.getExpectedVersion().equals(f.getVersion()))
            throw new BdpException("FEATURE_VERSION_CONFLICT", "Feature changed. Review the latest version before rebuilding", 409);
        f.setJobId(confirmedJob(f.getJobId(), req));
        if ("RUNNING".equals(f.getBackfillStatus())) {
            if (isRunningBatchStillAlive(f))
                throw new BdpException("BACKFILL_IN_PROGRESS", "A baseline replacement is already running", 409);
            failBackfill(f);
        }
        if (lockJob(f) != null)
            throw new BdpException("JOB_ACTIVE_ATTEMPT_EXISTS", "Stop the job before rebuilding its baseline", 409);
        if (req.getSinkDatasourceId() != null && !req.getSinkDatasourceId().equals(f.getSinkDatasourceId()))
            throw new BdpException("INVALID_TARGET_TABLE_OVERRIDE", "Use the registered sink", 400);
        var sink = sinks.resolve(environment.id(), f.getSinkDatasourceId(), req.getStorageType(), req.getTargetTable());
        f.setTargetTable(sink.getTableName());
        f.setStorageType("HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS");
        var original = readSummary(f.getCoreLogicSummary());
        var request = new FeatureDraftRequest();
        request.setFeatureCode(f.getFeatureCode());
        request.setFeatureName(f.getFeatureName());
        request.setJobId(f.getJobId());
        request.setDatasourceId(f.getDatasourceId());
        request.setSinkDatasourceId(f.getSinkDatasourceId());
        request.setSourceTable(f.getSourceTable());
        request.setLookupDatasourceIds(readList(f.getLookupDatasourceIds(), new TypeReference<>() {}));
        request.setDimensions(readList(f.getDimensionsJson(), new TypeReference<>() {}));
        request.setWindowType(f.getWindowType());
        request.setMetricType(f.getMetricType());
        request.setWindowSizeSeconds(f.getWindowSizeSeconds());
        if (original != null) {
            request.setFxQualifier(original.getFxQualifier());
            request.setAmountField(original.getAmountField());
            request.setFilterTypeValue(original.getFilterBizType());
        }
        validateRequest(request);
        var metadata = metadataRetriever.retrieve("", f.getDatasourceId(), request.getLookupDatasourceIds());
        // Follow an explicit reassignment first. Otherwise keep the compiled datasource ID
        // even when the Doris table was renamed and no longer matches the naming convention.
        if (original != null && original.getOfflineDatasourceId() != null) {
            metadata.getKafkaSources().stream().filter(k -> f.getDatasourceId().equals(k.getDatasourceId()))
                    .filter(k -> !k.getStorageBinding().containsKey("offlineDatasourceId"))
                    .forEach(k -> k.setStorageBinding(Map.of("offlineDatasourceId", original.getOfflineDatasourceId())));
        }
        int nextVersion = Math.incrementExact(f.getVersion());
        var bundle = scriptGenerator.generate(request, metadata, nextVersion);
        validateCompiled(bundle);
        var summary = bundle.summary();
        if (!Objects.equals(bundle.datasourceId(), f.getDatasourceId())
                || !Objects.equals(bundle.lookupDatasourceIds(), request.getLookupDatasourceIds())
                || !Objects.equals(summary.getWindowType(), f.getWindowType())
                || !Objects.equals(summary.getMetricType(), f.getMetricType()))
            throw new BdpException("FEATURE_RECOMPILE_MISMATCH", "Recompiled feature definition changed", 409);
        if (!"ADMIN_CUSTOM".equals(f.getScriptOrigin())) {
            f.setPythonScript(bundle.pythonScript());
            f.setTemplateDigest(ScriptDigestHelper.sha256Normalized(bundle.pythonScript()));
            f.setScriptOrigin("COMPILER_TEMPLATE");
            f.setGroovyScript(bundle.groovyScript());
        }
        if (!preFlightValidator.validateDualScripts(f.getGroovyScript(), f.getPythonScript()).isValid())
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED", "Recompiled feature failed validation", 400);
        // Preserve the baseline version snapshot before advancing to nextVersion (handles legacy features too).
        ensureCurrentVersionSnapshot(f);
        f.setVersion(nextVersion);
        f.setCutoffTs(req.getCutoffTs());
        return preparePublication(f, summary, null, batch,
                new VersionAudit("REBUILD", null, null, currentActorName()), null);
    }

    @Transactional(readOnly = true)
    public List<FeatureVersionSnapshotResponse> listFeatureVersions(Long featureId) {
        BdpFeatureMetaEntity feature = featureMetaRepository.findById(featureId)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found: " + featureId, 404));
        environment.check(feature.getEnvironmentId(), "FEATURE", featureId);
        List<String> payloads = jdbc.query(
                "SELECT detail_json FROM bdp_system_state WHERE state_value = ?",
                (rs, i) -> rs.getString(1),
                versionStateGroup(feature.getEnvironmentId(), featureId));
        Map<Integer, FeatureVersionSnapshotResponse> byVersion = new LinkedHashMap<>();
        for (String payload : payloads) {
            PersistedVersionSnapshot snap = decodeVersionSnapshotPayload(payload);
            if (snap == null
                    || !Objects.equals(snap.environmentId(), feature.getEnvironmentId())
                    || !Objects.equals(snap.featureId(), featureId)) {
                continue;
            }
            FeatureVersionSnapshotResponse resp = toVersionSnapshotResponse(snap, feature);
            byVersion.putIfAbsent(resp.getVersion(), resp);
        }
        // Synthesize current persisted version snapshot on-read if legacy/un-snapshotted.
        if (!byVersion.containsKey(feature.getVersion())) {
            byVersion.put(feature.getVersion(), synthesizeCurrentVersionSnapshot(feature));
        }
        return byVersion.values().stream()
                .sorted(Comparator.comparingInt(FeatureVersionSnapshotResponse::getVersion).reversed())
                .toList();
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FeatureMetaResponse rollbackFeature(Long id, FeatureRollbackRequest req) {
        return publish(batch -> prepareRollback(id, req, batch));
    }

    private Publication prepareRollback(Long id, FeatureRollbackRequest req, UUID batch) {
        environment.mutation();
        if (req == null || !req.isApprovalConfirmed() || req.getReason() == null || req.getReason().isBlank()
                || req.getReason().trim().length() > MAX_ROLLBACK_REASON_LENGTH) {
            throw new BdpException("ROLLBACK_APPROVAL_REQUIRED",
                    "Explicit approval (approvalConfirmed=true) and a non-blank reason (<= 500 chars) are required", 400);
        }
        String trimmedReason = req.getReason().trim();
        if (req.getExpectedVersion() == null || req.getExpectedVersion() < 1) {
            throw new BdpException("FEATURE_VERSION_REQUIRED",
                    "Review the feature and supply expectedVersion", 400);
        }
        if (req.getTargetVersion() == null || req.getTargetVersion() < 1) {
            throw new BdpException("INVALID_ROLLBACK_TARGET",
                    "A valid historical targetVersion is required", 400);
        }
        if (req.getCutoffTs() == null || req.getCutoffTs() <= 0) {
            throw new BdpException("INVALID_ROLLBACK_CUTOFF",
                    "A positive cutoffTs is required for version rollback", 400);
        }

        lockBindings();
        jdbc.queryForList("SELECT id FROM bdp_compute_job WHERE environment_id=? AND id="
                + "(SELECT COALESCE(job_id,?) FROM bdp_feature_meta WHERE id=?) FOR UPDATE",
                environment.id(), req.getJobId(), id);
        var f = featureMetaRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found", 404));
        environment.check(f.getEnvironmentId(), "FEATURE", id);

        if (!req.getExpectedVersion().equals(f.getVersion())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("featureId", f.getId());
            details.put("expectedVersion", req.getExpectedVersion());
            details.put("currentVersion", f.getVersion());
            throw new BdpException("FEATURE_VERSION_CONFLICT",
                    "Feature changed. Review the latest version before rolling back", 409, details);
        }
        if (req.getTargetVersion().equals(f.getVersion())) {
            throw new BdpException("INVALID_ROLLBACK_TARGET",
                    "Target version must differ from the current active version v" + f.getVersion(), 400);
        }

        List<String> targetPayloads = jdbc.query(
                "SELECT detail_json FROM bdp_system_state WHERE state_key = ?",
                (rs, i) -> rs.getString(1),
                versionStateKey(f.getEnvironmentId(), f.getId(), req.getTargetVersion()));
        PersistedVersionSnapshot targetSnap = targetPayloads.isEmpty()
                ? null : decodeVersionSnapshotPayload(targetPayloads.get(0));
        if (targetSnap == null
                || !Objects.equals(targetSnap.environmentId(), f.getEnvironmentId())
                || !Objects.equals(targetSnap.featureId(), f.getId())
                || targetSnap.version() != req.getTargetVersion()) {
            throw new BdpException("FEATURE_VERSION_NOT_FOUND",
                    "Historical version snapshot not found: v" + req.getTargetVersion(), 404);
        }

        Long resolvedJobId = confirmedJobId(f.getJobId(), req.getJobId());
        if ("RUNNING".equals(f.getBackfillStatus())) {
            if (isRunningBatchStillAlive(f)) {
                throw new BdpException("BACKFILL_IN_PROGRESS", "A baseline replacement is already running", 409);
            }
            failBackfill(f);
        }
        Long previousJobId = f.getJobId();
        f.setJobId(resolvedJobId);
        if (lockJob(f) != null) {
            f.setJobId(previousJobId);
            throw new BdpException("JOB_ACTIVE_ATTEMPT_EXISTS", "Stop the job before rolling back its version", 409);
        }
        f.setJobId(previousJobId);

        // Authorize target snapshot's Python script (blocks non-admin rollback to ADMIN_CUSTOM).
        String authorizedOrigin = ScriptAuthorization.authorize(
                targetSnap.pythonScript(), targetSnap.templateDigest(), targetSnap.scriptOrigin(), actor.isAdmin());
        ScriptValidationResult validation = preFlightValidator.validateDualScripts(
                targetSnap.groovyScript(), targetSnap.pythonScript());
        if (!validation.isValid()) {
            throw new BdpException("SCRIPT_PREFLIGHT_FAILED",
                    "Target historical snapshot failed script pre-flight validation", 400, validation);
        }

        var sink = sinks.resolve(environment.id(), f.getSinkDatasourceId(), null, null);
        String storageType = "HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS";
        List<Long> lookupIds = readList(f.getLookupDatasourceIds(), new TypeReference<>() {});
        validateInputs(f.getDatasourceId(), lookupIds);

        CoreLogicSummary restoredSummary = readSummary(targetSnap.coreLogicSummaryJson());
        if (restoredSummary == null) {
            restoredSummary = readSummary(f.getCoreLogicSummary());
        }
        validateOffline(restoredSummary);
        restoredSummary.setTargetTable(sink.getTableName());
        restoredSummary.setTargetStorage(storageType);

        // Backfill current version snapshot before mutating so no history is ever lost.
        ensureCurrentVersionSnapshot(f);

        // Capture full pre-rollback state so failed offline backfill reverts cleanly.
        PreRollbackState preRollback = capturePreRollbackState(f);

        int nextVersion = Math.incrementExact(f.getVersion());
        f.setVersion(nextVersion);
        f.setJobId(resolvedJobId);
        f.setCutoffTs(req.getCutoffTs());
        f.setStorageType(storageType);
        f.setTargetTable(sink.getTableName());
        f.setGroovyScript(targetSnap.groovyScript());
        f.setPythonScript(targetSnap.pythonScript());
        f.setTemplateDigest(targetSnap.templateDigest());
        f.setScriptOrigin(authorizedOrigin);

        VersionAudit audit = new VersionAudit("ROLLBACK", req.getTargetVersion(), trimmedReason, currentActorName());
        return preparePublication(f, restoredSummary, null, batch, audit, preRollback);
    }

    static String versionStateKey(Long envId, Long featureId, int version) {
        return VERSION_STATE_KEY_PREFIX + envId + "::" + featureId + "::" + version;
    }

    static String versionStateGroup(Long envId, Long featureId) {
        return VERSION_STATE_GROUP_PREFIX + envId + "::" + featureId;
    }

    static String versionSnapshotId(Long featureId, int version) {
        return "fver-" + featureId + "-v" + version;
    }

    private String currentActorName() {
        String name = actor == null ? null : actor.currentUsername();
        return (name == null || name.isBlank()) ? "system" : name;
    }

    private boolean versionSnapshotExists(Long envId, Long featureId, int version) {
        if (envId == null || featureId == null || version < 1) {
            return false;
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?",
                Integer.class,
                versionStateKey(envId, featureId, version));
        return count != null && count > 0;
    }

    private void ensureCurrentVersionSnapshot(BdpFeatureMetaEntity feature) {
        if (feature == null || feature.getId() == null || feature.getEnvironmentId() == null
                || feature.getVersion() == null || feature.getVersion() < 1) {
            return;
        }
        if (versionSnapshotExists(feature.getEnvironmentId(), feature.getId(), feature.getVersion())) {
            return;
        }
        CoreLogicSummary summary = readSummary(feature.getCoreLogicSummary());
        String op = (summary != null && summary.getVersionOperation() != null && !summary.getVersionOperation().isBlank())
                ? summary.getVersionOperation()
                : (feature.getVersion() == 1 ? "INITIAL_PUBLISH" : "REBUILD");
        Integer restoredFrom = summary == null ? null : summary.getRestoredFromVersion();
        String reason = summary == null ? null : summary.getRollbackReason();
        Instant ts = feature.getUpdatedAt() != null ? feature.getUpdatedAt()
                : (feature.getCreatedAt() != null ? feature.getCreatedAt() : Instant.now());
        saveVersionSnapshotIfAbsent(feature, new VersionAudit(op, restoredFrom, reason, "system"), ts);
    }

    private void saveVersionSnapshotIfAbsent(BdpFeatureMetaEntity feature, VersionAudit audit, Instant createdAt) {
        if (feature == null || feature.getId() == null || feature.getEnvironmentId() == null
                || feature.getVersion() == null || feature.getVersion() < 1) {
            return;
        }
        String stateKey = versionStateKey(feature.getEnvironmentId(), feature.getId(), feature.getVersion());
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM bdp_system_state WHERE state_key = ?",
                Integer.class,
                stateKey);
        if (count != null && count > 0) {
            return;
        }
        Instant ts = createdAt != null ? createdAt : Instant.now();
        PersistedVersionSnapshot snap = new PersistedVersionSnapshot(
                versionSnapshotId(feature.getId(), feature.getVersion()),
                feature.getEnvironmentId(),
                feature.getId(),
                feature.getVersion(),
                audit.operation(),
                audit.restoredFromVersion(),
                audit.reason(),
                feature.getCutoffTs(),
                feature.getTemplateDigest(),
                feature.getScriptOrigin() != null ? feature.getScriptOrigin() : "COMPILER_TEMPLATE",
                feature.getSinkDatasourceId(),
                feature.getTargetTable(),
                feature.getStorageType(),
                feature.getCoreLogicSummary() != null ? feature.getCoreLogicSummary() : "{}",
                feature.getGroovyScript() != null ? feature.getGroovyScript() : "",
                feature.getPythonScript(),
                audit.actor(),
                ts);
        String stateGroup = versionStateGroup(feature.getEnvironmentId(), feature.getId());
        String encodedPayload = encodeVersionSnapshotPayload(snap);
        try {
            jdbc.update(
                    "INSERT INTO bdp_system_state (state_key, state_value, detail_json, updated_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP)",
                    stateKey,
                    stateGroup,
                    encodedPayload);
        } catch (DuplicateKeyException ignored) {
            // Immutable version snapshot already exists.
        }
    }

    private FeatureVersionSnapshotResponse toVersionSnapshotResponse(PersistedVersionSnapshot snap,
                                                                       BdpFeatureMetaEntity feature) {
        int version = snap.version() > 0 ? snap.version() : 1;
        FeatureVersionSnapshotResponse resp = new FeatureVersionSnapshotResponse();
        resp.setSnapshotId(snap.snapshotId() != null && !snap.snapshotId().isBlank()
                ? snap.snapshotId() : versionSnapshotId(feature.getId(), version));
        resp.setFeatureId(feature.getId());
        resp.setVersion(version);
        resp.setActive(Objects.equals(version, feature.getVersion()));
        resp.setOperation(snap.operation() != null ? snap.operation()
                : (version == 1 ? "INITIAL_PUBLISH" : "REBUILD"));
        resp.setRestoredFromVersion(snap.restoredFromVersion());
        resp.setReason(snap.reason());
        resp.setCutoffTs(snap.cutoffTs());
        resp.setScriptOrigin(snap.scriptOrigin());
        resp.setTemplateDigest(snap.templateDigest());
        resp.setSinkDatasourceId(snap.sinkDatasourceId());
        resp.setTargetTable(snap.targetTable() != null ? snap.targetTable() : feature.getTargetTable());
        resp.setStorageType(snap.storageType() != null ? snap.storageType() : feature.getStorageType());
        resp.setCoreLogicSummary(readSummary(snap.coreLogicSummaryJson()));
        resp.setGroovyScript(snap.groovyScript());
        resp.setPythonScript(snap.pythonScript());
        resp.setActor(snap.actor() != null ? snap.actor() : "system");
        resp.setCreatedAt(snap.createdAt());
        return resp;
    }

    private FeatureVersionSnapshotResponse synthesizeCurrentVersionSnapshot(BdpFeatureMetaEntity feature) {
        CoreLogicSummary summary = readSummary(feature.getCoreLogicSummary());
        String op = (summary != null && summary.getVersionOperation() != null && !summary.getVersionOperation().isBlank())
                ? summary.getVersionOperation()
                : (feature.getVersion() == 1 ? "INITIAL_PUBLISH" : "REBUILD");
        FeatureVersionSnapshotResponse resp = new FeatureVersionSnapshotResponse();
        resp.setSnapshotId(versionSnapshotId(feature.getId(), feature.getVersion()));
        resp.setFeatureId(feature.getId());
        resp.setVersion(feature.getVersion());
        resp.setActive(true);
        resp.setOperation(op);
        resp.setRestoredFromVersion(summary != null ? summary.getRestoredFromVersion() : null);
        resp.setReason(summary != null ? summary.getRollbackReason() : null);
        resp.setCutoffTs(feature.getCutoffTs());
        resp.setScriptOrigin(feature.getScriptOrigin());
        resp.setTemplateDigest(feature.getTemplateDigest());
        resp.setSinkDatasourceId(feature.getSinkDatasourceId());
        resp.setTargetTable(feature.getTargetTable());
        resp.setStorageType(feature.getStorageType());
        resp.setCoreLogicSummary(summary);
        resp.setGroovyScript(feature.getGroovyScript());
        resp.setPythonScript(feature.getPythonScript());
        resp.setActor("system");
        resp.setCreatedAt(feature.getUpdatedAt() != null ? feature.getUpdatedAt() : feature.getCreatedAt());
        return resp;
    }

    private String encodeVersionSnapshotPayload(PersistedVersionSnapshot snap) {
        String rawJson = writeJson(snap);
        byte[] rawBytes = rawJson.getBytes(StandardCharsets.UTF_8);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream();
             GZIPOutputStream gzip = new GZIPOutputStream(baos)) {
            gzip.write(rawBytes);
            gzip.finish();
            return GZIP_PAYLOAD_PREFIX + Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to compress feature version snapshot", ex);
        }
    }

    private PersistedVersionSnapshot decodeVersionSnapshotPayload(String payload) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try {
            String json;
            if (payload.startsWith(GZIP_PAYLOAD_PREFIX)) {
                byte[] gzBytes = Base64.getDecoder().decode(payload.substring(GZIP_PAYLOAD_PREFIX.length()));
                try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(gzBytes))) {
                    json = new String(gzip.readAllBytes(), StandardCharsets.UTF_8);
                }
            } else {
                json = payload;
            }
            return objectMapper.readValue(json, PersistedVersionSnapshot.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private static PreRollbackState capturePreRollbackState(BdpFeatureMetaEntity f) {
        return new PreRollbackState(
                f.getId(),
                f.getVersion(),
                f.getJobId(),
                f.getCutoffTs(),
                f.getGroovyScript(),
                f.getPythonScript(),
                f.getTemplateDigest(),
                f.getScriptOrigin(),
                f.getCoreLogicSummary(),
                f.getStorageType(),
                f.getTargetTable(),
                f.getStatus(),
                f.getLifecycleStage(),
                f.getBackfillStatus(),
                f.getBackfillMessage(),
                f.getBaselineProofJson(),
                f.getErrorMessage(),
                f.getLoadAttemptId(),
                f.getLoadFeatureVersion(),
                f.isActivatedAfterBootstrap(),
                f.getCheckpointFloor(),
                f.getReadyCheckpointId(),
                f.getLateDroppedEvents());
    }

    private static void applyPreRollbackState(BdpFeatureMetaEntity f, PreRollbackState s) {
        f.setVersion(s.version());
        f.setJobId(s.jobId());
        f.setCutoffTs(s.cutoffTs());
        f.setGroovyScript(s.groovyScript());
        f.setPythonScript(s.pythonScript());
        f.setTemplateDigest(s.templateDigest());
        f.setScriptOrigin(s.scriptOrigin());
        f.setCoreLogicSummary(s.coreLogicSummary());
        f.setStorageType(s.storageType());
        f.setTargetTable(s.targetTable());
        f.setStatus(s.status());
        f.setLifecycleStage(s.lifecycleStage());
        f.setBackfillStatus(s.backfillStatus());
        f.setBackfillMessage(s.backfillMessage());
        f.setBaselineProofJson(s.baselineProofJson());
        f.setErrorMessage(s.errorMessage());
        f.setLoadAttemptId(s.loadAttemptId());
        f.setLoadFeatureVersion(s.loadFeatureVersion());
        f.setActivatedAfterBootstrap(s.activatedAfterBootstrap());
        f.setCheckpointFloor(s.checkpointFloor());
        f.setReadyCheckpointId(s.readyCheckpointId());
        f.setLateDroppedEvents(s.lateDroppedEvents());
    }

    private FeatureMetaResponse preview(BdpFeatureMetaEntity entity, boolean requiresBackfill) {
        var result = requiresBackfill ? backfillDispatcher.execute(entity, true) : null;
        boolean success = result == null || result.success();
        String stage = success ? OfflineBackfillDispatcher.DRY_RUN_COMPLETED : "DRY_RUN_FAILED";
        entity.setLifecycleStage(stage);
        entity.setBackfillStatus(stage);
        entity.setStatus(success ? FeatureStatus.DISABLED.getCode() : FeatureStatus.FAILED.getCode());
        return toMetaResponse(entity);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FeatureMetaResponse handleLoadAck(FeatureLoadAckRequest req) {
        if (req == null || req.getFeatureVersion() == null || req.getSubtaskIndex() == null)
            throw new BdpException("ACK_INVALID_REQUEST", "Feature, version, attempt and subtask are required", 400);
        var dto = new com.bdp.common.dto.flink.FeatureLoadAckRequestDto();
        dto.setFeatureId(req.getFeatureId()); dto.setFeatureVersion(req.getFeatureVersion());
        dto.setAttemptId(req.getAttemptId()); dto.setJobId(req.getJobId());
        dto.setSubtaskIndex(req.getSubtaskIndex()); dto.setAckStatus(req.getAckStatus());
        dto.setCheckpointId(req.getCheckpointId());
        dto.setCoveredEventTimeMs(req.getCoveredEventTimeMs());
        dto.setCatchupCompleted(Boolean.TRUE.equals(req.getCatchupCompleted()));
        dto.setLateDroppedEvents(req.getLateDroppedEvents() == null ? 0 : req.getLateDroppedEvents());
        dto.setLifecycleStage(req.getLifecycleStage());
        return handleLoadAck(dto);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FeatureMetaResponse handleLoadAck(com.bdp.common.dto.flink.FeatureLoadAckRequestDto req) {
        environment.mutation();
        if (req == null || req.getFeatureId() == null || req.getAttemptId() == null)
            throw new BdpException("ACK_INVALID_REQUEST", "Feature and attempt are required", 400);
        // Lock job/attempt before feature, in the same order as submission and reconciliation.
        var jobIds = jdbc.queryForList("SELECT job_id FROM bdp_job_submission_attempt WHERE id=? AND environment_id=?",
                Long.class, req.getAttemptId(), environment.id());
        if (jobIds.isEmpty()) throw staleAck();
        var attempt = requireActiveAttempt(environment.id(), jobIds.get(0), req.getAttemptId());
        var feature = featureMetaRepository.findByIdForUpdate(req.getFeatureId())
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found", 404));
        environment.check(feature.getEnvironmentId(), "FEATURE", feature.getId());
        if (!Objects.equals(feature.getJobId(), jobIds.get(0)) || !Objects.equals(feature.getLoadAttemptId(), req.getAttemptId())
                || !Objects.equals(feature.getLoadFeatureVersion(), feature.getVersion()) || feature.getStatus() == 3)
            throw staleAck();
        int parallelism = ((Number) attempt.get("parallelism")).intValue();
        if (parallelism <= 0 || !eligible(feature) || !Objects.equals(feature.getVersion(), req.getFeatureVersion()) || req.getSubtaskIndex() < 0
                || req.getSubtaskIndex() >= parallelism) throw staleAck();
        var subscription = subscription(attempt);
        checkFeature(feature, subscription, (Long) attempt.get("cutover_ts"), (Long) attempt.get("max_window_lookback_ms"));
        String ackStatus = req.getAckStatus() == null ? "SUCCESS" : req.getAckStatus().toUpperCase(Locale.ROOT);
        if (!Set.of("SUCCESS", "FAILED").contains(ackStatus))
            throw new BdpException("ACK_INVALID_REQUEST", "ackStatus must be SUCCESS or FAILED", 400);
        // Every validation precedes both branches and every persistent mutation.
        var ack = loadAckRepository.findByFeatureIdAndFeatureVersionAndAttemptIdAndSubtaskIndex(
                feature.getId(), feature.getVersion(), req.getAttemptId(), req.getSubtaskIndex())
                .orElseGet(BdpFeatureLoadAckEntity::new);
        Map<String, Object> oldProgress = ackProgress(ack);
        boolean replay = !attemptOffsets(attempt).isEmpty();
        long warmingCheckpoint = ((Number) oldProgress.getOrDefault("warmingCheckpoint", 0)).longValue();
        long floor = Math.max(warmingCheckpoint, Objects.requireNonNullElse(feature.getCheckpointFloor(), 0L));
        boolean checkpointReady = "SUCCESS".equals(ackStatus) && req.isCatchupCompleted()
                && req.getCheckpointId() != null && req.getCheckpointId() > floor;
        long late = Math.max(Math.max(0, req.getLateDroppedEvents()),
                ((Number) oldProgress.getOrDefault("lateDroppedEvents", 0)).longValue());
        ack.setFeatureId(feature.getId()); ack.setFeatureVersion(feature.getVersion());
        ack.setAttemptId(req.getAttemptId()); ack.setJobId(req.getJobId());
        ack.setSubtaskIndex(req.getSubtaskIndex()); ack.setTotalSubtasks(parallelism);
        ack.setAckStatus(ackStatus); ack.setReportedAt(Instant.now());
        Map<String, Object> progress = new LinkedHashMap<>();
        progress.put("checkpointReady", checkpointReady); progress.put("lateDroppedEvents", late);
        boolean covered = !feature.isActivatedAfterBootstrap()
                || (checkpointReady && "ONLINE".equals(req.getLifecycleStage()) && req.getCoveredEventTimeMs() != null
                    && req.getCoveredEventTimeMs() >= FeatureWindowLookback.milliseconds(
                            feature.getMetricType(), feature.getWindowSizeSeconds()));
        if (!covered && req.getCheckpointId() != null) {
            warmingCheckpoint = Math.max(warmingCheckpoint, req.getCheckpointId());
        }
        if (warmingCheckpoint > 0) progress.put("warmingCheckpoint", warmingCheckpoint);
        progress.put("warmingUp", !covered || "WARMING_UP".equals(req.getLifecycleStage()));
        if (req.getCoveredEventTimeMs() != null) progress.put("coveredEventTimeMs", req.getCoveredEventTimeMs());
        if (checkpointReady) progress.put("checkpointId", req.getCheckpointId());
        if ("FAILED".equals(ackStatus)) progress.put("errorCode", LOAD_FAILED);
        ack.setMessage(writeJson(progress));
        loadAckRepository.saveAndFlush(ack);
        var acks = loadAckRepository.findByFeatureIdAndFeatureVersionAndAttemptId(
                feature.getId(), feature.getVersion(), req.getAttemptId());
        applyLoadProgress(feature, acks, parallelism, replay,
                subscription.retentionInsufficient() || "WARMING_UP".equals(attempt.get("status")));
        featureMetaRepository.saveAndFlush(feature);
        updateAttempt(feature, req.getAttemptId(), checkpointReady ? req.getCheckpointId() : 0L);
        knowledgeService.syncFeature(feature);
        return toMetaResponse(feature);
    }

    private void applyLoadProgress(BdpFeatureMetaEntity feature, List<BdpFeatureLoadAckEntity> acks,
                                   int parallelism, boolean replay, boolean warming) {
        boolean failed = false;
        Set<Integer> ready = new HashSet<>();
        long completed = 0;
        long dropped = 0;
        for (var row : acks) {
            if (row.getSubtaskIndex() < 0 || row.getSubtaskIndex() >= parallelism) continue;
            failed |= "FAILED".equals(row.getAckStatus());
            var state = ackProgress(row);
            dropped += ((Number) state.getOrDefault("lateDroppedEvents", 0)).longValue();
            warming |= Boolean.TRUE.equals(state.get("warmingUp"));
            boolean evidence = Boolean.TRUE.equals(state.get("checkpointReady"))
                    && state.get("checkpointId") instanceof Number id && id.longValue() > 0;
            if ("SUCCESS".equals(row.getAckStatus()) && evidence) {
                ready.add(row.getSubtaskIndex());
                completed = Math.max(completed, ((Number) state.get("checkpointId")).longValue());
            }
        }
        boolean allReady = ready.size() == parallelism;
        feature.setReadyCheckpointId(allReady && !failed && !warming ? completed : null);
        feature.setLateDroppedEvents(dropped);
        if (failed) {
            feature.setStatus(FeatureStatus.FAILED.getCode()); feature.setLifecycleStage("FAILED");
            feature.setErrorMessage(LOAD_FAILED);
        } else if (allReady && !warming) {
            feature.setStatus(FeatureStatus.ONLINE.getCode());
            feature.setLifecycleStage("ONLINE"); feature.setErrorMessage(null);
        } else {
            feature.setStatus(FeatureStatus.PENDING_LOAD.getCode());
            feature.setLifecycleStage(warming ? "WARMING_UP" : replay ? "REPLAYING" : "PENDING_LOAD");
            feature.setErrorMessage(null);
        }
    }

    private void updateAttempt(BdpFeatureMetaEntity feature, Long attemptId, long checkpoint) {
        var members = featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(
                feature.getEnvironmentId(), feature.getJobId()).stream()
                .filter(f -> f.getStatus() != 3 && eligible(f)).toList();
        boolean complete = !members.isEmpty() && members.stream().allMatch(f -> f.getStatus() == 1
                && attemptId.equals(f.getLoadAttemptId()) && f.getVersion().equals(f.getLoadFeatureVersion())
                && f.getReadyCheckpointId() != null && f.getReadyCheckpointId() > 0);
        Long completed = complete ? members.stream().map(BdpFeatureMetaEntity::getReadyCheckpointId)
                .max(Long::compareTo).orElseThrow() : null;
        jdbc.update("UPDATE bdp_job_submission_attempt SET catchup_completed=?, post_catchup_checkpoint_id=?, "
                        + "highest_checkpoint_id=CASE WHEN COALESCE(highest_checkpoint_id,0) < ? THEN ? ELSE highest_checkpoint_id END "
                        + "WHERE id=? AND job_id=? AND environment_id=?",
                complete, completed, checkpoint, checkpoint, attemptId, feature.getJobId(), feature.getEnvironmentId());
    }

    private static boolean isPreview(BdpFeatureMetaEntity feature) {
        return OfflineBackfillDispatcher.DRY_RUN_COMPLETED.equals(feature.getBackfillStatus())
                || (feature.getBackfillMessage() != null && feature.getBackfillMessage().contains("dryRun=true"));
    }

    // A failed runtime load may retry on a fresh launch. A failed backfill needs rebackfill first.
    private static boolean launchCandidate(BdpFeatureMetaEntity f) {
        return !isPreview(f) && (f.getStatus() == 0 || f.getStatus() == 1
                || (f.getStatus() == 2 && ("LIFETIME".equals(f.getWindowType()) || eligible(f))));
    }

    private static boolean eligible(BdpFeatureMetaEntity feature) {
        if ("LIFETIME".equals(feature.getWindowType()) && (feature.getCutoffTs() == null || feature.getCutoffTs() <= 0))
            return false;
        if (isPreview(feature)) return false;
        return "READY".equals(feature.getBackfillStatus())
                || ("NONE".equals(feature.getBackfillStatus()) && !"LIFETIME".equals(feature.getWindowType()));
    }

    private Map<String, Long> attemptOffsets(Map<String, Object> attempt) {
        Map<String, Long> offsets = new LinkedHashMap<>();
        Map<String, Integer> partitionCounts = new HashMap<>();
        Object raw = attempt.get("end_offsets_json");
        try {
            String json = raw instanceof byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                    : Objects.toString(raw, "");
            if (!json.isBlank()) {
                var root = objectMapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                        .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(json);
                if (!root.isObject()) throw invalidOffsets();
                var entries = root.fields();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    var value = entry.getValue();
                    String key = entry.getKey();
                    if (!key.matches("[a-zA-Z0-9_.-]+:(0|[1-9][0-9]*)") || !value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0)
                        throw invalidOffsets();
                    partitionCounts.merge(key.substring(0,key.lastIndexOf(':')), 1, Integer::sum);
                    offsets.put(key, value.longValue());
                }
            }
        } catch (java.io.IOException ex) {
            throw invalidOffsets();
        }
        for (var topic : partitionCounts.entrySet()) {
            for (int index = 0; index < topic.getValue(); index++)
                if (!offsets.containsKey(topic.getKey() + ":" + index)) throw invalidOffsets();
        }
        if (offsets.isEmpty() && ("REPLAYING".equals(attempt.get("status")) || attempt.get("cutover_ts") != null))
            throw invalidOffsets();
        return offsets;
    }

    private static BdpException invalidOffsets() {
        return new BdpException("INVALID_ATTEMPT_OFFSETS", "Invalid replay offset snapshot", 409);
    }

    private Map<String, Object> ackProgress(BdpFeatureLoadAckEntity ack) {
        try { return objectMapper.readValue(ack.getMessage(), new TypeReference<Map<String, Object>>() {}); }
        catch (Exception ignored) { return Map.of(); }
    }

    private BdpException staleAck() {
        return new BdpException("STALE_ATTEMPT_OR_VERSION_ACK", "ACK does not match the active attempt, version or parallelism", 409);
    }

    private Map<String, Object> requireActiveAttempt(Long envId, Long jobId, Long attemptId) {
        if (jobId == null || attemptId == null) throw staleAck();
        // Enforce strict global lock order: bdp_compute_job FIRST -> bdp_job_submission_attempt SECOND
        // to eliminate AB-BA InnoDB row-lock deadlocks against AttemptPersistenceService.transitionInNewTx.
        var activeIds = jdbc.queryForList(
                "SELECT active_attempt_id FROM bdp_compute_job WHERE id = ? AND environment_id = ? FOR UPDATE",
                Long.class, jobId, envId);
        if (activeIds.size() != 1 || !Objects.equals(activeIds.get(0), attemptId)) throw staleAck();
        var attempts = jdbc.queryForList(
                "SELECT * FROM bdp_job_submission_attempt WHERE id = ? AND environment_id = ? AND job_id = ? FOR UPDATE",
                attemptId, envId, jobId);
        if (attempts.size() != 1 || !Set.of("SUBMITTING", "REPLAYING", "WARMING_UP", "RUNNING", "ONLINE")
                .contains(String.valueOf(attempts.get(0).get("status")))) throw staleAck();
        return attempts.get(0);
    }

    private Subscription subscription(Map<String,Object> attempt) {
        try {
            var value = objectMapper.readValue((String) attempt.get("source_bindings_json"), Subscription.class);
            if (value.sources().isEmpty()) throw sourceMismatch();
            return value;
        } catch (Exception invalid) {
            throw sourceMismatch();
        }
    }

    private static BdpException sourceMismatch() {
        return new BdpException("ATTEMPT_SOURCE_MISMATCH",
                "Job subscription must include the feature Kafka datasource, cluster, topic and parser", 409);
    }

    private long checkSource(BdpFeatureMetaEntity f, List<Source> sources) {
        FeatureBindings.require(datasources, f.getEnvironmentId(), f.getDatasourceId(), "KAFKA");
        var binding = datasources.resolveDatasourceFullSpec(f.getEnvironmentId(), f.getDatasourceId()).sourceBinding();
        if (!sources.contains(binding)) throw sourceMismatch();
        if ("LIFETIME".equals(f.getWindowType())) return 0;
        try {
            return FeatureWindowLookback.milliseconds(f.getMetricType(), f.getWindowSizeSeconds());
        } catch (ArithmeticException overflow) {
            throw cutoverMismatch();
        }
    }

    private void checkFeature(BdpFeatureMetaEntity f, Subscription plan, Long cutover, Long lookback) {
        long required = checkSource(f, plan.sources());
        if (plan.stateTtlDays() < JobCutoverProvider.requiredStateTtlDays(required))
            throw new BdpException("STATE_TTL_TOO_SHORT", "Redeploy with a longer state TTL", 409);
        if (!f.isActivatedAfterBootstrap() && cutover != null && required > Objects.requireNonNullElse(lookback, 0L)) throw cutoverMismatch();
        if ("LIFETIME".equals(f.getWindowType()) && (!hasVerifiedBaseline(f)
                || cutover == null || !cutover.equals(f.getCutoffTs()) || f.isActivatedAfterBootstrap())) throw cutoverMismatch();
    }

    private static void resetLoad(BdpFeatureMetaEntity f, Long attempt, long floor, String stage) {
        f.setActivatedAfterBootstrap(false);
        f.setLoadAttemptId(attempt);
        f.setLoadFeatureVersion(f.getVersion());
        f.setCheckpointFloor(floor);
        f.setReadyCheckpointId(null);
        f.setLateDroppedEvents(0L);
        f.setStatus(FeatureStatus.PENDING_LOAD.getCode());
        f.setLifecycleStage(stage);
        f.setErrorMessage(null);
    }

    private void requireAttachableAttempt(Map<String,Object> attempt) {
        if (!Set.of("SUBMITTING", "REPLAYING", "RUNNING", "WARMING_UP", "ONLINE").contains(attempt.get("status")))
            throw staleAck();
    }

    private void attachDynamicFeature(BdpFeatureMetaEntity f, Map<String,Object> attempt) {
        // The active attempt may have changed while the backfill was running.
        requireAttachableAttempt(attempt);
        var plan = subscription(attempt);
        if (!eligible(f)) return;
        if ("LIFETIME".equals(f.getWindowType())) {
            // The already assigned splits cannot reconstruct the delta since this new baseline.
            resetLoad(f, null, 0, "PENDING_LOAD");
            f.setErrorMessage("REDEPLOY_REQUIRED");
            jdbc.update("UPDATE bdp_job_submission_attempt SET catchup_completed=0, post_catchup_checkpoint_id=NULL WHERE id=?",
                    attempt.get("id"));
            return;
        }
        checkFeature(f, plan, null, null);
        long floor = attempt.get("highest_checkpoint_id") instanceof Number n ? n.longValue() : 0L;
        if (attempt.get("post_catchup_checkpoint_id") instanceof Number n) floor = Math.max(floor, n.longValue());
        Long id = ((Number) attempt.get("id")).longValue();
        resetLoad(f, id, floor, "WARMING_UP");
        f.setActivatedAfterBootstrap(true);
        jdbc.update("UPDATE bdp_job_submission_attempt SET catchup_completed=0, post_catchup_checkpoint_id=NULL WHERE id=?", id);
    }

    @Override
    @Transactional(readOnly = true)
    public long validateSources(Long env, Long job, List<Source> sources) {
        long horizon = 0;
        for (var f : featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(env, job)) {
            if (!launchCandidate(f)) continue;
            if (!eligible(f) || ("LIFETIME".equals(f.getWindowType()) && !hasVerifiedBaseline(f))) throw cutoverMismatch();
            horizon = Math.max(horizon, checkSource(f, sources));
        }
        return horizon;
    }

    @Override
    @Transactional
    public void initializeAttempt(Long env, Long job, Long attempt, Subscription plan, Long cutover, Long lookback) {
        var locked = featureMetaRepository.lockJobFeatures(env, job);
        if (plan != null && plan.retentionInsufficient()) {
            // A lifetime feature could have joined after the preflight snapshot.
            var candidates = locked.stream().filter(FeatureOnboardingService::launchCandidate).toList();
            if (candidates.isEmpty() || candidates.stream().anyMatch(f -> "LIFETIME".equals(f.getWindowType())))
                throw new BdpException("KAFKA_RETENTION_INSUFFICIENT",
                        "Incomplete Kafka history. Restore coverage and check the replay plan again.", 409);
        }
        for (var f : locked) {
            if (!launchCandidate(f)) continue;
            if (plan == null) throw sourceMismatch();
            if (!eligible(f) || cutover == null) throw cutoverMismatch();
            f.setActivatedAfterBootstrap(false);
            checkFeature(f, plan, cutover, lookback);
            resetLoad(f, attempt, 0, plan.retentionInsufficient() ? "WARMING_UP" : "REPLAYING");
            environment.inEnvironment(env, () -> knowledgeService.syncFeature(f));
        }
        featureMetaRepository.flush();
    }

    /** Inclusive baseline boundary for a new replay attempt. All lifetime baselines must agree. */
    @Transactional(readOnly = true)
    public OptionalLong verifiedCutoverForJob(Long environmentId, Long jobId) {
        environment.job(environmentId, jobId);
        return verifiedBaseline(featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(environmentId, jobId));
    }

    private OptionalLong verifiedBaseline(List<BdpFeatureMetaEntity> features) {
        OptionalLong boundary = OptionalLong.empty();
        for (var feature : features) {
            if (!"LIFETIME".equals(feature.getWindowType()) || !launchCandidate(feature)) continue;
            if (!hasVerifiedBaseline(feature) || (boundary.isPresent() && boundary.getAsLong() != feature.getCutoffTs()))
                throw cutoverMismatch();
            boundary = OptionalLong.of(feature.getCutoffTs());
        }
        return boundary;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Evidence> automaticReplay(Long env, Long job, long launchTs) {
        environment.job(env, job);
        var features = featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(env, job)
                .stream().filter(FeatureOnboardingService::launchCandidate).toList();
        if (features.isEmpty()) return Optional.empty();
        return Optional.of(replayEvidence(features, launchTs, true));
    }

    @Override
    @Transactional(readOnly = true)
    public Evidence verify(Long environmentId, Long jobId, long requestedCutoverMs) {
        environment.job(environmentId, jobId);
        var features = featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(environmentId, jobId)
                .stream().filter(FeatureOnboardingService::launchCandidate).toList();
        if (features.isEmpty()) throw cutoverMismatch();
        return replayEvidence(features, requestedCutoverMs, false);
    }

    private Evidence replayEvidence(List<BdpFeatureMetaEntity> features, long requestedCutoverMs, boolean automatic) {
        // An automatic window-only restart replays from launch time without an offline dependency.
        var baseline = verifiedBaseline(features);
        long frontier = baseline.orElse(requestedCutoverMs);
        if (frontier > requestedCutoverMs) throw cutoverMismatch();
        long lookback = 0;
        for (var feature : features) {
            if (!eligible(feature)) throw cutoverMismatch();
            if ("LIFETIME".equals(feature.getWindowType())) continue;
            var seconds = feature.getWindowSizeSeconds();
            if (!"PERIOD_COMPARE".equals(feature.getWindowType()) && (seconds == null || seconds <= 0))
                throw cutoverMismatch();
            try {
                lookback = Math.max(lookback, FeatureWindowLookback.milliseconds(feature.getMetricType(), seconds));
            } catch (ArithmeticException overflow) {
                throw cutoverMismatch();
            }
            if (!automatic && baseline.isEmpty()) {
                try {
                    frontier = Math.min(frontier, backfillDispatcher.verifiedFrontier(feature, requestedCutoverMs));
                } catch (BdpException unavailable) {
                    throw cutoverMismatch();
                }
            }
        }
        if (frontier <= 0) throw cutoverMismatch();
        return new Evidence(frontier, lookback, baseline.isEmpty());
    }

    private boolean hasVerifiedBaseline(BdpFeatureMetaEntity feature) {
        var summary = readSummary(feature.getCoreLogicSummary());
        return eligible(feature) && summary != null && feature.getCutoffTs().equals(summary.getVerifiedCutoverTs())
                && baselines.valid(feature);
    }

    private static BdpException cutoverMismatch() {
        return BaselineEvidence.mismatch();
    }

    /** Internal workload API only: contains decrypted storage credentials. */
    @Transactional
    public com.bdp.common.dto.flink.FlinkMetadataSnapshotDto buildMetadataSnapshotForJob(Long environmentId, Long jobId, Long attemptId) {
        environment.job(environmentId, jobId);
        var attempt = requireActiveAttempt(environmentId, jobId, attemptId);
        var snapshot = new com.bdp.common.dto.flink.FlinkMetadataSnapshotDto();
        snapshot.setGeneratedAtMs(System.currentTimeMillis()); snapshot.setSnapshotEpoch(snapshot.getGeneratedAtMs());
        if (attempt.get("cutover_ts") instanceof Number n) snapshot.setCutoverTs(n.longValue());
        snapshot.setEndOffsetsAtLaunch(attemptOffsets(attempt));
        var plan = subscription(attempt);
        for (var f : featureMetaRepository.findByEnvironmentIdAndJobIdOrderByIdAsc(environmentId, jobId)) {
            if (f.getStatus() != 0 && f.getStatus() != 1) continue;
            if (!eligible(f)) continue;
            if ("LIFETIME".equals(f.getWindowType()) && f.getLoadAttemptId() == null) continue;
            checkFeature(f, plan, snapshot.getCutoverTs(), (Long) attempt.get("max_window_lookback_ms"));
            if (!attemptId.equals(f.getLoadAttemptId()) || !f.getVersion().equals(f.getLoadFeatureVersion()))
                throw staleAck();
            var sink = sinks.resolve(environmentId, f.getSinkDatasourceId(), null, null);
            var dto = objectMapper.convertValue(toMetaResponse(f, sink), com.bdp.common.domain.FeatureMetadataDto.class);
            dto.setActivatedAfterBootstrap(f.isActivatedAfterBootstrap());
            snapshot.getFeatures().add(dto);
            snapshot.getSinkDatasources().put(f.getSinkDatasourceId(), sink);
            FeatureBindings.require(datasources, environmentId, f.getDatasourceId(), "KAFKA");
            for (Long id : dto.getLookupDatasourceIds()) snapshot.getLookupDatasources().put(id, FeatureBindings.require(datasources, environmentId, id, "HBASE_LOOKUP"));
        }
        return snapshot;
    }

    public List<FeatureMetaResponse> listFeatures(Integer status) {
        List<BdpFeatureMetaEntity> entities = status == null
                ? featureMetaRepository.findByEnvironmentIdOrderByIdAsc(environment.id())
                : featureMetaRepository.findByEnvironmentIdAndStatusOrderByIdAsc(environment.id(), status);
        return entities.stream().map(this::toMetaResponse)
                .filter(f -> status == null || status.equals(f.getStatus())).toList();
    }

    public FeatureMetaResponse getFeature(Long id) {
        BdpFeatureMetaEntity entity = featureMetaRepository.findById(id)
                .orElseThrow(() -> new BdpException("FEATURE_NOT_FOUND", "Feature not found: " + id, 404));
        environment.check(entity.getEnvironmentId(), "FEATURE", id);
        return toMetaResponse(entity);
    }

    public List<FeatureMetaResponse> listReadyPendingFeatures() {
        return featureMetaRepository.findByEnvironmentIdAndStatusOrderByIdAsc(environment.id(), FeatureStatus.PENDING_LOAD.getCode()).stream()
                .filter(FeatureOnboardingService::eligible)
                .filter(f -> f.getJobId() != null && (!"LIFETIME".equals(f.getWindowType()) || hasVerifiedBaseline(f)))
                .map(this::toMetaResponse)
                .toList();
    }

    private static void requireRevision(Integer expected, BdpFeatureDraftEntity draft) {
        if (expected == null || expected < 1)
            throw new BdpException("DRAFT_REVISION_REQUIRED", "Review the draft and supply expectedRevision", 400);
        if (!expected.equals(draft.getRevision())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("draftId", draft.getDraftId());
            details.put("expectedRevision", expected);
            details.put("currentRevision", draft.getRevision());
            details.put("stage", draft.getStage());
            throw new BdpException("DRAFT_REVISION_CONFLICT",
                    "Draft changed. Review the latest revision before proceeding", 409, details);
        }
    }

    private record Origin(String sessionId,String owner,String status,String draftId) {}

    // Session -> draft, matching dialogue edits and ownership claims. Use a
    // locking scalar read so an entity cached before an archive cannot sign.
    private Origin lockOrigin(String draftId) {
        return jdbc.query("""
                select session_id, owner_key, status, current_draft_id
                  from bdp_feature_ai_session
                 where environment_id=? and session_id=(
                       select session_id from bdp_feature_draft where environment_id=? and draft_id=?)
                 for update
                """, (r,n)->new Origin(r.getString(1),r.getString(2),r.getString(3),r.getString(4)),
                environment.id(),environment.id(),draftId).stream().findFirst().orElse(null);
    }

    private BdpFeatureDraftEntity requireDraftForOwner(String draftId, String requesterOwnerKey, boolean forUpdate) {
        Origin origin=forUpdate ? lockOrigin(draftId) : null;
        var row = forUpdate ? draftRepository.findByIdForUpdate(draftId) : draftRepository.findById(draftId);
        BdpFeatureDraftEntity entity = row
                .orElseThrow(() -> new BdpException("DRAFT_NOT_FOUND", "Feature draft not found: " + draftId, 404));
        environment.check(entity.getEnvironmentId(), "DRAFT", draftId);
        if (VERSION_SNAPSHOT_STAGE.equals(entity.getStage())) {
            throw new BdpException("DRAFT_NOT_FOUND", "Feature draft not found: " + draftId, 404);
        }
        if (entity.getOwnerKey() != null && !entity.getOwnerKey().isBlank()) {
            if (requesterOwnerKey == null || !entity.getOwnerKey().equals(requesterOwnerKey)) {
                throw new BdpException("AI_DRAFT_FORBIDDEN", "You do not have permission to access this draft", 403);
            }
        }
        if (forUpdate && entity.getSessionId()!=null && !"CONFIRMED".equals(entity.getStage())) {
            if (origin==null || !entity.getSessionId().equals(origin.sessionId())
                    || !Objects.equals(entity.getOwnerKey(),origin.owner()))
                throw new BdpException("AI_DRAFT_FORBIDDEN","Draft ownership cannot be verified",403);
            if (!"ACTIVE".equals(origin.status()))
                throw new BdpException("AI_SESSION_ARCHIVED","Archived sessions are read-only",409);
            if (!entity.getDraftId().equals(origin.draftId()))
                throw new BdpException("DRAFT_REVISION_CONFLICT","Review the current draft before confirming",409);
        }
        return entity;
    }

    private FeatureDraftResponse toDraftResponse(BdpFeatureDraftEntity entity, CrossSourceMetadataContext metadata) {
        FeatureDraftResponse resp = new FeatureDraftResponse();
        resp.setDraftId(entity.getDraftId());
        resp.setStage(entity.getStage());
        resp.setRevision(entity.getRevision());
        resp.setEnvironmentId(entity.getEnvironmentId());
        resp.setSinkDatasourceId(entity.getSinkDatasourceId());
        resp.setTemplateDigest(entity.getTemplateDigest());
        resp.setScriptOrigin(entity.getScriptOrigin());
        resp.setDatasourceId(entity.getDatasourceId());
        resp.setJobId(entity.getJobId());
        resp.setLookupDatasourceIds(readList(entity.getLookupDatasourceIdsJson(), new TypeReference<>() {}));
        resp.setCoreLogicSummary(readSummary(entity.getCoreLogicSummaryJson()));
        resp.setGroovyScript(entity.getGroovyScript());
        resp.setPythonScript(entity.getPythonScript());
        resp.setAggregationReview(DraftAggregation.inspect(resp.getCoreLogicSummary(), resp.getGroovyScript(), resp.getPythonScript()));
        var validation = readValidation(entity.getValidationResultJson());
        // Preserve the old response for historical rows, but never treat that default as evidence.
        resp.setValidationResult(validation != null ? validation : ScriptValidationResult.passed());
        if ("DRAFT_REVIEW".equals(resp.getStage()) && "COMPILER_TEMPLATE".equals(resp.getScriptOrigin())
                && resp.getLookupDatasourceIds() != null
                && validation != null && validation.isValid() && validation.getViolations().isEmpty()
                && resp.getPythonScript() != null
                && ScriptDigestHelper.sha256Normalized(resp.getPythonScript()).equals(resp.getTemplateDigest())) {
            boolean verifiedFx = resp.getLookupDatasourceIds().size() == 1
                    && scriptGenerator.matchesFxTemplate(resp.getCoreLogicSummary(), resp.getGroovyScript());
            if (verifiedFx) resp.setFxReviewPolicy("USD_PARITY_MISSING_ZERO_V1");
            if (verifiedFx || resp.getLookupDatasourceIds().isEmpty()) {
                resp.setReviewedUtcBucketMs(scriptGenerator.reviewedBucketMs(resp.getCoreLogicSummary(),
                        resp.getGroovyScript(), resp.getPythonScript(), verifiedFx));
            }
        }
        resp.setMetadataContext(metadata);
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }

    // Pin both inferred and explicit bindings so later regeneration cannot follow a new column order.
    static FeatureDraftRequest snapshotRequest(FeatureDraftRequest src, List<Long> lookupIds, CoreLogicSummary summary) {
        var snapshot = copyRequest(src);
        if (summary != null && summary.getFxQualifier() != null) {
            snapshot.setLookupDatasourceIds(new ArrayList<>(lookupIds));
            snapshot.setFxQualifier(summary.getFxQualifier());
        }
        return snapshot;
    }

    private static FeatureDraftRequest copyRequest(FeatureDraftRequest src) {
        FeatureDraftRequest copy = new FeatureDraftRequest();
        if (src == null) return copy;
        copy.setPrompt(src.getPrompt());
        copy.setFeatureCode(src.getFeatureCode());
        copy.setFeatureName(src.getFeatureName());
        copy.setSinkDatasourceId(src.getSinkDatasourceId());
        copy.setDatasourceId(src.getDatasourceId());
        copy.setJobId(src.getJobId());
        copy.setSourceTable(src.getSourceTable());
        copy.setDimensions(new ArrayList<>(src.getDimensions()));
        copy.setLookupDatasourceIds(new ArrayList<>(src.getLookupDatasourceIds()));
        copy.setFxQualifier(src.getFxQualifier());
        copy.setMetricType(src.getMetricType());
        copy.setWindowType(src.getWindowType());
        copy.setWindowSizeSeconds(src.getWindowSizeSeconds());
        copy.setStorageType(src.getStorageType());
        copy.setTargetTable(src.getTargetTable());
        copy.setAmountField(src.getAmountField());
        copy.setFilterTypeValue(src.getFilterTypeValue());
        return copy;
    }

    private FeatureMetaResponse toMetaResponse(BdpFeatureMetaEntity entity) {
        return toMetaResponse(entity, sinks.resolve(entity.getEnvironmentId(), entity.getSinkDatasourceId(), null, null));
    }

    private FeatureMetaResponse toMetaResponse(BdpFeatureMetaEntity entity, ResolvedStorageSpecDto sink) {
        FeatureMetaResponse resp = new FeatureMetaResponse();
        resp.setId(entity.getId());
        resp.setFeatureCode(entity.getFeatureCode());
        resp.setFeatureName(entity.getFeatureName());
        resp.setVersion(entity.getVersion());
        resp.setEnvironmentId(entity.getEnvironmentId());
        resp.setSinkDatasourceId(entity.getSinkDatasourceId());
        resp.setTemplateDigest(entity.getTemplateDigest());
        resp.setScriptOrigin(entity.getScriptOrigin());
        resp.setDatasourceId(entity.getDatasourceId());
        resp.setJobId(entity.getJobId());
        resp.setSourceTable(entity.getSourceTable());
        resp.setDimensions(readList(entity.getDimensionsJson(), new TypeReference<>() {}));
        resp.setLookupDatasourceIds(readList(entity.getLookupDatasourceIds(), new TypeReference<>() {}));
        resp.setMetricType(entity.getMetricType());
        resp.setWindowType(entity.getWindowType());
        resp.setWindowSizeSeconds(entity.getWindowSizeSeconds());
        resp.setCutoffTs(entity.getCutoffTs());
        resp.setStorageType("HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS");
        resp.setTargetTable(sink.getTableName());
        var summary = readSummary(entity.getCoreLogicSummary());
        if (summary != null) {
            summary.setTargetTable(resp.getTargetTable());
            summary.setTargetStorage(resp.getStorageType());
        }
        resp.setCoreLogicSummary(summary);
        resp.setGroovyScript(entity.getGroovyScript());
        resp.setPythonScript(entity.getPythonScript());
        resp.setLifecycleStage(entity.getLifecycleStage());
        resp.setLateDroppedEvents(entity.getLateDroppedEvents());
        resp.setStatus(entity.getStatus());
        resp.setBackfillStatus(entity.getBackfillStatus());
        boolean valid = !"LIFETIME".equals(entity.getWindowType()) || hasVerifiedBaseline(entity);
        if (valid && hasVerifiedBaseline(entity)) {
            baselines.readValidProof(entity).ifPresent(p -> {
                resp.setBackfillTaskId(p.taskId() != null ? p.taskId() : ("bf-" + p.batchId()));
                resp.setBackfillExecutor(p.executorMode());
            });
        }
        resp.setBaselineValid(valid);
        if (!valid) resp.setBaselineInvalidReason("OFFLINE_CUTOVER_MISMATCH");
        if (entity.getStatus() == 1 && !valid) {
            resp.setStatus(FeatureStatus.PENDING_LOAD.getCode());
            resp.setLifecycleStage("PENDING_LOAD");
            resp.setErrorMessage("OFFLINE_CUTOVER_MISMATCH");
        }
        if (isPreview(entity)) {
            resp.setStatus(FeatureStatus.DISABLED.getCode());
            resp.setLifecycleStage(OfflineBackfillDispatcher.DRY_RUN_COMPLETED);
            resp.setBackfillStatus(OfflineBackfillDispatcher.DRY_RUN_COMPLETED);
        }
        if ("RUNNING".equals(resp.getBackfillStatus())) resp.setBackfillMessage("Offline backfill in progress");
        else if (entity.getBackfillMessage() != null) resp.setBackfillMessage(resp.getBackfillStatus());
        if ("REDEPLOY_REQUIRED".equals(entity.getErrorMessage())) resp.setErrorMessage("REDEPLOY_REQUIRED");
        else if (entity.getErrorMessage() != null)
            resp.setErrorMessage("FAILED".equals(entity.getBackfillStatus()) ? BACKFILL_FAILED : LOAD_FAILED);
        if (entity.getId() != null) {
            List<Long> attempts = entity.getJobId() == null ? List.of() : jdbc.queryForList(
                    "SELECT active_attempt_id FROM bdp_compute_job WHERE id = ? AND environment_id = ?", Long.class,
                    entity.getJobId(), entity.getEnvironmentId());
            List<BdpFeatureLoadAckEntity> acks = attempts.isEmpty() || attempts.get(0) == null ? List.of() : loadAckRepository
                    .findByFeatureIdAndFeatureVersionAndAttemptId(entity.getId(), entity.getVersion(), attempts.get(0));
            if (!acks.isEmpty()) {
                int successCnt = (int) acks.stream()
                        .filter(a -> "SUCCESS".equalsIgnoreCase(a.getAckStatus()))
                        .count();
                int totalSubs = acks.stream()
                        .mapToInt(a -> a.getTotalSubtasks() == null ? 0 : a.getTotalSubtasks())
                        .max()
                        .orElse(0);
                resp.setAckedSubtasks(successCnt);
                resp.setTotalSubtasks(totalSubs);
            }
            List<BdpFeatureVerifyLogEntity> verifyLogs = verifyLogRepository
                    .findByFeatureIdOrderByVerifiedAtDesc(entity.getId());
            verifyLogs = verifyLogs.stream().filter(log -> "CUTOVER_ACCEPTANCE".equals(log.getVerificationMode())
                    && entity.getVersion().equals(log.getFeatureVersion()) && entity.getLoadAttemptId() != null
                    && entity.getLoadAttemptId().equals(log.getAttemptId()) && resp.getStatus() == 1).toList();
            if (!verifyLogs.isEmpty()) {
                resp.setLatestVerifyStatus(verifyLogs.get(0).getVerifyStatus());
                resp.setLatestVerifiedAt(verifyLogs.get(0).getVerifiedAt());
            }
        }
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }

    public void validateRequest(FeatureDraftRequest request) {
        environment.mutation();
        environment.job(environment.id(), request.getJobId());
        validateInputs(request.getDatasourceId(), request.getLookupDatasourceIds());
        sinks.apply(environment.id(), request);
    }

    private void validateInputs(Long source, List<Long> lookups) {
        Long env = environment.id();
        if (source != null) {
            FeatureBindings.require(datasources, env, source, "KAFKA");
            var binding = datasources.getById(env, source).getStorageBinding().get("offlineDatasourceId");
            if (binding != null)
                FeatureBindings.require(datasources, env, OfflineDatasourceResolver.bindingId(binding), "DORIS");
        }
        for (Long id : lookups) FeatureBindings.require(datasources, env, id, "HBASE_LOOKUP");
    }

    private void validateCompiled(FeatureScriptGeneratorService.GeneratedFeatureBundle bundle) {
        validateInputs(bundle.datasourceId(), bundle.lookupDatasourceIds());
        validateDraftDimensions(bundle.datasourceId(), bundle.summary());
        validateOffline(bundle.summary());
    }

    private void validateDraftDimensions(Long datasourceId, CoreLogicSummary summary) {
        if (datasourceId == null || summary == null || summary.getDimensions() == null || summary.getDimensions().isEmpty()) {
            return;
        }
        var current = datasources.getById(environment.id(), datasourceId);
        Set<String> allowed = current.getCandidateDimensions() == null
                ? Set.of() : new LinkedHashSet<>(current.getCandidateDimensions());
        List<String> invalid = summary.getDimensions().stream()
                .filter(d -> d != null && !d.isBlank() && !allowed.contains(d))
                .toList();
        if (!invalid.isEmpty()) {
            throw new BdpException("DIMENSION_INVALIDATED",
                    "Draft dimensions " + invalid + " are no longer in candidateDimensions " + allowed
                            + ". Re-select dimensions and regenerate the draft.", 409);
        }
    }

    // A qualifier in the compiled summary alone may be the pre-selection compiler's first column.
    // Never let a script-only revision turn that guess into an explicit choice.
    private void verifyDraftFx(FeatureDraftRequest request, List<Long> ids, CoreLogicSummary summary) {
        String pinned = request.getFxQualifier();
        List<Long> selected = request.getLookupDatasourceIds();
        if (ids.isEmpty() && selected.isEmpty() && pinned == null && (summary == null ||
                (summary.getFxTable() == null && summary.getOfflineFxTable() == null && summary.getFxQualifier() == null
                        && (summary.getHbaseLookups() == null || summary.getHbaseLookups().isEmpty())))) return;

        boolean legacy = pinned == null || pinned.isBlank();
        if (ids.size() != 1 || summary == null || summary.getFxQualifier() == null ||
                (!ids.equals(selected) && !(legacy && selected.isEmpty()))) throw fxReviewRequired();
        Long env = environment.id();
        Long id = ids.get(0);
        var spec = FeatureBindings.require(datasources, env, id, "HBASE_LOOKUP");
        var current = datasources.getById(env, id);
        var choices = CrossSourceMetadataRetriever.extractQualifiers(current.getSchemaMetadata(),
                spec.getConnectionConfig()).stream().distinct().toList();
        String reviewed = summary.getFxQualifier();
        if (!choices.contains(reviewed) || (legacy ? choices.size() != 1 : !reviewed.equals(pinned))
                || !Objects.equals(spec.getTableName(), summary.getFxTable())) throw fxReviewRequired();

        String mapping = Objects.toString(current.getStorageBinding().get("offlineTable"), "");
        if (mapping.isBlank()) mapping = Objects.toString(current.getSchemaMetadata().get("offlineDorisTable"), null);
        String offline = FeatureBindings.offlineLookup(spec.getTableName(), mapping);
        if (!offline.equals(FeatureBindings.offlineLookup(summary.getFxTable(), summary.getOfflineFxTable())))
            throw fxReviewRequired();
    }

    private static BdpException fxReviewRequired() {
        return new BdpException("FX_REVIEW_REQUIRED", "Select the exchange-rate column and generate a new draft", 409);
    }

    private void validateOffline(CoreLogicSummary summary) {
        if (summary == null) throw new BdpException("DRAFT_CORRUPTED", "Missing compiled definition", 409);
        if (summary.getOfflineDatasourceId() == null) return;
        var spec = FeatureBindings.require(datasources, environment.id(), summary.getOfflineDatasourceId(), "DORIS");
        if (!Objects.equals(spec.getTableName(), summary.getOfflineTable())
                || !Objects.equals(spec.getConnectionConfig().get("database"), summary.getOfflineDatabase()))
            throw new BdpException("OFFLINE_BINDING_CHANGED", "Recompile after offline binding changes", 409);
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new BdpException("FEATURE_SERIALIZATION_FAILED", "Failed to serialize feature metadata", 500);
        }
    }

    private <T> List<T> readList(String json, TypeReference<List<T>> typeRef) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            var values = objectMapper.readValue(json, typeRef);
            if (values == null || values.contains(null)) throw new IllegalArgumentException();
            return values;
        } catch (Exception ex) {
            throw new BdpException("INVALID_FEATURE_BINDING", "Invalid persisted feature bindings", 409);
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

    private FeatureDraftRequest readDraftRequest(String json) {
        if (json == null || json.isBlank()) return new FeatureDraftRequest();
        try {
            return objectMapper.readValue(json, FeatureDraftRequest.class);
        } catch (Exception ex) {
            return new FeatureDraftRequest();
        }
    }

    private ScriptValidationResult readValidation(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, ScriptValidationResult.class);
        } catch (Exception ex) {
            return null;
        }
    }

    @Transactional
    public FeatureDraftResponse createDraft(Long environmentId, FeatureDraftRequest request) {
        return environment.inEnvironment(environmentId, () -> createDraft(request));
    }
    @Transactional(readOnly = true)
    public FeatureDraftResponse getDraft(Long environmentId, String draftId, String owner) {
        return environment.inEnvironment(environmentId, () -> getDraft(draftId, owner));
    }
    @Transactional
    public FeatureDraftResponse reviseDraft(Long environmentId, String draftId, FeatureDraftUpdateRequest request, String owner) {
        return environment.inEnvironment(environmentId, () -> reviseDraft(draftId, request, owner));
    }
    @Transactional
    public FeatureMetaResponse confirmDraft(Long environmentId, String draftId, FeatureConfirmRequest request, String owner) {
        return environment.inEnvironment(environmentId, () -> confirmDraft(draftId, request, owner));
    }
    @Transactional(readOnly = true)
    public List<FeatureMetaResponse> listFeatures(Long environmentId, Integer status) {
        return environment.inEnvironment(environmentId, () -> listFeatures(status));
    }
    @Transactional(readOnly = true)
    public FeatureMetaResponse getFeature(Long environmentId, Long id) {
        return environment.inEnvironment(environmentId, () -> getFeature(id));
    }
    @Transactional(readOnly = true)
    public List<FeatureVersionSnapshotResponse> listFeatureVersions(Long environmentId, Long id) {
        return environment.inEnvironment(environmentId, () -> listFeatureVersions(id));
    }
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public FeatureMetaResponse rollbackFeature(Long environmentId, Long id, FeatureRollbackRequest request) {
        return environment.inEnvironment(environmentId, () -> rollbackFeature(id, request));
    }
}
