package com.bdp.feature.ai.service;

import com.bdp.cluster.context.EnvironmentContextHolder;
import com.bdp.cluster.context.EnvironmentContextResolver;
import com.bdp.common.exception.BdpException;
import com.bdp.common.security.SecretCipher;
import com.bdp.feature.ai.cli.LocalCliAssistantExecutor;
import com.bdp.feature.ai.cli.LocalCliBinaryDiscovery;
import com.bdp.feature.ai.cli.LocalProviderPolicy;
import com.bdp.feature.ai.config.AiProperties;
import com.bdp.feature.ai.dto.AiModelConfigResponse;
import com.bdp.feature.ai.dto.AiModelConfigUpdateRequest;
import com.bdp.feature.ai.provider.AiEndpointSecurityPolicy;
import com.bdp.feature.service.FeatureActorContext;
import com.bdp.feature.service.FeatureEnvironmentSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Resolves and persists per-environment AI model configuration overrides in {@code bdp_system_state}
 * ({@code state_key = AI_MODEL_CONFIG::<environmentId>}), layered cleanly on top of server defaults
 * ({@code bdp.ai.*} in {@code .env} / {@code application.yml}).
 *
 * Concurrency & Consistency Invariants:
 * - Uses SQL {@code SELECT ... FOR UPDATE} current-reads on BOTH {@code bdp_environment} and
 *   {@code bdp_system_state} via {@link JdbcTemplate} (never nonlocking JPA snapshot reads), preventing
 *   lost updates under MySQL 8.4/9.x {@code REPEATABLE READ} isolation.
 * - Requires an explicit {@code optVersion} on both {@code PUT} and {@code DELETE} (reset).
 * - Preserves a monotonically increasing {@code optVersion} tombstone across {@code DELETE} (reset to
 *   {@code SERVER_DEFAULT}) so ABA version reuse is impossible.
 * - Enforces {@code <= 64} character model identifiers matching {@code bdp_feature_ai_session.model_name}
 *   and {@code bdp_feature_ai_turn.model_name} ({@code VARCHAR(64)}).
 */
@Service
public class AiRuntimeConfigService {

    public static final String STATE_KEY_PREFIX = "AI_MODEL_CONFIG::";
    public static final String SOURCE_SERVER_DEFAULT = "SERVER_DEFAULT";
    public static final String SOURCE_RUNTIME_OVERRIDE = "RUNTIME_OVERRIDE";
    public static final int MAX_MODEL_NAME_LENGTH = 64;
    public static final Set<String> SUPPORTED_PROVIDERS = Set.of(
            "ollama", "openai-compatible", "disabled",
            LocalProviderPolicy.PROVIDER_AGY,
            LocalProviderPolicy.PROVIDER_CODEX_CLI,
            LocalProviderPolicy.PROVIDER_CLAUDE_CLI);
    public static final Set<String> SUPPORTED_STRUCTURED_MODES = Set.of("json_schema", "json_object");

    public record OllamaSettings(
            String baseUrl,
            String model,
            int timeoutSeconds,
            int connectTimeoutSeconds,
            int numCtx,
            double temperature,
            boolean think,
            List<String> allowedHosts
    ) {}

    public record OpenAiSettings(
            String baseUrl,
            String model,
            String apiKey,
            int timeoutSeconds,
            int connectTimeoutSeconds,
            double temperature,
            int maxTokens,
            String structuredOutputMode,
            boolean allowInsecureHttp,
            List<String> allowedHosts
    ) {}

    public record LocalCliSettings(
            String agyModel,
            String codexModel,
            String claudeModel
    ) {}

    public record EffectiveAiConfig(
            Long environmentId,
            String environmentCode,
            String configSource,
            long optVersion,
            String updatedBy,
            String updatedAt,
            String provider,
            OllamaSettings ollama,
            OpenAiSettings openai,
            LocalCliSettings localCli
    ) {
        public EffectiveAiConfig(
                Long environmentId,
                String environmentCode,
                String configSource,
                long optVersion,
                String updatedBy,
                String updatedAt,
                String provider,
                OllamaSettings ollama,
                OpenAiSettings openai
        ) {
            this(environmentId, environmentCode, configSource, optVersion, updatedBy, updatedAt,
                    provider, ollama, openai, null);
        }

        public String cliModelFor(String providerId) {
            String canonical = LocalProviderPolicy.canonicalProviderId(providerId);
            if (canonical == null || LocalProviderPolicy.PROVIDER_OLLAMA.equals(canonical) || localCli == null) {
                return "";
            }
            String raw = switch (canonical) {
                case LocalProviderPolicy.PROVIDER_AGY -> localCli.agyModel();
                case LocalProviderPolicy.PROVIDER_CODEX_CLI -> localCli.codexModel();
                case LocalProviderPolicy.PROVIDER_CLAUDE_CLI -> localCli.claudeModel();
                default -> "";
            };
            return raw == null ? "" : raw.trim();
        }
    }

    /** Internal JSON structure stored in bdp_system_state.detail_json (secrets encrypted via SecretCipher). */
    public static class PersistedOverridePayload {
        public long optVersion = 1L;
        public boolean reset = false;
        public String provider;
        public String updatedBy;
        public String updatedAt;

        public String ollamaBaseUrl;
        public String ollamaModel;
        public Integer ollamaTimeoutSeconds;
        public Integer ollamaNumCtx;
        public Double ollamaTemperature;
        public Boolean ollamaThink;

