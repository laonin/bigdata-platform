package com.bdp.offline.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static com.bdp.offline.engine.InstanceState.*;
import static org.junit.jupiter.api.Assertions.*;

/** 以全部終態與重播事件驗證不可回寫，避免異常回報觸發重複副作用。 */
class InstanceStateTest {
    @Test
    void allTerminalsAndDuplicatesAreImmutable() {
        for (InstanceState from : List.of(SUCCESS, FAILED, KILLED, SKIPPED, TIMEOUT, LOST)) {
            for (InstanceState to : values()) assertFalse(from.allows(to));
        }
        for (InstanceState state : values()) {
            assertFalse(state.allows(state));
            assertFalse(state.allows(null));
        }
    }

    @Test
    void submissionRequiresReadiness() {
        assertFalse(WAITING_DEPENDENCY.allows(DISPATCHED));
        assertTrue(WAITING_DEPENDENCY.allows(QUEUED));
        assertTrue(QUEUED.allows(DISPATCHED));
        assertFalse(QUEUED.allows(SUCCESS));
        assertTrue(DISPATCHED.allows(RUNNING));
        assertTrue(DISPATCHED.allows(SUCCESS));
        assertTrue(RUNNING.allows(SUCCESS));
        assertFalse(RUNNING.allows(QUEUED));
    }

    @Test
    void cancellationCannotLeadToAutomaticRetry() {
        assertTrue(RUNNING.allows(CANCEL_REQUESTED));
        assertTrue(CANCEL_REQUESTED.allows(KILLED));
        assertFalse(CANCEL_REQUESTED.allows(RETRY_WAIT));
        assertTrue(RUNNING.allows(RETRY_WAIT));
        assertFalse(RETRY_WAIT.allows(DISPATCHED));
        assertTrue(RETRY_WAIT.allows(QUEUED));
        assertTrue(RETRY_WAIT.allows(KILLED));
    }

    @Test
    void backoffHasDefinedUnitsAndSaturatesWithoutOverflow() {
        assertEquals(10_000, retryDelay(10, false, 9));
        assertEquals(10_000, retryDelay(10, true, 1));
        assertEquals(40_000, retryDelay(10, true, 3));
        assertEquals(86_400_000, retryDelay(1, true, Integer.MAX_VALUE));
        assertEquals(86_400_000, retryDelay(Integer.MAX_VALUE, true, Integer.MAX_VALUE));
        assertEquals(0, retryDelay(0, true, Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> retryDelay(-1, true, 1));
        assertThrows(IllegalArgumentException.class, () -> retryDelay(10, true, 0));
    }
}
