/*
 * |-------------------------------------------------
 * | Copyright © 2018 Colin But. All rights reserved.
 * |-------------------------------------------------
 */
package com.mycompany.entapp.snowman.application.schedule;

import com.mycompany.entapp.snowman.application.schedule.service.ReportingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.logging.Logger;

/**
 *
 */
@Component
public class ReportingSnapshotTask {

    private static final Logger LOGGER = Logger.getLogger(ReportingSnapshotTask.class.getName());

    private final ReportingService reportingService;

    @Autowired
    public ReportingSnapshotTask(ReportingService reportingService) {
        this.reportingService = reportingService;
    }

    public void executeTask() {
        ReportingData data;
        try {
            data = reportingService.retrieveReportingData();
            if (data != null) {
                LOGGER.info("event=reporting_snapshot outcome=completed client_count=" + count(data.getClients())
                    + " project_count=" + count(data.getProjects()) + " employee_count=" + count(data.getEmployees())
                    + " user_count=" + count(data.getUsers()));
                return;
            }
        } catch (RuntimeException ex) {
            LOGGER.warning("event=reporting_snapshot outcome=failed");
            throw new IllegalStateException("Reporting snapshot failed");
        }
        LOGGER.info("event=reporting_snapshot outcome=unavailable");
        throw new IllegalStateException("Reporting snapshot unavailable");
    }

    private static String count(List<?> records) {
        return records == null ? "unknown" : Integer.toString(records.size());
    }
}
