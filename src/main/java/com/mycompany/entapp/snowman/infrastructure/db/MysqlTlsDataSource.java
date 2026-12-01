package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.ConnectionUrlParser;
import com.mysql.cj.conf.PropertyKey;
import com.zaxxer.hikari.HikariDataSource;

public class MysqlTlsDataSource extends HikariDataSource {

    public MysqlTlsDataSource(String jdbcUrl) {
        setJdbcUrl(jdbcUrl);
    }

    @Override
    public void setJdbcUrl(String jdbcUrl) {
        MysqlTlsPolicy.validate(jdbcUrl, null);
        boolean useDefault = MysqlTlsPolicy.isMysqlUrl(jdbcUrl) && needsDefaultSocketTimeout(jdbcUrl);
        super.setJdbcUrl(jdbcUrl);
        String key = PropertyKey.socketTimeout.getKeyName();
        if (useDefault) {
            addDataSourceProperty(key, "30000");
        } else {
            getDataSourceProperties().remove(key);
        }
    }

    private static boolean needsDefaultSocketTimeout(String jdbcUrl) {
        var url = ConnectionUrlParser.parseConnectionString(jdbcUrl);
        String key = PropertyKey.socketTimeout.getKeyName();
        if (url.getHosts().stream().anyMatch(host ->
                host.getHostProperties().keySet().stream().anyMatch(key::equalsIgnoreCase))) {
            throw new IllegalArgumentException(
                "Per-host socketTimeout is not supported; set socketTimeout once in the JDBC_URL query");
        }
        return url.getProperties().keySet().stream().noneMatch(key::equalsIgnoreCase);
    }
}
