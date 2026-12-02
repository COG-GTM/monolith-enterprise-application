/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db;

import org.junit.Test;

import java.io.InputStream;
import java.sql.Driver;
import java.util.Properties;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JdbcDriverConfigUTest {

    private static final String MYSQL_DRIVER = "com.mysql.cj.jdbc.Driver";

    @Test
    public void configuredJdbcDriverIsMySqlConnectorJ() throws Exception {
        Properties properties = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            properties.load(in);
        }

        assertEquals(MYSQL_DRIVER, properties.getProperty("jdbc.driverClassName"));
    }

    @Test
    public void mySqlConnectorJIsPatchedAgainstCve202322102() throws Exception {
        Driver driver = (Driver) Class.forName(MYSQL_DRIVER).newInstance();

        boolean patched = driver.getMajorVersion() > 8
                || (driver.getMajorVersion() == 8 && driver.getMinorVersion() >= 2);
        assertTrue("MySQL Connector/J must be >= 8.2.0, was "
                + driver.getMajorVersion() + "." + driver.getMinorVersion(), patched);
    }

    @Test
    public void unusedEmbeddedDatabaseDriversAreNotOnClasspath() {
        String[] removedDrivers = {"org.h2.Driver", "org.hsqldb.jdbc.JDBCDriver", "org.apache.derby.jdbc.EmbeddedDriver"};
        for (String driverClass : removedDrivers) {
            try {
                Class.forName(driverClass);
                fail(driverClass + " should not be on the classpath");
            } catch (ClassNotFoundException expected) {
                // expected
            }
        }
    }
}
