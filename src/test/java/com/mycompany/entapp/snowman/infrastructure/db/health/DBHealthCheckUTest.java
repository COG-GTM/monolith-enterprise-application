package com.mycompany.entapp.snowman.infrastructure.db.health;

import org.junit.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);

        assertTrue(new DBHealthCheck(dataSource).getDBStatus());
        verify(resultSet).close();
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    public void emptyAppInfoTableIsHealthy() throws SQLException {
        try (Connection database = DriverManager.getConnection("jdbc:h2:mem:health_empty_app_info");
             Statement statement = database.createStatement()) {
            statement.execute("CREATE TABLE app_info (id INT)");
            DataSource dataSource = new SingleConnectionDataSource(database, true);
            assertTrue(new DBHealthCheck(dataSource).getDBStatus());
        }
    }
}
