package com.mycompany.entapp.snowman.config;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import org.junit.jupiter.api.Test;
import org.quartz.Scheduler;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class SchedulingConfigurationTest {

    @Test
    void preservesLegacySchedulerName() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("fixture", Map.of("scheduler.enabled", false)));
            context.registerBean(ReportingSnapshotTask.class, () -> mock(ReportingSnapshotTask.class));
            context.register(SchedulingConfiguration.class);
            context.refresh();

            assertEquals("org.springframework.scheduling.quartz.SchedulerFactoryBean#0",
                    context.getBean(Scheduler.class).getSchedulerName());
        }
    }
}
