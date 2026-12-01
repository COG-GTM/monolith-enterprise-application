package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.conf.PropertyKey;
import com.zaxxer.hikari.HikariDataSource;

public class MysqlTlsDataSource extends HikariDataSource {

    public MysqlTlsDataSource(String jdbcUrl) {
        setJdbcUrl(jdbcUrl);
        addDataSourceProperty(PropertyKey.socketTimeout.getKeyName(), "30000");
    }

    @Override
    public void setJdbcUrl(String jdbcUrl) {
        MysqlTlsPolicy.validate(jdbcUrl, null);
        super.setJdbcUrl(jdbcUrl);
    }
}
