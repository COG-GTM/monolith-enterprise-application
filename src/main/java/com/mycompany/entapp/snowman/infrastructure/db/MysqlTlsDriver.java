package com.mycompany.entapp.snowman.infrastructure.db;

import com.mysql.cj.jdbc.NonRegisteringDriver;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

public class MysqlTlsDriver extends NonRegisteringDriver {

    public MysqlTlsDriver() throws SQLException {
    }

    @Override
    public boolean acceptsURL(String url) throws SQLException {
        try {
            return MysqlTlsPolicy.isMysqlUrl(url);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), "08001", e);
        }
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        try {
            MysqlTlsPolicy.parseAndValidate(url, info);
        } catch (IllegalArgumentException e) {
            throw new SQLException(e.getMessage(), "08001", e);
        }
        return super.connect(url, info);
    }
}
