package com.mycompany.entapp.snowman.infrastructure.db.health;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.runners.MockitoJUnitRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(MockitoJUnitRunner.class)
public class DBHealthCheckUTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Mock
    private Statement statement;

    @Mock
    private ResultSet resultSet;

    @Test
    public void getDBStatus_whenConnectionFails_returnsFalse() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLException("unavailable"));

        DBHealthCheck healthCheck = new DBHealthCheck();
        healthCheck.setDataSource(dataSource);

        assertFalse(healthCheck.getDBStatus());
    }

    @Test
    public void getDBStatus_whenQueryReturnsRow_closesResourcesAndReturnsTrue() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT min(1) from app_info")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);

        DBHealthCheck healthCheck = new DBHealthCheck();
        healthCheck.setDataSource(dataSource);

        assertTrue(healthCheck.getDBStatus());
        verify(resultSet).close();
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    public void getDBStatus_whenQueryReturnsNoRows_returnsFalse() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT min(1) from app_info")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(false);

        DBHealthCheck healthCheck = new DBHealthCheck();
        healthCheck.setDataSource(dataSource);

        assertFalse(healthCheck.getDBStatus());
        verify(connection).close();
    }

    @Test
    public void getDBStatus_cachesResultUntilTtlExpires() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT min(1) from app_info")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true, true);

        TestableDBHealthCheck healthCheck = new TestableDBHealthCheck();
        healthCheck.setDataSource(dataSource);
        healthCheck.setHealthCacheTtlMillis(5000L);

        assertTrue(healthCheck.getDBStatus());
        healthCheck.setCurrentTimeMillis(5099L);
        assertTrue(healthCheck.getDBStatus());
        verify(dataSource, times(1)).getConnection();

        healthCheck.setCurrentTimeMillis(5100L);
        assertTrue(healthCheck.getDBStatus());
        verify(dataSource, times(2)).getConnection();
    }

    @Test
    public void getDBStatus_whenQueryThrowsRuntimeException_returnsFalse() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenThrow(new IllegalStateException("query failed"));

        DBHealthCheck healthCheck = new DBHealthCheck();
        healthCheck.setDataSource(dataSource);

        assertFalse(healthCheck.getDBStatus());
        verify(connection).close();
    }

    private static class TestableDBHealthCheck extends DBHealthCheck {

        private long currentTimeMillis = 100L;

        @Override
        synchronized long currentTimeMillis() {
            return currentTimeMillis;
        }

        private void setCurrentTimeMillis(long currentTimeMillis) {
            this.currentTimeMillis = currentTimeMillis;
        }
    }
}
