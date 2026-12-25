package com.bdp.common.domain;

/**
 * Offline Doris backfill lifecycle status for lifetime or historical-comparison features.
 */
public enum BackfillStatus {
    NONE,
    PENDING,
    RUNNING,
    READY,
    FAILED
}
