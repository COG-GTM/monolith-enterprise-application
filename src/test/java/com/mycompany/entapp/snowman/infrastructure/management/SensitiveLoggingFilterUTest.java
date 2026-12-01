package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mycompany.entapp.snowman.infrastructure.db.dao.impl.UserDaoImpl;
import com.zaxxer.hikari.HikariConfig;
import org.hibernate.type.descriptor.JdbcBindingLogging;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.DriverManager;
import java.sql.Types;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SensitiveLoggingFilterUTest {

    @Test
    public void boundIapSubjectNeverReachesTraceLogs() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger springBinder = (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class);
        Logger hibernateBinder = (Logger) LoggerFactory.getLogger(JdbcBindingLogging.NAME);
        Logger legacyBinder = (Logger) LoggerFactory.getLogger("org.hibernate.type.descriptor.sql.BasicBinder");
        Level originalLevel = root.getLevel();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        root.addAppender(captured);
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:subject_logging;NON_KEYWORDS=USER")) {
            root.setLevel(Level.TRACE);
            String subject = "accounts.google.com:fixture-iap-subject";
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.execute("CREATE TABLE user (id INT, iap_subject VARCHAR(255))");
            jdbc.update("INSERT INTO user VALUES (?, ?)", 1, subject);
            var dao = new UserDaoImpl();
            ReflectionTestUtils.setField(dao, "jdbcTemplate", jdbc);
            assertTrue(dao.removeUser(1, subject));

            JdbcBindingLogging.logBinding(1, Types.VARCHAR, subject);
            legacyBinder.trace("binding parameter [1] as [VARCHAR] - [{}]", subject);
            springBinder.info("parameter bind test complete");

            assertTrue(captured.list.stream().anyMatch(event -> event.getFormattedMessage().equals("parameter bind test complete")));
            assertFalse(captured.list.stream().anyMatch(event -> event.getFormattedMessage().contains(subject)));
            assertFalse(springBinder.isTraceEnabled());
            assertFalse(hibernateBinder.isTraceEnabled());
            assertFalse(legacyBinder.isTraceEnabled());
        } finally {
            root.setLevel(originalLevel);
            root.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    public void hikariConfigurationNeverLogsTheJdbcUrlPasswordAtTrace() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger hikariConfig = (Logger) LoggerFactory.getLogger(HikariConfig.class);
        Level originalLevel = root.getLevel();
        ListAppender<ILoggingEvent> captured = new ListAppender<>();
        captured.start();
        hikariConfig.addAppender(captured);
        try {
            root.setLevel(Level.TRACE);
            String password = "fixture-url-password";
            var config = new HikariConfig();
            config.setJdbcUrl("jdbc:mysql://fixture:" + password + "@localhost/snowman");
            config.validate();
            hikariConfig.info("configuration checked");
            assertTrue(captured.list.stream().anyMatch(event -> event.getFormattedMessage().equals("configuration checked")));
            assertFalse(captured.list.stream().anyMatch(event -> event.getFormattedMessage().contains(password)));
            assertFalse(hikariConfig.isDebugEnabled());
            assertFalse(hikariConfig.isTraceEnabled());
            root.setLevel(Level.WARN);
            assertFalse(hikariConfig.isInfoEnabled());
        } finally {
            root.setLevel(originalLevel);
            hikariConfig.detachAppender(captured);
            captured.stop();
        }
    }
}
