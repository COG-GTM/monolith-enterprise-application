package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.PropertyKey;
import com.zaxxer.hikari.HikariDataSource;

public class MysqlTlsDataSource extends HikariDataSource {

    private static final long MAX_POOL_ACQUISITION_MS = 3000;

    public MysqlTlsDataSource(String jdbcUrl) {
        setJdbcUrl(jdbcUrl);
    }

    public MysqlTlsDataSource(String jdbcUrl, String username, String password) {
        MysqlTlsPolicy.requireCredentials(jdbcUrl, username, password);
        setJdbcUrl(jdbcUrl);
        setUsername(username);
        setPassword(password);
    }

    @Override
    public void setConnectionTimeout(long timeoutMs) {
        super.setConnectionTimeout(timeoutMs == 0 ? MAX_POOL_ACQUISITION_MS
            : Math.min(timeoutMs, MAX_POOL_ACQUISITION_MS));
    }

    @Override
    public void setJdbcUrl(String jdbcUrl) {
        var mysqlUrl = MysqlTlsPolicy.parseAndValidate(jdbcUrl, null);
        String key = PropertyKey.socketTimeout.getKeyName();
        boolean useDefault = mysqlUrl != null && mysqlUrl.getProperties().keySet().stream().noneMatch(key::equalsIgnoreCase);
        super.setJdbcUrl(jdbcUrl);
        if (useDefault) {
            addDataSourceProperty(key, "30000");
        } else {
            getDataSourceProperties().remove(key);
        }
    }
}
