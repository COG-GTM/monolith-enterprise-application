package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Sends one fixture through each of the payroll and invoice ports, as the migration plan's
 * consumer checks require. Project collections use the ArrayList and HashSet the production converters send, and dates are the java.sql.Date
 * that database-loaded projects carry. Returns the correlation IDs the consumers must confirm they consumed.
 */
final class MessagingHarness {

    private MessagingHarness() {
    }

    static List<String> sendOnce(ApplicationContext context, int employeeId, int clientId) {
        context.getBean(PayrollSystemPort.class).sendEmployeeInfo(employee(employeeId));
        context.getBean(InvoiceSystemPort.class).sendProjectInfo(client(clientId));
        return List.of("EmployeeId-" + employeeId, "ClientID-" + clientId);
    }

    static EmployeeDTO employee(int id) {
        EmployeeDTO employee = new EmployeeDTO();
        employee.setId(id);
        employee.setFirstName("Grace");
        employee.setSurname("Hopper");
        employee.setRole("Engineer");
        employee.setProjectDTOList(new ArrayList<>(List.of(project(11, "COBOL", 1_700_000_000_123L, 1_710_000_000_456L),
            project(12, "UNIVAC", 1_720_000_000_789L, null))));
        return employee;
    }

    static ClientDTO client(int id) {
        ClientDTO client = new ClientDTO();
        client.setClientId(id);
        client.setClientName("Acme");
        client.setProjectDTOS(new HashSet<>(Set.of(project(11, "COBOL", 1_700_000_000_123L, 1_710_000_000_456L),
            project(12, "UNIVAC", 1_720_000_000_789L, null))));
        return client;
    }

    private static ProjectDTO project(int id, String title, long started, Long ended) {
        ProjectDTO project = new ProjectDTO();
        project.setProjectId(id);
        project.setProjectTitle(title);
        project.setDateStarted(new java.sql.Date(started));
        project.setDateEnded(ended == null ? null : new java.sql.Date(ended));
        return project;
    }
}
