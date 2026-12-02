package com.mycompany.entapp.snowman.infrastructure.db;

import org.h2.util.StringUtils;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.function.Supplier;

public class LiquibaseJdbcDriver extends MysqlTlsDriver {

    static final String ENVIRONMENT_URL = "jdbc:mysql://liquibase-env.invalid/snowman";
    private final Supplier<String> jdbcUrl;
    private final Supplier<String> jdbcPassword;

    public LiquibaseJdbcDriver() throws SQLException {
        this(() -> System.getenv("JDBC_PASSWORD"));
    }

    LiquibaseJdbcDriver(Supplier<String> jdbcPassword) throws SQLException {
        this(() -> System.getenv("JDBC_URL"), jdbcPassword);
    }

    LiquibaseJdbcDriver(Supplier<String> jdbcUrl, Supplier<String> jdbcPassword) throws SQLException {
        this.jdbcUrl = jdbcUrl;
        this.jdbcPassword = jdbcPassword;
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        return super.acceptsURL(url) || findDriver(url) != null;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (ENVIRONMENT_URL.equals(url)) {
            url = jdbcUrl.get();
            if (url == null || url.isBlank() || ENVIRONMENT_URL.equals(url)) {
                throw new SQLException("JDBC_URL must be set", "08001");
            }
        }
        if (super.acceptsURL(url)) {
            MysqlTlsPolicy.parseCredentialFreeUrl(url);
            return super.connect(url, connectionProperties(url, info));
        }
        Driver driver = findDriver(url);
        if (driver == null) {
            return null;
        }
        if (hasOtherUrlCredentials(url)) {
            throw new IllegalArgumentException(MysqlTlsPolicy.URL_CREDENTIALS_ERROR);
        }
        return driver.connect(url, connectionProperties(url, info));
    }

    private Properties connectionProperties(String url, Properties info) {
        var properties = info == null ? new Properties() : (Properties) info.clone();
        String suppliedPassword = properties.getProperty("password");
        if (suppliedPassword == null || suppliedPassword.isEmpty()) {
            String password = jdbcPassword.get();
            if (password != null) {
                properties.setProperty("password", password);
            }
        }
        MysqlTlsPolicy.requireCredentials(url, properties.getProperty("user"), properties.getProperty("password"));
        return properties;
    }

    private static boolean hasOtherUrlCredentials(String url) {
        if (url.startsWith("jdbc:h2:")) {
            int settings = url.indexOf(';');
            return settings >= 0 && Arrays.stream(StringUtils.arraySplit(url.substring(settings + 1), ';', false))
                .anyMatch(option -> hasCredentialKey(option, false));
        }
        try {
            URI locator = URI.create(url.substring("jdbc:".length()));
            return locator.getRawUserInfo() != null || (locator.getRawQuery() != null
                && Arrays.stream(locator.getRawQuery().split("&")).anyMatch(option -> hasCredentialKey(option, true)));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid JDBC_URL");
        }
    }

    private static boolean hasCredentialKey(String option, boolean encoded) {
        int separator = option.indexOf('=');
        if (separator < 0) {
            return false;
        }
        String key = option.substring(0, separator);
        return MysqlTlsPolicy.isCredentialKey((encoded ? URLDecoder.decode(key, StandardCharsets.UTF_8) : key).trim());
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