        public String openaiBaseUrl;
        public String openaiModel;
        public String openaiApiKeyCiphertext;
        public Boolean openaiKeyCleared;
        public Integer openaiTimeoutSeconds;
        public Double openaiTemperature;
        public Integer openaiMaxTokens;
        public String openaiStructuredOutputMode;

        public String cliAgyModel;
        public String cliCodexModel;
        public String cliClaudeModel;
    }

    private static final int MAX_DEADLOCK_RETRIES = 4;

    private final AiProperties properties;
    private final SecretCipher secretCipher;
    private final FeatureEnvironmentSupport environment;
    private final EnvironmentContextResolver environmentResolver;
    private final FeatureActorContext actor;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate writeTxTemplate;
    private LocalCliAssistantExecutor cliExecutor;

    @Autowired(required = false)
    public void setCliExecutor(LocalCliAssistantExecutor cliExecutor) {
        this.cliExecutor = cliExecutor;
    }

    public AiRuntimeConfigService(AiProperties properties,
                                  SecretCipher secretCipher,
                                  FeatureEnvironmentSupport environment,
                                  EnvironmentContextResolver environmentResolver,
                                  FeatureActorContext actor,
                                  JdbcTemplate jdbc,
                                  ObjectMapper objectMapper) {
        this(properties, secretCipher, environment, environmentResolver, actor, jdbc, objectMapper, null);
    }

    @Autowired
    public AiRuntimeConfigService(AiProperties properties,
                                  SecretCipher secretCipher,
                                  FeatureEnvironmentSupport environment,
                                  EnvironmentContextResolver environmentResolver,
                                  FeatureActorContext actor,
                                  JdbcTemplate jdbc,
                                  ObjectMapper objectMapper,
                                  @Autowired(required = false) PlatformTransactionManager txManager) {
        this.properties = properties;
        this.secretCipher = secretCipher;
        this.environment = environment;
        this.environmentResolver = environmentResolver;
        this.actor = actor;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        if (txManager != null) {
            TransactionTemplate tpl = new TransactionTemplate(txManager);
            tpl.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
            this.writeTxTemplate = tpl;
        } else {
            this.writeTxTemplate = null;
        }
    }

    @Transactional(readOnly = true)
    public EffectiveAiConfig resolveEffectiveConfig() {
        var ctx = resolveCurrentEnvContextOrNull();
        Long envId = ctx == null ? null : ctx.environmentId();
        String envCode = ctx == null ? "default" : ctx.envCode();

        PersistedOverridePayload record = envId == null ? null : readStateRecord(envId, false);
        return buildEffectiveConfig(envId, envCode, record);
    }

    @Transactional(readOnly = true)
    public AiModelConfigResponse getAdminModelConfig(List<String> availableProviders) {
        requireAdmin();
        EffectiveAiConfig effective = resolveEffectiveConfig();
        return toMaskedResponse(effective, availableProviders);
    }

    @Transactional(readOnly = true)
    public EffectiveAiConfig buildCandidateConfigForTest(AiModelConfigUpdateRequest req) {
        return buildCandidateConfigInternal(req, false);
    }

    @Transactional(readOnly = true)
    public EffectiveAiConfig buildCandidateConfigForVerifiedUpdate(AiModelConfigUpdateRequest req) {
        return buildCandidateConfigInternal(req, true);
    }

    private EffectiveAiConfig buildCandidateConfigInternal(AiModelConfigUpdateRequest req,
                                                           boolean enforceExpectedOptVersion) {
        requireAdmin();
        if (req == null) {
            throw new BdpException("AI_CONFIG_INVALID", "Configuration payload is required", 400);
        }
        Long expectedOptVersion = enforceExpectedOptVersion
                ? requireExpectedOptVersion(req.getOptVersion())
                : null;

        var ctx = enforceExpectedOptVersion
                ? resolveRequiredEnvContext()
                : resolveCurrentEnvContextOrNull();
        Long envId = ctx == null ? null : ctx.environmentId();
        String envCode = ctx == null ? "default" : ctx.envCode();

        if (enforceExpectedOptVersion) {
            verifyEnvironmentIdentitySnapshot(envId, envCode, req.getEnvironmentId(), req.getEnvironmentCode());
        }

        PersistedOverridePayload existingRecord = envId == null ? null : readStateRecord(envId, false);
        long currentOptVersion = existingRecord == null ? 0L : existingRecord.optVersion;
        if (expectedOptVersion != null && expectedOptVersion != currentOptVersion) {
            throw conflictException(expectedOptVersion, currentOptVersion);
        }

        EffectiveAiConfig current = buildEffectiveConfig(envId, envCode, existingRecord);
        PersistedOverridePayload activeOverride = (existingRecord != null && !existingRecord.reset)
                ? existingRecord : null;
        // Dry-run candidate test (enforceExpectedOptVersion == false) permits a blank model so admins
        // can probe and discover catalogs from a newly entered endpoint before picking a model!
        PersistedOverridePayload candidatePayload = mergeIntoPayload(
                current, activeOverride, req, enforceExpectedOptVersion);
        candidatePayload.optVersion = current.optVersion();
        return buildEffectiveConfig(envId, envCode, candidatePayload);
    }

