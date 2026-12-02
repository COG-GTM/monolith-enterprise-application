package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mycompany.entapp.snowman.infrastructure.db.dao.impl.UserDaoImpl;
import com.zaxxer.hikari.HikariConfig;
import org.hibernate.type.descriptor.JdbcBindingLogging;
import org.hibernate.type.descriptor.JdbcExtractingLogging;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.DriverManager;
import java.sql.Types;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SensitiveLoggingFilterUTest {

    @Test
    public void hibernateDiagnosticsDoNotLogEntityFieldsAtDebug() {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Level originalLevel = root.getLevel();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        root.addAppender(captured);
        try {
            root.setLevel(Level.DEBUG);
            String clientName = "synthetic-client-name";
            String userName = "synthetic-user-name";
            for (String name : List.of("org.hibernate.internal.util.EntityPrinter", "org.hibernate.SQL",
                    "org.hibernate.type.descriptor.sql.BasicBinder", JdbcBindingLogging.NAME, JdbcExtractingLogging.NAME)) {
                var logger = LoggerFactory.getLogger(name);
                logger.debug("clientName={}, userName={}", clientName, userName);
                assertFalse(logger.isDebugEnabled());
            }
            LoggerFactory.getLogger(getClass()).debug("safe application diagnostic");
            LoggerFactory.getLogger("org.hibernate").info("safe Hibernate diagnostic");
            assertTrue(captured.list.stream().anyMatch(event ->
                event.getFormattedMessage().equals("safe application diagnostic")));
            assertTrue(captured.list.stream().anyMatch(event ->
                event.getFormattedMessage().equals("safe Hibernate diagnostic")));
            assertFalse(captured.list.stream().anyMatch(event ->
                event.getFormattedMessage().contains(clientName) || event.getFormattedMessage().contains(userName)));
        } finally {
            root.setLevel(originalLevel);
            root.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    public void boundOrExtractedIapSubjectNeverReachesTraceLogs() throws Exception {
        Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
        Logger springBinder = (Logger) LoggerFactory.getLogger(StatementCreatorUtils.class);
        Logger hibernateBinder = (Logger) LoggerFactory.getLogger(JdbcBindingLogging.NAME);
        Logger legacyBinder = (Logger) LoggerFactory.getLogger("org.hibernate.type.descriptor.sql.BasicBinder");
        var extractors = List.of(JdbcExtractingLogging.NAME, "org.hibernate.type.descriptor.sql.BasicExtractor",
            JdbcTemplate.class.getName(), BeanPropertyRowMapper.class.getName(), DataClassRowMapper.class.getName(),
            JdbcUtils.class.getName());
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
            assertEquals(subject, jdbc.queryForObject("SELECT iap_subject FROM user WHERE id = ?", String.class, 1));
            var dao = new UserDaoImpl();
            ReflectionTestUtils.setField(dao, "jdbcTemplate", jdbc);
            assertTrue(dao.removeUser(1, subject));

            JdbcBindingLogging.logBinding(1, Types.VARCHAR, subject);
            legacyBinder.trace("binding parameter [1] as [VARCHAR] - [{}]", subject);
            JdbcExtractingLogging.logExtracted(1, Types.VARCHAR, subject);
            for (String extractor : extractors) {
                var logger = LoggerFactory.getLogger(extractor);
                logger.trace("extracted [{}]", subject);
                assertFalse(logger.isTraceEnabled());
            }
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
