package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrl;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class MysqlTlsDataSourceUTest {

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
                "jdbc:mysql:///snowman?socketFactory=com.google.cloud.sql.mysql.SocketFactory"
                    + "&cloudSqlInstance=project:region:demo&socketTimeout=1200"
            }) {
                dataSource.setJdbcUrl(jdbcUrl);
                var url = ConnectionUrl.getConnectionUrlInstance(jdbcUrl, dataSource.getDataSourceProperties());
                assertEquals("1200", url.getMainHost().getProperty("socketTimeout"));
                assertNull(dataSource.getDataSourceProperties().getProperty("socketTimeout"));
            }
            dataSource.setJdbcUrl("jdbc:mysql://localhost/snowman");
            assertEquals("30000", dataSource.getDataSourceProperties().getProperty("socketTimeout"));
        }
    }

    @Test
    public void appliesDefaultOnlyToHostsWithoutTheirOwnTimeout() {
        String jdbcUrl = "jdbc:mysql://address=(host=localhost)(socketTimeout=1200),127.0.0.1/snowman";
        try (var dataSource = new MysqlTlsDataSource(jdbcUrl)) {
            var hosts = ConnectionUrl.getConnectionUrlInstance(jdbcUrl, dataSource.getDataSourceProperties())
                .getHostsList();
            assertEquals("1200", hosts.get(0).getProperty("socketTimeout"));
            assertEquals("30000", hosts.get(1).getProperty("socketTimeout"));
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
