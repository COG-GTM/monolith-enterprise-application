/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.health;

import com.mycompany.entapp.snowman.infrastructure.db.dao.AbstractJDBCDao;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

@Component
public class DBHealthCheck extends AbstractJDBCDao {

    private static final Logger LOG = LoggerFactory.getLogger(DBHealthCheck.class);

    private static final String PROBE_QUERY = "SELECT EXISTS (SELECT 1 FROM app_info)";
    private static final int PROBE_NETWORK_TIMEOUT_MS = 2000;

    public DBHealthCheck(DataSource dataSource) {
        super(dataSource);
    }

    public boolean getDBStatus() {
        try (Connection connection = getConnection()) {
            connection.setNetworkTimeout(Runnable::run, PROBE_NETWORK_TIMEOUT_MS);
            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery(PROBE_QUERY)) {
                return rs.next();
            }
        } catch (SQLException e) {
            LOG.warn("Database health check failed (SQL state {})", e.getSQLState());
            return false;
        }
    }
}