    public EffectiveAiConfig prepareValidatedUpdate(AiModelConfigUpdateRequest req) {
        requireAdmin();
        if (req == null) {
            throw new BdpException("AI_CONFIG_INVALID", "Configuration update payload is required", 400);
        }
        long expectedOptVersion = requireExpectedOptVersion(req.getOptVersion());
        var ctx = resolveRequiredEnvContext();

        return executeInWriteTxWithDeadlockRetry(() -> {
            Long envId = ctx.environmentId();
            // 1. Lock environment row FIRST and revalidate environmentId, envCode, and ACTIVE status
            lockAndValidateActiveEnvironment(envId, ctx.envCode(), req.getEnvironmentId(), req.getEnvironmentCode());
            environment.mutation();

            // 2. Atomically ensure primary-key row exists before locking it so InnoDB takes a record lock (no gap-lock deadlock)
            ensureStateRowInitialized(envId);

            // 3. Current locking read on bdp_system_state (bypasses MySQL REPEATABLE READ MVCC snapshot!)
            PersistedOverridePayload existingRecord = readStateRecord(envId, true);
            long currentOptVersion = existingRecord == null ? 0L : existingRecord.optVersion;
            if (expectedOptVersion != currentOptVersion) {
                throw conflictException(expectedOptVersion, currentOptVersion);
            }

            EffectiveAiConfig currentEffective = buildEffectiveConfig(envId, ctx.envCode(), existingRecord);
            PersistedOverridePayload activeOverride = (existingRecord != null && !existingRecord.reset)
                    ? existingRecord : null;
            PersistedOverridePayload nextPayload = mergeIntoPayload(currentEffective, activeOverride, req, true);
            nextPayload.reset = false;
            nextPayload.optVersion = Math.incrementExact(currentOptVersion);
            nextPayload.updatedBy = actor.currentUsername();
            nextPayload.updatedAt = Instant.now().toString();

            EffectiveAiConfig nextEffective = buildEffectiveConfig(envId, ctx.envCode(), nextPayload);
            validateEffectiveEndpointPolicy(nextEffective);

            upsertStateRecord(envId, SOURCE_RUNTIME_OVERRIDE, nextPayload, true);
            return nextEffective;
        });
    }

    public AiModelConfigResponse resetToServerDefaults(Long expectedOptVersionObj, List<String> availableProviders) {
        return resetToServerDefaults(expectedOptVersionObj, null, null, availableProviders);
    }

    public AiModelConfigResponse resetToServerDefaults(Long expectedOptVersionObj,
                                                       Long expectedEnvironmentId,
                                                       String expectedEnvironmentCode,
                                                       List<String> availableProviders) {
        requireAdmin();
        long expectedOptVersion = requireExpectedOptVersion(expectedOptVersionObj);
        var ctx = resolveRequiredEnvContext();

        return executeInWriteTxWithDeadlockRetry(() -> {
            Long envId = ctx.environmentId();
            lockAndValidateActiveEnvironment(envId, ctx.envCode(), expectedEnvironmentId, expectedEnvironmentCode);
            environment.mutation();

            ensureStateRowInitialized(envId);

            PersistedOverridePayload existingRecord = readStateRecord(envId, true);
            long currentOptVersion = existingRecord == null ? 0L : existingRecord.optVersion;
            if (expectedOptVersion != currentOptVersion) {
                throw conflictException(expectedOptVersion, currentOptVersion);
            }

            PersistedOverridePayload tombstone = new PersistedOverridePayload();
            tombstone.reset = true;
            tombstone.optVersion = Math.incrementExact(currentOptVersion);
            tombstone.updatedBy = actor.currentUsername();
            tombstone.updatedAt = Instant.now().toString();

            upsertStateRecord(envId, SOURCE_SERVER_DEFAULT, tombstone, true);
            EffectiveAiConfig defaults = buildEffectiveConfig(envId, ctx.envCode(), tombstone);
            return toMaskedResponse(defaults, availableProviders);
        });
    }

