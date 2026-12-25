package com.bdp.cluster.service;

import com.bdp.cluster.entity.BdpSystemStateEntity;
import com.bdp.cluster.repository.BdpSystemStateRepository;
import com.bdp.common.exception.BdpException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Coordinates the platform-wide {@code UPGRADE_MAINTENANCE_GATE} in {@code bdp_system_state}.
 * <p>
 * While {@code LOCKED}, business mutations fail with HTTP 503 {@code UPGRADE_MAINTENANCE_LOCKED}
 * and startup knowledge sync / background schedulers check {@link #isLocked()} to skip execution.
 */
@Service
public class MaintenanceGateService {

    public static final String STATE_KEY = "UPGRADE_MAINTENANCE_GATE";
    public static final String STATE_LOCKED = "LOCKED";
    public static final String STATE_READY = "READY";

    private final BdpSystemStateRepository systemStateRepository;
    private final ObjectMapper objectMapper;

    public MaintenanceGateService(BdpSystemStateRepository systemStateRepository,
                                  ObjectMapper objectMapper) {
        this.systemStateRepository = systemStateRepository;
        this.objectMapper = objectMapper;
    }

    public boolean isLocked() {
        Optional<BdpSystemStateEntity> stateOpt = systemStateRepository.findById(STATE_KEY);
        return stateOpt.isEmpty() || !STATE_READY.equals(stateOpt.get().getStateValue());
    }

    public void assertReadyForMutation() {
        Optional<BdpSystemStateEntity> stateOpt = systemStateRepository.findById(STATE_KEY);
        if (stateOpt.isEmpty() || !STATE_READY.equals(stateOpt.get().getStateValue())) {
            throw new BdpException(
                    "UPGRADE_MAINTENANCE_LOCKED",
                    "Platform is currently locked by upgrade maintenance gate until legacy cluster physical verification completes",
                    503,
                    stateOpt.map(s -> parseDetails(s.getDetailJson())).orElseGet(Map::of)
            );
        }
    }

    public Optional<BdpSystemStateEntity> getGateState() {
        return systemStateRepository.findById(STATE_KEY);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void lockGate(Map<String, Object> diagnostics) {
        upsertGateState(STATE_LOCKED, diagnostics);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void unlockGate(Map<String, Object> diagnostics) {
        upsertGateState(STATE_READY, diagnostics);
    }

    private void upsertGateState(String stateValue, Map<String, Object> diagnostics) {
        BdpSystemStateEntity entity = systemStateRepository.findById(STATE_KEY)
                .orElseGet(() -> {
                    BdpSystemStateEntity created = new BdpSystemStateEntity();
                    created.setStateKey(STATE_KEY);
                    return created;
                });
        entity.setStateValue(stateValue);
        entity.setDetailJson(toJson(diagnostics));
        entity.setUpdatedAt(Instant.now());
        systemStateRepository.saveAndFlush(entity);
    }

    private String toJson(Map<String, Object> diagnostics) {
        if (diagnostics == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(diagnostics);
        } catch (Exception ex) {
            return "{\"serializationError\":true}";
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseDetails(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, LinkedHashMap.class);
        } catch (Exception ex) {
            return Map.of("raw", json);
        }
    }
}
