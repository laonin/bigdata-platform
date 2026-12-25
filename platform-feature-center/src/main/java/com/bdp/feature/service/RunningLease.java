package com.bdp.feature.service;

import java.util.UUID;

/** Transient ownership metadata. Only a successful publication can issue baseline proof. */
record RunningLease(long featureId, String ownerId, UUID batchId, long heartbeatMs) {
    static final long HEARTBEAT_MS = 10_000L;
    static final long EXPIRY_MS = 6 * HEARTBEAT_MS;
    static final String RENEW_SQL = """
            UPDATE bdp_feature_meta SET backfill_message=?
            WHERE id=? AND backfill_status='RUNNING' AND backfill_message LIKE ?
            """;

    static String prefix(String ownerId, UUID batchId) {
        return "RUNNING_LEASE:" + ownerId + ":" + batchId + ":";
    }

    String prefix() {
        return prefix(ownerId, batchId);
    }

    static RunningLease parse(long featureId, String message) {
        if (message == null || !message.startsWith("RUNNING_LEASE:")) return null;
        String[] parts = message.split(":", -1);
        if (parts.length != 4) throw new IllegalArgumentException("Invalid backfill lease");
        return new RunningLease(featureId, UUID.fromString(parts[1]).toString(),
                UUID.fromString(parts[2]), Long.parseLong(parts[3]));
    }
}
