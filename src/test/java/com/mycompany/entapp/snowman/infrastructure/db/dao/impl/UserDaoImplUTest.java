package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class UserDaoImplUTest {

    @Test
    public void legacyDeleteLeavesBoundRowsAndIsIdempotentForUnboundRows() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:unbound_delete;MODE=MySQL;NON_KEYWORDS=USER")) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("CREATE TABLE user (id INT PRIMARY KEY, iap_subject VARCHAR(255))");
            jdbc.update("INSERT INTO user (id, iap_subject) VALUES (1, 'owner'), (2, NULL)");
            UserDaoImpl dao = new UserDaoImpl();
            ReflectionTestUtils.setField(dao, "jdbcTemplate", jdbc);

            assertFalse(dao.removeUnboundUser(1));
            assertTrue(dao.removeUnboundUser(2));
            assertTrue(dao.removeUnboundUser(2));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user", Integer.class).intValue());
            assertEquals("owner", jdbc.queryForObject("SELECT iap_subject FROM user WHERE id = 1", String.class));
        }
    }

    @Test
    public void conditionalDeleteChecksTheSubjectAtDeletion() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:user_delete;MODE=MySQL;NON_KEYWORDS=USER")) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("CREATE TABLE user (id INT, iap_subject VARCHAR(255))");
            jdbc.update("INSERT INTO user (id, iap_subject) VALUES (?, ?)", 1, "new-owner");
            jdbc.update("INSERT INTO user (id, iap_subject) VALUES (?, ?)", 2, "old-owner");
            UserDaoImpl dao = new UserDaoImpl();
            ReflectionTestUtils.setField(dao, "jdbcTemplate", jdbc);

            assertFalse(dao.removeUser(1, "old-owner"));
            assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM user", Integer.class).intValue());
            assertTrue(dao.removeUser(2, "old-owner"));
            assertTrue(dao.removeUser(1));
            assertFalse(dao.removeUser(1));
        }
    }

    @Test
    public void readsSecondNameFromLiquibaseSchemaColumns() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:user_mapping;MODE=MySQL;NON_KEYWORDS=USER")) {
            JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("CREATE TABLE user (id INT, username VARCHAR(20), password VARCHAR(20), "
                + "email VARCHAR(320), firstname VARCHAR(20), secondname VARCHAR(20), iap_subject VARCHAR(255))");
            String email = "long-address-for-test@example.test";
            jdbc.update("INSERT INTO user (id, secondname, iap_subject, email) VALUES (?, ?, ?, ?)",
                1, "Example", "accounts.google.com:1001", email);
            jdbc.update("INSERT INTO user (id, secondname) VALUES (?, ?)", 2, "Unbound");

            UserDaoImpl dao = new UserDaoImpl();
            ReflectionTestUtils.setField(dao, "jdbcTemplate", jdbc);

            assertEquals("Example", dao.findUser(1).getLastname());
            assertEquals("accounts.google.com:1001", dao.findUser(1).getIapSubject());
            assertEquals(email, dao.findUser(1).getEmail());
            assertNull(dao.findUser(2).getIapSubject());
        }
    }
}
