package com.mycompany.entapp.snowman.infrastructure.rest;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;

public class SpringWebLoggingFilter extends TurboFilter {

    @Override
    public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable throwable) {
        String name = logger.getName();
        if (!level.isGreaterOrEqual(Level.INFO)
                && ("org.springframework.web".equals(name) || name.startsWith("org.springframework.web."))) {
            return FilterReply.DENY;
        }
        return FilterReply.NEUTRAL;
    }
}
