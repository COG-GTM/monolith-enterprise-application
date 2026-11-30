/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.scheduling;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import org.quartz.DisallowConcurrentExecution;
import org.quartz.JobExecutionContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

@DisallowConcurrentExecution
public class ReportingSnapshotJob extends QuartzJobBean {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReportingSnapshotJob.class);

    private final ReportingSnapshotTask reportingSnapshotTask;

    public ReportingSnapshotJob(ReportingSnapshotTask reportingSnapshotTask) {
        this.reportingSnapshotTask = reportingSnapshotTask;
    }

    @Override
    protected void executeInternal(JobExecutionContext jobExecutionContext) {
        LOGGER.info("Running reporting snapshot");
        reportingSnapshotTask.executeTask();
    }
}
