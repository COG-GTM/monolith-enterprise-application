package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import org.junit.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLTimeoutException;
import java.sql.Statement;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class ApplicationInfoDaoImplUTest {

    @Test
    public void setsNetworkTimeoutBeforeExecutingBoundedQueryAndReturnsEmptyOnTimeout() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        String query = "SELECT /*+ MAX_EXECUTION_TIME(3000) */ * FROM app_info";
        when(statement.executeQuery(query)).thenThrow(new SQLTimeoutException());

        assertTrue(new ApplicationInfoDaoImpl(dataSource).loadApplicationInfos().isEmpty());

        var calls = inOrder(statement, connection);
        calls.verify(connection).setNetworkTimeout(any(), eq(2000));
        calls.verify(connection).createStatement();
        calls.verify(statement).executeQuery(query);
        calls.verify(statement).close();
        calls.verify(connection).close();
    }
}
