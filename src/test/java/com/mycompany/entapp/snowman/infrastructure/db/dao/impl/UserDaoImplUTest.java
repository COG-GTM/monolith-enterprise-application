package com.mycompany.entapp.snowman.infrastructure.db.dao.impl;

import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class UserDaoImplUTest {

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
