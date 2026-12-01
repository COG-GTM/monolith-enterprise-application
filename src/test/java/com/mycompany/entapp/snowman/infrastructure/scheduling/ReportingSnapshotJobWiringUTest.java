package com.mycompany.entapp.snowman.infrastructure.scheduling;

import com.mycompany.entapp.snowman.application.healthcheck.HealthCheck;
import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import com.mycompany.entapp.snowman.application.schedule.service.ReportingService;
import com.mycompany.entapp.snowman.infrastructure.db.health.DBHealthCheck;
import com.mycompany.entapp.snowman.infrastructure.management.HealthCheckRestEndpoint;
import org.junit.Test;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.support.GenericXmlApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import javax.sql.DataSource;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

public class ReportingSnapshotJobWiringUTest {

    @Test
    public void quartzBuildsTheReportingJobWithItsTaskInjected() throws Exception {
        var database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2)
            .addScript("classpath:org/quartz/impl/jdbcjobstore/tables_h2.sql").build();
        var task = mock(ReportingSnapshotTask.class);
        try (var context = schedulingContext(database, Map.of("QUARTZ_ENABLED", "true"))) {
            context.registerBean(ReportingService.class, () -> mock(ReportingService.class));
            context.registerBean(ReportingSnapshotTask.class, () -> task);
            context.refresh();

            context.getBean(Scheduler.class).triggerJob(JobKey.jobKey("reportingSnapshotJob"));

            verify(task, timeout(5000)).executeTask();
        } finally {
            database.shutdown();
        }
    }

    @Test
    public void disabledQuartzNeedsNoQuartzTablesAndHealthStillResponds() throws Exception {
        var database = new EmbeddedDatabaseBuilder().generateUniqueName(true)
            .setType(EmbeddedDatabaseType.H2).build();
        var jdbc = new JdbcTemplate(database);
        try (var context = schedulingContext(database, Map.of("QUARTZ_ENABLED", "false", "K_REVISION", ""))) {
            jdbc.execute("CREATE TABLE app_info (id INT)");
            jdbc.execute("CREATE TABLE `user` (iap_subject VARCHAR(255))");
            context.registerBean(DBHealthCheck.class);
            context.registerBean(HealthCheck.class);
            context.registerBean(HealthCheckRestEndpoint.class);
            context.refresh();

            assertTrue(context.getBeansOfType(Scheduler.class).isEmpty());
            assertTrue(context.getBeansOfType(ClusteredSchedulerFactoryBean.class).isEmpty());
            assertFalse(context.containsBean("reportingSnapshotJob"));
            MockMvcBuilders.standaloneSetup(context.getBean(HealthCheckRestEndpoint.class)).build()
                .perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(content().string("{\"status\":\"UP\"}"));
        } finally {
            database.shutdown();
        }
    }

    @Test
    public void invalidQuartzEnabledIsRejected() {
        try (var context = new GenericXmlApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("invalid flag", Map.of("QUARTZ_ENABLED", "sometimes")));
            var error = assertThrows(IllegalArgumentException.class,
                () -> new AnnotatedBeanDefinitionReader(context).register(QuartzSchedulingConfiguration.class));
            assertTrue(error.getMessage().contains("QUARTZ_ENABLED must be true or false"));
        }
    }

    private static GenericXmlApplicationContext schedulingContext(DataSource database, Map<String, Object> flags) {
        var context = new GenericXmlApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("flags", flags));
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("Quartz test timing", Map.of(
            "quartz.reportingIntervalMs", "5000", "quartz.reportingStartDelayMs", "60000", "quartz.threadCount", "1")));
        new AnnotatedBeanDefinitionReader(context).register(QuartzSchedulingConfiguration.class);
        context.registerBean("dataSource", DataSource.class, () -> database);
        context.registerBean("transactionManager", DataSourceTransactionManager.class,
            () -> new DataSourceTransactionManager(database));
        context.registerBean(PropertySourcesPlaceholderConfigurer.class);
        return context;
    }
}
