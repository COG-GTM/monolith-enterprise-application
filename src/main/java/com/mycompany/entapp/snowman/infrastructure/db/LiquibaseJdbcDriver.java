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

public class LiquibaseJdbcDriver extends MysqlTlsDriver {

    public LiquibaseJdbcDriver() throws SQLException {
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        return super.acceptsURL(url) || findDriver(url) != null;
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (super.acceptsURL(url)) {
            MysqlTlsPolicy.parseCredentialFreeUrl(url);
            requireCredentials(url, info);
            return super.connect(url, info);
        }
        Driver driver = findDriver(url);
        if (driver == null) {
            return null;
        }
        if (hasOtherUrlCredentials(url)) {
            throw new IllegalArgumentException(MysqlTlsPolicy.URL_CREDENTIALS_ERROR);
        }
        requireCredentials(url, info);
        return driver.connect(url, info);
    }

    private static void requireCredentials(String url, Properties info) {
        MysqlTlsPolicy.requireCredentials(url, info == null ? null : info.getProperty("user"),
            info == null ? null : info.getProperty("password"));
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
