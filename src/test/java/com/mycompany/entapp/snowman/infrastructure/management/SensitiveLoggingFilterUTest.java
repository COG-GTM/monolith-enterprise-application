package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariConfig;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SensitiveLoggingFilterUTest {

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
