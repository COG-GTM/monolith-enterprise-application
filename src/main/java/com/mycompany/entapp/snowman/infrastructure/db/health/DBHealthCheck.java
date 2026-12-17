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

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

@Component
public class DBHealthCheck extends AbstractJDBCDao {

    private static final Logger LOG = LoggerFactory.getLogger(DBHealthCheck.class);

    private static final String SELECT_MIN_1_FROM_APP_INFO = "SELECT min(1) from app_info";

    private long healthCacheTtlMillis = 5000L;
    private long lastHealthCheckTimestamp;
    private boolean lastHealthCheckResult;
    private boolean hasCachedHealthCheckResult;

    public synchronized void setHealthCacheTtlMillis(long healthCacheTtlMillis) {
        this.healthCacheTtlMillis = healthCacheTtlMillis;
    }

    synchronized long currentTimeMillis() {
        return System.currentTimeMillis();
    }

    public synchronized boolean getDBStatus() {
        long now = currentTimeMillis();
        if (hasCachedHealthCheckResult
                && healthCacheTtlMillis > 0
                && now >= lastHealthCheckTimestamp
                && now - lastHealthCheckTimestamp < healthCacheTtlMillis) {
            return lastHealthCheckResult;
        }

        boolean dbStatus = false;
        try (Connection connection = getConnection();
             Statement stmt = connection.createStatement();
             ResultSet rs = stmt.executeQuery(SELECT_MIN_1_FROM_APP_INFO)) {
            dbStatus = rs.next();
        } catch (SQLException e) {
            LOG.error("Failed to check database health", e);
        } catch (RuntimeException e) {
            LOG.error("Failed to check database health", e);
        }

        lastHealthCheckResult = dbStatus;
        lastHealthCheckTimestamp = currentTimeMillis();
        hasCachedHealthCheckResult = true;

        return dbStatus;
    }
}
