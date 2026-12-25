package com.bdp.jobops.service;

import static org.junit.jupiter.api.Assertions.*;

import com.bdp.common.exception.BdpException;
import com.bdp.jobops.entity.BdpJobSubmissionAttemptEntity;

import org.junit.jupiter.api.Test;

class AttemptTransitionsTest {
    @Test
    void lateSignalsDoNotRegressState() {
        var attempt = new BdpJobSubmissionAttemptEntity();
        for (String state :
                java.util.List.of(
                        "REPLAYING", "WARMING_UP", "ONLINE", "CANCEL_REQUESTED", "FAILED")) {
            attempt.setStatus(state);
            assertEquals(state, AttemptPersistenceService.nextState(attempt, "RUNNING"));
            assertEquals(state, AttemptPersistenceService.nextState(attempt, "SUBMITTING"));
        }
        attempt.setStatus("REPLAYING");
        assertThrows(
                BdpException.class, () -> AttemptPersistenceService.nextState(attempt, "ONLINE"));
        attempt.setCatchupCompleted(true);
        attempt.setPostCatchupCheckpointId(42L);
        assertEquals("ONLINE", AttemptPersistenceService.nextState(attempt, "ONLINE"));
    }
}
