package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import com.mycompany.entapp.snowman.domain.model.AppInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.runners.MockitoJUnitRunner;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

    @Test
    public void loadApplicationInfos_mapsRowsAndClosesResources() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery("SELECT * FROM app_info")).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true, false);
        when(resultSet.getInt("id")).thenReturn(12);
        when(resultSet.getString("version")).thenReturn("1.2.3");

        ApplicationInfoDaoImpl dao = new ApplicationInfoDaoImpl();
        dao.setDataSource(dataSource);

        List<AppInfo> appInfos = dao.loadApplicationInfos();

        assertEquals(1, appInfos.size());
        assertEquals(12, appInfos.get(0).getId());
        assertEquals("1.2.3", appInfos.get(0).getVersion());
        verify(resultSet).close();
        verify(statement).close();
        verify(connection).close();
    }

    @Test
    public void loadApplicationInfos_whenConnectionFails_returnsEmptyList() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLException("unavailable"));

        ApplicationInfoDaoImpl dao = new ApplicationInfoDaoImpl();
        dao.setDataSource(dataSource);

        assertTrue(dao.loadApplicationInfos().isEmpty());
    }
}
