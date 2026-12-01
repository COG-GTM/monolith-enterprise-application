package com.mycompany.entapp.snowman.infrastructure.db;

import org.junit.Test;

import java.sql.SQLException;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class MysqlTlsDriverUTest {

    @Test
    public void doesNotClaimAnH2ReferenceUrl() throws Exception {
        var driver = new MysqlTlsDriver();
        String url = "jdbc:h2:mem:snowman_diff";
        assertFalse(driver.acceptsURL(url));
        assertNull(driver.connect(url, new Properties()));
    }

    @Test
    public void rejectsUnverifiedRemoteUrlsBeforeConnecting() throws Exception {
        var driver = new MysqlTlsDriver();
        var failure = assertThrows(SQLException.class,
            () -> driver.connect("jdbc:mysql://db.example.test/snowman", new Properties()));
        assertEquals("08001", failure.getSQLState());
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY or VERIFY_CA", failure.getMessage());
    }

    @Test
    public void checksEffectiveDriverPropertiesToo() throws Exception {
        var driver = new MysqlTlsDriver();
        var properties = new Properties();
        properties.setProperty("sslMode", "PREFERRED");
        var failure = assertThrows(SQLException.class,
            () -> driver.connect("jdbc:mysql://db.example.test/snowman?sslMode=VERIFY_IDENTITY", properties));
        assertEquals("08001", failure.getSQLState());
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY or VERIFY_CA", failure.getMessage());
    }
}
