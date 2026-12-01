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

    private static final String SELECT_MIN_1_FROM_APP_INFO = "SELECT min(1) from app_info";

    public DBHealthCheck(DataSource dataSource) {
        super(dataSource);
    }

    public boolean getDBStatus() {
        try (Connection connection = getConnection();
             Statement stmt = connection.createStatement()) {
            stmt.setQueryTimeout(2);
            try (ResultSet rs = stmt.executeQuery(SELECT_MIN_1_FROM_APP_INFO)) {
                return rs.next();
            }
        } catch (SQLException e) {
            LOG.debug("Database health check failed (SQL state {})", e.getSQLState());
            return false;
        }
    }
}
