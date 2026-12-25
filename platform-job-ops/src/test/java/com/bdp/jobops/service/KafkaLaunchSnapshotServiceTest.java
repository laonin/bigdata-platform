package com.bdp.jobops.service;

import static com.bdp.jobops.service.KafkaLaunchSnapshotService.retentionGap;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class KafkaLaunchSnapshotServiceTest {
    @Test
    void onlyTruncatedHistoryWithALaterBoundaryRequiresWarmup() {
        assertTrue(retentionGap(10, 10, -1, -1, 500));
        assertEquals(KafkaLaunchSnapshotService.Retention.UNPROVABLE,
                KafkaLaunchSnapshotService.retention(10, 10, -1, -1, 500));
        assertFalse(retentionGap(0, 0, -1, -1, 500));
        assertFalse(retentionGap(0, 10, 0, 600, 500));
        assertFalse(retentionGap(5, 10, -1, -1, 500));
        assertFalse(retentionGap(5, 10, 5, 500, 500));
        assertFalse(retentionGap(5, 10, 6, 600, 500));
        assertTrue(retentionGap(5, 10, 5, 501, 500));
        assertThrows(IllegalStateException.class, () -> retentionGap(10, 9, -1, -1, 500));
    }
}
