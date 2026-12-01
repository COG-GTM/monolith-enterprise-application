package com.mycompany.entapp.snowman.infrastructure.db;

import org.junit.Test;

import java.sql.SQLException;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class LiquibaseJdbcDriverUTest {

    @Test
    public void connectsToH2ThroughItsJdbcProvider() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:h2:mem:liquibase_target";
        assertTrue(driver.acceptsURL(url));
        try (var connection = driver.connect(url, new Properties())) {
            assertEquals("H2", connection.getMetaData().getDatabaseProductName());
        }
    }

    @Test
    public void leavesUnsupportedUrlsUnclaimed() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:unavailable:snowman";
        assertFalse(driver.acceptsURL(url));
        assertNull(driver.connect(url, new Properties()));
    }

    @Test
    public void neverFallsBackToAnotherProviderForMysql() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        SQLException failure = assertThrows(SQLException.class,
            () -> driver.connect("jdbc:mysql://db.example.test/snowman", new Properties()));
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY", failure.getMessage());
    }

    @Test
    public void rejectsPerHostSocketTimeoutBeforeConnecting() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:mysql://address=(host=localhost)(socketTimeout=1200),127.0.0.1/snowman";
        SQLException failure = assertThrows(SQLException.class, () -> driver.connect(url, new Properties()));
        assertEquals("Per-host socketTimeout is not supported; set socketTimeout once in the JDBC_URL query",
            failure.getMessage());
        assertEquals("08001", failure.getSQLState());
    }

    @Test
    public void rejectsPaddedUrlsBeforeChoosingAProvider() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        SQLException failure = assertThrows(SQLException.class,
            () -> driver.connect(" jdbc:mysql://db.example.test/snowman", new Properties()));
        assertEquals("JDBC_URL must not contain surrounding whitespace", failure.getMessage());
    }
}
