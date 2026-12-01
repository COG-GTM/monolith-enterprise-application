package com.mycompany.entapp.snowman.infrastructure.db;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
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
            return super.connect(url, info);
        }
        Driver driver = findDriver(url);
        return driver == null ? null : driver.connect(url, info);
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
