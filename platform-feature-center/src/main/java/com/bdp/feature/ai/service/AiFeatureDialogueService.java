package com.bdp.feature.ai.service;

import com.bdp.common.exception.BdpException;
import com.bdp.feature.ai.cli.LocalCliAssistantExecutor;
import com.bdp.feature.ai.cli.LocalProviderPolicy;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.*;
import com.bdp.feature.ai.provider.FeatureLlmProvider;
import com.bdp.feature.ai.provider.FeatureLlmProviderRouter;
import com.bdp.feature.ai.skill.FeatureDevSkillRegistry;
import com.bdp.feature.dto.CrossSourceMetadataContext;
import com.bdp.feature.dto.FeatureDraftRequest;
import com.bdp.feature.dto.FeatureDraftResponse;
import com.bdp.feature.entity.BdpFeatureAiSessionEntity;
import com.bdp.feature.entity.BdpFeatureAiTurnEntity;
import com.bdp.feature.entity.BdpFeatureDraftEntity;
import com.bdp.feature.knowledge.dto.FeatureKnowledgeItem;
import com.bdp.feature.knowledge.service.FeatureKnowledgeService;
import com.bdp.feature.repository.BdpFeatureAiSessionRepository;
import com.bdp.feature.repository.BdpFeatureAiTurnRepository;
import com.bdp.feature.repository.BdpFeatureDraftRepository;
import com.bdp.feature.service.CrossSourceMetadataRetriever;
import com.bdp.feature.service.FeatureOnboardingService;
import com.bdp.feature.service.FeatureScriptGeneratorService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;

/**
 * MySQL-persisted Multi-Turn AI Feature Dialogue orchestrator:
 * - Persists sessions, full turn history, validated structured intents, and draft snapshots in MySQL.
 * - Unlimited durable history (no 60min/12-turn deletion); local LLM prompt context stays bounded to recent N turns.
 * - Server-enforced owner isolation (hashed HttpOnly cookie or opt-in trusted loopback Tailscale header).
 * - Integrates FeatureKnowledgeService for grounded Q&A about confirmed features (status=KNOWLEDGE_ANSWER, draft=null).
 * - Non-destructive "new conversation" / reset (archives old session without deleting turn history).
 * - Never persists or logs secrets, connection strings, raw datasource metadata, or raw transaction rows.
 */
@Service
public class AiFeatureDialogueService {

    private static final Logger LOG = LoggerFactory.getLogger(AiFeatureDialogueService.class);

    private final AiProperties properties;
    private final AiRuntimeConfigService runtimeConfigService;
    private final FeatureDevSkillRegistry skillRegistry;
    private final FeatureLlmProviderRouter providerRouter;
    private final CrossSourceMetadataRetriever metadataRetriever;
    private final StructuredIntentValidator intentValidator;
    private final FeatureScriptGeneratorService scriptGenerator;
    private final FeatureOnboardingService onboardingService;
    private final FeatureKnowledgeService knowledgeService;
    private final BdpFeatureAiSessionRepository sessionRepository;
    private final BdpFeatureAiTurnRepository turnRepository;
    private final BdpFeatureDraftRepository draftRepository;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    private final com.bdp.feature.service.FeatureEnvironmentSupport environment;

    private final com.bdp.feature.service.FeatureSinkResolver sinks;

    private final com.bdp.feature.service.FeatureActorContext actor;

    private final com.bdp.datasource.service.DatasourceService datasources;
    private LocalCliAssistantExecutor cliExecutor;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setCliExecutor(LocalCliAssistantExecutor cliExecutor) {
        this.cliExecutor = cliExecutor;
    }

