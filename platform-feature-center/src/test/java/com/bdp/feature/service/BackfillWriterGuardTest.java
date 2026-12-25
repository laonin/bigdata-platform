package com.bdp.feature.service;

import com.bdp.common.exception.BdpException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BackfillWriterGuardTest {
    private final RunningLease lease = new RunningLease(7, UUID.randomUUID().toString(), UUID.randomUUID(), 1);
    private final Connection session = mock(Connection.class);
    private final String name = "bdp-backfill-" + lease.batchId();

    private BackfillWriterGuard mysql() throws SQLException {
        var database = mock(DataSource.class);
        var metadata = mock(DatabaseMetaData.class);
        when(database.getConnection()).thenReturn(session);
        when(session.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MySQL");
        return new BackfillWriterGuard(new JdbcTemplate(database));
    }

    private PreparedStatement lockQuery(String sql, boolean value) throws SQLException {
        var statement = mock(PreparedStatement.class);
        var result = mock(ResultSet.class);
        when(session.prepareStatement(sql)).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getBoolean(1)).thenReturn(value);
        return statement;
    }

    @Test void expiredHeartbeatCannotOverrideNamedLock() throws SQLException {
        var guard = mysql();
        var probe = lockQuery("SELECT IS_USED_LOCK(?) IS NOT NULL", true);
        assertTrue(guard.isHeld(lease));
        verify(probe).setString(1, name);
        var acquire = lockQuery("SELECT GET_LOCK(?, 0)", false);
        assertThrows(BdpException.class, () -> guard.execute(lease, check -> fail("Must not dispatch")));
        verify(acquire).setString(1, name);
    }

    @Test void lostMysqlSessionStopsWriterEvenIfMarkerStillMatches() throws SQLException {
        var guard = mysql();
        var acquire = lockQuery("SELECT GET_LOCK(?, 0)", true);
        var renewal = mock(PreparedStatement.class);
        when(session.prepareStatement(RunningLease.RENEW_SQL)).thenReturn(renewal);
        when(renewal.executeUpdate()).thenReturn(1);
        var ownership = lockQuery("SELECT IS_USED_LOCK(?) = CONNECTION_ID()", false);
        var release = lockQuery("SELECT RELEASE_LOCK(?)", true);
        assertThrows(BdpException.class, () -> guard.execute(lease, check -> {
            check.run();
            return fail("Must not write");
        }));
        verify(renewal).setLong(2, lease.featureId());
        verify(renewal).setString(3, lease.prefix() + "%");
        var order = inOrder(acquire, ownership, release);
        order.verify(acquire).setString(1, name);
        order.verify(ownership).setString(1, name);
        order.verify(release).setString(1, name);
    }
}
