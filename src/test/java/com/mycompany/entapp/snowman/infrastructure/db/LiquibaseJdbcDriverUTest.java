package com.mycompany.entapp.snowman.infrastructure.db;

import com.google.cloud.sql.mysql.SocketFactory;
import com.mysql.cj.conf.PropertyKey;
import com.mysql.cj.conf.PropertySet;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class LiquibaseJdbcDriverUTest {

    @Test
    public void connectsToH2ThroughItsJdbcProvider() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:h2:mem:liquibase_target";
        assertTrue(driver.acceptsURL(url));
        try (var connection = driver.connect(url, testCredentials())) {
            assertEquals("H2", connection.getMetaData().getDatabaseProductName());
        }
    }

    @Test
    public void suppliesEnvironmentPasswordWithoutChangingTheCallerProperties() throws SQLException {
        String url = "jdbc:h2:mem:liquibase_environment_password";
        var driver = new LiquibaseJdbcDriver(() -> "fixture-password");
        var info = new Properties();
        info.setProperty("user", "fixture-user");
        try (var fixture = DriverManager.getConnection(url, "fixture-user", "fixture-password");
                var connection = driver.connect(url, info)) {
            assertTrue(connection.isValid(1));
            assertFalse(info.containsKey("password"));
            info.setProperty("password", "");
            try (var connectionWithEmptyPassword = driver.connect(url, info)) {
                assertTrue(connectionWithEmptyPassword.isValid(1));
                assertEquals("", info.getProperty("password"));
            }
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
            () -> driver.connect("jdbc:mysql://db.example.test/snowman", testCredentials()));
        assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY", failure.getMessage());
    }

    @Test
    public void rejectsPerHostSocketTimeoutBeforeConnecting() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:mysql://address=(host=localhost)(socketTimeout=1200),127.0.0.1/snowman";
        SQLException failure = assertThrows(SQLException.class, () -> driver.connect(url, testCredentials()));
        assertEquals("Per-host socketTimeout is not supported; set socketTimeout once in the JDBC_URL query",
            failure.getMessage());
        assertEquals("08001", failure.getSQLState());
    }

    @Test
    public void delegatesCloudSqlIamUrlsToTheSocketFactoryWithTheJobTimeout() throws Exception {
        var driver = new LiquibaseJdbcDriver(() -> null);
        String url = "jdbc:mysql:///snowman?cloudSqlInstance=project:region:instance"
            + "&socketFactory=com.google.cloud.sql.mysql.SocketFactory&ipTypes=PRIVATE&enableIamAuth=true"
            + "&sslMode=DISABLED&cloudSqlRefreshStrategy=lazy";
        for (String timeout : new String[]{"", "&socketTimeout=0", "&socketTimeout=600000"}) {
            try (var construction = mockConstruction(SocketFactory.class, (factory, context) ->
                    when(factory.connect(anyString(), anyInt(), any(PropertySet.class), anyInt()))
                        .thenThrow(new IOException("Stop before contacting Cloud SQL")))) {
                var info = new Properties();
                info.setProperty("user", "test-liquibase");
                assertThrows(SQLException.class, () -> driver.connect(url + timeout, info));

                assertEquals(1, construction.constructed().size());
                var properties = ArgumentCaptor.forClass(PropertySet.class);
                verify(construction.constructed().get(0)).connect(anyString(), anyInt(), properties.capture(), anyInt());
                assertEquals(timeout.endsWith("600000") ? 600000 : 0,
                    properties.getValue().getIntegerProperty(PropertyKey.socketTimeout).getValue().intValue());
            }
        }
    }

    @Test
    public void passesSessionVariablesContainingCredentialLikeTextToConnectorJ() throws Exception {
        var driver = new LiquibaseJdbcDriver();
        String url = "jdbc:mysql://localhost/snowman?sessionVariables=@fixture='x;user=ignored'"
            + "&socketFactory=com.google.cloud.sql.mysql.SocketFactory";
        try (var construction = mockConstruction(SocketFactory.class, (factory, context) ->
                when(factory.connect(anyString(), anyInt(), any(PropertySet.class), anyInt()))
                    .thenThrow(new IOException("Stop before contacting Cloud SQL")))) {
            assertThrows(SQLException.class, () -> driver.connect(url, testCredentials()));

            var properties = ArgumentCaptor.forClass(PropertySet.class);
            verify(construction.constructed().get(0)).connect(anyString(), anyInt(), properties.capture(), anyInt());
            assertEquals("@fixture='x;user=ignored'",
                properties.getValue().getStringProperty(PropertyKey.sessionVariables).getValue());
        }
    }

    @Test
    public void rejectsCredentialsInLiquibaseUrlsBeforeConnecting() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        for (String url : new String[]{
            "jdbc:mysql://localhost/snowman?password=fixture-value",
            "jdbc:mysql://localhost/snowman?%70assword=fixture-value",
            "jdbc:mysql://fixture-user:fixture-value@localhost/snowman",
            "jdbc:mysql://localhost/snowman?user=fixture-user",
            "jdbc:mysql://address=(host=localhost)(password=fixture-value)/snowman",
            "jdbc:h2:mem:snowman;PASSWORD=fixture-value"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> driver.connect(url, new Properties()));
            assertEquals("Do not put credentials in JDBC_URL; use JDBC_USERNAME and JDBC_PASSWORD", failure.getMessage());
        }
    }

    @Test
    public void rejectsMysqlMfaUrlCredentialsInBothMigrationAndAppBeforeConnecting() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        for (int factor = 1; factor <= 3; factor++) {
            for (String key : new String[]{"password" + factor, "PaSsWoRd" + factor, "%70assword%3" + factor}) {
                for (String url : new String[]{
                    "jdbc:mysql://localhost/snowman?" + key + "=fixture-value",
                    "jdbc:mysql://address=(host=localhost)(" + key + "=fixture-value)/snowman"}) {
                    var migration = assertThrows(IllegalArgumentException.class, () -> driver.connect(url, testCredentials()));
                    var app = assertThrows(IllegalArgumentException.class,
                        () -> new MysqlTlsDataSource(url, "fixture-user", "fixture-password"));
                    assertEquals("Do not put credentials in JDBC_URL; use JDBC_USERNAME and JDBC_PASSWORD", migration.getMessage());
                    assertEquals(migration.getMessage(), app.getMessage());
                }
            }
        }
    }

    @Test
    public void rejectsPaddedUrlsBeforeChoosingAProvider() throws SQLException {
        var driver = new LiquibaseJdbcDriver();
        SQLException failure = assertThrows(SQLException.class,
            () -> driver.connect(" jdbc:mysql://db.example.test/snowman", new Properties()));
        assertEquals("JDBC_URL must not contain surrounding whitespace", failure.getMessage());
    }

    @Test
    public void rejectsMissingMigrationCredentialsBeforeConnecting() throws SQLException {
        var driver = new LiquibaseJdbcDriver(() -> null);
        String url = "jdbc:mysql://localhost/snowman";
        var info = testCredentials();
        info.remove("user");
        var missingUser = assertThrows(IllegalArgumentException.class, () -> driver.connect(url, info));
        assertEquals("JDBC_USERNAME must be set", missingUser.getMessage());
        info.setProperty("user", "fixture-user");
        info.setProperty("password", "");
        var missingPassword = assertThrows(IllegalArgumentException.class, () -> driver.connect(url, info));
        assertEquals("JDBC_PASSWORD must be set unless using Cloud SQL IAM authentication", missingPassword.getMessage());
    }

    private static Properties testCredentials() {
        var info = new Properties();
        info.setProperty("user", "fixture-user");
        info.setProperty("password", "fixture-password");
        return info;
    }
}
