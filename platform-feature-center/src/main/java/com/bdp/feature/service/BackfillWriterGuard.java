package com.bdp.feature.service;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * A stale heartbeat alone cannot authorize takeover. A MySQL session owns a named lock
 * throughout dispatch, outside the control transactions. Embedded H2 shares one JVM.
 */
final class BackfillWriterGuard {
    private static final Set<UUID> EMBEDDED_WRITERS = ConcurrentHashMap.newKeySet();
    private final JdbcTemplate jdbc;

    BackfillWriterGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean isHeld(RunningLease lease) {
        return Boolean.TRUE.equals(jdbc.execute((ConnectionCallback<Boolean>) connection ->
                embedded(connection) ? EMBEDDED_WRITERS.contains(lease.batchId())
                        : query(connection, "SELECT IS_USED_LOCK(?) IS NOT NULL", lockName(lease))));
    }

    <T> T execute(RunningLease lease, Function<Runnable, T> dispatch) {
        return jdbc.execute((ConnectionCallback<T>) connection -> {
            boolean embedded = embedded(connection);
            String name = lockName(lease);
            boolean acquired = embedded ? EMBEDDED_WRITERS.add(lease.batchId())
                    : query(connection, "SELECT GET_LOCK(?, 0)", name);
            if (!acquired) throw BaselineEvidence.mismatch();
            Throwable primary = null;
            try {
                return dispatch.apply(() -> verifyBeforeWrite(connection, embedded, lease));
            } catch (RuntimeException | Error failure) {
                primary = failure;
                throw failure;
            } finally {
                if (embedded) EMBEDDED_WRITERS.remove(lease.batchId());
                else {
                    try {
                        if (!query(connection, "SELECT RELEASE_LOCK(?)", name))
                            throw new SQLException("Backfill writer lock lost");
                    } catch (SQLException failure) {
                        // Never return a session with an unreleased named lock to the pool.
                        try {
                            connection.abort(Runnable::run);
                        } catch (SQLException abortFailure) {
                            failure.addSuppressed(abortFailure);
                        }
                        if (primary == null) throw failure;
                        primary.addSuppressed(failure);
                    }
                }
            }
        });
    }

    private static void verifyBeforeWrite(Connection connection, boolean embedded, RunningLease lease) {
        // A conditional update waits for any recovery already holding FOR UPDATE. A plain
        // snapshot read could see the old lease while its replacement is about to commit.
        try (var renewal = connection.prepareStatement(RunningLease.RENEW_SQL)) {
            renewal.setString(1, lease.prefix() + System.currentTimeMillis());
            renewal.setLong(2, lease.featureId());
            renewal.setString(3, lease.prefix() + "%");
            if (renewal.executeUpdate() != 1 || (!embedded &&
                    !query(connection, "SELECT IS_USED_LOCK(?) = CONNECTION_ID()", lockName(lease))))
                throw BaselineEvidence.mismatch();
        } catch (SQLException lostSession) {
            throw new IllegalStateException("Cannot verify backfill ownership", lostSession);
        }
    }

    private static boolean embedded(Connection connection) throws SQLException {
        return "H2".equals(connection.getMetaData().getDatabaseProductName());
    }

    private static String lockName(RunningLease lease) {
        return "bdp-backfill-" + lease.batchId();
    }

    private static boolean query(Connection connection, String sql, String name) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new SQLException("Missing backfill lock result");
                return result.getBoolean(1);
            }
        }
    }
}
