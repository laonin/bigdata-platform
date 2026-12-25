package com.bdp.cluster.context;

import com.bdp.cluster.entity.BdpEnvironmentEntity;
import com.bdp.cluster.repository.BdpEnvironmentRepository;
import com.bdp.common.exception.BdpException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * Unified environment context resolver enforcing the {@code X-BDP-Environment} header contract
 * and preventing cross-environment asset references across all platform modules.
 */
@Component
public class EnvironmentContextResolver {

    public static final String HEADER_NAME = "X-BDP-Environment";
    public static final String QUERY_PARAM_NAME = "environment";

    private final BdpEnvironmentRepository environmentRepository;

    public EnvironmentContextResolver(BdpEnvironmentRepository environmentRepository) {
        this.environmentRepository = environmentRepository;
    }

    /**
     * Resolves environment context for read ({@code GET}) operations:
     * <ul>
     *   <li>If both {@code headerEnvCode} and {@code queryEnvCode} are present and differ, throws 400 {@code ENV_CONTEXT_MISMATCH}.</li>
     *   <li>If one is present, resolves that active {@code bdp_environment} (404 if missing, 400 if disabled).</li>
     *   <li>If neither is present, resolves the unique active {@code is_default=true} environment.</li>
     * </ul>
     */
    public EnvironmentContext resolveForRead(String headerEnvCode, String queryEnvCode) {
        String h = normalize(headerEnvCode);
        String q = normalize(queryEnvCode);
        if (h != null && q != null && !h.equals(q)) {
            throw new BdpException(
                    "ENV_CONTEXT_MISMATCH",
                    HEADER_NAME + " header '" + h + "' conflicts with query parameter '" + QUERY_PARAM_NAME + "=" + q + "'",
                    400
            );
        }
        String targetCode = h != null ? h : q;
        if (targetCode != null) {
            return resolveActiveByCode(targetCode);
        }
        return resolveUniqueDefaultEnvironment();
    }

    /**
     * Resolves environment context for mutation ({@code POST}, {@code PUT}, {@code PATCH}, {@code DELETE}) operations:
     * <ul>
     *   <li>{@code headerEnvCode} is mandatory (throws 400 {@code MISSING_ENV_HEADER} if blank).</li>
     *   <li>If {@code optionalBodyEnvCode} is provided and differs from {@code headerEnvCode}, throws 400 {@code ENV_CONTEXT_MISMATCH}.</li>
     *   <li>Resolves active {@code bdp_environment}.</li>
     * </ul>
     */
    public EnvironmentContext resolveForMutation(String headerEnvCode, String optionalBodyEnvCode) {
        String h = normalize(headerEnvCode);
        if (h == null) {
            throw new BdpException(
                    "MISSING_ENV_HEADER",
                    "Missing required '" + HEADER_NAME + "' header for mutation request",
                    400
            );
        }
        String b = normalize(optionalBodyEnvCode);
        if (b != null && !h.equals(b)) {
            throw new BdpException(
                    "ENV_CONTEXT_MISMATCH",
                    HEADER_NAME + " header '" + h + "' conflicts with request body environment '" + b + "'",
                    400
            );
        }
        return resolveActiveByCode(h);
    }

    public EnvironmentContext resolveActiveByCode(String envCode) {
        String normalized = normalize(envCode);
        if (normalized == null) {
            throw new BdpException("MISSING_ENV_CODE", "Environment code must not be blank", 400);
        }
        BdpEnvironmentEntity entity = environmentRepository.findByEnvCode(normalized)
                .orElseThrow(() -> new BdpException(
                        "ENVIRONMENT_NOT_FOUND",
                        "Environment not found: " + normalized,
                        404
                ));
        if (!"ACTIVE".equalsIgnoreCase(entity.getStatus())) {
            throw new BdpException(
                    "ENVIRONMENT_DISABLED",
                    "Environment '" + normalized + "' is disabled",
                    400
            );
        }
        return toContext(entity);
    }

    public EnvironmentContext resolveActiveById(Long environmentId) {
        if (environmentId == null) {
            throw new BdpException("MISSING_ENV_ID", "environmentId must not be null", 400);
        }
        BdpEnvironmentEntity entity = environmentRepository.findById(environmentId)
                .orElseThrow(() -> new BdpException(
                        "ENVIRONMENT_NOT_FOUND",
                        "Environment not found for id: " + environmentId,
                        404
                ));
        if (!"ACTIVE".equalsIgnoreCase(entity.getStatus())) {
            throw new BdpException(
                    "ENVIRONMENT_DISABLED",
                    "Environment '" + entity.getEnvCode() + "' is disabled",
                    400
            );
        }
        return toContext(entity);
    }

    public EnvironmentContext resolveUniqueDefaultEnvironment() {
        List<BdpEnvironmentEntity> defaults = environmentRepository.findByDefaultEnvTrue()
                .stream()
                .filter(e -> "ACTIVE".equalsIgnoreCase(e.getStatus()))
                .toList();
        if (defaults.isEmpty()) {
            throw new BdpException(
                    "DEFAULT_ENVIRONMENT_NOT_FOUND",
                    "No active default environment is configured",
                    404
            );
        }
        if (defaults.size() > 1) {
            throw new BdpException(
                    "AMBIGUOUS_DEFAULT_ENVIRONMENT",
                    "Multiple active default environments detected; pass explicit " + HEADER_NAME + " header",
                    400
            );
        }
        return toContext(defaults.get(0));
    }

    /**
     * Guards against cross-environment asset linking or access.
     */
    public void requireSameEnvironment(Long expectedEnvId,
                                       Long actualResourceEnvId,
                                       String resourceType,
                                       Object resourceId) {
        if (expectedEnvId == null || actualResourceEnvId == null || !Objects.equals(expectedEnvId, actualResourceEnvId)) {
            throw new BdpException(
                    "CROSS_ENV_REFERENCE_DENIED",
                    "Cross-environment reference denied for " + resourceType + " '" + resourceId
                            + "' (expected environmentId=" + expectedEnvId
                            + ", actual environmentId=" + actualResourceEnvId + ")",
                    400
            );
        }
    }

    private static EnvironmentContext toContext(BdpEnvironmentEntity entity) {
        return new EnvironmentContext(entity.getId(), entity.getEnvCode(), entity.isDefaultEnv());
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
