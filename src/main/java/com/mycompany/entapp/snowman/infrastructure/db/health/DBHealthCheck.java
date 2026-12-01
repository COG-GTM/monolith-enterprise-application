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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

@Component
public class DBHealthCheck extends AbstractJDBCDao {

    private static final Logger LOG = LoggerFactory.getLogger(DBHealthCheck.class);

    private static final String PROBE_QUERY =
        "SELECT EXISTS (SELECT 1 FROM app_info), (SELECT iap_subject FROM `user` WHERE 1=0)";
    private static final int PROBE_NETWORK_TIMEOUT_MS = 2000;
    private static final long PROBE_CACHE_NANOS = TimeUnit.SECONDS.toNanos(1);

    private final ReentrantLock probeLock = new ReentrantLock();
    private volatile ProbeResult lastProbe;

    public DBHealthCheck(DataSource dataSource) {
        super(dataSource);
    }

    public boolean getDBStatus() {
        ProbeResult cached = lastProbe;
        if (isFresh(cached)) {
            return cached.healthy();
        }
        if (!probeLock.tryLock()) {
            cached = lastProbe;
            return cached != null && cached.healthy();
        }
        try {
            cached = lastProbe;
            if (isFresh(cached)) {
                return cached.healthy();
            }
            boolean healthy = probeDatabase();
            lastProbe = new ProbeResult(healthy, System.nanoTime());
            return healthy;
        } finally {
            probeLock.unlock();
        }
    }

    private static boolean isFresh(ProbeResult result) {
        return result != null && System.nanoTime() - result.completedAt() < PROBE_CACHE_NANOS;
    }

    private boolean probeDatabase() {
        try (Connection connection = getConnection()) {
            int currentTimeout = connection.getNetworkTimeout();
            if (currentTimeout == 0 || currentTimeout > PROBE_NETWORK_TIMEOUT_MS) {
                connection.setNetworkTimeout(Runnable::run, PROBE_NETWORK_TIMEOUT_MS);
            }
            try (Statement stmt = connection.createStatement();
                 ResultSet rs = stmt.executeQuery(PROBE_QUERY)) {
                return rs.next();
            }
        } catch (SQLException e) {
            LOG.warn("Database health check failed (SQL state {})", e.getSQLState());
            return false;
        }
    }

    private record ProbeResult(boolean healthy, long completedAt) {
    }
}
