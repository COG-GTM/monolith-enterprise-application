package com.mycompany.entapp.snowman.infrastructure.scheduling;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import org.junit.Test;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import javax.sql.DataSource;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

public class ReportingSnapshotJobWiringUTest {

    @Test
    public void quartzBuildsTheReportingJobWithItsTaskInjected() throws Exception {
        var database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("classpath:org/quartz/impl/jdbcjobstore/tables_h2.sql").build();
        var task = mock(ReportingSnapshotTask.class);
        try (var context = new GenericXmlApplicationContext()) {
            context.load("classpath:META-INF/application-context-scheduling.xml");
            context.registerBean("dataSource", DataSource.class, () -> database);
            context.registerBean("transactionManager", DataSourceTransactionManager.class,
                () -> new DataSourceTransactionManager(database));
            context.registerBean(ReportingSnapshotTask.class, () -> task);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of(
                "quartz.reportingIntervalMs", "5000", "quartz.reportingStartDelayMs", "60000",
                "quartz.threadCount", "1")));
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.refresh();

            context.getBean(Scheduler.class).triggerJob(JobKey.jobKey("reportingSnapshotJob"));

            verify(task, timeout(5000)).executeTask();
        } finally {
            database.shutdown();
        }
    }
}
