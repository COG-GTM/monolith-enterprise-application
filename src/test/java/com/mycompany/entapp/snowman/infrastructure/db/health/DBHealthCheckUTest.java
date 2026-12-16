/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.health;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class DBHealthCheckUTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Mock
    private Statement statement;

    @Mock
    private ResultSet resultSet;

    private DBHealthCheck classUnderTest;

    @BeforeEach
    public void setUp() {
        classUnderTest = new DBHealthCheck(dataSource);
    }

    @Test
    public void testGetDBStatus_connectionLost_returnsFalse() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLTransientConnectionException("Connection is not available"));

        assertFalse(classUnderTest.getDBStatus());
    }

    @Test
    public void testGetDBStatus_createStatementFails_returnsFalseAndClosesConnection() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenThrow(new SQLException("Connection closed"));

        assertFalse(classUnderTest.getDBStatus());
        verify(connection).close();
    }

    @Test
    public void testGetDBStatus_queryFails_returnsFalse() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenThrow(new SQLException("Communications link failure", "08S01"));

        assertFalse(classUnderTest.getDBStatus());
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    public void testGetDBStatus_queryReturnsRow_returnsTrue() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);

        assertTrue(classUnderTest.getDBStatus());
    }
}
