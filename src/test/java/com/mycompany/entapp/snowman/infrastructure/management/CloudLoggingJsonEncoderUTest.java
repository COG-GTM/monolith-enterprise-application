package com.mycompany.entapp.snowman.infrastructure.management;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.slf4j.LoggerFactory;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CloudLoggingJsonEncoderUTest {

    @Test
    public void writesExceptionAndCauseAsOneJavaStackTraceString() throws Exception {
        Throwable failure = new IllegalStateException("failed \"operation\"", new IllegalArgumentException("bad input"));
        LoggingEvent event = new LoggingEvent(getClass().getName(), (Logger) LoggerFactory.getLogger(getClass()),
            Level.ERROR, "Could not complete action", failure, null);

        JsonNode json = new ObjectMapper().readTree(new CloudLoggingJsonEncoder().encode(event));
        String trace = json.path("stack_trace").asText();
        assertTrue(trace.startsWith("java.lang.IllegalStateException: failed \"operation\""));
        assertTrue(trace.contains("\n\tat " + getClass().getName()));
        assertTrue(trace.contains("Caused by: java.lang.IllegalArgumentException: bad input"));
        assertFalse(json.has("throwable"));
    }

    @Test
    public void addsCloudLoggingSeverityWithoutRemovingLevel() throws Exception {
        CloudLoggingJsonEncoder encoder = new CloudLoggingJsonEncoder();
        Logger logger = (Logger) LoggerFactory.getLogger(getClass());
        ObjectMapper mapper = new ObjectMapper();
        for (var entry : Map.of(Level.ERROR, "ERROR", Level.WARN, "WARNING", Level.INFO, "INFO",
                Level.DEBUG, "DEBUG", Level.TRACE, "DEBUG").entrySet()) {
            LoggingEvent event = new LoggingEvent(getClass().getName(), logger, entry.getKey(), "message", null, null);
            JsonNode json = mapper.readTree(encoder.encode(event));
            assertEquals(entry.getKey().toString(), json.path("level").asText());
            assertEquals(entry.getValue(), json.path("severity").asText());
        }
    }
}
