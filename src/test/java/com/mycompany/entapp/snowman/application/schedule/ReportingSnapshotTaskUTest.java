package com.mycompany.entapp.snowman.application.schedule;

import com.mycompany.entapp.snowman.domain.model.Client;
import com.mycompany.entapp.snowman.domain.model.Employee;
import com.mycompany.entapp.snowman.domain.model.User;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

public class ReportingSnapshotTaskUTest {
    @Test
    public void emitsOnlyOperationalMetadataForSuccessUnavailableAndFailure() {
        String canary = "synthetic-private-canary";
        User user = new User();
        user.setPassword(canary);
        user.setEmail(canary);
        Employee employee = new Employee();
        employee.setFirstname(canary);
        Client client = new Client();
        client.setClientName(canary);
        ReportingData data = new ReportingData();
        data.setUsers(Collections.singletonList(user));
        data.setEmployees(Collections.singletonList(employee));
        data.setClients(Collections.singletonList(client));

        final StringBuilder logs = new StringBuilder();
        Logger logger = Logger.getLogger(ReportingSnapshotTask.class.getName());
        Handler capture = new Handler() {
            @Override public void publish(LogRecord record) {
                assertNull(record.getThrown());
                logs.append(record.getMessage()).append('\n');
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(capture);
        try {
            new ReportingSnapshotTask(() -> data).executeTask();
            assertSanitizedFailure(new ReportingSnapshotTask(() -> null), "Reporting snapshot unavailable");
            assertSanitizedFailure(new ReportingSnapshotTask(() -> { throw new IllegalStateException(canary); }),
                "Reporting snapshot failed");
        } finally {
            logger.removeHandler(capture);
        }

        assertEquals("event=reporting_snapshot outcome=completed client_count=1 project_count=unknown "
            + "employee_count=1 user_count=1\n"
            + "event=reporting_snapshot outcome=unavailable\n"
            + "event=reporting_snapshot outcome=failed\n", logs.toString());
    }

    private static void assertSanitizedFailure(ReportingSnapshotTask task, String message) {
        try {
            task.executeTask();
            fail("Expected a reporting snapshot failure");
        } catch (IllegalStateException ex) {
            assertEquals(message, ex.getMessage());
            assertNull(ex.getCause());
        }
    }
}
