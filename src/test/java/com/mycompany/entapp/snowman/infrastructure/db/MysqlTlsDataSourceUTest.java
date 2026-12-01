package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrl;
import org.junit.Test;
import org.springframework.beans.BeansException;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class MysqlTlsDataSourceUTest {

    @Test
    public void springDatabaseStartupNamesTheMissingSetting() {
        var settings = new HashMap<String, Object>(Map.of(
            "JDBC_URL", "jdbc:mysql://localhost/snowman",
            "JDBC_USERNAME", "fixture-user", "JDBC_PASSWORD", "fixture-password"));
        for (String key : settings.keySet()) {
            var environment = new HashMap<>(settings);
            environment.put(key, "");
            try (var context = new GenericXmlApplicationContext()) {
                context.getEnvironment().getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture", environment));
                context.load("classpath:META-INF/application-context.xml");
                var failure = assertThrows(BeansException.class, context::refresh);
                String expected = key + " must be set" + ("JDBC_PASSWORD".equals(key)
                    ? " unless using Cloud SQL IAM authentication" : "");
                assertEquals(expected, NestedExceptionUtils.getMostSpecificCause(failure).getMessage());
            }
        }
    }

    @Test
    public void onlyCloudSqlIamCanOmitTheDatabasePassword() {
        String url = "jdbc:mysql:///snowman?socketFactory=com.google.cloud.sql.mysql.SocketFactory"
            + "&cloudSqlInstance=project:region:demo";
        try (var dataSource = new MysqlTlsDataSource(url + "&enableIamAuth=true", "fixture-user", "")) {
            assertEquals("", dataSource.getPassword());
        }
        for (String nonIamUrl : new String[]{url, url + "&enableIamAuth=false",
                "jdbc:mysql://localhost/snowman?enableIamAuth=true"}) {
            var failure = assertThrows(IllegalArgumentException.class,
                () -> new MysqlTlsDataSource(nonIamUrl, "fixture-user", ""));
            assertEquals("JDBC_PASSWORD must be set unless using Cloud SQL IAM authentication", failure.getMessage());
        }
    }

    @Test
    public void rejectsPaddedUrlsBeforeHikariCanTrimThem() {
        for (String url : new String[]{" jdbc:mysql://db.example.test/snowman", "jdbc:mysql://localhost/snowman\t"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> new MysqlTlsDataSource(url));
            assertEquals("JDBC_URL must not contain surrounding whitespace", failure.getMessage());
        }
    }

    @Test
    public void suppliesSocketReadTimeoutToConnectorJWithAndWithoutCloudSqlSocketFactory() {
        for (String jdbcUrl : new String[]{
            "jdbc:mysql://localhost/snowman",
            "jdbc:mysql:///snowman?socketFactory=com.google.cloud.sql.mysql.SocketFactory&cloudSqlInstance=project:region:demo"
        }) {
            try (var dataSource = new MysqlTlsDataSource(jdbcUrl)) {
                var url = ConnectionUrl.getConnectionUrlInstance(jdbcUrl, dataSource.getDataSourceProperties());
                assertEquals("30000", url.getMainHost().getProperty("socketTimeout"));
            }
        }
    }

    @Test
    public void jdbcUrlSocketTimeoutTakesPrecedenceOverThePoolDefault() {
        try (var dataSource = new MysqlTlsDataSource("jdbc:mysql://localhost/snowman")) {
            for (String jdbcUrl : new String[]{
                "jdbc:mysql://localhost/snowman?socketTimeout=1200",
                "jdbc:mysql://localhost,127.0.0.1/snowman?socketTimeout=1200",
                "jdbc:mysql:///snowman?socketFactory=com.google.cloud.sql.mysql.SocketFactory"
                    + "&cloudSqlInstance=project:region:demo&socketTimeout=1200"
            }) {
                dataSource.setJdbcUrl(jdbcUrl);
                var url = ConnectionUrl.getConnectionUrlInstance(jdbcUrl, dataSource.getDataSourceProperties());
                for (var host : url.getHostsList()) {
                    assertEquals("1200", host.getProperty("socketTimeout"));
                }
                assertNull(dataSource.getDataSourceProperties().getProperty("socketTimeout"));
            }
            dataSource.setJdbcUrl("jdbc:mysql://localhost/snowman");
            assertEquals("30000", dataSource.getDataSourceProperties().getProperty("socketTimeout"));
        }
    }

    @Test
    public void rejectsHostScopedTimeoutsEvenWhenAGlobalTimeoutIsSet() {
        String hostScoped = "jdbc:mysql://address=(host=localhost)(socketTimeout=1200),127.0.0.1/snowman";
        for (String jdbcUrl : new String[]{hostScoped, hostScoped + "?socketTimeout=750"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> new MysqlTlsDataSource(jdbcUrl));
            assertEquals("Per-host socketTimeout is not supported; set socketTimeout once in the JDBC_URL query",
                failure.getMessage());
        }
    }

    @Test
    public void rejectsRemoteMysqlWithoutCertificateVerificationBeforeOpeningThePool() {
        try (var dataSource = new MysqlTlsDataSource("jdbc:mysql://localhost/snowman")) {
            for (String url : new String[]{
                "jdbc:mysql://db.example.test/snowman",
                "jdbc:%6Dysql://db.example.test/snowman",
                "jdbc:mysql://db.example.test/snowman?sslMode=PREFERRED",
                "jdbc:mysql://db.example.test/snowman?sslMode=REQUIRED",
                "jdbc:mysql://db.example.test/snowman?sslMode=VERIFY_CA",
                "jdbc:mysql://db.example.test/snowman?sslMode=DISABLED",
                "jdbc:mysql://db.example.test/snowman?useSSL=true&requireSSL=true",
                "jdbc:mysql://localhost,db.example.test/snowman",
                "jdbc:mysql://address=(host=db.example.test)(sslMode=PREFERRED)/snowman?sslMode=VERIFY_IDENTITY",
                "jdbc:mysql+srv://db.example.test/snowman",
                "jdbc:mysql://db.example.test/snowman?socketFactory=example.SocketFactory"
            }) {
                var failure = assertThrows(url, IllegalArgumentException.class, () -> dataSource.setJdbcUrl(url));
                assertEquals("Remote MySQL JDBC_URL requires sslMode=VERIFY_IDENTITY", failure.getMessage());
            }
        }
    }

    @Test
    public void preservesVerifiedTlsLoopbackAndCloudSqlConnectorUrls() {
        try (var dataSource = new MysqlTlsDataSource("jdbc:mysql://localhost/snowman")) {
            for (String url : new String[]{
                "jdbc:mysql://localhost:3306/snowman?createDatabaseIfNotExist=true",
                "jdbc:mysql://127.0.0.2/snowman",
                "jdbc:mysql://[::1]/snowman",
                "jdbc:mysql://db.example.test/snowman?sslMode=VERIFY_IDENTITY",
                "jdbc:mysql+srv://db.example.test/snowman?sslMode=VERIFY_IDENTITY",
                "jdbc:mysql://db.example.test/snowman?sslMode=DISABLED"
                    + "&socketFactory=com.google.cloud.sql.mysql.SocketFactory&cloudSqlInstance=project:region:demo",
                "jdbc:h2:mem:snowman"
            }) {
                dataSource.setJdbcUrl(url);
                assertEquals(url, dataSource.getJdbcUrl());
            }
        }
    }
}
