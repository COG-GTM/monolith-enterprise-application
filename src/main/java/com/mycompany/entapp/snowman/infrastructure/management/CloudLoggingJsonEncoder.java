package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.encoder.JsonEncoder;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.encoder.JsonEscapeUtil;

public class CloudLoggingJsonEncoder extends JsonEncoder {

    @Override
    protected void appendThrowableProxy(StringBuilder json, String key, IThrowableProxy throwable) {
        if (throwable != null) {
            json.append(',');
            appenderMember(json, "stack_trace", JsonEscapeUtil.jsonEscapeString(ThrowableProxyUtil.asString(throwable)));
        }
    }

    @Override
    protected void appendCustomFields(StringBuilder json, ILoggingEvent event) {
        String severity = switch (event.getLevel().toInt()) {
            case Level.ERROR_INT -> "ERROR";
            case Level.WARN_INT -> "WARNING";
            case Level.INFO_INT -> "INFO";
            default -> "DEBUG";
        };
        if (json.charAt(json.length() - 1) != OPEN_OBJ) {
            json.append(',');
        }
        appenderMember(json, "severity", severity);
    }
}
