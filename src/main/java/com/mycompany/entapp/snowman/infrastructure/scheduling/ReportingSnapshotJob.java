/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.infrastructure.scheduling;

import com.mycompany.entapp.snowman.application.schedule.ReportingSnapshotTask;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.scheduling.quartz.QuartzJobBean;

public class ReportingSnapshotJob extends QuartzJobBean {

    private ReportingSnapshotTask reportingSnapshotTask;

    public void setReportingSnapshotTask(ReportingSnapshotTask reportingSnapshotTask) {
        this.reportingSnapshotTask = reportingSnapshotTask;
    }

    @Override
    protected void executeInternal(JobExecutionContext jobExecutionContext) throws JobExecutionException {
        reportingSnapshotTask.executeTask();
    }
}
