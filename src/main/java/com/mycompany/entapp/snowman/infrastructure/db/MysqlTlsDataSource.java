package com.mycompany.entapp.snowman.infrastructure.db;

import com.zaxxer.hikari.HikariDataSource;

public class MysqlTlsDataSource extends HikariDataSource {

    public MysqlTlsDataSource(String jdbcUrl) {
        setJdbcUrl(jdbcUrl);
    }

    @Override
    public void setJdbcUrl(String jdbcUrl) {
        MysqlTlsPolicy.validate(jdbcUrl, null);
        super.setJdbcUrl(jdbcUrl);
    }
}