    public AiModelConfigResponse toMaskedResponse(EffectiveAiConfig cfg, List<String> availableProviders) {
        AiModelConfigResponse resp = new AiModelConfigResponse();
        resp.setEnvironmentId(cfg.environmentId());
        resp.setEnvironmentCode(cfg.environmentCode());
        resp.setConfigSource(cfg.configSource());
        resp.setOptVersion(cfg.optVersion());
        resp.setUpdatedBy(cfg.updatedBy());
        resp.setUpdatedAt(cfg.updatedAt());
        resp.setProvider(cfg.provider());
        resp.setAvailableProviders(availableProviders == null ? List.of() : new ArrayList<>(availableProviders));
        boolean cliGateEnabled = properties.getLocalCli() != null && properties.getLocalCli().isEnabled();
        resp.setLocalCliEnabled(cliGateEnabled);
        resp.setCliProviders(cliExecutor != null
                ? cliExecutor.listCliProviders(cfg::cliModelFor)
                : List.of());

        AiModelConfigResponse.LocalCliProfileDto cliDto = new AiModelConfigResponse.LocalCliProfileDto();
        cliDto.setAgyModel(cfg.cliModelFor(LocalProviderPolicy.PROVIDER_AGY));
        cliDto.setCodexModel(cfg.cliModelFor(LocalProviderPolicy.PROVIDER_CODEX_CLI));
        cliDto.setClaudeModel(cfg.cliModelFor(LocalProviderPolicy.PROVIDER_CLAUDE_CLI));
        resp.setLocalCli(cliDto);

        AiModelConfigResponse.OllamaProfileDto ol = new AiModelConfigResponse.OllamaProfileDto();
        ol.setBaseUrl(cfg.ollama().baseUrl());
        ol.setModel(cfg.ollama().model());
        ol.setTimeoutSeconds(cfg.ollama().timeoutSeconds());
        ol.setNumCtx(cfg.ollama().numCtx());
        ol.setTemperature(cfg.ollama().temperature());
        ol.setThink(cfg.ollama().think());
        ol.setAllowedHosts(new ArrayList<>(cfg.ollama().allowedHosts()));
        resp.setOllama(ol);

        AiModelConfigResponse.OpenAiProfileDto oa = new AiModelConfigResponse.OpenAiProfileDto();
        oa.setBaseUrl(cfg.openai().baseUrl());
        oa.setModel(cfg.openai().model());
        boolean hasKey = cfg.openai().apiKey() != null && !cfg.openai().apiKey().isBlank();
        oa.setHasApiKey(hasKey);
        oa.setApiKeyMasked(hasKey ? SecretCipher.MASKED_VALUE : "");
        oa.setTimeoutSeconds(cfg.openai().timeoutSeconds());
        oa.setTemperature(cfg.openai().temperature());
        oa.setMaxTokens(cfg.openai().maxTokens());
        oa.setStructuredOutputMode(cfg.openai().structuredOutputMode());
        oa.setAllowInsecureHttp(cfg.openai().allowInsecureHttp());
        oa.setAllowedHosts(new ArrayList<>(cfg.openai().allowedHosts()));
        resp.setOpenai(oa);
        return resp;
    }

    private <T> T executeInWriteTxWithDeadlockRetry(Supplier<T> work) {
        for (int attempt = 1; ; attempt++) {
            try {
                if (writeTxTemplate != null) {
                    return writeTxTemplate.execute(status -> work.get());
                }
                return work.get();
            } catch (RuntimeException ex) {
                if (attempt < MAX_DEADLOCK_RETRIES && isTransientDeadlock(ex)) {
                    try {
                        Thread.sleep(ThreadLocalRandom.current().nextLong(10L, 45L) * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ex;
                    }
                    continue;
                }
                throw ex;
            }
        }
    }

    private static boolean isTransientDeadlock(Throwable ex) {
        Throwable cur = ex;
        while (cur != null) {
            if (cur instanceof CannotAcquireLockException) {
                return true;
            }
            if (cur instanceof SQLException sqlEx) {
                if ("40001".equals(sqlEx.getSQLState()) || sqlEx.getErrorCode() == 1213) {
                    return true;
                }
            }
            cur = cur.getCause();
        }
        return false;
    }

    private record LockedEnvironmentRow(long id, String envCode, String status) {}

    private void verifyEnvironmentIdentitySnapshot(Long resolvedEnvId,
                                                   String resolvedEnvCode,
                                                   Long clientExpectedEnvId,
                                                   String clientExpectedEnvCode) {
        if (clientExpectedEnvId != null && !Objects.equals(clientExpectedEnvId, resolvedEnvId)) {
            throw new BdpException("ENV_CONTEXT_MISMATCH",
                    "Request environmentId=" + clientExpectedEnvId + " conflicts with active environmentId=" + resolvedEnvId,
                    400);
        }
        if (clientExpectedEnvCode != null && !clientExpectedEnvCode.isBlank()
                && !Objects.equals(clientExpectedEnvCode.trim(), resolvedEnvCode)) {
            throw new BdpException("ENV_CONTEXT_MISMATCH",
                    "Request environmentCode='" + clientExpectedEnvCode + "' conflicts with active environment '" + resolvedEnvCode + "'",
                    400);
        }
        List<LockedEnvironmentRow> rows = jdbc.query(
                "SELECT id, env_code, status FROM bdp_environment WHERE id = ?",
                (rs, n) -> new LockedEnvironmentRow(rs.getLong("id"), rs.getString("env_code"), rs.getString("status")),
                resolvedEnvId
        );
        validateEnvironmentRow(rows, resolvedEnvId, resolvedEnvCode);
    }

    private void lockAndValidateActiveEnvironment(Long resolvedEnvId,
                                                  String resolvedEnvCode,
                                                  Long clientExpectedEnvId,
                                                  String clientExpectedEnvCode) {
        if (clientExpectedEnvId != null && !Objects.equals(clientExpectedEnvId, resolvedEnvId)) {
            throw new BdpException("ENV_CONTEXT_MISMATCH",
                    "Request environmentId=" + clientExpectedEnvId + " conflicts with active environmentId=" + resolvedEnvId,
                    400);
        }
        if (clientExpectedEnvCode != null && !clientExpectedEnvCode.isBlank()
                && !Objects.equals(clientExpectedEnvCode.trim(), resolvedEnvCode)) {
            throw new BdpException("ENV_CONTEXT_MISMATCH",
                    "Request environmentCode='" + clientExpectedEnvCode + "' conflicts with active environment '" + resolvedEnvCode + "'",
                    400);
        }
        List<LockedEnvironmentRow> rows = jdbc.query(
                "SELECT id, env_code, status FROM bdp_environment WHERE id = ? FOR UPDATE",
                (rs, n) -> new LockedEnvironmentRow(rs.getLong("id"), rs.getString("env_code"), rs.getString("status")),
                resolvedEnvId
        );
        validateEnvironmentRow(rows, resolvedEnvId, resolvedEnvCode);
    }

    private static void validateEnvironmentRow(List<LockedEnvironmentRow> rows,
                                               Long resolvedEnvId,
                                               String resolvedEnvCode) {
        if (rows.isEmpty()) {
            throw new BdpException("ENVIRONMENT_NOT_FOUND", "Environment not found: " + resolvedEnvId, 404);
        }
        LockedEnvironmentRow row = rows.get(0);
        if (!"ACTIVE".equalsIgnoreCase(row.status())) {
            throw new BdpException("ENVIRONMENT_NOT_ACTIVE",
                    "Environment '" + row.envCode() + "' is not ACTIVE (status=" + row.status() + ")", 409);
        }
        if (!Objects.equals(row.envCode(), resolvedEnvCode)) {
            throw new BdpException("ENV_CONTEXT_MISMATCH",
                    "Environment code changed concurrently (expected='" + resolvedEnvCode + "', actual='" + row.envCode() + "')",
                    409);
        }
    }

    private void ensureStateRowInitialized(Long envId) {
        PersistedOverridePayload seed = new PersistedOverridePayload();
        seed.optVersion = 0L;
        seed.reset = true;
        String json = writeOverride(seed);
        jdbc.update(
                "INSERT IGNORE INTO bdp_system_state (state_key, state_value, detail_json, updated_at) VALUES (?, ?, ?, ?)",
                stateKey(envId), SOURCE_SERVER_DEFAULT, json, Timestamp.from(Instant.now())
        );
    }

    private PersistedOverridePayload readStateRecord(Long envId, boolean lockForUpdate) {
        String sql = "SELECT detail_json FROM bdp_system_state WHERE state_key = ?"
                + (lockForUpdate ? " FOR UPDATE" : "");
        List<String> rows = jdbc.query(sql, (rs, rowNum) -> rs.getString("detail_json"), stateKey(envId));
        if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) {
            return null;
        }
        return parseOverride(rows.get(0));
    }

