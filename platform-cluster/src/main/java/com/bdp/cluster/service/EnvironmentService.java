package com.bdp.cluster.service;

import com.bdp.cluster.dto.EnvironmentRequest;
import com.bdp.cluster.dto.EnvironmentResponse;
import com.bdp.cluster.entity.BdpEnvironmentEntity;
import com.bdp.cluster.repository.BdpClusterRepository;
import com.bdp.cluster.repository.BdpEnvironmentRepository;
import com.bdp.common.exception.BdpException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Manages logical deployment environments ({@code bdp_environment}) while enforcing
 * unique {@code env_code}, unique active default environment, and asset reference deletion protection.
 */
@Service
public class EnvironmentService {

    private static final Pattern ENV_CODE_PATTERN = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$");

    private final BdpEnvironmentRepository environmentRepository;
    private final BdpClusterRepository clusterRepository;
    private final JdbcTemplate jdbcTemplate;

    public EnvironmentService(BdpEnvironmentRepository environmentRepository,
                              BdpClusterRepository clusterRepository,
                              JdbcTemplate jdbcTemplate) {
        this.environmentRepository = environmentRepository;
        this.clusterRepository = clusterRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<EnvironmentResponse> listEnvironments() {
        return environmentRepository.findAllByOrderByIdAsc()
                .stream()
                .map(this::toResponse)
                .toList();
    }

    public EnvironmentResponse getById(Long id) {
        return toResponse(requireEntity(id));
    }

    public EnvironmentResponse getByCode(String envCode) {
        if (envCode == null || envCode.isBlank()) {
            throw new BdpException("INVALID_ENV_CODE", "envCode must not be blank", 400);
        }
        BdpEnvironmentEntity entity = environmentRepository.findByEnvCode(envCode.trim())
                .orElseThrow(() -> new BdpException("ENVIRONMENT_NOT_FOUND", "Environment not found: " + envCode, 404));
        return toResponse(entity);
    }

    @Transactional
    public EnvironmentResponse create(EnvironmentRequest request) {
        if (request == null) {
            throw new BdpException("INVALID_ENVIRONMENT_REQUEST", "Request body is required", 400);
        }
        String code = validateEnvCode(request.getEnvCode());
        String name = validateEnvName(request.getEnvName());
        String status = normalizeStatus(request.getStatus());

        if (environmentRepository.existsByEnvCode(code)) {
            throw new BdpException("ENVIRONMENT_DUPLICATE_CODE", "Environment code already exists: " + code, 409);
        }

        boolean hasExistingDefault = !environmentRepository.findByDefaultEnvTrue().isEmpty();
        boolean makeDefault = Boolean.TRUE.equals(request.getDefaultEnv()) || !hasExistingDefault;
        if (makeDefault && "DISABLED".equals(status)) {
            throw new BdpException("CANNOT_DISABLE_DEFAULT_ENV", "Default environment must have ACTIVE status", 400);
        }

        if (makeDefault) {
            clearExistingDefaultEnvironments(null);
        }

        BdpEnvironmentEntity entity = new BdpEnvironmentEntity();
        entity.setEnvCode(code);
        entity.setEnvName(name);
        entity.setDescription(request.getDescription());
        entity.setDefaultEnv(makeDefault);
        entity.setStatus(status);

        return toResponse(environmentRepository.saveAndFlush(entity));
    }

    @Transactional
    public EnvironmentResponse update(Long id, EnvironmentRequest request) {
        if (request == null) {
            throw new BdpException("INVALID_ENVIRONMENT_REQUEST", "Request body is required", 400);
        }
        BdpEnvironmentEntity entity = requireEntity(id);
        if (request.getOptVersion() != null && !Objects.equals(request.getOptVersion(), entity.getOptVersion())) {
            throw new BdpException("OPTIMISTIC_LOCK_CONFLICT",
                    "Environment '" + entity.getEnvCode() + "' was modified concurrently", 409);
        }

        if (request.getEnvCode() != null && !request.getEnvCode().isBlank()) {
            String newCode = validateEnvCode(request.getEnvCode());
            if (!newCode.equals(entity.getEnvCode()) && environmentRepository.existsByEnvCode(newCode)) {
                throw new BdpException("ENVIRONMENT_DUPLICATE_CODE", "Environment code already exists: " + newCode, 409);
            }
            entity.setEnvCode(newCode);
        }

        if (request.getEnvName() != null && !request.getEnvName().isBlank()) {
            entity.setEnvName(validateEnvName(request.getEnvName()));
        }
        if (request.getDescription() != null) {
            entity.setDescription(request.getDescription());
        }

        String targetStatus = request.getStatus() == null || request.getStatus().isBlank()
                ? entity.getStatus()
                : normalizeStatus(request.getStatus());

        boolean targetDefault = request.getDefaultEnv() != null ? request.getDefaultEnv() : entity.isDefaultEnv();
        if (entity.isDefaultEnv() && !targetDefault) {
            throw new BdpException(
                    "DEFAULT_ENVIRONMENT_REQUIRED",
                    "Cannot unset default environment directly; promote another ACTIVE environment to default instead",
                    400
            );
        }
        if (targetDefault && "DISABLED".equals(targetStatus)) {
            throw new BdpException(
                    "CANNOT_DISABLE_DEFAULT_ENV",
                    "Cannot disable the default environment '" + entity.getEnvCode() + "'",
                    400
            );
        }

        if (targetDefault && !entity.isDefaultEnv()) {
            clearExistingDefaultEnvironments(entity.getId());
            entity.setDefaultEnv(true);
        }
        entity.setStatus(targetStatus);

        return toResponse(environmentRepository.saveAndFlush(entity));
    }

    @Transactional
    public void delete(Long id) {
        // Task creation and scoped role grants take this same row lock.
        // Take it before opening a read snapshot, including on MySQL.
        jdbcTemplate.queryForList("select id from bdp_environment where id=? for update", Long.class, id);
        BdpEnvironmentEntity entity = requireEntity(id);
        if (entity.isDefaultEnv()) {
            throw new BdpException(
                    "CANNOT_DELETE_DEFAULT_ENV",
                    "Cannot delete the default environment '" + entity.getEnvCode() + "'",
                    409
            );
        }
        long clusterCount = clusterRepository.countByEnvironmentId(id);
        long assetCount = countEnvironmentAssets(id);
        if (clusterCount > 0 || assetCount > 0) {
            throw new BdpException(
                    "ENVIRONMENT_IN_USE",
                    "Cannot delete environment '" + entity.getEnvCode() + "' while "
                            + clusterCount + " cluster(s) and " + assetCount + " resource or role reference(s) exist in it",
                    409
            );
        }
        environmentRepository.delete(entity);
    }

    public BdpEnvironmentEntity requireEntity(Long id) {
        return environmentRepository.findById(id)
                .orElseThrow(() -> new BdpException("ENVIRONMENT_NOT_FOUND", "Environment not found: " + id, 404));
    }

    private void clearExistingDefaultEnvironments(Long excludeId) {
        List<BdpEnvironmentEntity> currentDefaults = environmentRepository.findByDefaultEnvTrue();
        for (BdpEnvironmentEntity prev : currentDefaults) {
            if (excludeId == null || !Objects.equals(prev.getId(), excludeId)) {
                prev.setDefaultEnv(false);
                environmentRepository.saveAndFlush(prev);
            }
        }
    }

    private long countEnvironmentAssets(Long environmentId) {
        long total = 0;
        for (String table : List.of("bdp_datasource", "bdp_compute_job", "bdp_feature_meta",
                "bdp_feature_draft", "bdp_feature_ai_session", "bdp_offline_task",
                "bdp_offline_task_folder", "bdp_offline_backfill_batch")) {
            total += countReferences("SELECT COUNT(*) FROM " + table + " WHERE environment_id = ?", environmentId);
        }
        // env_scope is a decimal string or ALL. Do not coerce ALL to a number.
        return total + countReferences("SELECT COUNT(*) FROM bdp_user_role WHERE env_scope = ?", environmentId.toString());
    }

    private long countReferences(String sql, Object value) {
        try {
            return jdbcTemplate.queryForObject(sql, Long.class, value);
        } catch (org.springframework.jdbc.BadSqlGrammarException ex) {
            // Module-only test schemas can omit a table. Permissions, malformed
            // SQL, unavailable connections and other errors must still abort.
            int code = ex.getSQLException().getErrorCode();
            if (code == 1146 || code == 42102 || code == 42104) return 0;
            throw ex;
        }
    }

    private static String validateEnvCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new BdpException("INVALID_ENV_CODE", "envCode is required", 400);
        }
        String trimmed = rawCode.trim();
        if (!ENV_CODE_PATTERN.matcher(trimmed).matches()) {
            throw new BdpException(
                    "INVALID_ENV_CODE",
                    "Invalid envCode '" + rawCode + "': must match ^[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}$",
                    400
            );
        }
        return trimmed;
    }

    private static String validateEnvName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BdpException("INVALID_ENV_NAME", "envName is required", 400);
        }
        return rawName.trim();
    }

    private static String normalizeStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return "ACTIVE";
        }
        String upper = rawStatus.trim().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(upper) && !"DISABLED".equals(upper)) {
            throw new BdpException("INVALID_ENVIRONMENT_STATUS", "Environment status must be ACTIVE or DISABLED", 400);
        }
        return upper;
    }

    public EnvironmentResponse toResponse(BdpEnvironmentEntity entity) {
        EnvironmentResponse resp = new EnvironmentResponse();
        resp.setId(entity.getId());
        resp.setEnvCode(entity.getEnvCode());
        resp.setEnvName(entity.getEnvName());
        resp.setDescription(entity.getDescription());
        resp.setDefaultEnv(entity.isDefaultEnv());
        resp.setStatus(entity.getStatus());
        resp.setOptVersion(entity.getOptVersion());
        resp.setCreatedAt(entity.getCreatedAt());
        resp.setUpdatedAt(entity.getUpdatedAt());
        return resp;
    }
}
