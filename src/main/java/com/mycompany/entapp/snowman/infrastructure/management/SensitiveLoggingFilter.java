package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;

public class SensitiveLoggingFilter extends TurboFilter {

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable throwable) {
        String name = logger.getName();
        if (!level.isGreaterOrEqual(Level.INFO)
                && (isLoggerIn(name, "org.springframework.web") || isLoggerIn(name, "org.eclipse.jetty")
                    || isLoggerIn(name, "org.springframework.jdbc.core.StatementCreatorUtils")
                    || isLoggerIn(name, "org.springframework.jdbc.core.JdbcTemplate")
                    || isLoggerIn(name, "org.springframework.jdbc.core.BeanPropertyRowMapper")
                    || isLoggerIn(name, "org.springframework.jdbc.core.DataClassRowMapper")
                    || isLoggerIn(name, "org.springframework.jdbc.support.JdbcUtils")
                    || isLoggerIn(name, "org.hibernate.type.descriptor.sql")
                    || isLoggerIn(name, "org.hibernate.orm.jdbc.bind")
                    || isLoggerIn(name, "org.hibernate.orm.jdbc.extract")
                    || name.equals("com.zaxxer.hikari.HikariConfig"))) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }

    private static boolean isLoggerIn(String name, String prefix) {
        return name.equals(prefix) || name.startsWith(prefix + ".");
    }
}