    private void upsertStateRecord(Long envId,
                                   String stateValue,
                                   PersistedOverridePayload payload,
                                   boolean rowExists) {
        String json = writeOverride(payload);
        Timestamp now = Timestamp.from(Instant.now());
        String key = stateKey(envId);
        if (rowExists) {
            int updated = jdbc.update(
                    "UPDATE bdp_system_state SET state_value = ?, detail_json = ?, updated_at = ? WHERE state_key = ?",
                    stateValue, json, now, key
            );
            if (updated != 1) {
                throw new IllegalStateException("Expected 1 updated bdp_system_state row for " + key + ", got " + updated);
            }
        } else {
            jdbc.update(
                    "INSERT INTO bdp_system_state (state_key, state_value, detail_json, updated_at) VALUES (?, ?, ?, ?)",
                    key, stateValue, json, now
            );
        }
    }

    private PersistedOverridePayload mergeIntoPayload(EffectiveAiConfig currentEffective,
                                                      PersistedOverridePayload activeOverride,
                                                      AiModelConfigUpdateRequest req,
                                                      boolean requireActiveModel) {
        PersistedOverridePayload next = new PersistedOverridePayload();
        String provider = normalizeProvider(req.getProvider() != null ? req.getProvider() : currentEffective.provider());
        if (LocalProviderPolicy.isCliProvider(provider)
                && (properties.getLocalCli() == null || !properties.getLocalCli().isEnabled())) {
            throw new BdpException(
                    "AI_LOCAL_CLI_DISABLED",
                    "Local CLI providers are disabled by machine policy (bdp.ai.local-cli.enabled=false).",
                    400
            );
        }
        next.provider = provider;

        // 1. Ollama profile merge (only enforce model validity on active or explicitly patched profile)
        AiModelConfigUpdateRequest.OllamaPatch olPatch = req.getOllama();
        next.ollamaBaseUrl = cleanStr(olPatch != null && olPatch.getBaseUrl() != null
                ? olPatch.getBaseUrl() : currentEffective.ollama().baseUrl());
        if ("ollama".equals(provider) || (olPatch != null && olPatch.getModel() != null)) {
            next.ollamaModel = cleanModelName(
                    olPatch != null && olPatch.getModel() != null
                            ? olPatch.getModel() : currentEffective.ollama().model(),
                    requireActiveModel && "ollama".equals(provider));
        } else {
            next.ollamaModel = activeOverride != null ? activeOverride.ollamaModel : null;
        }
        next.ollamaTimeoutSeconds = clampInt(
                olPatch != null && olPatch.getTimeoutSeconds() != null
                        ? olPatch.getTimeoutSeconds() : currentEffective.ollama().timeoutSeconds(),
                5, 600, "ollama.timeoutSeconds");
        next.ollamaNumCtx = clampInt(
                olPatch != null && olPatch.getNumCtx() != null
                        ? olPatch.getNumCtx() : currentEffective.ollama().numCtx(),
                2048, 131072, "ollama.numCtx");
        next.ollamaTemperature = clampDouble(
                olPatch != null && olPatch.getTemperature() != null
                        ? olPatch.getTemperature() : currentEffective.ollama().temperature(),
                0.0, 2.0, "ollama.temperature");
        next.ollamaThink = olPatch != null && olPatch.getThink() != null
                ? olPatch.getThink() : currentEffective.ollama().think();

        // 2. OpenAI-compatible profile merge & encrypted API key handling
        AiModelConfigUpdateRequest.OpenAiPatch oaPatch = req.getOpenai();
        String nextOpenAiUrl = cleanStr(oaPatch != null && oaPatch.getBaseUrl() != null
                ? oaPatch.getBaseUrl() : currentEffective.openai().baseUrl());
        next.openaiBaseUrl = nextOpenAiUrl;
        if ("openai-compatible".equals(provider) || (oaPatch != null && oaPatch.getModel() != null)) {
            next.openaiModel = cleanModelName(
                    oaPatch != null && oaPatch.getModel() != null
                            ? oaPatch.getModel() : currentEffective.openai().model(),
                    requireActiveModel && "openai-compatible".equals(provider));
        } else {
            next.openaiModel = activeOverride != null ? activeOverride.openaiModel : null;
        }
        next.openaiTimeoutSeconds = clampInt(
                oaPatch != null && oaPatch.getTimeoutSeconds() != null
                        ? oaPatch.getTimeoutSeconds() : currentEffective.openai().timeoutSeconds(),
                5, 600, "openai.timeoutSeconds");
        next.openaiTemperature = clampDouble(
                oaPatch != null && oaPatch.getTemperature() != null
                        ? oaPatch.getTemperature() : currentEffective.openai().temperature(),
                0.0, 2.0, "openai.temperature");
        next.openaiMaxTokens = clampInt(
                oaPatch != null && oaPatch.getMaxTokens() != null
                        ? oaPatch.getMaxTokens() : currentEffective.openai().maxTokens(),
                256, 32768, "openai.maxTokens");
        String rawMode = oaPatch != null && oaPatch.getStructuredOutputMode() != null
                ? oaPatch.getStructuredOutputMode() : currentEffective.openai().structuredOutputMode();
        next.openaiStructuredOutputMode = normalizeStructuredMode(rawMode);

        String currentOrigin = AiEndpointSecurityPolicy.originKey(currentEffective.openai().baseUrl());
        String nextOrigin = AiEndpointSecurityPolicy.originKey(nextOpenAiUrl);
        boolean originChanged = !Objects.equals(currentOrigin, nextOrigin);
        boolean currentlyHasKey = currentEffective.openai().apiKey() != null
                && !currentEffective.openai().apiKey().isBlank();

        String incomingKey = oaPatch == null ? null : oaPatch.getApiKey();
        if (incomingKey == null || SecretCipher.MASKED_VALUE.equals(incomingKey.trim())) {
            if (currentlyHasKey && originChanged && !nextOpenAiUrl.isBlank()) {
                throw new BdpException(
                        "AI_API_KEY_REQUIRED_ON_HOST_CHANGE",
                        "Re-enter or clear the API key when changing the OpenAI-compatible endpoint origin.",
                        400
                );
            }
            if (activeOverride != null && Boolean.TRUE.equals(activeOverride.openaiKeyCleared)) {
                next.openaiKeyCleared = true;
                next.openaiApiKeyCiphertext = null;
            } else if (activeOverride != null && activeOverride.openaiApiKeyCiphertext != null) {
                next.openaiApiKeyCiphertext = activeOverride.openaiApiKeyCiphertext;
                next.openaiKeyCleared = false;
            } else if (currentlyHasKey) {
                next.openaiApiKeyCiphertext = secretCipher.encryptString(currentEffective.openai().apiKey());
                next.openaiKeyCleared = false;
            }
        } else if (incomingKey.trim().isEmpty()) {
            next.openaiKeyCleared = true;
            next.openaiApiKeyCiphertext = null;
        } else {
            next.openaiKeyCleared = false;
            next.openaiApiKeyCiphertext = secretCipher.encryptString(incomingKey.trim());
        }

        // 3. Controlled local CLI per-provider model overrides
        AiModelConfigUpdateRequest.LocalCliPatch cliPatch = req.getLocalCli();
        if (cliPatch != null && cliPatch.getAgyModel() != null) {
            next.cliAgyModel = cleanCliModelName(cliPatch.getAgyModel(), "localCli.agyModel");
        } else {
            next.cliAgyModel = activeOverride != null ? activeOverride.cliAgyModel : null;
        }
        if (cliPatch != null && cliPatch.getCodexModel() != null) {
            next.cliCodexModel = cleanCliModelName(cliPatch.getCodexModel(), "localCli.codexModel");
        } else {
            next.cliCodexModel = activeOverride != null ? activeOverride.cliCodexModel : null;
        }
        if (cliPatch != null && cliPatch.getClaudeModel() != null) {
            next.cliClaudeModel = cleanCliModelName(cliPatch.getClaudeModel(), "localCli.claudeModel");
        } else {
            next.cliClaudeModel = activeOverride != null ? activeOverride.cliClaudeModel : null;
        }

        return next;
    }

