package com.mycompany.entapp.snowman.application.schedule;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.mycompany.entapp.snowman.application.schedule.service.ReportingService;
import org.junit.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

public class ReportingSnapshotTaskUTest {

    @Test
    public void warnsWithoutFailingTheJobWhenThereIsNoSnapshot() {
        var task = new ReportingSnapshotTask();
        var service = mock(ReportingService.class);
        ReflectionTestUtils.setField(task, "reportingService", service);
        var logger = (Logger) LoggerFactory.getLogger(ReportingSnapshotTask.class);
        var originalLevel = logger.getLevel();
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            logger.setLevel(Level.WARN);
            task.executeTask();
        } finally {
            logger.setLevel(originalLevel);
            logger.detachAppender(appender);
            appender.stop();
        }
        verify(service).retrieveReportingData();
        assertEquals(1, appender.list.size());
        assertEquals(Level.WARN, appender.list.get(0).getLevel());
        assertEquals("reporting_snapshot_skipped", appender.list.get(0).getFormattedMessage());
    }
}
