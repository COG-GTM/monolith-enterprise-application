/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.AppInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.runners.MockitoJUnitRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.Assert.assertEquals;

@RunWith(MockitoJUnitRunner.class)
public class ApplicationInfoDaoImplUTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Mock
    private Statement statement;

    @Mock
    private ResultSet resultSet;

    @InjectMocks
    private ApplicationInfoDaoImpl classUnderTest = new ApplicationInfoDaoImpl();

    @Test
    public void testLoadApplicationInfos_shouldReadRowsFromInjectedDataSource() throws SQLException {
        Mockito.when(dataSource.getConnection()).thenReturn(connection);
        Mockito.when(connection.createStatement()).thenReturn(statement);
        Mockito.when(statement.executeQuery(Mockito.anyString())).thenReturn(resultSet);
        Mockito.when(resultSet.next()).thenReturn(true, false);
        Mockito.when(resultSet.getInt("id")).thenReturn(1);
        Mockito.when(resultSet.getString("version")).thenReturn("1.0");

        List<AppInfo> appInfos = classUnderTest.loadApplicationInfos();

        assertEquals(1, appInfos.size());
        assertEquals("1.0", appInfos.get(0).getVersion());
        Mockito.verify(connection).close();
    }

    @Test(expected = IllegalStateException.class)
    public void testLoadApplicationInfos_shouldFailWhenConnectionFails() throws SQLException {
        Mockito.when(dataSource.getConnection()).thenThrow(new SQLException("Access denied"));

        classUnderTest.loadApplicationInfos();
    }
}
