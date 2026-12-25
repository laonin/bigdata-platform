package com.bdp.feature.service;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.Mockito.*;

/** Real lease updates on the control DB, with the session-scoped MySQL lock simulated separately. */
public final class SimulatedMysqlSession {
    private final AtomicBoolean held = new AtomicBoolean();

    public void drop() {
        held.set(false);
    }

    public void install(JdbcTemplate control, FeatureOnboardingService... nodes) {
        var guard = new BackfillWriterGuard(new JdbcTemplate(control.getDataSource()) {
            @Override public <T> T execute(ConnectionCallback<T> work) {
                return control.execute((ConnectionCallback<T>) real -> {
                    var session = mock(Connection.class);
                    var metadata = mock(DatabaseMetaData.class);
                    when(metadata.getDatabaseProductName()).thenReturn("MySQL");
                    when(session.getMetaData()).thenReturn(metadata);
                    when(session.prepareStatement(anyString())).thenAnswer(invocation -> {
                        String sql = invocation.getArgument(0);
                        if (RunningLease.RENEW_SQL.equals(sql)) return real.prepareStatement(sql);
                        boolean result = switch (sql) {
                            case "SELECT GET_LOCK(?, 0)" -> held.compareAndSet(false, true);
                            case "SELECT IS_USED_LOCK(?) IS NOT NULL",
                                 "SELECT IS_USED_LOCK(?) = CONNECTION_ID()" -> held.get();
                            case "SELECT RELEASE_LOCK(?)" -> held.compareAndSet(true, false);
                            default -> throw new AssertionError(sql);
                        };
                        var ps = mock(PreparedStatement.class);
                        var rs = mock(ResultSet.class);
                        when(ps.executeQuery()).thenReturn(rs);
                        when(rs.next()).thenReturn(true);
                        when(rs.getBoolean(1)).thenReturn(result);
                        return ps;
                    });
                    return work.doInConnection(session);
                });
            }
        });
        for (var node : nodes) ReflectionTestUtils.setField(node, "writerGuard", guard);
    }
}
