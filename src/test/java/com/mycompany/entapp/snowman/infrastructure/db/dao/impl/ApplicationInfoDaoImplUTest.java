package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import org.junit.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLTimeoutException;
import java.sql.Statement;

import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ApplicationInfoDaoImplUTest {

    @Test
    public void setsQueryTimeoutBeforeExecutingAndReturnsEmptyOnTimeout() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT * FROM app_info")).thenThrow(new SQLTimeoutException());

        assertTrue(new ApplicationInfoDaoImpl(dataSource).loadApplicationInfos().isEmpty());

        var calls = inOrder(statement, connection);
        calls.verify(statement).setQueryTimeout(3);
        calls.verify(statement).executeQuery("SELECT * FROM app_info");
        calls.verify(statement).close();
        calls.verify(connection).close();
    }
}