    public void validateEffectiveEndpointPolicy(EffectiveAiConfig cfg) {
        if (LocalProviderPolicy.isCliProvider(cfg.provider())) {
            if (properties.getLocalCli() == null || !properties.getLocalCli().isEnabled()) {
                throw new BdpException(
                        "AI_LOCAL_CLI_DISABLED",
                        "Local CLI providers are disabled by machine policy (bdp.ai.local-cli.enabled=false).",
                        400
                );
            }
            return;
        }
        if ("ollama".equals(cfg.provider())) {
            var check = AiEndpointSecurityPolicy.validate(
                    cfg.ollama().baseUrl(),
                    cfg.ollama().allowedHosts(),
                    false,
                    "bdp.ai.ollama.allowed-hosts"
            );
            if (!check.allowed()) {
                throw new BdpException("OLLAMA_HOST_NOT_ALLOWED", check.reason(), 400);
            }
        } else if ("openai-compatible".equals(cfg.provider())) {
            var check = AiEndpointSecurityPolicy.validate(
                    cfg.openai().baseUrl(),
                    cfg.openai().allowedHosts(),
                    !cfg.openai().allowInsecureHttp(),
                    "bdp.ai.openai.allowed-hosts"
            );
            if (!check.allowed()) {
                throw new BdpException("OPENAI_HOST_NOT_ALLOWED", check.reason(), 400);
            }
        }
    }

