package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.PropertyKey;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;

public class MysqlTlsDataSource extends HikariDataSource {

    private static final long MAX_POOL_ACQUISITION_MS = 3000;
    private static final long POOL_VALIDATION_MS = 1000;

    public MysqlTlsDataSource(String jdbcUrl) {
        setJdbcUrl(jdbcUrl);
        setValidationTimeout(POOL_VALIDATION_MS);
    }

    public MysqlTlsDataSource(String jdbcUrl, String username, String password) {
        MysqlTlsPolicy.requireCredentials(jdbcUrl, username, password);
        setJdbcUrl(jdbcUrl);
        setValidationTimeout(POOL_VALIDATION_MS);
        setUsername(username);
        setPassword(password);
    }

    @Override
    public void setConnectionTimeout(long timeoutMs) {
        long acquisitionMs = timeoutMs == 0 ? MAX_POOL_ACQUISITION_MS : Math.min(timeoutMs, MAX_POOL_ACQUISITION_MS);
        super.setConnectionTimeout(acquisitionMs);
        setValidationTimeout(Math.min(POOL_VALIDATION_MS, acquisitionMs));
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = super.getConnection();
        try {
            ClientLookupDeadline.applyNetworkTimeout(connection);
            return connection;
        } catch (SQLException | RuntimeException e) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    @Override
    public void setJdbcUrl(String jdbcUrl) {
        var mysqlUrl = MysqlTlsPolicy.parseAndValidate(jdbcUrl, null);
        String key = PropertyKey.socketTimeout.getKeyName();
        boolean useDefault = mysqlUrl != null && mysqlUrl.getProperties().keySet().stream().noneMatch(key::equalsIgnoreCase);
        super.setJdbcUrl(jdbcUrl);
        // Connector/J's isValid ping overrides the socket timeout with whole seconds.
        setConnectionTestQuery(mysqlUrl == null ? null : "SELECT 1");
        if (useDefault) {
            addDataSourceProperty(key, "30000");
        } else {
            getDataSourceProperties().remove(key);
        }
    }
}
