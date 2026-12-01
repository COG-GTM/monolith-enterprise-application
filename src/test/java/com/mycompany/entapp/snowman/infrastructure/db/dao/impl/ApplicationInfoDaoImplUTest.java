package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import org.junit.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLTimeoutException;
import java.sql.Statement;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ApplicationInfoDaoImplUTest {

    @Test
    public void setsNetworkTimeoutBeforeExecutingBoundedQueryAndReturnsEmptyOnTimeout() throws Exception {
        verifyTimeoutOnQuery(0);
    }

    @Test
    public void leavesAShorterNetworkTimeoutInPlace() throws Exception {
        verifyTimeoutOnQuery(750);
    }

    private void verifyTimeoutOnQuery(int currentTimeout) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.getNetworkTimeout()).thenReturn(currentTimeout);
        when(connection.createStatement()).thenReturn(statement);
        String query = "SELECT /*+ MAX_EXECUTION_TIME(3000) */ * FROM app_info";
        when(statement.executeQuery(query)).thenThrow(new SQLTimeoutException());

        assertTrue(new ApplicationInfoDaoImpl(dataSource).loadApplicationInfos().isEmpty());

        var calls = inOrder(statement, connection);
        if (currentTimeout == 0) {
            calls.verify(connection).setNetworkTimeout(any(), eq(2000));
        } else {
            verify(connection, never()).setNetworkTimeout(any(), anyInt());
        }
        calls.verify(connection).createStatement();
        calls.verify(statement).executeQuery(query);
        calls.verify(statement).close();
        calls.verify(connection).close();
    }
}