    private EffectiveAiConfig buildEffectiveConfig(Long envId,
                                                   String envCode,
                                                   PersistedOverridePayload record) {
        AiProperties.OllamaConfig olDef = properties.getOllama();
        AiProperties.OpenAiConfig oaDef = properties.getOpenai();

        long optVer = record == null ? 0L : record.optVersion;
        String updatedBy = record == null ? null : record.updatedBy;
        String updatedAt = record == null ? null : record.updatedAt;
        PersistedOverridePayload override = (record == null || record.reset) ? null : record;
        String source = override == null ? SOURCE_SERVER_DEFAULT : SOURCE_RUNTIME_OVERRIDE;

        String provider = normalizeProviderFallback(
                override != null && override.provider != null ? override.provider : properties.getProvider());

        OllamaSettings ollama = new OllamaSettings(
                override != null && override.ollamaBaseUrl != null ? override.ollamaBaseUrl : cleanStr(olDef.getBaseUrl()),
                override != null && override.ollamaModel != null
                        ? override.ollamaModel : cleanStr(olDef.getModel()),
                override != null && override.ollamaTimeoutSeconds != null
                        ? override.ollamaTimeoutSeconds : Math.max(5, olDef.getTimeoutSeconds()),
                Math.max(2, olDef.getConnectTimeoutSeconds()),
                override != null && override.ollamaNumCtx != null
                        ? override.ollamaNumCtx : Math.max(2048, olDef.getNumCtx()),
                override != null && override.ollamaTemperature != null
                        ? override.ollamaTemperature : olDef.getTemperature(),
                override != null && override.ollamaThink != null
                        ? override.ollamaThink : olDef.isThink(),
                olDef.getAllowedHosts() == null ? List.of() : List.copyOf(olDef.getAllowedHosts())
        );

        String resolvedApiKey;
        if (override != null && Boolean.TRUE.equals(override.openaiKeyCleared)) {
            resolvedApiKey = "";
        } else if (override != null && override.openaiApiKeyCiphertext != null
                && !override.openaiApiKeyCiphertext.isBlank()) {
            resolvedApiKey = secretCipher.decryptString(override.openaiApiKeyCiphertext);
        } else {
            resolvedApiKey = cleanStr(oaDef.getApiKey());
        }

        OpenAiSettings openai = new OpenAiSettings(
                override != null && override.openaiBaseUrl != null ? override.openaiBaseUrl : cleanStr(oaDef.getBaseUrl()),
                override != null && override.openaiModel != null
                        ? override.openaiModel : cleanStr(oaDef.getModel()),
                resolvedApiKey,
                override != null && override.openaiTimeoutSeconds != null
                        ? override.openaiTimeoutSeconds : Math.max(5, oaDef.getTimeoutSeconds()),
                Math.max(2, oaDef.getConnectTimeoutSeconds()),
                override != null && override.openaiTemperature != null
                        ? override.openaiTemperature : oaDef.getTemperature(),
                override != null && override.openaiMaxTokens != null
                        ? override.openaiMaxTokens : Math.max(256, oaDef.getMaxTokens()),
                normalizeStructuredModeFallback(
                        override != null && override.openaiStructuredOutputMode != null
                                ? override.openaiStructuredOutputMode : oaDef.getStructuredOutputMode()),
                oaDef.isAllowInsecureHttp(),
                oaDef.getAllowedHosts() == null ? List.of() : List.copyOf(oaDef.getAllowedHosts())
        );

        AiProperties.LocalCliConfig cliDef = properties.getLocalCli();
        String defaultAgyModel = cleanOrDefault(cliDef == null ? null : cliDef.getAgyModel(), "gemini-4-neon-medium");
        String defaultCodexModel = cleanOrDefault(cliDef == null ? null : cliDef.getCodexModel(), "codex-cli");
        String defaultClaudeModel = cleanOrDefault(cliDef == null ? null : cliDef.getClaudeModel(), "claude-cli");
        LocalCliSettings localCli = new LocalCliSettings(
                override != null && override.cliAgyModel != null && !override.cliAgyModel.isBlank()
                        ? override.cliAgyModel.trim() : defaultAgyModel,
                override != null && override.cliCodexModel != null && !override.cliCodexModel.isBlank()
                        ? override.cliCodexModel.trim() : defaultCodexModel,
                override != null && override.cliClaudeModel != null && !override.cliClaudeModel.isBlank()
                        ? override.cliClaudeModel.trim() : defaultClaudeModel
        );

        return new EffectiveAiConfig(envId, envCode, source, optVer, updatedBy, updatedAt,
                provider, ollama, openai, localCli);
    }

