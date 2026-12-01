package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.PropertySet;
import com.mysql.cj.protocol.StandardSocketFactory;
import org.junit.Test;

import java.io.Closeable;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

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
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY", failure.getMessage());
    }

    @Test
    public void checksEffectiveDriverPropertiesToo() throws Exception {
        var driver = new MysqlTlsDriver();
        var properties = new Properties();
        properties.setProperty("sslMode", "VERIFY_CA");
        var failure = assertThrows(SQLException.class,
            () -> driver.connect("jdbc:mysql://db.example.test/snowman?sslMode=VERIFY_IDENTITY", properties));
        assertEquals("08001", failure.getSQLState());
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY", failure.getMessage());
    }

    @Test
    public void delegatesAcceptedLoopbackUrlToConnectorJ() throws Exception {
        var driver = new MysqlTlsDriver();
        var failure = assertThrows(SQLException.class, () -> driver.connect(
            "jdbc:mysql://127.0.0.1/snowman?socketFactory=" + RecordingSocketFactory.class.getName(),
            new Properties()));
        Throwable cause = failure;
        while (cause != null && !(cause instanceof ConnectAttempt)) {
            cause = cause.getCause();
        }
        assertTrue("Connector/J should invoke the registered socket factory", cause instanceof ConnectAttempt);
        assertEquals("127.0.0.1:3306", cause.getMessage());
    }

    public static class RecordingSocketFactory extends StandardSocketFactory {
        @Override
        public <T extends Closeable> T connect(String host, int port, PropertySet properties, int loginTimeout)
                throws IOException {
            throw new ConnectAttempt(host + ":" + port);
        }
    }

    private static class ConnectAttempt extends IOException {
        ConnectAttempt(String endpoint) {
            super(endpoint);
        }
    }
}
