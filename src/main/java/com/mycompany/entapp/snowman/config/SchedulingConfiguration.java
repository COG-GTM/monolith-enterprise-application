package com.mycompany.entapp.snowman.config;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import com.mycompany.entapp.snowman.infrastructure.scheduling.ReportingSnapshotJob;
import org.quartz.JobDetail;
import org.quartz.SimpleTrigger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.quartz.JobDetailFactoryBean;
import org.springframework.scheduling.quartz.SchedulerFactoryBean;
import org.springframework.scheduling.quartz.SimpleTriggerFactoryBean;

import java.util.Map;

@Configuration(proxyBeanMethods = false)
public class SchedulingConfiguration {

    @Bean
    JobDetailFactoryBean reportingSnapshotJob(ReportingSnapshotTask reportingSnapshotTask) {
        var job = new JobDetailFactoryBean();
        job.setJobClass(ReportingSnapshotJob.class);
        job.setJobDataAsMap(Map.of("reportingSnapshotTask", reportingSnapshotTask));
        job.setDurability(true);
        return job;
    }

    @Bean
    SimpleTriggerFactoryBean simpleTrigger(JobDetail reportingSnapshotJob) {
        var trigger = new SimpleTriggerFactoryBean();
        trigger.setJobDetail(reportingSnapshotJob);
        trigger.setRepeatInterval(5000);
        trigger.setStartDelay(1000);
        return trigger;
    }

    @Bean
    SchedulerFactoryBean schedulerFactoryBean(@Value("${scheduler.enabled}") boolean enabled,
                                               JobDetail reportingSnapshotJob, SimpleTrigger simpleTrigger) {
        var scheduler = new SchedulerFactoryBean();
        scheduler.setSchedulerName("org.springframework.scheduling.quartz.SchedulerFactoryBean#0");
        scheduler.setAutoStartup(enabled);
        scheduler.setPhase(0);
        scheduler.setJobDetails(reportingSnapshotJob);
        scheduler.setTriggers(simpleTrigger);
        return scheduler;
    }
}