    public AiFeatureDialogueService(AiProperties properties,
                                    AiRuntimeConfigService runtimeConfigService,
                                    FeatureDevSkillRegistry skillRegistry,
                                    FeatureLlmProviderRouter providerRouter,
                                    CrossSourceMetadataRetriever metadataRetriever,
                                    StructuredIntentValidator intentValidator,
                                    FeatureScriptGeneratorService scriptGenerator,
                                    FeatureOnboardingService onboardingService,
                                    FeatureKnowledgeService knowledgeService,
                                    BdpFeatureAiSessionRepository sessionRepository,
                                    BdpFeatureAiTurnRepository turnRepository,
                                    BdpFeatureDraftRepository draftRepository,
                                    TransactionTemplate transactionTemplate,
                                    ObjectMapper objectMapper,
            com.bdp.feature.service.FeatureEnvironmentSupport environment,
            com.bdp.feature.service.FeatureSinkResolver sinks,
            com.bdp.feature.service.FeatureActorContext actor,
            com.bdp.datasource.service.DatasourceService datasources) {
        this.datasources = datasources;
        this.actor = actor;
        this.sinks = sinks;
        this.environment = environment;
        this.properties = properties;
        this.runtimeConfigService = runtimeConfigService;
        this.skillRegistry = skillRegistry;
        this.providerRouter = providerRouter;
        this.metadataRetriever = metadataRetriever;
        this.intentValidator = intentValidator;
        this.scriptGenerator = scriptGenerator;
        this.onboardingService = onboardingService;
        this.knowledgeService = knowledgeService;
        this.sessionRepository = sessionRepository;
        this.turnRepository = turnRepository;
        this.draftRepository = draftRepository;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    public AiStatusResponse getStatus() {
        FeatureDevSkillRegistry.SkillDefinition skill = skillRegistry.getActiveSkill();
        AiRuntimeConfigService.EffectiveAiConfig effective = runtimeConfigService.resolveEffectiveConfig();
        FeatureLlmProviderRouter.ProbeOutcome probe = providerRouter.probeStatusAndAllUsableModels(effective);
        return buildStatusResponse(skill, probe, effective.configSource(), effective);
    }

    public List<AiDiscoveredModelDto> listDiscoveredModels(String providerId) {
        AiRuntimeConfigService.EffectiveAiConfig effective = runtimeConfigService.resolveEffectiveConfig();
        return providerRouter.listModelsForSnapshot(effective, providerId);
    }

    public AiModelConfigResponse getModelConfig() {
        return runtimeConfigService.getAdminModelConfig(providerRouter.availableProviderIds());
    }

    public AiStatusResponse testModelConfig(AiModelConfigUpdateRequest req) {
        FeatureDevSkillRegistry.SkillDefinition skill = skillRegistry.getActiveSkill();
        AiRuntimeConfigService.EffectiveAiConfig candidate = runtimeConfigService.buildCandidateConfigForTest(req);
        FeatureLlmProviderRouter.ProbeOutcome probe = providerRouter.probeCandidate(candidate, true);
        return buildStatusResponse(skill, probe, "CANDIDATE_TEST", candidate);
    }

    public AiModelConfigResponse updateModelConfig(AiModelConfigUpdateRequest req) {
        if (req != null && Boolean.TRUE.equals(req.getVerifyConnectivity())) {
            AiRuntimeConfigService.EffectiveAiConfig candidate =
                    runtimeConfigService.buildCandidateConfigForVerifiedUpdate(req);
            runtimeConfigService.validateEffectiveEndpointPolicy(candidate);
            if (!"disabled".equals(candidate.provider())) {
                FeatureLlmProviderRouter.ProbeOutcome probe = providerRouter.probeCandidate(candidate, true);
                if (!probe.status().reachable() || !probe.status().modelAvailable()) {
                    throw new BdpException("AI_CONNECTIVITY_CHECK_FAILED", probe.status().message(), 400);
                }
            }
        }
        AiRuntimeConfigService.EffectiveAiConfig saved = runtimeConfigService.prepareValidatedUpdate(req);
        return runtimeConfigService.toMaskedResponse(saved, providerRouter.availableProviderIds());
    }

    public AiModelConfigResponse resetModelConfig(Long expectedOptVersion) {
        return resetModelConfig(expectedOptVersion, null, null);
    }

    public AiModelConfigResponse resetModelConfig(Long expectedOptVersion,
                                                  Long expectedEnvironmentId,
                                                  String expectedEnvironmentCode) {
        return runtimeConfigService.resetToServerDefaults(
                expectedOptVersion, expectedEnvironmentId, expectedEnvironmentCode, providerRouter.availableProviderIds());
    }

    private AiStatusResponse buildStatusResponse(FeatureDevSkillRegistry.SkillDefinition skill,
                                                 FeatureLlmProviderRouter.ProbeOutcome probe,
                                                 String configSource,
                                                 AiRuntimeConfigService.EffectiveAiConfig cfg) {
        FeatureLlmProvider.LlmProviderStatus status = probe.status();
        AiStatusResponse resp = new AiStatusResponse();
        if (cfg != null) {
            resp.setEnvironmentId(cfg.environmentId());
            resp.setModelDestination(providerRouter.destination(cfg).name());
            resp.setEnvironmentCode(cfg.environmentCode());
            resp.setOptVersion(cfg.optVersion());
        }
        resp.setEnabled(status.enabled());
        resp.setReachable(status.reachable());
        resp.setModelAvailable(status.modelAvailable());
        resp.setLocalOnly(status.localOnly());
        resp.setProviderId(status.providerId());
        resp.setAvailableProviders(providerRouter.availableProviderIds());
        boolean cliGateEnabled = properties.getLocalCli() != null && properties.getLocalCli().isEnabled();
        resp.setLocalCliEnabled(cliGateEnabled);
        resp.setCliProviders(cliExecutor != null
                ? cliExecutor.listCliProviders(cfg != null ? cfg::cliModelFor : null)
                : List.of());
        resp.setModelName(status.modelName());
        resp.setEndpointSummary(status.endpointSummary());
        resp.setConfigSource(configSource);
        resp.setInstalledModels(probe.discoveredModels());
        resp.setSkillId(skill.skillId());
        resp.setSkillVersion(skill.qualifiedVersion());
        resp.setSkillChecksum(skill.sha256Checksum());
        resp.setMaxTurnsPerSession(properties.getSession().getMaxTurns());
        resp.setMessage(status.message());
        return resp;
    }

    @Transactional(readOnly = true)
    public List<AiSessionSummary> listSessions(String ownerKey) {
        if (ownerKey == null || ownerKey.isBlank()) {
            return List.of();
        }
        List<BdpFeatureAiSessionEntity> rows = sessionRepository.findByEnvironmentIdAndOwnerKeyOrderByLastMessageAtDesc(environment.id(), ownerKey);
        List<AiSessionSummary> out = new ArrayList<>(rows.size());
        for (BdpFeatureAiSessionEntity s : rows) {
            if (s.getClaimedUserId() != null && !Objects.equals(s.getClaimedUserId(), actor.currentUserId())) continue;
            AiSessionSummary item = new AiSessionSummary();
            item.setSessionId(s.getSessionId());
            item.setTitle(s.getTitle());
            item.setStatus(s.getStatus());
            item.setModelName(s.getModelName());
            item.setSkillVersion(s.getSkillVersion());
            item.setTurnCount(s.getTurnCount() == null ? 0 : s.getTurnCount());
            item.setCurrentDraftId(s.getCurrentDraftId());
            if (s.getCurrentDraftId() != null) {
                draftRepository.findById(s.getCurrentDraftId())
                        .filter(d -> Objects.equals(d.getEnvironmentId(), environment.id()))
                        .ifPresent(d -> item.setCurrentDraftStage(d.getStage()));
            }
            item.setLastMessageAt(s.getLastMessageAt());
            item.setCreatedAt(s.getCreatedAt());
            item.setUpdatedAt(s.getUpdatedAt());
            out.add(item);
        }
        return out;
    }

    @Transactional
    public AiSessionResponse createSession(String ownerKey, AiSessionCreateRequest req) {
        environment.mutation();
        if (req != null) {
            validateReferences(req.getDatasourceId(), req.getJobId(), req.getSinkDatasourceId(), req.getStorageType(), req.getTargetTable());
            if (req.getSinkDatasourceId() != null || (req.getTargetTable() != null && !req.getTargetTable().isBlank())) {
                var sink = sinks.resolve(environment.id(), req.getSinkDatasourceId(), req.getStorageType(), req.getTargetTable());
                req.setSinkDatasourceId(sink.getDatasourceId()); req.setTargetTable(sink.getTableName());
                req.setStorageType("HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS");
            }
        }
        FeatureDevSkillRegistry.SkillDefinition skill = skillRegistry.getActiveSkill();
        FeatureLlmProviderRouter.BoundProvider boundProvider = providerRouter.bindActiveProvider();
        String activeModelName = boundProvider.modelName() == null ? "" : boundProvider.modelName().trim();
        if (!"disabled".equalsIgnoreCase(boundProvider.providerId())
                && !AiRuntimeConfigService.isValidModelIdentifier(activeModelName)) {
            throw new BdpException(
                    "AI_MODEL_INVALID",
                    "Configured AI model identifier exceeds " + AiRuntimeConfigService.MAX_MODEL_NAME_LENGTH
                            + " characters or contains invalid characters.",
                    400
            );
        }
        String persistedSessionModel = activeModelName.isEmpty() ? "disabled" : activeModelName;
        Instant now = Instant.now();
        String sessionId = "ai-" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        String locale = req != null ? req.getLocale() : "zh-TW";

        BdpFeatureAiSessionEntity entity = new BdpFeatureAiSessionEntity();
        entity.setEnvironmentId(environment.id());
        entity.setClaimedUserId(actor.currentUserId());
        entity.setSessionId(sessionId);
        entity.setOwnerKey(ownerKey);
        entity.setTitle(defaultSessionTitle(locale));
        entity.setStatus("ACTIVE");
        entity.setProviderId(boundProvider.providerId());
        entity.setModelName(persistedSessionModel);
        entity.setSkillId(skill.skillId());
        entity.setSkillVersion(skill.qualifiedVersion());
        if (req != null) {
            entity.setDefaultSinkDatasourceId(req.getSinkDatasourceId());
            entity.setDefaultDatasourceId(req.getDatasourceId());
            entity.setDefaultJobId(req.getJobId());
            entity.setDefaultStorageType(req.getStorageType());
            entity.setDefaultTargetTable(req.getTargetTable());
            entity.setDefaultLocale(req.getLocale());
        }
        entity.setTurnCount(0);
        entity.setLastMessageAt(now);
        entity = sessionRepository.save(entity);
        return toSessionResponse(entity, List.of(), ownerKey);
    }

    @Transactional(readOnly = true)
    public AiSessionResponse getSession(String ownerKey, String sessionId) {
        BdpFeatureAiSessionEntity entity = requireOwnedSession(ownerKey, sessionId);
        List<BdpFeatureAiTurnEntity> turns = turnRepository.findBySessionIdOrderByTurnIndexAsc(sessionId);
        return toSessionResponse(entity, turns, ownerKey);
    }

    /**
     * Non-destructive reset / new conversation:
     * Preserves ALL previous turns in MySQL (marks previous session ARCHIVED and cleans up its unconfirmed draft),
     * then creates and returns a fresh ACTIVE session with turnCount = 0.
     */
    @Transactional
    public AiSessionResponse resetSession(String ownerKey, String sessionId) {
        environment.mutation();
        BdpFeatureAiSessionEntity oldSession = requireOwnedSessionForUpdate(ownerKey, sessionId);
        if (oldSession.getCurrentDraftId() != null) {
            onboardingService.discardUnconfirmedDraft(oldSession.getCurrentDraftId());
            oldSession.setCurrentDraftId(null);
        }
        oldSession.setStatus("ARCHIVED");
        sessionRepository.save(oldSession);

        AiSessionCreateRequest freshReq = new AiSessionCreateRequest();
        freshReq.setSinkDatasourceId(oldSession.getDefaultSinkDatasourceId());
        freshReq.setDatasourceId(oldSession.getDefaultDatasourceId());
        freshReq.setJobId(oldSession.getDefaultJobId());
        if (freshReq.getSinkDatasourceId() == null) freshReq.setStorageType(oldSession.getDefaultStorageType());
        freshReq.setLocale(oldSession.getDefaultLocale());
        return createSession(ownerKey, freshReq);
    }

    /**
     * Executes a single turn:
     * 1. Reads session & bounded context in read-only tx.
     * 2. Checks FeatureKnowledgeService for grounded confirmed-feature Q&A (no LLM hallucination, no unwanted draft).
     * 3. Otherwise calls local Ollama OUTSIDE DB locks so concurrent requests never block MySQL connections.
     * 4. Acquires pessimistic row lock on session to persist turn, updated intent, and draft atomically.
     */
    public AiDialogueTurnResponse sendTurn(String ownerKey, String sessionId, AiDialogueTurnRequest req) {
        environment.mutation();
        if (req == null || req.getMessage() == null || req.getMessage().isBlank()) {
            throw new BdpException("AI_EMPTY_MESSAGE", "Dialogue message must not be empty", 400);
        }
        String userMessage = req.getMessage().trim();
        int maxLen = Math.max(100, properties.getSession().getMaxMessageLength());
        if (userMessage.length() > maxLen) {
            throw new BdpException("AI_MESSAGE_TOO_LONG",
                    "Dialogue message exceeds maximum length of " + maxLen + " characters", 400);
        }

        // Phase 1: Read owned session snapshot & bounded recent turns
        record SessionSnapshot(
                BdpFeatureAiSessionEntity session,
                StructuredFeatureIntent currentIntent,
                List<BdpFeatureAiTurnEntity> recentTurns,
                BdpFeatureAiTurnEntity lastInstruction
        ) {}

        SessionSnapshot snap = transactionTemplate.execute(status -> {
            BdpFeatureAiSessionEntity s = requireOwnedSession(ownerKey, sessionId);
            int maxTurnsCfg = properties.getSession().getMaxTurns();
            if (maxTurnsCfg > 0 && s.getTurnCount() >= maxTurnsCfg) {
                throw new BdpException("AI_SESSION_TURN_LIMIT",
                        "Session reached the configured turn limit (" + maxTurnsCfg + "). Please start a new conversation.",
                        400);
            }
            List<BdpFeatureAiTurnEntity> allTurns = turnRepository.findBySessionIdOrderByTurnIndexAsc(sessionId);
            int ctxLimit = Math.max(2, properties.getSession().getContextWindowTurns());
            int start = Math.max(0, allTurns.size() - ctxLimit);
            int instruction = allTurns.size() - 1;
            while (instruction >= 0 && "KNOWLEDGE_ANSWER".equals(allTurns.get(instruction).getStatus())) instruction--;
            return new SessionSnapshot(s, readIntent(s.getCurrentIntentJson()), allTurns.subList(start, allTurns.size()),
                    instruction >= 0 ? allTurns.get(instruction) : null);
        });
        if (snap == null) {
            throw new BdpException("AI_SESSION_NOT_FOUND", "AI dialogue session not found: " + sessionId, 404);
        }

        BdpFeatureAiSessionEntity sessionSnap = snap.session();
        if (!"ACTIVE".equals(sessionSnap.getStatus())) throw new BdpException("AI_SESSION_ARCHIVED", "Archived sessions are read-only", 409);
        final Long expectedSessionOptVersion = sessionSnap.getOptVersion();
        final int expectedTurnCount = sessionSnap.getTurnCount() == null ? 0 : sessionSnap.getTurnCount();
        if (req.getExpectedTurnCount() != null && req.getExpectedTurnCount() != expectedTurnCount) {
            throw new BdpException("AI_SESSION_CONCURRENT_MODIFICATION",
                    "Conversation changed. Read the latest turns before submitting again.", 409);
        }
        Long preferredDsId = req.getDatasourceId() != null ? req.getDatasourceId() : sessionSnap.getDefaultDatasourceId();
        Long preferredJobId = req.getJobId() != null ? req.getJobId() : sessionSnap.getDefaultJobId();
        Long preferredSink = req.getSinkDatasourceId() != null ? req.getSinkDatasourceId() : sessionSnap.getDefaultSinkDatasourceId();
        String requestedStorage = req.getStorageType();
        String requestedTarget = req.getTargetTable();
        var sourceSpec = preferredDsId == null ? null :
                com.bdp.feature.service.FeatureBindings.require(datasources, environment.id(), preferredDsId, "KAFKA");
        environment.job(environment.id(), preferredJobId);
        var preferredSpec = preferredSink != null || (requestedTarget != null && !requestedTarget.isBlank())
                ? sinks.resolve(environment.id(), preferredSink, requestedStorage, requestedTarget) : null;
        boolean sameBindings = Objects.equals(preferredDsId, sessionSnap.getDefaultDatasourceId())
                && Objects.equals(preferredSink, sessionSnap.getDefaultSinkDatasourceId())
                && Objects.equals(preferredJobId, sessionSnap.getDefaultJobId());
        var versions = sourceSpec == null || preferredSpec == null ? null :
                new AiDialogueTurnResponse.ReviewVersions(sourceSpec.getDatasourceVersion(), preferredSpec.getDatasourceVersion());
        String preferredStorage = preferredSpec == null ? requestedStorage : "HBASE_SINK".equals(preferredSpec.getDatasourceType()) ? "HBASE" : "DORIS";
        String preferredTarget = preferredSpec == null ? requestedTarget : preferredSpec.getTableName();
        String effectiveLocale = req.getLocale() != null && !req.getLocale().isBlank()
                ? req.getLocale() : sessionSnap.getDefaultLocale();

        FeatureDevSkillRegistry.SkillDefinition skill = skillRegistry.getActiveSkill();

        // Phase 2: Check grounded Feature Knowledge Base Q&A BEFORE invoking LLM / creating any draft
        long startMs = System.currentTimeMillis();
        Optional<FeatureKnowledgeService.KnowledgeAnswerResult> kbOpt =
                knowledgeService.tryAnswerKnowledgeQuestion(userMessage, effectiveLocale);
        if (kbOpt.isPresent()) {
            AiRuntimeConfigService.EffectiveAiConfig kbConfig = runtimeConfigService.resolveEffectiveConfig();
            long kbLatency = Math.max(1L, System.currentTimeMillis() - startMs);
            FeatureKnowledgeService.KnowledgeAnswerResult kbAnswer = kbOpt.get();
            var answer = persistKnowledgeAnswerTurn(
                    ownerKey, sessionId, expectedSessionOptVersion, expectedTurnCount,
                    userMessage, kbAnswer,
                    "knowledge-base", "knowledge-base", kbConfig.optVersion(), skill, kbLatency, sameBindings);
            if (sameBindings) answer.setReviewVersions(versions);
            return answer;
        }

        // Phase 3: Prepare privacy-safe metadata + compact KB catalog + bounded history,
        // then bind ONE immutable configuration snapshot right at inference dispatch so routing and
        // execution settings can never tear across mixed revisions (concurrent switches apply immediately
        // to any turn that has not yet begun HTTP inference).
        CrossSourceMetadataContext metadata = metadataRetriever.retrieve(userMessage, preferredDsId, List.of());
        StructuredFeatureIntent previous = sameBindings && StructuredIntentValidator.maximumFieldCorrection(userMessage)
                ? continuation(snap.currentIntent(), snap.recentTurns(), metadata, preferredDsId) : null;
        boolean recovered = previous != null && previous != snap.currentIntent();
        var config = runtimeConfigService.resolveEffectiveConfig();
        long inferenceConfigOptVersion = config.optVersion();
        var history = snap.recentTurns();
        var prior = sameBindings && !history.isEmpty() && "READY_FOR_DRAFT".equals(history.get(history.size()-1).getStatus())
                ? snap.currentIntent() : null;
        String locale = AiLocalizedTextBuilder.resolveLocale(effectiveLocale, userMessage);
        String requestText = userMessage;
        if (sameBindings && !history.isEmpty() && UsdWithdrawalRule.isConversionEdit(userMessage)) {
            var last = history.get(history.size()-1);
            if ("NEEDS_CLARIFICATION".equals(last.getStatus())
                    && UsdWithdrawalRule.completeDays(UsdWithdrawalRule.compact(last.getUserMessage())) != null)
                requestText = last.getUserMessage();
        }
        // Only status review and a text-only offer may look past knowledge answers.
        // Compilation and model context retain their existing rules.
        var instruction = snap.lastInstruction();
        var reviewPrior = sameBindings && instruction != null && "READY_FOR_DRAFT".equals(instruction.getStatus())
                ? snap.currentIntent() : null;
        List<String> issues = instruction != null && "NEEDS_CLARIFICATION".equals(instruction.getStatus())
                && UsdWithdrawalRule.PROVIDER.equals(instruction.getProviderId())
                ? readList(instruction.getValidationIssuesJson(), new TypeReference<>() {}) : List.of();
        var statusReview = UsdWithdrawalRule.statusReview(userMessage, locale, metadata, preferredDsId, reviewPrior,
                sameBindings ? issues : UsdWithdrawalRule.withoutStatusScope(issues));
        boolean reviewable = statusReview != null && reviewPrior != null
                && instruction.getDraftId() != null && instruction.getDraftId().equals(sessionSnap.getCurrentDraftId())
                && UsdWithdrawalRule.PROVIDER.equals(instruction.getProviderId())
                && "usd-withdrawal-v1".equals(instruction.getModelName())
                && onlyListAnswersSince(instruction, history, expectedTurnCount);
        boolean offerOriginalText = reviewable
                && UsdWithdrawalRule.canRefill(instruction.getUserMessage(), userMessage, reviewPrior, statusReview);
        var binding = WindowReview.Binding.of(environment.id(), sessionId, expectedTurnCount, skill.qualifiedVersion(),
                preferredDsId, preferredSink, preferredJobId, versions, metadata);
        var nextBinding = WindowReview.Binding.of(environment.id(), sessionId, expectedTurnCount+1, skill.qualifiedVersion(),
                preferredDsId, preferredSink, preferredJobId, versions, metadata);
        var active = sameBindings && req.getExpectedTurnCount()!=null && instruction!=null
                && instruction.getTurnIndex()==expectedTurnCount
                ? WindowReview.restore(objectMapper, readList(instruction.getValidationIssuesJson(), new TypeReference<>() {}), binding)
                : null;
        // A single period edit is not the original wording. Only offer a new description
        // of an adjacent pair of compiler-proven, identically bound requests.
        boolean offerSummary = reviewable && !offerOriginalText && active != null && history.size() >= 2
                && Integer.valueOf(2).equals(active.draftRevision()) && active.binding().rates() != null
                && instruction.getDraftId().equals(history.get(history.size()-2).getDraftId())
                && active.terms().equals(WindowReview.Terms.from(reviewPrior))
                && UsdWithdrawalRule.isDayOnlyEdit(instruction.getUserMessage(), reviewPrior.getWindowValue())
                && canRestate(history.get(history.size()-2), active, reviewPrior, statusReview);
        boolean accepting = WindowReview.accepts(userMessage);
        boolean confirmed = accepting && active!=null && active.offerId()!=null
                && active.offerId().equals(req.getBucketOfferId()) && "NEEDS_CLARIFICATION".equals(instruction.getStatus());
        String compact = UsdWithdrawalRule.compact(userMessage);
        boolean verifiedDraft = active!=null && active.draftRevision()!=null
                && "READY_FOR_DRAFT".equals(instruction.getStatus());
        var edited = active==null ? null : active.terms().edit(compact, verifiedDraft);
        // View-only wording ("單看…，其他不變") is meaningful only for a verified
        // day draft. A retained clarification or sub-day offer is not a draft.
        int revisedDays = CjkDayEdit.days(compact);
        if (edited==null && revisedDays>0 && verifiedDraft && active.terms().window().days()) {
            var base = active.terms();
            edited = new WindowReview.Terms(base.direction(), base.metric(), base.dims(), base.fx(),
                    TradeWindow.read(revisedDays+"天"));
        }
        final var update = edited;
        boolean fromDraft = update!=null && "READY_FOR_DRAFT".equals(instruction.getStatus());
        var terms = confirmed ? active.terms() : update!=null ? update : TradeTermsParser.subDay(compact);
        var proposal = binding!=null && terms!=null && terms.supported() ? terms.proposal(metadata,binding) : null;
        boolean stale = req.getBucketOfferId()!=null && (!confirmed || proposal==null);
        if (stale) throw new BdpException("AI_BUCKET_OFFER_EXPIRED", "Review the latest time range before confirming.", 409);
        var requestedPeriod = TradeWindow.read(UsdWithdrawalRule.compact(requestText));
        // An incomplete edit may not fall back to a model that never saw the previous grouping.
        // For old or out-of-scope turns the marker is only a reason to stop, never authorization.
        boolean nativeHistory = instruction!=null && (TradeIntentCheck.byCurrency(UsdWithdrawalRule.compact(instruction.getUserMessage()))
                || snap.currentIntent()!=null && snap.currentIntent().getDimensions().contains("currency")
                || WindowReview.nativeMarker(instruction.getValidationIssuesJson()));
        boolean unsafeEdit = nativeHistory && proposal==null && WindowReview.dependent(compact)
                && TradeTermsParser.parse(compact)==null;
        boolean restate = sameBindings && issues.contains(TradeWindow.PENDING)
                && requestedPeriod == null && statusReview == null;
        boolean rejectedEdit = proposal == null && (WindowReview.amountEdit(compact) || WindowReview.nativeEdit(compact)
                || BoundAmountEdit.parse(compact)!=null || revisedDays>0);
        var rule = rejectedEdit ? UsdWithdrawalRule.clarify(AiLocalizedTextBuilder.msg(locale,
                "無法核對前稿的金額指標或範圍，未產稿。請確認上一版指標、期間和幣別後再修改。",
                "无法核对前稿的金额指标或范围，未生成草稿。请确认上一版指标、时段和币种后再修改。",
                "直前の金額集計を確認できません。指標、期間、通貨を確認してください。下書きは未作成です。",
                "No draft. Check the preceding amount metric, period and currency before changing the aggregation."))
                : unsafeEdit ? UsdWithdrawalRule.clarify(WindowReview.uncertain(locale))
                : proposal != null ? proposal : (restate || accepting) ? UsdWithdrawalRule.clarify(TradeWindow.restate(locale)) : statusReview == null
                ? UsdWithdrawalRule.parse(requestText, locale, metadata, preferredDsId, prior, req.isRulesOnly()) : null;
        FeatureLlmProvider.LlmChatResult chatResult;
        LlmDialogueOutput parsedOutput;
        if (rule != null || statusReview != null) {
            parsedOutput = rule;
            chatResult = new FeatureLlmProvider.LlmChatResult(UsdWithdrawalRule.PROVIDER, "usd-withdrawal-v1",
                    null, System.currentTimeMillis()-startMs, null, null);
        } else {
            var bound = providerRouter.bindSnapshot(config);
            if (LocalProviderPolicy.isCliProvider(bound.providerId())
                    && (properties.getLocalCli() == null || !properties.getLocalCli().isEnabled())) {
                throw new BdpException("AI_LOCAL_CLI_DISABLED",
                        "Local CLI providers are disabled by machine policy.", 503);
            }
            requireModelConsent(req, sessionId, expectedTurnCount, preferredDsId, preferredSink, preferredJobId,
                    sourceSpec, preferredSpec, metadata, config, bound, providerRouter.destination(config));
            var messages = buildPromptMessages(skill, metadata, knowledgeService.buildCompactPromptCatalog(20),
                    recovered ? previous : sameBindings ? snap.currentIntent() : null,
                    sameBindings ? history : List.of(), userMessage, effectiveLocale, recovered);
            chatResult = bound.chatStructured(messages, skill.responseJsonSchema());
            parsedOutput = intentValidator.parseStrictJson(
                    chatResult.rawJsonContent(), chatResult.providerId(), chatResult.modelName());
            JointDimensionReconciler.reconcile(userMessage, parsedOutput, metadata, preferredDsId);
        }

        // Validate a fully consumed proposal before offering it. Only the separately acknowledged turn
        // can reach the compiler. The original text remains in the transcript, never in a model prompt here.
        String specification = proposal==null ? userMessage : terms.specification();
        var checked = statusReview != null ? statusReview : intentValidator.validate(
                specification, effectiveLocale, parsedOutput, metadata, skill,
                preferredDsId, preferredStorage, preferredTarget,
                preferredSpec != null ? preferredSpec.getDatasourceId() : null,
                req.getSinkDatasourceId() != null && preferredSpec != null,
                previous, rule != null);

        if (proposal!=null && "READY_FOR_DRAFT".equals(checked.status()) && !terms.matches(checked.validatedIntent()))
            throw new BdpException("AI_SCOPE_CHANGED", "Reviewed conditions no longer match the validated intent.", 409);
        boolean offer = proposal!=null && !terms.window().days() && !confirmed && "READY_FOR_DRAFT".equals(checked.status());
        String offerId = offer ? UUID.randomUUID().toString() : null;
        var outcome = offer ? new StructuredIntentValidator.ValidationOutcome("NEEDS_CLARIFICATION",
                terms.question(locale), List.of(terms.question(locale)), List.of(), List.of(), null,null,null) : checked;
        String reply = proposal != null || rule == null || !"READY_FOR_DRAFT".equals(outcome.status())
                ? outcome.assistantReply() : UsdWithdrawalRule.review(locale, outcome.validatedIntent());

        // Phase 4: Atomically persist turn, session state, and compiled draft snapshot in MySQL
        return transactionTemplate.execute(status -> {
            BdpFeatureAiSessionEntity locked = requireOwnedSessionForUpdate(ownerKey, sessionId);
            assertLockedSessionFreshAndWithinTurnLimit(locked, expectedSessionOptVersion, expectedTurnCount);
            // Only the precise revision written by the last compiler turn may be replaced.
            if (fromDraft && (instruction.getDraftId()==null || !instruction.getDraftId().equals(locked.getCurrentDraftId())
                    || draftRepository.findByIdForUpdate(instruction.getDraftId()).filter(d ->
                    Objects.equals(d.getEnvironmentId(),binding.environment()) && ownerKey.equals(d.getOwnerKey())
                    && sessionId.equals(d.getSessionId()) && "DRAFT_REVIEW".equals(d.getStage())
                    && active.draftRevision()!=null && active.draftRevision().equals(d.getRevision())
                    && "COMPILER_TEMPLATE".equals(d.getScriptOrigin())).isEmpty()))
                throw new BdpException("AI_BUCKET_OFFER_EXPIRED","The draft was changed outside this turn.",409);
            int nextTurnIndex = expectedTurnCount + 1;
            Instant now = Instant.now();

            if (nextTurnIndex == 1 || isDefaultTitle(locked.getTitle())) {
                locked.setTitle(deriveSessionTitle(userMessage));
            }
            if (preferredSink != null) locked.setDefaultSinkDatasourceId(preferredSink);
            if (preferredDsId != null) locked.setDefaultDatasourceId(preferredDsId);
            if (preferredJobId != null) locked.setDefaultJobId(preferredJobId);
            if (preferredStorage != null && !preferredStorage.isBlank()) locked.setDefaultStorageType(preferredStorage);
            if (preferredTarget != null && !preferredTarget.isBlank()) locked.setDefaultTargetTable(preferredTarget);
            if (effectiveLocale != null && !effectiveLocale.isBlank()) locked.setDefaultLocale(effectiveLocale);
            locked.setStatus("ACTIVE");
            locked.setProviderId(chatResult.providerId());
            locked.setModelName(chatResult.modelName());
            locked.setSkillId(skill.skillId());
            locked.setSkillVersion(skill.qualifiedVersion());

            // Check the live draft before the rejection discards it, including revisions
            // made elsewhere without sending a conversation turn.
            boolean refill = (offerOriginalText || offerSummary) && draftRepository.findByIdForUpdate(instruction.getDraftId())
                    .filter(d -> Objects.equals(d.getEnvironmentId(), environment.id())
                            && ownerKey.equals(d.getOwnerKey()) && sessionId.equals(d.getSessionId())
                            && "DRAFT_REVIEW".equals(d.getStage()) && Integer.valueOf(offerSummary ? 2 : 1).equals(d.getRevision())
                            && "COMPILER_TEMPLATE".equals(d.getScriptOrigin())
                            && (preferredDsId == null || preferredDsId.equals(d.getDatasourceId()))
                            && Objects.equals(preferredSink, d.getSinkDatasourceId())
                            && Objects.equals(preferredJobId, d.getJobId())).isPresent();
            FeatureDraftResponse draft = null;
            FeatureDraftRequest compiledDraftRequest = null;
            StructuredFeatureIntent intentForResponse = null;

            if ("READY_FOR_DRAFT".equals(outcome.status()) && outcome.validatedIntent() != null) {
                StructuredFeatureIntent validatedIntent = outcome.validatedIntent();
                if (preferredSpec == null)
                    throw new BdpException("SINK_DATASOURCE_REQUIRED", "Select a verified sink before compiling", 400);
                var sink = preferredSpec;
                validatedIntent.setSinkDatasourceId(sink.getDatasourceId());
                validatedIntent.setStorageType("HBASE_SINK".equals(sink.getDatasourceType()) ? "HBASE" : "DORIS");
                validatedIntent.setTargetTable(sink.getTableName());
                FeatureScriptGeneratorService.AiTraceabilityMeta trace = new FeatureScriptGeneratorService.AiTraceabilityMeta(
                        chatResult.providerId(),
                        chatResult.modelName(),
                        skill.qualifiedVersion(),
                        locked.getSessionId(),
                        nextTurnIndex
                );
                FeatureScriptGeneratorService.GeneratedFeatureBundle bundle =
                        scriptGenerator.compileFromStructuredIntent(
                                validatedIntent, metadata, outcome.resolvedKafka(), outcome.resolvedLookup(), trace);

                compiledDraftRequest = buildCompiledDraftRequest(
                        specification, validatedIntent, bundle, preferredJobId);

                draft = onboardingService.registerCompiledDraft(
                        locked.getCurrentDraftId(), ownerKey, locked.getSessionId(), compiledDraftRequest, bundle, metadata);

                locked.setCurrentIntentJson(writeCompactJson(validatedIntent));
                locked.setCurrentDraftId(draft.getDraftId());
                intentForResponse = validatedIntent;
            } else {
                // A rejected revision must not seed a future model prompt with superseded conditions.
                locked.setCurrentIntentJson(null);
                // Invalidate and discard any stale unconfirmed draft on CLARIFY / REJECT
                if (locked.getCurrentDraftId() != null) {
                    onboardingService.discardUnconfirmedDraft(locked.getCurrentDraftId());
                    locked.setCurrentDraftId(null);
                }
            }

            BdpFeatureAiTurnEntity turnEntity = new BdpFeatureAiTurnEntity();
            turnEntity.setSessionId(locked.getSessionId());
            turnEntity.setTurnIndex(nextTurnIndex);
            turnEntity.setUserMessage(userMessage);
            turnEntity.setStatus(outcome.status());
            turnEntity.setAssistantReply(reply);
            turnEntity.setClarificationQuestionsJson(writeCompactJson(outcome.clarificationQuestions()));
            turnEntity.setUnsupportedConstraintsJson(writeCompactJson(outcome.unsupportedConstraints()));
            var diagnostics = new ArrayList<>(outcome.validationIssues());
            if (statusReview == null && rule != null && "NEEDS_CLARIFICATION".equals(outcome.status())
                    && (restate || requestedPeriod != null && !requestedPeriod.days())) {
                diagnostics.add(TradeWindow.PENDING);
            }
            var retained = offer ? terms : WindowReview.Terms.from(intentForResponse);
            if (retained==null && "NEEDS_CLARIFICATION".equals(outcome.status())) {
                // Never restore an intent from provider prose. Only a fully consumed human request
                // can seed a later revision, and it must pass the current validator again.
                var explicit = TradeTermsParser.parse(compact);
                if (explicit!=null && explicit.supported() && (explicit.dims().contains("currency")
                        || explicit.fx() && explicit.window().days()
                        && explicit.dims().equals(DailyTradeRule.explicitDimensions(compact))))
                    retained = explicit;
                if (unsafeEdit || TradeIntentCheck.byCurrency(compact) || nativeHistory && update!=null)
                    diagnostics.add(WindowReview.NATIVE_PENDING);
            }
            if (retained!=null && nextBinding!=null) {
                diagnostics.add(WindowReview.PREFIX + writeCompactJson(new WindowReview(nextBinding, retained, offerId, draft==null?null:draft.getRevision())));
            }
            turnEntity.setValidationIssuesJson(writeCompactJson(diagnostics));
            turnEntity.setStructuredIntentJson(intentForResponse != null ? writeCompactJson(intentForResponse) : null);
            turnEntity.setDraftId(draft != null ? draft.getDraftId() : null);
            turnEntity.setProviderId(chatResult.providerId());
            turnEntity.setModelName(chatResult.modelName());
            turnEntity.setConfigOptVersion(inferenceConfigOptVersion);
            turnEntity.setSkillVersion(skill.qualifiedVersion());
            turnEntity.setLatencyMs(chatResult.latencyMs());
            turnEntity.setCreatedAt(now);
            turnRepository.save(turnEntity);

            locked.setTurnCount(nextTurnIndex);
            locked.setLastMessageAt(now);
            sessionRepository.save(locked);

            LOG.info("AI dialogue turn persisted: sessionId={}, turn={}, status={}, provider={}, model={}, skill={}, latencyMs={}",
                    locked.getSessionId(), nextTurnIndex, outcome.status(), chatResult.providerId(),
                    chatResult.modelName(), skill.qualifiedVersion(), chatResult.latencyMs());

            AiDialogueTurnResponse resp = new AiDialogueTurnResponse();
            resp.setSessionId(locked.getSessionId());
            resp.setTurnIndex(nextTurnIndex);
            resp.setMaxTurns(properties.getSession().getMaxTurns());
            resp.setStatus(outcome.status());
            resp.setAssistantReply(reply);
            resp.setClarificationQuestions(new ArrayList<>(outcome.clarificationQuestions()));
            resp.setUnsupportedConstraints(new ArrayList<>(outcome.unsupportedConstraints()));
            resp.setValidationIssues(new ArrayList<>(outcome.validationIssues()));
            resp.setBucketOfferId(offerId);
            if (refill && offerOriginalText) resp.setRestorableTurnIndex(instruction.getTurnIndex());
            if (refill && offerSummary) resp.setRestateTurnIndex(instruction.getTurnIndex());
            if (UsdWithdrawalRule.PROVIDER.equals(chatResult.providerId())) resp.setReviewVersions(versions);
            resp.setReferencedKnowledge(List.of());
            resp.setStructuredIntent(intentForResponse);
            resp.setCompiledDraftRequest(compiledDraftRequest);
            resp.setDraft(draft);
            resp.setProviderId(chatResult.providerId());
            resp.setModelName(chatResult.modelName());
            resp.setConfigOptVersion(inferenceConfigOptVersion);
            resp.setSkillId(skill.skillId());
            resp.setSkillVersion(skill.qualifiedVersion());
            resp.setSkillChecksum(skill.sha256Checksum());
            resp.setLatencyMs(chatResult.latencyMs());
            resp.setCreatedAt(now);
            return resp;
        });
    }

    private boolean canRestate(BdpFeatureAiTurnEntity base, WindowReview active,
                               StructuredFeatureIntent prior, StructuredIntentValidator.ValidationOutcome outcome) {
        var b = active.binding();
        if (base.getTurnIndex() != b.turn()-1 || !"READY_FOR_DRAFT".equals(base.getStatus())
                || !UsdWithdrawalRule.PROVIDER.equals(base.getProviderId()) || base.getDraftId()==null
                || !"usd-withdrawal-v1".equals(base.getModelName())
                || !UsdWithdrawalRule.sameMetric(prior) || !prior.isUseFxConversion()
                || !"USD".equals(prior.getTargetCurrency())
                || !outcome.validationIssues().equals(List.of("USD_WITHDRAWAL_SUCCESS_PENDING:"+prior.getWindowValue())))
            return false;
        var days = UsdWithdrawalRule.completeDays(UsdWithdrawalRule.compact(base.getUserMessage()));
        if (days==null || days.equals(prior.getWindowValue())) return false;
        var previous = new WindowReview.Binding(b.environment(), b.session(), base.getTurnIndex(), b.skill(),
                b.source(), b.sink(), b.job(), b.versions(), b.rates(), b.rateRevision());
        var proof = WindowReview.restore(objectMapper, readList(base.getValidationIssuesJson(), new TypeReference<>() {}), previous);
        return proof!=null && Integer.valueOf(1).equals(proof.draftRevision()) && proof.terms().fx()
                && proof.terms().dims().equals(List.of("user_id")) && "WITHDRAW".equals(proof.terms().direction())
                && "MAX".equals(proof.terms().metric()) && proof.terms().window().days()
                && proof.terms().window().seconds()==days*86400L;
    }

    private static boolean onlyListAnswersSince(BdpFeatureAiTurnEntity original,
                                                List<BdpFeatureAiTurnEntity> recent, int count) {
        int index = original.getTurnIndex();
        for (var turn : recent) {
            if (turn.getTurnIndex() <= original.getTurnIndex()) continue;
            if (turn.getTurnIndex() != ++index || !"KNOWLEDGE_ANSWER".equals(turn.getStatus())
                    || !"knowledge-base".equals(turn.getProviderId()) || !"knowledge-base".equals(turn.getModelName())
                    || turn.getDraftId() != null || turn.getStructuredIntentJson() == null
                    || !turn.getStructuredIntentJson().equals(original.getStructuredIntentJson())
                    || !UsdWithdrawalRule.listQuestion(turn.getUserMessage())) return false;
        }
        return index == count;
    }

    private AiDialogueTurnResponse persistKnowledgeAnswerTurn(String ownerKey,
                                                              String sessionId,
                                                              Long expectedSessionOptVersion,
                                                              int expectedTurnCount,
                                                              String userMessage,
                                                              FeatureKnowledgeService.KnowledgeAnswerResult kbAnswer,
                                                              String providerId,
                                                              String modelName,
                                                              Long configOptVersion,
                                                              FeatureDevSkillRegistry.SkillDefinition skill,
                                                              long latencyMs, boolean sameBindings) {
        return transactionTemplate.execute(status -> {
            BdpFeatureAiSessionEntity locked = requireOwnedSessionForUpdate(ownerKey, sessionId);
            assertLockedSessionFreshAndWithinTurnLimit(locked, expectedSessionOptVersion, expectedTurnCount);
            int nextTurnIndex = expectedTurnCount + 1;
            Instant now = Instant.now();

            if (nextTurnIndex == 1 || isDefaultTitle(locked.getTitle())) {
                locked.setTitle(deriveSessionTitle(userMessage));
            }
            locked.setStatus("ACTIVE");

            // Knowledge query never creates a draft and clears any stale unconfirmed draft in UI response
            BdpFeatureAiTurnEntity turnEntity = new BdpFeatureAiTurnEntity();
            turnEntity.setSessionId(locked.getSessionId());
            turnEntity.setTurnIndex(nextTurnIndex);
            turnEntity.setUserMessage(userMessage);
            turnEntity.setStatus("KNOWLEDGE_ANSWER");
            turnEntity.setAssistantReply(kbAnswer.answerText());
            turnEntity.setClarificationQuestionsJson("[]");
            turnEntity.setUnsupportedConstraintsJson("[]");
            turnEntity.setValidationIssuesJson("[]");
            turnEntity.setStructuredIntentJson(sameBindings ? locked.getCurrentIntentJson() : null);
            turnEntity.setDraftId(null);
            turnEntity.setProviderId(providerId);
            turnEntity.setModelName(modelName);
            turnEntity.setConfigOptVersion(configOptVersion);
            turnEntity.setSkillVersion(skill.qualifiedVersion());
            turnEntity.setLatencyMs(latencyMs);
            turnEntity.setCreatedAt(now);
            turnRepository.save(turnEntity);

            locked.setTurnCount(nextTurnIndex);
            locked.setLastMessageAt(now);
            sessionRepository.save(locked);

            AiDialogueTurnResponse resp = new AiDialogueTurnResponse();
            resp.setSessionId(locked.getSessionId());
            resp.setTurnIndex(nextTurnIndex);
            resp.setMaxTurns(properties.getSession().getMaxTurns());
            resp.setStatus("KNOWLEDGE_ANSWER");
            resp.setAssistantReply(kbAnswer.answerText());
            resp.setClarificationQuestions(List.of());
            resp.setUnsupportedConstraints(List.of());
            resp.setValidationIssues(List.of());
            resp.setReferencedKnowledge(new ArrayList<>(kbAnswer.matchedItems()));
            resp.setStructuredIntent(readIntent(locked.getCurrentIntentJson()));
            resp.setCompiledDraftRequest(null);
            resp.setDraft(null);
            resp.setProviderId(providerId);
            resp.setModelName(modelName);
            resp.setConfigOptVersion(configOptVersion);
            resp.setSkillId(skill.skillId());
            resp.setSkillVersion(skill.qualifiedVersion());
            resp.setSkillChecksum(skill.sha256Checksum());
            resp.setLatencyMs(latencyMs);
            resp.setCreatedAt(now);
            return resp;
        });
    }

    /** Recover only an unambiguous time and withdrawal filter from a legacy sink-only clarification. */
    private StructuredFeatureIntent continuation(StructuredFeatureIntent prior, List<BdpFeatureAiTurnEntity> turns,
                                                  CrossSourceMetadataContext metadata, Long sourceId) {
        if (turns.isEmpty()) return null;
        var last = turns.get(turns.size() - 1);
        if ("READY_FOR_DRAFT".equals(last.getStatus())) return prior;
        if (sourceId == null) return null;
        // Older sessions may contain repeated field corrections but no structured intent.
        // Stop at the first different failure, unrelated request or missing context.
        for (int index = turns.size() - 1; index >= 0; index--) {
            last = turns.get(index);
            if (!"NEEDS_CLARIFICATION".equals(last.getStatus()) ||
                    !"[\"Model targetTable does not match the selected sink\"]".equals(last.getValidationIssuesJson())) return null;
            if (!StructuredIntentValidator.maximumFieldCorrection(last.getUserMessage())) break;
        }
        var source = metadata.getKafkaSources().stream().filter(k -> sourceId.equals(k.getDatasourceId())).findFirst();
        if (source.isEmpty()) return null;
        if (UsdWithdrawalRule.splitNumber(last.getUserMessage())) return null;
        String text = last.getUserMessage().replaceAll("\\s+", "").replaceFirst("[。！!]$", "")
                .replace("三天", "3天").replace("七天", "7天");
        var period = java.util.regex.Pattern.compile(
                "(?:我需要|我想|請|请)?(?:計算|计算|統計|统计)?(?:最近|近|過去|过去)([1-9][0-9]{0,2})天"
                + "(?:按|每位|每個|每个)?用[戶户](?:計算|计算|統計|统计)?出金的?最大金[額额]").matcher(text);
        if (!period.matches()) return null;
        var scope = new StructuredFeatureIntent();
        scope.setSourceDatasourceCode(source.get().getDatasourceCode());
        scope.setSourceTable(StructuredIntentValidator.resolveTableName(source.get()));
        scope.setWindowType("ROLLING");
        scope.setWindowUnit("DAY");
        scope.setWindowValue(Integer.valueOf(period.group(1)));
        if (scope.getWindowValue() > 365) return null;
        scope.setWindowSizeSeconds(scope.getWindowValue() * 86400L);
        scope.setDimensions(List.of("user_id"));
        scope.setMetricType("MAX");
        scope.setAmountField("amount");
        scope.setFilterBizType("WITHDRAW");
        return scope;
    }

    private static void requireModelConsent(AiDialogueTurnRequest request, String session, int turns,
                                            Long source, Long sink, Long job,
                                            com.bdp.common.dto.flink.ResolvedStorageSpecDto sourceSpec,
                                            com.bdp.common.dto.flink.ResolvedStorageSpecDto sinkSpec,
                                            CrossSourceMetadataContext metadata,
                                            AiRuntimeConfigService.EffectiveAiConfig config,
                                            FeatureLlmProviderRouter.BoundProvider bound,
                                            FeatureLlmProviderRouter.Destination destination) {
        if (request.isRulesOnly())
            throw new BdpException("AI_RULE_ONLY", "Model inference is disabled for this turn.", 412);
        var consent = request.getModelConsent();
        if (consent == null && (destination == FeatureLlmProviderRouter.Destination.DISABLED ||
                destination == FeatureLlmProviderRouter.Destination.LOOPBACK ||
                destination == FeatureLlmProviderRouter.Destination.LOCAL_ONLY)) return;
        if (consent == null || !consent.confirmed())
            throw new BdpException("AI_MODEL_CONFIRMATION_REQUIRED", "Confirm this model request before inference.", 412);
        if (config.environmentId() == null || !config.environmentId().equals(consent.environmentId()) ||
                !Objects.equals(config.optVersion(), consent.optVersion()) ||
                !Objects.equals(bound.providerId(), consent.providerId()) ||
                !Objects.equals(bound.modelName(), consent.modelName()) ||
                !destination.name().equals(consent.destination()) || !session.equals(consent.sessionId()) ||
                !Objects.equals(turns, consent.turnCount()) || !Objects.equals(turns, request.getExpectedTurnCount()) ||
                !Objects.equals(source, consent.datasourceId()) || !Objects.equals(sink, consent.sinkDatasourceId()) ||
                !Objects.equals(job, consent.jobId())) {
            throw new BdpException("AI_MODEL_ROUTE_CHANGED", "Model or conversation changed. Review again.", 412);
        }
        if (consent.datasourceVersion() != null) {
            if (sourceSpec == null || !Objects.equals(sourceSpec.getDatasourceVersion(), consent.datasourceVersion())) {
                throw new BdpException("AI_MODEL_ROUTE_CHANGED",
                        "Source datasource schema or version changed. Re-verify source dimensions and confirm consent again.", 412);
            }
        }
        if (consent.sinkDatasourceVersion() != null) {
            if (sinkSpec == null || !Objects.equals(sinkSpec.getDatasourceVersion(), consent.sinkDatasourceVersion())) {
                throw new BdpException("AI_MODEL_ROUTE_CHANGED",
                        "Sink datasource schema or version changed. Re-verify target output and confirm consent again.", 412);
            }
        }
        if (consent.lookupDatasourceId() != null || consent.lookupDatasourceVersion() != null) {
            List<CrossSourceMetadataContext.HBaseLookupSchema> lookups =
                    metadata != null && metadata.getHbaseLookups() != null ? metadata.getHbaseLookups() : List.of();
            CrossSourceMetadataContext.HBaseLookupSchema matchedLookup = null;
            if (consent.lookupDatasourceId() != null) {
                matchedLookup = lookups.stream()
                        .filter(h -> consent.lookupDatasourceId().equals(h.getDatasourceId()))
                        .findFirst()
                        .orElse(null);
            } else if (lookups.size() == 1) {
                matchedLookup = lookups.get(0);
            }
            if (matchedLookup == null
                    || (consent.lookupDatasourceVersion() != null
                    && matchedLookup.getVersion() != consent.lookupDatasourceVersion())) {
                throw new BdpException("AI_MODEL_ROUTE_CHANGED",
                        "Lookup datasource or FX schema changed. Re-verify lookup qualifiers and confirm consent again.", 412);
            }
        }
    }

    private List<FeatureLlmProvider.LlmMessage> buildPromptMessages(FeatureDevSkillRegistry.SkillDefinition skill,
                                                                    CrossSourceMetadataContext metadata,
                                                                    List<Map<String, Object>> kbCatalog,
                                                                    StructuredFeatureIntent currentIntent,
                                                                    List<BdpFeatureAiTurnEntity> recentTurns,
                                                                    String currentUserMessage,
                                                                    String locale, boolean recovered) {
        List<FeatureLlmProvider.LlmMessage> messages = new ArrayList<>();

        StringBuilder sys = new StringBuilder();
        sys.append(skill.systemPrompt()).append("\n\n");
        sys.append("【核准元數據白名單（僅可使用下列資產與欄位，嚴禁臆造）】\n");
        sys.append(serializeApprovedMetadata(metadata)).append("\n\n");
        if (kbCatalog != null && !kbCatalog.isEmpty()) {
            sys.append("【已確認特徵知識庫摘要（僅供參考既有編碼與名稱，禁止臆造未列出的特徵）】\n");
            sys.append(writeCompactJson(kbCatalog)).append("\n\n");
        }
        if (recovered) {
            sys.append("【欄位補充】先前僅因結果表不符未生成草稿。本輪已明確指定按 user_id 統計最近")
                    .append(currentIntent.getWindowValue())
                    .append("天出金最大金額 MAX(amount)，保留 WITHDRAW 及 ROLLING DAY。")
                    .append("用戶沒有提出換匯，請勿自行加入換匯或要求選擇匯率。只輸出業務意圖。\n");
        }
        if (currentIntent != null) {
            sys.append("【目前會話已確認意圖（currentIntent，本輪增量修訂請以此為基準保留未變更欄位）】\n");
            var businessIntent = objectMapper.convertValue(currentIntent, new TypeReference<Map<String, Object>>() {});
            businessIntent.keySet().removeAll(Set.of("sinkDatasourceId", "storageType", "targetTable"));
            sys.append(writeCompactJson(businessIntent)).append("\n\n");
        } else {
            sys.append("【目前會話已確認意圖】：尚無（本輪為首次需求輸入）。\n\n");
        }
        if (locale != null && !locale.isBlank()) {
            sys.append("【介面語系提示】：").append(locale.trim()).append("（assistantReply 請以簡短純文字自然回覆）。\n");
        }
        messages.add(new FeatureLlmProvider.LlmMessage("system", sys.toString()));

        for (BdpFeatureAiTurnEntity t : recentTurns) {
            messages.add(new FeatureLlmProvider.LlmMessage("user", t.getUserMessage()));
            String conciseAssistant = "[status=" + t.getStatus() + "] " + t.getAssistantReply();
            messages.add(new FeatureLlmProvider.LlmMessage("assistant", conciseAssistant));
        }

        messages.add(new FeatureLlmProvider.LlmMessage("user", currentUserMessage));
        return messages;
    }

    private String serializeApprovedMetadata(CrossSourceMetadataContext metadata) {
        Map<String, Object> safeMeta = new LinkedHashMap<>();
        List<Map<String, Object>> kafkaList = new ArrayList<>();
        for (CrossSourceMetadataContext.KafkaSourceSchema k : metadata.getKafkaSources()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("datasourceCode", k.getDatasourceCode());
            item.put("tableName", StructuredIntentValidator.resolveTableName(k));
            item.put("candidateDimensions", k.getCandidateDimensions());
            item.put("approvedFields", StructuredIntentValidator.extractApprovedFieldNames(k));
            kafkaList.add(item);
        }
        safeMeta.put("kafkaSources", kafkaList);

        List<Map<String, Object>> lookupList = new ArrayList<>();
        for (CrossSourceMetadataContext.HBaseLookupSchema h : metadata.getHbaseLookups()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("datasourceCode", h.getDatasourceCode());
            item.put("tableName", h.getTableName());
            item.put("rowKeyRule", h.getRowKeyRule());
            item.put("columnFamily", h.getColumnFamily());
            item.put("qualifiers", h.getQualifiers());
            lookupList.add(item);
        }
        safeMeta.put("hbaseLookups", lookupList);

        List<Map<String, Object>> dorisList = new ArrayList<>();
        for (CrossSourceMetadataContext.DorisTableSchema d : metadata.getDorisSources()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("datasourceCode", d.getDatasourceCode());
            item.put("database", d.getDatabase());
            item.put("tableName", d.getTableName());
            dorisList.add(item);
        }
        safeMeta.put("dorisSources", dorisList);
        // Physical routing is resolved only on the server.
        return writeCompactJson(safeMeta);
    }

    private FeatureDraftRequest buildCompiledDraftRequest(String userMessage,
                                                          StructuredFeatureIntent intent,
                                                          FeatureScriptGeneratorService.GeneratedFeatureBundle bundle,
                                                          Long jobId) {
        FeatureDraftRequest req = new FeatureDraftRequest();
        req.setPrompt(userMessage);
        req.setFeatureCode(bundle.summary().getFeatureCode());
        req.setFeatureName(bundle.summary().getFeatureName());
        req.setDatasourceId(bundle.datasourceId());
        req.setJobId(jobId);
        req.setSinkDatasourceId(intent.getSinkDatasourceId());
        req.setSourceTable(intent.getSourceTable());
        req.setDimensions(new ArrayList<>(intent.getDimensions()));
        req.setLookupDatasourceIds(new ArrayList<>(bundle.lookupDatasourceIds()));
        req.setFxQualifier(bundle.summary().getFxQualifier());
        req.setMetricType(intent.getMetricType());
        req.setWindowType(intent.getWindowType());
        req.setWindowSizeSeconds(bundle.windowSizeSeconds() > 0 ? bundle.windowSizeSeconds() : null);
        req.setStorageType(intent.getStorageType());
        req.setTargetTable(intent.getTargetTable());
        req.setAmountField(intent.getAmountField());
        req.setFilterTypeValue(intent.getFilterBizType() == null || intent.getFilterBizType().isBlank()
                ? null : intent.getFilterBizType());
        return req;
    }

    private void assertLockedSessionFreshAndWithinTurnLimit(BdpFeatureAiSessionEntity locked,
                                                            Long expectedSessionOptVersion,
                                                            int expectedTurnCount) {
        if (!"ACTIVE".equals(locked.getStatus())) {
            throw new BdpException("AI_SESSION_ARCHIVED", "Archived sessions are read-only", 409);
        }
        int lockedTurns = locked.getTurnCount() == null ? 0 : locked.getTurnCount();
        if (!Objects.equals(locked.getOptVersion(), expectedSessionOptVersion) || lockedTurns != expectedTurnCount) {
            throw new BdpException(
                    "AI_SESSION_CONCURRENT_MODIFICATION",
                    "Dialogue session was modified concurrently while inference was running (expected optVersion="
                            + expectedSessionOptVersion + ", actual=" + locked.getOptVersion() + "). Please retry.",
                    409
            );
        }
        int maxTurnsCfg = properties.getSession().getMaxTurns();
        if (maxTurnsCfg > 0 && lockedTurns >= maxTurnsCfg) {
            throw new BdpException(
                    "AI_SESSION_TURN_LIMIT",
                    "Session reached the configured turn limit (" + maxTurnsCfg + "). Please start a new conversation.",
                    400
            );
        }
    }

    private BdpFeatureAiSessionEntity requireOwnedSession(String ownerKey, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BdpException("AI_SESSION_NOT_FOUND", "Session ID is required", 404);
        }
        BdpFeatureAiSessionEntity entity = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new BdpException("AI_SESSION_NOT_FOUND",
                        "AI dialogue session not found: " + sessionId, 404));
        environment.check(entity.getEnvironmentId(), "AI_SESSION", sessionId);
        if (entity.getClaimedUserId() != null && !Objects.equals(entity.getClaimedUserId(), actor.currentUserId()))
            throw new BdpException("AI_SESSION_FORBIDDEN", "Session belongs to another user", 403);
        if (ownerKey == null || !entity.getOwnerKey().equals(ownerKey)) {
            throw new BdpException("AI_SESSION_FORBIDDEN", "You do not have permission to access this AI session", 403);
        }
        return entity;
    }

    private BdpFeatureAiSessionEntity requireOwnedSessionForUpdate(String ownerKey, String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BdpException("AI_SESSION_NOT_FOUND", "Session ID is required", 404);
        }
        BdpFeatureAiSessionEntity entity = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BdpException("AI_SESSION_NOT_FOUND",
                        "AI dialogue session not found: " + sessionId, 404));
        environment.check(entity.getEnvironmentId(), "AI_SESSION", sessionId);
        if (entity.getClaimedUserId() != null && !Objects.equals(entity.getClaimedUserId(), actor.currentUserId()))
            throw new BdpException("AI_SESSION_FORBIDDEN", "Session belongs to another user", 403);
        if (ownerKey == null || !entity.getOwnerKey().equals(ownerKey)) {
            throw new BdpException("AI_SESSION_FORBIDDEN", "You do not have permission to access this AI session", 403);
        }
        return entity;
    }

    private AiSessionResponse toSessionResponse(BdpFeatureAiSessionEntity entity,
                                                List<BdpFeatureAiTurnEntity> turnEntities,
                                                String ownerKey) {
        AiSessionResponse resp = new AiSessionResponse();
        resp.setClaimedUserId(entity.getClaimedUserId());
        resp.setEnvironmentId(entity.getEnvironmentId());
        resp.setSinkDatasourceId(entity.getDefaultSinkDatasourceId());
        resp.setSessionId(entity.getSessionId());
        resp.setTitle(entity.getTitle());
        resp.setStatus(entity.getStatus());
        resp.setProviderId(entity.getProviderId());
        resp.setModelName(entity.getModelName());
        resp.setSkillId(entity.getSkillId());
        resp.setSkillVersion(entity.getSkillVersion());
        resp.setTurnCount(entity.getTurnCount() == null ? 0 : entity.getTurnCount());
        resp.setMaxTurns(properties.getSession().getMaxTurns());
        resp.setDefaultDatasourceId(entity.getDefaultDatasourceId());
        resp.setDefaultJobId(entity.getDefaultJobId());
        resp.setDefaultStorageType(entity.getDefaultStorageType());
        resp.setDefaultTargetTable(entity.getDefaultTargetTable());
        resp.setCurrentIntent(readIntent(entity.getCurrentIntentJson()));
        resp.setCurrentDraftId(entity.getCurrentDraftId());
        if (entity.getCurrentDraftId() != null) {
            try {
                FeatureDraftResponse draft = onboardingService.getDraft(entity.getCurrentDraftId(), ownerKey);
                if (!"DISCARDED".equalsIgnoreCase(draft.getStage())) {
                    resp.setCurrentDraft(draft);
                    resp.setTemplateDigest(draft.getTemplateDigest()); resp.setScriptOrigin(draft.getScriptOrigin());
                    resp.setLifecycleStage(draft.getLifecycleStage()); resp.setLateDroppedEvents(draft.getLateDroppedEvents());
                }
            } catch (Exception ignored) {
                resp.setCurrentDraft(null);
            }
        }
        List<AiDialogueTurnRecord> records = new ArrayList<>(turnEntities.size());
        for (BdpFeatureAiTurnEntity t : turnEntities) {
            AiDialogueTurnRecord rec = new AiDialogueTurnRecord();
            rec.setTurnIndex(t.getTurnIndex());
            rec.setUserMessage(t.getUserMessage());
            rec.setStatus(t.getStatus());
            rec.setAssistantReply(t.getAssistantReply());
            rec.setClarificationQuestions(readList(t.getClarificationQuestionsJson(), new TypeReference<>() {}));
            rec.setUnsupportedConstraints(readList(t.getUnsupportedConstraintsJson(), new TypeReference<>() {}));
            List<String> visibleIssues=readList(t.getValidationIssuesJson(), new TypeReference<>() {});
            rec.setValidationIssues(visibleIssues.stream().filter(i -> !i.startsWith(WindowReview.PREFIX)).toList());
            rec.setDraftId(t.getDraftId());
            rec.setProviderId(t.getProviderId());
            rec.setModelName(t.getModelName());
            rec.setConfigOptVersion(t.getConfigOptVersion());
            rec.setSkillVersion(t.getSkillVersion());
            rec.setLatencyMs(t.getLatencyMs() == null ? 0L : t.getLatencyMs());
            rec.setCreatedAt(t.getCreatedAt());
            records.add(rec);
        }
        resp.setTurns(records);
        resp.setLastMessageAt(entity.getLastMessageAt());
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }

    private void validateReferences(Long datasourceId, Long jobId, Long sinkId, String storage, String table) {
        if (datasourceId != null) com.bdp.feature.service.FeatureBindings.require(datasources, environment.id(), datasourceId, "KAFKA");
        environment.job(environment.id(), jobId);
        if (sinkId != null || (table != null && !table.isBlank())) sinks.resolve(environment.id(), sinkId, storage, table);
    }

    @Transactional
    public AiSessionResponse claimLegacySession(Long envId, String sessionId, String legacyOwnerKey, Long userId) {
        return environment.inEnvironment(envId, () -> claimSession(envId, sessionId, legacyOwnerKey, userId));
    }
    private AiSessionResponse claimSession(Long envId, String sessionId, String legacyOwnerKey, Long userId) {
        environment.mutation();
        environment.check(envId, "ENVIRONMENT", envId);
        if (userId == null || !Objects.equals(userId, actor.currentUserId()))
            throw new BdpException("AI_SESSION_FORBIDDEN", "Claim requires the authenticated user", 403);
        var session = sessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new BdpException("AI_SESSION_NOT_FOUND", "Session not found", 404));
        environment.check(envId, session.getEnvironmentId(), "AI_SESSION", sessionId);
        if (legacyOwnerKey == null || !legacyOwnerKey.equals(session.getOwnerKey())
                || (session.getClaimedUserId() != null && !session.getClaimedUserId().equals(userId)))
            throw new BdpException("AI_SESSION_FORBIDDEN", "Legacy ownership proof does not match", 403);
        session.setClaimedUserId(userId);
        session.setOwnerKey("user:" + userId);
        for (var draft : draftRepository.findBySessionIdOrderByUpdatedAtDesc(sessionId)) {
            environment.check(envId, draft.getEnvironmentId(), "DRAFT", draft.getDraftId());
            draft.setOwnerKey(session.getOwnerKey()); draftRepository.save(draft);
        }
        sessionRepository.save(session);
        return toSessionResponse(session, turnRepository.findBySessionIdOrderByTurnIndexAsc(sessionId), session.getOwnerKey());
    }

    @Transactional
    public int archiveUnclaimedLegacySessions(Long envId) {
        return environment.inEnvironment(envId, () -> archiveSessions(envId));
    }
    private int archiveSessions(Long envId) {
        environment.mutation(); environment.check(envId, "ENVIRONMENT", envId);
        if (!actor.isAdmin()) throw new BdpException("FORBIDDEN", "ADMIN role required", 403);
        int count = 0;
        for (var row : sessionRepository.findByEnvironmentIdAndClaimedUserIdIsNull(envId)) {
            var session = sessionRepository.findByIdForUpdate(row.getSessionId()).orElseThrow();
            if (session.getClaimedUserId() == null && !"ARCHIVED".equals(session.getStatus())) {
                session.setStatus("ARCHIVED"); sessionRepository.save(session); count++;
            }
        }
        return count;
    }

    private String defaultSessionTitle(String locale) {
        String loc = AiLocalizedTextBuilder.resolveLocale(locale, null);
        return AiLocalizedTextBuilder.msg(loc, "新特徵對話", "新特征对话", "新しい特徴量対話", "New Feature Dialogue");
    }

    private boolean isDefaultTitle(String title) {
        return title == null || Set.of("新特徵對話", "新特征对话", "新しい特徴量対話", "New Feature Dialogue").contains(title);
    }

    private String deriveSessionTitle(String firstMessage) {
        String clean = AiLocalizedTextBuilder.sanitizePlainText(firstMessage);
        if (clean.isBlank()) return "新特徵對話";
        return clean.length() > 60 ? clean.substring(0, 57) + "..." : clean;
    }

    private StructuredFeatureIntent readIntent(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, StructuredFeatureIntent.class);
        } catch (Exception ex) {
            return null;
        }
    }

    private <T> List<T> readList(String json, TypeReference<List<T>> typeRef) {
        if (json == null || json.isBlank()) return new ArrayList<>();
        try {
            return objectMapper.readValue(json, typeRef);
        } catch (Exception ex) {
            return new ArrayList<>();
        }
    }

    private String writeCompactJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "{}";
        }
    }

    @Transactional
    public AiSessionResponse createSession(Long environmentId, String owner, AiSessionCreateRequest request) {
        return environment.inEnvironment(environmentId, () -> createSession(owner, request));
    }
    @Transactional(readOnly = true)
    public List<AiSessionSummary> listSessions(Long environmentId, String owner) {
        return environment.inEnvironment(environmentId, () -> listSessions(owner));
    }
    @Transactional(readOnly = true)
    public AiSessionResponse getSession(Long environmentId, String owner, String session) {
        return environment.inEnvironment(environmentId, () -> getSession(owner, session));
    }
    @Transactional
    public AiSessionResponse resetSession(Long environmentId, String owner, String session) {
        return environment.inEnvironment(environmentId, () -> resetSession(owner, session));
    }
    public AiDialogueTurnResponse sendTurn(Long environmentId, String owner, String session, AiDialogueTurnRequest request) {
        return environment.inEnvironment(environmentId, () -> sendTurn(owner, session, request));
    }
}
