package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrlParser;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.regex.Pattern;

public class LiquibaseJdbcDriver extends MysqlTlsDriver {

    private static final Pattern URL_CREDENTIALS = Pattern.compile(
        "//[^/?#]*@|[?&;,(]\\s*(?:user(?:name)?|password)\\s*=", Pattern.CASE_INSENSITIVE);

    public LiquibaseJdbcDriver() throws SQLException {
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        return super.acceptsURL(url) || findDriver(url) != null;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (url != null && URL_CREDENTIALS.matcher(url).find()) {
            rejectUrlCredentials();
        }
        if (super.acceptsURL(url)) {
            if (hasMysqlUrlCredentials(url)) {
                rejectUrlCredentials();
            }
            return super.connect(url, info);
        }
        Driver driver = findDriver(url);
        return driver == null ? null : driver.connect(url, info);
    }

    private static boolean hasMysqlUrlCredentials(String url) {
        try {
            var parsed = ConnectionUrlParser.parseConnectionString(url);
            return parsed.getProperties().keySet().stream().anyMatch(LiquibaseJdbcDriver::isCredentialKey)
                || parsed.getHosts().stream().anyMatch(host -> host.getUser() != null || host.getPassword() != null
                    || host.getHostProperties().keySet().stream().anyMatch(LiquibaseJdbcDriver::isCredentialKey));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid MySQL JDBC_URL");
        }
    }

    private static boolean isCredentialKey(String key) {
        return "user".equalsIgnoreCase(key) || "username".equalsIgnoreCase(key) || "password".equalsIgnoreCase(key);
    }

    private static void rejectUrlCredentials() {
        throw new IllegalArgumentException("Do not put credentials in JDBC_URL; use JDBC_USERNAME and JDBC_PASSWORD");
    }

    private static Driver findDriver(String url) throws SQLException {
        for (Driver driver : ServiceLoader.load(Driver.class, LiquibaseJdbcDriver.class.getClassLoader())) {
            if (driver.acceptsURL(url)) {
                return driver;
            }
        }
        return null;
    }
}