    private static long requireExpectedOptVersion(Long optVersion) {
        if (optVersion == null || optVersion < 0L) {
            throw new BdpException(
                    "AI_OPT_VERSION_REQUIRED",
                    "optVersion (>= 0) is required when updating or resetting AI model configuration.",
                    400
            );
        }
        return optVersion;
    }

    private static BdpException conflictException(long expected, long actual) {
        return new BdpException(
                "AI_CONFIG_CONFLICT",
                "AI model configuration was modified concurrently (expected optVersion="
                        + expected + ", actual=" + actual + "). Please refresh and retry.",
                409
        );
    }

    private com.bdp.cluster.context.EnvironmentContext resolveCurrentEnvContextOrNull() {
        var current = EnvironmentContextHolder.get();
        if (current != null) {
            return current;
        }
        try {
            return environmentResolver.resolveUniqueDefaultEnvironment();
        } catch (Exception ex) {
            return null;
        }
    }

    private com.bdp.cluster.context.EnvironmentContext resolveRequiredEnvContext() {
        var current = EnvironmentContextHolder.get();
        return current != null ? current : environmentResolver.resolveUniqueDefaultEnvironment();
    }

    private void requireAdmin() {
        if (!actor.isAdmin()) {
            throw new BdpException("FORBIDDEN", "Admin role is required to manage AI model configuration", 403);
        }
    }

    private PersistedOverridePayload parseOverride(String json) {
        try {
            return objectMapper.readValue(json, PersistedOverridePayload.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Corrupted AI_MODEL_CONFIG payload in bdp_system_state", ex);
        }
    }

    private String writeOverride(PersistedOverridePayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize AI_MODEL_CONFIG payload", ex);
        }
    }

    private static String stateKey(Long environmentId) {
        return STATE_KEY_PREFIX + environmentId;
    }

    private static String cleanStr(String val) {
        return val == null ? "" : val.trim();
    }

    private static String cleanOrDefault(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private static String cleanCliModelName(String val, String field) {
        if (!LocalCliBinaryDiscovery.isValidCliModelToken(val)) {
            throw new BdpException(
                    "AI_MODEL_INVALID",
                    field + " must match [a-zA-Z0-9._-]{1,64} and must not start with '-'",
                    400
            );
        }
        return val.trim();
    }

    public static boolean isValidModelIdentifier(String model) {
        if (model == null) {
            return false;
        }
        String trimmed = model.trim();
        return !trimmed.isEmpty()
                && trimmed.length() <= MAX_MODEL_NAME_LENGTH
                && trimmed.chars().noneMatch(Character::isISOControl);
    }

    private static String cleanModelName(String val, boolean requiredNow) {
        String cleaned = cleanStr(val);
        if (requiredNow && cleaned.isEmpty()) {
            throw new BdpException("AI_MODEL_REQUIRED", "Model name must not be blank for active provider", 400);
        }
        if (cleaned.length() > MAX_MODEL_NAME_LENGTH || cleaned.chars().anyMatch(Character::isISOControl)) {
            throw new BdpException("AI_MODEL_INVALID",
                    "Model name must not contain control characters or exceed " + MAX_MODEL_NAME_LENGTH + " characters",
                    400);
        }
        return cleaned;
    }

    private static String normalizeProvider(String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_PROVIDERS.contains(normalized)) {
            throw new BdpException("LLM_UNKNOWN_PROVIDER",
                    "Unsupported AI provider '" + raw + "'. Supported: " + SUPPORTED_PROVIDERS, 400);
        }
        return normalized;
    }

    private static String normalizeProviderFallback(String raw) {
        if (raw == null || raw.isBlank()) {
            return "disabled";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static String normalizeStructuredMode(String raw) {
        String normalized = (raw == null || raw.isBlank()) ? "json_schema" : raw.trim().toLowerCase(Locale.ROOT);
        if (!SUPPORTED_STRUCTURED_MODES.contains(normalized)) {
            throw new BdpException("AI_CONFIG_INVALID",
                    "Unsupported structuredOutputMode '" + raw + "'. Supported: " + SUPPORTED_STRUCTURED_MODES, 400);
        }
        return normalized;
    }

    private static String normalizeStructuredModeFallback(String raw) {
        if (raw == null || raw.isBlank()) {
            return "json_schema";
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return SUPPORTED_STRUCTURED_MODES.contains(normalized) ? normalized : "json_schema";
    }

    private static int clampInt(int val, int min, int max, String field) {
        if (val < min || val > max) {
            throw new BdpException("AI_CONFIG_INVALID",
                    field + " must be between " + min + " and " + max + " (got " + val + ")", 400);
        }
        return val;
    }

    private static double clampDouble(double val, double min, double max, String field) {
        if (!Double.isFinite(val) || val < min || val > max) {
            throw new BdpException("AI_CONFIG_INVALID",
                    field + " must be between " + min + " and " + max, 400);
        }
        return val;
    }
}
