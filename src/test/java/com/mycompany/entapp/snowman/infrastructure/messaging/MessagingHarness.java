package com.mycompany.entapp.snowman.infrastructure.messaging;

import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ClientDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.EmployeeDTO;
import com.mycompany.entapp.snowman.infrastructure.messaging.dto.ProjectDTO;
import org.springframework.context.ApplicationContext;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Sends one fixture through each of the payroll and invoice ports, as the migration plan's
 * consumer checks require. Project collections use the ArrayList and HashSet the production converters send, and dates are the date-only
 * java.sql.Date that database-loaded projects carry. Returns the correlation IDs the consumers must confirm they consumed.
 */
final class MessagingHarness {

    private MessagingHarness() {
    }

    static List<String> sendOnce(ApplicationContext context, int employeeId, int clientId) {
        return List.of(sendPayroll(context, employeeId), sendInvoice(context, clientId));
    }

    static String sendPayroll(ApplicationContext context, int employeeId) {
        context.getBean(PayrollSystemPort.class).sendEmployeeInfo(employee(employeeId));
        return "EmployeeId-" + employeeId;
    }

    static String sendInvoice(ApplicationContext context, int clientId) {
        context.getBean(InvoiceSystemPort.class).sendProjectInfo(client(clientId));
        return "ClientID-" + clientId;
    }

    static EmployeeDTO employee(int id) {
        EmployeeDTO employee = new EmployeeDTO();
        employee.setId(id);
        employee.setFirstName("Grace");
        employee.setSurname("Hopper");
        employee.setRole("Engineer");
        employee.setProjectDTOList(new ArrayList<>(List.of(project(11, "COBOL", LocalDate.of(2023, 11, 14), LocalDate.of(2024, 3, 9)),
            project(12, "UNIVAC", LocalDate.of(2024, 7, 3), null))));
        return employee;
    }

    static ClientDTO client(int id) {
        ClientDTO client = new ClientDTO();
        client.setClientId(id);
        client.setClientName("Acme");
        client.setProjectDTOS(new HashSet<>(Set.of(project(11, "COBOL", LocalDate.of(2023, 11, 14), LocalDate.of(2024, 3, 9)),
            project(12, "UNIVAC", LocalDate.of(2024, 7, 3), null))));
        return client;
    }

    private static ProjectDTO project(int id, String title, LocalDate started, LocalDate ended) {
        ProjectDTO project = new ProjectDTO();
        project.setProjectId(id);
        project.setProjectTitle(title);
        project.setDateStarted(java.sql.Date.valueOf(started));
        project.setDateEnded(ended == null ? null : java.sql.Date.valueOf(ended));
        return project;
    }
}
