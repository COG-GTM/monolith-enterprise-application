package com.mycompany.entapp.snowman.infrastructure.db.health;

import org.junit.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class DBHealthCheckUTest {

    @Test
    public void returnsDownWhenConnectionFails() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenThrow(new SQLException("Connection failed"));

        assertFalse(new DBHealthCheck(dataSource).getDBStatus());
    }

    @Test
    public void returnsDownWhenPooledConnectionFailsDuringQuery() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenThrow(new SQLException("Lost connection"));

        assertFalse(new DBHealthCheck(dataSource).getDBStatus());
        verify(connection).close();
    }

    @Test
    public void usesForwardOnlyResultAndClosesResources() throws SQLException {
        verifySuccessfulProbe(0);
    }

    @Test
    public void preservesAShorterNetworkTimeout() throws SQLException {
        verifySuccessfulProbe(750);
    }

    private void verifySuccessfulProbe(int currentTimeout) throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getNetworkTimeout()).thenReturn(currentTimeout);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);

        assertTrue(new DBHealthCheck(dataSource).getDBStatus());
        if (currentTimeout == 0) {
            verify(connection).setNetworkTimeout(any(), eq(2000));
        } else {
            verify(connection, never()).setNetworkTimeout(any(), anyInt());
        }
        verify(resultSet).close();
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    public void emptyAppInfoTableIsHealthy() throws SQLException {
        try (Connection database = DriverManager.getConnection("jdbc:h2:mem:health_empty_app_info");
             Statement statement = database.createStatement()) {
            statement.execute("CREATE TABLE app_info (id INT)");
            statement.execute("CREATE TABLE `user` (id INT, iap_subject VARCHAR(255))");
            DataSource dataSource = new SingleConnectionDataSource(database, true);
            assertTrue(new DBHealthCheck(dataSource).getDBStatus());
        }
    }

    @Test
    public void returnsDownWhenIapSubjectColumnIsMissing() throws SQLException {
        try (Connection database = DriverManager.getConnection("jdbc:h2:mem:health_missing_iap_subject");
             Statement statement = database.createStatement()) {
            statement.execute("CREATE TABLE app_info (id INT)");
            statement.execute("CREATE TABLE `user` (id INT)");
            DataSource dataSource = new SingleConnectionDataSource(database, true);
            assertFalse(new DBHealthCheck(dataSource).getDBStatus());
        }
    }

    @Test
    public void concurrentChecksShareOneConnectionAttemptEvenWhenDown() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        CountDownLatch borrowingConnection = new CountDownLatch(1);
        CountDownLatch secondCheckStarted = new CountDownLatch(1);
        CountDownLatch releaseConnectionAttempt = new CountDownLatch(1);
        when(dataSource.getConnection()).thenAnswer(invocation -> {
            borrowingConnection.countDown();
            assertTrue(releaseConnectionAttempt.await(5, TimeUnit.SECONDS));
            throw new SQLException("Connection failed");
        });
        DBHealthCheck healthCheck = new DBHealthCheck(dataSource);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = executor.submit(healthCheck::getDBStatus);
            assertTrue(borrowingConnection.await(5, TimeUnit.SECONDS));
            Future<Boolean> second = executor.submit(() -> {
                secondCheckStarted.countDown();
                return healthCheck.getDBStatus();
            });
            assertTrue(secondCheckStarted.await(5, TimeUnit.SECONDS));
            assertFalse(second.get(1, TimeUnit.SECONDS));
            releaseConnectionAttempt.countDown();
            assertFalse(first.get(5, TimeUnit.SECONDS));
            verify(dataSource).getConnection();
        } finally {
            releaseConnectionAttempt.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void servesCachedUpWhileARefreshIsStalledThenCachesDown() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        ResultSet resultSet = mock(ResultSet.class);
        Statement statement = mock(Statement.class);
        Connection connection = mock(Connection.class);
        when(resultSet.next()).thenReturn(true);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        when(connection.createStatement()).thenReturn(statement);
        CountDownLatch refreshing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(dataSource.getConnection()).thenReturn(connection).thenAnswer(invocation -> {
            refreshing.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            throw new SQLException("Connection failed");
        });
        DBHealthCheck healthCheck = new DBHealthCheck(dataSource);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            assertTrue(healthCheck.getDBStatus());
            assertTrue(healthCheck.getDBStatus());
            verify(dataSource).getConnection();
            TimeUnit.SECONDS.sleep(1);
            Future<Boolean> first = executor.submit(healthCheck::getDBStatus);
            assertTrue(refreshing.await(5, TimeUnit.SECONDS));
            assertTrue(executor.submit(healthCheck::getDBStatus).get(1, TimeUnit.SECONDS));
            release.countDown();
            assertFalse(first.get(5, TimeUnit.SECONDS));
            assertFalse(healthCheck.getDBStatus());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
