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

public class CloudLoggingJsonEncoderUTest {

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
