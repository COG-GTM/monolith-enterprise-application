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
        boolean useDefault = MysqlTlsPolicy.isMysqlUrl(jdbcUrl) && !hasSocketTimeout(jdbcUrl);
        super.setJdbcUrl(jdbcUrl);
        String key = PropertyKey.socketTimeout.getKeyName();
        if (useDefault) {
            addDataSourceProperty(key, "30000");
        } else {
            getDataSourceProperties().remove(key);
        }
    }

    private static boolean hasSocketTimeout(String jdbcUrl) {
        var url = ConnectionUrlParser.parseConnectionString(jdbcUrl);
        String key = PropertyKey.socketTimeout.getKeyName();
        return url.getProperties().keySet().stream().anyMatch(key::equalsIgnoreCase)
            || url.getHosts().stream().anyMatch(host ->
                host.getHostProperties().keySet().stream().anyMatch(key::equalsIgnoreCase));
    }
}
