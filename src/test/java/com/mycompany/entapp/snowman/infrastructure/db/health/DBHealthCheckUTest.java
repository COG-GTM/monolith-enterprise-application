/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.db.health;

import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class DBHealthCheckUTest {

    @Test
    public void givenForwardOnlyResultSetWithRow_whenGetDBStatus_thenTrue() {
        assertTrue(healthCheckReturning(true).getDBStatus());
    }

    @Test
    public void givenForwardOnlyResultSetWithoutRow_whenGetDBStatus_thenFalse() {
        assertFalse(healthCheckReturning(false).getDBStatus());
    }

    private static DBHealthCheck healthCheckReturning(final boolean hasRow) {
        final ResultSet resultSet = proxy(ResultSet.class, new InvocationHandler() {
            @Override
            public Object invoke(Object p, Method m, Object[] args) throws SQLException {
                if ("next".equals(m.getName())) {
                    return hasRow;
                }
                if ("getType".equals(m.getName())) {
                    return ResultSet.TYPE_FORWARD_ONLY;
                }
                if ("close".equals(m.getName())) {
                    return null;
                }
                throw new SQLException("Operation not allowed for a result set of type ResultSet.TYPE_FORWARD_ONLY.");
            }
        });
        final Statement statement = proxy(Statement.class, new InvocationHandler() {
            @Override
            public Object invoke(Object p, Method m, Object[] args) {
                return "executeQuery".equals(m.getName()) ? resultSet : null;
            }
        });
        final Connection connection = proxy(Connection.class, new InvocationHandler() {
            @Override
            public Object invoke(Object p, Method m, Object[] args) {
                return "createStatement".equals(m.getName()) ? statement : null;
            }
        });
        return new DBHealthCheck() {
            @Override
            protected void setupDBDriver() {
            }

            @Override
            protected Connection getConnection() {
                return connection;
            }
        };
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(DBHealthCheckUTest.class.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
